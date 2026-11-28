;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns pebblestream.directives.time-series-test
  (:require [clojure.test :refer [deftest is testing]]
            [pebblestream.directives.parse :as parse]
            [pebblestream.directives.schema :as s]))

(defn- valid? [line]
  (let [p (parse/parse-line line)]
    (and (not (:error p)) (nil? (s/explain (select-keys p [:directive :syntax :args]))))))

(deftest accepted-forms
  (doseq [line ["pebblestream:time-series(\"treasury.par-yield-curve@1\", \"run-time\", \"on\", \"2026-11-27\")"
                "pebblestream:time-series(\"freddiemac.pmms@1\", \"run-time\", \"as-of\", \"2026-11-25\")"
                "pebblestream:time-series(\"ecb.estr@1\", \"run-time\", \"between\", \"2026-11-01\", \"2026-11-27\")"
                "pebblestream:time-series(\"boe.sonia@1\", \"2026-11-24T12:00:00Z\", \"on\", \"2026-11-20\")"
                "pebblestream:time-series(\"boe.sonia@1\", \"2026-11-24T07:00:00-05:00\", \"on\", 46351)"
                "pebblestream:time-series(\"boe.sonia@1\", 46350.5, \"as-of\", 46351)"
                "pebblestream:time-series(Inputs!B1, Inputs!B2, Inputs!B3, Inputs!B4, Inputs!B5)"
                "pebblestream:time-series(Inputs!B1, Inputs!B2, Inputs!B3, Inputs!B4)"]]
    (is (valid? line) line)))

(deftest refused-forms
  (doseq [line ["pebblestream:time-series(\"treasury.par-yield-curve\", \"run-time\", \"on\", \"2026-11-27\")"  ; no version
                "pebblestream:time-series(\"ecb.estr@1\", \"on\", \"2026-11-27\")"                               ; no known-at
                "pebblestream:time-series(\"ecb.estr@1\", \"run-time\", \"on\", \"2026-11-01\", \"2026-11-27\")"   ; on with two dates
                "pebblestream:time-series(\"ecb.estr@1\", \"run-time\", \"between\", \"2026-11-01\")"             ; between with one
                "pebblestream:time-series(\"ecb.estr@1\", \"run-time\", \"latest\", \"2026-11-01\")"              ; unknown mode
                "pebblestream:time-series(\"ecb.estr@1\", \"2026-11-24\", \"on\", \"2026-11-20\")"                ; bare-date known-at
                "pebblestream:time-series(\"ecb.estr@1\", \"2026-11-24T12:00:00\", \"on\", \"2026-11-20\")"       ; date-time without a zone
                "pebblestream:time-series(B1, \"run-time\", \"on\", \"2026-11-20\")"                              ; unqualified reference
                "pebblestream:time-series"]]                                                                       ; no arguments
    (is (not (valid? line)) line)))

(deftest between-order
  (is (not (valid? "pebblestream:time-series(\"ecb.estr@1\", \"run-time\", \"between\", \"2026-11-27\", \"2026-11-01\")"))
      "start after end is refused when both dates are literal")
  (is (valid? "pebblestream:time-series(\"ecb.estr@1\", \"run-time\", \"between\", Inputs!B4, \"2026-11-01\")")
      "a date from a cell is checked when the directive runs"))

(def ts-sheet
  {:name "Rates" :headers ["path" "field" "raw" "value"]
   :directives [{:directive :time-series :args ["ecb.estr@1" "run-time" "on" "2026-11-27"]}]
   :formulas {}})

(defn- codes [sheets] (mapv :code (:errors (s/spreadsheet-errors {:sheets sheets}))))

(deftest worksheet-rules
  (is (empty? (codes [ts-sheet])))
  (testing "a generated column beside the pull"
    (is (empty? (codes [(assoc ts-sheet :headers ["path" "field" "raw" "value" "Rate %"] :formulas {"Rate %" #{}})]))))
  (testing "the pull's columns may be in any order, and any may be left out"
    (is (empty? (codes [(assoc ts-sheet :headers ["value" "path"])])))
    (is (empty? (codes [(assoc ts-sheet :headers ["field" "Note" "raw"] :formulas {"Note" #{}})]))))
  (testing "a formula in a column the pull fills"
    (is (= [:formula-in-transformed-column] (codes [(assoc ts-sheet :formulas {"value" #{}})]))))
  (testing "two time-series directives"
    (is (= [:repeated-directive] (codes [(update ts-sheet :directives conj {:directive :time-series :args []})]))))
  (testing "time-series with another row-filling directive"
    (is (= [:excluded-together]
           (codes [(update ts-sheet :directives conj {:directive :generate-rows :args [10]})]))))
  (testing "both sides list the exclusion"
    (doseq [k [:from :join :outer-join :cartesian-product :generate-rows :match-rows :template-name]]
      (is (contains? (get-in s/all-directives [k :excludes]) :time-series) (name k)))))
