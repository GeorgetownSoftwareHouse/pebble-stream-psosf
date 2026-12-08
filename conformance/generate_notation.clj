;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

;; Writes the JSON Notation conformance cases into conformance/notation.json.
;;
;;   bb conformance:generate-notation
;;
;; The expected results never come from the converter. Most cases are the
;; PebbleScript reference's own examples: every textual block immediately
;; followed by a JSON block becomes cases pairing each text line with its
;; JSON. The rest are written by hand below. Each case says what a converter
;; must produce in both directions:
;;
;;   text -> JSON   text->notation(text) has notation equal to "notation"
;;   JSON -> text   notation->text(notation) is "canonical-text" (or "text")
;;
;; An error case gives "text" or "notation" with "error": true, and the
;; converter must refuse it.

(ns generate-notation
  (:require [cheshire.core :as cheshire]
            [clojure.java.io :as io]
            [clojure.string :as string]))

(def reference "docs/pebblescript-reference.md")

(defn- fenced-blocks
  "The reference's fenced code blocks, in order: [{:lang :text :end-line}]."
  [lines]
  (loop [ls (map-indexed vector lines) open nil acc [] out []]
    (if-let [[i l] (first ls)]
      (cond
        (and (nil? open) (re-matches #"```(\w*)\s*" l))
        (recur (rest ls) {:lang (second (re-matches #"```(\w*)\s*" l)) :start i} [] out)
        (and open (re-matches #"```\s*" l))
        (recur (rest ls) nil [] (conj out (assoc open :text (string/join "\n" acc) :end i)))
        open (recur (rest ls) open (conj acc l) out)
        :else (recur (rest ls) nil acc out))
      out)))

(defn- json-values [s]
  (with-open [r (java.io.PushbackReader. (java.io.StringReader. s))]
    (doall (cheshire/parsed-seq r))))

(defn- unique-names
  "Numbers cases whose names repeat (several examples under one heading)."
  [cases]
  (let [counts (frequencies (map #(get % "name") cases))]
    (first (reduce (fn [[out seen] c]
                     (let [n (get c "name") k (inc (get seen n 0))]
                       [(conj out (cond-> c (> (counts n) 1) (assoc "name" (str n "-" k))))
                        (assoc seen n k)]))
                   [[] {}] cases))))

(defn- reference-cases []
  (let [lines (string/split-lines (slurp reference))
        blocks (fenced-blocks lines)
        heading-before (fn [i] (some #(when (re-matches #"#{2,5} .*" (nth lines %)) (string/replace (nth lines %) #"^#+ " ""))
                                     (range i -1 -1)))]
    (unique-names
     (mapcat
      (fn [[a b]]
        (when (and (= "" (:lang a)) (= "json" (:lang b))
                   ;; the JSON block follows the text block, with nothing but blank lines between
                   (every? string/blank? (subvec (vec lines) (inc (:end a)) (:start b))))
          (let [text-lines (remove string/blank? (string/split-lines (:text a)))
                values (json-values (:text b))
                where (heading-before (:start a))
                slug (-> where string/lower-case (string/replace #"[^a-z0-9]+" "-") (string/replace #"^-|-$" ""))]
            (cond
              ;; one annotation: the whole text block is the array
              (and (= 1 (count values)) (sequential? (first values)))
              [{"name" (str "reference-" slug "-annotation")
                "source" (str "PebbleScript reference, " where)
                "text" (:text a) "notation" (first values)}]
              ;; one directive per line
              (and (= (count text-lines) (count values))
                   (every? #(string/starts-with? (string/triml %) "pebblestream:") text-lines))
              (map-indexed (fn [i [t v]]
                             {"name" (str "reference-" slug)
                              "source" (str "PebbleScript reference, " where)
                              "text" (string/trim t) "notation" v})
                           (map vector text-lines values))
              :else
              (binding [*out* *err*]
                (println "Skipped an example under" (pr-str where) "whose text and JSON don't pair up.")
                nil)))))
      (partition 2 1 blocks)))))

(def hand-cases
  "Forms the reference describes in prose, and errors."
  [;; ---- text that is read, then written back in canonical form ----------------
   {"name" "colon-form-is-read-and-written-with-parentheses"
    "text" "pebblestream:from:Accounts:Ledger"
    "notation" {"directive" "from" "sheets" ["Accounts" "Ledger"]}
    "canonical-text" "pebblestream:from(\"Accounts\", \"Ledger\")"}
   {"name" "unquoted-names-are-quoted"
    "text" "pebblestream:join(Rates, id, rate-id)"
    "notation" {"directive" "join" "sheet" "Rates" "on" [{"column" "id" "source-column" "rate-id"}]}
    "canonical-text" "pebblestream:join(\"Rates\", \"id\", \"rate-id\")"}
   {"name" "empty-parentheses-become-bare"
    "text" "pebblestream:unique()"
    "notation" {"directive" "unique"}
    "canonical-text" "pebblestream:unique"}
   {"name" "join-without-pairs"
    "text" "pebblestream:join(\"Rates\")"
    "notation" {"directive" "join" "sheet" "Rates"}}
   {"name" "explicit-ascending-order-is-kept"
    "text" "pebblestream:sort(\"Date\":asc, \"Amount\")"
    "notation" {"directive" "sort" "columns" [{"column" "Date" "order" "asc"} {"column" "Amount"}]}}
   {"name" "sorted-priority-without-order"
    "text" "pebblestream:sorted(3)"
    "notation" {"directive" "sorted" "priority" 3}}
   {"name" "doubled-quote"
    "text" "pebblestream:group(\"12\"\" pipe\")"
    "notation" {"directive" "group" "columns" ["12\" pipe"]}}
   {"name" "backslash-escaped-quote-is-written-doubled"
    "text" "pebblestream:group(\"12\\\" pipe\")"
    "notation" {"directive" "group" "columns" ["12\" pipe"]}
    "canonical-text" "pebblestream:group(\"12\"\" pipe\")"}
   {"name" "doubled-backslash"
    "text" "pebblestream:hint(\"path\", \"C:\\\\data\")"
    "notation" {"directive" "hint" "key" "path" "value" "C:\\data"}}
   {"name" "decimal-number"
    "text" "pebblestream:pivot(\"Fund\", 0.5, \"Amount\", \"number\")"
    "notation" {"directive" "pivot" "category-column" "Fund" "value" 0.5 "value-column" "Amount" "filter-type" "number"}}
   {"name" "small-decimal-in-plain-decimal"
    "text" "pebblestream:pivot(\"Fund\", 0.0001, \"Amount\", \"number\")"
    "notation" {"directive" "pivot" "category-column" "Fund" "value" 0.0001 "value-column" "Amount" "filter-type" "number"}}
   {"name" "largest-exact-integer"
    "text" "pebblestream:generate-rows(9007199254740991)"
    "notation" {"directive" "generate-rows" "count" 9007199254740991}}
   {"name" "integral-decimal-is-written-as-an-integer"
    "text" "pebblestream:generate-rows(10.0)"
    "notation" {"directive" "generate-rows" "count" 10.0}
    "canonical-text" "pebblestream:generate-rows(10)"}
   {"name" "generate-rows-count-from-a-quoted-reference"
    "text" "pebblestream:generate-rows(\"'Program Length'!$A$2\")"
    "notation" {"directive" "generate-rows" "count" {"ref" "'Program Length'!$A$2"}}}
   {"name" "generate-rows-count-unquoted-reference-is-written-quoted"
    "text" "pebblestream:generate-rows(Settings!$B$1)"
    "notation" {"directive" "generate-rows" "count" {"ref" "Settings!$B$1"}}
    "canonical-text" "pebblestream:generate-rows(\"Settings!$B$1\")"}
   {"name" "operator-joined-to-a-cell"
    "text" "pebblestream:prune(\"Total\", \">=\"&Limits!$B$2)"
    "notation" {"directive" "prune" "conditions" [{"column" "Total" "predicate" {"operator" ">=" "column" {"ref" "Limits!$B$2"}}}]}}
   {"name" "quoted-sheet-name-in-a-reference"
    "text" "pebblestream:from('Rate Table'!A1, \"Accounts\")"
    "notation" {"directive" "from" "sheets" [{"ref" "'Rate Table'!A1"} "Accounts"]}}
   {"name" "time-series-mode-in-a-cell-with-one-date"
    "text" "pebblestream:time-series(\"ecb.estr@1\", \"run-time\", Inputs!B3, Inputs!B4)"
    "notation" {"directive" "time-series" "dataset" "ecb.estr@1" "known-at" "run-time"
                "mode" {"ref" "Inputs!B3"} "date" {"ref" "Inputs!B4"}}}
   {"name" "template-out-style-without-styles"
    "text" "pebblestream:template-out-style"
    "notation" {"directive" "template-out-style"}}
   {"name" "annotation-with-blank-and-comment-lines"
    "text" "Opening note.\n\npebblestream:from(\"Accounts\")\n  indented comment"
    "notation" [{"comment" "Opening note."} {"comment" ""}
                {"directive" "from" "sheets" ["Accounts"]} {"comment" "  indented comment"}]}
   {"name" "empty-annotation"
    "text" ""
    "notation" []}

   ;; ---- text a converter refuses ---------------------------------------------
   {"name" "error-sheet-name-with-a-colon" "text" "pebblestream:from(\"Q1:Q2\")" "error" true}
   {"name" "error-unknown-directive" "text" "pebblestream:frobnicate(\"x\")" "error" true}
   {"name" "error-deprecated-group-sum" "text" "pebblestream:group-sum(\"Fund ID\", \"Amount\")" "error" true}
   {"name" "error-filter-unpaired-argument" "text" "pebblestream:filter(\"a\", \">0\", \"b\")" "error" true}
   {"name" "error-text-where-a-number-belongs" "text" "pebblestream:generate-rows(\"ten\")" "error" true}
   {"name" "error-too-many-arguments" "text" "pebblestream:sum(\"a\", \"b\", \"c\")" "error" true}
   {"name" "error-missing-argument" "text" "pebblestream:balance(\"a\", \"b\")" "error" true}
   {"name" "error-time-series-on-with-two-dates"
    "text" "pebblestream:time-series(\"ecb.estr@1\", \"run-time\", \"on\", \"2026-11-01\", \"2026-11-27\")" "error" true}
   {"name" "error-integer-too-large-to-read-exactly" "text" "pebblestream:generate-rows(9007199254740992)" "error" true}
   {"name" "error-unclosed-quote" "text" "pebblestream:from(\"Accounts)" "error" true}

   ;; ---- JSON a converter refuses ---------------------------------------------
   {"name" "error-unknown-key" "notation" {"directive" "sum" "column" "a" "new-colum" "b"} "error" true}
   {"name" "error-missing-required-key" "notation" {"directive" "join" "on" [{"column" "a" "source-column" "b"}]} "error" true}
   {"name" "error-null-value" "notation" {"directive" "sum" "column" "a" "new-column" nil} "error" true}
   {"name" "error-empty-array" "notation" {"directive" "from" "sheets" []} "error" true}
   {"name" "error-number-where-text-belongs" "notation" {"directive" "group" "columns" [5]} "error" true}
   {"name" "error-sheet-name-too-long" "notation" {"directive" "from" "sheets" ["abcdefghijklmnopqrstuvwxyz012345"]} "error" true}
   {"name" "error-key-group-as-a-reference" "notation" {"directive" "id" "group" {"ref" "Inputs!B2"}} "error" true}
   {"name" "error-integer-too-large-to-write-exactly" "notation" {"directive" "generate-rows" "count" 1.0E16} "error" true}
   {"name" "error-unqualified-reference" "notation" {"directive" "generate-rows" "count" {"ref" "B2"}} "error" true}
   {"name" "error-condition-without-predicate-among-several"
    "notation" {"directive" "filter" "conditions" [{"column" "Active"} {"column" "Amount" "predicate" ">0"}]} "error" true}
   {"name" "error-unknown-operator"
    "notation" {"directive" "filter" "conditions" [{"column" "a" "predicate" {"operator" "!=" "column" "b"}}]} "error" true}
   {"name" "error-sort-order"
    "notation" {"directive" "sort" "columns" [{"column" "a" "order" "descending"}]} "error" true}
   {"name" "error-comment-with-line-break" "notation" {"comment" "one\ntwo"} "error" true}
   {"name" "error-comment-that-reads-as-a-directive" "notation" {"comment" "  pebblestream:out"} "error" true}
   {"name" "error-time-series-between-with-date"
    "notation" {"directive" "time-series" "dataset" "ecb.estr@1" "known-at" "run-time" "mode" "between" "date" "2026-11-27"} "error" true}
   {"name" "error-not-an-item" "notation" ["pebblestream:out"] "error" true}])

(let [cases (into (reference-cases) hand-cases)
      dups (for [[n c] (frequencies (map #(get % "name") cases)) :when (> c 1)] n)]
  (when (seq dups) (throw (ex-info (str "Duplicate case names: " (string/join ", " dups)) {})))
  (spit "conformance/notation.json"
        (str (cheshire/generate-string {"version" "1" "cases" cases} {:pretty true}) "\n"))
  (println "Wrote" (count cases) "notation cases to conformance/notation.json,"
           (count (filter #(string/starts-with? (get % "name") "reference-") cases)) "of them from the reference."))
