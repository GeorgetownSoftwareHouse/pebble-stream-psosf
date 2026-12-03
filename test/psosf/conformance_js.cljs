;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.conformance-js
  "Runs every conformance case against the JavaScript adapter, and checks that
   every result matches the API's JSON Schema. Run with: npm test"
  (:require ["fs" :as fs]
            ["path" :as path]
            ["ajv/dist/2020.js" :as ajv-module]
            [cljs.test :refer [deftest is testing]]
            [psosf.conformance :as conformance]
            [psosf.js :as psjs]))

(def root "conformance")

(defn- read-json [& parts]
  (js->clj (js/JSON.parse (fs/readFileSync (apply path/join parts) "utf8"))))

(def schema (js/JSON.parse (fs/readFileSync "schema/psosf-api-v1.schema.json" "utf8")))

(def ajv
  (let [Ajv (or (.-default ajv-module) ajv-module)]
    (doto (new Ajv #js {:allErrors true :strict false})
      (.addSchema (js/JSON.parse (fs/readFileSync "schema/pebblescript-json-notation-v1.schema.json" "utf8")))
      (.addSchema schema "api"))))

(defn- validate [def-name value]
  (let [v (.getSchema ajv (str "api#/$defs/" def-name))]
    (when-not (v value)
      (js/JSON.stringify (.-errors v)))))

(deftest conformance-cases
  (doseq [name (get (read-json root "cases.json") "cases")]
    (let [c       (read-json root "cases" name "case.json")
          input   (get c "input")
          options (clj->js (get c "options"))
          result  (if-let [zip (get input "zip")]
                    (psjs/classify-zip (fs/readFileSync (path/join root "cases" name zip)) options)
                    (psjs/classify (clj->js (get input "entries")) options))]
      (testing name
        (is (nil? (validate "classify-result" result)) (str name ": classify result matches the schema"))
        (is (empty? (conformance/mismatches (get c "expect") (js->clj result))) name)
        (when-let [want (get-in c ["round-trip" "entries"])]
          (let [read-result (psjs/read (clj->js (get input "entries")))
                written     (psjs/write (.-archive read-result))]
            (is (nil? (validate "read-result" read-result)) (str name ": read result matches the schema"))
            (is (nil? (validate "write-result" #js {:entries written})) (str name ": write result matches the schema"))
            (is (= want (js->clj written)) (str name ": round trip"))))))))

(deftest formula-cases
  ;; The same trees as every other implementation: equal JSON data, and
  ;; byte-identical EDN text.
  (doseq [{:strs [name formula names json edn]} (get (read-json root "formulas.json") "cases")
          :let [options (clj->js (if names {:names names} {}))
                result (psjs/parse-formula formula options)]]
    (testing name
      (is (= json (js->clj result)) name)
      (is (nil? (validate "parse-formula-result" result)) name)
      (is (= edn (psjs/parse-formula formula (doto options (aset "format" "edn")))) name))))

(deftest notation-cases
  ;; PebbleScript text and JSON Notation through the core package, with every
  ;; result in the shape the API schema gives it.
  (doseq [{:strs [name text notation error] :as c} (get (read-json root "notation.json") "cases")]
    (testing name
      (if error
        (let [r (if (contains? c "text") (psjs/text-to-notation text) (psjs/notation-to-text (clj->js notation)))]
          (is (false? (.-ok ^js r)) name)
          (is (nil? (validate (if (contains? c "text") "text-to-notation-result" "notation-to-text-result") r)) name))
        (let [to-notation (psjs/text-to-notation text)
              to-text (psjs/notation-to-text (clj->js notation))]
          (is (= (if (map? notation) [notation] notation) (js->clj (.-notation ^js to-notation))) name)
          (is (nil? (validate "text-to-notation-result" to-notation)) name)
          (is (= (get c "canonical-text" text) (.-text ^js to-text)) name)
          (is (nil? (validate "notation-to-text-result" to-text)) name))))))

(deftest date-cases
  ;; PSOSF dates to Excel serials and back through the npm package's
  ;; functions, every result in the shape the API schema gives it.
  (doseq [{:strs [name kind] :as c} (get (read-json root "dates.json") "cases")
          :let [opts (clj->js (conformance/date-options c))
                r (if (= kind "to-serial")
                    (psjs/date-to-serial (get c "date") opts)
                    (psjs/serial-to-date (get c "serial") opts))
                result (js->clj r)]]
    (is (nil? (conformance/date-mismatch c result)) (str name ": " (conformance/date-mismatch c result)))
    (is (nil? (validate (if (= kind "to-serial") "date-to-serial-result" "serial-to-date-result") r)) name)))

