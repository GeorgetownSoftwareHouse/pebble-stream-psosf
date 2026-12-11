;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.accept
  "Pebble Stream compatibility checks that need no compilation.

   A formula is scanned for the names of the functions it calls and for
   references that reach outside the spreadsheet, then parsed (psosf.formula)
   to check its syntax and argument counts; a directive is checked by name.
   Nothing is translated or evaluated.

   Passing these checks makes an archive compatible as far as can be judged
   without compiling it. The compiler service has the final say."
  (:require [clojure.string :as string]
            [pebblestream.directives.parse :as parse]
            [psosf.directive-names :as names]
            [psosf.formula :as formula]))

;; ========================================================
;; Formulas
;; ========================================================

(defn scan-formula
  "Scans formula text (beginning with =). Returns
   {:functions #{\"SUM\" ...} :external? bool :dde? bool}.
   String literals (\"...\") and quoted sheet names ('...') are skipped, except
   that a [ inside a quoted sheet name marks an external workbook."
  [formula]
  (let [n (count formula)]
    (loop [i 0 fns #{} external? false dde? false]
      (if (>= i n)
        {:functions fns :external? external? :dde? dde?}
        (let [c (nth formula i)]
          (cond
            (= c \")                                  ; string literal, "" escapes
            (let [j (loop [j (inc i)]
                      (cond (>= j n) j
                            (and (= \" (nth formula j)) (= \" (nth formula (inc j) nil))) (recur (+ j 2))
                            (= \" (nth formula j)) (inc j)
                            :else (recur (inc j))))]
              (recur (long j) fns external? dde?))

            (= c \')                                  ; quoted sheet name, '' escapes
            (let [j (loop [j (inc i)]
                      (cond (>= j n) j
                            (and (= \' (nth formula j)) (= \' (nth formula (inc j) nil))) (recur (+ j 2))
                            (= \' (nth formula j)) (inc j)
                            :else (recur (inc j))))
                  quoted (subs formula i (min j n))]
              (recur (long j) fns (or external? (string/includes? quoted "[")) dde?))

            (= c \[) (recur (inc i) fns true dde?)
            (= c \|) (recur (inc i) fns external? true)

            (re-matches #"[A-Za-z_]" (str c))
            (let [m    (re-find #"^[A-Za-z_][A-Za-z0-9_.]*" (subs formula i))
                  j    (+ i (count m))
                  call (= \( (nth formula j nil))
                  fname (-> m string/upper-case (string/replace #"^_XL(FN|WS)\." ""))]
              (recur j (if call (conj fns fname) fns) external? dde?))

            :else (recur (inc i) fns external? dde?)))))))

(defn- err [code file line column message & [fix]]
  (cond-> {:code code :file file :message message}
    line (assoc :line line) column (assoc :column column) fix (assoc :fix fix)))

(def unsupported-function-fixes
  "What to write instead of an unsupported function that has a supported
   equivalent. Only the functions named here are suggested."
  {"VALUE"   "Use NUMBERVALUE to turn text into a number."
   "TEXT"    "To pad a code with zeros, use RIGHT(\"000000\" & A2, 6)."
   "LOOKUP"  "Use INDEX and MATCH, or VLOOKUP with exact match, over whole columns."
   "XLOOKUP" "Use INDEX and MATCH, or VLOOKUP with exact match, over whole columns."})

(defn formula-errors
  [sheet file allowed]
  (let [headers (mapv :header (:columns sheet))]
    (for [[r row] (map-indexed vector (:rows sheet))
          [c cell] (map-indexed vector row)
          :when (= :formula (:kind cell))
          :let [{:keys [functions external? dde?]} (scan-formula (:text cell))
                line (+ 5 r) column (nth headers c nil)]
          e (concat
             (when external?
               [(err :external-reference file line column
                     "The formula refers to another workbook or a table, which Pebble Stream does not accept.")])
             (when dde?
               [(err :dde file line column "The formula uses DDE (app|topic!item), which reaches another process.")])
             (when (seq allowed)
               (for [f (sort functions) :when (not (contains? allowed f))]
                 (err :function-not-allowed file line column
                      (str f " is not a supported function.")
                      (get unsupported-function-fixes f))))
             ;; Excel never lets an invalid formula be typed, so Pebble Stream's compiler
             ;; expects valid ones; a formula written by an agent or by hand gets that check here.
             (when-not (or external? dde?)
               (let [{:keys [ast error]} (formula/parse (:text cell))]
                 (if error
                   [(err :formula-syntax file line column
                         (str "The formula " (:text cell) " can't be read: " (:message error))
                         "Write it as you would type it into Excel; Excel rejects a formula with this mistake.")]
                   (concat
                    (for [call (formula/function-calls ast)
                          :let [problem (formula/argument-count-problem call)]
                          :when problem]
                      (err :wrong-argument-count file line column problem))
                    ;; Valid Excel that Pebble Stream can't run: the archive stays valid, not compatible.
                    (for [n (formula/unsupported-nodes ast)
                          :let [{:keys [code what fix]} (get formula/unsupported-constructs (:type n))
                                text (subs (:text cell) (:start n) (:end n))]]
                      (err code file line column (string/replace what "%s" text) fix)))))))]
      e)))

(defn formula-warnings
  "Formulas Pebble Stream accepts but that are almost always mistakes:
   bounded vertical ranges (B2:B100), which miss rows a worksheet gains when
   it runs."
  [sheet file]
  (let [headers (mapv :header (:columns sheet))]
    (for [[r row] (map-indexed vector (:rows sheet))
          [c cell] (map-indexed vector row)
          :when (= :formula (:kind cell))
          :let [{:keys [ast]} (formula/parse (:text cell))]
          :when ast
          rng (formula/bounded-vertical-ranges ast)
          :let [text (subs (:text cell) (:start rng) (:end rng))
                col (get-in rng [:from :col])]]
      (err :bounded-range file (+ 5 r) (nth headers c nil)
           (str text " is a bounded range: a worksheet's row count is decided when it runs, so it can miss rows.")
           (str "Refer to the whole column, such as " (if (= col (get-in rng [:to :col])) (str col ":" col) (str col ":" (get-in rng [:to :col]))) ", unless the range is deliberately fixed.")))))

;; ========================================================
;; Directives
;; ========================================================

(defn directive-name
  "The name of a directive line, e.g. \"join\" for pebblestream:join(...)."
  [line]
  (second (re-find #"^\s*pebblestream:([A-Za-z0-9/_-]+)" line)))

(defn- outside-quotes
  "Directive text with double-quoted strings removed."
  [s]
  (string/replace s #"\"(?:[^\"\\]|\\.|\"\")*\"" "\"\""))

(defn- unsupported-filter-values
  "The literal predicates of a filter or prune line whose value is ?, alone or
   after an operator (\"?\", \"<>?\"). Zen does not support ? as a filter
   value, so a model that uses it does not run there."
  [text]
  (let [{:keys [directive args]} (parse/parse-line text)]
    (when (and (#{:filter :prune} directive) (even? (count args)))
      (for [[column predicate] (partition 2 args)
            :when (and (string? predicate)
                       (= "?" (string/replace-first predicate #"^(<>|<=|>=|=|<|>)" "")))]
        [column predicate]))))

(def ^:private source-directives
  "Directives whose first argument names a worksheet whose columns fill this one."
  #{:from :join :outer-join :cartesian-product})

(defn header-case-findings
  "Columns whose header matches a column of a worksheet they are filled from
   (by from, join, outer-join or cartesian-product) only without regard to
   case, such as \"Loc Eff\" and \"LOC Eff\". Zen matches headers without
   regard to case, so it fills the column from that worksheet: an error when
   the column holds a formula, which the filled values would replace, and
   otherwise a warning to write the header as the source does."
  [sheets]
  (let [by-name (into {} (for [s sheets] [(string/lower-case (:name s)) s]))
        result  (for [s sheets
                      :let [file (str (:name s) ".csv")
                            sources (distinct
                                     (for [col (:columns s)
                                           line (:annotation col)
                                           :when (= :directive (:kind line))
                                           :let [{:keys [directive args]} (parse/parse-line (:text line))
                                                 src (first args)]
                                           :when (and (source-directives directive) (string? src))
                                           :let [t (get by-name (string/lower-case src))]
                                           :when (and t (not= t s))]
                                       t))]
                      [i col] (map-indexed vector (:columns s))
                      :let [h (:header col)]
                      t sources
                      th (map :header (:columns t))
                      :when (and (not= h th) (= (string/lower-case h) (string/lower-case th)))
                      :let [formula? (some #(= :formula (:kind (nth % i nil))) (:rows s))]]
                  [(if formula? :errors :warnings)
                   (if formula?
                     (err :header-case-clash file 4 h
                          (str "\"" h "\" holds a formula, but Zen matches headers without regard to case, so it fills this column from \""
                               th "\" on " (:name t) ".")
                          "Rename the formula column to a name no source worksheet uses, in any case.")
                     (err :header-case-differs file 4 h
                          (str "\"" h "\" is filled from \"" th "\" on " (:name t) ", which differs only in case.")
                          (str "Write the header as \"" th "\".")))])]
    {:errors   (vec (for [[k e] result :when (= k :errors)] e))
     :warnings (vec (for [[k e] result :when (= k :warnings)] e))}))

(defn directive-findings
  "Errors and warnings for the directives in a worksheet's annotations."
  [sheet file]
  (let [found (for [col (:columns sheet)
                    line (:annotation col)
                    :when (= :directive (:kind line))]
                [col (:text line)])]
    (reduce
     (fn [acc [col text]]
       (let [nm     (directive-name text)
             status (get names/directives nm)
             at     #(err %1 file 1 (:header col) %2)]
         (cond-> acc
           (nil? status)          (update :errors conj (at :unknown-directive (str "pebblestream:" nm " is not a PebbleScript directive.")))
           (= :proposed status)   (update :errors conj (at :directive-not-available (str "pebblestream:" nm " is not yet available.")))
           (= :disabled status)   (update :errors conj (at :directive-not-available (str "pebblestream:" nm " is disabled.")))
           (= :deprecated status) (update :warnings conj (at :deprecated-directive (str "pebblestream:" nm " is deprecated.")))
           (= :reserved status)   (update :warnings conj (at :unverified-directive (str "pebblestream:" nm " cannot be checked by this library.")))
           (seq (unsupported-filter-values text))
           (update :errors into
                   (for [[column predicate] (unsupported-filter-values text)]
                     (err :unsupported-filter-value file 1 (:header col)
                          (str "pebblestream:" nm " tests \"" column "\" against \"" predicate
                               "\", but Zen does not support ? as a filter value.")
                          (str "Add a boolean column whose formula is TRUE for the rows to keep, and filter on it with no predicate: pebblestream:"
                               nm "(\"Keep\")."))))
           (re-find #"[\[|]" (outside-quotes text))
           (update :errors conj (at :external-reference "A directive argument refers to another workbook or process.")))))
     {:errors [] :warnings []}
     found)))
