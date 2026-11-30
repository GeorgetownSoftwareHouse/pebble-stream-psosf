;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.diff-cli
  "Diffs and patches PSOSF archives from the command line.

     bb diff BEFORE.psosf AFTER.psosf             the details: what changed, to what, and where
     bb diff BEFORE.psosf AFTER.psosf --summary   a one-paragraph summary
     bb diff BEFORE.psosf AFTER.psosf --compact   one line per change
     bb diff BEFORE.psosf AFTER.psosf --json      the diff itself, as JSON
     bb summarize CHANGES.json                    the details for a saved diff
     bb patch BEFORE.psosf CHANGES.json OUT.psosf apply a saved diff

   diff exits 0 when the archives are identical, 1 when they differ, and 2
   when either can't be read or on a usage error, as diff(1) does. patch
   exits 0 when the diff applied and 1 when it doesn't apply."
  (:require [clojure.string :as string]
            [psosf.api :as api]
            [psosf.archive :as archive]
            [psosf.json :as json]))

(defn- usage [line]
  (binding [*out* *err*] (println (str "Usage: " line)))
  2)

(defn run [args]
  (let [flags (set (filter #(string/starts-with? % "--") args))
        [from to] (remove #(string/starts-with? % "--") args)]
    (if (or (nil? from) (nil? to) (seq (remove #{"--summary" "--compact" "--json"} flags)))
      (usage "diff BEFORE.psosf AFTER.psosf [--summary | --compact | --json]")
      (let [d (json/read-str (api/diff-files-json (json/write-compact {"from" from "to" to})))
            {:strs [summary details report]} (api/summarize d)]
        (cond
          (flags "--json")    (print (json/write-canonical d))
          (flags "--summary") (println summary)
          (flags "--compact") (println (string/join "\n" report))
          :else               (println details))
        (flush)
        (cond (false? (get d "comparable")) 2
              (get d "identical") 0
              :else 1)))))

(defn summarize [[path & more]]
  (if (or (nil? path) (seq more))
    (usage "summarize CHANGES.json")
    (let [{:strs [details]} (api/summarize (json/read-str (slurp path)))]
      (println details)
      0)))

(defn patch [[before changes out & more]]
  (if (or (nil? out) (seq more))
    (usage "patch BEFORE.psosf CHANGES.json OUT.psosf")
    (let [{:keys [entries errors]} (archive/read-zip before)]
      (if (seq errors)
        (do (binding [*out* *err*] (println (str before " can't be read as PSOSF."))) 1)
        (try
          (archive/write-zip out (api/patch entries (json/read-str (slurp changes))))
          (println (str "Wrote " out))
          0
          (catch clojure.lang.ExceptionInfo e
            (binding [*out* *err*] (println (ex-message e)))
            1))))))
