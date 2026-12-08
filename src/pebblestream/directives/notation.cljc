;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns pebblestream.directives.notation
  "PebbleScript JSON Notation: converting between textual PebbleScript and its
   structured form, in both directions, as the PebbleScript reference defines
   (\"Converting between JSON and text\").

     text->notation   annotation text -> {\"ok\" true, \"notation\" [item ...], \"warnings\" [...]}
                                       or {\"ok\" false, \"errors\" [{\"line\" n, \"message\" ...}]}
     notation->text   an item, or an array of items -> {\"ok\" true, \"text\" \"...\"}
                                       or {\"ok\" false, \"errors\" [{\"item\" i, \"message\" ...}]}

   An item is a directive object, {\"directive\": \"join\", \"sheet\": ..., ...}, or
   a comment object, {\"comment\": \"one line of text\"}. Results are JSON-shaped
   data: string keys, strings, numbers, booleans, vectors and maps.

   Every directive's keys come from one table, `shapes`, which follows the
   reference's directive catalog; both directions read it, so they cannot
   drift apart. Text is always written in canonical form: parentheses (the
   colon form is read but never written), every string quoted, and the bare
   form for a directive with no arguments present.

   The conversion checks shape only: the keys, which are required, and what
   each holds. Whether a column exists, or a directive's requires and
   excludes are met, is for the check (pebblestream.directives.check) and
   the compiler."
  (:require [clojure.string :as string]
            [pebblestream.directives.parse :as parse]
            [pebblestream.parse-str :as parse-str]
            [psosf.text :as text]))

;; ========================================================
;; Shapes: each directive's keys, in text position order
;; ========================================================
;;
;; A shape is a vector of slots, consumed left to right by text position:
;;   {:slot :one   :key k :type t}           one required argument
;;   {:slot :opt   :key k :type t}           one optional argument (trailing)
;;   {:slot :many  :key k :type t :min n}    every remaining argument, as an array
;;   {:slot :pairs :key k :fields [[k1 t1] [k2 t2]] :min n}
;;                                           remaining arguments two at a time,
;;                                           as an array of objects
;; or a keyword naming a directive with its own rules (:filter, :sorted,
;; :time-series).
;;
;; Types: :text, :sheet (a worksheet name), :name (text that can't be a cell
;; reference), :number, :value (text or number), :sort-column, :predicate,
;; :count (a number, or a cell reference written inside quotes, as
;; generate-rows takes it). Every type also accepts a cell reference.

(defn- one [k t] {:slot :one :key k :type t})
(defn- opt [k t] {:slot :opt :key k :type t})
(defn- many [k t n] {:slot :many :key k :type t :min n})
(defn- pairs [k f1 f2 n] {:slot :pairs :key k :fields [f1 f2] :min n})

(def ^:private no-argument-directives
  ["unique" "grouped" "warn" "fail" "not-blank" "ignore" "do-not-compile" "out"
   "expand" "coalesce"
   "text" "number" "boolean" "date"
   "workflow-each" "workflow-group" "workflow-all" "workflow-filter"
   "block-id" "template-row" "template-column" "leftmost-column" "rightmost-column"
   "top-row" "bottom-row" "block-row-count" "row-oriented-headers" "column-oriented-headers"
   "template-out-header" "template-out-cell" "template-out-down" "template-out-right"
   "template-out-group" "template-out-value-type" "template-out-generate-clean"])

(def shapes
  "Directive name -> shape, for every directive that has a JSON Notation."
  (merge
   (zipmap no-argument-directives (repeat []))
   (let [join [(one "sheet" :sheet)
               (pairs "on" ["column" :text] ["source-column" :text] 0)]
         aggregate [(one "column" :text) (opt "new-column" :text)]
         numbered (fn [n] (mapv #(one (str "column-" %) :text) (range 1 (inc n))))]
     {"from"              [(many "sheets" :sheet 1)]
      "cartesian-product" [(many "sheets" :sheet 1)]
      "join"              join
      "outer-join"        join
      "filter"            :filter
      "prune"             :filter
      "sort"              [(many "columns" :sort-column 1)]
      "header-map"        [(pairs "mappings" ["column" :text] ["new-column" :text] 1)]
      "group"             [(many "columns" :text 1)]
      "sum"               aggregate
      "min"               aggregate
      "max"               aggregate
      "average"           aggregate
      "mult"              aggregate
      "equal"             aggregate
      "ratio"             aggregate
      "balance"           [(one "column" :text) (one "new-column-1" :text) (one "new-column-2" :text)]
      "yield"             (conj (numbered 4) (one "new-column" :text))
      "npv"               (conj (numbered 4) (one "new-column" :text))
      "pivot"             [(one "category-column" :text) (one "value" :value) (one "value-column" :text)
                           (one "filter-type" :text) (opt "filter-value" :value)]
      "apportion"         (numbered 4)
      "relieve"           (numbered 4)
      "paths"             (numbered 3)
      "paths-operation"   [(one "operation" :text) (one "new-column" :text)]
      "match-rows"        [(one "sheet" :sheet)]
      "generate-rows"     [(one "count" :count)]
      "stop"              [(opt "max-rows" :number)]
      "time-series"       :time-series
      "sorted"            :sorted
      "allowed-values"    [(many "values" :value 1)]
      "hint"              [(one "key" :text) (opt "value" :text)]
      "identical-columns" [(many "sheets" :sheet 1)]
      "id"                [(opt "group" :name)]
      "workflow-iterate"  [(one "iterations" :number)]
      "workflow-terminate" [(one "max-iterations" :number)]
      "template-name"     [(one "name" :text)]
      "template-out-style" [(many "styles" :text 0)]})))

(def ^:private special-keys
  {:filter      #{"conditions"}
   :sorted      #{"order" "priority"}
   :time-series #{"dataset" "known-at" "mode" "date" "start" "end"}})

(defn- shape-keys [shape]
  (if (keyword? shape) (special-keys shape) (set (map :key shape))))

(def ^:private no-notation
  "Directives the parser knows that have no JSON Notation, and why."
  (merge
   (zipmap ["group-unique" "group-sum" "group-ratio"]
           (repeat (str "is deprecated and has no JSON Notation. Write group with a sub-directive instead: "
                        "group-sum(\"Fund ID\", \"Amount\") becomes group(\"Fund ID\") and sum(\"Amount\"); "
                        "group-ratio becomes group and ratio; group-unique(\"A\", \"B\") becomes group(\"A\", \"B\").")))
   (zipmap ["div-0" "header-count" "split"]
           (repeat "is deprecated and has no JSON Notation."))
   {"regex" "is disabled and has no JSON Notation."}
   (zipmap ["board-state" "board-feeds" "board-retain" "board-status"]
           (repeat "has no JSON Notation yet; it will be added once its signature is confirmed."))
   (zipmap ["http" "method" "send" "expect" "response" "poll" "callback" "files" "directory"
            "upload" "download" "remove" "rename" "sql" "select" "where" "order-by" "limit"
            "insert" "update" "set" "call" "queue" "email"]
           (repeat "is a proposed connector directive and has no JSON Notation yet."))))

(declare deprecation-warnings)

(defn deprecated?
  "Whether directive d has JSON Notation but is deprecated: reading it warns."
  [d]
  (contains? deprecation-warnings d))

(def ^:private deprecation-warnings
  {"coalesce" (str "coalesce is deprecated: group collapses each group into one row by default, "
                   "so coalesce can be left out.")})

(def ^:private operators #{"=" "<>" "<" "<=" ">" ">="})

;; ========================================================
;; Values
;; ========================================================

(def ^:private cell-ref
  #"^(?:'(?:[^']|'')+'|[A-Za-z_][A-Za-z0-9_.]*)!\$?[A-Za-z]{1,3}\$?[0-9]+$")

(defn- json-ref? [v]
  (and (map? v) (= #{"ref"} (set (keys v)))))

(defn- floor* [x] #?(:cljr (Math/Floor (double x)) :default (Math/floor x)))

(defn- plain-decimal
  "The shortest text of a double, which each platform writes in its own way
   (1.0E-4 on the JVM, 0.0001 in JavaScript, 1E-04 on .NET), in plain
   decimal, the same everywhere: the digits are moved, never recomputed."
  [s]
  (if-let [[_ sign int-part frac exp] (re-matches #"(-?)([0-9]+)(?:\.([0-9]+))?[eE]([+-]?[0-9]+)" s)]
    (let [digits (str int-part frac)
          point (+ (count int-part)
                   (#?(:clj Long/parseLong :cljr Int64/Parse :cljs js/parseInt) (string/replace exp "+" "")))
          [whole fraction] (cond
                             (<= point 0) ["0" (str (apply str (repeat (- point) "0")) digits)]
                             (>= point (count digits)) [(str digits (apply str (repeat (- point (count digits)) "0"))) ""]
                             :else [(subs digits 0 point) (subs digits point)])
          whole (string/replace whole #"^0+(?=[0-9])" "")
          fraction (string/replace fraction #"0+$" "")]
      (str sign whole (when (seq fraction) (str "." fraction))))
    s))

(defn- number-text
  "A number as text writes it, the same on every platform: integers without a
   decimal point, other numbers in plain decimal. nil when the number can't be
   written so every platform reads it back exactly: an integer beyond
   2^53 - 1, or a number that isn't finite."
  [x]
  (cond
    ;; beyond 2^53 - 1 an integer can't be read back exactly on every platform
    (integer? x) (when (<= (if (neg? x) (- x) x) 9007199254740991) (str x))
    (not (== x x)) nil
    (== x (floor* x)) (when (<= (if (neg? x) (- x) x) 9007199254740991) (str (long x)))
    :else (let [s (plain-decimal (text/number->string x))]
            (when (re-matches #"-?[0-9]+(\.[0-9]+)?" s) s))))

(def ^:private sheet-name-pattern
  "Excel's rules for a worksheet name: 1 to 31 characters, none of \\ / ? * [ ] :"
  "^[^\\\\/?*\\[\\]:]{1,31}$")

(defn- sheet-name? [s]
  (and (string? s) (boolean (re-matches (re-pattern sheet-name-pattern) s))))

(defn- type-name [t]
  (case t :text "text" :name "text, not a cell reference" :number "a number" :value "text or a number"
          :count "a number, or a cell reference in quotes such as \"'Run Settings'!$B$1\""
          :sheet "a worksheet name: 1 to 31 characters, none of \\ / ? * [ ] :"
          :sort-column "a sort column" :predicate "a predicate"))

;; ---- text -> JSON: one parsed argument -------------------------------------

(defn- arg->json
  "A parsed argument as JSON Notation, or {::error message}."
  [t v]
  (let [bad (fn [] {::error (str "must be " (type-name t) ", not " (pr-str v) ".")})]
    (cond
      ;; a bare cell reference stands for any argument but a :name
      (and (map? v) (contains? v :ref) (= 1 (count v)) (not= t :name))
      (if (= t :sort-column) {"column" {"ref" (:ref v)}} {"ref" (:ref v)})

      (= t :text)
      (cond (string? v) v
            (number? v) (or (number-text v) (bad))
            :else (bad))

      (= t :name) (if (string? v) v (bad))

      (= t :sheet)
      (let [s (cond (string? v) v (number? v) (number-text v))]
        (if (sheet-name? s) s (bad)))

      (= t :number) (if (number? v) v (bad))

      ;; generate-rows takes its count as a number, or as a cell reference
      ;; written inside quotes: "'Run Settings'!$B$1".
      (= t :count)
      (cond (number? v) v
            (and (string? v) (re-matches cell-ref v)) {"ref" v}
            :else (bad))

      (= t :value) (if (or (string? v) (number? v)) v (bad))

      (= t :sort-column)
      (cond (string? v) {"column" v}
            (number? v) {"column" (number-text v)}
            (and (map? v) (contains? v :order))
            {"column" (:column v) "order" (name (:order v))}
            :else (bad))

      (= t :predicate)
      (cond (or (string? v) (number? v)) (if (number? v) (number-text v) v)
            (and (map? v) (contains? v :operator))
            (if-not (operators (:operator v))
              {::error (str "the operator " (pr-str (:operator v)) " must be one of = <> < <= > >=.")}
              {"operator" (:operator v)
               "column" (if (:ref v) {"ref" (:ref v)} (:column v))})
            :else (bad))

      :else (bad))))

;; ---- JSON -> text: one value -----------------------------------------------

(defn- ref-text
  "The text of a {\"ref\": ...} object, or {::error message}."
  [v]
  (let [r (get v "ref")]
    (if (and (string? r) (re-matches cell-ref r))
      r
      {::error (str "the cell reference " (pr-str r) " must name its worksheet, as in Inputs!B2 or 'Rate Table'!$C$4.")})))

(defn- value->text
  "The text of one JSON Notation value of type t, or {::error message}."
  [t v]
  (let [bad (fn [] {::error (str "must be " (type-name t) ".")})
        quoted (fn [s] (parse-str/quote-str s))
        number (fn [n] (or (number-text n) {::error (str "the number " n " can't be written exactly: an integer must be within ±9007199254740991.")}))]
    (cond
      (nil? v) {::error "must be left out when absent, never null."}
      (= t :name) (if (string? v) (quoted v) (bad))
      ;; a count's cell reference is written inside quotes
      (= t :count) (cond (number? v) (number v)
                         (json-ref? v) (let [r (ref-text v)] (if (map? r) r (quoted r)))
                         :else (bad))
      (json-ref? v) (ref-text v)

      (= t :text) (if (string? v) (quoted v) (bad))
      (= t :sheet) (if (sheet-name? v) (quoted v) (bad))
      (= t :number) (if (number? v) (number v) (bad))
      (= t :value) (cond (string? v) (quoted v) (number? v) (number v) :else (bad))

      (= t :sort-column)
      (if-not (and (map? v) (contains? v "column") (every? #{"column" "order"} (keys v)))
        {::error "must be an object with \"column\" and, optionally, \"order\"."}
        (let [c (get v "column") o (get v "order")]
          (cond
            (and (contains? v "order") (not (#{"asc" "desc"} o)))
            {::error "\"order\" must be \"asc\" or \"desc\"."}
            (json-ref? c)
            (if o
              {::error "a column given as a cell reference can't carry a sort order."}
              (ref-text c))
            (string? c) (str (quoted c) (when o (str ":" o)))
            :else {::error "\"column\" must be text."})))

      (= t :predicate)
      (cond
        (string? v) (quoted v)
        (number? v) (quoted (number-text v))
        (map? v)
        (if-not (= #{"operator" "column"} (set (keys v)))
          {::error "a column predicate has exactly \"operator\" and \"column\"."}
          (let [o (get v "operator") c (get v "column")]
            (cond
              (not (operators o)) {::error "\"operator\" must be one of = <> < <= > >=."}
              (json-ref? c) (let [r (ref-text c)] (if (map? r) r (str (quoted o) "&" r)))
              (string? c) (str (quoted o) "&" (quoted c))
              :else {::error "\"column\" must be text."})))
        :else (bad))

      :else (bad))))

;; ========================================================
;; Text -> JSON Notation
;; ========================================================

(defn- slots->json
  "Reads positional arguments into keys by a shape's slots. Returns
   {:keys {...}} or {:error message}."
  [d shape args]
  (loop [slots shape args args out {}]
    (if-let [{:keys [slot key type min fields]} (first slots)]
      (let [conv (fn [t v] (let [r (arg->json t v)]
                             (if (and (map? r) (::error r)) (throw (ex-info (str key " " (::error r)) {})) r)))]
        (case slot
          :one (if (empty? args)
                 {:error (str d " needs " (count (filter #(= :one (:slot %)) shape)) " or more arguments; \"" key "\" is missing.")}
                 (recur (rest slots) (rest args) (assoc out key (conv type (first args)))))
          :opt (if (empty? args)
                 (recur (rest slots) args out)
                 (recur (rest slots) (rest args) (assoc out key (conv type (first args)))))
          :many (cond
                  (< (count args) min) {:error (str d " needs at least " min " argument" (when (> min 1) "s") ".")}
                  (empty? args) (recur (rest slots) [] out)
                  :else (recur (rest slots) [] (assoc out key (mapv #(conv type %) args))))
          :pairs (let [[[k1 t1] [k2 t2]] fields]
                   (cond
                     (odd? (count args)) {:error (str d " takes its arguments in pairs (\"" k1 "\", \"" k2 "\"); one is unpaired.")}
                     (< (count args) (* 2 min)) {:error (str d " needs at least " min " pair" (when (> min 1) "s") " of arguments.")}
                     (empty? args) (recur (rest slots) [] out)
                     :else (recur (rest slots) []
                                  (assoc out key (mapv (fn [[a b]] {k1 (conv t1 a) k2 (conv t2 b)})
                                                       (partition 2 args))))))))
      (if (seq args)
        {:error (str d " takes at most " (count (filter #(#{:one :opt} (:slot %)) shape)) " argument"
                     (when (not= 1 (count (filter #(#{:one :opt} (:slot %)) shape))) "s") ".")}
        {:keys out}))))

(defn- filter->json [d args]
  (cond
    (= 1 (count args)) {:keys {"conditions" [{"column" (arg->json :text (first args))}]}}
    (and (seq args) (even? (count args)))
    {:keys {"conditions" (mapv (fn [[c p]] {"column" (arg->json :text c) "predicate" (arg->json :predicate p)})
                               (partition 2 args))}}
    :else {:error (str d " takes one column, or column and predicate pairs.")}))

(defn- sort-order [v]
  (cond (#{"asc" "desc"} v) v
        (#{:asc :desc} v) (name v)))

(defn- sorted->json [args]
  (let [[a b] args
        order-of (fn [v] (or (sort-order v) (when (and (map? v) (:ref v)) {"ref" (:ref v)})))
        priority-of (fn [v] (cond (number? v) v (and (map? v) (:ref v)) {"ref" (:ref v)}))]
    (cond
      (empty? args) {:keys {}}
      (> (count args) 2) {:error "sorted takes at most an order and a priority."}
      (= 2 (count args))
      (if (and (order-of a) (priority-of b))
        {:keys {"order" (order-of a) "priority" (priority-of b)}}
        {:error "sorted's arguments are an order (\"asc\" or \"desc\") and a priority (a number)."})
      (order-of a) {:keys {"order" (order-of a)}}
      (number? a) {:keys {"priority" a}}
      :else {:error "sorted's argument must be an order (\"asc\" or \"desc\") or a priority (a number)."})))

(defn- time-series->json [args]
  (let [[dataset known-at mode & dates] args
        n (count args)]
    (cond
      (not (<= 4 n 5)) {:error "time-series takes a dataset, known-at, mode and one or two dates."}
      :else
      (let [ref-mode? (and (map? mode) (:ref mode))
            base {"dataset" (arg->json :text dataset) "known-at" (arg->json :value known-at)
                  "mode" (if ref-mode? {"ref" (:ref mode)} mode)}
            dates (mapv #(arg->json :value %) dates)]
        (cond
          (and (not ref-mode?) (not (#{"on" "as-of" "between"} mode)))
          {:error "time-series's mode must be \"on\", \"as-of\" or \"between\"."}
          (and (#{"on" "as-of"} mode) (not= 1 (count dates)))
          {:error (str "time-series with mode \"" mode "\" takes exactly one date.")}
          (and (= "between" mode) (not= 2 (count dates)))
          {:error "time-series with mode \"between\" takes exactly two dates, a start and an end."}
          (= 1 (count dates)) {:keys (assoc base "date" (first dates))}
          :else {:keys (assoc base "start" (first dates) "end" (second dates))})))))

(defn- first-error
  "The first {::error} inside converted keys, as a message, or nil."
  [d m]
  (let [found (atom nil)
        walk (fn walk [path x]
               (cond
                 @found nil
                 (and (map? x) (::error x)) (reset! found (str d ": " (string/join " " (remove nil? path)) " " (::error x)))
                 (map? x) (doseq [[k v] x] (walk (conj path k) v))
                 (vector? x) (doseq [v x] (walk path v))))]
    (walk [] m)
    @found))

(defn directive->notation
  "One directive line as a JSON Notation object. Returns
   {\"ok\" true, \"notation\" {...}, \"warnings\" [...]} or
   {\"ok\" false, \"error\" message}."
  [line]
  (let [{:keys [error directive args warnings]} (parse/parse-line line)]
    (if error
      {"ok" false "error" error}
      (let [d (name directive)
            shape (get shapes d)]
        (cond
          (no-notation d) {"ok" false "error" (str d " " (no-notation d))}
          (nil? shape) {"ok" false "error" (str "Unknown directive " d ".")}
          :else
          (let [{:keys [error] :as r}
                (try
                  (case shape
                    :filter (filter->json d args)
                    :sorted (sorted->json args)
                    :time-series (time-series->json args)
                    (slots->json d shape args))
                  (catch #?(:cljs :default :default Exception) e {:error (str d ": " (ex-message e))}))
                problem (or error (first-error d (:keys r)))]
            (if problem
              {"ok" false "error" problem}
              {"ok" true
               "notation" (merge {"directive" d} (:keys r))
               "warnings" (cond-> (mapv (fn [w] {"code" (name (:code w)) "message" (:message w)}) warnings)
                            (deprecation-warnings d)
                            (conj {"code" "deprecated" "message" (deprecation-warnings d)}))})))))))

(defn- annotation-lines
  "An annotation's lines: line breaks may be \\n or \\r\\n, and a final line
   break does not start another line."
  [s]
  (if (= "" s) [] (string/split (string/replace s #"\r?\n$" "") #"\r?\n" -1)))

(defn text->notation
  "An annotation (the full text of a header note, one item per line) as JSON
   Notation. A line beginning with pebblestream: is a directive; any other
   line is a comment, kept exactly. Returns
     {\"ok\" true, \"notation\" [item ...], \"warnings\" [{\"line\" n, \"code\", \"message\"}]}
   or {\"ok\" false, \"errors\" [{\"line\" n, \"message\"}]}, with lines counted from 1."
  [s]
  (let [results (map-indexed
                 (fn [i line]
                   (if (parse/directive-line? line)
                     (assoc (directive->notation line) ::line (inc i))
                     {"ok" true "notation" {"comment" line} "warnings" [] ::line (inc i)}))
                 (annotation-lines (or s "")))
        errors (for [r results :when (not (get r "ok"))] {"line" (::line r) "message" (get r "error")})]
    (if (seq errors)
      {"ok" false "errors" (vec errors)}
      {"ok" true
       "notation" (mapv #(get % "notation") results)
       "warnings" (vec (for [r results w (get r "warnings")] (assoc w "line" (::line r))))})))

;; ========================================================
;; JSON Notation -> text
;; ========================================================

(defn- check-value [d key t v]
  (let [r (value->text t v)]
    (if (map? r) (throw (ex-info (str d ": \"" key "\" " (::error r)) {})) r)))

(defn- slots->text [d shape m]
  (loop [slots shape out [] skipped nil]
    (if-let [{:keys [slot key type min fields]} (first slots)]
      (let [present? (contains? m key) v (get m key)]
        (when (and present? skipped)
          (throw (ex-info (str d ": \"" key "\" can't be given without \"" skipped "\".") {})))
        (case slot
          :one (if present?
                 (recur (rest slots) (conj out (check-value d key type v)) nil)
                 (throw (ex-info (str d ": \"" key "\" is required.") {})))
          :opt (if present?
                 (recur (rest slots) (conj out (check-value d key type v)) nil)
                 (recur (rest slots) out key))
          :many (cond
                  (not present?) (if (pos? min)
                                   (throw (ex-info (str d ": \"" key "\" is required.") {}))
                                   (recur (rest slots) out nil))
                  (not (vector? v)) (throw (ex-info (str d ": \"" key "\" must be an array.") {}))
                  (< (count v) (max min 1)) (throw (ex-info (str d ": \"" key "\" must hold at least " (max min 1) " item" (when (> min 1) "s") "; leave it out when empty.") {}))
                  :else (recur (rest slots) (into out (map #(check-value d key type %) v)) nil))
          :pairs (let [[[k1 t1] [k2 t2]] fields]
                   (cond
                     (not present?) (if (pos? min)
                                      (throw (ex-info (str d ": \"" key "\" is required.") {}))
                                      (recur (rest slots) out nil))
                     (not (vector? v)) (throw (ex-info (str d ": \"" key "\" must be an array.") {}))
                     (empty? v) (throw (ex-info (str d ": \"" key "\" must hold at least one item; leave it out when empty.") {}))
                     :else
                     (recur (rest slots)
                            (into out (mapcat (fn [p]
                                                (when-not (and (map? p) (= #{k1 k2} (set (keys p))))
                                                  (throw (ex-info (str d ": each item of \"" key "\" has exactly \"" k1 "\" and \"" k2 "\".") {})))
                                                [(check-value d (str key "[]." k1) t1 (get p k1))
                                                 (check-value d (str key "[]." k2) t2 (get p k2))])
                                              v))
                            nil)))))
      out)))

(defn- filter->text [d m]
  (let [cs (get m "conditions")]
    (cond
      (not (contains? m "conditions")) (throw (ex-info (str d ": \"conditions\" is required.") {}))
      (not (and (vector? cs) (seq cs))) (throw (ex-info (str d ": \"conditions\" must be an array of at least one condition.") {}))
      :else
      (vec (mapcat (fn [c]
                     (when-not (and (map? c) (contains? c "column") (every? #{"column" "predicate"} (keys c)))
                       (throw (ex-info (str d ": each condition has \"column\" and, optionally, \"predicate\".") {})))
                     (when (and (not (contains? c "predicate")) (> (count cs) 1))
                       (throw (ex-info (str d ": a condition without \"predicate\" must be the only condition.") {})))
                     (cond-> [(check-value d "conditions[].column" :text (get c "column"))]
                       (contains? c "predicate")
                       (conj (check-value d "conditions[].predicate" :predicate (get c "predicate")))))
                   cs)))))

(defn- sorted->text [m]
  (let [o (get m "order") p (get m "priority")]
    (when (and (contains? m "order") (not (or (#{"asc" "desc"} o) (json-ref? o))))
      (throw (ex-info "sorted: \"order\" must be \"asc\" or \"desc\"." {})))
    (cond-> []
      (contains? m "order") (conj (check-value "sorted" "order" :text o))
      (contains? m "priority") (conj (check-value "sorted" "priority" :number p)))))

(defn- time-series->text [m]
  (let [mode (get m "mode")
        has (fn [k] (contains? m k))
        need (fn [k] (when-not (has k) (throw (ex-info (str "time-series: \"" k "\" is required.") {}))))
        dates (cond
                (#{"on" "as-of"} mode)
                (do (need "date")
                    (when (or (has "start") (has "end"))
                      (throw (ex-info (str "time-series: mode \"" mode "\" takes \"date\", not \"start\" and \"end\".") {})))
                    ["date"])
                (= "between" mode)
                (do (need "start") (need "end")
                    (when (has "date")
                      (throw (ex-info "time-series: mode \"between\" takes \"start\" and \"end\", not \"date\"." {})))
                    ["start" "end"])
                (json-ref? mode)
                (cond (and (has "date") (not (has "start")) (not (has "end"))) ["date"]
                      (and (has "start") (has "end") (not (has "date"))) ["start" "end"]
                      :else (throw (ex-info "time-series: with the mode in a cell, give either \"date\", or \"start\" and \"end\"." {})))
                (has "mode") (throw (ex-info "time-series: \"mode\" must be \"on\", \"as-of\" or \"between\", or a cell reference." {}))
                :else (need "mode"))]
    (need "dataset") (need "known-at")
    (into [(check-value "time-series" "dataset" :text (get m "dataset"))
           (check-value "time-series" "known-at" :value (get m "known-at"))
           (check-value "time-series" "mode" :text mode)]
          (map #(check-value "time-series" % :value (get m %)) dates))))

(defn- comment->text [m]
  (let [c (get m "comment")]
    (cond
      (not= #{"comment"} (set (keys m))) (throw (ex-info "A comment object has only the \"comment\" key." {}))
      (not (string? c)) (throw (ex-info "\"comment\" must be text." {}))
      (re-find #"[\r\n]" c) (throw (ex-info "A comment holds one line; it must not contain a line break." {}))
      (parse/directive-line? c) (throw (ex-info "A comment must not begin with pebblestream:, which would be read back as a directive." {}))
      :else c)))

(defn- item->text [x]
  (cond
    (not (map? x))
    (throw (ex-info "Each item is a directive object, with a \"directive\" key, or a comment object, with a \"comment\" key." {}))

    (and (contains? x "comment") (not (contains? x "directive"))) (comment->text x)

    (not (contains? x "directive"))
    (throw (ex-info "Each item is a directive object, with a \"directive\" key, or a comment object, with a \"comment\" key." {}))

    :else
    (let [d (get x "directive")
          shape (get shapes d)]
      (cond
        (not (string? d)) (throw (ex-info "\"directive\" must be the directive's name, as text." {}))
        (no-notation d) (throw (ex-info (str d " " (no-notation d)) {}))
        (nil? shape) (throw (ex-info (str "Unknown directive " (pr-str d) ".") {}))
        :else
        (let [m (dissoc x "directive")
              unknown (remove (shape-keys shape) (keys m))]
          (when (seq unknown)
            (throw (ex-info (str d ": unknown key" (when (next unknown) "s") " "
                                 (string/join ", " (map pr-str (sort text/compare-strings unknown)))
                                 (let [ks (sort text/compare-strings (shape-keys shape))]
                                   (if (seq ks) (str "; its keys are " (string/join ", " (map pr-str ks))) "; it takes no keys"))
                                 ".")
                            {})))
          (let [args (case shape
                       :filter (filter->text d m)
                       :sorted (sorted->text m)
                       :time-series (time-series->text m)
                       (slots->text d shape m))]
            (str parse/prefix d (when (seq args) (str "(" (string/join ", " args) ")")))))))))

(defn notation->text
  "JSON Notation as textual PebbleScript, in canonical form. x is one item (a
   directive or comment object) or an array of items, an annotation; an
   annotation's lines are joined with \\n. Returns {\"ok\" true, \"text\" s} or
   {\"ok\" false, \"errors\" [{\"item\" i, \"message\"}]}, with items counted
   from 0 (no \"item\" when x is a single object)."
  [x]
  (let [one (fn [item]
              (try {:text (item->text item)}
                   (catch #?(:cljs :default :default Exception) e {:error (ex-message e)})))]
    (if (sequential? x)
      (let [rs (mapv one x)
            errors (keep-indexed (fn [i r] (when (:error r) {"item" i "message" (:error r)})) rs)]
        (if (seq errors)
          {"ok" false "errors" (vec errors)}
          {"ok" true "text" (string/join "\n" (map :text rs))}))
      (let [r (one x)]
        (if (:error r)
          {"ok" false "errors" [{"message" (:error r)}]}
          {"ok" true "text" (:text r)})))))

;; ========================================================
;; JSON Schema
;; ========================================================

(def ^:private cell-ref-pattern
  "^(?:'(?:[^']|'')+'|[A-Za-z_][A-Za-z0-9_.]*)!\\$?[A-Za-z]{1,3}\\$?[0-9]+$")

(defn- type-schema [t]
  (let [or-ref (fn [s] {"anyOf" [s {"$ref" "#/$defs/cell-ref"}]})]
    (case t
      :text (or-ref {"type" "string"})
      :name {"type" "string"}
      :sheet (or-ref {"type" "string" "pattern" sheet-name-pattern})
      ;; every number beyond 2^53 - 1 is an integer that can't be read back exactly
      :number (or-ref {"type" "number" "minimum" -9007199254740991 "maximum" 9007199254740991})
      :count (or-ref {"type" "number" "minimum" -9007199254740991 "maximum" 9007199254740991})
      :value (or-ref {"type" ["string" "number"] "minimum" -9007199254740991 "maximum" 9007199254740991})
      :sort-column {"type" "object"
                    "properties" {"column" (or-ref {"type" "string"})
                                  "order" {"enum" ["asc" "desc"]}}
                    "required" ["column"]
                    "additionalProperties" false}
      :predicate {"anyOf" [{"type" "string"}
                           {"$ref" "#/$defs/cell-ref"}
                           {"type" "object"
                            "properties" {"operator" {"enum" (vec (sort text/compare-strings operators))}
                                          "column" (or-ref {"type" "string"})}
                            "required" ["operator" "column"]
                            "additionalProperties" false}]})))

(defn- object-schema [d props required]
  {"type" "object"
   "properties" (assoc props "directive" {"const" d})
   "required" (into ["directive"] required)
   "additionalProperties" false})

(defn- slot-schema [{:keys [slot key type min fields]}]
  (case slot
    (:one :opt) (type-schema type)
    :many {"type" "array" "items" (type-schema type) "minItems" (max 1 min)}
    :pairs (let [[[k1 t1] [k2 t2]] fields]
             {"type" "array" "minItems" (max 1 min)
              "items" {"type" "object"
                       "properties" {k1 (type-schema t1) k2 (type-schema t2)}
                       "required" [k1 k2]
                       "additionalProperties" false}})))

(defn- directive-schema [d shape]
  (case shape
    :filter
    (let [condition (fn [req] {"type" "object"
                               "properties" {"column" (type-schema :text) "predicate" (type-schema :predicate)}
                               "required" req
                               "additionalProperties" false})]
      (object-schema d {"conditions" {"anyOf" [{"type" "array" "minItems" 1 "maxItems" 1 "items" (condition ["column"])}
                                               {"type" "array" "minItems" 1 "items" (condition ["column" "predicate"])}]}}
                     ["conditions"]))
    :sorted
    (object-schema d {"order" {"anyOf" [{"enum" ["asc" "desc"]} {"$ref" "#/$defs/cell-ref"}]}
                      "priority" (type-schema :number)}
                   [])
    :time-series
    (let [common {"dataset" (type-schema :text) "known-at" (type-schema :value)}
          v (type-schema :value)]
      {"anyOf" [(object-schema d (assoc common "mode" {"enum" ["on" "as-of"]} "date" v)
                               ["dataset" "known-at" "mode" "date"])
                (object-schema d (assoc common "mode" {"const" "between"} "start" v "end" v)
                               ["dataset" "known-at" "mode" "start" "end"])
                (object-schema d (assoc common "mode" {"$ref" "#/$defs/cell-ref"} "date" v)
                               ["dataset" "known-at" "mode" "date"])
                (object-schema d (assoc common "mode" {"$ref" "#/$defs/cell-ref"} "start" v "end" v)
                               ["dataset" "known-at" "mode" "start" "end"])]})
    (object-schema d
                   (into {} (for [s shape] [(:key s) (slot-schema s)]))
                   (vec (for [s shape :when (or (= :one (:slot s))
                                                (and (#{:many :pairs} (:slot s)) (pos? (:min s))))]
                          (:key s))))))

(defn json-schema
  "A JSON Schema (2020-12) for JSON Notation: an item, or an array of items.
   It checks shape, as notation->text does; generated from `shapes`, so the
   schema, the converter and the reference describe the same keys."
  []
  (let [names (sort text/compare-strings (keys shapes))]
    {"$schema" "https://json-schema.org/draft/2020-12/schema"
     "$id" "https://pebblestream.com/schemas/pebblescript-json-notation-v1.schema.json"
     "title" "PebbleScript JSON Notation"
     "description" "A directive or comment object, or an annotation: an array of them. Generated from pebblestream.directives.notation; do not edit by hand."
     "anyOf" [{"$ref" "#/$defs/item"} {"type" "array" "items" {"$ref" "#/$defs/item"}}]
     "$defs"
     (into {"cell-ref" {"type" "object"
                        "properties" {"ref" {"type" "string" "pattern" cell-ref-pattern}}
                        "required" ["ref"]
                        "additionalProperties" false}
            "comment" {"type" "object"
                       "properties" {"comment" {"type" "string" "pattern" "^(?!\\s*pebblestream:)[^\\r\\n]*$"}}
                       "required" ["comment"]
                       "additionalProperties" false}
            "item" {"anyOf" [{"$ref" "#/$defs/comment"} {"$ref" "#/$defs/directive"}]}
            "directive" {"oneOf" (mapv (fn [d] {"$ref" (str "#/$defs/directive-" d)}) names)}}
           (for [d names] [(str "directive-" d) (directive-schema d (get shapes d))]))}))
