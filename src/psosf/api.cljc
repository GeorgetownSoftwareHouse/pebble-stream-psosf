;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.api
  "The cross-language contract. Every function takes and returns JSON-shaped
   data only: maps with string keys, vectors, strings, numbers, booleans and
   nil, with no keywords. Language adapters (JavaScript, Python, .NET, the
   command line) pass this data across their boundary unchanged.

   Keys are kebab-case, as in PSOSF's own JSON files.

   classify  entries [options] -> {\"level\" \"invalid\"|\"valid\"|\"compatible\",
                                    \"errors\" [...], \"warnings\" [...],
                                    \"compatibility-errors\" [...], \"archive\" {...}}
   read      entries           -> {\"archive\" {...}, \"errors\" [...], \"warnings\" [...]}
   write     archive           -> entries
   diff      entries entries   -> diff (complete and versioned; see psosf.diff)
   summarize diff [options]    -> {\"summary\" \"...\", \"details\" \"...\", \"report\" [\"...\"]}
   patch     entries diff      -> entries
   parse-formula formula [options] -> {\"ok\" true, \"ast\" {...}} | {\"ok\" false, \"error\" {...}}
   parse-formula-edn formula [options] -> the same result as EDN text
   text-to-notation text  -> {\"ok\" true, \"notation\" [...], \"warnings\" [...]}
                           | {\"ok\" false, \"errors\" [{\"line\", \"message\"}]}
   notation-to-text notation -> {\"ok\" true, \"text\" \"...\"}
                           | {\"ok\" false, \"errors\" [{\"item\"?, \"message\"}]}
   notation-schema        -> the JSON Schema of PebbleScript JSON Notation
   date-to-serial date [options] -> {\"ok\" true, \"serial\", \"number-format\", \"fraction-digits\"}
                           | {\"ok\" false, \"error\" {\"code\", \"message\"}}
   serial-to-date serial [options] -> {\"ok\" true, \"date\", \"rounded\"}
                           | {\"ok\" false, \"error\" {\"code\", \"message\"}}

   entries is a map of archive path to file text. options may hold
   \"allowed-functions\", a list of function names.

   classify-json and friends take and return JSON text, for adapters that
   cross a C or process boundary."
  (:refer-clojure :exclude [read])
  (:require [clojure.string :as string]
            [psosf.archive]
            #?(:clj [psosf.sign] :cljr [psosf.sign])
            [psosf.core :as core]
            [psosf.diff :as diff]
            [psosf.date :as date]
            [psosf.formula :as formula]
            [psosf.json :as json]
            [pebblestream.directives.notation :as notation]))

;; ========================================================
;; Clojure data -> JSON-shaped data
;; ========================================================

(defn- ->name [k] (if (keyword? k) (name k) k))

(defn- finding [m]
  (into {} (for [[k v] m :when (some? v)] [(name k) (->name v)])))

(defn- cell->json [{:keys [kind text]}] {"kind" (name kind) "text" text})

(defn- sheet->json [{:keys [name columns rows]}]
  {"name"    name
   "columns" (mapv (fn [{:keys [header type annotation style]}]
                     {"header"     header
                      "type"       type
                      "annotation" (mapv (fn [{:keys [kind text]}] {"kind" (clojure.core/name kind) "text" text}) annotation)
                      "style"      style})
                   columns)
   "rows"    (mapv #(mapv cell->json %) rows)})

(defn- archive->json [{:keys [version manifest sheets tests signatures]}]
  {"version"    version
   "manifest"   manifest
   "sheets"     (mapv sheet->json sheets)
   "tests"      (into {} (for [[t {:keys [json inputs expected]}] tests]
                           [t {"json" json "inputs" inputs "expected" expected}]))
   "signatures" signatures})

;; ========================================================
;; JSON-shaped data -> Clojure data
;; ========================================================

(defn- json->cell [{:strs [kind text]}] {:kind (keyword kind) :text (or text "")})

(defn- json->sheet [{:strs [name columns rows]}]
  {:name    name
   :columns (mapv (fn [{:strs [header type annotation style]}]
                    {:header     header
                     :type       type
                     :annotation (mapv (fn [{:strs [kind text]}] {:kind (keyword kind) :text text}) annotation)
                     :style      style})
                  columns)
   :rows    (mapv #(mapv json->cell %) rows)})

(defn- json->archive [{:strs [version manifest sheets tests signatures]}]
  {:version    version
   :manifest   manifest
   :sheets     (mapv json->sheet sheets)
   :tests      (into {} (for [[t {:strs [json inputs expected]}] tests]
                          [t {:json json :inputs inputs :expected expected}]))
   :signatures signatures})

;; ========================================================
;; The contract
;; ========================================================

(defn classify
  ([entries] (classify entries {}))
  ([entries options]
   (let [allowed (get options "allowed-functions")
         r       (core/classify entries (cond-> {} (some? allowed) (assoc :allowed-functions (set (map string/upper-case allowed)))))]
     {"level"             (name (:level r))
      "errors"            (mapv finding (:errors r))
      "warnings"          (mapv finding (:warnings r))
      "compatibility-errors" (mapv finding (:compatibility-errors r))
      "archive"           (archive->json (:archive r))})))

(defn read [entries]
  (let [{:keys [archive errors warnings]} (core/read-entries entries)]
    {"archive"  (archive->json archive)
     "errors"   (mapv finding errors)
     "warnings" (mapv finding warnings)}))

(defn write [archive] (core/write-entries (json->archive archive)))

;; JSON text in and out, for C ABI and command-line adapters.

(defn classify-json
  "{\"entries\": {...}, \"options\": {...}} -> result, as JSON text."
  [text]
  (let [{:strs [entries options]} (json/read-str text)]
    (json/write-compact (classify entries (or options {})))))

#?(:cljs nil
   :default
   (defn classify-file
     "Reads and classifies a .psosf file (JVM). Same result shape as classify;
      an archive that cannot be read is reported as invalid."
     ([path] (classify-file path {}))
     ([path options]
      (let [{:keys [entries errors]} (psosf.archive/read-zip path)]
        (if (seq errors)
          {"level" "invalid" "errors" (mapv finding errors) "warnings" [] "compatibility-errors" []}
          (classify entries options))))))

#?(:cljs nil
   :default
   (do
     (defn- ->json-shape
       "Keywords to strings, nil values dropped, throughout."
       [x]
       (cond (keyword? x) (name x)
             (map? x) (into {} (for [[k v] x :when (some? v)] [(if (keyword? k) (name k) k) (->json-shape v)]))
             (sequential? x) (mapv ->json-shape x)
             :else x))

     (defn- signing-details [{:strs [key-id role signer signed-at public-key]}]
       (cond-> {:key-id key-id :role role :signer signer :signed-at signed-at}
         public-key (assoc :public-key public-key)))

     (defn verify-json
       "{\"entries\", \"keys\": [key records], \"received-at\"?, \"approver-custody\"?}
        -> verification result, as JSON text. See psosf.sign."
       [text]
       (let [{:strs [entries keys received-at approver-custody]} (json/read-str text)
             by-id (into {} (map (juxt #(get % "key-id") identity)) keys)]
         (json/write-compact
          (->json-shape (psosf.sign/verify-entries entries (cond-> {:resolve-key by-id}
                                                              received-at (assoc :received-at received-at)
                                                              approver-custody (assoc :approver-custody (set approver-custody))))))))

     (defn signing-message-json
       "{\"entries\", \"key-id\", \"role\", \"signer\", \"signed-at\"} -> {\"message\"}:
        the exact text to sign, for signing in two steps."
       [text]
       (let [req (json/read-str text)]
         (json/write-compact {"message" (psosf.sign/signing-message (get req "entries") (signing-details req))})))

     (defn attach-signature-json
       "{\"entries\", \"key-id\", \"role\", \"signer\", \"signed-at\", \"signature\",
         \"public-key\"?} -> {\"entries\"}. With public-key, a signature that does
        not verify is refused."
       [text]
       (let [req (json/read-str text)]
         (json/write-compact {"entries" (psosf.sign/attach-signature (get req "entries") (signing-details req)
                                                                     (get req "signature"))})))

     (defn sign-json
       "{\"entries\", \"private-key\" (Base64 raw 32-byte seed), \"key-id\", \"role\",
         \"signer\", \"signed-at\"} -> {\"entries\"}."
       [text]
       (let [req (json/read-str text)]
         (json/write-compact {"entries" (psosf.sign/sign-entries (get req "entries")
                                                                 (assoc (signing-details (dissoc req "public-key"))
                                                                        :private-key (psosf.sign/private-key (get req "private-key"))))})))

     (defn generate-key-json
       "{} -> {\"private-key\", \"public-key\"}: a new Ed25519 key pair, each as the
        Base64 of its raw 32 bytes. For callers without their own key generator."
       [_]
       (json/write-compact (psosf.sign/generate-key-pair)))

     (defn classify-file-json
       "{\"path\", \"options\"?} -> classify result, as JSON text."
       [text]
       (let [{:strs [path options]} (json/read-str text)]
         (json/write-compact (classify-file path (or options {})))))

     (defn read-file-json
       "{\"path\"} -> {\"entries\", \"errors\"}: a .psosf file read as hostile input."
       [text]
       (let [{:keys [entries errors]} (psosf.archive/read-zip (get (json/read-str text) "path"))]
         (json/write-compact {"entries" (or entries {}) "errors" (->json-shape (vec errors))})))

     (defn write-file-json
       "{\"path\", \"entries\"} -> {}: writes entries to a .psosf file."
       [text]
       (let [{:strs [path entries]} (json/read-str text)]
         (psosf.archive/write-zip path entries)
         "{}"))))

(defn diff
  "The diff between two archives, as JSON-shaped data: a complete, versioned
   description of every change. Pass it to summarize for people, or to patch
   to apply it. See psosf.diff."
  [entries-a entries-b]
  (diff/diff entries-a entries-b))

(defn summarize
  "A diff for people:
     \"summary\"  one paragraph
     \"details\"  Markdown: which formulas, data, directives and columns changed,
                 to what, and where, by cell address (input worksheets give the
                 affected row numbers)
     \"report\"   compact lines, one per change
   \"max-rows\" caps each section (default 50 for details, 20 for the report)."
  ([d] (summarize d {}))
  ([d {:strs [max-rows]}]
   {"summary" (diff/summary d)
    "details" (string/join "\n" (diff/details d (or max-rows 50)))
    "report" (diff/report d (or max-rows 20))}))

(defn patch
  "Applies a diff to the archive it was made from: the patched entries. Throws
   when the archive isn't the one the diff expects."
  [entries d]
  (diff/patch entries d))

(defn diff-json
  "{\"from\": entries, \"to\": entries} -> the diff, as JSON text."
  [text]
  (let [{:strs [from to]} (json/read-str text)]
    (json/write-compact (diff from to))))

(defn summarize-json
  "{\"diff\": diff, \"options\"?: {\"max-rows\"}} -> {\"summary\", \"report\"}, as JSON text."
  [text]
  (let [{:strs [options] :as req} (json/read-str text)]
    (json/write-compact (summarize (get req "diff") (or options {})))))

(defn patch-json
  "{\"entries\": entries, \"diff\": diff} -> {\"entries\"}, as JSON text."
  [text]
  (let [{:strs [entries] :as req} (json/read-str text)]
    (json/write-compact {"entries" (patch entries (get req "diff"))})))

#?(:cljs nil
   :default
   (defn diff-files-json
     "{\"from\": path, \"to\": path} -> the diff, as JSON text. Each .psosf file
      is read as untrusted input."
     [text]
     (let [{:strs [from to]} (json/read-str text)
           a (psosf.archive/read-zip from)
           b (psosf.archive/read-zip to)
           errs (fn [es] (mapv #(cond-> {"code" (name (:code %)) "message" (:message %)} (:file %) (assoc "file" (:file %))) es))]
       (json/write-compact
        (if (or (seq (:errors a)) (seq (:errors b)))
          {"psosf-diff" diff/format-version "identical" false "comparable" false
           "errors" {"from" (errs (:errors a)) "to" (errs (:errors b))} "files" {}}
          (diff (:entries a) (:entries b)))))))

(defn- formula-options [{:strs [names]}]
  (cond-> {} (seq names) (assoc :names names)))

(defn parse-formula
  "Parses an Excel formula (text beginning with =) into its syntax tree, as
   JSON-shaped data: {\"ok\" true, \"ast\" node} or {\"ok\" false, \"error\"
   {\"message\", \"position\"}}. Node types and keyword values are strings
   (\"binary\", \"cell\"); numbers keep their exact text. options may hold
   \"names\", a map of name to formula text, to resolve named formulas."
  ([formula-text] (parse-formula formula-text {}))
  ([formula-text options]
   (let [{:keys [ast error]} (formula/parse formula-text (formula-options options))]
     (if error
       {"ok" false "error" (formula/->json-data error)}
       {"ok" true "ast" (formula/->json-data ast)}))))

(defn parse-formula-edn
  "Parses an Excel formula into its syntax tree, as EDN text: exactly what
   psosf.formula/parse returns, {:ast node} or {:error {:message :position}},
   with keywords kept. Keys follow a fixed order, so the text is identical on
   every platform. options may hold \"names\", as for parse-formula."
  ([formula-text] (parse-formula-edn formula-text {}))
  ([formula-text options]
   (formula/write-edn (formula/parse formula-text (formula-options options)))))

(defn parse-formula-json
  "{\"formula\", \"names\"?, \"format\"?} -> JSON text. With \"format\" \"json\" (the
   default), the result of parse-formula. With \"format\" \"edn\", {\"ok\", \"edn\"},
   where \"edn\" holds the EDN text of parse-formula-edn: EDN can't travel as a
   JSON response itself, and a bare {\"error\"} response means the call failed,
   which a formula with a syntax error is not."
  [text]
  (let [{:strs [formula format] :as req} (json/read-str text)]
    (when-not (string? formula)
      (throw (ex-info "The request needs \"formula\", the formula's text." {})))
    (json/write-compact
     (case (or format "json")
       "json" (parse-formula formula req)
       "edn" (let [result (formula/parse formula (formula-options req))]
               {"ok" (contains? result :ast) "edn" (formula/write-edn result)})
       (throw (ex-info (str "\"format\" must be \"json\" or \"edn\", not \"" format "\".") {}))))))

;; ========================================================
;; PebbleScript: text and JSON Notation
;; ========================================================

(defn text-to-notation
  "Textual PebbleScript (an annotation, one item per line) as JSON Notation:
   {\"ok\" true, \"notation\" [...], \"warnings\" [...]} or {\"ok\" false,
   \"errors\" [...]}, every warning and error naming its line."
  [text]
  (notation/text->notation text))

(defn notation-to-text
  "JSON Notation (one item or an array of them) as canonical textual
   PebbleScript: {\"ok\" true, \"text\" \"...\"} or {\"ok\" false, \"errors\"
   [...]}, an error naming the array index of its item when given an array."
  [notation]
  (notation/notation->text notation))

(defn notation-schema
  "The JSON Schema (2020-12) of PebbleScript JSON Notation."
  []
  (notation/json-schema))

(defn text-to-notation-json
  "{\"text\"} -> the result of text-to-notation, as JSON text."
  [text]
  (let [{:strs [text]} (json/read-str text)]
    (when-not (string? text)
      (throw (ex-info "The request needs \"text\", the PebbleScript text." {})))
    (json/write-compact (text-to-notation text))))

(defn notation-to-text-json
  "{\"notation\"} -> the result of notation-to-text, as JSON text. A conversion
   that fails is a result with \"ok\" false, not an error: the request was
   carried out, and the notation was wrong."
  [text]
  (let [req (json/read-str text)]
    (when-not (and (map? req) (contains? req "notation"))
      (throw (ex-info "The request needs \"notation\": a JSON Notation item or an array of them." {})))
    (json/write-compact (notation-to-text (get req "notation")))))

;; ========================================================
;; Dates and Excel serials
;; ========================================================

(defn- date-result [r ok]
  (if (:error r)
    {"ok" false "error" {"code" (name (:error r)) "message" (:message r)}}
    (assoc (ok r) "ok" true)))

(defn date-to-serial
  "A PSOSF date field as an Excel serial: {\"ok\" true, \"serial\", \"number-format\"
   (the format that shows it as written), \"fraction-digits\"}, or {\"ok\" false,
   \"error\" {\"code\", \"message\"}}. Options: \"date-system\", 1900 (the default) or 1904."
  ([field] (date-to-serial field {}))
  ([field options]
   (date-result (date/field->serial field {:date-system (get options "date-system" 1900)})
                (fn [{:keys [serial number-format fraction-digits]}]
                  {"serial" serial "number-format" number-format "fraction-digits" fraction-digits}))))

(defn serial-to-date
  "An Excel serial as a PSOSF date field: {\"ok\" true, \"date\", \"rounded\"}, or
   {\"ok\" false, \"error\" {\"code\", \"message\"}}. \"rounded\" is true when the
   field doesn't read back as exactly the same serial. The time is written
   unless the serial is exactly midnight, rounded to the second unless the
   cell's number format shows decimals of seconds or fraction-digits asks for
   them. Options: \"date-system\" (1900, the default, or 1904), \"number-format\"
   (the cell's), \"fraction-digits\" (0 to 9; 0, the default, rounds to the second)."
  ([serial] (serial-to-date serial {}))
  ([serial options]
   (date-result (date/serial->field serial {:date-system (get options "date-system" 1900)
                                            :number-format (get options "number-format")
                                            :fraction-digits (get options "fraction-digits" 0)})
                (fn [{:keys [field rounded?]}] {"date" field "rounded" rounded?}))))

(defn date-to-serial-json
  "{\"date\", \"date-system\"?} -> the result of date-to-serial, as JSON text."
  [text]
  (let [req (json/read-str text)]
    (when-not (and (map? req) (string? (get req "date")))
      (throw (ex-info "The request needs \"date\", the PSOSF date field." {})))
    (json/write-compact (date-to-serial (get req "date") req))))

(defn serial-to-date-json
  "{\"serial\", \"date-system\"?, \"number-format\"?, \"fraction-digits\"?} -> the result
   of serial-to-date, as JSON text."
  [text]
  (let [req (json/read-str text)]
    (when-not (and (map? req) (number? (get req "serial")))
      (throw (ex-info "The request needs \"serial\", the cell's number." {})))
    (json/write-compact (serial-to-date (get req "serial") req))))

(defn notation-schema-json
  "{} -> the JSON Schema of PebbleScript JSON Notation, as JSON text."
  [_]
  (json/write-compact (notation-schema)))

(defn read-json
  "{\"entries\": {...}} -> {\"archive\" ..., \"errors\" ..., \"warnings\" ...}, as JSON text."
  [text] (json/write-compact (read (get (json/read-str text) "entries"))))
(defn write-json
  "{\"archive\": {...}} -> {\"entries\": {...}}, as JSON text."
  [text]
  (json/write-compact {"entries" (write (get (json/read-str text) "archive"))}))

;; ========================================================
;; The bridge for the Java class, com.pebblestream.psosf.Psosf
;; ========================================================

#?(:clj
   (do
     (defn- from-java
       "Java collections as JSON-shaped Clojure data: maps with string keys,
        vectors, strings, numbers, booleans and nil."
       [x]
       (cond (instance? java.util.Map x) (into {} (for [[k v] x] [(str k) (from-java v)]))
             (instance? java.util.Collection x) (mapv from-java x)
             (and (some? x) (.isArray (class x))) (mapv from-java (seq x))
             (instance? Integer x) (long x)
             :else x))

     (defn call-java
       "For the Java class: calls the JSON function named f + \"-json\" with a
        request built from Java collections. The result is Clojure maps and
        vectors, which Java sees as java.util.Map and java.util.List."
       [f request]
       (if-let [v (ns-resolve 'psosf.api (symbol (str f "-json")))]
         (json/read-str (v (json/write-compact (from-java request))))
         (throw (ex-info (str "There is no PSOSF function \"" f "\".") {}))))

     (defn parse-json-java
       "JSON text as Java-compatible data, for the Java class's fromJson."
       [text]
       (json/read-str text))

     (defn write-json-java
       "Java collections as canonical JSON text, for the Java class's toJson."
       [x]
       (json/write-canonical (from-java x)))))
