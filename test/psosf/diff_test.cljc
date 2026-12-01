;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.diff-test
  (:require [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [psosf.api :as api]
            [psosf.core :as core]
            [psosf.diff :as diff]
            [psosf.json :as json]))

(def manifest
  "{\n  \"format\": \"psosf\",\n  \"format-version\": \"1.1\",\n  \"name\": \"Ledger\",\n  \"sheets\": [\n    \"Accounts\"\n  ]\n}\n")

(def head "Account identifier.,\"pebblestream:not-blank\nCustomer type.\",Balance.,pebblestream:fail\ntext,text,number,boolean\n,,,\nid,type,amount,negative\n")

(defn- rows [n]
  (apply str (for [i (range 1 (inc n))] (str i ",individual," (* 100 i) ",psosf:=C" (inc i) "<0\n"))))

(def before {"manifest.json" manifest "Accounts.csv" (str head (rows 8))})

(def after
  {"manifest.json" (string/replace manifest "\"Ledger\"" "\"Account Balances\"")
   "Accounts.csv"
   (str "Account identifier.,Customer type.,Balance.,pebblestream:fail,\ntext,text,number,boolean,text\n,,,,\nid,type,amount,negative,region\n"
        (string/join "\n" ["1,individual,100,psosf:=C2<0,east"
                           "2,individual,250,psosf:=C3<0,"
                           "new,corporate,999,psosf:=C4<0,west"
                           "3,individual,300,psosf:=C5<0,"
                           "4,individual,400,psosf:=C6<=0,"
                           "5,individual,500,TRUE,"
                           "7,individual,700,psosf:=C8<0,"
                           "8,individual,800,psosf:=C9<0,"])
        "\n")})

(def d (diff/diff before after))
(def accounts (first (get d "sheets-changed")))

(deftest identical-archives
  (let [same (diff/diff before before)]
    (is (true? (get same "identical")))
    (is (= "The archives are identical." (diff/summary same)))
    (is (= (diff/patch before same) (diff/patch before (diff/diff before before))))))

(deftest a-diff-is-versioned-data
  (is (= 1 (get d "psosf-diff")))
  (is (false? (get d "identical")))
  (is (true? (get d "comparable"))))

(deftest manifest-and-columns
  (is (= [{"field" "name" "from" "Ledger" "to" "Account Balances"}] (get d "manifest")))
  (is (= {"from" ["id" "type" "amount" "negative"] "to" ["id" "type" "amount" "negative" "region"]} (get accounts "columns")))
  (is (= [{"column" "region" "header" "region" "type" "text" "annotation" "" "values" {"2" "east"}}]
         (get accounts "columns-added")))
  (is (= [{"column" "type" "annotation" {"from" "pebblestream:not-blank\nCustomer type." "to" "Customer type."}}]
         (get accounts "columns-changed"))))

(deftest an-inserted-row-is-one-row
  (testing "the inserted row is added; the rows below it are not reported as changed"
    (is (= [{"row" 4 "cells" {"id" "new" "type" "corporate" "amount" "999" "negative" "psosf:=C4<0" "region" "west"}}]
           (get accounts "rows-added"))))
  (testing "formulas that only shifted with their row are unchanged; real changes are recorded exactly"
    (is (= [{"from-row" 3 "to-row" 3 "cells" [{"column" "amount" "from" "200" "to" "250" "kind" "value"}]}
            {"from-row" 5 "to-row" 6 "cells" [{"column" "negative" "from" "psosf:=C5<0" "to" "psosf:=C6<=0" "kind" "formula"}]}
            {"from-row" 6 "to-row" 7 "cells" [{"column" "negative" "from" "psosf:=C6<0" "to" "TRUE" "kind" "formula-to-value"}]}]
           (get accounts "rows-changed"))))
  (is (= [{"row" 7 "cells" {"id" "6" "type" "individual" "amount" "600" "negative" "psosf:=C7<0"}}]
         (get accounts "rows-removed"))))

(deftest patch-reproduces-the-second-archive
  (is (= (core/write-entries (:archive (core/read-entries after))) (diff/patch before d)))
  (testing "a diff survives a round trip through JSON"
    (is (= (diff/patch before d) (diff/patch before (json/read-str (json/write-compact d)))))))

(deftest patch-refuses-the-wrong-archive
  (is (thrown-with-msg? #?(:clj clojure.lang.ExceptionInfo :cljs ExceptionInfo) #"doesn't apply"
                        (diff/patch after d)))
  (is (thrown-with-msg? #?(:clj clojure.lang.ExceptionInfo :cljs ExceptionInfo) #"cell amount in row 3"
                        (diff/patch (update before "Accounts.csv" string/replace "2,individual,200" "2,individual,201") d))))

(deftest references-by-header-survive-an-inserted-column
  (let [sheet (fn [cols row] {"manifest.json" manifest
                              "Accounts.csv" (str (string/join "," (repeat (count cols) "")) "\n"
                                                  (string/join "," (map second cols)) "\n"
                                                  (string/join "," (repeat (count cols) "")) "\n"
                                                  (string/join "," (map first cols)) "\n" row "\n")})
        a (sheet [["a" "number"] ["b" "number"]] "1,psosf:=A2*2")
        b (sheet [["new" "text"] ["a" "number"] ["b" "number"]] "x,1,psosf:=B2*2")
        dd (diff/diff a b)
        s (first (get dd "sheets-changed"))]
    (is (nil? (get s "rows-changed")) "=A2*2 and =B2*2 both mean twice column a in this row")
    (is (= (core/write-entries (:archive (core/read-entries b))) (diff/patch a dd)) "patch moves the reference to B")))

(deftest summary-and-report
  (is (= "1 manifest field changed (name). In \"Accounts\", 1 column added, 1 directive changed, 3 rows changed (2 formulas), 1 row added and 1 row removed."
         (diff/summary d)))
  (is (= ["Manifest"
          "  name: \"Ledger\" → \"Account Balances\""
          "Worksheet \"Accounts\" (8 → 8 rows)"
          "  + column \"region\" (text, 1 value in existing rows)"
          "  - directive on \"type\": pebblestream:not-blank"
          "  ~ row 3: amount \"200\" → \"250\""
          "  ~ row 5 → 6: negative \"=C5<0\" → \"=C6<=0\""
          "  ~ row 6 → 7: negative \"=C6<0\" → \"TRUE\" (formula replaced by a value)"
          "  + row 4: id \"new\", type \"corporate\", amount \"999\", negative \"=C4<0\", region \"west\""
          "  - row 7: id \"6\", type \"individual\", amount \"600\", negative \"=C7<0\""]
         (diff/report d)))
  (testing "the report caps each section; the diff never does"
    (is (some #(string/includes? % "… and 2 more") (diff/report d 1)))))

(deftest unreadable-archives
  (let [r (diff/diff before (assoc after "Accounts.csv" "=bad"))]
    (is (false? (get r "comparable")))
    (is (= ["Accounts.csv" "manifest.json"] (get-in r ["files" "changed"])))
    (is (= "The archives can't be compared, because the second can't be read as PSOSF." (diff/summary r)))
    (is (thrown? #?(:clj clojure.lang.ExceptionInfo :cljs ExceptionInfo) (diff/patch before r)))))

(deftest details-say-what-changed-to-what-and-where
  (let [text (string/join "\n" (diff/details d))]
    (doseq [line ["- D6 (negative; row 5 before): `=C5<0` changed to `=C6<=0`."
                  "- D7 (negative; row 6 before): the formula `=C6<0` was replaced by the value `TRUE`."
                  "- C3 (amount): `200` changed to `250`."
                  "- Row 4 was inserted: id `new`, type `corporate`, amount `999`, negative `=C4<0`, region `west`."
                  "- Removed the directive `pebblestream:not-blank` from column B (type)."
                  "- Column E (region) was added, of type text, with E2 `east`."]]
      (is (string/includes? text line) line)))
  (testing "an input worksheet gives the affected row numbers, not every value"
    (let [rates (fn [rows] {"manifest.json" (string/replace manifest "\"Accounts\"" "\"Rates\"")
                            "Rates.csv" (str "pebblestream:not-blank,\ntext,number\n,\ncurve,rate\n"
                                             (apply str (for [[c r] rows] (str c "," r "\n"))))})
          a (rates (for [i (range 10)] ["SOFR" (+ 500 i)]))
          b (rates (concat (for [i (range 10) :when (not= i 5)] ["SOFR" (if (#{2 3 8} i) (+ 600 i) (+ 500 i))]) [["SOFR" 599]]))
          text (string/join "\n" (diff/details (diff/diff a b)))]
      (is (string/includes? text "## Worksheet \"Rates\" (input)"))
      (is (string/includes? text "10 rows before, 10 after."))
      (is (string/includes? text "- Values changed in rows 4–5, 9, numbered as in the new version."))
      (is (string/includes? text "- Row 11 was inserted."))
      (is (string/includes? text "- Row 7 of the earlier version was deleted."))
      (is (not (string/includes? text "`602`")) "values are not listed"))))

(deftest api-shape
  (is (= d (api/diff before after)))
  (is (= {"summary" (diff/summary d) "details" (string/join "\n" (diff/details d)) "report" (diff/report d)} (api/summarize d)))
  (is (= (diff/patch before d) (api/patch before d))))

(deftest one-row-is-singular
  (let [one (fn [v] {"manifest.json" (string/replace manifest "\"Accounts\"" "\"Rates\"")
                     "Rates.csv" (str ",\ntext,number\n,\ncurve,rate\nSOFR," v "\n")})
        text (string/join "\n" (diff/details (diff/diff (one 500) (one 501))))]
    (is (string/includes? text "1 row before, 1 after."))))

