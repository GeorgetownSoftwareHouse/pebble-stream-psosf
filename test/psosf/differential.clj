;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.differential
  "Differential fuzzing: generated and mutated inputs, with the JVM's results,
   for the other platforms to reproduce.

     clojure -M:differential OUT.json [COUNT]

   Writes COUNT generated cases (default 2000) plus every input in
   fuzz/corpus/, each with the JVM's classification. The .NET tests and the
   Python tests (through libpsosf) classify the same inputs and must agree
   exactly. The JVM is fuzzed hardest, so any difference is a bug, or a
   cross-platform inconsistency, on the other platform.

   A finding is compared by its code, file, line and column, written
   code|file|line|column with - for a missing part; messages may be worded
   differently on each platform."
  (:require [clojure.java.io :as io]
            [clojure.string :as string]
            [clojure.test.check.generators :as gen]
            [psosf.api :as api]
            [psosf.fuzz-test :as fuzz]
            [psosf.json :as json]))

(defn projection [finding]
  (string/join "|" (for [k ["code" "file" "line" "column"]]
                     (let [v (get finding k)] (if (nil? v) "-" (str v))))))

(defn expectation
  "A classification result as the comparison sees it."
  [result]
  (into {"level" (get result "level")}
        (for [k ["errors" "warnings" "compatibility-errors"]]
          [k (vec (sort (map projection (get result k))))])))

(defn- base64 [bytes]
  (.encodeToString (java.util.Base64/getEncoder) (byte-array (map unchecked-byte bytes))))

(defn- classify-zip [bytes]
  (let [f (java.io.File/createTempFile "differential" ".psosf")]
    (try
      (with-open [o (java.io.FileOutputStream. f)] (.write o (byte-array (map unchecked-byte bytes))))
      (api/classify-file (str f) {})
      (finally (.delete f)))))

(defn cases [n]
  (concat
   ;; mutated archives, as entries
   (for [i (range n)]
     (let [entries (gen/generate fuzz/gen-mutated-entries 30 i)]
       {"name" (str "mutated-" i) "entries" entries "expect" (expectation (api/classify entries))}))
   ;; corrupted ZIP containers: each platform's ZIP reader differs
   (for [i (range (quot n 4))]
     (let [bytes (gen/generate fuzz/gen-corrupted-zip 30 i)]
       {"name" (str "zip-" i) "zip" (base64 bytes) "expect" (expectation (classify-zip bytes))}))
   ;; every past failure, as a manifest, a worksheet and a test name
   (for [f (sort-by str (.listFiles (io/file "fuzz/corpus")))
         :when (not= "README.md" (.getName f))
         :let [text (String. (java.nio.file.Files/readAllBytes (.toPath f)) "UTF-8")
               entries {"manifest.json" text "Accounts.csv" text}]]
     {"name" (str "corpus-" (.getName f)) "entries" entries "expect" (expectation (api/classify entries))})))

(defn -main [out & [n]]
  (let [cs (vec (cases (if n (Long/parseLong n) 2000)))]
    (io/make-parents out)
    (spit out (json/write-compact {"psosf-differential" 1 "cases" cs}))
    (println "Wrote" (count cs) "cases to" out)))
