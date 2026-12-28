;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.formula
  "Excel formulas parsed into expression trees, in portable Clojure.

   Pebble Stream's compiler expects valid formulas, because the formulas it
   compiles were typed into Excel, which rejects invalid ones. Formulas written
   by agents, by hand or by other tools have had no such check. This parser
   gives them one: it accepts the formula syntax Excel accepts, and reports
   anything else with its position, before the compiler sees it.

     (parse \"=SUM(B:B)*2\")
     ;; => {:ast {:type :binary, :op \"*\", :left {:type :function ...} ...}}
     (parse \"=SUM(B:B\")
     ;; => {:error {:message \"...\", :position 4}}

   Nodes, each with :start and :end character offsets into the formula:

     {:type :number :text \"1.5\"}             {:type :string :value \"text\"}
     {:type :boolean :value true}            {:type :error :value \"#N/A\"}
     {:type :ref :sheet \"Accounts\" :kind :cell :col \"B\" :row 2}
       (:kind :cell, :columns (B:D) or :rows (2:5); :col-abs? :row-abs?)
     {:type :range :from ref :to ref}        {:type :name :name \"Rate\"}
     {:type :function :name \"SUM\" :args [...]}  (an omitted argument is {:type :missing})
     {:type :unary :op \"-\" :arg ...}         {:type :percent :arg ...}
     {:type :binary :op \"+\" :left ... :right ...}
     {:type :array :rows [[...] ...]}        {:type :union :items [...]}
     {:type :intersect :left ... :right ...} {:type :implicit :arg ...} (@)
     {:type :spill :arg ...}                 (A1#)
     {:type :named :name \"interest\" :formula \"ROUND(A23-17)\" :expr ...}
       (a name resolved through the names map; positions inside :expr
        count from the start of :formula, not of the formula being parsed)

   Nothing is evaluated, and nothing is converted: a number keeps the exact
   text it was written with (\"0.1\", \"1.50\", \"1E3\"), so the runtime decides
   how to represent it, as a double or a BigDecimal, without losing digits
   to an early conversion."
  (:require [clojure.string :as string]))

;; ========================================================
;; Errors
;; ========================================================

(defn- fail [message at]
  (throw (ex-info message {::error {:message message :position at}})))

(defn- char-at [s i] (when (< i (count s)) (nth s i)))

(defn- describe
  "How an unexpected character is named in a message."
  [s i]
  (if-let [c (char-at s i)] (str "\"" c "\" at character " (inc i)) "the end of the formula"))

;; ========================================================
;; Lexical pieces
;; ========================================================

(defn- skip-ws [s i]
  (loop [i i] (if (contains? #{\space \tab \newline \return} (char-at s i)) (recur (inc i)) i)))

(defn- match-at
  "re anchored at i; returns the match (a string, or a vector of groups) or nil."
  [re s i]
  (when (< i (count s)) (re-find re (subs s i))))

(defn- whole [m] (if (string? m) m (first m)))

(def error-values
  #{"#NULL!" "#DIV/0!" "#VALUE!" "#REF!" "#NAME?" "#NUM!" "#N/A" "#GETTING_DATA" "#SPILL!" "#CALC!"})

(defn- column-number [letters]
  (reduce (fn [n ch] (+ (* n 26) (- #?(:cljs (.charCodeAt (string/upper-case ch) 0) :default (int (first (string/upper-case (str ch))))) 64)))
          0 letters))

(def ^:private max-column 16384)    ; XFD
(def ^:private max-row 1048576)

(defn- cell-in-range? [col row]
  (and (<= 1 (column-number col) max-column) (<= 1 row max-row)))

(defn- parse-long* [s] (#?(:clj Long/parseLong :cljr Int64/Parse :cljs js/parseInt) s))

;; ========================================================
;; The grammar, from loosest to tightest binding:
;;   comparison  = <> < > <= >=
;;   &           concatenation
;;   + -         addition
;;   * /         multiplication
;;   ^           exponent (left to right, as in Excel)
;;   %           percent (postfix)
;;   - + @       negation and implicit intersection (prefix; tighter than ^)
;;   space       intersection of references
;;   :           range
;; ========================================================

(declare expression)

(defn- node [m start end] (assoc m :start start :end end))

(defn- reference-like?
  "Can this node be an operand of : or of an intersection?"
  [n]
  (contains? #{:ref :range :name :function :union :intersect :spill} (:type n)))

(defn- quoted-sheet
  "A quoted sheet name at i ('Account Totals' or 'It''s'), returning [name end]."
  [s i]
  (loop [j (inc i) acc []]
    (let [c (char-at s j)]
      (cond (nil? c) (fail (str "A quoted sheet name starting at character " (inc i) " is never closed.") i)
            (and (= c \') (= \' (char-at s (inc j)))) (recur (+ j 2) (conj acc \'))
            (= c \') [(apply str acc) (inc j)]
            :else (recur (inc j) (conj acc c))))))

(defn- reference-after-sheet
  "The reference that must follow Sheet! at i."
  [s i sheet start]
  (let [c (match-at #"^\$?([A-Za-z]{1,3}):\$?([A-Za-z]{1,3})(?![A-Za-z0-9_.(!])" s i)
        r (match-at #"^(\$?)(\d+):(\$?)(\d+)(?![0-9A-Za-z_.(!])" s i)
        a (match-at #"^(\$?)([A-Za-z]{1,3})(\$?)(\d+)(?![A-Za-z0-9_.(!])" s i)
        n (match-at #"^[A-Za-z_\\][A-Za-z0-9_.\\]*(?![(!])" s i)]
    (cond
      c (let [[m from to] c] [(node {:type :ref :sheet sheet :kind :columns :col from :to-col to} start (+ i (count m))) (+ i (count m))])
      r (let [[m _ from _ to] r] [(node {:type :ref :sheet sheet :kind :rows :row (parse-long* from) :to-row (parse-long* to)} start (+ i (count m))) (+ i (count m))])
      (and a (cell-in-range? (nth a 2) (parse-long* (nth a 4))))
      (let [[m ca col ra row] a]
        [(node {:type :ref :sheet sheet :kind :cell :col (string/upper-case col) :row (parse-long* row)
                :col-abs? (= ca "$") :row-abs? (= ra "$")} start (+ i (count m))) (+ i (count m))])
      n [(node {:type :name :sheet sheet :name n} start (+ i (count n))) (+ i (count n))]
      :else (fail (str "A reference must follow \"" sheet "!\"; found " (describe s i) ".") i))))

(defn- arguments
  "Function arguments after the opening parenthesis at i. Omitted arguments,
   as in IF(A1,,1), are {:type :missing}."
  [s i open-at]
  (let [i (skip-ws s i)]
    (if (= \) (char-at s i))
      [[] (inc i)]
      (loop [i i args []]
        (let [i (skip-ws s i)
              [arg i] (if (contains? #{\, \)} (char-at s i))
                        [(node {:type :missing} i i) i]
                        (expression s i))
              i (skip-ws s i)
              args (conj args arg)]
          (case (char-at s i)
            \, (recur (inc i) args)
            \) [args (inc i)]
            nil (fail (str "The ( at character " (inc open-at) " is never closed.") open-at)
            (fail (str "Expected , or ) in the function's arguments; found " (describe s i) ".") i)))))))

(defn- array-constant
  "{1,2;3,4}: rows separated by ;, columns by ,; constants only."
  [s i]
  (let [start i]
    (loop [i (inc i) rows [] row []]
      (let [i (skip-ws s i)
            neg (match-at #"^-" s i)
            j (if neg (inc i) i)
            num (match-at #"^(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?" s j)
            str-lit (when (= \" (char-at s j)) j)
            [v j] (cond
                    num (let [t (whole num)] [{:type :number :text (str (when neg "-") t)} (+ j (count t))])
                    str-lit (let [[sv end] (loop [k (inc j) acc []]
                                             (let [c (char-at s k)]
                                               (cond (nil? c) (fail (str "A string starting at character " (inc j) " is never closed.") j)
                                                     (and (= c \") (= \" (char-at s (inc k)))) (recur (+ k 2) (conj acc \"))
                                                     (= c \") [(apply str acc) (inc k)]
                                                     :else (recur (inc k) (conj acc c)))))]
                              [{:type :string :value sv} end])
                    :else (let [b (match-at #"^([Tt][Rr][Uu][Ee]|[Ff][Aa][Ll][Ss][Ee])(?![A-Za-z0-9_.])" s j)
                                e (match-at #"^#[A-Za-z0-9/_]+[!?]?" s j)]
                            (cond b [{:type :boolean :value (= "TRUE" (string/upper-case (whole b)))} (+ j (count (whole b)))]
                                  (and e (contains? error-values (string/upper-case e))) [{:type :error :value (string/upper-case e)} (+ j (count e))]
                                  :else (fail (str "An array constant may hold only numbers, text, TRUE, FALSE and error values; found " (describe s j) ".") j))))
            row (conj row (node v i j))
            j (skip-ws s j)]
        (case (char-at s j)
          \, (recur (inc j) rows row)
          \; (recur (inc j) (conj rows row) [])
          \} (let [rows (conj rows row)]
               (when-not (apply = (map count rows))
                 (fail (str "Every row of the array constant starting at character " (inc start) " must have the same number of values.") start))
               [(node {:type :array :rows rows} start (inc j)) (inc j)])
          nil (fail (str "The array constant starting at character " (inc start) " is never closed.") start)
          (fail (str "Expected , ; or } in the array constant; found " (describe s j) ".") j))))))

(defn- primary
  "A single operand: a literal, reference, name, function call, array
   constant, or parenthesized expression."
  [s i]
  (let [i (skip-ws s i)
        c (char-at s i)]
    (cond
      (nil? c) (fail "The formula ends where an operand is expected." i)

      (= c \()
      (let [[e j] (expression s (inc i))
            j (skip-ws s j)]
        (if (= \, (char-at s j))
          ;; (A1,B1): a union of references
          (loop [j (inc j) items [e]]
            (let [[e2 k] (expression s j) k (skip-ws s k) items (conj items e2)]
              (case (char-at s k)
                \, (recur (inc k) items)
                \) (do (when-not (every? reference-like? items)
                         (fail (str "A union, (A1,B1), may hold only references; see character " (inc i) ".") i))
                       [(node {:type :union :items items} i (inc k)) (inc k)])
                (fail (str "The ( at character " (inc i) " is never closed.") i))))
          (case (char-at s j)
            ;; the node's span includes its parentheses, so a node built on it starts or ends there
            \) [(assoc e :parens true :start i :end (inc j)) (inc j)]
            nil (fail (str "The ( at character " (inc i) " is never closed.") i)
            (fail (str "Expected ) to close the ( at character " (inc i) "; found " (describe s j) ".") j))))

      (= c \")
      (loop [j (inc i) acc []]
        (let [d (char-at s j)]
          (cond (nil? d) (fail (str "A string starting at character " (inc i) " is never closed.") i)
                (and (= d \") (= \" (char-at s (inc j)))) (recur (+ j 2) (conj acc \"))
                (= d \") [(node {:type :string :value (apply str acc)} i (inc j)) (inc j)]
                :else (recur (inc j) (conj acc d)))))

      (= c \{) (array-constant s i)

      (= c \#)
      (let [e (match-at #"^#[A-Za-z0-9/_]+[!?]?" s i)]
        (if (and e (contains? error-values (string/upper-case e)))
          [(node {:type :error :value (string/upper-case e)} i (+ i (count e))) (+ i (count e))]
          (fail (str "Unknown error value " (or e "#") " at character " (inc i) ".") i)))

      (= c \') (let [[sheet j] (quoted-sheet s i)]
                 (if (= \! (char-at s j))
                   (reference-after-sheet s (inc j) sheet i)
                   (fail (str "A quoted sheet name must be followed by \"!\" and a reference; see character " (inc i) ".") i)))

      (= c \[) (fail (str "References to other workbooks ([...]) are not accepted; see character " (inc i) ".") i)

      :else
      (if-let [r (match-at #"^(\$?)(\d+):(\$?)(\d+)(?![0-9A-Za-z_.(!])" s i)]
        (let [[m _ from _ to] r]
          [(node {:type :ref :kind :rows :row (parse-long* from) :to-row (parse-long* to)} i (+ i (count m))) (+ i (count m))])
        (if-let [num (match-at #"^(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?(?![A-Za-z_])" s i)]
          (let [t (whole num)] [(node {:type :number :text t} i (+ i (count t))) (+ i (count t))])
          (if-let [sheet (match-at #"^([A-Za-z_\\][A-Za-z0-9_.\\]*)!" s i)]
            (reference-after-sheet s (+ i (count (whole sheet))) (second sheet) i)
            (let [col (match-at #"^\$?([A-Za-z]{1,3}):\$?([A-Za-z]{1,3})(?![A-Za-z0-9_.(!])" s i)
                  cell (match-at #"^(\$?)([A-Za-z]{1,3})(\$?)(\d+)(?![A-Za-z0-9_.(!])" s i)
                  ident (match-at #"^[A-Za-z_\\][A-Za-z0-9_.\\]*" s i)]
              (cond
                col (let [[m from to] col]
                      [(node {:type :ref :kind :columns :col (string/upper-case from) :to-col (string/upper-case to)} i (+ i (count m))) (+ i (count m))])
                (and cell (cell-in-range? (nth cell 2) (parse-long* (nth cell 4))))
                (let [[m ca col ra row] cell]
                  [(node {:type :ref :kind :cell :col (string/upper-case col) :row (parse-long* row)
                          :col-abs? (= ca "$") :row-abs? (= ra "$")} i (+ i (count m))) (+ i (count m))])
                ident
                (let [j (+ i (count ident))]
                  (cond
                    (= \( (char-at s j))
                    (let [[args k] (arguments s (inc j) j)
                          fname (-> ident string/upper-case (string/replace #"^_XL(FN|WS)\." ""))]
                      [(node {:type :function :name fname :args args} i k) k])
                    (contains? #{"TRUE" "FALSE"} (string/upper-case ident))
                    [(node {:type :boolean :value (= "TRUE" (string/upper-case ident))} i j) j]
                    :else [(node {:type :name :name ident} i j) j]))
                :else (fail (str "Unexpected " (describe s i) ".") i)))))))))

(defn- spill [s i]
  (let [[e j] (primary s i)]
    (if (and (= \# (char-at s j)) (reference-like? e) (not (match-at #"^#[A-Za-z]" s j)))
      [(node {:type :spill :arg e} (:start e) (inc j)) (inc j)]
      [e j])))

(defn- range-level [s i]
  (let [[left j] (spill s i)]
    (loop [left left j j]
      (if (= \: (char-at s j))
        (let [[right k] (spill s (inc j))]
          (when-not (and (reference-like? left) (reference-like? right))
            (fail (str "A range (:) needs a reference on each side; see character " (inc j) ".") j))
          (recur (node {:type :range :from left :to right} (:start left) k) k))
        [left j]))))

(defn- starts-operand? [s i]
  (let [c (char-at s i)]
    (and c (or (re-matches #"[A-Za-z_$'(\\]" (str c))))))

(defn- intersect-level [s i]
  (let [[left j] (range-level s i)]
    (loop [left left j j]
      (let [k (skip-ws s j)]
        (if (and (> k j) (reference-like? left) (starts-operand? s k))
          (let [[right m] (range-level s k)]
            (if (reference-like? right)
              (recur (node {:type :intersect :left left :right right} (:start left) m) m)
              (fail (str "Unexpected " (describe s k) "; two operands need an operator between them.") k)))
          [left j])))))

(defn- prefix-level [s i]
  (let [i (skip-ws s i)]
    (case (char-at s i)
      (\- \+) (let [[arg j] (prefix-level s (inc i))]
                [(node {:type :unary :op (str (char-at s i)) :arg arg} i j) j])
      \@ (let [[arg j] (prefix-level s (inc i))]
           [(node {:type :implicit :arg arg} i j) j])
      (intersect-level s i))))

(defn- percent-level [s i]
  (let [[e j] (prefix-level s i)]
    (loop [e e j j]
      (let [k (skip-ws s j)]
        (if (= \% (char-at s k))
          (recur (node {:type :percent :arg e} (:start e) (inc k)) (inc k))
          [e j])))))

(defn- binary-level
  "A left-associative level: operand (op operand)*."
  [ops next-level]
  (fn [s i]
    (let [[left j] (next-level s i)]
      (loop [left left j j]
        (let [k (skip-ws s j)
              op (first (filter #(and (<= (+ k (count %)) (count s)) (= % (subs s k (+ k (count %))))) ops))]
          (if op
            (let [after (+ k (count op))
                  _ (when (nil? (char-at s (skip-ws s after)))
                      (fail (str "The " op " at character " (inc k) " has nothing after it.") k))
                  [right m] (next-level s after)]
              (recur (node {:type :binary :op op :left left :right right} (:start left) m) m))
            [left j]))))))

(def ^:private power-level          (binary-level ["^"] percent-level))
(def ^:private multiplicative-level (binary-level ["*" "/"] power-level))
(def ^:private additive-level       (binary-level ["+" "-"] multiplicative-level))
(def ^:private concat-level         (binary-level ["&"] additive-level))
(def ^:private comparison-level     (binary-level ["<=" ">=" "<>" "=" "<" ">"] concat-level))

(defn- expression [s i] (comparison-level s i))

;; ========================================================
;; Parsing
;; ========================================================

(defn- parse-text
  "Parses s as a whole expression starting at i; throws a parse error."
  [s i]
  (let [[ast j] (expression s i)
        j (skip-ws s j)]
    (when (< j (count s))
      (fail (if (= \) (char-at s j))
              (str "The ) at character " (inc j) " has no matching (.")
              (str "Unexpected " (describe s j) "; an operator may be missing."))
            j))
    ast))

(defn- name-key [s] (string/upper-case s))

(defn- resolve-names
  "Replaces each :name node found in names (keys compared without regard to
   case, as in Excel; a sheet-scoped Sheet!Name is looked up as written first)
   with a :named node holding its parsed formula, resolving names inside it
   too. seen guards against a name that refers to itself. at is the position,
   in the formula being parsed, of the name whose formula is being resolved
   (nil at the top level), so every error points into the original formula."
  [ast names seen at]
  (let [walk (fn walk [n]
               (if (= :name (:type n))
                 (let [k (or (when (:sheet n) (some #(when (= (name-key %) (name-key (str (:sheet n) "!" (:name n)))) %) (keys names)))
                             (some #(when (= (name-key %) (name-key (:name n))) %) (keys names)))]
                   (if-not k
                     n
                     (let [text (str (get names k))
                           body (if (string/starts-with? text "=") (subs text 1) text)]
                       (when (contains? seen (name-key k))
                         (fail (str "The name " (:name n) " refers to itself, through " (string/join " → " (conj (vec (::chain (meta seen))) k)) ".")
                               (or at (:start n))))
                       (let [expr (try (parse-text body 0)
                                       (catch #?(:cljs :default :default Exception) e
                                         (if-let [{:keys [message]} (::error (ex-data e))]
                                           (fail (str "The name " (:name n) " refers to " body ", which can't be read: " message) (or at (:start n)))
                                           (throw e))))
                             seen' (with-meta (conj seen (name-key k)) {::chain (conj (vec (::chain (meta seen))) k)})]
                         (node {:type :named :name (:name n) :formula body :expr (resolve-names expr names seen' (or at (:start n)))}
                               (:start n) (:end n))))))
                 (case (:type n)
                   :function (update n :args #(mapv walk %))
                   (:unary :percent :implicit :spill) (update n :arg walk)
                   (:binary :intersect) (-> n (update :left walk) (update :right walk))
                   :range (-> n (update :from walk) (update :to walk))
                   :union (update n :items #(mapv walk %))
                   n)))]
    (walk ast)))

(defn parse
  "Parses formula text, which begins with =. Returns {:ast node}, or
   {:error {:message ... :position n}} with n a 0-based character offset.
   Never throws on bad input.

   Options:
     :names  {name formula-text}: named formulas to resolve, such as
             {\"interest\" \"ROUND(A23-17)\"}. Each name used is replaced by a
             :named node holding its parsed formula; names not in the map stay
             :name nodes."
  ([formula] (parse formula {}))
  ([formula {:keys [names]}]
   (try
     (cond
       (not (string? formula)) {:error {:message "A formula must be text." :position 0}}
       (not= \= (char-at formula 0)) {:error {:message "A formula must begin with =." :position 0}}
       :else
       (let [ast (parse-text formula 1)]
         {:ast (if (seq names) (resolve-names ast names #{} nil) ast)}))
     (catch #?(:cljs :default :default Exception) e
       (if-let [err (::error (ex-data e))]
         {:error err}
         {:error {:message (str "The formula can't be read: " (ex-message e)) :position 0}})))))

;; ========================================================
;; Walking the tree
;; ========================================================

(defn children [n]
  (case (:type n)
    :function (:args n)
    :named [(:expr n)]
    (:unary :percent :implicit :spill) [(:arg n)]
    (:binary :intersect) [(:left n) (:right n)]
    :range [(:from n) (:to n)]
    :union (:items n)
    :array (apply concat (:rows n))
    []))

(defn nodes
  "Every node of the tree, depth first."
  [ast]
  (tree-seq (comp seq children) children ast))

(defn function-calls [ast] (filter #(= :function (:type %)) (nodes ast)))

(defn sheets-referred-to
  "The worksheet names the formula's references name explicitly."
  [ast]
  (set (keep #(when (contains? #{:ref :name} (:type %)) (:sheet %)) (nodes ast))))

(def unsupported-constructs
  "Formula syntax that is valid Excel but that Pebble Stream doesn't run, by
   node type: {type {:code ... :what ... :fix ...}}. An archive using one is
   valid, not compatible. Intersections (a space between references) are
   supported, so they aren't listed."
  {:array    {:code :array-not-supported
              :what "The array constant %s is valid Excel, but Pebble Stream doesn't support arrays."
              :fix  "Put the values in cells, one per row, and refer to them."}
   :spill    {:code :array-not-supported
              :what "The spill reference %s is valid Excel, but Pebble Stream doesn't support arrays."
              :fix  "Refer to the cells or columns the array occupies instead."}
   :implicit {:code :implicit-intersection-not-supported
              :what "The implicit intersection operator in %s is valid Excel, but Pebble Stream doesn't support it."
              :fix  "Remove the @ and refer to the single cell you mean, such as B2 rather than @B:B."}
   :union    {:code :union-not-supported
              :what "The union %s is valid Excel, but Pebble Stream doesn't support unions of references."
              :fix  "Pass each reference as its own argument, such as SUM(A1,B1) rather than SUM((A1,B1))."}})

(defn unsupported-nodes
  "The nodes of a parsed formula that use syntax Pebble Stream doesn't run
   (see unsupported-constructs)."
  [ast]
  (filter #(contains? unsupported-constructs (:type %)) (nodes ast)))

(defn bounded-vertical-ranges
  "Ranges between two cells on different rows, such as B2:B100. A Pebble
   Stream worksheet's row count is decided when it runs, so such a range
   silently misses rows; refer to whole columns (B:B) instead."
  [ast]
  (filter (fn [n]
            (and (= :range (:type n))
                 (= :cell (get-in n [:from :kind])) (= :cell (get-in n [:to :kind]))
                 (not= (get-in n [:from :row]) (get-in n [:to :row]))))
          (nodes ast)))

;; ========================================================
;; Argument counts of the supported functions
;; ========================================================

(def ^:private many 255)

(def arity
  "[min max] arguments for each supported function, with :odd or :even for
   functions taking criteria pairs. Generous where Excel's own rules are
   loose, so a formula Excel accepts is never rejected."
  {"ABS" [1 1] "AND" [1 many] "AVERAGE" [1 many] "AVERAGEIFS" [3 many :odd] "BASE" [2 3]
   "BITAND" [2 2] "CEILING" [2 2] "CEILING.MATH" [1 3] "CEILING.PRECISE" [1 2] "CHOOSE" [2 many]
   "COMBIN" [2 2] "COMBINA" [2 2] "CONCATENATE" [1 many] "CORREL" [2 2] "COUNT" [1 many]
   "COUNTA" [1 many] "COUNTBLANK" [1 1] "COUNTIF" [2 2] "COUNTIFS" [2 many :even] "DATE" [3 3]
   "DATEDIF" [3 3] "DAY" [1 1] "DAYS" [2 2] "DAYS360" [2 3] "DDB" [4 5] "DECIMAL" [2 2]
   "EDATE" [2 2] "EFFECT" [2 2] "EVEN" [1 1] "EXACT" [2 2] "EXP" [1 1] "FACT" [1 1]
   "FACTDOUBLE" [1 1] "FALSE" [0 0] "FIND" [2 3] "FLOOR" [2 2] "FLOOR.MATH" [1 3]
   "FLOOR.PRECISE" [1 2] "FV" [3 5] "GCD" [1 many] "HLOOKUP" [3 4] "IF" [1 3] "IFERROR" [2 2]
   "IFNA" [2 2] "IFS" [2 many :even] "INDEX" [2 4] "INT" [1 1] "INTERCEPT" [2 2] "IPMT" [4 6]
   "IRR" [1 2] "ISBLANK" [1 1] "ISERR" [1 1] "ISERROR" [1 1] "ISEVEN" [1 1] "ISLOGICAL" [1 1] "ISNA" [1 1]
   "ISNONTEXT" [1 1] "ISNUMBER" [1 1] "ISODD" [1 1] "ISREF" [1 1] "ISTEXT" [1 1] "LARGE" [2 2]
   "LEFT" [1 2] "LEN" [1 1] "LN" [1 1] "LOG" [1 2] "LOOKUP" [2 3] "LOWER" [1 1] "MATCH" [2 3] "MAX" [1 many]
   "MAXIFS" [3 many :odd] "MEDIAN" [1 many] "MID" [3 3] "MIN" [1 many] "MINIFS" [3 many :odd]
   "MOD" [2 2] "MODE" [1 many] "MODE.SNGL" [1 many] "MONTH" [1 1] "MROUND" [2 2] "N" [1 1]
   "NA" [0 0] "NOMINAL" [2 2] "NOT" [1 1] "NOW" [0 0] "NPER" [3 5] "NPV" [2 many]
   "NUMBERVALUE" [1 3] "OFFSET" [3 5] "OR" [1 many] "PMT" [3 5] "POWER" [2 2] "PPMT" [4 6]
   "PROPER" [1 1] "PV" [3 5] "QUARTILE" [2 2] "QUARTILE.EXC" [2 2] "QUARTILE.INC" [2 2]
   "RAND" [0 0] "RANDBETWEEN" [2 2] "RANK.EQ" [2 3] "REPLACE" [4 4] "RIGHT" [1 2] "ROUND" [2 2]
   "ROUNDDOWN" [2 2] "ROUNDUP" [2 2] "ROW" [0 1] "SEARCH" [2 3] "SIGN" [1 1] "SLOPE" [2 2]
   "SQRT" [1 1] "STDEV" [1 many] "STDEV.P" [1 many] "STDEV.S" [1 many] "SUBSTITUTE" [3 4]
   "SUM" [1 many] "SUMIF" [2 3] "SUMIFS" [3 many :odd] "SUMPRODUCT" [1 many] "SUMSQ" [1 many]
   "SUMX2MY2" [2 2] "SUMX2PY2" [2 2] "SUMXMY2" [2 2] "SWITCH" [3 many] "TEXTJOIN" [3 many]
   "TRIM" [1 1] "TRUE" [0 0] "UPPER" [1 1] "VAR" [1 many] "VAR.P" [1 many] "VAR.S" [1 many]
   "VDB" [5 7] "VLOOKUP" [3 4] "WEEKDAY" [1 2] "XIRR" [2 3] "XNPV" [3 3] "XOR" [1 many] "YEAR" [1 1]
   "YEARFRAC" [2 3]})

(defn- arguments-text [n] (str n (if (= 1 n) " argument" " arguments")))

(defn argument-count-problem
  "For a function call whose argument count Excel would refuse, a message
   saying what it takes; otherwise nil. Functions not in the table aren't
   judged here."
  [{:keys [name args]}]
  (when-let [[lo hi parity] (get arity name)]
    (let [n (count args)]
      (cond
        (and (= lo hi) (not= n lo)) (str name " takes " (arguments-text lo) "; this call has " n ".")
        (< n lo) (str name " takes at least " (arguments-text lo) "; this call has " n ".")
        (> n hi) (str name " takes at most " (arguments-text hi) "; this call has " n ".")
        (and (= :odd parity) (even? n)) (str name " takes a range followed by pairs of criteria ranges and criteria; this call has " n " arguments, so a criterion is missing.")
        (and (= :even parity) (odd? n)) (str name " takes pairs of arguments; this call has " n ", so one is missing.")))))

;; ========================================================
;; Output: EDN text and JSON-shaped data
;; ========================================================

(def ^:private key-order
  "Keys in the order they're written: what a node is first, its children next,
   its position last. A fixed order makes the text identical on every platform."
  [:type :op :name :text :value :kind :sheet :col :row :to-col :to-row :col-abs? :row-abs?
   :formula :parens :args :arg :left :right :from :to :items :rows :expr :start :end
   :ast :error :message :position])

(defn- ordered-keys [m]
  (let [rank (zipmap key-order (range))]
    (sort-by (fn [k] [(get rank k (count key-order)) (str k)]) (keys m))))

(defn- edn-string
  "s as an EDN string literal, escaped the same way on every platform."
  [s]
  (str "\""
       (apply str (map (fn [c]
                         (case c
                           \" "\\\""
                           \\ "\\\\"
                           \newline "\\n"
                           \return "\\r"
                           \tab "\\t"
                           (str c)))
                       s))
       "\""))

(defn write-edn
  "A parse result (or any node) as EDN text, readable with clojure.edn's
   read-string to give back the same data. Keys follow a fixed order, so the
   text is byte-identical on the JVM, in JavaScript and on .NET."
  [x]
  (cond
    (map? x) (str "{" (string/join ", " (for [k (ordered-keys x)] (str (write-edn k) " " (write-edn (get x k))))) "}")
    (sequential? x) (str "[" (string/join " " (map write-edn x)) "]")
    (string? x) (edn-string x)
    (keyword? x) (str x)
    (nil? x) "nil"
    ;; Written out, not with str: on .NET, (str false) is "False", which isn't EDN.
    (true? x) "true"
    (false? x) "false"
    ;; Integers (positions and row numbers) print the same on every platform.
    (integer? x) (str x)
    :else (throw (ex-info (str "Can't write " (pr-str x) " as EDN.") {}))))

(defn ->json-data
  "A parse result (or any node) as JSON-shaped data: string keys, and keyword
   values such as :binary as strings."
  [x]
  (cond
    (map? x) (into (array-map) (for [k (ordered-keys x)] [(name k) (->json-data (get x k))]))
    (sequential? x) (mapv ->json-data x)
    (keyword? x) (name x)
    :else x))

