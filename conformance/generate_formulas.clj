;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

;; Writes the formula conformance cases into conformance/formulas.json.
;;
;;   bb conformance:generate-formulas
;;
;; Each case is a formula, the names map to resolve it with (if any), and the
;; result every implementation must return: the JSON-shaped result of
;; parse-formula, and the EDN text of parse-formula-edn, which must match
;; byte for byte.

(ns generate-formulas
  (:require [clojure.java.io :as io]
            [psosf.api :as api]
            [psosf.json :as json]))

(def cases
  "Every node type, both outcomes, escaping, and named formulas."
  [["number" "=31+2/17.1"]
   ["number-exact-text" "=0.1+1.50+1E3+12345678901234567890.123456789+.5"]
   ["precedence" "=A1-B1+C1+D1*E1*F1"]
   ["exponent-and-negation" "=401*(31+2/17.1)^-3"]
   ["percent" "=17+3%*81"]
   ["concatenation" "=\"Withholding - \"&E:E"]
   ["comparison" "=AB2<>33"]
   ["string-escapes" "=\"say \"\"hi\"\"\"&\"a\\b\""]
   ["boolean-and-error" "=IF(true,#N/A,FALSE)"]
   ["cell-references" "=$A$1+A$2+$B3+C4"]
   ["quoted-sheet" "='Sheet''s'!A2"]
   ["sheet-range" "='COG'!A3:'COG'!B3"]
   ["column-and-row-ranges" "=SUM(Income!A:A)+SUM(1:1)"]
   ["function-and-omitted-argument" "=SUM(Y18:Y20,)"]
   ["no-arguments" "=NOW()"]
   ["xlfn-prefix" "=_xlfn.TEXTJOIN(\",\",TRUE,B7,\"a\")"]
   ["dotted-function-name" "=PS.MATCHES(\"1\",A2:B3,2)"]
   ["intersection" "=SUM(A:C C:C)"]
   ["union" "=SUM((A1,B1))"]
   ["array-constant" "={1,-2.50;\"x\",TRUE}"]
   ["implicit-intersection" "=@A:A"]
   ["spill" "=SUM(A2#)"]
   ["parentheses" "=(401*31)^3"]
   ["unresolved-name" "=IF(rounding,1,0)"]
   ["named-formula" "=interest/12*100" {"interest" "ROUND(A23-17,2)"}]
   ["named-formula-case" "=INTEREST" {"interest" "=A1"}]
   ["nested-names" "=net" {"net" "gross-tax" "gross" "A2" "tax" "B2*rate" "rate" "0.3"}]
   ["error-empty" "="]
   ["error-unclosed-string" "=\"abc"]
   ["error-dangling-operator" "=1+"]
   ["error-unmatched-paren" "=SUM(A1))"]
   ["error-unknown-error-value" "=SUM(A2:B3, #N/A!)"]
   ["error-name-cycle" "=1+a" {"a" "b*2" "b" "a+1"}]
   ["error-unreadable-name" "=1+rate" {"rate" "ROUND(A1"}]])

(defn- options [names] (if names {"names" names} {}))

(spit (io/file "conformance" "formulas.json")
      (json/write-canonical
       {"version" "1"
        "cases" (vec (for [[name formula names] cases]
                       (cond-> {"name" name
                                "formula" formula
                                "json" (api/parse-formula formula (options names))
                                "edn" (api/parse-formula-edn formula (options names))}
                         names (assoc "names" names))))}))
(println "Wrote" (count cases) "formula cases to conformance/formulas.json")
