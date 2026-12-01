;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.text
  "Text operations that must give the same result on every platform.

   The JVM and JavaScript compare strings by UTF-16 code unit, but .NET's
   default string comparison follows the current culture, which orders case
   differently and can ignore hyphens. Everything that sorts or compares
   strings for output (canonical JSON key order, the signature digest list,
   timestamps) goes through compare-strings, so every platform produces the
   same bytes. Numbers are formatted without culture for the same reason.")

(defn compare-strings
  "Compares two strings by UTF-16 code unit, on every platform."
  [a b]
  #?(:cljr (String/CompareOrdinal ^String a ^String b)
     :default (compare a b)))

(defn sort-strings
  "Strings sorted by UTF-16 code unit, on every platform."
  [xs]
  (sort compare-strings xs))

(defn number->string
  "A number as JSON writes it, independent of culture."
  [x]
  #?(:cljr (if (float? x)
             (.ToString (double x) "R" System.Globalization.CultureInfo/InvariantCulture)
             (.ToString x System.Globalization.CultureInfo/InvariantCulture))
     :default (str x)))

(defn hex
  "A non-negative integer in uppercase hexadecimal."
  [n]
  #?(:clj  (.toUpperCase (Long/toHexString (long n)))
     :cljr (.ToString (long n) "X")
     :cljs (.toUpperCase (.toString n 16))))

(defn code-unit
  "The UTF-16 code unit at index i of s, as an integer."
  [s i]
  #?(:cljs (.charCodeAt s i)
     :default (int (nth s i))))

(defn lower-case
  "s in lower case, the same on every platform and in every locale (never
   Turkish dotless i, say)."
  [^String s]
  #?(:clj  (.toLowerCase s java.util.Locale/ROOT)
     :cljr (.ToLowerInvariant s)
     :cljs (.toLowerCase s)))

