;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns pebblestream.directives.notation-registry-test
  "JSON Notation against the directive registry (JVM): the two cover the same
   directives, the text the converter writes is valid PebbleScript, and the
   published JSON Schema is the one generated from the converter's shapes."
  (:require [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [pebblestream.directives.notation :as n]
            [pebblestream.directives.notation-test :as nt]
            [pebblestream.directives.parse :as parse]
            [pebblestream.directives.schema :as schema]
            [psosf.json :as json]))

(def ^:private without-notation
  "Registry directives deliberately without JSON Notation: deprecated,
   disabled, proposed, or with signatures not yet confirmed."
  #{"group-unique" "group-sum" "group-ratio" "div-0" "header-count" "split" "regex"
    "board-state" "board-feeds" "board-retain" "board-status"})

(deftest the-converter-and-the-registry-cover-the-same-directives
  (let [registry (set (map name (keys schema/all-directives)))
        proposed (set (for [[k e] schema/all-directives :when (= :proposed (:status e))] (name k)))
        shaped (set (keys n/shapes))]
    (testing "every directive with a shape is in the registry"
      (is (empty? (remove registry shaped))))
    (testing "every registry directive has a shape, or is listed as having none"
      (is (empty? (remove (into (into shaped without-notation) proposed) registry))))
    (testing "the directives without a shape are refused with a reason"
      (doseq [d (concat without-notation proposed)]
        (let [r (n/notation->text {"directive" d})]
          (is (false? (get r "ok")) d)
          (is (not (string/starts-with? (get-in r ["errors" 0 "message"]) "Unknown")) d))))))

(deftest written-text-is-valid-pebblescript
  ;; The reference's examples, written by the converter, satisfy the registry's
  ;; signatures: the converter and the registry agree on what each directive takes.
  (doseq [{:strs [name notation error]} (get (json/read-str (nt/read-file "conformance/notation.json")) "cases")
          :when (not error)
          :let [items (if (map? notation) [notation] notation)]
          item items
          :when (contains? item "directive")]
    (let [line (get (n/notation->text item) "text")
          parsed (parse/parse-line line)]
      (is (nil? (schema/explain (select-keys parsed [:directive :syntax :args]))) (str name ": " line)))))

(deftest every-written-directive-is-valid-pebblescript
  (doseq [o nt/every-object
          :let [line (get (n/notation->text o) "text")]]
    (is (nil? (schema/explain (select-keys (parse/parse-line line) [:directive :syntax :args]))) line)))

(deftest the-published-schema-is-generated
  (is (= (json/write-canonical (n/json-schema))
         (nt/read-file "schema/pebblescript-json-notation-v1.schema.json"))
      "Regenerate it with: bb notation:schema"))

(deftest the-command-line
  (require 'pebblestream.directives.notation-cli)
  (let [run (resolve 'pebblestream.directives.notation-cli/run)
        code (atom nil)
        call (fn [input & args]
               (let [err (java.io.StringWriter.)
                     out (with-in-str input
                           (with-out-str (binding [*err* err] (reset! code (run args)))))]
                 [@code out (str err)]))]
    (let [[c out err] (call "Note.\npebblestream:from:Accounts\npebblestream:coalesce" "to-json")]
      (is (= 0 c))
      (is (= [{"comment" "Note."} {"directive" "from" "sheets" ["Accounts"]} {"directive" "coalesce"}] (json/read-str out)))
      (is (string/starts-with? err "line 3: deprecated:")))
    (let [[c out] (call "[{\"comment\":\"Note.\"},{\"directive\":\"from\",\"sheets\":[\"Accounts\"]}]" "to-text" "-")]
      (is (= 0 c))
      (is (= "Note.\npebblestream:from(\"Accounts\")\n" out)))
    (let [[c _ err] (call "{\"directive\":\"sum\"}" "to-text")]
      (is (= 1 c))
      (is (re-find #"column" err)))
    (let [[c out] (call "{" "to-text" "--json")]
      (is (= 1 c))
      (is (false? (get (json/read-str out) "ok"))))
    (is (= 2 (first (call "" "to-yaml"))))))
