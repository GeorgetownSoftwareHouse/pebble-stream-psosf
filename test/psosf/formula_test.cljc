;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.formula-test
  (:require [clojure.test :refer [deftest is testing]]
            [psosf.formula :as f]))

(def excel-accepts
  "Formulas Excel lets a user type; each must parse."
  ["=1" "=-2^2" "=C2<=0" "=SUM(B:B)*2" "=A1+B1*C1" "=IF(A1,,1)" "=IF(A1>0,\"yes\",\"no\")"
   "=ROUND(C2*D2,2)" "='Account Totals'!B2" "='It''s'!A1" "=Accounts!$C$2" "=SUM(Accounts!C:C)"
   "=VLOOKUP(A2,Rates!A:B,2,FALSE)" "=INDEX(B:B,MATCH(A2,A:A,0))" "=\"a\"\"b\"&C2" "=10%" "=-A1%"
   "=TRUE" "=NOW()" "=_xlfn.STDEV.S(B:B)" "=SUM(1:1)" "=SUM($2:$5)" "={1,2;3,4}" "=SUM({1,-2.5,\"x\",TRUE})"
   "=#N/A" "=IFERROR(1/0,#DIV/0!)" "=SUM((A1,B1))" "=SUM(A1:B5 B2:C3)" "=@A1:A10" "=A1#"
   "=SUMIFS(C:C,A:A,\"x\",B:B,\">0\")" "=Rate*2" "= 1 + 2 " "=SUM( A1 , B1 )" "=OFFSET(A1,1,1):B10"
   "=1.5E+3" "=.5" "=A1=B1" "=A1<>B1" "=\"\"" "=SUM(XFD1)" "=R1C1" "=TEXTJOIN(\",\",TRUE,A:A)"])

(def excel-refuses
  "Formulas Excel won't accept, each with where the mistake is."
  {"=SUM(B:B" 4, "=SUM(B:B))" 9, "=1+" 2, "=*2" 1, "=\"abc" 1, "=#FOO" 1, "=A1 2" 4,
   "=[Book1]Sheet1!A1" 1, "SUM(1)" 0, "=" 1, "='Unclosed!A1" 1, "=Sheet1!" 8, "={1,2;3}" 1,
   "={A1}" 2, "=(1,2)" 1, "=IF(A1>0,1,2" 3, "=2:A" 2, "=A1:1" 3})

(deftest formulas-excel-accepts-parse
  (doseq [x excel-accepts]
    (is (:ast (f/parse x)) x)))

(deftest formulas-excel-refuses-are-reported-where-they-go-wrong
  (doseq [[x at] excel-refuses]
    (let [{:keys [error]} (f/parse x)]
      (is error x)
      (is (= at (:position error)) x)
      (is (string? (:message error)) x))))

(deftest precedence-matches-excel
  (testing "negation binds tighter than ^, so =-2^2 is 4"
    (let [ast (:ast (f/parse "=-2^2"))]
      (is (= "^" (:op ast)))
      (is (= :unary (get-in ast [:left :type])))))
  (testing "^ is left to right, so =2^3^2 is 64"
    (is (= "^" (get-in (f/parse "=2^3^2") [:ast :left :op]))))
  (testing "* before +, & after +, comparison last"
    (let [ast (:ast (f/parse "=A1+B1*C1&\"x\"=D1"))]
      (is (= "=" (:op ast)))
      (is (= "&" (get-in ast [:left :op])))
      (is (= "+" (get-in ast [:left :left :op])))
      (is (= "*" (get-in ast [:left :left :right :op]))))))

(deftest numbers-keep-their-exact-text
  ;; The runtime decides how to represent a number (double or BigDecimal);
  ;; converting at parse time could lose digits.
  (let [ast (:ast (f/parse "=31+2/17.1"))]
    (is (= ["31" "2" "17.1"] (map :text (filter #(= :number (:type %)) (f/nodes ast)))))
    (is (not-any? :value (filter #(= :number (:type %)) (f/nodes ast)))))
  (is (= ["0.1" "1.50" "1E3" "12345678901234567890.123456789" ".5"]
         (map :text (filter #(= :number (:type %)) (f/nodes (:ast (f/parse "=0.1+1.50+1E3+12345678901234567890.123456789+.5")))))))
  (testing "a minus in a formula is negation; in an array constant it belongs to the number"
    (is (= {:type :unary :op "-"} (select-keys (:ast (f/parse "=-5")) [:type :op])))
    (is (= [["1" "-2.50"] ["3E2" "0.1"]] (mapv #(mapv :text %) (:rows (:ast (f/parse "={1,-2.50;3E2,0.1}"))))))))

(deftest spans-cover-the-text-each-node-came-from
  (testing "a parenthesized node's span includes its parentheses"
    (let [ast (:ast (f/parse "=(401*31)^3"))]
      (is (= [1 11] ((juxt :start :end) ast)))
      (is (= [1 9] ((juxt :start :end) (:left ast))))
      (is (true? (:parens (:left ast))))))
  (testing "every node's span is the text it came from"
    (doseq [s excel-accepts
            :let [ast (:ast (f/parse s))]
            n (f/nodes ast)
            :when (not= :missing (:type n))]
      (is (<= 1 (:start n) (:end n) (count s)) s))))

(deftest what-the-tree-tells
  (is (= ["IF" "SUM" "ROUND" "STDEV.S"]
         (map :name (f/function-calls (:ast (f/parse "=IF(SUM(B:B)>0,ROUND(C2,2),_xlfn.STDEV.S(D:D))"))))))
  (is (= #{"Account Totals" "Accounts"} (f/sheets-referred-to (:ast (f/parse "='Account Totals'!B2+Accounts!C:C+B2")))))
  (is (= ["B2:B100"] (let [s "=SUM(B2:B100)+SUM(A2:D2)+SUM(B:B)"]
                        (map #(subs s (:start %) (:end %)) (f/bounded-vertical-ranges (:ast (f/parse s))))))))

(deftest argument-counts
  (let [problem #(f/argument-count-problem (first (f/function-calls (:ast (f/parse %)))))]
    (is (= "ROUND takes 2 arguments; this call has 1." (problem "=ROUND(B2)")))
    (is (= "VLOOKUP takes at least 3 arguments; this call has 2." (problem "=VLOOKUP(A1,B:C)")))
    (is (re-find #"criterion is missing" (problem "=SUMIFS(C:C,A:A,\"x\",B:B)")))
    (is (re-find #"pairs" (problem "=IFS(A1,1,A2)")))
    (testing "omitted arguments count, as in Excel"
      (is (nil? (problem "=IF(A1,,1)"))))
    (is (nil? (problem "=SUM(A1,B1,C1)")))))

(def ^:private formula-chars (vec "=+-*/^&%<>(),:;!$'\"{}#@ 0123456789.ABCZabz_[]|\\é"))

(defn- random-ints
  "A deterministic stream of pseudo-random integers (a linear congruential
   generator), the same on every platform, so this test needs no library."
  [seed]
  (rest (iterate #(mod (+ (* % 1103515245) 12345) 2147483648) seed)))

(deftest the-parser-never-throws
  (let [rs (random-ints 42)
        pick (fn [r xs] (nth xs (mod r (count xs))))
        texts (concat
               ;; random text after =
               (for [[n & cs] (take 1000 (partition 41 rs))]
                 (apply str "=" (map #(pick % formula-chars) (take (mod n 41) cs))))
               ;; formulas Excel accepts, with a few characters inserted somewhere
               (for [[a b & cs] (take 1000 (partition 7 (drop 50000 rs)))]
                 (let [base (pick a excel-accepts) i (mod b (inc (count base)))]
                   (str (subs base 0 i) (apply str (map #(pick % formula-chars) (take (mod a 5) cs))) (subs base i)))))]
    (doseq [t texts]
      (let [r (f/parse t)]
        (is (or (:ast r) (string? (get-in r [:error :message]))) t)))))

(deftest named-formulas
  (let [names {"interest" "ROUND(A23-17)"}
        ast (:ast (f/parse "=interest/12*100" {:names names}))
        named (first (filter #(= :named (:type %)) (f/nodes ast)))]
    (testing "a name in the map becomes a named node holding its parsed formula"
      (is (= {:type :named :name "interest" :formula "ROUND(A23-17)" :start 1 :end 9}
             (dissoc named :expr)))
      (is (= "ROUND" (get-in named [:expr :name])))
      (testing "positions inside the expression count from the start of the name's formula"
        (is (= [0 13] ((juxt :start :end) (:expr named)))))))
  (testing "names match without regard to case, and may start with ="
    (is (= :named (get-in (f/parse "=INTEREST" {:names {"interest" "=A1"}}) [:ast :type]))))
  (testing "names inside names are resolved"
    ;; net itself is resolved too, so it's the root
    (is (= ["net" "gross" "tax" "rate"]
           (map :name (filter #(= :named (:type %)) (f/nodes (:ast (f/parse "=net" {:names {"net" "gross-tax" "gross" "A2" "tax" "B2*rate" "rate" "0.3"}}))))))))
  (testing "a name not in the map stays a name"
    (is (= :name (get-in (f/parse "=unknown" {:names {"interest" "A1"}}) [:ast :type]))))
  (testing "a name that refers to itself is an error, at the name in the original formula"
    (let [{:keys [error]} (f/parse "=1+a" {:names {"a" "b*2" "b" "a+1"}})]
      (is (re-find #"refers to itself, through a → b → a" (:message error)))
      (is (= 3 (:position error)))))
  (testing "a name whose formula can't be read is reported at the name"
    (let [{:keys [error]} (f/parse "=1+rate" {:names {"rate" "ROUND(A1"}})]
      (is (re-find #"refers to ROUND\(A1, which can't be read" (:message error)))
      (is (= 3 (:position error)))))
  (testing "the checks see inside named formulas"
    (is (= ["ROUND takes 2 arguments; this call has 1."]
           (keep f/argument-count-problem (f/function-calls (:ast (f/parse "=interest" {:names {"interest" "ROUND(A23)"}}))))))))

