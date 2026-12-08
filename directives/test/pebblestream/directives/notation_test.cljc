;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns pebblestream.directives.notation-test
  "JSON Notation conversion, on the JVM and in JavaScript: the conformance
   cases (most taken from the PebbleScript reference's own examples), and a
   round trip of every directive with awkward text in every argument."
  (:require #?(:cljs ["fs" :as fs])
            [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [clojure.walk :as walk]
            [pebblestream.directives.notation :as n]
            [psosf.json :as json]))

(defn- exists? [path]
  #?(:cljs (fs/existsSync path) :default (.exists (java.io.File. ^String path))))

(defn read-file
  "A file by its path from the repository root; the tests also run from
   directives/ (clojure -M:test)."
  [path]
  (let [p (if (exists? path) path (str "../" path))]
    #?(:cljs (fs/readFileSync p "utf8") :default (slurp p))))

(def cases (get (json/read-str (read-file "conformance/notation.json")) "cases"))

(defn same-numbers
  "JSON-shaped data with integral numbers as integers: 10.0 and 10 are the
   same JSON number, which Clojure's = doesn't see."
  [x]
  (walk/postwalk #(if (and (number? %) (not (integer? %)) (== % (Math/floor %))) (long %) %) x))

(defn- as-items [notation] (same-numbers (if (map? notation) [notation] notation)))

(deftest conformance-cases
  (is (< 80 (count cases)))
  (doseq [{:strs [name text notation error] :as c} cases]
    (testing name
      (cond
        (and error (contains? c "text"))
        (let [r (n/text->notation text)]
          (is (false? (get r "ok")) name)
          (is (seq (get r "errors")) name))

        error
        (let [r (n/notation->text notation)]
          (is (false? (get r "ok")) name)
          (is (string? (get-in r ["errors" 0 "message"])) name))

        :else
        (let [to-json (n/text->notation text)
              to-text (n/notation->text notation)
              canonical (get c "canonical-text" text)]
          (is (true? (get to-json "ok")) (str name ": " (get to-json "errors")))
          (is (= (as-items notation) (same-numbers (get to-json "notation"))) (str name ": text -> JSON"))
          (is (true? (get to-text "ok")) (str name ": " (get to-text "errors")))
          (is (= canonical (get to-text "text")) (str name ": JSON -> text"))
          (testing "the canonical text is a fixed point"
            (is (= (as-items notation) (same-numbers (get (n/text->notation canonical) "notation"))) name)))))))

(deftest warnings-carry-their-line
  (let [r (n/text->notation "A comment.\npebblestream:hint(\"path\", \"C:\\data\")\npebblestream:coalesce")]
    (is (true? (get r "ok")))
    (is (= [[2 "ambiguous-backslash"] [3 "deprecated"]]
           (mapv (juxt #(get % "line") #(get % "code")) (get r "warnings"))))))

(deftest errors-name-the-line-and-the-item
  (is (= [2 4] (mapv #(get % "line") (get (n/text->notation "ok\npebblestream:nope\nfine\npebblestream:sum()") "errors"))))
  (is (= [1] (mapv #(get % "item") (get (n/notation->text [{"comment" "x"} {"directive" "nope"}]) "errors")))))

;; ========================================================
;; Every directive, with awkward text in every argument
;; ========================================================

(def awkward-text
  "Strings that exercise quoting: separators, brackets, quotes, backslashes,
   the & and : the syntax uses, text that looks like a cell reference or a
   number, leading and trailing spaces, non-ASCII, and the empty string."
  ["Amount ($)" "a, b" "x)" "(y" "12\" pipe" "C:\\data" "C:\\" "a&b" "\"<=\"&\"B\"" "Date:desc"
   "Inputs!B2" "42" " padded " "Größe — 合計" "" "pebblestream:out" "it's"])

(def sheet-names
  "Awkward worksheet names Excel allows: separators, quotes, brackets, digits,
   spaces, non-ASCII, and the 31-character maximum."
  ["Rate Table" "a, b" "x)" "O'Brien" "12\" pipe" "a&b" "2026" " padded " "Größe — 合計" "Inputs!B2"
   "(y" "pebblestream" "abcdefghijklmnopqrstuvwxyz01234"])

(def numbers
  "Including numbers some platforms write with an exponent (0.0001 and
   12345678.5 on the JVM, 1E-05 on .NET), which must come out in plain decimal."
  [0 -3 2.5 1000000 0.125 0.0001 12345678.5 -0.00001 9007199254740991])

(def refs [{"ref" "Inputs!B2"} {"ref" "'Rate Table'!$C$4"} {"ref" "'O''Brien'!A1"}])

(defn- sample [t i]
  (case t
    (:text :name) (nth awkward-text (mod i (count awkward-text)))
    :sheet (nth sheet-names (mod i (count sheet-names)))
    :number (nth numbers (mod i (count numbers)))
    ;; generate-rows' count: a number, or a reference (written in quotes)
    :count (if (even? i) (nth numbers (mod i (count numbers))) (nth refs (mod i (count refs))))
    :value (if (even? i) (nth awkward-text (mod i (count awkward-text))) (nth numbers (mod i (count numbers))))
    :sort-column (cond-> {"column" (nth awkward-text (mod i (count awkward-text)))}
                   (odd? i) (assoc "order" (if (zero? (mod i 3)) "asc" "desc")))
    :predicate (case (mod i 3)
                 0 (nth awkward-text (mod i (count awkward-text)))
                 1 {"operator" (nth ["=" "<>" "<" "<=" ">" ">="] (mod i 6)) "column" (nth awkward-text (mod (inc i) (count awkward-text)))}
                 2 (nth refs (mod i (count refs))))))

(defn- objects-for
  "JSON Notation objects for directive d: every argument present, every
   optional argument left out, and every argument a cell reference."
  [d shape i]
  (let [full (fn [with-opt? ref?]
               (into {"directive" d}
                     (for [{:keys [slot key type fields]} shape
                           :when (or with-opt? (not= :opt slot))]
                       [key (let [v (fn [t j] (if (and ref? (not (#{:sort-column :predicate :name} t)))
                                                (nth refs (mod j (count refs)))
                                                (sample t j)))]
                              (case slot
                                (:one :opt) (v type i)
                                :many [(v type i) (v type (+ i 1)) (v type (+ i 2))]
                                :pairs (let [[[k1 t1] [k2 t2]] fields]
                                         [{k1 (v t1 i) k2 (v t2 (+ i 1))}
                                          {k1 (v t1 (+ i 2)) k2 (v t2 (+ i 3))}])))])))]
    [(full true false) (full false false) (full true true)]))

(def special-objects
  [{"directive" "filter" "conditions" [{"column" "Active (y/n)"}]}
   {"directive" "filter" "conditions" [{"column" "a, b" "predicate" ">0"}
                                       {"column" "C:\\data" "predicate" {"operator" "<=" "column" "12\" pipe"}}
                                       {"column" {"ref" "Inputs!A1"} "predicate" {"operator" ">" "column" {"ref" "'Rate Table'!$C$4"}}}
                                       {"column" "x" "predicate" {"ref" "Inputs!B2"}}]}
   {"directive" "prune" "conditions" [{"column" "Total" "predicate" "Date:desc"}]}
   {"directive" "sorted"}
   {"directive" "sorted" "order" "asc"}
   {"directive" "sorted" "priority" 2}
   {"directive" "sorted" "order" "desc" "priority" {"ref" "Inputs!B9"}}
   {"directive" "time-series" "dataset" "treasury.par-yield-curve@1" "known-at" "run-time" "mode" "on" "date" "2026-11-27"}
   {"directive" "time-series" "dataset" "ecb.estr@1" "known-at" 46000.5 "mode" "as-of" "date" 46000}
   {"directive" "time-series" "dataset" "ecb.estr@1" "known-at" "2026-11-24T12:00:00Z" "mode" "between" "start" "2026-11-01" "end" "2026-11-27"}
   {"directive" "time-series" "dataset" {"ref" "Inputs!B1"} "known-at" {"ref" "Inputs!B2"} "mode" {"ref" "Inputs!B3"} "date" {"ref" "Inputs!B4"}}])

(def every-object
  "JSON Notation for every directive: the special forms, then each shaped
   directive with every awkward string, number and reference."
  (concat special-objects
          (for [[d shape] (sort-by key n/shapes)
                :when (vector? shape)
                i (range (count awkward-text))
                o (objects-for d shape i)]
            o)))

(deftest every-directive-round-trips
  (let [objects every-object]
    (is (< 1000 (count objects)))
    (doseq [o objects]
      (let [{:strs [ok text errors]} (n/notation->text o)]
        (is (true? ok) (str (pr-str o) " " errors))
        (when ok
          (is (string/starts-with? text (str "pebblestream:" (get o "directive"))))
          (let [back (n/text->notation text)]
            (is (= [o] (get back "notation")) (str "round trip of " text))
            (when-not (n/deprecated? (get o "directive"))
              (is (empty? (get back "warnings")) (str "written text draws no warning: " text)))
            (is (= text (get (n/notation->text (get back "notation")) "text")) text)))))))

(deftest an-annotation-of-every-directive-round-trips
  (let [items (into [{"comment" "Every directive, in one annotation."}]
                    (concat special-objects
                            (for [[d shape] (sort-by key n/shapes) :when (vector? shape)]
                              (first (objects-for d shape 3)))))
        text (get (n/notation->text items) "text")]
    (is (string? text))
    (is (= items (get (n/text->notation text) "notation")))))
