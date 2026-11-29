;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.signature-conformance
  "Comparing a verification result with a signature case's expected result.
   Shared by the JVM and JavaScript runners.")

(defn options
  "A case's options and keys, as psosf.sign/verify-entries takes them."
  [{:strs [keys options]}]
  (let [by-id (into {} (map (juxt #(get % "key-id") identity)) keys)]
    (cond-> {:resolve-key by-id}
      (get options "received-at")      (assoc :received-at (get options "received-at"))
      (get options "approver-custody") (assoc :approver-custody (set (get options "approver-custody"))))))

(defn mismatches [expect result]
  (let [status (name (:status result))
        valid  (mapv :valid (:signatures result))]
    (concat
     (when (not= (get expect "status") status)
       [(str "status: expected " (get expect "status") ", got " status)])
     (when (not= (get expect "valid") valid)
       [(str "valid: expected " (get expect "valid") ", got " valid)])
     (for [k ["changed" "added" "removed"]
           :let [want (get expect k)]
           :when (and want (not= want (get-in result [:digests (keyword k)])))]
       (str k ": expected " want ", got " (get-in result [:digests (keyword k)]))))))
