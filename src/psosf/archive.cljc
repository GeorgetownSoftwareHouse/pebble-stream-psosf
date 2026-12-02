;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.archive
  "Archives as hostile input.

   Everything here is shared by every platform, including reading the ZIP
   container itself (read-zip-bytes), so every platform accepts and refuses
   exactly the same archives. A platform supplies only byte access, raw
   DEFLATE decompression and strict UTF-8 decoding. Archives are read into
   memory, never extracted to disk."
  (:require [clojure.string :as string]
            [psosf.text :as text]
            #?(:clj [clojure.java.io :as io])
            #?(:cljs ["fflate" :as fflate]))
  #?(:clj (:import [java.util.zip ZipFile ZipOutputStream ZipEntry]
                   [java.io ByteArrayOutputStream File]
                   [java.nio.charset StandardCharsets])))

(def default-limits
  {:max-entries       2000
   :max-entry-bytes   (* 64 1024 1024)
   :max-total-bytes   (* 256 1024 1024)
   :max-ratio         100})

(def ^:private windows-reserved
  #"(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(\..*)?")

(defn- err [code path message] (cond-> {:code code :message message} path (assoc :file path)))

(defn name-errors
  "Errors for entry names alone: traversal, absolute paths, bad characters,
   reserved names, duplicates and case collisions."
  [names]
  (concat
   (mapcat
    (fn [p]
      (let [segments (string/split p #"/" -1)]
        (cond-> []
          (or (string/starts-with? p "/") (re-find #"^[A-Za-z]:" p))
          (conj (err :absolute-path p "Entry paths must be relative."))
          (string/includes? p "\\")
          (conj (err :backslash p "Entry paths may not contain backslashes."))
          (some #{".." "."} segments)
          (conj (err :path-traversal p "Entry paths may not contain . or .. segments."))
          (re-find #"[\x00-\x1f\x7f]" p)
          (conj (err :control-character p "Entry names may not contain control characters."))
          (some #(and (seq %) (not (#{"." ".."} %)) (re-find #"[. ]$" %)) segments)
          (conj (err :bad-name-ending p "A name may not end in a dot or a space."))
          (some #(re-matches windows-reserved %) segments)
          (conj (err :reserved-name p "A name may not be a reserved Windows device name.")))))
    names)
   (for [[p n] (frequencies names) :when (> n 1)]
     (err :duplicate-entry p (str "The entry appears " n " times.")))
   ;; sorted, so the reported entry is the same on every platform
   (for [[_ ps] (group-by string/lower-case (text/sort-strings (distinct names))) :when (> (count ps) 1)]
     (err :case-collision (first ps) (str "Entries differ only in case: " (string/join ", " ps))))))

(defn allowed-entry?
  "Root .csv worksheet files, manifest.json, signatures.json and the tests tree."
  [p]
  (or (re-matches #"[^/]+\.csv" p)
      (#{"manifest.json" "signatures.json"} p)
      (re-matches #"tests/[^/]+/test\.json" p)
      (re-matches #"tests/[^/]+/(inputs|expected)/[^/]+\.csv" p)))

(defn structure-errors [names]
  (concat
   (name-errors names)
   (for [p names :when (and (not (string/ends-with? p "/")) (not (allowed-entry? p)))]
     (err :unexpected-entry p "This file is not part of a PSOSF archive."))))

;; ========================================================
;; Reading the ZIP container: one implementation for every platform
;; ========================================================
;;
;; Every platform reads the container with this code, so every platform
;; accepts and refuses exactly the same archives. A platform supplies only
;; byte access, raw DEFLATE decompression and strict UTF-8 decoding. Each
;; entry's size and CRC-32 are verified after decompression, so a lenient
;; decompressor on one platform can't let damaged data through.

(defn- blen [b] #?(:clj (alength ^bytes b) :cljs (.-length b) :cljr (alength ^|System.Byte[]| b)))

(defn- u8 [b i]
  #?(:clj (bit-and (aget ^bytes b (int i)) 0xFF)
     :cljs (aget b i)
     :cljr (long (aget ^|System.Byte[]| b (int i)))))

(defn- slice [b from to]
  #?(:clj (java.util.Arrays/copyOfRange ^bytes b (int from) (int to))
     :cljs (.slice b from to)
     :cljr (let [a (byte-array (- to from))]
             (System.Array/Copy ^|System.Byte[]| b (int from) a 0 (int (- to from)))
             a)))

(defn- u16 [b i] (+ (u8 b i) (* 256 (u8 b (inc i)))))
(defn- u32 [b i] (+ (u16 b i) (* 65536 (u16 b (+ i 2)))))

(defn- bytes= [a a-from b b-from n]
  (every? #(= (u8 a (+ a-from %)) (u8 b (+ b-from %))) (range n)))

(defn- ->u32 [x] #?(:cljs (unsigned-bit-shift-right x 0) :default (bit-and x 0xFFFFFFFF)))

#?(:clj nil
   :default
   (def ^:private crc-table
     (vec (for [n (range 256)]
            (loop [c n k 0]
              (if (= k 8)
                (->u32 c)
                (recur (if (odd? c)
                         (->u32 (bit-xor 0xEDB88320 (unsigned-bit-shift-right (->u32 c) 1)))
                         (unsigned-bit-shift-right (->u32 c) 1))
                       (inc k))))))))

(defn crc32
  "The CRC-32 of bytes, as ZIP stores it."
  [b]
  #?(:clj (.getValue (doto (java.util.zip.CRC32.) (.update ^bytes b)))
     :default (let [n (blen b)]
                (loop [i 0 c 0xFFFFFFFF]
                  (if (< i n)
                    (recur (inc i) (->u32 (bit-xor (nth crc-table (bit-and (bit-xor c (u8 b i)) 0xFF))
                                                   (unsigned-bit-shift-right (->u32 c) 8))))
                    (->u32 (bit-xor c 0xFFFFFFFF)))))))

(defn- inflate
  "Raw DEFLATE data decompressed: exactly size bytes, or nil when the data is
   corrupt or decompresses to more or fewer than size bytes. Never produces
   more than size + 1 bytes, whatever the data claims."
  [data size]
  #?(:clj (let [inf (java.util.zip.Inflater. true)
                ;; the raw (nowrap) inflater wants one extra input byte at the end
                input (java.util.Arrays/copyOf ^bytes data (inc (alength ^bytes data)))
                out (byte-array (inc size))]
            (try
              (.setInput inf input)
              (loop [n 0]
                (if (or (.finished inf) (= n (alength out)))
                  (when (and (.finished inf) (= n size)) (java.util.Arrays/copyOf out (int n)))
                  (let [r (.inflate inf out (int n) (int (- (alength out) n)))]
                    (if (and (zero? r) (or (.needsInput inf) (.needsDictionary inf)))
                      nil
                      (recur (+ n r))))))
              (catch Exception _ nil)
              (finally (.end inf))))
     ;; With a fixed output buffer fflate never grows it, so writes past the end
     ;; are dropped; one spare byte shows whether the data ran long.
     :cljs (try
             (let [out (fflate/inflateSync data #js {:out (js/Uint8Array. (inc size))})]
               (when (= (.-length out) size) (.slice out 0 size)))
             (catch :default _ nil))
     :cljr (try
             (with-open [in (System.IO.Compression.DeflateStream.
                             (System.IO.MemoryStream. ^|System.Byte[]| data)
                             System.IO.Compression.CompressionMode/Decompress)]
               (let [out (byte-array (inc size))]
                 (loop [n 0]
                   (let [r (if (< n (alength out)) (.Read in out (int n) (int (- (alength out) n))) 0)]
                     (if (pos? r)
                       (recur (+ n r))
                       (when (= n size) (slice out 0 size)))))))
             (catch Exception _ nil))))

(defn- decode-utf8-strict
  "Decodes UTF-8 strictly: nil for invalid bytes, never replacement characters."
  [b]
  #?(:clj (let [s (String. ^bytes b java.nio.charset.StandardCharsets/UTF_8)]
            (when (java.util.Arrays/equals ^bytes b (.getBytes s java.nio.charset.StandardCharsets/UTF_8)) s))
     :cljs (try (.decode (js/TextDecoder. "utf-8" #js {:fatal true}) b) (catch :default _ nil))
     :cljr (try (.GetString (System.Text.UTF8Encoding. false true) ^|System.Byte[]| b) (catch Exception _ nil))))

(defn- bad-zip [message] (ex-info message {::bad-zip true}))

(defn- central-directory
  "The central directory, checked against the rest of the file: {:entries
   [{:name :method :flags :crc :csize :usize :offset :symlink?} ...]
   :cd-offset n}, or a bad-zip exception."
  [b {:keys [max-entries]}]
  (let [n (blen b)
        ;; the end record: the last place its signature appears with a comment
        ;; length that reaches exactly to the end of the file
        eocd (some (fn [p] (when (and (= 0x06054b50 (u32 b p)) (= n (+ p 22 (u16 b (+ p 20))))) p))
                   (range (- n 22) (max -1 (- n 22 65536)) -1))
        _ (when-not eocd (throw (bad-zip "The end of the ZIP's central directory can't be found.")))
        disk (u16 b (+ eocd 4)) cd-disk (u16 b (+ eocd 6))
        on-disk (u16 b (+ eocd 8)) total (u16 b (+ eocd 10))
        cd-size (u32 b (+ eocd 12)) cd-offset (u32 b (+ eocd 16))]
    (when (or (= total 0xFFFF) (= cd-size 0xFFFFFFFF) (= cd-offset 0xFFFFFFFF))
      (throw (bad-zip "ZIP64 archives are not supported.")))
    (when (or (not= 0 disk) (not= 0 cd-disk) (not= on-disk total))
      (throw (bad-zip "Archives split across several files are not supported.")))
    (when (not= eocd (+ cd-offset cd-size))
      (throw (bad-zip "The central directory isn't where the ZIP's end record says it is.")))
    (when (> total max-entries)
      (throw (ex-info "too many" {::too-many true})))
    (loop [q cd-offset k 0 out []]
      (if (= k total)
        (do (when (not= q eocd) (throw (bad-zip "The central directory's size doesn't match its entries.")))
            {:entries out :cd-offset cd-offset})
        (do
          (when (or (> (+ q 46) eocd) (not= 0x02014b50 (u32 b q)))
            (throw (bad-zip "An entry in the central directory is damaged.")))
          (let [flags (u16 b (+ q 8)) method (u16 b (+ q 10))
                crc (u32 b (+ q 16)) csize (u32 b (+ q 20)) usize (u32 b (+ q 24))
                nlen (u16 b (+ q 28)) elen (u16 b (+ q 30)) clen (u16 b (+ q 32))
                start-disk (u16 b (+ q 34)) made-by (u16 b (+ q 4))
                external (u32 b (+ q 38)) offset (u32 b (+ q 42))
                next-q (+ q 46 nlen elen clen)]
            (when (> next-q eocd) (throw (bad-zip "An entry in the central directory is damaged.")))
            (when (or (= csize 0xFFFFFFFF) (= usize 0xFFFFFFFF) (= offset 0xFFFFFFFF))
              (throw (bad-zip "ZIP64 archives are not supported.")))
            (when (not= 0 start-disk) (throw (bad-zip "Archives split across several files are not supported.")))
            (when (bit-test flags 0) (throw (bad-zip "Encrypted archives are not supported.")))
            (when-not (#{0 8} method) (throw (bad-zip "An entry uses a compression method other than DEFLATE or none.")))
            (when (and (= 0 method) (not= csize usize)) (throw (bad-zip "A stored entry's sizes disagree.")))
            (let [name (decode-utf8-strict (slice b (+ q 46) (+ q 46 nlen)))]
              (when-not name (throw (bad-zip "An entry's name is not valid UTF-8.")))
              (recur next-q (inc k)
                     (conj out {:name name :name-at (+ q 46) :name-len nlen
                                :method method :flags flags :crc crc :csize csize :usize usize :offset offset
                                ;; a Unix symbolic link: made on Unix (3), with file type 0xA000
                                :symlink? (and (= 3 (unsigned-bit-shift-right made-by 8))
                                               (= 0xA000 (bit-and (unsigned-bit-shift-right external 16) 0xF000)))})))))))))

(defn- locate-data
  "Checks each entry's local header against the central directory and returns
   the entries with :data-at, the offset of their compressed data. The first
   entry must start the file, and no entry may overlap another."
  [b entries cd-offset]
  (let [located
        (mapv (fn [{:keys [offset name-at name-len method flags crc csize usize] :as e}]
                (when (or (> (+ offset 30) cd-offset) (not= 0x04034b50 (u32 b offset)))
                  (throw (bad-zip (str "The local header of " (:name e) " is missing or damaged."))))
                (let [lnlen (u16 b (+ offset 26)) lelen (u16 b (+ offset 28))
                      data-at (+ offset 30 lnlen lelen)]
                  (when (or (not= lnlen name-len) (not (bytes= b (+ offset 30) b name-at name-len)))
                    (throw (bad-zip (str "The local header of " (:name e) " names a different file."))))
                  (when (not= method (u16 b (+ offset 8)))
                    (throw (bad-zip (str "The local header of " (:name e) " disagrees with the central directory."))))
                  ;; without a data descriptor (flag bit 3), the local header repeats the CRC and sizes
                  (when (and (not (bit-test flags 3))
                             (or (not= crc (u32 b (+ offset 14))) (not= csize (u32 b (+ offset 18))) (not= usize (u32 b (+ offset 22)))))
                    (throw (bad-zip (str "The local header of " (:name e) " disagrees with the central directory."))))
                  (when (> (+ data-at csize) cd-offset)
                    (throw (bad-zip (str "The data of " (:name e) " runs past the end of the archive's data."))))
                  (assoc e :data-at data-at)))
              entries)
        by-offset (sort-by :offset located)]
    (when (and (seq by-offset) (not= 0 (:offset (first by-offset))))
      (throw (bad-zip "The archive has data before its first entry.")))
    (doseq [[x y] (partition 2 1 by-offset)]
      (when (< (:offset y) (+ (:data-at x) (:csize x)))
        (throw (bad-zip (str "The entries " (:name x) " and " (:name y) " overlap.")))))
    located))

(defn read-zip-bytes
  "Reads a PSOSF archive from its bytes (a byte array, or a Uint8Array in
   JavaScript). Returns {:entries {path text} :errors [...]}.

   Implements the specification's rules for reading archives as hostile input:
   entries come from the central directory and are checked against their local
   headers; duplicate names, overlapping entries, data before the first entry,
   symbolic links, encryption, ZIP64 and unknown compression are refused; the
   caps on entry count, entry size, total size and compression ratio are
   checked before each entry is decompressed, and reading stops at the first
   one reached. Each entry's size and CRC-32 are verified, and its text must
   be valid UTF-8."
  ([b] (read-zip-bytes b default-limits))
  ([b {:keys [max-entry-bytes max-total-bytes max-ratio max-entries] :as limits}]
   (try
     (let [{:keys [entries cd-offset]} (central-directory b limits)
           entries (locate-data b entries cd-offset)
           dups (for [[nm c] (frequencies (map :name entries)) :when (> c 1)]
                  (err :duplicate-entry nm (str "The entry appears " c " times.")))
           links (for [e entries :when (:symlink? e)]
                   (err :symbolic-link (:name e) "Symbolic links are not allowed in an archive."))]
       (loop [es entries total 0 out {} errors (vec (concat links dups))]
         (if-let [{:keys [name method csize usize crc data-at] :as e} (first es)]
           (cond
             ;; an empty directory marker carries nothing; one with content is
             ;; kept, so the structure checks report it
             (and (string/ends-with? name "/") (zero? usize)) (recur (rest es) total out errors)
             (contains? out name) (recur (rest es) total out errors)
             (> usize max-entry-bytes)
             {:entries out :errors (conj errors (err :entry-too-large name "The archive exceeds a size or compression limit; reading stopped."))}
             (> (+ total usize) max-total-bytes)
             {:entries out :errors (conj errors (err :archive-too-large name "The archive exceeds a size or compression limit; reading stopped."))}
             (> (/ usize (max 1 csize)) max-ratio)
             {:entries out :errors (conj errors (err :compression-ratio name "The archive exceeds a size or compression limit; reading stopped."))}
             :else
             (let [raw (slice b data-at (+ data-at csize))
                   data (if (= 0 method) raw (inflate raw usize))]
               (when (or (nil? data) (not= usize (blen data)))
                 (throw (bad-zip (str "The contents of " name " can't be decompressed."))))
               (when (not= crc (crc32 data))
                 (throw (bad-zip (str "The contents of " name " don't match their checksum."))))
               (let [text (decode-utf8-strict data)]
                 (recur (rest es) (+ total usize)
                        (if text (assoc out name text) out)
                        (if text errors (conj errors (err :bad-encoding name "The entry is not valid UTF-8.")))))))
           {:entries out :errors errors})))
     (catch #?(:cljs :default :default Exception) e
       (let [d (ex-data e)]
         (cond
           (::too-many d) {:errors [(err :too-many-entries nil (str "The archive has more than " max-entries " entries."))]}
           (::bad-zip d) {:errors [(err :bad-zip nil (str "Not a readable ZIP archive: " (ex-message e)))]}
           :else {:errors [(err :bad-zip nil (str "Not a readable ZIP archive: " (ex-message e)))]}))))))

#?(:clj
   (defn read-zip
     "Reads a PSOSF archive from a file path with read-zip-bytes: {:entries
      {path text} :errors [...]}. A file larger than the total size cap is
      refused before it is read."
     ([path] (read-zip path default-limits))
     ([path {:keys [max-total-bytes] :as limits}]
      (let [f (File. (str path))]
        (cond
          (not (.isFile f)) {:errors [(err :bad-zip nil "Not a readable ZIP archive: the file can't be found.")]}
          (> (.length f) max-total-bytes) {:errors [(err :archive-too-large nil "The archive exceeds a size or compression limit; reading stopped.")]}
          :else (read-zip-bytes (java.nio.file.Files/readAllBytes (.toPath f)) limits))))))

#?(:clj
   (defn write-zip
     "Writes an entries map {path text} to a ZIP file, in path order."
     [path entries]
     (with-open [out (ZipOutputStream. (io/output-stream (str path)) StandardCharsets/UTF_8)]
       (doseq [[p text] (sort-by key entries)]
         (.putNextEntry out (ZipEntry. ^String p))
         (.write out (.getBytes ^String text StandardCharsets/UTF_8))
         (.closeEntry out)))))

;; ========================================================
;; .NET (ClojureCLR): the same reading rules, on System.IO.Compression
;; ========================================================

#?(:cljr
   (defn read-zip
     "Reads a PSOSF archive from a file path with read-zip-bytes, exactly as on
      the JVM. A file larger than the total size cap is refused before it is read."
     ([path] (read-zip path default-limits))
     ([path {:keys [max-total-bytes] :as limits}]
      (let [f (System.IO.FileInfo. (str path))]
        (cond
          (not (.Exists f)) {:errors [(err :bad-zip nil "Not a readable ZIP archive: the file can't be found.")]}
          (> (.Length f) max-total-bytes) {:errors [(err :archive-too-large nil "The archive exceeds a size or compression limit; reading stopped.")]}
          :else (read-zip-bytes (System.IO.File/ReadAllBytes (str path)) limits))))))

#?(:cljr
   (defn write-zip
     "Writes an entries map {path text} to a ZIP file, in path order."
     [path entries]
     (with-open [fs (System.IO.File/Create (str path))
                 za (System.IO.Compression.ZipArchive. fs System.IO.Compression.ZipArchiveMode/Create)]
       (doseq [[p content] (sort-by key text/compare-strings entries)]
         (let [bytes (.GetBytes (System.Text.UTF8Encoding. false) ^String content)]
           (with-open [out (.Open (.CreateEntry za p))]
             (.Write out bytes 0 (alength bytes))))))))

