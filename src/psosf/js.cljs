;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.js
  "The JavaScript adapter: psosf.api with plain JavaScript objects, plus ZIP
   reading and writing with fflate. Compiled to the npm package."
  (:refer-clojure :exclude [read])
  (:require [psosf.api :as api]
            [psosf.archive :as archive]
            [psosf.sign :as sign]
            ["fflate" :as fflate]))

(defn- ->clj [x] (js->clj x))
(defn- ->js [x] (clj->js x))

(defn classify
  "classify(entries, options?) -> result"
  ([entries] (classify entries #js {}))
  ([entries options] (->js (api/classify (->clj entries) (->clj (or options #js {}))))))

(defn read
  "read(entries) -> {archive, errors, warnings}"
  [entries]
  (->js (api/read (->clj entries))))

(defn write
  "write(archive) -> entries"
  [archive]
  (->js (api/write (->clj archive))))

(defn- err [code path message]
  (cond-> {"code" code "message" message} path (assoc "file" path)))

(defn unzip
  "unzip(bytes: Uint8Array, limits?) -> {entries, errors}

   Reads an archive into an entries object without touching the file system,
   with the same reader every platform uses (psosf.archive/read-zip-bytes):
   entries are checked against the central directory, size and compression
   limits are checked before each entry is decompressed, and each entry's
   size and CRC-32 are verified."
  ([bytes] (unzip bytes #js {}))
  ([bytes limits]
   (let [l (js->clj limits)
         lim (merge archive/default-limits
                    (cond-> {}
                      (get l "maxEntries")    (assoc :max-entries (get l "maxEntries"))
                      (get l "maxEntryBytes") (assoc :max-entry-bytes (get l "maxEntryBytes"))
                      (get l "maxTotalBytes") (assoc :max-total-bytes (get l "maxTotalBytes"))
                      (get l "maxRatio")      (assoc :max-ratio (get l "maxRatio"))))
         {:keys [entries errors]} (archive/read-zip-bytes bytes lim)]
     (->js {"entries" (or entries {})
            "errors" (mapv (fn [{:keys [code message file]}] (err (name code) file message)) errors)}))))

(defn zip
  "zip(entries) -> Uint8Array, entries written in path order."
  [entries]
  (let [m (js->clj entries)
        o #js {}]
    (doseq [[p text] (sort-by key m)]
      (aset o p (fflate/strToU8 text)))
    (fflate/zipSync o)))

(defn classify-zip
  "classifyZip(bytes, options?) -> result. Unzips, then classifies."
  ([bytes] (classify-zip bytes #js {}))
  ([bytes options]
   (let [^js u (unzip bytes)]
     (if (pos? (.-length (.-errors u)))
       (->js {"level" "invalid" "errors" (js->clj (.-errors u)) "warnings" [] "compatibility-errors" []})
       (classify (.-entries u) options)))))

;; ========================================================
;; Signatures
;; ========================================================

(defn- result->js [r]
  (letfn [(j [x] (cond (keyword? x) (name x)
                       (map? x) (into {} (for [[k v] x :when (some? v)] [(if (keyword? k) (name k) k) (j v)]))
                       (sequential? x) (mapv j x)
                       :else x))]
    (clj->js (j r))))

(defn verify
  "verify(entries, keys, options?) -> Promise<result>. keys is an array of key
   records, or a function from a key id to a key record (or a promise of
   one). options: receivedAt, approverCustody."
  ([entries keys] (verify entries keys #js {}))
  ([entries keys options]
   (let [resolve (if (fn? keys)
                   keys
                   (let [by-id (into {} (map (juxt #(get % "key-id") identity)) (js->clj keys))] by-id))
         opts    (js->clj (or options #js {}))]
     (.then (sign/verify-entries (js->clj entries)
                                 (cond-> {:resolve-key resolve}
                                   (get opts "receivedAt")      (assoc :received-at (get opts "receivedAt"))
                                   (get opts "approverCustody") (assoc :approver-custody (set (get opts "approverCustody")))))
            result->js))))

(defn sign
  "sign(entries, {privateKey, keyId, role, signer, signedAt}) -> Promise<entries>.
   privateKey is a WebCrypto Ed25519 CryptoKey, which may be non-extractable."
  [entries ^js options]
  (.then (sign/sign-entries (js->clj entries)
                            {:private-key (.-privateKey options)
                             :key-id      (.-keyId options)
                             :role        (.-role options)
                             :signer      (js->clj (.-signer options))
                             :signed-at   (or (.-signedAt options) (.toISOString (js/Date.)))})
         clj->js))

(defn- details [^js options]
  (cond-> {:key-id    (.-keyId options)
           :role      (.-role options)
           :signer    (js->clj (.-signer options))
           :signed-at (or (.-signedAt options) (.toISOString (js/Date.)))}
    (.-publicKey options) (assoc :public-key (.-publicKey options))))

(defn signing-message
  "signingMessage(entries, {keyId, role, signer, signedAt}) -> Promise<string>:
   the exact text to sign, for a key the library cannot hold. Sign its UTF-8
   bytes with Ed25519, then call attachSignature with the same details,
   including the same signedAt."
  [entries options]
  (sign/signing-message (js->clj entries) (details options)))

(defn attach-signature
  "attachSignature(entries, {keyId, role, signer, signedAt, publicKey?},
   signatureBase64) -> Promise<entries>. With publicKey (Base64, raw 32 bytes),
   the signature is checked first and the promise rejects if it does not verify."
  [entries options signature-base64]
  (.then (sign/attach-signature (js->clj entries) (details options) signature-base64) clj->js))

(defn diff
  "diff(entriesA, entriesB) -> the diff: a complete, versioned description of
   every change, as plain JSON data."
  [entries-a entries-b]
  (clj->js (api/diff (js->clj entries-a) (js->clj entries-b))))

(defn diff-zip
  "diffZip(bytesA, bytesB) -> the diff between two .psosf files' bytes."
  [bytes-a bytes-b]
  (let [^js a (unzip bytes-a) ^js b (unzip bytes-b)]
    (if (or (pos? (.-length (.-errors a))) (pos? (.-length (.-errors b))))
      (clj->js {"psosf-diff" 1 "identical" false "comparable" false
                "errors" {"from" (js->clj (.-errors a)) "to" (js->clj (.-errors b))} "files" {}})
      (diff (.-entries a) (.-entries b)))))

(defn summarize
  "summarize(diff, {maxRows?}) -> {summary, report}: the diff for people."
  ([d] (summarize d #js {}))
  ([d ^js options]
   (clj->js (api/summarize (js->clj d) (cond-> {} (.-maxRows options) (assoc "max-rows" (.-maxRows options)))))))

(defn patch
  "patch(entries, diff) -> entries: the diff applied to the archive it was
   made from. Throws when the archive isn't the one the diff expects."
  [entries d]
  (clj->js (api/patch (js->clj entries) (js->clj d))))

(defn parse-formula
  "parseFormula(formula, {names?, format?}) -> the formula's syntax tree.
   With format \"json\" (the default): {ok: true, ast} or {ok: false, error:
   {message, position}}, as plain JSON data. With format \"edn\": the EDN
   text of the result, as a string, for Clojure readers."
  ([formula-text] (parse-formula formula-text #js {}))
  ([formula-text ^js options]
   (let [opts (cond-> {} (.-names options) (assoc "names" (js->clj (.-names options))))]
     (case (or (.-format options) "json")
       "json" (clj->js (api/parse-formula formula-text opts))
       "edn" (api/parse-formula-edn formula-text opts)
       (throw (js/Error. (str "format must be \"json\" or \"edn\", not \"" (.-format options) "\".")))))))

(defn export-public-key
  "exportPublicKey(publicKey) -> Promise<string>: the Base64 of the raw 32
   bytes, the form registered with the Zen service."
  [public-key]
  (sign/raw-public-key public-key))

;; ---- PebbleScript: text and JSON Notation ----------------------------------

(defn text-to-notation
  "textToNotation(text) -> {ok: true, notation, warnings} or {ok: false, errors}.
   Textual PebbleScript (an annotation, one line per item) as JSON Notation."
  [text]
  (clj->js (api/text-to-notation text)))

(defn notation-to-text
  "notationToText(notation) -> {ok: true, text} or {ok: false, errors}. JSON
   Notation (one item, an array of items, or a JSON string of either) as
   canonical textual PebbleScript."
  [x]
  (let [v (if (string? x)
            (try (js->clj (js/JSON.parse x)) (catch :default e {::bad (.-message ^js e)}))
            (js->clj x))]
    (clj->js (if-let [m (and (map? v) (::bad v))]
               {"ok" false "errors" [{"message" (str "Not JSON: " m)}]}
               (api/notation-to-text v)))))

(defn notation-schema
  "notationSchema() -> the JSON Schema (2020-12) for JSON Notation."
  []
  (clj->js (api/notation-schema)))

;; ---- Dates and Excel serials -----------------------------------------------

(defn date-to-serial
  "dateToSerial(date, {\"date-system\"?}) -> {ok: true, serial, \"number-format\",
   \"fraction-digits\"} or {ok: false, error: {code, message}}: a PSOSF date
   field as the Excel serial nearest its value, with the number format that
   shows it as written."
  ([field] (date-to-serial field #js {}))
  ([field options]
   (clj->js (api/date-to-serial field (js->clj (or options #js {}))))))

(defn serial-to-date
  "serialToDate(serial, {\"date-system\"?, \"number-format\"?, \"fraction-digits\"?})
   -> {ok: true, date, rounded} or {ok: false, error: {code, message}}. The
   time is written unless the serial is exactly midnight, rounded to the
   second unless the cell's number format shows decimals of seconds or
   \"fraction-digits\" (0 to 9) asks for them."
  ([serial] (serial-to-date serial #js {}))
  ([serial options]
   (clj->js (api/serial-to-date serial (js->clj (or options #js {}))))))
