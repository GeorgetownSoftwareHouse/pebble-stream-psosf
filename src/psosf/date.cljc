;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.date
  "Dates in PSOSF, and the Excel serial numbers they become.

   A PSOSF date field is YYYY-MM-DD, or YYYY-MM-DDTHH:MM:SS with up to nine
   digits of fractional seconds. Its canonical form leaves the time out at
   exactly midnight and never ends a fraction with 0.

   An Excel serial counts days, with the time of day as the fraction: in the
   1900 date system 1 is 1900-01-01 (and 60 is 1900-02-29, a day that never
   existed, which Excel keeps for compatibility with Lotus 1-2-3); in the 1904
   date system 0 is 1904-01-01.

   PSOSF to Excel (field->serial) is exact: the serial is the double nearest
   the field's value. Excel to PSOSF (serial->field) takes its lead from the
   spreadsheet: the time is written unless the value is exactly midnight, and
   seconds are rounded (halves up) to as many decimals as the cell's number
   format shows, or as the caller asks for with fraction-digits, whichever is
   more. The default is whole seconds. Of those decimals it writes the fewest
   that still read back as the same serial, so nothing the spreadsheet holds at
   that precision is invented or dropped.

   The arithmetic is done in integers, the same on every platform, so every
   implementation produces the same serials and the same text."
  (:require [clojure.string :as string]))

;; ========================================================
;; Exact integers, on every platform
;; ========================================================

#?(:cljs
   ;; JavaScript's BigInt, through cljs.core's arithmetic, which compiles to
   ;; the plain operators (+, -, *, and / truncating) that BigInt supports
   (do
     (defn- big [x] (js/BigInt x))
     (defn- b+ [a b] (+ a b))
     (defn- b- [a b] (- a b))
     (defn- b* [a b] (* a b))
     (defn- bquot [a b] (/ a b))
     (defn- brem [a b] (- a (* (/ a b) b)))
     (defn- b< [a b] (< a b))
     (defn- b= [a b] (== a b))
     (defn- ->double [a] (js/Number a)))
   :default
   (do
     (defn- big [x] (bigint x))
     (defn- b+ [a b] (+' a b))
     (defn- b- [a b] (-' a b))
     (defn- b* [a b] (*' a b))
     (defn- bquot [a b] (quot a b))
     (defn- brem [a b] (rem a b))
     (defn- b< [a b] (< a b))
     (defn- b= [a b] (== a b))
     (defn- ->double [a] (double a))))

(defn- big-pow [base n]
  (loop [r (big 1) n n] (if (pos? n) (recur (b* r (big base)) (dec n)) r)))

(defn- pow2
  "2^n as a double, exactly, for the exponents dates need."
  [n]
  (loop [r 1.0 n n]
    (cond (pos? n) (recur (* r 2.0) (dec n))
          (neg? n) (recur (/ r 2.0) (inc n))
          :else r)))

(defn- round-half-even
  "num / den, positive, rounded to the nearest integer, ties to even: how a
   value is rounded to a double."
  [num den]
  (let [q (bquot num den) r2 (b* (brem num den) (big 2))]
    (cond (b< r2 den) q
          (b< den r2) (b+ q (big 1))
          (b= (brem q (big 2)) (big 0)) q
          :else (b+ q (big 1)))))

(defn- round-half-up
  "num / den, non-negative, rounded to the nearest integer, halves up: how a
   time is rounded to the precision written."
  [num den]
  (bquot (b+ (b* num (big 2)) den) (b* den (big 2))))

(defn- rational->double
  "a / d, both positive big integers, as the nearest double."
  [a d]
  (let [;; e with 2^e <= a/d < 2^(e+1): estimate, then settle exactly
        below? (fn [e] (if (neg? e) (b< (b* a (big-pow 2 (- e))) d) (b< a (b* d (big-pow 2 e)))))
        e0 (loop [q (/ (->double a) (->double d)) e 0]
             (cond (>= q 2.0) (recur (/ q 2.0) (inc e))
                   (< q 1.0) (recur (* q 2.0) (dec e))
                   :else e))
        e (loop [e e0]
            (cond (below? e) (recur (dec e))
                  (not (below? (inc e))) (recur (inc e))
                  :else e))
        s (- 52 e)
        m (if (neg? s)
            (round-half-even a (b* d (big-pow 2 (- s))))
            (round-half-even (b* a (big-pow 2 s)) d))]
    ;; m < 2^54 and a power of two scales it exactly
    (* (->double m) (pow2 (- s)))))

(defn- floor* [x] #?(:cljr (Math/Floor (double x)) :default (Math/floor x)))

(defn- exact
  "A finite, non-negative double as [m s] with value m / 2^s exactly."
  [v]
  (loop [x v s 0]
    (if (== x (floor* x)) [(big x) s] (recur (* x 2.0) (inc s)))))

;; ========================================================
;; The calendar
;; ========================================================

(defn- days-from-civil
  "Days from 1970-01-01 to a proleptic Gregorian date (Hinnant's algorithm)."
  [y m d]
  (let [y (if (<= m 2) (dec y) y)
        era (quot (if (>= y 0) y (- y 399)) 400)
        yoe (- y (* era 400))
        doy (+ (quot (+ (* 153 (+ m (if (> m 2) -3 9))) 2) 5) (dec d))
        doe (+ (* yoe 365) (quot yoe 4) (- (quot yoe 100)) doy)]
    (+ (* era 146097) doe -719468)))

(defn- civil-from-days [z]
  (let [z (+ z 719468)
        era (quot (if (>= z 0) z (- z 146096)) 146097)
        doe (- z (* era 146097))
        yoe (quot (+ (- doe (quot doe 1460)) (quot doe 36524) (- (quot doe 146096))) 365)
        doy (- doe (+ (* 365 yoe) (quot yoe 4) (- (quot yoe 100))))
        mp (quot (+ (* 5 doy) 2) 153)
        d (inc (- doy (quot (+ (* 153 mp) 2) 5)))
        m (if (< mp 10) (+ mp 3) (- mp 9))]
    [(+ yoe (* era 400) (if (<= m 2) 1 0)) m d]))

(defn- leap? [y] (and (zero? (mod y 4)) (or (pos? (mod y 100)) (zero? (mod y 400)))))

(defn- days-in-month [y m]
  (cond (== m 2) (if (leap? y) 29 28)
        (contains? #{4 6 9 11} m) 30
        :else 31))

(def ^:private epoch-1900 (days-from-civil 1899 12 30))
(def ^:private march-1900 (days-from-civil 1900 3 1))
(def ^:private start-1900 (days-from-civil 1900 1 1))
(def ^:private epoch-1904 (days-from-civil 1904 1 1))
(def ^:private last-day (days-from-civil 9999 12 31))

(defn- day-serial
  "The serial of a day (days from 1970), or nil outside the date system."
  [day system]
  (if (== system 1900)
    (cond (or (< day start-1900) (> day last-day)) nil
          (< day march-1900) (- day epoch-1900 1)   ; before Excel's 1900-02-29
          :else (- day epoch-1900))
    (when (<= epoch-1904 day last-day) (- day epoch-1904))))

(defn- serial-day
  "The day (days from 1970) of a whole serial, or an error code."
  [n system]
  (let [day (if (== system 1900)
              (cond (< n 1) :time-only
                    (== n 60) :fictitious-date
                    (< n 60) (+ n epoch-1900 1)
                    :else (+ n epoch-1900))
              (if (neg? n) :not-a-date (+ n epoch-1904)))]
    (if (and (number? day) (> day last-day)) :outside-excel day)))

;; ========================================================
;; Fields
;; ========================================================

(defn- digits->long [s]
  #?(:clj (Long/parseLong s)
     :cljr (Int64/Parse s System.Globalization.CultureInfo/InvariantCulture)
     :cljs (js/parseInt s 10)))

(defn parse-field
  "A date field as {:year :month :day :time? :second (of the day) :fraction
   (an integer) :digits (of the fraction)}, or nil when it isn't a valid date."
  [s]
  (when (string? s)
    ;; [0-9], not \\d, which on .NET also matches other scripts' digits
    (when-let [[_ y mo d h mi sec frac]
               (re-matches #"([0-9]{4})-([0-9]{2})-([0-9]{2})(?:T([0-9]{2}):([0-9]{2}):([0-9]{2})(?:\.([0-9]{1,9}))?)?" s)]
      (let [y (digits->long y) mo (digits->long mo) d (digits->long d)
            time? (boolean (seq h))
            [h mi sec] (if time? (map digits->long [h mi sec]) [0 0 0])
            frac (if (seq frac) frac "")]
        (when (and (<= 1 mo 12) (<= 1 d (days-in-month y mo)) (<= h 23) (<= mi 59) (<= sec 59))
          {:year y :month mo :day d :time? time?
           :second (+ (* 3600 h) (* 60 mi) sec)
           :fraction (if (seq frac) (digits->long frac) 0)
           :digits (count frac)})))))

(defn- pad [n width]
  (let [s (str n)] (str (apply str (repeat (- width (count s)) "0")) s)))

(defn- write-field
  "A date field from a day (days from 1970), a second of the day, and a
   fraction of that second as an integer of the given number of digits. The
   time is left out at midnight, and the fraction's trailing zeros dropped."
  [day second fraction digits]
  (let [[y m d] (civil-from-days day)
        date (str (pad y 4) "-" (pad m 2) "-" (pad d 2))]
    (if (and (zero? second) (zero? fraction))
      date
      (let [f (string/replace (pad fraction digits) #"0+$" "")]
        (str date "T" (pad (quot second 3600) 2) ":" (pad (quot (mod second 3600) 60) 2) ":" (pad (mod second 60) 2)
             (when (seq f) (str "." f)))))))

(defn canonical
  "The canonical form of a date field, or nil when it isn't a valid date."
  [s]
  (when-let [{:keys [year month day second fraction digits]} (parse-field s)]
    (write-field (days-from-civil year month day) second fraction digits)))

(defn fraction-digits
  "How many digits of fractional seconds a date field's canonical form has: 0
   for a date, or a time in whole seconds. Nil when it isn't a valid date."
  [s]
  (when-let [c (canonical s)]
    (if-let [[_ f] (re-find #"\.([0-9]+)$" c)] (count f) 0)))

(defn number-format
  "The Excel number format that shows a date field as written: yyyy-mm-dd, or
   yyyy-mm-dd hh:mm:ss with as many decimals as the field has, up to the three
   Excel can show."
  [s]
  (let [k (or (fraction-digits s) 0)]
    (if (and (zero? k) (not (string/includes? (or (canonical s) "") "T")))
      "yyyy-mm-dd"
      (str "yyyy-mm-dd hh:mm:ss" (when (pos? k) (str "." (apply str (repeat (min k 3) "0"))))))))

(defn format-digits
  "How many decimals of seconds an Excel number format shows: the zeros after
   its seconds code, as in hh:mm:ss.000 or [ss].00. 0 when it shows none, or
   no seconds at all. Only the first section (positive numbers) counts."
  [fmt]
  (if-not (string? fmt)
    0
    (let [f (-> fmt
                (string/replace #"\"[^\"]*\"" "")        ; quoted text
                (string/replace #"\\." "")                ; escaped characters
                (string/replace #"[_*]." "")              ; spacing and fill
                (string/replace #"\[([hHmMsS]+)\]" "$1")  ; elapsed time keeps its code
                (string/replace #"\[[^\]]*\]" ""))        ; colours, conditions, locales
          section (first (string/split f #";"))]
      (if-let [[_ zeros] (re-find #"[sS]\.(0+)" section)] (count zeros) 0))))

(def ^:private messages
  {:not-a-date "is not a date: write YYYY-MM-DD, or YYYY-MM-DDTHH:MM:SS with up to nine decimals of seconds, for a day that exists."
   :outside-excel "is outside the dates Excel can hold (1900-01-01 to 9999-12-31 in the 1900 date system, from 1904-01-01 in the 1904 date system); it stays text."
   :fictitious-date "is 1900-02-29 in the 1900 date system, a day that never existed; Excel keeps it only for compatibility with Lotus 1-2-3."
   :time-only "is a time without a date (a serial below 1)."
   :bad-option "has an option out of range: date-system is 1900 or 1904, and fraction-digits 0 to 9."})

(defn- failure [code what] {:error code :message (str what " " (messages code))})

(defn- serial-of
  "The serial of day-serial n plus units / 10^digits seconds, as the nearest double."
  [n units digits]
  (if (b= units (big 0))
    (double n)
    (let [den (b* (big 86400) (big-pow 10 digits))]
      (rational->double (b+ (b* (big n) den) units) den))))

(defn field->serial
  "A date field as an Excel serial: {:serial double, :number-format, :fraction-digits},
   or {:error code :message}. The serial is the double nearest the field's exact
   value. Options: :date-system, 1900 (the default) or 1904."
  ([s] (field->serial s {}))
  ([s {:keys [date-system] :or {date-system 1900}}]
   (let [p (parse-field s)]
     (cond
       (not (#{1900 1904} date-system)) (failure :bad-option "The request")
       (nil? p) (failure :not-a-date (pr-str s))
       :else
       (let [{:keys [year month day second fraction digits]} p
             n (day-serial (days-from-civil year month day) date-system)
             serial (when n (serial-of n (b+ (b* (big second) (big-pow 10 digits)) (big fraction)) digits))]
         ;; a time a hair before 10000-01-01 can round up to it
         (if (or (nil? n) (>= serial (inc (day-serial last-day date-system))))
           (failure :outside-excel (pr-str s))
           {:serial serial
            :number-format (number-format s)
            :fraction-digits (fraction-digits s)}))))))

(defn serial->field
  "An Excel serial as a date field: {:field text, :rounded? bool}, or {:error
   code :message}. :rounded? says the field doesn't read back as exactly the
   same serial: something finer than the precision written was rounded away.

   Options:
     :date-system      1900 (the default) or 1904, the workbook's
     :number-format    the cell's Excel number format; its decimals of seconds
                       raise the precision
     :fraction-digits  the decimals of seconds to keep at least, 0 to 9; 0, the
                       default, rounds to the second"
  ([v] (serial->field v {}))
  ([v {:keys [date-system number-format fraction-digits] :or {date-system 1900 fraction-digits 0}}]
   (cond
     (or (not (#{1900 1904} date-system)) (not (integer? fraction-digits)) (not (<= 0 fraction-digits 9)))
     (failure :bad-option "The request")

     (or (not (number? v)) (not (== v v)) (neg? v) (> v 3.0E6))
     (failure :not-a-date (str "The serial " v))

     :else
     (let [cap (min 9 (max fraction-digits (format-digits number-format)))
           [m s] (exact (double v))
           whole (long (floor* (double v)))
           two-s (big-pow 2 s)
           frac (b- m (b* (big whole) two-s))          ; the day's fraction is frac / 2^s
           pick (fn [k]
                  (let [den (b* (big 86400) (big-pow 10 k))
                        units (round-half-up (b* frac den) two-s)]
                    (if (b= units den) [(inc whole) (big 0) k] [whole units k])))
           [n units k] (loop [k 0]
                         (let [[n units :as c] (pick k)]
                           (if (or (= k cap) (== v (serial-of n units k))) c (recur (inc k)))))
           day (serial-day n date-system)]
       (if (keyword? day)
         (failure day (str "The serial " v))
         (let [scale (big-pow 10 k)
               second (long (->double (bquot units scale)))
               fraction (long (->double (brem units scale)))]
           {:field (write-field day second fraction k)
            :rounded? (not (== v (serial-of n units k)))}))))))
