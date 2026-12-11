;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.core
  "Reading, writing and classifying PSOSF archives.

   An archive is held as data:
     {:version    \"1.1\"                     ; or \"1.0\" for an archive without a manifest
      :manifest   {\"format\" \"psosf\" ...}   ; JSON object, string keys
      :sheets     [sheet ...]                ; in manifest order, see psosf.sheet
      :tests      {\"zero-balance\" {:json {...} :inputs {\"Accounts\" csv-text}
                                    :expected {\"Account Totals\" csv-text}}}
      :signatures text-or-nil}

   classify reports one of three levels:
     :invalid     not a well-formed PSOSF archive
     :valid       well-formed: safe to open and convertible to Excel
     :compatible  also passes every Pebble Stream compatibility check that can be
                  made without compiling (function allow-list, references that
                  reach outside the spreadsheet, directive names). The compiler
                  service has the final say."
  (:require [psosf.text :as text]
            [clojure.string :as string]
            [psosf.accept :as accept]
            [psosf.allow-list :as allow-list]
            [psosf.archive :as archive]
            [psosf.csv :as csv]
            [psosf.field :as field]
            [psosf.json :as json]
            [psosf.manifest :as manifest]
            [psosf.sheet :as sheet]))

(defn- err [code file message] (cond-> {:code code :message message} file (assoc :file file)))

(defn- parse-json [path text]
  (try {:value (json/read-str text)}
       (catch #?(:clj Exception :cljr Exception :cljs :default) e
         {:error (err :bad-json path (str path " is not valid JSON: " (ex-message e)))})))

(def ^:private test-keys #{"description" "expect" "message" "ordered" "tolerance"})

(defn- test-csv-errors [path text]
  (let [records (try (csv/read-records text) (catch #?(:clj Exception :cljr Exception :cljs :default) e {:bad (ex-message e)}))]
    (if (map? records)
      [(err :bad-csv path (str "The file is not valid CSV: " (:bad records)))]
      (let [width (count (first records))]
        (concat
         (keep-indexed (fn [i r] (when (not= width (count r))
                                   (assoc (err :field-count path (str "Line " (inc i) " has " (count r) " fields; the header has " width ".")) :line (inc i))))
                       records)
         (for [[i r] (map-indexed vector records) f r
               :let [res (field/read-field f {:cell? false :data? (pos? i)})]
               :when (:error res)]
           (cond-> (assoc (err (if (= :formula-outside-cells (:error res)) :formula-in-test (:error res)) path
                               (if (= :formula-outside-cells (:error res)) "Test files may not contain formulas." (:message res)))
                          :line (inc i))
             (:fix res) (assoc :fix (:fix res)))))))))

(defn read-entries
  "Reads an archive from an entries map {path text}. Returns
   {:archive archive :errors [...] :warnings [...]}."
  [entries]
  (let [paths       (vec (keys entries))
        has-manifest (contains? entries "manifest.json")
        version     (if has-manifest "1.1" "1.0")
        struct-errs (vec (concat
                          (archive/structure-errors paths)
                          ;; An entry ending in / is a directory marker: it must be
                          ;; empty, and only where PSOSF has directories.
                          (for [p paths
                                :when (and (string/ends-with? p "/")
                                           (or (seq (get entries p))
                                               (not (re-matches #"tests/(?:[^/]+/(?:(?:inputs|expected)/)?)?" p))))]
                            (err :unexpected-entry p "This entry is not part of a PSOSF archive."))
                          ;; Tests and signatures arrived with version 1.1.
                          (when-not has-manifest
                            (for [p paths
                                  :when (and (not (string/ends-with? p "/"))
                                             (or (string/starts-with? p "tests/") (= p "signatures.json")))]
                              (err :unexpected-entry p "A version 1.0 archive (one without a manifest) has no tests or signatures.")))))
        {m :value m-err :error} (when has-manifest (parse-json "manifest.json" (get entries "manifest.json")))
        {merrs :errors mwarns :warnings} (if (and has-manifest (not m-err))
                                            (update (manifest/check m) :errors into (manifest/character-errors m))
                                            {:errors [] :warnings []})
        csv-files   (text/sort-strings (filter #(re-matches #"[^/]+\.csv" %) paths))
        file-sheets (map #(string/replace % #"\.csv$" "") csv-files)
        listed      (if (and has-manifest (vector? (get m "sheets"))) (get m "sheets") (vec file-sheets))
        sheet-list-errs
        (when has-manifest
          (concat
           (for [s listed :when (not (contains? entries (str s ".csv")))]
             (err :missing-sheet-file "manifest.json" (str "\"" s "\" is listed in sheets but has no file " s ".csv.")))
           (for [s file-sheets :when (not (some #{s} listed))]
             (err :unlisted-sheet (str s ".csv") (str s ".csv is not listed in the manifest's sheets.")))))
        parsed      (for [s listed :let [p (str s ".csv")] :when (contains? entries p)]
                      (sheet/parse p (get entries p) {:legacy? (= "1.0" version)}))
        test-names  (distinct (keep #(second (re-find #"^tests/([^/]+)/" %)) paths))
        tests       (into {}
                          (for [t test-names]
                            (let [prefix (str "tests/" t "/")
                                  files  (filter #(string/starts-with? % prefix) paths)
                                  ;; Plain string matching: a test's name comes from the
                                  ;; archive, so it must never become part of a regular expression.
                                  pick   (fn [dir]
                                           (let [start (str prefix dir "/")]
                                             (into {} (for [p files
                                                            :when (and (string/starts-with? p start)
                                                                       (string/ends-with? p ".csv")
                                                                       (> (count p) (+ (count start) 4)))]
                                                        [(subs p (count start) (- (count p) 4)) (get entries p)]))))
                                  tj     (get entries (str prefix "test.json"))]
                              [t {:json (when tj (:value (parse-json (str prefix "test.json") tj)))
                                  :inputs (pick "inputs") :expected (pick "expected")}])))
        test-errs   (concat
                     (for [t test-names
                           :let [p (str "tests/" t "/test.json") tj (get entries p)]
                           e (cond
                               (nil? tj) [(err :missing-test-json p "Every test needs a test.json.")]
                               :else (let [{v :value e :error} (parse-json p tj)]
                                       (cond e [e]
                                             (not (map? v)) [(err :bad-test p "test.json must be a JSON object.")]
                                             :else (concat
                                                    (when-not (#{"pass" "warn" "fail"} (get v "expect"))
                                                      [(err :bad-test p "\"expect\" must be pass, warn or fail.")])
                                                    (for [k (keys v) :when (not (test-keys k))]
                                                      (err :bad-test p (str "Unknown test.json key \"" k "\".")))))))]
                       e)
                     (for [[t {:keys [inputs expected]}] tests
                           [dir files] [["inputs" inputs] ["expected" expected]]
                           [s _] files :when (not (some #{s} listed))]
                       (err :unknown-test-sheet (str "tests/" t "/" dir "/" s ".csv") (str "\"" s "\" is not a worksheet in this archive.")))
                     (for [p paths :when (re-matches #"tests/[^/]+/(inputs|expected)/[^/]+\.csv" p)
                           e (test-csv-errors p (get entries p))]
                       e))
        canon-warns (concat
                     (when (and has-manifest m (not m-err) (not (manifest/canonical? (get entries "manifest.json") m)))
                       [(err :not-canonical "manifest.json" "manifest.json is not in canonical form; signatures and round trips depend on it.")])
                     (when (= "1.0" version)
                       [(err :version-1-0 nil "No manifest.json: read as a version 1.0 archive.")])
                     (when (contains? entries "signatures.json")
                       [(err :signatures-not-verified "signatures.json" "Signatures were not verified; verify them with psosf.sign/verify-entries and the signers' keys.")]))]
    {:archive  {:version    version
                :manifest   m
                :sheets     (vec (keep :sheet parsed))
                :tests      tests
                :signatures (get entries "signatures.json")}
     :errors   (vec (concat struct-errs (when m-err [m-err]) merrs sheet-list-errs (mapcat :errors parsed) test-errs))
     :warnings (vec (concat mwarns canon-warns (mapcat :warnings parsed)))}))

(defn compatibility
  "Pebble Stream compatibility findings for a structurally valid archive."
  [{:keys [sheets]} {:keys [allowed-functions] :or {allowed-functions allow-list/functions}}]
  (let [per-sheet (for [s sheets :let [file (str (:name s) ".csv")]]
                    (let [d (accept/directive-findings s file)]
                      {:errors (concat (accept/formula-errors s file allowed-functions) (:errors d))
                       :warnings (concat (:warnings d) (accept/formula-warnings s file))}))
        cases     (accept/header-case-findings sheets)]
    {:errors   (vec (concat (when (empty? allowed-functions)
                              [(err :allow-list-not-configured nil
                                    "No function allow-list is configured, so formulas cannot be checked.")])
                            (mapcat :errors per-sheet)
                            (:errors cases)))
     :warnings (vec (concat (mapcat :warnings per-sheet) (:warnings cases)))}))

(defn classify
  "Classifies an archive given as an entries map {path text}. Returns
   {:level :invalid|:valid|:compatible :archive ... :errors [...]
    :warnings [...] :compatibility-errors [...]}. :compatibility-errors explain why a
   valid archive is not compatible. Options: :allowed-functions."
  ([entries] (classify entries {}))
  ([entries opts]
   (let [{:keys [archive errors warnings]} (read-entries entries)]
     (if (seq errors)
       {:level :invalid :archive archive :errors errors :warnings warnings :compatibility-errors []}
       (let [acc (compatibility archive opts)]
         {:level             (if (seq (:errors acc)) :valid :compatible)
          :archive           archive
          :errors            []
          :warnings          (into warnings (:warnings acc))
          :compatibility-errors (:errors acc)})))))

(defn write-entries
  "Writes an archive to an entries map {path text}, in canonical form and as
   version 1.1. The manifest's sheets are taken from :sheets, in order. A
   version 1.0 archive, which has no manifest, is named \"Untitled\"."
  [{:keys [manifest sheets tests signatures]}]
  (let [m (cond-> (assoc (or manifest {}) "format" "psosf" "format-version" "1.1"
                         "sheets" (mapv :name sheets))
            ;; A version 1.0 archive has no manifest, so no name; 1.1 requires one.
            (not (string? (get manifest "name"))) (assoc "name" "Untitled"))]
    (cond-> (into {"manifest.json" (json/write-canonical m)}
                  (for [s sheets] [(str (:name s) ".csv") (sheet/write s)]))
      (seq tests)
      (into (for [[t {:keys [json inputs expected]}] tests
                  [p text] (concat
                            (when json [[(str "tests/" t "/test.json") (json/write-canonical json)]])
                            (for [[s csv] inputs] [(str "tests/" t "/inputs/" s ".csv") csv])
                            (for [[s csv] expected] [(str "tests/" t "/expected/" s ".csv") csv]))]
              [p text]))
      signatures (assoc "signatures.json" signatures))))

#?(:cljs nil
   :default
   (defn classify-file
     "Reads and classifies a .psosf file."
     ([path] (classify-file path {}))
     ([path opts]
      (let [{:keys [entries errors]} (archive/read-zip path)]
        (if (seq errors)
          {:level :invalid :errors errors :warnings [] :compatibility-errors []}
          (classify entries opts))))))

#?(:cljs nil
   :default
   (defn write-file
     "Writes an archive to a .psosf file."
     [path archive]
     (archive/write-zip path (write-entries archive))))
