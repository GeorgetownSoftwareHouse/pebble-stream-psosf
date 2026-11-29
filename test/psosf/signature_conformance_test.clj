;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.signature-conformance-test
  "Runs every signature conformance case on the JVM."
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [psosf.json :as json]
            [psosf.sign :as sign]
            [psosf.signature-conformance :as sc]))

(deftest signature-cases
  (doseq [name (get (json/read-str (slurp (io/file "conformance" "signatures.json"))) "cases")]
    (let [c (json/read-str (slurp (io/file "conformance" "signatures" name "case.json")))
          r (sign/verify-entries (get-in c ["input" "entries"]) (sc/options c))]
      (testing name
        (is (empty? (sc/mismatches (get c "expect") r)) name)))))
