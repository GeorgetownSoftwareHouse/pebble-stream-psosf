;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.signature-conformance-js
  "Signatures in JavaScript: the JVM-signed conformance cases verify the same
   way, and archives signed with WebCrypto verify."
  (:require ["fs" :as fs]
            ["path" :as path]
            [cljs.test :refer [deftest is testing async]]
            [psosf.js :as psjs]
            [psosf.sign :as sign]
            [psosf.signature-conformance :as sc]))

(defn- read-json [& parts]
  (js->clj (js/JSON.parse (fs/readFileSync (apply path/join parts) "utf8"))))

(deftest jvm-signed-cases-verify-in-javascript
  (async done
    (let [names (get (read-json "conformance" "signatures.json") "cases")]
      (-> (js/Promise.all
           (clj->js (for [n names
                          :let [c (read-json "conformance" "signatures" n "case.json")]]
                      (.then (sign/verify-entries (get-in c ["input" "entries"]) (sc/options c))
                             (fn [r] (is (empty? (sc/mismatches (get c "expect") r)) n))))))
          (.then (fn [_] (done)))
          (.catch (fn [e] (is false (str e)) (done)))))))

(def entries
  {"manifest.json" "{\n  \"format\": \"psosf\",\n  \"format-version\": \"1.1\",\n  \"name\": \"Ledger\",\n  \"sheets\": [\n    \"Accounts\"\n  ]\n}\n"
   "Accounts.csv" ",\ntext,number\n,\nid,amount\n1,435\n"})

(deftest sign-and-verify-with-webcrypto
  (async done
    (-> (.generateKey (.-subtle js/crypto) #js {:name "Ed25519"} false #js ["sign" "verify"])
        (.then (fn [kp]
                 (-> (psjs/export-public-key (.-publicKey kp))
                     (.then (fn [raw]
                              (let [kid "acme/users/a.mensah@acme.example/2026-11"
                                    keys #js [#js {"key-id" kid "public-key" raw "custody" "device"
                                                   "owner" #js {"kind" "human" "id" "a.mensah@acme.example"}}]]
                                (is (false? (.-extractable (.-privateKey kp))) "the private key cannot be read out")
                                (-> (psjs/sign (clj->js entries)
                                               #js {:privateKey (.-privateKey kp) :keyId kid :role "author"
                                                    :signer #js {:kind "human" :id "a.mensah@acme.example"}
                                                    :signedAt "2026-11-29T10:00:00Z"})
                                    (.then (fn [signed]
                                             (fs/writeFileSync "/tmp/js-signed.json"
                                                               (js/JSON.stringify #js {:entries signed :keys keys}))
                                             (-> (psjs/verify signed keys)
                                                 (.then (fn [r]
                                                          (is (= "verified" (.-status r)))
                                                          (is (= "device" (.-custody (aget (.-signatures r) 0))))
                                                          (aset signed "Accounts.csv" ",\ntext,number\n,\nid,amount\n1,436\n")
                                                          (psjs/verify signed keys)))
                                                 (.then (fn [r]
                                                          (is (= "failed" (.-status r)))
                                                          (is (= ["Accounts.csv"] (js->clj (.. r -digests -changed))))))))))))))))
        (.then (fn [_] (done)))
        (.catch (fn [e] (is false (str e)) (done))))))

(defn- b64 [buf] (js/btoa (apply str (map char (array-seq (js/Uint8Array. buf))))))

(deftest two-step-signing-in-javascript
  (async done
    (let [{:strs [entries details message]} (read-json "conformance" "signatures" "signing-message.json")
          es    (clj->js entries)
          opts  (clj->js {"keyId" (get details "key-id") "role" (get details "role")
                          "signer" (get details "signer") "signedAt" (get details "signed-at")})
          state (atom {})]
      (-> (psjs/signing-message es opts)
          (.then (fn [m]
                   (is (= message m) "the same signing message as the JVM, byte for byte")
                   (swap! state assoc :message m)
                   (.generateKey (.-subtle js/crypto) #js {:name "Ed25519"} false #js ["sign" "verify"])))
          (.then (fn [kp]
                   (swap! state assoc :keys kp)
                   (psjs/export-public-key (.-publicKey kp))))
          (.then (fn [pk]
                   (swap! state assoc :public-key pk)
                   ;; step two: the caller signs the message with its own key
                   (.sign (.-subtle js/crypto) #js {:name "Ed25519"} (.-privateKey (:keys @state))
                          (.encode (js/TextEncoder.) (:message @state)))))
          (.then (fn [sig]
                   (swap! state assoc :signature (b64 sig))
                   (psjs/attach-signature es opts (:signature @state))))
          (.then (fn [two]
                   (swap! state assoc :two (js->clj two))
                   (psjs/sign es (js/Object.assign #js {} opts #js {:privateKey (.-privateKey (:keys @state))}))))
          (.then (fn [one]
                   (is (= (js->clj one) (:two @state)) "two steps produce exactly what one step produces")
                   (psjs/attach-signature es (js/Object.assign #js {} opts #js {:publicKey (:public-key @state) :role "approver"})
                                          (:signature @state))))
          (.then (fn [_] (is false "a wrong signature should be refused") (done))
                 (fn [e] (is (re-find #"does not verify" (ex-message e))) (done)))
          (.catch (fn [e] (is false (str e)) (done)))))))
