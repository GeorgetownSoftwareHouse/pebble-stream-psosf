;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.field
  "Field escaping. No field in a PSOSF worksheet or test file may begin with a
   character a spreadsheet application would evaluate (a trigger character),
   so any valid file is safe to open directly.

   Content is one of:
     {:kind :formula :text \"=A1+3\"}   written psosf:=A1+3
     {:kind :text    :text \"...\"}     a value, header, annotation or style

   Writing: text beginning with a trigger character, an apostrophe or psosf:
   gets a leading apostrophe; a formula gets the psosf: prefix. A plain number
   such as -400 is written as is.

   Every field is also checked for characters and length:
     - no control characters other than tab, line feed and carriage return,
       so raw binary cannot sit in a field;
     - no more than 32,767 characters, Excel's limit for a cell;
     - no Unicode direction controls, which can make text display differently
       from what it is, except in data values, where right-to-left text
       legitimately uses them."
  (:require [clojure.string :as string]
            [psosf.text :as text]))

(def prefix "psosf:")

(def trigger-chars #{\= \+ \- \@ \tab \return})

(def ^:private plain-number #"-?[0-9]+(\.[0-9]+)?")

(defn plain-number? [s] (boolean (re-matches plain-number s)))

(defn- needs-apostrophe? [s]
  (and (seq s)
       (or (and (contains? trigger-chars (first s)) (not (plain-number? s)))
           (= \' (first s))
           (string/starts-with? s prefix))))

(defn write-text
  "Escapes text for any field."
  [s]
  (if (needs-apostrophe? s) (str "'" s) s))

(defn write-content
  "Escapes cell content: a formula or text."
  [{:keys [kind text]}]
  (case kind
    :formula (do (when-not (string/starts-with? text "=")
                   (throw (ex-info "A formula must begin with =" {:text text})))
                 (str prefix text))
    :text    (write-text text)))

(def max-field-length
  "Excel's limit on the characters in a cell, counted as UTF-16 code units."
  32767)

(def ^:private control-re
  ;; C0 controls except tab, LF and CR; DEL; C1 controls
  #"[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F-\u009F]")

(def ^:private bidi-re
  ;; Arabic letter mark, LRM, RLM, embeddings and overrides, isolates
  #"[\u061C\u200E\u200F\u202A-\u202E\u2066-\u2069]")

(defn- code-point-hex [s re]
  (let [c (re-find re s)
        n (text/code-unit c 0)
        h (text/hex n)]
    (str "U+" (apply str (repeat (- 4 (count h)) "0")) h)))

(defn character-error
  "An error for a field's characters or length, or nil. data? true for a data
   value (not a formula), where direction controls are allowed."
  [field data?]
  (cond
    (> (count field) max-field-length)
    {:error :field-too-long
     :message (str "A field may hold at most " max-field-length " characters, Excel's cell limit; this one holds " (count field) ".")}
    (re-find control-re field)
    {:error :control-character
     :message (str "A field may not contain the control character " (code-point-hex field control-re) ".")
     :fix "Remove it. Binary content must not be stored in a field."}
    (and (not data?) (re-find bidi-re field))
    {:error :bidi-control
     :message (str "Headers, annotations and formulas may not contain the direction control " (code-point-hex field bidi-re)
                   ", which can make text display differently from what it is.")
     :fix "Remove it."}))

(def ^:private scripts
  ;; Explicit Unicode ranges rather than each regex engine's script classes,
  ;; which .NET does not support: the same ranges on every platform.
  {"Latin"    #"[A-Za-z\u00C0-\u00D6\u00D8-\u00F6\u00F8-\u024F\u1E00-\u1EFF]"
   "Cyrillic" #"[\u0400-\u052F\u1C80-\u1C8F\u2DE0-\u2DFF\uA640-\uA69F]"
   "Greek"    #"[\u0370-\u03FF\u1F00-\u1FFF]"})

(defn mixed-scripts
  "The scripts a name mixes from Latin, Cyrillic and Greek, when it mixes two
   or more: such a name can impersonate another (a Cyrillic а in place of a
   Latin a). nil otherwise."
  [s]
  (let [found (text/sort-strings (for [[script re] scripts :when (re-find re s)] script))]
    (when (> (count found) 1) found)))

(defn- read-escaped [field cell? legacy?]
  (cond
    ;; Version 1.0: a cell beginning with = is a formula, and only text
    ;; beginning with = or ' was escaped with an apostrophe.
    legacy?
    (cond (and cell? (string/starts-with? field "=")) {:kind :formula :text field}
          (string/starts-with? field "'")              {:kind :text :text (subs field 1)}
          :else                                        {:kind :text :text field})

    (string/starts-with? field prefix)
    (let [rest* (subs field (count prefix))]
      (cond
        (not cell?)
        {:error :formula-outside-cells
         :message "A psosf: formula may appear only in a cell (line 5 onward)."
         :fix (str "Write it as text with a leading apostrophe: '" field)}
        (not (string/starts-with? rest* "="))
        {:error :bad-formula-prefix
         :message "After psosf: a formula must begin with =."
         :fix (str "Write psosf:=" rest*)}
        :else {:kind :formula :text rest*}))

    (string/starts-with? field "'")
    {:kind :text :text (subs field 1)}

    (and (seq field) (contains? trigger-chars (first field)) (not (plain-number? field)))
    (let [c (first field)
          shown (case c \tab "a tab" \return "a carriage return" (str "\"" c "\""))]
      {:error :unescaped-trigger
       :message (str "A field may not begin with " shown ".")
       :fix (if cell?
              (str "Write psosf:" (if (= c \=) "" "=") field " if it is a formula, or '" field " if it is text.")
              (str "Write '" field "."))})

    :else {:kind :text :text field}))

(defn read-field
  "Reads one field. Options: :cell? true when the field is a cell (line 5
   onward), the only place a formula may appear; :legacy? true for a
   version 1.0 archive; :data? true for a data value (a cell, or a test
   file's value), where direction controls are allowed. Returns content, or
   {:error code :message ... :fix ...}."
  [field {:keys [cell? legacy? data?]}]
  (let [formula? (or (string/starts-with? field prefix)
                     (and legacy? cell? (string/starts-with? field "=")))]
    (or (character-error field (and data? (not formula?)))
        (read-escaped field cell? legacy?))))

