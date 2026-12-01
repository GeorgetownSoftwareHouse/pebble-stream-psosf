;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.sign
  "Signatures on PSOSF archives, as defined in the PSOSF specification.

   An archive's signatures.json holds a digest list (the SHA-256 of every
   other file, sorted by path) and Ed25519 signatures over messages that bind
   each signer, role and time to that list. Any change to the archive's
   content invalidates every signature.

     (verify-entries entries {:resolve-key f})
     (sign-entries entries {:private-key k ...})

   The digest list and the signature message are built here in portable code,
   so every implementation produces the same bytes. Hashing and Ed25519 use
   the JVM's built-in providers, or WebCrypto in JavaScript.

   Keys are resolved through a function the caller supplies, from a key id to
   a key record (string keys):

     {\"key-id\"        \"acme/users/a.mensah@acme.example/2026-11\"
      \"public-key\"    \"<Base64 of the raw 32-byte Ed25519 public key>\"
      \"owner\"         {\"kind\" \"human\" \"id\" \"a.mensah@acme.example\"}
      \"registered-at\" \"2026-11-02T14:00:00Z\"
      \"revoked-at\"    nil
      \"custody\"       \"device\"}

   custody records where the private key is held: \"device\", on the signer's
   own machine, or \"service\", held by the Zen service, which signs for the
   signed-in user. A record without it is treated as \"device\".

   On the JVM, verify-entries and sign-entries return their results; in
   JavaScript they return promises, using WebCrypto.

   This is the form WebCrypto exports (exportKey \"raw\"), and the form the
   Zen service returns for a key id."
  (:require [clojure.string :as string]
            [psosf.json :as json])
  #?(:clj (:import [java.security KeyFactory MessageDigest Signature]
                   [java.security.spec X509EncodedKeySpec]
                   [java.nio.charset StandardCharsets]
                   [java.util Base64])))

(def signatures-path "signatures.json")

;; ========================================================
;; The digest list and the signature message (portable)
;; ========================================================

(defn- utf8-compare
  "Compares two strings by their UTF-8 bytes, as the specification requires.
   Code-point order is the same as UTF-8 byte order."
  [a b]
  (let [cps (fn [s] (loop [i 0 out []]
                      (if (>= i (count s)) out
                          (let [cp #?(:clj (.codePointAt ^String s (int i))
                                      :cljr (if (and (< (inc i) (count s))
                                                     (Char/IsHighSurrogate ^String s (int i))
                                                     (Char/IsLowSurrogate ^String s (int (inc i))))
                                              (Char/ConvertToUtf32 ^String s (int i))
                                              (int (nth s i)))
                                      :cljs (.codePointAt s i))]
                            (recur (+ i (if (> cp 0xFFFF) 2 1)) (conj out cp))))))]
    ;; lexicographic: (compare v w) on vectors would compare lengths first
    (loop [[x & xs :as v] (cps a) [y & ys :as w] (cps b)]
      (cond (and (empty? v) (empty? w)) 0
            (empty? v) -1
            (empty? w) 1
            (not= x y) (compare x y)
            :else (recur xs ys)))))

(defn sort-paths [paths] (sort utf8-compare paths))

(defn digest-list-text
  "The digest list as text: one line per file, the lowercase hex SHA-256, two
   spaces and the path, sorted by path, each line ending in a line feed.
   digests maps path to hex digest."
  [digests]
  (apply str (for [p (sort-paths (keys digests))] (str (get digests p) "  " p "\n"))))

(defn message
  "The text a signature is made over, for a signature map with string keys
   and the archive's digest map."
  [{:strs [algorithm key-id role signer signed-at]} digests]
  (str "psosf-signature 1\n"
       "algorithm: " algorithm "\n"
       "key-id: " key-id "\n"
       "role: " role "\n"
       "signer-kind: " (get signer "kind") "\n"
       "signer-id: " (get signer "id") "\n"
       (when-let [m (get signer "model")] (str "signer-model: " m "\n"))
       "signed-at: " signed-at "\n"
       "digests:\n"
       (digest-list-text digests)))

;; ========================================================
;; Hashing and Ed25519 (JVM)
;; ========================================================

#?(:clj
   (do
     (defn- utf8 ^bytes [^String s] (.getBytes s StandardCharsets/UTF_8))

     (defn sha-256-hex
       "Lowercase hex SHA-256 of a string's UTF-8 bytes."
       [^String s]
       (let [d (.digest (MessageDigest/getInstance "SHA-256") (utf8 s))]
         (apply str (map #(format "%02x" (bit-and % 0xff)) d))))

     (defn digests
       "The digest map {path hex} of every entry except signatures.json."
       [entries]
       (into {} (for [[p text] entries :when (not= p signatures-path)] [p (sha-256-hex text)])))

     (defn archive-digest
       "The SHA-256 of the digest list, identifying the archive's content."
       [entries]
       (sha-256-hex (digest-list-text (digests entries))))

     (def ^:private x509-prefix
       ;; The DER header that wraps a raw 32-byte Ed25519 public key.
       (byte-array (map unchecked-byte [0x30 0x2a 0x30 0x05 0x06 0x03 0x2b 0x65 0x70 0x03 0x21 0x00])))

     (defn public-key
       "A JVM PublicKey from the Base64 of a raw 32-byte Ed25519 key."
       [^String raw-base64]
       (let [raw (.decode (Base64/getDecoder) raw-base64)]
         (when (not= 32 (alength raw)) (throw (ex-info "An Ed25519 public key is 32 bytes" {})))
         (.generatePublic (KeyFactory/getInstance "Ed25519")
                          (X509EncodedKeySpec. (byte-array (concat x509-prefix raw))))))
))

;; ========================================================
;; Hashing and Ed25519 (.NET): BouncyCastle, as .NET has no Ed25519
;; ========================================================

;; ClojureCLR finds classes only in assemblies already loaded, so load
;; BouncyCastle before the forms below name its classes.
#?(:cljr (assembly-load "BouncyCastle.Cryptography"))

#?(:cljr
   (do
     (defn- utf8 [^String s] (.GetBytes (System.Text.UTF8Encoding. false) s))

     (defn sha-256-hex
       "Lowercase hex SHA-256 of a string's UTF-8 bytes."
       [^String s]
       (.ToLowerInvariant (Convert/ToHexString (System.Security.Cryptography.SHA256/HashData (utf8 s)))))

     (defn digests
       "The digest map {path hex} of every entry except signatures.json."
       [entries]
       (into {} (for [[p text] entries :when (not= p signatures-path)] [p (sha-256-hex text)])))

     (defn archive-digest
       "The SHA-256 of the digest list, identifying the archive's content."
       [entries]
       (sha-256-hex (digest-list-text (digests entries))))

     (defn- raw-bytes [^String b64 n what]
       (let [raw (Convert/FromBase64String b64)]
         (when (not= n (alength raw)) (throw (ex-info (str "An Ed25519 " what " is " n " bytes") {})))
         raw))

     (defn public-key
       "A BouncyCastle Ed25519 public key from the Base64 of its raw 32 bytes."
       [^String raw-base64]
       (Org.BouncyCastle.Crypto.Parameters.Ed25519PublicKeyParameters. (raw-bytes raw-base64 32 "public key") 0))

     (defn raw-public-key
       "The Base64 of the raw 32 bytes of a public key, as stored in a key record."
       [k]
       (Convert/ToBase64String (.GetEncoded k)))

     (defn private-key
       "A BouncyCastle Ed25519 private key from the Base64 of its raw 32-byte seed."
       [^String seed-base64]
       (Org.BouncyCastle.Crypto.Parameters.Ed25519PrivateKeyParameters. (raw-bytes seed-base64 32 "private key seed") 0))

     (defn- ed25519-verify? [k ^String text ^String sig-base64]
       (try
         (let [v (Org.BouncyCastle.Crypto.Signers.Ed25519Signer.)
               m (utf8 text)]
           (.Init v false k)
           (.BlockUpdate v m 0 (alength m))
           (.VerifySignature v (Convert/FromBase64String sig-base64)))
         (catch Exception _ false)))

     (defn- ed25519-sign ^String [k ^String text]
       (let [s (Org.BouncyCastle.Crypto.Signers.Ed25519Signer.)
             m (utf8 text)]
         (.Init s true k)
         (.BlockUpdate s m 0 (alength m))
         (Convert/ToBase64String (.GenerateSignature s))))

     (defn generate-key-pair
       "A new Ed25519 key pair: {\"private-key\" seed, \"public-key\" raw}, each Base64."
       []
       (let [k (Org.BouncyCastle.Crypto.Parameters.Ed25519PrivateKeyParameters. (Org.BouncyCastle.Security.SecureRandom.))]
         {"private-key" (Convert/ToBase64String (.GetEncoded k))
          "public-key"  (Convert/ToBase64String (.GetEncoded (.GeneratePublicKey k)))}))))

;; Babashka cannot resolve the JCA key classes, even as type hints, so these
;; three have an unhinted version for babashka and a hinted one for the JVM,
;; where reflection would fail at run time in a native image.
#?(:bb
   (defn raw-public-key [k]
     (.encodeToString (Base64/getEncoder) (byte-array (drop 12 (.getEncoded k)))))
   :clj
   (defn raw-public-key
     "The Base64 of the raw 32 bytes of a JVM Ed25519 PublicKey, as stored in a key record."
     [^java.security.PublicKey k]
     (.encodeToString (Base64/getEncoder) (byte-array (drop 12 (.getEncoded k))))))

#?(:bb
   (defn- ed25519-verify? [k ^String text ^String sig-base64]
     (try
       (let [v (doto (Signature/getInstance "Ed25519") (.initVerify k) (.update (utf8 text)))]
         (.verify v (.decode (Base64/getDecoder) sig-base64)))
       (catch Exception _ false)))
   :clj
   (defn- ed25519-verify? [^java.security.PublicKey k ^String text ^String sig-base64]
     (try
       (let [v (doto (Signature/getInstance "Ed25519") (.initVerify k) (.update (utf8 text)))]
         (.verify v (.decode (Base64/getDecoder) sig-base64)))
       (catch Exception _ false))))

#?(:bb
   (defn- ed25519-sign ^String [k ^String text]
     (let [s (doto (Signature/getInstance "Ed25519") (.initSign k) (.update (utf8 text)))]
       (.encodeToString (Base64/getEncoder) (.sign s))))
   :clj
   (defn- ed25519-sign ^String [^java.security.PrivateKey k ^String text]
     (let [s (doto (Signature/getInstance "Ed25519") (.initSign k) (.update (utf8 text)))]
       (.encodeToString (Base64/getEncoder) (.sign s)))))

;; ========================================================
;; Verifying: the rules (portable)
;; ========================================================

(defn- revoked?
  "A key revoked at or before the time the archive was received (or, when
   that time is unknown, revoked at all) cannot vouch for a signature.
   Times are ISO 8601 UTC strings."
  [record received-at]
  (when-let [r (get record "revoked-at")]
    (or (nil? received-at) (>= (compare received-at r) 0))))

(defn- precheck
  "Every check on a signature except the cryptographic one. Returns the
   reason it is invalid, or nil when only the Ed25519 check remains."
  [{:strs [algorithm key-id role signer]} record {:keys [received-at approver-custody]}]
  (cond
    (not= "ed25519" algorithm) (str "Unsupported algorithm " (pr-str algorithm) ".")
    (not (#{"author" "approver"} role)) (str "Unknown role " (pr-str role) ".")
    (nil? record) (str "No public key is known for " (pr-str key-id) ".")
    (revoked? record received-at) (str "The key was revoked at " (get record "revoked-at") ".")
    (and (get-in record ["owner" "id"]) (not= (get-in record ["owner" "id"]) (get signer "id")))
    (str "The signer " (pr-str (get signer "id")) " is not the key's owner, " (pr-str (get-in record ["owner" "id"])) ".")
    (and (= "approver" role) (seq approver-custody)
         (not (contains? (set approver-custody) (get record "custody" "device"))))
    (str "An approver's key must be held with custody " (string/join " or " (sort approver-custody))
         "; this key's custody is " (get record "custody" "device") ".")))

(defn- parse-signatures
  "signatures.json as data, or {:error finding}."
  [text]
  (let [doc (try (json/read-str text) (catch #?(:clj Exception :cljr Exception :cljs :default) e {::error (ex-message e)}))]
    (cond
      (::error doc)
      {:error {:code :bad-signatures :message (str "signatures.json is not valid JSON: " (::error doc))}}
      (not (and (map? doc) (= "psosf-signatures" (get doc "format")) (= "1" (get doc "format-version"))
                (vector? (get doc "digests")) (vector? (get doc "signatures"))))
      {:error {:code :bad-signatures :message "signatures.json is not in the PSOSF signatures format, version 1."}}
      :else {:doc doc})))

(defn- compare-digests [doc actual]
  (let [recorded (into {} (for [{:strs [path sha-256]} (get doc "digests")] [path sha-256]))
        changed  (sort-paths (for [[p d] recorded :when (and (contains? actual p) (not= d (get actual p)))] p))
        added    (sort-paths (remove recorded (keys actual)))
        removed  (sort-paths (remove actual (keys recorded)))]
    {:match (and (empty? changed) (empty? added) (empty? removed))
     :changed (vec changed) :added (vec added) :removed (vec removed)}))

(defn- result-of [sig record reason]
  (cond-> {:key-id (get sig "key-id") :role (get sig "role") :signer (get sig "signer")
           :signed-at (get sig "signed-at") :valid (nil? reason)}
    record (assoc :custody (get record "custody" "device"))
    reason (assoc :reason reason)))

(defn- summarize [digests results]
  {:status     (if (and (:match digests) (seq results) (every? :valid results)) :verified :failed)
   :digests    digests
   :signatures (vec results)
   :errors     (cond-> []
                 (not (:match digests)) (conj {:code :content-changed :message "The archive's files differ from those that were signed."})
                 (empty? results) (conj {:code :no-signatures :message "signatures.json holds no signatures."}))})

(def ^:private unsigned {:status :unsigned :signatures [] :errors []})

(defn- failed [finding] {:status :failed :signatures [] :errors [finding]})

#?(:cljs nil
   :default
   (defn verify-entries
     "Verifies an archive's signatures. Options:
        :resolve-key       key id -> key record, or nil when unknown (required)
        :received-at       ISO 8601 UTC time the archive was received; a key
                           revoked after this time still vouches for it
        :approver-custody  custodies an approver's key may have, e.g.
                           #{\"device\"}; any custody when absent
      Returns
        {:status     :unsigned | :verified | :failed
         :digests    {:match bool :changed [...] :added [...] :removed [...]}
         :signatures [{:key-id :role :signer :signed-at :custody :valid :reason}]
         :errors     [...]}
      :verified means the files are exactly those signed and every signature
      is valid. Signatures are never removed, whatever the result."
     [entries {:keys [resolve-key] :as opts}]
     (if-not (contains? entries signatures-path)
       unsigned
       (let [{:keys [doc error]} (parse-signatures (get entries signatures-path))]
         (if error
           (failed error)
           (let [actual (digests entries)]
             (summarize (compare-digests doc actual)
                        (for [sig (get doc "signatures")
                              :let [record (some-> (get sig "key-id") resolve-key)
                                    reason (or (precheck sig record opts)
                                               (when-not (ed25519-verify? (public-key (get record "public-key"))
                                                                          (message sig actual) (str (get sig "signature")))
                                                 "The signature does not match the archive's content."))]]
                          (result-of sig record reason)))))))))

#?(:clj
   (do
     (def ^:private pkcs8-prefix
       ;; The DER header that wraps a raw 32-byte Ed25519 private key seed.
       (byte-array (map unchecked-byte [0x30 0x2e 0x02 0x01 0x00 0x30 0x05 0x06 0x03 0x2b 0x65 0x70 0x04 0x22 0x04 0x20])))

     (defn private-key
       "A JVM PrivateKey from the Base64 of a raw 32-byte Ed25519 seed, for
        callers (Python, C) that hold the key as bytes."
       [^String seed-base64]
       (let [seed (.decode (Base64/getDecoder) seed-base64)]
         (when (not= 32 (alength seed)) (throw (ex-info "An Ed25519 private key seed is 32 bytes" {})))
         (.generatePrivate (KeyFactory/getInstance "Ed25519")
                           (java.security.spec.PKCS8EncodedKeySpec. (byte-array (concat pkcs8-prefix seed))))))

     (defn generate-key-pair
       "A new Ed25519 key pair: {\"private-key\" seed, \"public-key\" raw}, each Base64."
       []
       (let [kp (.generateKeyPair (java.security.KeyPairGenerator/getInstance "Ed25519"))]
         {"private-key" (.encodeToString (Base64/getEncoder) (byte-array (take-last 32 (.getEncoded (.getPrivate kp)))))
          "public-key"  (raw-public-key (.getPublic kp))}))))

;; ========================================================
;; Signing
;; ========================================================

(defn- signatures-doc
  "signatures.json with the digest list of actual, the signatures already
   present, and one more."
  [actual existing sig]
  {"format" "psosf-signatures" "format-version" "1"
   "digests" (mapv (fn [p] {"path" p "sha-256" (get actual p)}) (sort-paths (keys actual)))
   "signatures" (conj (vec (get existing "signatures")) sig)})

(defn- unsigned-signature [{:keys [key-id role signer signed-at]}]
  {"algorithm" "ed25519" "key-id" key-id "role" role
   "signer" (into {} (remove (comp nil? val) signer)) "signed-at" signed-at})

(defn- with-signature
  "The entries with a completed signature added to signatures.json."
  [entries actual sig]
  (let [existing (when-let [t (get entries signatures-path)] (json/read-str t))]
    (assoc entries signatures-path (json/write-canonical (signatures-doc actual existing sig)))))

(def ^:private signature-mismatch
  "The signature does not verify against the signing message and public key given.")

#?(:cljs nil
   :default
   (do
     (defn signing-message
       "Signing in two steps, for a key the library cannot hold (a key service,
        a hardware key, the Zen service): the exact text to sign. Sign its UTF-8
        bytes with Ed25519, then pass the Base64 signature to attach-signature
        with the same details. details: :key-id :role :signer :signed-at."
       [entries details]
       (message (unsigned-signature details) (digests entries)))

     (defn attach-signature
       "Adds a signature made over (signing-message entries details). When
        :public-key (Base64, raw 32 bytes) is given in details, the signature
        is checked first and refused if it does not verify."
       [entries details signature-base64]
       (let [actual (digests entries)
             sig    (unsigned-signature details)]
         (when-let [pk (:public-key details)]
           (when-not (ed25519-verify? (public-key pk) (message sig actual) signature-base64)
             (throw (ex-info signature-mismatch {:psosf/error :signature-mismatch}))))
         (with-signature entries actual (assoc sig "signature" signature-base64))))

     (defn sign-entries
       "Adds a signature to an archive, returning the new entries. Every other
        file must already be in its final form; signing never changes them. An
        existing signatures.json keeps its signatures, so an approver signs an
        archive the author has already signed.
          :private-key  an Ed25519 private key: see private-key
          :key-id       the key's id, as registered
          :role         \"author\" or \"approver\"
          :signer       {\"kind\" \"human\"|\"agent\" \"id\" ... \"model\" ...}
          :signed-at    ISO 8601 UTC time"
       [entries {:keys [private-key] :as details}]
       (attach-signature entries (dissoc details :public-key)
                         (ed25519-sign private-key (signing-message entries details))))))

;; ========================================================
;; JavaScript: WebCrypto, returning promises
;; ========================================================

#?(:cljs
   (do
     (defn- subtle [] (.-subtle js/crypto))
     (defn- utf8 [s] (.encode (js/TextEncoder.) s))
     (defn- hex [buf] (apply str (map #(.padStart (.toString % 16) 2 "0") (array-seq (js/Uint8Array. buf)))))
     (defn- base64->bytes [s] (js/Uint8Array.from (js/atob s) #(.charCodeAt % 0)))
     (defn- bytes->base64 [buf] (js/btoa (apply str (map char (array-seq (js/Uint8Array. buf))))))

     (defn sha-256-hex
       "A promise of the lowercase hex SHA-256 of a string's UTF-8 bytes."
       [s]
       (.then (.digest (subtle) "SHA-256" (utf8 s)) hex))

     (defn digests
       "A promise of the digest map {path hex} of every entry except signatures.json."
       [entries]
       (let [paths (vec (remove #{signatures-path} (keys entries)))]
         (.then (js/Promise.all (clj->js (map #(sha-256-hex (get entries %)) paths)))
                (fn [hexes] (zipmap paths (js->clj hexes))))))

     (defn raw-public-key
       "A promise of the Base64 of a CryptoKey public key's raw 32 bytes, as
        registered with the Zen service."
       [public-key]
       (.then (.exportKey (subtle) "raw" public-key) bytes->base64))

     (defn- ed25519-verify [raw-base64 text sig-base64]
       (-> (.importKey (subtle) "raw" (base64->bytes raw-base64) #js {:name "Ed25519"} false #js ["verify"])
           (.then (fn [k] (.verify (subtle) #js {:name "Ed25519"} k (base64->bytes sig-base64) (utf8 text))))
           (.catch (fn [_] false))))

     (defn verify-entries
       "A promise of the same result as the JVM's verify-entries. :resolve-key
        may return a key record or a promise of one."
       [entries {:keys [resolve-key] :as opts}]
       (if-not (contains? entries signatures-path)
         (js/Promise.resolve unsigned)
         (let [{:keys [doc error]} (parse-signatures (get entries signatures-path))]
           (if error
             (js/Promise.resolve (failed error))
             (.then (digests entries)
                    (fn [actual]
                      (let [checks (for [sig (get doc "signatures")]
                                     (-> (js/Promise.resolve (some-> (get sig "key-id") resolve-key))
                                         (.then (fn [record]
                                                  (let [record (if (object? record) (js->clj record) record)]
                                                    (if-let [reason (precheck sig record opts)]
                                                      (result-of sig record reason)
                                                      (.then (ed25519-verify (get record "public-key") (message sig actual)
                                                                             (str (get sig "signature")))
                                                             (fn [ok] (result-of sig record (when-not ok "The signature does not match the archive's content."))))))))))]
                        (.then (js/Promise.all (clj->js checks))
                               (fn [results] (summarize (compare-digests doc actual) (vec results)))))))))))

     (defn signing-message
       "A promise of the exact text to sign, for signing in two steps. Sign its
        UTF-8 bytes with Ed25519, then call attach-signature with the same
        details."
       [entries details]
       (.then (digests entries) #(message (unsigned-signature details) %)))

     (defn attach-signature
       "A promise of the entries with a signature added. When :public-key
        (Base64, raw 32 bytes) is given in details, the signature is checked
        first, and the promise rejects if it does not verify."
       [entries details signature-base64]
       (.then (digests entries)
              (fn [actual]
                (let [sig (unsigned-signature details)
                      done #(with-signature entries actual (assoc sig "signature" signature-base64))]
                  (if-let [pk (:public-key details)]
                    (.then (ed25519-verify pk (message sig actual) signature-base64)
                           (fn [ok] (if ok (done) (throw (ex-info signature-mismatch {:psosf/error :signature-mismatch})))))
                    (done))))))

     (defn sign-entries
       "A promise of the entries with a signature added. :private-key is a
        WebCrypto Ed25519 CryptoKey, which may be non-extractable."
       [entries {:keys [private-key] :as details}]
       (-> (signing-message entries details)
           (.then #(.sign (subtle) #js {:name "Ed25519"} private-key (utf8 %)))
           (.then #(attach-signature entries (dissoc details :public-key) (bytes->base64 %)))))))
