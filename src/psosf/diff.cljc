;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.diff
  "Diffs and patches between two PSOSF archives, as a spreadsheet sees them
   rather than as lines of text.

     (diff a b)        -> a diff: plain, JSON-shaped data describing every change
     (patch a d)       -> b: the diff applied to the first archive
     (summary d)       -> a short paragraph for people
     (report d)        -> a line-by-line account for people

   a and b are archives given as entries (path -> text). A diff is complete:
   (patch a (diff a b)) reproduces b, written in canonical form. patch checks
   every change's recorded \"from\" value and refuses, with an ex-info, when
   the archive it is given doesn't match.

   How changes are found:
   - The manifest is compared field by field.
   - Worksheets are matched by name: added, removed or changed.
   - Columns are matched by header, not position, so adding a column doesn't
     make every row look changed. A column's type, style and annotation (its
     directives) are compared, and column order is recorded.
   - Rows are aligned so that an inserted or deleted row is one change, not a
     change to every row below it. Aligned rows that differ are recorded cell
     by cell, telling a changed formula from a changed value.
   - Formulas are compared relative to their own cell, as Excel sees them: in
     row 5, =C5<0 means the same as =C4<0 does in row 4. A formula that only
     shifted with its row or column is unchanged; patch shifts it back.
   - Tests and signatures are compared by content.

   Cells are recorded in their PSOSF field form (psosf:=C2<0, '=literal, 435),
   so a formula and text that looks like one are never confused. Rows are
   numbered as in Excel: the header row is row 1, the first row of data row 2."
  (:require [clojure.string :as string]
            [psosf.core :as core]
            [psosf.field :as field]
            [psosf.sheet :as sheet]))

(def format-version
  "The version of the diff format, recorded in every diff as \"psosf-diff\"."
  1)

;; ========================================================
;; Cells
;; ========================================================

(defn- ->field [cell] (field/write-content (or cell {:kind :text :text ""})))

(defn- ->cell [f] (field/read-field (or f "") {:cell? true :data? true}))

(defn- display
  "A field as people read it: a formula with its =, text without escaping."
  [f]
  (or (:text (->cell f)) f))

(defn- change-kind [a b]
  (let [fa (= :formula (:kind a)) fb (= :formula (:kind b))]
    (cond (and fa fb) :formula
          fa          :formula-to-value
          fb          :value-to-formula
          :else       :value)))

(def ^:private row-offset
  "The header row is row 1 in Excel, so data row i (from 0) is row i + 2."
  2)

;; ========================================================
;; References, relative to their cell
;; ========================================================

(def ^:private reference-re
  #"(?<![A-Za-z0-9_.$'])((?:'(?:[^']|'')+'|[A-Za-z_][A-Za-z0-9_.]*)!)?(\$?)([A-Z]{1,3})(\$?)([0-9]+)(?![0-9A-Za-z_(!])")

(defn- column-number [letters]
  (reduce (fn [n ch] (+ (* n 26) (- #?(:cljs (.charCodeAt ch 0) :default (int ch)) 64))) 0 letters))

(defn- column-letters [n]
  (loop [n n out ""]
    (if (pos? n)
      (let [r (mod (dec n) 26)]
        (recur (quot (dec n) 26) (str (char (+ 65 r)) out)))
      out)))

(defn- parse-long* [s] (#?(:clj Long/parseLong :cljr Int64/Parse :cljs js/parseInt) s))

(defn- unquote-sheet [prefix]
  (let [s (subs prefix 0 (dec (count prefix)))]
    (if (string/starts-with? s "'") (string/replace (subs s 1 (dec (count s))) "''" "'") s)))

(defn- map-references
  "The formula with each A1 reference outside string literals replaced by
   (f {:prefix :target :col-abs :col :row-abs :row})."
  [text sheet-name f]
  (let [parts (string/split text #"\"" -1)]
    (string/join "\""
                 (map-indexed
                  (fn [i part]
                    (if (odd? i)
                      part
                      (string/replace part reference-re
                                      (fn [[_ prefix col-abs col row-abs row]]
                                        ;; An optional group that didn't match is nil on the JVM and
                                        ;; in JavaScript but "" on .NET: treat both as absent.
                                        (f {:prefix  (when (seq prefix) prefix)
                                            :target  (if (seq prefix) (unquote-sheet prefix) sheet-name)
                                            :col-abs (boolean (seq col-abs))
                                            :col     col
                                            :row-abs (boolean (seq row-abs))
                                            :row     (parse-long* row)})))))
                  parts))))

(defn- header-at [headers target col]
  (get (get headers target) (dec (column-number col))))

(defn- normalize
  "A formula's meaning at data row i of a worksheet: each reference becomes
   its sheet prefix as written, its column's header, and its row relative to
   the cell (or absolute, when written $5). headers: sheet -> column keys."
  [text sheet-name i headers]
  (map-references text sheet-name
                  (fn [{:keys [prefix target col-abs col row-abs row]}]
                    (str "{" prefix "|" target "|" (when col-abs "$") (or (header-at headers target col) (str "@" col)) "|"
                         (if row-abs (str "$" row) (str "R" (- row (+ i row-offset)))) "}"))))

(defn- rebase
  "A formula moved from data row i to data row j, with columns renumbered from
   the old headers to the new: the inverse of normalize, for patch."
  [text sheet-name i j old-headers new-headers]
  (map-references text sheet-name
                  (fn [{:keys [prefix target col-abs col row-abs row]}]
                    (let [header (header-at old-headers target col)
                          index  (when header (first (keep-indexed #(when (= %2 header) %1) (get new-headers target))))]
                      (str prefix (when col-abs "$")
                           (if index (column-letters (inc index)) col)
                           (when row-abs "$")
                           (if row-abs row (+ row (- j i))))))))

(defn- cell-key
  "Cells are equal when both their kind and their meaning are."
  [cell sheet-name i headers]
  (if (= :formula (:kind cell))
    [:formula (normalize (:text cell) sheet-name i headers)]
    [(:kind cell) (:text cell)]))

;; ========================================================
;; Aligning rows
;; ========================================================

(def ^:private lcs-limit
  "The most row pairs compared exactly. Beyond it, rows outside a common
   prefix and suffix are paired by position."
  4000000)

(defn- lcs-pairs [xs ys]
  (let [n (count xs) m (count ys) xs (vec xs) ys (vec ys)
        table (loop [i (dec n) rows (list (vec (repeat (inc m) 0)))]
                (if (neg? i)
                  (vec rows)
                  (let [below (first rows)
                        row (loop [j (dec m) row (transient (vec (repeat (inc m) 0)))]
                              (if (neg? j)
                                (persistent! row)
                                (recur (dec j) (assoc! row j (if (= (xs i) (ys j))
                                                               (inc (below (inc j)))
                                                               (max (below j) (get row (inc j))))))))]
                    (recur (dec i) (cons row rows)))))]
    (loop [i 0 j 0 out []]
      (cond (or (= i n) (= j m)) out
            (= (xs i) (ys j)) (recur (inc i) (inc j) (conj out [i j]))
            (>= (get-in table [(inc i) j]) (get-in table [i (inc j)])) (recur (inc i) j out)
            :else (recur i (inc j) out)))))

(defn- common-prefix [xs ys] (count (take-while true? (map = xs ys))))

(defn- align [a b]
  (let [a (vec a) b (vec b)
        p (common-prefix a b)
        s (min (common-prefix (rseq a) (rseq b)) (- (count a) p) (- (count b) p))
        mid-a (subvec a p (- (count a) s)) mid-b (subvec b p (- (count b) s))
        middle (if (<= (* (count mid-a) (count mid-b)) lcs-limit)
                 (map (fn [[i j]] [(+ p i) (+ p j)]) (lcs-pairs mid-a mid-b))
                 [])]
    (concat (map (fn [i] [i i]) (range p))
            middle
            (map (fn [k] [(- (count a) s (- k)) (- (count b) s (- k))]) (range s)))))

(defn- gaps [pairs na nb]
  (for [[[i0 j0] [i1 j1]] (partition 2 1 (concat [[-1 -1]] pairs [[na nb]]))
        :let [as (range (inc i0) i1) bs (range (inc j0) j1)]
        :when (or (seq as) (seq bs))]
    [as bs]))

;; ========================================================
;; Diffing worksheets
;; ========================================================

(defn- column-keys
  "Each column's header, made unique by occurrence if headers repeat."
  [columns]
  (loop [cs columns seen {} out []]
    (if-let [c (first cs)]
      (let [h (:header c) k (get seen h 0)]
        (recur (rest cs) (assoc seen h (inc k)) (conj out (if (zero? k) h (str h " #" (inc k))))))
      out)))

(defn- headers-of [archive]
  (into {} (for [s (:sheets archive)] [(:name s) (column-keys (:columns s))])))

(defn- row-fields
  "A row's non-blank fields by column key."
  [keys row]
  (into {} (for [[k cell] (map vector keys row) :let [f (->field cell)] :when (seq f)] [k f])))

(defn- column-def [k c]
  (cond-> {"column" k "header" (:header c) "type" (:type c)
           "annotation" (sheet/annotation-text (:annotation c))}
    (:style c) (assoc "style" (:style c))))

(def ^:private producing-directives
  "Directives that produce a worksheet's rows: a worksheet using none of them,
   with no formulas, is an input worksheet that people or systems fill in."
  #{"from" "cartesian-product" "join" "outer-join" "generate-rows" "match-rows"
    "time-series" "http" "files" "sql"})

(defn- directive-name [line]
  (second (re-find #"^pebblestream:([A-Za-z0-9-]+)" line)))

(defn- input-sheet?
  "True when a worksheet has no formulas and no directive that produces its rows."
  [s]
  (and (not-any? #(= :formula (:kind %)) (mapcat identity (:rows s)))
       (not-any? #(producing-directives (directive-name (:text %))) (mapcat :annotation (:columns s)))))

(defn- sheet-diff [sa sb old-headers new-headers]
  (let [ka (column-keys (:columns sa)) kb (column-keys (:columns sb))
        ca (zipmap ka (:columns sa))   cb (zipmap kb (:columns sb))
        ia (zipmap ka (range))         ib (zipmap kb (range))
        common (filter (set kb) ka)
        added-cols (remove (set ka) kb)
        removed-cols (remove (set kb) ka)
        rows-a (vec (:rows sa)) rows-b (vec (:rows sb))
        key-a (fn [i k] (cell-key (get (rows-a i) (ia k)) (:name sa) i old-headers))
        key-b (fn [j k] (cell-key (get (rows-b j) (ib k)) (:name sb) j new-headers))
        pairs (vec (align (map (fn [i] (mapv #(key-a i %) common)) (range (count rows-a)))
                          (map (fn [j] (mapv #(key-b j %) common)) (range (count rows-b)))))
        gap-list (gaps pairs (count rows-a) (count rows-b))
        added-rows (set (for [[as bs] gap-list j (drop (count as) bs)] j))
        changed (vec (for [[as bs] gap-list [i j] (map vector as bs)
                           :let [cells (vec (for [k common
                                                  :let [a (get (rows-a i) (ia k)) b (get (rows-b j) (ib k))]
                                                  :when (not= (key-a i k) (key-b j k))]
                                              {"column" k "from" (->field a) "to" (->field b)
                                               "kind" (name (change-kind a b))}))]]
                       {"from-row" (+ i row-offset) "to-row" (+ j row-offset) "cells" cells}))
        removed (vec (for [[as bs] gap-list i (drop (count bs) as)]
                       {"row" (+ i row-offset) "cells" (row-fields ka (rows-a i))}))
        added (vec (for [j (sort added-rows)]
                     {"row" (+ j row-offset) "cells" (row-fields kb (rows-b j))}))
        column-changes
        (vec (for [k common
                   :let [a (ca k) b (cb k)
                         ann-a (sheet/annotation-text (:annotation a)) ann-b (sheet/annotation-text (:annotation b))
                         ch (cond-> {}
                              (not= (:type a) (:type b)) (assoc "type" {"from" (:type a) "to" (:type b)})
                              (not= (:style a) (:style b)) (assoc "style" {"from" (:style a) "to" (:style b)})
                              (not= ann-a ann-b) (assoc "annotation" {"from" ann-a "to" ann-b}))]
                   :when (seq ch)]
               (assoc ch "column" k)))
        result (cond-> {}
                 (seq added-cols)
                 (assoc "columns-added"
                        (vec (for [k added-cols]
                               (assoc (column-def k (cb k))
                                      "values" (into {} (for [j (range (count rows-b))
                                                              :when (not (added-rows j))
                                                              :let [f (->field (get (rows-b j) (ib k)))]
                                                              :when (seq f)]
                                                          [(str (+ j row-offset)) f]))))))
                 (seq removed-cols) (assoc "columns-removed" (vec (for [k removed-cols] (column-def k (ca k)))))
                 (seq column-changes) (assoc "columns-changed" column-changes)
                 (seq changed) (assoc "rows-changed" changed)
                 (seq added) (assoc "rows-added" added)
                 (seq removed) (assoc "rows-removed" removed))]
    ;; A change in column order alone is a change too.
    (when (or (seq result) (not= ka kb))
      (cond-> (assoc result "sheet" (:name sa)
                     "rows" {"from" (count rows-a) "to" (count rows-b)}
                     "columns" {"from" ka "to" kb})
        (and (input-sheet? sa) (input-sheet? sb)) (assoc "input" true)))))

;; ========================================================
;; Diffing archives
;; ========================================================

(defn- test->json [t]
  (into {} (for [[k v] t :when (some? v)] [(name k) v])))

(defn- json->test [t]
  (into {} (for [[k v] t] [(keyword k) v])))

(defn- sheet->json [s]
  (let [ks (column-keys (:columns s))]
    {"sheet" (:name s)
     "columns" (mapv column-def ks (:columns s))
     "rows" (mapv #(mapv ->field %) (:rows s))}))

(defn diff-archives
  "The diff between two read archives (psosf.core/read-entries' :archive)."
  [a b]
  (let [sheets-a (into {} (map (juxt :name identity)) (:sheets a))
        sheets-b (into {} (map (juxt :name identity)) (:sheets b))
        names-a (mapv :name (:sheets a)) names-b (mapv :name (:sheets b))
        old-headers (headers-of a) new-headers (headers-of b)
        ma (:manifest a) mb (:manifest b)
        manifest (vec (for [k (sort (into (set (keys ma)) (keys mb)))
                            :when (and (not (#{"sheets" "format" "format-version"} k)) (not= (get ma k) (get mb k)))]
                        (cond-> {"field" k}
                          (contains? ma k) (assoc "from" (get ma k))
                          (contains? mb k) (assoc "to" (get mb k)))))
        changed (vec (keep #(when-let [sb (sheets-b %)] (sheet-diff (sheets-a %) sb old-headers new-headers)) names-a))
        ta (:tests a) tb (:tests b)
        tests (cond-> {}
                (seq (remove (set (keys ta)) (keys tb)))
                (assoc "added" (into {} (for [n (remove (set (keys ta)) (keys tb))] [n (test->json (tb n))])))
                (seq (remove (set (keys tb)) (keys ta)))
                (assoc "removed" (into {} (for [n (remove (set (keys tb)) (keys ta))] [n (test->json (ta n))])))
                (seq (filter #(and (contains? tb %) (not= (ta %) (tb %))) (keys ta)))
                (assoc "changed" (into {} (for [n (filter #(and (contains? tb %) (not= (ta %) (tb %))) (keys ta))]
                                            [n {"from" (test->json (ta n)) "to" (test->json (tb n))}]))))
        result (cond-> {}
                 (seq manifest) (assoc "manifest" manifest)
                 (not= names-a names-b) (assoc "sheet-order" {"from" names-a "to" names-b})
                 (seq (remove (set names-a) names-b))
                 (assoc "sheets-added" (mapv #(sheet->json (sheets-b %)) (remove (set names-a) names-b)))
                 (seq (remove (set names-b) names-a))
                 (assoc "sheets-removed" (mapv #(sheet->json (sheets-a %)) (remove (set names-b) names-a)))
                 (seq changed) (assoc "sheets-changed" changed)
                 (seq tests) (assoc "tests" tests)
                 (not= (:signatures a) (:signatures b)) (assoc "signatures" {"from" (:signatures a) "to" (:signatures b)}))]
    (assoc result "psosf-diff" format-version "identical" (empty? result) "comparable" true)))

(defn- json-errors [errors]
  (mapv #(cond-> {"code" (name (:code %)) "message" (:message %)} (:file %) (assoc "file" (:file %))) errors))

(defn diff
  "The diff between two archives given as entries. When either can't be read,
   the diff has \"comparable\" false, each archive's errors and which files
   differ, and it can't be applied."
  [entries-a entries-b]
  (let [ra (core/read-entries entries-a) rb (core/read-entries entries-b)]
    (if (or (seq (:errors ra)) (seq (:errors rb)))
      (let [ka (set (keys entries-a)) kb (set (keys entries-b))]
        {"psosf-diff" format-version
         "identical" (= entries-a entries-b)
         "comparable" false
         "errors" {"from" (json-errors (:errors ra)) "to" (json-errors (:errors rb))}
         "files" (cond-> {}
                   (seq (remove ka kb)) (assoc "added" (vec (sort (remove ka kb))))
                   (seq (remove kb ka)) (assoc "removed" (vec (sort (remove kb ka))))
                   (seq (filter #(and (kb %) (not= (entries-a %) (entries-b %))) ka))
                   (assoc "changed" (vec (sort (filter #(and (kb %) (not= (entries-a %) (entries-b %))) ka)))))})
      (diff-archives (:archive ra) (:archive rb)))))

(def diff-entries
  "An alias of diff, matching the library's entries-based naming."
  diff)

;; ========================================================
;; Patching
;; ========================================================

(defn- conflict [message & [data]]
  (throw (ex-info (str "The diff doesn't apply: " message) (merge {:psosf/error :patch-conflict} data))))

(defn- json->column [c]
  (cond-> {:header (get c "header") :type (get c "type")
           :annotation (sheet/annotation-lines (or (get c "annotation") ""))
           :style (get c "style")}))

(defn- json->sheet [s]
  {:name (get s "sheet")
   :columns (mapv json->column (get s "columns"))
   :rows (mapv #(mapv ->cell %) (get s "rows"))})

(defn- apply-column-changes [column ch]
  (cond-> column
    (get ch "type")       (assoc :type (get-in ch ["type" "to"]))
    (get ch "style")      (assoc :style (get-in ch ["style" "to"]))
    (get ch "annotation") (assoc :annotation (sheet/annotation-lines (get-in ch ["annotation" "to"])))))

(defn- check-column-changes [sheet-name k column ch]
  (doseq [[field current] [["type" (:type column)] ["style" (:style column)]
                           ["annotation" (sheet/annotation-text (:annotation column))]]
          :when (and (contains? ch field) (not= current (get-in ch [field "from"])))]
    (conflict (str "the " field " of column \"" k "\" in \"" sheet-name "\" is not what the diff expects."))))

(defn- new-columns [s sd]
  (let [ka (column-keys (:columns s))
        by-key (zipmap ka (:columns s))
        changes (into {} (map (juxt #(get % "column") identity)) (get sd "columns-changed"))
        added (into {} (map (juxt #(get % "column") json->column)) (get sd "columns-added"))
        to-keys (or (get-in sd ["columns" "to"]) ka)]
    (when-let [from (get-in sd ["columns" "from"])]
      (when (not= from ka)
        (conflict (str "the columns of \"" (:name s) "\" are not what the diff expects."))))
    (doseq [[k ch] changes]
      (when-not (by-key k) (conflict (str "\"" (:name s) "\" has no column \"" k "\".")))
      (check-column-changes (:name s) k (by-key k) ch))
    (mapv (fn [k]
            (cond (added k) (added k)
                  (by-key k) (apply-column-changes (by-key k) (changes k))
                  :else (conflict (str "the diff names a column \"" k "\" it doesn't define."))))
          to-keys)))

(defn- rebase-cell [cell sheet-name i j old-headers new-headers]
  (if (= :formula (:kind cell))
    (assoc cell :text (rebase (:text cell) sheet-name i j old-headers new-headers))
    cell))

(defn- patch-rows [s sd final-keys old-headers new-headers]
  (let [ka (column-keys (:columns s))
        ia (zipmap ka (range))
        rows (vec (:rows s))
        added-cols (into {} (map (juxt #(get % "column") #(get % "values"))) (get sd "columns-added"))
        from-n (get-in sd ["rows" "from"] (count rows))
        to-n (get-in sd ["rows" "to"] (count rows))
        _ (when (not= from-n (count rows))
            (conflict (str "\"" (:name s) "\" has " (count rows) " rows, not " from-n ".")))
        removed (into {} (for [r (get sd "rows-removed")] [(- (get r "row") row-offset) (get r "cells")]))
        added (into {} (for [r (get sd "rows-added")] [(- (get r "row") row-offset) (get r "cells")]))
        changes (into {} (for [r (get sd "rows-changed")]
                           [(- (get r "from-row") row-offset)
                            {:to (- (get r "to-row") row-offset)
                             :cells (into {} (map (juxt #(get % "column") identity)) (get r "cells"))}]))
        _ (doseq [[i cells] removed]
            (when (or (>= i (count rows)) (not= cells (row-fields ka (rows i))))
              (conflict (str "row " (+ i row-offset) " of \"" (:name s) "\" is not the row the diff removes."))))
        kept (remove removed (range (count rows)))
        positions (remove added (range to-n))
        _ (when (not= (count kept) (count positions))
            (conflict (str "the rows of \"" (:name s) "\" don't add up to " to-n ".")))
        moves (zipmap kept positions)]
    (doseq [[i {:keys [to]}] changes]
      (when (not= to (moves i))
        (conflict (str "row " (+ i row-offset) " of \"" (:name s) "\" doesn't land where the diff expects."))))
    (vec (for [j (range to-n)]
           (if-let [cells (added j)]
             (mapv #(->cell (get cells % "")) final-keys)
             (let [i (some (fn [[i' j']] (when (= j j') i')) moves)
                   row (rows i)
                   cell-changes (get-in changes [i :cells])]
               (mapv (fn [k]
                       (if (contains? added-cols k)
                         (->cell (get (added-cols k) (str (+ j row-offset)) ""))
                         (let [old (get row (ia k))]
                           (if-let [ch (get cell-changes k)]
                             (if (= (->field old) (get ch "from"))
                               (->cell (get ch "to"))
                               (conflict (str "cell " k " in row " (+ i row-offset) " of \"" (:name s) "\" is not what the diff expects.")))
                             (rebase-cell old (:name s) i j old-headers new-headers)))))
                     final-keys)))))))

(defn patch-archive
  "Applies a diff to a read archive, returning the patched archive."
  [archive d]
  (when (false? (get d "comparable"))
    (conflict "it compares archives that couldn't be read."))
  (when (not= format-version (get d "psosf-diff"))
    (conflict (str "it is diff format version " (get d "psosf-diff") ", and this library reads version " format-version ".")))
  (let [sheets (into {} (map (juxt :name identity)) (:sheets archive))
        names (mapv :name (:sheets archive))
        _ (when-let [from (get-in d ["sheet-order" "from"])]
            (when (not= from names) (conflict "the worksheets are not the ones the diff expects.")))
        _ (doseq [s (get d "sheets-removed")]
            (when-not (= (sheet->json (sheets (get s "sheet"))) s)
              (conflict (str "worksheet \"" (get s "sheet") "\" is not the one the diff removes."))))
        sheet-diffs (into {} (map (juxt #(get % "sheet") identity)) (get d "sheets-changed"))
        _ (doseq [n (keys sheet-diffs)] (when-not (sheets n) (conflict (str "there is no worksheet \"" n "\"."))))
        added (into {} (map (juxt #(get % "sheet") json->sheet)) (get d "sheets-added"))
        final-names (or (get-in d ["sheet-order" "to"]) names)
        old-headers (headers-of archive)
        columns (into {} (for [n final-names]
                           [n (cond (added n) (:columns (added n))
                                    (sheet-diffs n) (new-columns (sheets n) (sheet-diffs n))
                                    :else (:columns (sheets n)))]))
        new-headers (into {} (for [[n cs] columns] [n (column-keys cs)]))
        new-sheets (vec (for [n final-names]
                          (cond (added n) (added n)
                                :else
                                (let [s (sheets n) sd (get sheet-diffs n {})]
                                  {:name n
                                   :columns (columns n)
                                   :rows (patch-rows s sd (new-headers n) old-headers new-headers)}))))
        manifest (reduce (fn [m {:strs [field] :as ch}]
                           (when (not= (get m field) (get ch "from"))
                             (conflict (str "the manifest's \"" field "\" is not what the diff expects.")))
                           (if (contains? ch "to") (assoc m field (get ch "to")) (dissoc m field)))
                         (:manifest archive) (get d "manifest"))
        tests (let [t (get d "tests")]
                (doseq [[n v] (get t "removed")]
                  (when (not= (test->json (get (:tests archive) n)) v) (conflict (str "test \"" n "\" is not the one the diff removes."))))
                (doseq [[n {:strs [from]}] (get t "changed")]
                  (when (not= (test->json (get (:tests archive) n)) from) (conflict (str "test \"" n "\" is not what the diff expects."))))
                (as-> (:tests archive) ts
                  (apply dissoc ts (keys (get t "removed")))
                  (into ts (for [[n v] (get t "added")] [n (json->test v)]))
                  (into ts (for [[n {:strs [to]}] (get t "changed")] [n (json->test to)]))))
        signatures (if-let [sg (get d "signatures")]
                     (if (= (:signatures archive) (get sg "from"))
                       (get sg "to")
                       (conflict "the signatures are not what the diff expects."))
                     (:signatures archive))]
    (assoc archive :manifest manifest :sheets new-sheets :tests tests :signatures signatures)))

(defn patch
  "Applies a diff to an archive given as entries, returning the patched
   archive's entries in canonical form. Throws an ex-info with
   :psosf/error :patch-conflict when the archive isn't the one the diff was
   made from."
  [entries d]
  (let [{:keys [archive errors]} (core/read-entries entries)]
    (when (seq errors) (conflict "the archive it is applied to can't be read."))
    (core/write-entries (patch-archive archive d))))

;; ========================================================
;; For people: a report and a summary, computed from a diff alone
;; ========================================================

(defn- show [v] (if (string? v) (str "\"" v "\"") (pr-str v)))

(defn- show-field [f] (show (display f)))

(defn- cells-line
  "A row's cells in column order."
  [order cells]
  (string/join ", " (for [k (concat (filter #(contains? cells %) order) (sort (remove (set order) (keys cells))))]
                      (str k " " (show-field (get cells k))))))

(defn- annotation-change
  "The annotation lines removed and added between two annotation texts."
  [{:strs [from to]}]
  (let [a (string/split-lines (or from "")) b (string/split-lines (or to ""))
        sa (set a) sb (set b)]
    {:removed (vec (remove #(or (sb %) (string/blank? %)) a))
     :added   (vec (remove #(or (sa %) (string/blank? %)) b))}))

(defn- line-kind [line]
  (if (string/starts-with? line "pebblestream:") "directive" "note"))

(declare counted)

(defn- common-order
  "The order of the names in both lists, before and after, when it changed."
  [{:strs [from to]}]
  (let [common (filter (set to) from) after (filter (set from) to)]
    (when (not= common after) [common after])))

(defn report
  "A diff as lines of text for people, with at most max-rows rows per
   worksheet section (default 20)."
  ([d] (report d 20))
  ([d max-rows]
   (let [lines (transient [])
         add! #(conj! lines %)
         capped (fn [xs f]
                  (doseq [x (take max-rows xs)] (add! (f x)))
                  (when (> (count xs) max-rows)
                    (add! (str "    … and " (- (count xs) max-rows) " more"))))]
     (cond
       (false? (get d "comparable"))
       (do (add! "The archives can't be compared, because one or both can't be read:")
           (doseq [[side label] [["from" "first"] ["to" "second"]] e (get-in d ["errors" side])]
             (add! (str "  " label ": " (get e "message"))))
           (doseq [[k label] [["added" "+"] ["removed" "-"] ["changed" "~"]] f (get-in d ["files" k])]
             (add! (str "  " label " " f))))

       (get d "identical")
       (add! "The archives are identical.")

       :else
       (do
         (when-let [m (seq (get d "manifest"))]
           (add! "Manifest")
           (doseq [{:strs [field] :as ch} m]
             (add! (str "  " field ": " (if (contains? ch "from") (show (get ch "from")) "(none)")
                        " → " (if (contains? ch "to") (show (get ch "to")) "(none)")))))
         (doseq [s (get d "sheets-added")]
           (add! (str "+ worksheet \"" (get s "sheet") "\" (" (count (get s "columns")) " columns, " (count (get s "rows")) " rows)")))
         (doseq [s (get d "sheets-removed")]
           (add! (str "- worksheet \"" (get s "sheet") "\" (" (count (get s "rows")) " rows)")))
         (when-let [[from to] (some-> (get d "sheet-order") common-order)]
           (add! (str "~ worksheet order: " (string/join ", " from) " → " (string/join ", " to))))
         (doseq [s (get d "sheets-changed")]
           (add! (str "Worksheet \"" (get s "sheet") "\" (" (get-in s ["rows" "from"]) " → " (get-in s ["rows" "to"]) " rows)"))
           (doseq [{:strs [column type values]} (get s "columns-added")]
             (add! (str "  + column \"" column "\" (" type ", " (counted (count values) "value" "values") " in existing rows)")))
           (doseq [{:strs [column type]} (get s "columns-removed")]
             (add! (str "  - column \"" column "\" (" type ")")))
           (doseq [c (get s "columns-changed")]
             (when-let [{:strs [from to]} (get c "type")]
               (add! (str "  ~ column \"" (get c "column") "\" type: " from " → " to)))
             (when (contains? c "style")
               (add! (str "  ~ column \"" (get c "column") "\" style changed")))
             (when-let [ann (get c "annotation")]
               (let [{:keys [removed added]} (annotation-change ann)]
                 (doseq [r removed] (add! (str "  - " (line-kind r) " on \"" (get c "column") "\": " r)))
                 (doseq [a added] (add! (str "  + " (line-kind a) " on \"" (get c "column") "\": " a))))))
           (when-let [[from to] (some-> (get s "columns") common-order)]
             (add! (str "  ~ column order: " (string/join ", " from) " → " (string/join ", " to))))
           (capped (get s "rows-changed")
                   (fn [{:strs [from-row to-row cells]}]
                     (str "  ~ row " (if (= from-row to-row) from-row (str from-row " → " to-row)) ": "
                          (string/join "; " (for [{:strs [column from to kind]} cells]
                                              (str column " " (show-field from) " → " (show-field to)
                                                   (case kind
                                                     "formula-to-value" " (formula replaced by a value)"
                                                     "value-to-formula" " (value replaced by a formula)"
                                                     "")))))))
           (capped (get s "rows-added") (fn [{:strs [row cells]}] (str "  + row " row ": " (cells-line (get-in s ["columns" "to"]) cells))))
           (capped (get s "rows-removed") (fn [{:strs [row cells]}] (str "  - row " row ": " (cells-line (get-in s ["columns" "from"]) cells)))))
         (when-let [t (get d "tests")]
           (doseq [n (sort (keys (get t "added")))] (add! (str "+ test \"" n "\"")))
           (doseq [n (sort (keys (get t "removed")))] (add! (str "- test \"" n "\"")))
           (doseq [n (sort (keys (get t "changed")))] (add! (str "~ test \"" n "\""))))
         (when (get d "signatures")
           (add! "~ signatures changed"))))
     (persistent! lines))))

(defn- counted [n singular plural]
  (str n " " (if (= 1 n) singular plural)))

(defn- sentence [parts]
  (case (count parts)
    0 nil
    1 (first parts)
    (str (string/join ", " (butlast parts)) " and " (last parts))))

(defn- sheet-summary [s]
  (let [changes (get s "columns-changed")
        directive-changes (reduce + (for [c changes :let [a (get c "annotation")] :when a
                                          :let [{:keys [removed added]} (annotation-change a)]]
                                      (count (filter #(string/starts-with? % "pebblestream:") (concat removed added)))))
        type-changes (count (filter #(get % "type") changes))
        style-changes (count (filter #(contains? % "style") changes))
        formula-changes (count (for [r (get s "rows-changed") c (get r "cells") :when (not= "value" (get c "kind"))] c))
        parts (cond-> []
                (seq (get s "columns-added")) (conj (str (counted (count (get s "columns-added")) "column" "columns") " added"))
                (seq (get s "columns-removed")) (conj (str (counted (count (get s "columns-removed")) "column" "columns") " removed"))
                (pos? type-changes) (conj (str (counted type-changes "column type" "column types") " changed"))
                (pos? style-changes) (conj (str (counted style-changes "column style" "column styles") " changed"))
                (pos? directive-changes) (conj (str (counted directive-changes "directive" "directives") " changed"))
                (some-> (get s "columns") common-order) (conj "columns reordered")
                (seq (get s "rows-changed")) (conj (str (counted (count (get s "rows-changed")) "row" "rows") " changed"
                                                      (when (pos? formula-changes)
                                                        (str " (" (counted formula-changes "formula" "formulas") ")"))))
                (seq (get s "rows-added")) (conj (str (counted (count (get s "rows-added")) "row" "rows") " added"))
                (seq (get s "rows-removed")) (conj (str (counted (count (get s "rows-removed")) "row" "rows") " removed")))]
    (when (seq parts)
      (str "In \"" (get s "sheet") "\", " (sentence parts) "."))))

(defn summary
  "A diff in a short paragraph for people: for a commit message, a review
   comment or an agent's report."
  [d]
  (cond
    (false? (get d "comparable"))
    (str "The archives can't be compared, because "
         (cond (and (seq (get-in d ["errors" "from"])) (seq (get-in d ["errors" "to"]))) "neither can be read"
               (seq (get-in d ["errors" "from"])) "the first can't be read"
               :else "the second can't be read")
         " as PSOSF.")

    (get d "identical")
    "The archives are identical."

    :else
    (let [named (fn [xs] (string/join ", " (map #(get % "sheet") xs)))
          t (get d "tests")
          overall (cond-> []
                    (seq (get d "manifest"))
                    (conj (str (counted (count (get d "manifest")) "manifest field" "manifest fields") " changed ("
                               (string/join ", " (map #(get % "field") (get d "manifest"))) ")"))
                    (seq (get d "sheets-added"))
                    (conj (str (counted (count (get d "sheets-added")) "worksheet" "worksheets") " added (" (named (get d "sheets-added")) ")"))
                    (seq (get d "sheets-removed"))
                    (conj (str (counted (count (get d "sheets-removed")) "worksheet" "worksheets") " removed (" (named (get d "sheets-removed")) ")"))
                    (some-> (get d "sheet-order") common-order) (conj "worksheets reordered")
                    (seq t)
                    (conj (str "tests changed ("
                               (sentence (for [[k label] [["added" "added"] ["removed" "removed"] ["changed" "changed"]]
                                               :let [n (count (get t k))] :when (pos? n)]
                                           (str n " " label))) ")"))
                    (get d "signatures") (conj "signatures changed"))
          first-sentence (when (seq overall)
                           (let [x (sentence overall)] (str (string/upper-case (subs x 0 1)) (subs x 1) ".")))]
      (string/join " " (remove nil? (cons first-sentence (keep sheet-summary (get d "sheets-changed"))))))))

;; ========================================================
;; Details for people: what changed, to what, and where
;; ========================================================

(defn- capitalize-first
  "The string with only its first letter capitalized; the rest is left alone."
  [s]
  (if (seq s) (str (string/upper-case (subs s 0 1)) (subs s 1)) s))

(defn- code [f]
  (let [t (display f)] (if (string/blank? t) "(blank)" (str "`" t "`"))))

(defn- address [order column row]
  (when-let [i (first (keep-indexed #(when (= %2 column) %1) order))]
    (str (column-letters (inc i)) row)))

(defn- row-ranges
  "Row numbers as compact ranges: 3, 5–7, 10."
  [rows]
  (->> (sort (distinct rows))
       (reduce (fn [acc r]
                 (let [[lo hi] (peek acc)]
                   (if (and hi (= r (inc hi))) (conj (pop acc) [lo r]) (conj acc [r r]))))
               [])
       (map (fn [[lo hi]] (if (= lo hi) (str lo) (str lo "–" hi))))
       (string/join ", ")))

(defn- rows-phrase [rows]
  (str (if (= 1 (count (distinct rows))) "row " "rows ") (row-ranges rows)))

(defn- bullets
  "Markdown bullets, at most max-items, then a count of the rest."
  [items max-items]
  (concat (map #(str "- " %) (take max-items items))
          (when (> (count items) max-items)
            [(str "- … and " (- (count items) max-items) " more")])))

(defn- section [title items max-items]
  (when (seq items)
    (concat ["" (str "### " title)] (bullets items max-items))))

(defn- column-label [order column]
  (if-let [i (first (keep-indexed #(when (= %2 column) %1) order))]
    (str "column " (column-letters (inc i)) " (" column ")")
    (str "column \"" column "\"")))

(defn- sheet-details [s max-items]
  (let [from-order (get-in s ["columns" "from"])
        to-order (get-in s ["columns" "to"])
        input? (get s "input")
        changed (get s "rows-changed")
        cell-items (fn [pred]
                     (for [{:strs [from-row to-row cells]} changed
                           {:strs [column from to kind]} cells
                           :when (pred kind)]
                       (let [where (str (address to-order column to-row) " (" column
                                        (when (not= from-row to-row) (str "; row " from-row " before"))
                                        ")")]
                         (case kind
                           "formula" (str where ": " (code from) " changed to " (code to) ".")
                           "formula-to-value" (str where ": the formula " (code from) " was replaced by the value " (code to) ".")
                           "value-to-formula" (str where ": the value " (code from) " was replaced by the formula " (code to) ".")
                           (str where ": " (code from) " changed to " (code to) ".")))))
        row-line (fn [order cells]
                   (string/join ", " (for [k (filter #(contains? cells %) order)] (str k " " (code (get cells k))))))
        formulas (cell-items #(not= "value" %))
        data (if input?
               (let [cs (map #(get % "to-row") changed)
                     as (map #(get % "row") (get s "rows-added"))
                     rs (map #(get % "row") (get s "rows-removed"))]
                 (cond-> []
                   (seq cs) (conj (str "Values changed in " (rows-phrase cs) ", numbered as in the new version."))
                   (seq as) (conj (str (capitalize-first (rows-phrase as)) " " (if (= 1 (count as)) "was" "were") " inserted."))
                   (seq rs) (conj (str (capitalize-first (rows-phrase rs)) " of the earlier version " (if (= 1 (count rs)) "was" "were") " deleted."))))
               (concat (cell-items #(= "value" %))
                       (for [{:strs [row cells]} (get s "rows-added")]
                         (str "Row " row " was inserted: " (row-line to-order cells) "."))
                       (for [{:strs [row cells]} (get s "rows-removed")]
                         (str "Row " row " of the earlier version was deleted: " (row-line from-order cells) "."))))
        directives (for [c (get s "columns-changed")
                         :let [ann (get c "annotation")] :when ann
                         :let [{:keys [removed added]} (annotation-change ann)]
                         [verb line] (concat (map #(vector "Removed" %) removed) (map #(vector "Added" %) added))]
                     (str verb " " (if (= "directive" (line-kind line)) "the directive" "the note") " " (code line)
                          (if (= verb "Removed") " from " " to ") (column-label to-order (get c "column")) "."))
        columns (concat
                 (for [{:strs [column type values annotation]} (get s "columns-added")]
                   (str (capitalize-first (column-label to-order column)) " was added, of type " type
                        (when (seq values)
                          (str ", with " (if input?
                                           (str "values in " (rows-phrase (map #(parse-long* %) (keys values))))
                                           (string/join ", " (for [[r f] (sort-by #(parse-long* (key %)) values)]
                                                               (str (address to-order column r) " " (code f)))))))
                        (when-not (string/blank? annotation) (str ", and the annotation " (code annotation)))
                        "."))
                 (for [{:strs [column type]} (get s "columns-removed")]
                   (str (capitalize-first (column-label from-order column)) " of type " type " was removed."))
                 (for [c (get s "columns-changed") :let [t (get c "type")] :when t]
                   (str "The type of " (column-label to-order (get c "column")) " changed from " (get t "from") " to " (get t "to") "."))
                 (for [c (get s "columns-changed") :when (contains? c "style")]
                   (str "The formatting of " (column-label to-order (get c "column")) " changed."))
                 (when-let [[from to] (common-order (get s "columns"))]
                   [(str "The columns were reordered, from " (string/join ", " from) " to " (string/join ", " to) ".")]))]
    (concat ["" (str "## Worksheet \"" (get s "sheet") "\"" (when input? " (input)"))
             (let [n (get-in s ["rows" "from"])]
               (str n (if (= 1 n) " row" " rows") " before, " (get-in s ["rows" "to"]) " after."))]
            (section "Formulas" formulas max-items)
            (section "Data" data max-items)
            (section "Directives" directives max-items)
            (section "Columns" columns max-items))))

(defn details
  "A diff for people, in Markdown: for each worksheet, which formulas, data,
   directives and columns changed, what they changed to, and where, by cell
   address in the new version. Input worksheets (no formulas, and no
   directive that produces their rows) give the affected row numbers rather
   than every value. Each section lists at most max-items changes (default 50)."
  ([d] (details d 50))
  ([d max-items]
   (cond
     (false? (get d "comparable"))
     (concat ["# Changes" "" (summary d)]
             (for [[side label] [["from" "first"] ["to" "second"]] e (get-in d ["errors" side])]
               (str "- The " label " archive: " (get e "message"))))

     (get d "identical")
     ["# Changes" "" "The archives are identical."]

     :else
     (let [manifest (for [{:strs [field] :as ch} (get d "manifest")]
                      (str "The " field " "
                           (cond (not (contains? ch "from")) (str "was set to " (code (str (get ch "to")))) 
                                 (not (contains? ch "to")) (str "was removed (it was " (code (str (get ch "from"))) ")")
                                 :else (str "changed from " (code (str (get ch "from"))) " to " (code (str (get ch "to")))))
                           "."))
           sheets (concat
                   (for [s (get d "sheets-added")]
                     (str "Worksheet \"" (get s "sheet") "\" was added, with " (counted (count (get s "columns")) "column" "columns")
                          " and " (counted (count (get s "rows")) "row" "rows") "."))
                   (for [s (get d "sheets-removed")]
                     (str "Worksheet \"" (get s "sheet") "\" was removed."))
                   (when-let [[from to] (some-> (get d "sheet-order") common-order)]
                     [(str "The worksheets were reordered, from " (string/join ", " from) " to " (string/join ", " to) ".")]))
           t (get d "tests")
           others (concat
                   (for [n (sort (keys (get t "added")))] (str "Test \"" n "\" was added."))
                   (for [n (sort (keys (get t "removed")))] (str "Test \"" n "\" was removed."))
                   (for [n (sort (keys (get t "changed")))] (str "Test \"" n "\" changed."))
                   (when (get d "signatures") ["The signatures changed; verify them again."]))]
       (vec (concat ["# Changes" "" (summary d)]
                    (when (seq manifest) (concat ["" "## Archive"] (bullets manifest max-items)))
                    (when (seq sheets) (concat ["" "## Worksheets"] (bullets sheets max-items)))
                    (mapcat #(sheet-details % max-items) (get d "sheets-changed"))
                    (when (seq others) (concat ["" "## Tests and signatures"] (bullets others max-items)))))))))

