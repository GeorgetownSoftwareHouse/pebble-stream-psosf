;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

;; Writes the signature conformance cases into conformance/signatures/.
;;
;;   bb conformance:generate-signatures
;;
;; Each case is a signed archive, the signers' key records, verification
;; options and the expected result. Keys are generated afresh each run, so
;; the files change when regenerated; the expected results do not.

(ns generate-signatures
  (:require [clojure.java.io :as io]
            [clojure.string :as string]
            [psosf.core :as core]
            [psosf.json :as json]
            [psosf.model :as m]
            [psosf.sign :as sign])
  (:import [java.security KeyPairGenerator]))

(def out-dir "conformance/signatures")

(defn- key-pair [] (.generateKeyPair (KeyPairGenerator/getInstance "Ed25519")))

(def author   (key-pair))
(def approver (key-pair))
(def author-id   "acme/users/author@acme.example/2026-11")
(def approver-id "acme/users/approver@acme.example/2026-11")

(defn- record [kp key-id owner & {:as extra}]
  (merge {"key-id" key-id "public-key" (sign/raw-public-key (.getPublic kp))
          "owner" {"kind" "human" "id" owner} "registered-at" "2026-11-01T00:00:00Z"
          "revoked-at" nil "custody" "device"}
         extra))

(def author-record   (record author author-id "author@acme.example"))
(def approver-record (record approver approver-id "approver@acme.example"))

(def entries
  (core/write-entries
   (-> (m/archive "Ledger")
       (m/add-sheet (-> (m/sheet "Accounts") (m/add-column {:header "id"}) (m/add-column {:header "amount" :type "number"})
                        (m/add-row ["1" "435"]) (m/add-row ["2" "-400"]))))))

(defn- sign-as [e kp key-id id role]
  (sign/sign-entries e {:private-key (.getPrivate kp) :key-id key-id :role role
                        :signer {"kind" "human" "id" id} :signed-at "2026-11-29T10:00:00Z"}))

(def signed
  (-> entries
      (sign-as author author-id "author@acme.example" "author")
      (sign-as approver approver-id "approver@acme.example" "approver")))

(defn- relabel [e]
  (let [doc (json/read-str (get e "signatures.json"))]
    (assoc e "signatures.json" (json/write-canonical (assoc-in doc ["signatures" 0 "role"] "approver")))))

(def cases
  [{:name "author-and-approver"
    :description "An author and an approver, both valid."
    :entries signed :keys [author-record approver-record]
    :expect {"status" "verified" "valid" [true true]}}

   {:name "unsigned"
    :description "An archive without signatures.json."
    :entries entries :keys []
    :expect {"status" "unsigned" "valid" []}}

   {:name "changed-cell"
    :description "A cell changed after signing invalidates every signature."
    :entries (update signed "Accounts.csv" string/replace "435" "436") :keys [author-record approver-record]
    :expect {"status" "failed" "valid" [false false] "changed" ["Accounts.csv"]}}

   {:name "added-file"
    :description "A worksheet added after signing."
    :entries (assoc signed "Extra.csv" "a\ntext\n\na\nx\n") :keys [author-record approver-record]
    :expect {"status" "failed" "valid" [false false] "added" ["Extra.csv"]}}

   {:name "relabelled-role"
    :description "An author's signature relabelled as an approval."
    :entries (relabel signed) :keys [author-record approver-record]
    :expect {"status" "failed" "valid" [false true]}}

   {:name "unknown-key"
    :description "The approver's key is not known to the verifier."
    :entries signed :keys [author-record]
    :expect {"status" "failed" "valid" [true false]}}

   {:name "revoked-before-receipt"
    :description "The author's key was revoked before the archive was received."
    :entries signed :keys [(assoc author-record "revoked-at" "2026-11-30T00:00:00Z") approver-record]
    :options {"received-at" "2026-12-01T00:00:00Z"}
    :expect {"status" "failed" "valid" [false true]}}

   {:name "revoked-after-receipt"
    :description "The author's key was revoked after the archive was received, so it still vouches for it."
    :entries signed :keys [(assoc author-record "revoked-at" "2026-12-15T00:00:00Z") approver-record]
    :options {"received-at" "2026-12-01T00:00:00Z"}
    :expect {"status" "verified" "valid" [true true]}}

   {:name "approver-custody-policy"
    :description "The approver's key is held by the service, and the policy requires approvers to hold their own keys."
    :entries signed :keys [author-record (assoc approver-record "custody" "service")]
    :options {"approver-custody" ["device"]}
    :expect {"status" "failed" "valid" [true false]}}])

(defn -main []
  (doseq [{:keys [name description entries keys options expect]} cases]
    (let [dir (io/file out-dir name)]
      (.mkdirs dir)
      (spit (io/file dir "case.json")
            (json/write-canonical {"name" name "description" description "input" {"entries" entries}
                                   "keys" keys "options" (or options {}) "expect" expect}))))
  ;; The exact text to sign for one archive and signer, which every binding's
  ;; two-step signing must reproduce byte for byte.
  (let [details {:key-id author-id :role "author" :signer {"kind" "human" "id" "author@acme.example"}
                 :signed-at "2026-11-29T10:00:00Z"}]
    (spit (io/file out-dir "signing-message.json")
          (json/write-canonical {"entries" entries
                                 "details" {"key-id" author-id "role" "author"
                                            "signer" {"kind" "human" "id" "author@acme.example"}
                                            "signed-at" "2026-11-29T10:00:00Z"}
                                 "message" (sign/signing-message entries details)})))
  (spit (io/file "conformance" "signatures.json")
        (json/write-canonical {"version" "1" "cases" (mapv :name cases)}))
  (println "Wrote" (count cases) "signature cases to" out-dir))

(-main)
