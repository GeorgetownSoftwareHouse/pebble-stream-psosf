;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

;; Writes the conformance cases into conformance/cases/.
;;
;;   bb conformance:generate
;;
;; Every expected result here is written by hand from the PSOSF specification.
;; The generated files are committed; this script exists so they can be
;; regenerated consistently when a case is added or changed.

(ns generate
  (:require [clojure.java.io :as io]
            [clojure.string :as string]
            [psosf.csv :as csv]
            [psosf.json :as json])
  (:import [java.util.zip ZipEntry ZipOutputStream]))

(def out-dir "conformance/cases")

;; ========================================================
;; Building blocks
;; ========================================================

(def base-manifest
  {"format" "psosf" "format-version" "1.1" "name" "Conformance" "sheets" ["Accounts"]})

(defn manifest [m] (json/write-canonical m))

(defn sheet-csv
  "A worksheet file from already-escaped fields."
  [{:keys [annotations types styles headers rows]}]
  (csv/write-records (concat [annotations types styles headers] rows)))

(def accounts
  {:annotations ["Account identifier." "pebblestream:not-blank\nCustomer type." "Balance." "pebblestream:fail"]
   :types       ["text" "text" "number" "boolean"]
   :styles      ["" "" "" ""]
   :headers     ["id" "type" "amount" "negative"]
   :rows        [["1" "individual" "435" "psosf:=C2<0"]
                 ["2" "corporate" "-400" "psosf:=C3<0"]]})

(defn accounts-with [f] (sheet-csv (f accounts)))

(def base-entries
  {"manifest.json" (manifest base-manifest)
   "Accounts.csv"  (sheet-csv accounts)})

(def allow {"allowed-functions" ["SUM"]})

(defn f
  "An expected finding."
  ([code] {"code" code})
  ([code file] {"code" code "file" file})
  ([code file line] {"code" code "file" file "line" line})
  ([code file line column] {"code" code "file" file "line" line "column" column}))

(defn expect [level & {:keys [errors warnings compatibility]}]
  {"level" level
   "errors" (vec errors)
   "warnings" (vec warnings)
   "compatibility-errors" (vec compatibility)})

(defn set-cell [sheet row col value] (assoc-in sheet [:rows row col] value))

;; ========================================================
;; Cases
;; ========================================================

;; ========================================================
;; Hand-built ZIP containers, for the reading rules
;; ========================================================
;;
;; Stored (uncompressed) entries, written field by field, so a case can damage
;; exactly one thing. Each case below breaks one rule from the specification's
;; "Reading archives" section.

(defn- le [n width] (map #(unchecked-byte (bit-and (bit-shift-right n (* 8 %)) 0xFF)) (range width)))

(defn- crc-of [^bytes b] (.getValue (doto (java.util.zip.CRC32.) (.update b))))

(defn- local-record
  "A local file header and its stored data."
  [^String name ^bytes data {:keys [signature crc] :or {signature 0x04034b50}}]
  (let [nb (.getBytes name "UTF-8")]
    (byte-array (concat (le signature 4) (le 20 2) (le 0 2) (le 0 2) (le 0 4)
                        (le (or crc (crc-of data)) 4) (le (count data) 4) (le (count data) 4)
                        (le (count nb) 2) (le 0 2) nb data))))

(defn- central-record
  "A central directory header for a stored entry at offset."
  [^String name ^bytes data offset {:keys [crc made-by external] :or {made-by 20 external 0}}]
  (let [nb (.getBytes name "UTF-8")]
    (byte-array (concat (le 0x02014b50 4) (le made-by 2) (le 20 2) (le 0 2) (le 0 2) (le 0 4)
                        (le (or crc (crc-of data)) 4) (le (count data) 4) (le (count data) 4)
                        (le (count nb) 2) (le 0 2) (le 0 2) (le 0 2) (le 0 2) (le external 4) (le offset 4) nb))))

(defn- end-record [n cd-size cd-offset]
  (byte-array (concat (le 0x06054b50 4) (le 0 2) (le 0 2) (le n 2) (le n 2) (le cd-size 4) (le cd-offset 4) (le 0 2))))

(defn- built-zip
  "A ZIP of stored entries. Each entry is [name text local-opts central-opts];
   :prefix puts bytes before the first entry."
  [entries & {:keys [prefix]}]
  (let [prefix (or prefix (byte-array 0))
        locals (reductions (fn [off [n t lo]] (+ off (count (local-record n (.getBytes ^String t "UTF-8") (or lo {})))))
                           (count prefix) entries)
        local-bytes (map (fn [[n t lo]] (local-record n (.getBytes ^String t "UTF-8") (or lo {}))) entries)
        cd-offset (last locals)
        centrals (map (fn [[n t _ co] off] (central-record n (.getBytes ^String t "UTF-8") off (or co {}))) entries locals)
        cd-size (reduce + (map count centrals))]
    (byte-array (concat prefix (apply concat local-bytes) (apply concat centrals) (end-record (count entries) cd-size cd-offset)))))

(defn- overlapping-zip
  "Two entries whose data overlap: the second entry's local record sits inside
   the first entry's data."
  [[name-a] [name-b text-b]]
  (let [b-local (local-record name-b (.getBytes ^String text-b "UTF-8") {})
        a-local (local-record name-a b-local {})
        a-central (central-record name-a b-local 0 {})
        b-offset (- (count a-local) (count b-local))
        b-central (central-record name-b (.getBytes ^String text-b "UTF-8") b-offset {})
        cd-offset (count a-local)]
    (byte-array (concat a-local a-central b-central (end-record 2 (+ (count a-central) (count b-central)) cd-offset)))))

(def cases
  [;; ---- compatible and valid -------------------------------------------
   {:name "compatible-basic"
    :description "A well-formed archive whose formulas call no functions."
    :entries base-entries :options allow
    :expect (expect "compatible")
    :round-trip base-entries}

   {:name "default-allow-list"
    :description "With no allow-list given, formulas are checked against Pebble Stream's published supported functions."
    :entries base-entries :options {}
    :expect (expect "compatible")}

   {:name "valid-without-allow-list"
    :description "With an empty function allow-list, an archive can be valid but not compatible."
    :entries base-entries :options {"allowed-functions" []}
    :expect (expect "valid" :compatibility [(f "allow-list-not-configured")])}

   {:name "function-not-supported"
    :description "A formula using a function Pebble Stream doesn't support makes the archive valid but not compatible."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(set-cell % 0 3 "psosf:=ISFORMULA(C2)")))
    :options {}
    :expect (expect "valid" :compatibility [(f "function-not-allowed" "Accounts.csv" 5 "negative")])}

   {:name "formula-syntax-error"
    :description "A formula Excel would refuse, here with an unclosed parenthesis, makes the archive valid but not compatible: Pebble Stream's compiler expects formulas Excel accepted."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(set-cell % 0 3 "psosf:=SUM(C2<0")))
    :options {}
    :expect (expect "valid" :compatibility [(f "formula-syntax" "Accounts.csv" 5 "negative")])}

   {:name "wrong-argument-count"
    :description "A supported function called with an argument count Excel would refuse."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(set-cell % 0 3 "psosf:=ROUND(C2)<0")))
    :options {}
    :expect (expect "valid" :compatibility [(f "wrong-argument-count" "Accounts.csv" 5 "negative")])}

   {:name "array-not-supported"
    :description "An array constant is valid Excel, so the archive is valid, but Pebble Stream doesn't support arrays, so it isn't compatible."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(set-cell % 0 3 "psosf:=SUM({1,2;3,4})<0")))
    :options {}
    :expect (expect "valid" :compatibility [(f "array-not-supported" "Accounts.csv" 5 "negative")])}

   {:name "implicit-intersection-not-supported"
    :description "The implicit intersection operator (@) is valid Excel, so the archive is valid, but Pebble Stream doesn't support it."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(set-cell % 0 3 "psosf:=@C:C<0")))
    :options {}
    :expect (expect "valid" :compatibility [(f "implicit-intersection-not-supported" "Accounts.csv" 5 "negative")])}

   {:name "union-not-supported"
    :description "A union of references, (A1,B1), is valid Excel, so the archive is valid, but Pebble Stream doesn't support unions."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(set-cell % 0 3 "psosf:=SUM((C2,C3))<0")))
    :options {}
    :expect (expect "valid" :compatibility [(f "union-not-supported" "Accounts.csv" 5 "negative")])}

   {:name "compatible-intersection"
    :description "An intersection of references, written as a space between them, is supported."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(set-cell % 0 3 "psosf:=SUM(A:C C:C)<0")))
    :options {}
    :expect (expect "compatible")}

   {:name "bounded-range-warning"
    :description "A bounded vertical range is accepted with a warning: a worksheet's row count is decided when it runs, so B2:B100 can miss rows."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(set-cell % 0 3 "psosf:=SUM(C2:C3)<0")))
    :options {}
    :expect (expect "compatible" :warnings [(f "bounded-range" "Accounts.csv" 5 "negative")])}

   {:name "compatible-allowed-function"
    :description "A formula calling a function on the allow-list."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(set-cell % 0 3 "psosf:=SUM(C2)<0")))
    :options allow
    :expect (expect "compatible")}

   {:name "function-not-allowed"
    :description "A formula calling a function missing from the allow-list."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(set-cell % 0 3 "psosf:=WEBSERVICE(\"https://example.com\")<>\"\"")))
    :options allow
    :expect (expect "valid" :compatibility [(f "function-not-allowed" "Accounts.csv" 5 "negative")])}

   {:name "external-reference"
    :description "A formula that refers to another workbook."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(set-cell % 0 3 "psosf:=[Other.xlsx]Rates!A1<0")))
    :options allow
    :expect (expect "valid" :compatibility [(f "external-reference" "Accounts.csv" 5 "negative")])}

   {:name "dde"
    :description "A formula that uses DDE to reach another process."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(set-cell % 0 3 "psosf:=app|topic!item")))
    :options allow
    :expect (expect "valid" :compatibility [(f "dde" "Accounts.csv" 5 "negative")])}

   {:name "unknown-directive"
    :description "A directive name that PebbleScript does not define."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(assoc-in % [:annotations 1] "pebblestream:no-such-thing")))
    :options allow
    :expect (expect "valid" :compatibility [(f "unknown-directive" "Accounts.csv" 1 "type")])}

   {:name "unsupported-filter-value"
    :description "Zen does not support ? as a filter value, alone or after an operator."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(assoc-in % [:annotations 1] "pebblestream:filter(\"type\", \"<>?\")")))
    :options allow
    :expect (expect "valid" :compatibility [(f "unsupported-filter-value" "Accounts.csv" 1 "type")])}

   {:name "header-case-clash"
    :description "A formula column whose header matches a column of its from worksheet only without regard to case: Zen fills it from that worksheet."
    :entries (assoc base-entries
                    "manifest.json" (manifest (assoc base-manifest "sheets" ["Accounts" "Checked"]))
                    "Checked.csv" (sheet-csv {:annotations ["pebblestream:from(Accounts)" "" ""]
                                              :types ["text" "number" "boolean"]
                                              :styles ["" "" ""]
                                              :headers ["id" "Amount" "large"]
                                              :rows [["" "psosf:=1" "psosf:=B2>100"]]}))
    :options allow
    :expect (expect "valid" :compatibility [(f "header-case-clash" "Checked.csv" 4 "Amount")])}

   {:name "header-case-differs"
    :description "A filled column whose header matches its from worksheet's column only without regard to case."
    :entries (assoc base-entries
                    "manifest.json" (manifest (assoc base-manifest "sheets" ["Accounts" "Checked"]))
                    "Checked.csv" (sheet-csv {:annotations ["pebblestream:from(Accounts)" "" ""]
                                              :types ["text" "number" "boolean"]
                                              :styles ["" "" ""]
                                              :headers ["ID" "amount" "large"]
                                              :rows [["" "" "psosf:=B2>100"]]}))
    :options allow
    :expect (expect "compatible" :warnings [(f "header-case-differs" "Checked.csv" 4 "ID")])}

   {:name "proposed-directive"
    :description "A directive that is specified but not yet available."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(assoc-in % [:annotations 0] "pebblestream:http(\"FRED\", \"/x\")")))
    :options allow
    :expect (expect "valid" :compatibility [(f "directive-not-available" "Accounts.csv" 1 "id")])}

   {:name "deprecated-directive"
    :description "A deprecated directive is compatible, with a warning."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(assoc-in % [:annotations 0] "pebblestream:group-sum(\"id\")")))
    :options allow
    :expect (expect "compatible" :warnings [(f "deprecated-directive" "Accounts.csv" 1 "id")])}

   {:name "version-1-0"
    :description "An archive without a manifest is read under version 1.0 rules, where formulas begin with =."
    :entries {"Accounts.csv" (accounts-with (fn [s] (-> s (set-cell 0 3 "=C2<0") (set-cell 1 3 "=C3<0"))))}
    :options allow
    :expect (expect "compatible" :warnings [(f "version-1-0")])}

   {:name "escaped-text"
    :description "Text that a spreadsheet application could evaluate is escaped with an apostrophe; plain numbers are not."
    :entries (-> base-entries
                 (assoc "manifest.json" (manifest (assoc base-manifest "sheets" ["Accounts" "Notes"])))
                 (assoc "Notes.csv" (sheet-csv {:annotations [""] :types ["text"] :styles [""] :headers ["note"]
                                                :rows [["'=total"] ["'@SUM(A1)"] ["'+1 555 0100"] ["-400"] ["''quoted'"] ["'psosf:=x"]]})))
    :options allow
    :expect (expect "compatible")
    :round-trip :same}

   {:name "manifest-optional-fields"
    :description "Namespace, description, license and export are all accepted."
    :entries (assoc base-entries "manifest.json"
                    (manifest (assoc base-manifest
                                     "namespace" "com.example.ledger"
                                     "description" "Conformance case."
                                     "license" {"name" "Apache License 2.0" "spdx" "Apache-2.0" "url" "https://www.apache.org/licenses/LICENSE-2.0"}
                                     "export" {"mode" "compact" "input-row-limit" 100})))
    :options allow
    :expect (expect "compatible")
    :round-trip :same}

   {:name "tests-folder"
    :description "A well-formed tests folder."
    :entries (assoc base-entries
                    "tests/zero-balance/test.json" (json/write-canonical {"expect" "fail" "message" "negative"})
                    "tests/zero-balance/inputs/Accounts.csv" "id,type,amount\n1,individual,0\n")
    :options allow
    :expect (expect "compatible")
    :round-trip :same}

   {:name "non-canonical-manifest"
    :description "A manifest that is valid JSON but not in canonical form is accepted, with a warning."
    :entries (assoc base-entries "manifest.json" (json/write-compact base-manifest))
    :options allow
    :expect (expect "compatible" :warnings [(f "not-canonical" "manifest.json")])
    :round-trip base-entries}

   {:name "unnecessary-csv-quotes"
    :description "Quotes around fields that do not need them are accepted, and dropped when written."
    :entries (assoc base-entries "Accounts.csv" (string/replace (sheet-csv accounts) "id,type,amount,negative" "\"id\",\"type\",amount,negative"))
    :options allow
    :expect (expect "compatible")
    :round-trip base-entries}

   ;; ---- invalid: worksheet files -------------------------------------------
   {:name "unescaped-trigger"
    :description "A cell that begins with a trigger character without escaping."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(set-cell % 0 3 "@SUM(A1)")))
    :options allow
    :expect (expect "invalid" :errors [(f "unescaped-trigger" "Accounts.csv" 5 "negative")])}

   {:name "formula-outside-cells"
    :description "A psosf: formula in an annotation."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(assoc-in % [:annotations 0] "psosf:=1")))
    :options allow
    :expect (expect "invalid" :errors [(f "formula-outside-cells" "Accounts.csv" 1 "id")])}

   {:name "bad-formula-prefix"
    :description "psosf: followed by something other than =."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(set-cell % 0 3 "psosf:C2<0")))
    :options allow
    :expect (expect "invalid" :errors [(f "bad-formula-prefix" "Accounts.csv" 5 "negative")])}

   {:name "field-count"
    :description "A line with fewer fields than there are headers."
    :entries (assoc base-entries "Accounts.csv" (str (sheet-csv accounts) "3,x\n"))
    :options allow
    :expect (expect "invalid" :errors [(f "field-count" "Accounts.csv" 7)])}

   {:name "missing-preamble"
    :description "A worksheet file shorter than its four preamble lines."
    :entries (assoc base-entries "Accounts.csv" "a,b\ntext,text\n")
    :options allow
    :expect (expect "invalid" :errors [(f "missing-preamble" "Accounts.csv")])}

   {:name "header-problems"
    :description "A blank header and a duplicated header."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(assoc % :headers ["id" "" "amount" "amount"])))
    :options allow
    :expect (expect "invalid" :errors [(f "blank-header" "Accounts.csv" 4)
                                       (f "duplicate-header" "Accounts.csv" 4 "amount")])}

   {:name "header-case-duplicate"
    :description "Two headers that differ only in case are the same name."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(assoc % :headers ["id" "type" "Amount" "amount"])))
    :options allow
    :expect (expect "invalid" :errors [(f "duplicate-header" "Accounts.csv" 4 "Amount")])}

   {:name "bad-type"
    :description "A type other than text, number, boolean or date."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(assoc-in % [:types 2] "currency")))
    :options allow
    :expect (expect "invalid" :errors [(f "bad-type" "Accounts.csv" 2 "amount")])}

   {:name "bad-style"
    :description "A style without a style object."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(assoc-in % [:styles 2] "{\"name\":\"x\"}")))
    :options allow
    :expect (expect "invalid" :errors [(f "bad-style" "Accounts.csv" 3 "amount")])}

   {:name "bad-csv"
    :description "A worksheet file that is not valid CSV."
    :entries (assoc base-entries "Accounts.csv" "\"unterminated,b\ntext,text\n")
    :options allow
    :expect (expect "invalid" :errors [(f "bad-csv" "Accounts.csv")])}

   ;; ---- invalid: manifest ----------------------------------------------------
   {:name "manifest-required-fields"
    :description "Wrong format, unsupported version and no name."
    :entries (assoc base-entries "manifest.json" (manifest {"format" "xlsx" "format-version" "9" "sheets" ["Accounts"]}))
    :options allow
    :expect (expect "invalid" :errors [(f "bad-format" "manifest.json")
                                       (f "unsupported-version" "manifest.json")
                                       (f "missing-name" "manifest.json")])}

   {:name "manifest-field-shapes"
    :description "A malformed namespace, license and export."
    :entries (assoc base-entries "manifest.json"
                    (manifest (assoc base-manifest "namespace" "Com.Example" "license" {"name" "MIT"} "export" {"mode" "tiny"})))
    :options allow
    :expect (expect "invalid" :errors [(f "bad-namespace" "manifest.json")
                                       (f "bad-license" "manifest.json")
                                       (f "bad-export" "manifest.json")])}

   {:name "manifest-not-json"
    :description "A manifest that is not valid JSON."
    :entries (assoc base-entries "manifest.json" "{oops")
    :options allow
    :expect (expect "invalid" :errors [(f "bad-json" "manifest.json")])}

   {:name "unknown-manifest-key"
    :description "An unknown manifest key is ignored, with a warning."
    :entries (assoc base-entries "manifest.json" (manifest (assoc base-manifest "colour" "teal")))
    :options allow
    :expect (expect "compatible" :warnings [(f "unknown-key" "manifest.json")])}

   {:name "sheet-list-mismatch"
    :description "A listed sheet with no file, and a sheet file that is not listed."
    :entries (assoc base-entries
                    "manifest.json" (manifest (assoc base-manifest "sheets" ["Accounts" "Missing"]))
                    "Other.csv" (sheet-csv accounts))
    :options allow
    :expect (expect "invalid" :errors [(f "missing-sheet-file" "manifest.json")
                                       (f "unlisted-sheet" "Other.csv")])}

   ;; ---- invalid: archive structure ----------------------------------------
   {:name "hostile-names"
    :description "Path traversal, a file outside the format, and names that differ only in case."
    :entries (assoc base-entries
                    "../evil.csv" "x"
                    "tests/x/notes.txt" "x"
                    "Accounts.CSV" "x")
    :options allow
    :expect (expect "invalid" :errors [(f "path-traversal" "../evil.csv")
                                       (f "unexpected-entry" "../evil.csv")
                                       (f "unexpected-entry" "tests/x/notes.txt")
                                       (f "unexpected-entry" "Accounts.CSV")
                                       (f "case-collision" "Accounts.CSV")
                                       (f "missing-test-json" "tests/x/test.json")])}

   {:name "test-problems"
    :description "A bad test.json, a test input for an unknown sheet, and a formula in a test file."
    :entries (assoc base-entries
                    "tests/t1/test.json" (json/write-canonical {"expect" "maybe"})
                    "tests/t1/inputs/Ghost.csv" "id\n1\n"
                    "tests/t1/expected/Accounts.csv" "id\npsosf:=1\n")
    :options allow
    :expect (expect "invalid" :errors [(f "bad-test" "tests/t1/test.json")
                                       (f "unknown-test-sheet" "tests/t1/inputs/Ghost.csv")
                                       (f "formula-in-test" "tests/t1/expected/Accounts.csv" 2)])}

   ;; ---- characters and lengths ---------------------------------------------------
   {:name "control-character"
    :description "A control character in a cell; raw binary cannot sit in a field."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(set-cell % 0 1 (str "indi" (char 1) "vidual"))))
    :options allow
    :expect (expect "invalid" :errors [(f "control-character" "Accounts.csv" 5 "type")])}

   {:name "field-too-long"
    :description "A cell longer than Excel's limit of 32,767 characters."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(set-cell % 0 1 (apply str (repeat 32768 "x")))))
    :options allow
    :expect (expect "invalid" :errors [(f "field-too-long" "Accounts.csv" 5 "type")])}

   {:name "bidi-control-in-annotation"
    :description "A direction control in an annotation, which could make it display differently from what it is."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(assoc-in % [:annotations 0] (str "Account " (char 0x202E) "identifier."))))
    :options allow
    :expect (expect "invalid" :errors [(f "bidi-control" "Accounts.csv" 1 "id")])}

   {:name "bidi-control-in-formula"
    :description "A direction control in a formula."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(set-cell % 0 3 (str "psosf:=C2<0" (char 0x2066)))))
    :options allow
    :expect (expect "invalid" :errors [(f "bidi-control" "Accounts.csv" 5 "negative")])}

   {:name "right-to-left-data"
    :description "Right-to-left text with a direction mark is allowed in a data value."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(set-cell % 0 1 (str "שותפות" (char 0x200F)))))
    :options allow
    :expect (expect "compatible")
    :round-trip :same}

   {:name "mixed-script-header"
    :description "A header mixing Latin and Cyrillic letters is accepted, with a warning that it can impersonate another."
    :entries (assoc base-entries "Accounts.csv" (accounts-with #(assoc-in % [:headers 2] (str (char 0x0430) "mount"))))
    :options allow
    :expect (expect "compatible" :warnings [(f "mixed-scripts" "Accounts.csv" 4 (str (char 0x0430) "mount"))])}

   {:name "zip-invalid-utf8"
    :description "An entry that is not valid UTF-8 is refused, never decoded with replacement characters."
    :zip-raw {"manifest.json" (.getBytes ^String (manifest base-manifest) "UTF-8")
              "Accounts.csv" (byte-array (concat (.getBytes ^String (sheet-csv accounts) "UTF-8") [(unchecked-byte 0xff) (unchecked-byte 0xfe) 10]))}
    :options allow
    :expect (expect "invalid" :errors [(f "bad-encoding" "Accounts.csv")])}

   {:name "directory-entry-with-content"
    :description "An entry ending in / must be an empty directory marker; one carrying content is not part of the archive. Found by fuzzing."
    :entries (assoc base-entries "0/" (manifest base-manifest))
    :options allow
    :expect (expect "invalid" :errors [(f "unexpected-entry" "0/")])}

   {:name "version-1-0-with-tests"
    :description "A version 1.0 archive, which has no manifest, has no tests. Found by fuzzing."
    :entries (-> base-entries (dissoc "manifest.json")
                 (assoc "tests/t/test.json" "{\n  \"expect\": \"pass\"\n}\n"))
    :options allow
    :expect (expect "invalid" :errors [(f "unexpected-entry" "tests/t/test.json")] :warnings [(f "version-1-0")])}

   ;; ---- ZIP containers ---------------------------------------------------------
   {:name "zip-compatible"
    :description "A well-formed archive read from its ZIP container."
    :zip base-entries :options allow
    :expect (expect "compatible")}

   {:name "zip-not-a-zip"
    :description "Bytes that are not a ZIP archive."
    :zip-bytes (.getBytes "this is not a zip archive" "UTF-8") :options allow
    :expect (expect "invalid" :errors [(f "bad-zip")])}

   {:name "zip-compression-ratio"
    :description "An entry that expands more than 100 times its compressed size."
    :zip (assoc base-entries "Accounts.csv"
                (sheet-csv (assoc accounts :rows (vec (repeat 40000 ["1" "individual" "435" "psosf:=C2<0"])))))
    :options allow
    :expect (expect "invalid" :errors [(f "compression-ratio" "Accounts.csv")])}

   ;; ---- The reading rules: one hand-built archive per rule ---------------------
   {:name "zip-checksum-mismatch"
    :description "An entry whose contents don't match its CRC-32 checksum: damage a ZIP reader must catch even when the data still decompresses."
    :zip-bytes (built-zip [["manifest.json" (manifest base-manifest)]
                           ["Accounts.csv" (sheet-csv accounts) {:crc 12345} {:crc 12345}]])
    :options allow
    :expect (expect "invalid" :errors [(f "bad-zip")])}

   {:name "zip-damaged-local-header"
    :description "An entry whose local header signature is damaged, though the central directory still lists it."
    :zip-bytes (built-zip [["manifest.json" (manifest base-manifest)]
                           ["Accounts.csv" (sheet-csv accounts) {:signature 0x04034b51}]])
    :options allow
    :expect (expect "invalid" :errors [(f "bad-zip")])}

   {:name "zip-local-header-names-another-file"
    :description "The central directory and the local header name different files."
    :zip-bytes (let [z (built-zip [["manifest.json" (manifest base-manifest)] ["Accounts.csv" (sheet-csv accounts)]])
                     s (String. ^bytes z "ISO-8859-1")
                     i (.indexOf s "Accounts.csv")]
                 ;; rename only the first (local) occurrence
                 (let [b (aclone ^bytes z)] (aset-byte b i (byte (int \B))) b))
    :options allow
    :expect (expect "invalid" :errors [(f "bad-zip")])}

   {:name "zip-duplicate-entry"
    :description "Two entries with the same name."
    :zip-bytes (built-zip [["manifest.json" (manifest base-manifest)]
                           ["Accounts.csv" (sheet-csv accounts)]
                           ["Accounts.csv" (sheet-csv accounts)]])
    :options allow
    :expect (expect "invalid" :errors [(f "duplicate-entry" "Accounts.csv")])}

   {:name "zip-data-before-first-entry"
    :description "Bytes before the first local file header, as in a self-extracting or polyglot file."
    :zip-bytes (built-zip [["manifest.json" (manifest base-manifest)] ["Accounts.csv" (sheet-csv accounts)]]
                          :prefix (.getBytes "#!/bin/sh\necho hello\n" "UTF-8"))
    :options allow
    :expect (expect "invalid" :errors [(f "bad-zip")])}

   {:name "zip-overlapping-entries"
    :description "Two entries whose data overlap, the construction behind some ZIP bombs."
    :zip-bytes (overlapping-zip ["Accounts.csv"] ["manifest.json" (manifest base-manifest)])
    :options allow
    :expect (expect "invalid" :errors [(f "bad-zip")])}

   {:name "zip-symbolic-link"
    :description "An entry marked as a Unix symbolic link."
    :zip-bytes (built-zip [["manifest.json" (manifest base-manifest)]
                           ["Accounts.csv" "/etc/passwd" {} {:made-by 0x0314 :external (bit-shift-left 0xA1FF 16)}]])
    :options allow
    :expect (expect "invalid" :errors [(f "symbolic-link" "Accounts.csv")])}

   {:name "zip-corrupt-deflate-stream"
    :description "One byte of an entry's compressed data damaged, every header intact, so that the data refers back before the start of the file. Some decompressors refuse it and others produce garbage, so the size and CRC-32 checks are what make every platform refuse it. Found by differential fuzzing: .NET read such an archive while the JVM refused it."
    :zip-bytes (.decode (java.util.Base64/getDecoder) "UEsDBBQACAgIAAAAIQAAAAAAAAAAAAAAAAAMAAAAQWNjb3VudHMuY3N2XdI7bsNADIThXmdhsTN6B0mVk8jQ2hBgS0YsGcnts3Q1dMPmZ/VhAKza8+9ur7Met1P+sdO2XfO0VlbiMtv+d8823bZjLR/5Mu3LM1ewZZ2X5zIf09WQkt0f2+P88fXNz1RRIyXWJdYaa4lNiY3GRmJbYquxldiV2GnsJPYl9hp7iUOJg8ZB4ljiqHGUiFQq0huDdHiPTOoEh0KQglLBrRCwoFpwLgQvKBhcDIEMagZHQ1CDssHdEOCgcnA6BDsoHlwPgQ/qR/djeluKdPdj8GPY2WtocWnqR/dj8KP60f0Y/Kh+dD8GP6of3Y/Bj+pH92Pwo/rR/Rj8qH50PwY/ql/tfv9QSwcIW0K5lQQBAAC/AwAAUEsDBBQACAgIAAAAIQAAAAAAAAAAAAAAAAANAAAAbWFuaWZlc3QuanNvbqvmUlBQSssvyk0sUbJSUCoozi9OU9JBCOqWpRYVZ+bngSQN9QwhUnmJuakgAZ/UlPTUIohYcUZqakkxUDQayAPyHZOT80vzgCJAbixXLRcAUEsHCM4Ty41QAAAAaQAAAFBLAQIUABQACAgIAAAAIQBbQrmVBAEAAL8DAAAMAAAAAAAAAAAAAAAAAAAAAABBY2NvdW50cy5jc3ZQSwECFAAUAAgICAAAACEAzhPLjVAAAABpAAAADQAAAAAAAAAAAAAAAAA+AQAAbWFuaWZlc3QuanNvblBLBQYAAAAAAgACAHUAAADJAQAAAAA=")
    :options allow
    :expect (expect "invalid" :errors [(f "bad-zip")])}

   {:name "zip-built-by-hand"
    :description "The hand-built container with nothing broken, so the cases above fail only for the rule each breaks."
    :zip-bytes (built-zip [["manifest.json" (manifest base-manifest)] ["Accounts.csv" (sheet-csv accounts)]])
    :options allow
    :expect (expect "compatible")}])

;; ========================================================
;; Writing
;; ========================================================

(defn ->zip-bytes [entries]
  (let [buf (java.io.ByteArrayOutputStream.)]
    (with-open [out (ZipOutputStream. buf)]
      (doseq [[p text] (sort-by key entries)]
        (.putNextEntry out (ZipEntry. ^String p))
        (.write out (.getBytes ^String text "UTF-8"))
        (.closeEntry out)))
    (.toByteArray buf)))

(defn- raw-zip-bytes [entries]
  (let [buf (java.io.ByteArrayOutputStream.)]
    (with-open [out (ZipOutputStream. buf)]
      (doseq [[p ^bytes b] (sort-by key entries)]
        (.putNextEntry out (ZipEntry. ^String p))
        (.write out b)
        (.closeEntry out)))
    (.toByteArray buf)))

(defn write-case [{:keys [name description entries zip zip-raw zip-bytes options expect round-trip]}]
  (let [dir (io/file out-dir name)]
    (.mkdirs dir)
    (when (or zip zip-raw zip-bytes)
      (with-open [o (io/output-stream (io/file dir "archive.psosf"))]
        (.write o ^bytes (or zip-bytes (when zip-raw (raw-zip-bytes zip-raw)) (->zip-bytes zip)))))
    (spit (io/file dir "case.json")
          (json/write-canonical
           (cond-> {"name" name
                    "description" description
                    "options" options
                    "expect" expect}
             entries    (assoc "input" {"entries" entries})
             (or zip zip-raw zip-bytes) (assoc "input" {"zip" "archive.psosf"})
             round-trip (assoc "round-trip" {"entries" (if (= :same round-trip) entries round-trip)}))))))

(defn -main []
  (doseq [c cases] (write-case c))
  (spit (io/file "conformance" "cases.json")
        (json/write-canonical {"version" "1" "cases" (mapv :name cases)}))
  (println "Wrote" (count cases) "cases to" out-dir))

(-main)
