;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns pebblestream.directives.js-test
  "The directive check through its JavaScript adapter."
  (:require ["ajv/dist/2020.js" :as ajv-module]
            ["fs" :as fs]
            [cljs.test :refer [deftest is testing]]
            [pebblestream.directives.js :as djs]
            [psosf.core :as psosf]
            [psosf.js :as psjs]
            [psosf.model :as m]))

(def archive
  (-> (m/archive "Distributions")
      (m/add-sheet (-> (m/sheet "ClassNII") (m/add-column {:header "Fund ID"}) (m/add-column {:header "NII ($)"})
                       (m/add-row ["F1" "100"])))
      (m/add-sheet (-> (m/sheet "Totals") (m/add-column {:header "Fund ID"}) (m/add-column {:header "NII ($)"})
                       (m/add-annotation-line "Fund ID" "pebblestream:from(ClassNII)")
                       (m/add-annotation-line "Fund ID" "pebblestream:group(\"Fund ID\")")
                       (m/add-annotation-line "Fund ID" "pebblestream:sum(\"NII ($)\")")
                       (m/add-row ["F1" "100"])))))

(def broken
  (m/update-sheet archive "Totals" m/set-annotation "Fund ID"
                  ["pebblestream:from(ClassNII)" "pebblestream:group(\"Fund ID\")" "pebblestream:sum(\"NII\")"]))

(defn- codes [^js report] (set (map (fn [^js e] (.-code e)) (.-errors report))))

(deftest check-entries-and-zip
  (let [^js ok (djs/check (clj->js (psosf/write-entries archive)) #js {"allowed-functions" #js ["SUM"]})]
    (is (true? (.-passed ok)))
    (is (= "compatible" (.-level ok))))
  (let [^js r (djs/check-zip (psjs/zip (clj->js (psosf/write-entries broken))))
        ^js e (first (filter (fn [^js f] (= "unknown-header" (.-code f))) (.-errors r)))]
    (is (false? (.-passed r)))
    (is (= #{"unknown-header"} (codes r)))
    (is (= "NII" (.-argument e)))
    (is (= "Did you mean \"NII ($)\"?" (.-fix e))))
  (is (= "invalid" (.-level ^js (djs/check-zip (js/Uint8Array. #js [1 2 3]))))))

(deftest parse-line
  (let [^js p (djs/parse-line "pebblestream:sort(\"Last\", \"Date\":desc, Inputs!B2)")]
    (is (= "sort" (.-directive p)))
    (is (= "paren" (.-syntax p)))
    (is (= ["Last" {"column" "Date" "order" "desc"} {"ref" "Inputs!B2"}] (js->clj (.-args p)))))
  (is (= "colon" (.-syntax ^js (djs/parse-line "pebblestream:hint:key:value"))))
  (is (string? (.-error ^js (djs/parse-line "pebblestream:join(\"Rates\"")))))

(deftest format-report
  (let [r (djs/check (clj->js (psosf/write-entries archive)) #js {"allowed-functions" #js ["SUM"]})]
    (is (re-find #"PASSED \(Pebble Stream compatible\)" (djs/format-report r)))
    (is (re-find #"^ledger\.psosf: PASSED" (djs/format-report r "ledger.psosf")))))


;; ---- JSON Notation through the adapter -----------------------------------

(def notation-validator
  (let [Ajv (or (.-default ajv-module) ajv-module)]
    (.compile (new Ajv #js {:allErrors true :strict false})
              (js/JSON.parse (fs/readFileSync "schema/pebblescript-json-notation-v1.schema.json" "utf8")))))

(deftest the-adapter-schema-is-the-published-one
  (is (= (js->clj (djs/notation-schema))
         (js->clj (js/JSON.parse (fs/readFileSync "schema/pebblescript-json-notation-v1.schema.json" "utf8"))))))

(deftest notation-conformance-through-the-adapter
  (doseq [c (get (js->clj (js/JSON.parse (fs/readFileSync "conformance/notation.json" "utf8"))) "cases")
          :let [{:strs [name text notation error]} c]]
    (testing name
      (cond
        (and error (contains? c "text"))
        (is (false? (.-ok ^js (djs/text-to-notation text))) name)

        error
        (do (is (false? (.-ok ^js (djs/notation-to-text (clj->js notation)))) name)
            (is (false? (.-ok ^js (djs/notation-to-text (js/JSON.stringify (clj->js notation))))) name)
            (is (false? (notation-validator (clj->js notation)))
                (str name ": the schema refuses it too")))

        :else
        (let [^js j (djs/text-to-notation text)
              ^js t (djs/notation-to-text (js/JSON.stringify (clj->js notation)))]
          (is (true? (.-ok j)) name)
          (is (= (if (map? notation) [notation] notation) (js->clj (.-notation j))) name)
          (is (= (get c "canonical-text" text) (.-text t)) name)
          (is (true? (notation-validator (clj->js notation)))
              (str name ": " (js/JSON.stringify (.-errors notation-validator)))))))))

(deftest notation-to-text-reports-bad-json
  (let [^js r (djs/notation-to-text "{\"directive\": ")]
    (is (false? (.-ok r)))
    (is (re-find #"^Not JSON" (.-message (aget (.-errors r) 0))))))
