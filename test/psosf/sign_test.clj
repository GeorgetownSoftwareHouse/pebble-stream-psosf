;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns psosf.sign-test
  (:require [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [psosf.core :as core]
            [psosf.json :as json]
            [psosf.model :as m]
            [psosf.sign :as sign])
  (:import [java.security KeyPairGenerator]))

(defn- key-pair [] (.generateKeyPair (KeyPairGenerator/getInstance "Ed25519")))

(def author   (key-pair))
(def approver (key-pair))

(defn- record [kp key-id owner & {:keys [revoked-at]}]
  {"key-id" key-id "public-key" (sign/raw-public-key (.getPublic kp))
   "owner" {"kind" "human" "id" owner} "registered-at" "2026-11-01T00:00:00Z" "revoked-at" revoked-at})

(def keys*
  {"acme/users/author@acme.example/2026-11"   (record author "acme/users/author@acme.example/2026-11" "author@acme.example")
   "acme/users/approver@acme.example/2026-11" (record approver "acme/users/approver@acme.example/2026-11" "approver@acme.example")})

(def entries
  (core/write-entries
   (-> (m/archive "Ledger")
       (m/add-sheet (-> (m/sheet "Accounts") (m/add-column {:header "id"}) (m/add-column {:header "amount" :type "number"})
                        (m/add-row ["1" "435"]))))))

(defn- sign-as [entries kp key-id id role]
  (sign/sign-entries entries {:private-key (.getPrivate kp) :key-id key-id :role role
                              :signer {"kind" "human" "id" id} :signed-at "2026-11-29T10:00:00Z"}))

(def signed
  (-> entries
      (sign-as author "acme/users/author@acme.example/2026-11" "author@acme.example" "author")
      (sign-as approver "acme/users/approver@acme.example/2026-11" "approver@acme.example" "approver")))

(defn- verify [e & {:as opts}] (sign/verify-entries e (merge {:resolve-key keys*} opts)))

(deftest digest-list-and-message
  (testing "the digest list follows the specification's layout"
    (is (= "aa  Account Totals.csv\nbb  Accounts.csv\ncc  manifest.json\n"
           (sign/digest-list-text {"manifest.json" "cc" "Accounts.csv" "bb" "Account Totals.csv" "aa"}))))
  (testing "the message binds algorithm, key, role, signer and time to the digests"
    (is (= (str "psosf-signature 1\nalgorithm: ed25519\nkey-id: k1\nrole: author\nsigner-kind: agent\n"
                "signer-id: svc\nsigner-model: m\nsigned-at: 2026-11-29T10:00:00Z\ndigests:\naa  a.csv\n")
           (sign/message {"algorithm" "ed25519" "key-id" "k1" "role" "author"
                          "signer" {"kind" "agent" "id" "svc" "model" "m"} "signed-at" "2026-11-29T10:00:00Z"}
                         {"a.csv" "aa"})))))

(deftest verifying
  (testing "an author and an approver, both valid"
    (let [r (verify signed)]
      (is (= :verified (:status r)))
      (is (= [["author" true] ["approver" true]] (map (juxt :role :valid) (:signatures r))))))
  (testing "an unsigned archive"
    (is (= :unsigned (:status (verify entries)))))
  (testing "signing never changes the other files"
    (is (= entries (dissoc signed "signatures.json")))))

(deftest tampering
  (testing "a changed cell"
    (let [r (verify (update signed "Accounts.csv" string/replace "435" "436"))]
      (is (= :failed (:status r)))
      (is (= ["Accounts.csv"] (get-in r [:digests :changed])))
      (is (every? (complement :valid) (:signatures r)))))
  (testing "an added and a removed file"
    (let [r (verify (-> signed (assoc "Extra.csv" "x\n") (dissoc "Accounts.csv")))]
      (is (= ["Extra.csv"] (get-in r [:digests :added])))
      (is (= ["Accounts.csv"] (get-in r [:digests :removed])))))
  (testing "an author's signature relabelled as an approval"
    (let [doc (json/read-str (get signed "signatures.json"))
          doc (assoc-in doc ["signatures" 0 "role"] "approver")
          r   (verify (assoc signed "signatures.json" (json/write-canonical doc)))]
      (is (= [false true] (map :valid (:signatures r)))))))

(deftest keys-and-revocation
  (testing "an unknown key"
    (let [r (sign/verify-entries signed {:resolve-key (constantly nil)})]
      (is (= :failed (:status r)))
      (is (every? #(string/starts-with? (:reason %) "No public key") (:signatures r)))))
  (testing "a signer who is not the key's owner"
    (let [e (sign-as entries author "acme/users/author@acme.example/2026-11" "someone@else.example" "author")]
      (is (re-find #"not the key's owner" (:reason (first (:signatures (verify e))))))))
  (testing "a revoked key: refused unless the archive was received before the revocation"
    (let [revoked (assoc-in keys* ["acme/users/author@acme.example/2026-11" "revoked-at"] "2026-12-01T00:00:00Z")]
      (is (= :failed (:status (sign/verify-entries signed {:resolve-key revoked}))))
      (is (= :verified (:status (sign/verify-entries signed {:resolve-key revoked :received-at "2026-11-30T00:00:00Z"}))))
      (is (= :failed (:status (sign/verify-entries signed {:resolve-key revoked :received-at "2026-12-02T00:00:00Z"})))))))

(deftest custody
  (let [service-held (assoc-in keys* ["acme/users/approver@acme.example/2026-11" "custody"] "service")]
    (testing "custody is reported with each signature"
      (is (= ["device" "service"] (map :custody (:signatures (sign/verify-entries signed {:resolve-key service-held}))))))
    (testing "a policy can require approvers to hold their own keys"
      (let [r (sign/verify-entries signed {:resolve-key service-held :approver-custody #{"device"}})]
        (is (= :failed (:status r)))
        (is (= [true false] (map :valid (:signatures r))))
        (is (re-find #"custody device" (:reason (second (:signatures r)))))))
    (testing "authors are not held to the approver policy"
      (let [author-service (assoc-in keys* ["acme/users/author@acme.example/2026-11" "custody"] "service")]
        (is (= :verified (:status (sign/verify-entries signed {:resolve-key author-service :approver-custody #{"device"}}))))))))

(defn- seed-of [kp]
  ;; the raw 32-byte seed is the last 32 bytes of the PKCS#8 encoding
  (.encodeToString (java.util.Base64/getEncoder) (byte-array (take-last 32 (.getEncoded (.getPrivate kp))))))

(deftest two-step-signing
  (let [details {:key-id "acme/users/author@acme.example/2026-11" :role "author"
                 :signer {"kind" "human" "id" "author@acme.example"} :signed-at "2026-11-29T10:00:00Z"}
        msg     (sign/signing-message entries details)
        ;; the caller signs the message with its own key infrastructure
        sig     (let [s (doto (java.security.Signature/getInstance "Ed25519")
                          (.initSign (.getPrivate author)) (.update (.getBytes msg "UTF-8")))]
                  (.encodeToString (java.util.Base64/getEncoder) (.sign s)))
        pk      (get-in keys* ["acme/users/author@acme.example/2026-11" "public-key"])]
    (testing "two steps produce exactly what one step produces"
      (is (= (sign/sign-entries entries (assoc details :private-key (.getPrivate author)))
             (sign/attach-signature entries details sig))))
    (testing "with the public key, a wrong signature is refused before it is attached"
      (is (= :verified (:status (verify (sign/attach-signature entries (assoc details :public-key pk) sig)))))
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"does not verify"
                            (sign/attach-signature entries (assoc details :public-key pk :role "approver") sig))))
    (testing "a private key held as a raw seed signs the same way"
      (is (= (sign/sign-entries entries (assoc details :private-key (.getPrivate author)))
             (sign/sign-entries entries (assoc details :private-key (sign/private-key (seed-of author)))))))
    (testing "the signing message matches the shared fixture that every binding must reproduce"
      (let [{:strs [entries details message]} (json/read-str (slurp "conformance/signatures/signing-message.json"))]
        (is (= message (sign/signing-message entries {:key-id (get details "key-id") :role (get details "role")
                                                      :signer (get details "signer") :signed-at (get details "signed-at")})))))))

(deftest signed-archives-stay-well-formed
  (let [tmp (java.io.File/createTempFile "signed" ".psosf")]
    (core/write-file tmp (:archive (core/read-entries signed)))
    (let [r (core/classify-file tmp {:allowed-functions #{"SUM"}})]
      (is (= :acceptable (:level r)))
      (is (= :verified (:status (verify (core/write-entries (:archive r)))))
          "writing a signed archive back reproduces its files and keeps its signatures"))))
