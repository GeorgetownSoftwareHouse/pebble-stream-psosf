;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.verify-cli
  "Verifies a signed PSOSF archive from the command line.

     bb verify ledger.psosf --keys keys.json [--received-at 2026-11-30T00:00:00Z]

   keys.json holds the signers' key records, for example as returned by the
   Zen service: {\"keys\": [{\"key-id\": ..., \"public-key\": ..., ...}]}.
   Prints the result as JSON and exits 0 when the archive is verified, 1 when
   it is unsigned or fails verification, and 2 on a usage error."
  (:require [psosf.archive :as archive]
            [psosf.json :as json]
            [psosf.sign :as sign]))

(defn- option [opts flag] (second (drop-while #(not= flag %) opts)))

(defn- ->json [x]
  (cond (keyword? x) (name x)
        (map? x) (into {} (for [[k v] x :when (some? v)] [(if (keyword? k) (name k) k) (->json v)]))
        (sequential? x) (mapv ->json x)
        :else x))

(defn run [[path & opts]]
  (let [keys-file (option opts "--keys")]
    (if (or (nil? path) (nil? keys-file))
      (do (binding [*out* *err*]
            (println "Usage: verify FILE.psosf --keys KEYS.json [--received-at ISO-TIME]"))
          2)
      (let [records (get (json/read-str (slurp keys-file)) "keys")
            by-id   (into {} (map (juxt #(get % "key-id") identity)) records)
            {:keys [entries errors]} (archive/read-zip path)
            result  (if (seq errors)
                      {:status :failed :errors errors :signatures []}
                      (sign/verify-entries entries {:resolve-key by-id
                                                    :received-at (option opts "--received-at")}))]
        (print (json/write-canonical (->json result)))
        (flush)
        (if (= :verified (:status result)) 0 1)))))

(defn -main [& args] (System/exit (run args)))
