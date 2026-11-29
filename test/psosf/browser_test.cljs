;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.browser-test
  "Runs in a browser: the classification and signature conformance cases,
   the shared signing message, and signing with a non-extractable WebCrypto
   key. run(baseUrl) returns a promise of {passed, results, failures}."
  (:require [psosf.conformance :as conformance]
            [psosf.js :as psjs]
            [psosf.sign :as sign]
            [psosf.signature-conformance :as sc]))

(defn- fetch-json [base path]
  (-> (js/fetch (str base "/" path)) (.then #(.json %)) (.then js->clj)))

(defn- fetch-bytes [base path]
  (-> (js/fetch (str base "/" path)) (.then #(.arrayBuffer %)) (.then #(js/Uint8Array. %))))

(defn- outcome [name problems] {:name name :ok (empty? problems) :problems (vec problems)})

(defn- classification-cases [base]
  (.then (fetch-json base "conformance/cases.json")
         (fn [{:strs [cases]}]
           (js/Promise.all
            (clj->js
             (for [n cases]
               (.then (fetch-json base (str "conformance/cases/" n "/case.json"))
                      (fn [{:strs [input options expect] :as c}]
                        (if-let [zip (get input "zip")]
                          (.then (fetch-bytes base (str "conformance/cases/" n "/" zip))
                                 #(outcome (str "classify " n)
                                           (conformance/mismatches expect (js->clj (psjs/classify-zip % (clj->js options))))))
                          (outcome (str "classify " n)
                                   (conformance/mismatches expect (js->clj (psjs/classify (clj->js (get input "entries"))
                                                                                          (clj->js options))))))))))))))

(defn- signature-cases [base]
  (.then (fetch-json base "conformance/signatures.json")
         (fn [{:strs [cases]}]
           (js/Promise.all
            (clj->js
             (for [n cases]
               (.then (fetch-json base (str "conformance/signatures/" n "/case.json"))
                      (fn [c]
                        (.then (sign/verify-entries (get-in c ["input" "entries"]) (sc/options c))
                               #(outcome (str "verify " n) (sc/mismatches (get c "expect") %)))))))))))

(defn- signing-message-case [base]
  (.then (fetch-json base "conformance/signatures/signing-message.json")
         (fn [{:strs [entries details message]}]
           (.then (sign/signing-message entries {:key-id (get details "key-id") :role (get details "role")
                                                 :signer (get details "signer") :signed-at (get details "signed-at")})
                  #(outcome "signing message matches the JVM" (when (not= message %) ["The signing message differs."]))))))

(defn- webcrypto-round-trip []
  (let [entries {"manifest.json" "{\n  \"format\": \"psosf\",\n  \"format-version\": \"1.1\",\n  \"name\": \"Ledger\",\n  \"sheets\": [\n    \"Accounts\"\n  ]\n}\n"
                 "Accounts.csv" ",\ntext,number\n,\nid,amount\n1,435\n"}
        kid "acme/users/a.mensah@acme.example/2026-11"]
    (-> (.generateKey (.-subtle js/crypto) #js {:name "Ed25519"} false #js ["sign" "verify"])
        (.then (fn [^js kp]
                 (.then (sign/raw-public-key (.-publicKey kp))
                        (fn [pk]
                          (.then (sign/sign-entries entries {:private-key (.-privateKey kp) :key-id kid :role "author"
                                                             :signer {"kind" "human" "id" "a.mensah@acme.example"}
                                                             :signed-at "2026-11-29T10:00:00Z"})
                                 (fn [signed]
                                   (sign/verify-entries signed {:resolve-key {kid {"key-id" kid "public-key" pk
                                                                                   "owner" {"kind" "human" "id" "a.mensah@acme.example"}}}})))))))
        (.then #(outcome "sign and verify with a non-extractable WebCrypto key"
                         (when (not= :verified (:status %)) [(str "status " (:status %))])))
        (.catch #(outcome "sign and verify with a non-extractable WebCrypto key" [(str "WebCrypto: " %)])))))

(defn run
  "run(baseUrl) -> Promise<{passed, results, failures}>"
  [base]
  (-> (js/Promise.all #js [(classification-cases base) (signature-cases base)
                           (signing-message-case base) (webcrypto-round-trip)])
      (.then (fn [groups]
               (let [results (vec (mapcat #(if (sequential? %) % [%]) (js->clj groups :keywordize-keys true)))
                     results (mapv #(if (map? %) % (js->clj % :keywordize-keys true)) results)
                     failures (filterv (complement :ok) results)]
                 (clj->js {:passed (empty? failures) :count (count results) :failures failures}))))))
