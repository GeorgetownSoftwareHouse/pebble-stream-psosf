;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns pebblestream.directives.notation-cli
  "Command-line conversion between textual PebbleScript and JSON Notation.

     bb notation to-json annotation.txt        text -> JSON Notation (an array)
     bb notation to-text directive.json        JSON Notation -> canonical text
     bb notation to-json - < annotation.txt    - (or no file) reads stdin
     bb notation schema                        print the JSON Schema
     clojure -M -m pebblestream.directives.notation-cli to-json annotation.txt

   to-json prints the notation as canonical JSON on stdout, and any warnings
   on stderr as LINE: CODE: MESSAGE. to-text prints the text. With --json,
   both print the converter's whole result object instead ({ok, notation,
   warnings} or {ok, text}), errors included, for scripts and agents.

   Exits 0 on success, 1 when the input can't be converted (the errors go to
   stderr, or to stdout with --json), 2 on a usage error."
  (:require [clojure.string :as string]
            [pebblestream.directives.notation :as n]
            [psosf.json :as json]))

(defn- usage []
  (binding [*out* *err*]
    (println "Usage: notation to-json [FILE|-] [--json]")
    (println "       notation to-text [FILE|-] [--json]")
    (println "       notation schema"))
  2)

(defn- read-input [path]
  (if (or (nil? path) (= "-" path)) (slurp *in*) (slurp path)))

(defn- fail [errors]
  (binding [*out* *err*]
    (doseq [{:strs [line item message]} errors]
      (println (str (cond line (str "line " line ": ") item (str "item " item ": ") :else "") message))))
  1)

(defn run
  "Runs one command. Returns the exit code."
  [args]
  (let [json? (some #{"--json"} args)
        [command path & more] (remove #{"--json"} args)]
    (cond
      (or (seq more) (not (#{"to-json" "to-text" "schema"} command))) (usage)

      (= "schema" command)
      (do (print (json/write-canonical (n/json-schema))) (flush) 0)

      :else
      (let [input (try (read-input path)
                       (catch Exception e {::error (ex-message e)}))
            result (cond
                     (::error input) {"ok" false "errors" [{"message" (str "Can't read " path ": " (::error input))}]}
                     (= "to-json" command) (n/text->notation input)
                     :else (let [v (try (json/read-str input)
                                        (catch Exception e {::error (ex-message e)}))]
                             (if (and (map? v) (::error v))
                               {"ok" false "errors" [{"message" (str "Not JSON: " (::error v))}]}
                               (n/notation->text v))))]
        (cond
          json? (do (print (json/write-canonical result)) (flush) (if (get result "ok") 0 1))
          (not (get result "ok")) (fail (get result "errors"))
          (= "to-json" command)
          (do (print (json/write-canonical (get result "notation")))
              (flush)
              (binding [*out* *err*]
                (doseq [{:strs [line code message]} (get result "warnings")]
                  (println (str "line " line ": " code ": " message))))
              0)
          :else (do (println (get result "text")) (flush) 0))))))

(defn -main [& args]
  (System/exit (run args)))
