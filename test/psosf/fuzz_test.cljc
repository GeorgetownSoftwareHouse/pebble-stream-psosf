;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.fuzz-test
  "Fuzzing the readers with generated and mutated input. Each property runs
   PSOSF_FUZZ_RUNS times (default 200): a few seconds in ordinary test runs,
   and far longer in the nightly fuzzing job. Any input that breaks a
   property is shrunk to a minimal case, which belongs in the conformance
   suite once fixed.

   The properties:
     - writing then reading returns the original, for CSV, fields and JSON;
     - no field the writer emits begins with a trigger character;
     - every reader rejects malformed input with an error, and never throws,
       hangs or exhausts the stack;
     - a mutated archive is classified, and whatever passes classification
       writes back to an archive that classifies the same way."
  (:require [clojure.string :as string]
            [clojure.test :refer [deftest is]]
            [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [psosf.core :as core]
            [psosf.diff :as diff]
            #?(:clj [psosf.archive :as archive] :cljs [psosf.js :as psjs])
            [psosf.csv :as csv]
            [psosf.field :as field]
            [psosf.json :as json]))

(def runs
  (let [v #?(:clj (System/getenv "PSOSF_FUZZ_RUNS")
             :cljs (some-> js/process .-env .-PSOSF_FUZZ_RUNS))]
    (if v #?(:clj (Long/parseLong v) :cljs (js/parseInt v 10)) 200)))

(defn- check [property]
  (let [r (tc/quick-check runs property)]
    (when-not (:pass? r)
      (println "Counterexample:" (pr-str (get-in r [:shrunk :smallest]))))
    (:pass? r)))

;; ========================================================
;; Generators
;; ========================================================

(def interesting-chars
  "Characters that have broken parsers: CSV and JSON syntax, trigger
   characters, escapes, control and direction characters, and characters
   outside the Basic Multilingual Plane."
  [\" \, \newline \return \tab \' \= \+ \- \@ \\ \{ \} \[ \] \: \space
   \u0000 \u0001 \u007F \u202E \u200F \u00E9 \u4E2D "\uD834\uDD1E"])

(def gen-char (gen/frequency [[3 gen/char-alphanumeric] [2 (gen/elements interesting-chars)] [1 gen/char]]))

(def gen-text (gen/fmap #(apply str %) (gen/vector gen-char 0 40)))

(def gen-safe-text
  "Text a valid field may hold: no control characters other than tab and line
   breaks. Direction controls are allowed in data values."
  (gen/such-that #(nil? (field/character-error % true)) gen-text 100))

(def gen-json
  (gen/recursive-gen
   (fn [inner] (gen/one-of [(gen/vector inner 0 4) (gen/map gen-safe-text inner {:max-elements 4})]))
   (gen/one-of [(gen/return nil) gen/boolean
                (gen/large-integer* {:min (- json/max-safe-integer) :max json/max-safe-integer})
                gen-safe-text])))

;; ========================================================
;; Round trips and safety
;; ========================================================

(deftest csv-round-trip
  (is (check (prop/for-all [width (gen/choose 1 5) seed gen/nat]
               (let [records (gen/generate (gen/vector (gen/vector gen-text width) 1 6) 20 seed)]
                 (= records (csv/read-records (csv/write-records records))))))))

(deftest field-escaping-round-trips-and-is-safe
  (is (check (prop/for-all [s gen-safe-text]
               (let [written (field/write-text s)]
                 (and (= {:kind :text :text s} (field/read-field written {:cell? true :data? true}))
                      (or (empty? written)
                          (not (contains? field/trigger-chars (first written)))
                          (field/plain-number? written))))))))

(deftest formulas-round-trip
  (is (check (prop/for-all [s (gen/such-that #(nil? (field/character-error % false)) gen-text 100)]
               (let [f {:kind :formula :text (str "=" s)}]
                 (= f (field/read-field (field/write-content f) {:cell? true :data? true})))))))

(deftest json-round-trip
  (is (check (prop/for-all [x gen-json]
               (and (= x (json/read-str (json/write-compact x)))
                    (= x (json/read-str (json/write-canonical x))))))))

;; ========================================================
;; Robustness: errors, never crashes
;; ========================================================

(defn- only-json-errors?
  "True when reading either succeeds or fails with the reader's own error."
  [s]
  (try (json/read-str s) true
       (catch #?(:clj Exception :cljs :default) e
         (contains? (ex-data e) :psosf/json-error))))

(deftest json-reader-never-crashes
  (is (check (prop/for-all [s (gen/one-of [gen-text
                                           (gen/fmap #(apply str %) (gen/vector (gen/elements ["{" "}" "[" "]" "\"" ":" "," "1" "null" "\\u" " " "-" "." "e" "88888888888888888888" "9007199254740992" "1e999"]) 0 60))])]
               (only-json-errors? s))))
  (is (only-json-errors? (apply str (repeat 100000 "["))) "deep nesting is refused, not a stack overflow")
  (is (only-json-errors? (apply str (repeat 100000 "{\"a\":"))) "deep objects too")
  ;; Found by coverage-guided fuzzing: an integer too large for 64 bits threw
  ;; a platform exception on the JVM and lost precision in JavaScript.
  (is (only-json-errors? (str (apply str (repeat 114 "8")) "[]")))
  (is (= 9007199254740991 (json/read-str "9007199254740991")) "the largest exact integer is read")
  (is (= -9007199254740991 (json/read-str "-9007199254740991")))
  (doseq [s ["9007199254740992" "-9007199254740992" "12345678901234567" "1e999" "-1e999"]]
    (is (= "Number out of range" (try (json/read-str s) nil
                                      (catch #?(:clj Exception :cljs :default) e (:psosf/json-error (ex-data e)))))
        s)))

(deftest csv-reader-never-crashes
  (is (check (prop/for-all [s gen-text]
               (try (vector? (csv/read-records s))
                    (catch #?(:clj Exception :cljs :default) e
                      (contains? (ex-data e) :psosf/csv-error)))))))

;; ========================================================
;; Mutated archives
;; ========================================================

(def base-entries
  {"manifest.json" "{\n  \"format\": \"psosf\",\n  \"format-version\": \"1.1\",\n  \"name\": \"Fuzz\",\n  \"sheets\": [\n    \"Accounts\"\n  ]\n}\n"
   "Accounts.csv" (str "Account identifier.,\"pebblestream:not-blank\nCustomer type.\",Balance.,pebblestream:fail\n"
                       "text,text,number,boolean\n,,,\nid,type,amount,negative\n"
                       "1,individual,435,psosf:=C2<0\n2,corporate,-400,psosf:=C3<0\n")
   "tests/t/test.json" "{\n  \"expect\": \"pass\"\n}\n"
   "tests/t/inputs/Accounts.csv" "id,type,amount\n1,individual,435\n"})

(def gen-mutation
  (gen/one-of
   [(gen/tuple (gen/return :insert) gen/nat gen-text)
    (gen/tuple (gen/return :delete) gen/nat (gen/choose 1 8))
    (gen/tuple (gen/return :duplicate) gen/nat (gen/choose 1 12))
    (gen/tuple (gen/return :truncate) gen/nat (gen/return nil))]))

(defn- mutate [s [op at arg]]
  (let [n (count s) i (if (zero? n) 0 (mod at (inc n)))]
    (case op
      :insert    (str (subs s 0 i) arg (subs s i))
      :delete    (str (subs s 0 i) (subs s (min n (+ i arg))))
      :duplicate (str (subs s 0 i) (subs s i (min n (+ i arg))) (subs s i))
      :truncate  (subs s 0 i))))

(def gen-mutated-entries
  (gen/let [path (gen/elements (vec (keys base-entries)))
            mutations (gen/vector gen-mutation 1 6)
            rename? (gen/frequency [[9 (gen/return false)] [1 (gen/return true)]])
            new-name gen-text]
    (let [entries (update base-entries path #(reduce mutate % mutations))]
      (if rename? (-> entries (dissoc path) (assoc new-name (get entries path))) entries))))

(deftest mutated-archives-are-classified-consistently
  (is (check (prop/for-all [entries gen-mutated-entries]
               (let [r (core/classify entries {:allowed-functions #{"SUM"}})]
                 (and (contains? #{:invalid :valid :compatible} (:level r))
                      (or (= :invalid (:level r))
                          ;; what passes writes back to an archive that classifies the same way
                          (= (:level r) (:level (core/classify (core/write-entries (:archive r)) {:allowed-functions #{"SUM"}}))))))))))

;; ========================================================
;; Corrupted ZIP containers
;; ========================================================

(def ^:private zip-bytes
  "A valid archive's ZIP bytes, as a vector of byte values 0-255."
  #?(:clj  (let [buf (java.io.ByteArrayOutputStream.)]
             (with-open [out (java.util.zip.ZipOutputStream. buf)]
               (doseq [[p text] (sort-by key base-entries)]
                 (.putNextEntry out (java.util.zip.ZipEntry. ^String p))
                 (.write out (.getBytes ^String text "UTF-8"))
                 (.closeEntry out)))
             (mapv #(bit-and % 0xff) (.toByteArray buf)))
     :cljs (vec (array-seq (psjs/zip (clj->js base-entries))))))

(def gen-corrupted-zip
  (gen/let [edits (gen/vector (gen/tuple gen/nat (gen/choose 0 255)) 1 12)
            cut   (gen/frequency [[3 (gen/return nil)] [1 gen/nat]])]
    (let [b (reduce (fn [b [at v]] (assoc b (mod at (count b)) v)) zip-bytes edits)]
      (if cut (subvec b 0 (mod cut (count b))) b))))

(defn- read-zip-bytes
  "Reads ZIP bytes the way each platform does: {:entries ... :errors [...]}."
  [bytes]
  #?(:clj  (let [f (java.io.File/createTempFile "fuzz" ".psosf")]
             (try
               (with-open [o (java.io.FileOutputStream. f)] (.write o (byte-array (map unchecked-byte bytes))))
               (archive/read-zip (str f))
               (finally (.delete f))))
     :cljs (js->clj (psjs/unzip (js/Uint8Array.from (clj->js bytes))) :keywordize-keys true)))

(deftest corrupted-zips-are-refused-cleanly
  (is (check (prop/for-all [bytes gen-corrupted-zip]
               (let [{:keys [entries errors]} (read-zip-bytes bytes)]
                 (or (seq errors)
                     ;; a corruption the ZIP format cannot detect: what was read
                     ;; is classified like any other archive
                     (contains? #{:invalid :valid :compatible}
                                (:level (core/classify (into {} (map (fn [[k v]] [(name k) v])) entries))))))))))

;; ========================================================
;; Diffs are patches: patch(a, diff(a, b)) reproduces b
;; ========================================================

(def ^:private diff-base
  {"manifest.json" "{\n  \"format\": \"psosf\",\n  \"format-version\": \"1.1\",\n  \"name\": \"Ledger\",\n  \"sheets\": [\n    \"Accounts\",\n    \"Totals\"\n  ]\n}\n"
   "Accounts.csv" (str "pebblestream:not-blank,,,\ntext,text,number,boolean\n,,,\nid,type,amount,negative\n"
                       (apply str (for [i (range 1 7)] (str i ",individual," (* 100 i) ",psosf:=C" (inc i) "<0\n"))))
   "Totals.csv" ",\ntext,number\n,\nlabel,total\nAll,psosf:=SUM(Accounts!C2:C7)\nFirst,psosf:=Accounts!$C$2\n"})

(defn- renumber
  "Rewrites each row's own-row formula (=C<n><0) for its current row, as
   Excel does when rows move."
  [rows]
  (vec (map-indexed (fn [i row]
                      (mapv #(if (and (= :formula (:kind %)) (re-find #"^=C\d+<0$" (:text %)))
                               (assoc % :text (str "=C" (+ i 2) "<0"))
                               %)
                            row))
                    rows)))

(def gen-edit
  (gen/one-of
   [(gen/tuple (gen/return :insert-row) gen/nat gen-safe-text)
    (gen/tuple (gen/return :delete-row) gen/nat (gen/return nil))
    (gen/tuple (gen/return :edit-cell) gen/nat gen-safe-text)
    (gen/tuple (gen/return :edit-formula) gen/nat (gen/elements ["=C2*2" "=SUM(C2:C3)" "=Totals!B2" "=$C$2" "=\"C5\"&C5"]))
    (gen/tuple (gen/return :add-column) gen/nat (gen/elements ["region" "note" "flag"]))
    (gen/tuple (gen/return :drop-column) gen/nat (gen/return nil))
    (gen/tuple (gen/return :swap-columns) gen/nat (gen/return nil))
    (gen/tuple (gen/return :retype) gen/nat (gen/elements ["text" "number" "boolean"]))
    (gen/tuple (gen/return :rename) gen/nat gen-safe-text)]))

(defn- apply-edit [archive [op n x]]
  (let [s (first (:sheets archive))
        rows (vec (:rows s)) cols (vec (:columns s))
        nr (count rows) nc (count cols)
        cell (fn [t] (if (string/starts-with? t "=") {:kind :formula :text t} {:kind :text :text t}))
        s' (case op
             :insert-row (let [i (mod n (inc nr))]
                           (assoc s :rows (vec (concat (subvec rows 0 i) [(vec (repeat nc {:kind :text :text x}))] (subvec rows i)))))
             :delete-row (if (pos? nr) (let [i (mod n nr)] (assoc s :rows (vec (concat (subvec rows 0 i) (subvec rows (inc i)))))) s)
             :edit-cell (if (pos? nr) (assoc-in s [:rows (mod n nr) (mod (quot n 7) nc)] {:kind :text :text x}) s)
             :edit-formula (if (pos? nr) (assoc-in s [:rows (mod n nr) (mod (quot n 7) nc)] (cell x)) s)
             :add-column (if (some #(= x (:header %)) cols)
                           s
                           (let [at (mod n (inc nc))]
                             (assoc s :columns (vec (concat (subvec cols 0 at) [{:header x :type "text" :annotation [] :style nil}] (subvec cols at)))
                                      :rows (mapv #(vec (concat (subvec % 0 at) [{:kind :text :text (str x (count %))}] (subvec % at))) rows))))
             :drop-column (if (> nc 1)
                            (let [at (mod n nc)]
                              (assoc s :columns (vec (concat (subvec cols 0 at) (subvec cols (inc at))))
                                       :rows (mapv #(vec (concat (subvec % 0 at) (subvec % (inc at)))) rows)))
                            s)
             :swap-columns (if (> nc 1)
                             (let [a (mod n nc) b (mod (inc n) nc)
                                   swap (fn [v] (assoc v a (v b) b (v a)))]
                               (assoc s :columns (swap cols) :rows (mapv swap rows)))
                             s)
             :retype (assoc-in s [:columns (mod n nc) :type] x)
             :rename s)]
    (cond-> (assoc archive :sheets (assoc (:sheets archive) 0 s'))
      (= op :rename) (assoc-in [:manifest "name"] (str "Ledger " x)))))

(deftest diffs-are-patches
  (let [a (:archive (core/read-entries diff-base))]
    (is (check (prop/for-all [edits (gen/vector gen-edit 0 8) shift? gen/boolean]
                 (let [b (reduce apply-edit a edits)
                       b (cond-> b shift? (update-in [:sheets 0 :rows] renumber))
                       ea (core/write-entries a)
                       eb (core/write-entries b)]
                   (and (or (seq (:errors (core/read-entries eb))) ; an edit can make b invalid
                            (= eb (diff/patch ea (diff/diff ea eb))))
                        (string? (diff/summary (diff/diff ea eb))))))))))

