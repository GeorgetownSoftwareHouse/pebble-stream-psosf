;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

(ns build
  "Builds the two JVM artifacts with tools.build.

     clojure -T:build jar             both jars, in target/
     clojure -T:build jar-core        com.pebblestream/psosf
     clojure -T:build jar-directives  com.pebblestream/psosf-directives
     clojure -T:build install         both, into the local Maven repository
     clojure -T:build deploy          both, to Clojars (CLOJARS_USERNAME, CLOJARS_PASSWORD)
     clojure -T:build central-bundle  both, laid out for Maven Central in target/central/
     clojure -T:build native-jar      the uberjar native-image compiles into libpsosf
     clojure -T:build clean

   The version is read from VERSION, which package.json must match."
  (:require [clojure.string :as string]
            [clojure.tools.build.api :as b]))

(def version (string/trim (slurp "VERSION")))
(def scm-url "https://github.com/GeorgetownSoftwareHouse/pebble-stream-psosf")

(def artifacts
  {:core       {:lib       'com.pebblestream/psosf
                :root      "."
                :src-dirs  ["src"]
                :java-dirs ["src/java"]
                :description "Read, write, validate and classify PSOSF archives."}
   :directives {:lib       'com.pebblestream/psosf-directives
                :root      "directives"
                :src-dirs  ["directives/src"]
                :local-deps ['com.pebblestream/psosf]
                :java-dirs []
                :description "The PebbleScript directive registry and directive string parser."}})

(defn- pom-data [lib description]
  ;; No :name here: write-pom already writes <name>, and a second one makes
  ;; the pom invalid (Clojars rejects it).
  [[:description description]
   [:url scm-url]
   [:licenses
    [:license
     [:name "Apache License, Version 2.0"]
     [:url "https://www.apache.org/licenses/LICENSE-2.0"]
     [:distribution "repo"]]]
   [:organization [:name "Georgetown Software House, Inc."]]
   ;; Maven Central requires the developers and the source repository.
   [:developers
    [:developer
     [:name "Georgetown Software House, Inc."]
     [:organization "Georgetown Software House, Inc."]
     [:organizationUrl "https://www.pebblestream.com"]]]])

(defn- jar-path [lib] (format "target/%s-%s.jar" (name lib) version))

(defn- add-sibling-dependencies!
  "write-pom leaves out dependencies on local folders, such as the directive
   library's dependency on the core library. Adds each to the pom, at this
   release's version, so the published jar declares what it needs."
  [class-dir lib deps]
  (when (seq deps)
    (let [pom (format "%s/META-INF/maven/%s/%s/pom.xml" class-dir (namespace lib) (name lib))
          xml (slurp pom)
          entries (apply str (for [d deps]
                               (format "    <dependency>\n      <groupId>%s</groupId>\n      <artifactId>%s</artifactId>\n      <version>%s</version>\n    </dependency>\n"
                                       (namespace d) (name d) version)))]
      (spit pom (if (string/includes? xml "</dependencies>")
                  (string/replace-first xml #"\n[ \t]*</dependencies>" (str "\n" entries "  </dependencies>"))
                  (string/replace-first xml "</project>" (str "  <dependencies>\n" entries "  </dependencies>\n</project>")))))))

(defn- build-jar [{:keys [lib root src-dirs java-dirs description local-deps]}]
  (let [class-dir (str "target/classes/" (name lib))
        ;; Resolve the module's deps.edn from its own folder, so a relative
        ;; {:local/root ".."} in directives/deps.edn means the repository root.
        basis     (b/with-project-root root (b/create-basis {:project "deps.edn"}))]
    (b/delete {:path class-dir})
    (b/write-pom {:class-dir class-dir
                  :lib       lib
                  :version   version
                  :basis     basis
                  :src-dirs  src-dirs
                  :scm       {:url scm-url :tag (str "v" version)
                              :connection (str "scm:git:" scm-url ".git")
                              :developerConnection (str "scm:git:" scm-url ".git")}
                  :pom-data  (pom-data lib description)})
    ;; Clojure libraries ship as source; .cljs files are left out of the jar.
    (b/copy-dir {:src-dirs   (remove #(string/ends-with? % "java") src-dirs)
                 :target-dir class-dir
                 :include    "**.clj*"
                 :ignores    [".*\\.cljs$"]})
    (doseq [f ["LICENSE" "NOTICE"]]
      (b/copy-file {:src f :target (str class-dir "/META-INF/" f)}))
    (when (seq java-dirs)
      (b/javac {:src-dirs   java-dirs
                :class-dir  class-dir
                :basis      basis
                :javac-opts ["--release" "11" "-proc:none"]}))
    (add-sibling-dependencies! class-dir lib local-deps)
    (b/jar {:class-dir class-dir :jar-file (jar-path lib)})
    (println "Built" (jar-path lib))
    {:lib lib :class-dir class-dir :basis basis :jar-file (jar-path lib)}))

(defn clean [_] (b/delete {:path "target"}))

(defn jar-core [_] (build-jar (:core artifacts)))
(defn jar-directives [_] (build-jar (:directives artifacts)))

(defn jar [_]
  (clean nil)
  (jar-core nil)
  (jar-directives nil))

(defn install [_]
  (clean nil)
  (doseq [a (vals artifacts)]
    (let [{:keys [lib class-dir basis jar-file]} (build-jar a)]
      (b/install {:lib lib :version version :basis basis :class-dir class-dir :jar-file jar-file}))))

(defn- on-clojars?
  "True when Clojars already has this release of lib."
  [lib]
  (let [n (name lib)
        url (format "https://repo.clojars.org/%s/%s/%s/%s-%s.pom"
                    (string/replace (namespace lib) "." "/") n version n version)
        conn (doto ^java.net.HttpURLConnection (.openConnection (java.net.URL. url))
               (.setRequestMethod "HEAD"))]
    (= 200 (.getResponseCode conn))))

(defn deploy
  "Builds both jars and deploys them to Clojars, the core library first since
   the directive library depends on it. A library Clojars already has at this
   version is skipped, so a release that failed part-way can be re-run. Needs
   CLOJARS_USERNAME and CLOJARS_PASSWORD (a Clojars deploy token)."
  [_]
  (clean nil)
  (doseq [a [(:core artifacts) (:directives artifacts)]]
    (if (on-clojars? (:lib a))
      (println (str (:lib a) " " version " is already on Clojars; skipping."))
      (let [{:keys [lib class-dir jar-file]} (build-jar a)]
        ((requiring-resolve 'deps-deploy.deps-deploy/deploy)
         {:installer :remote
          :artifact  jar-file
          :pom-file  (format "%s/META-INF/maven/%s/%s/pom.xml" class-dir (namespace lib) (name lib))})))))

(defn central-bundle
  "Lays out both libraries for Maven Central in target/central/, in Maven's
   repository layout: each library's jar, pom, sources jar and javadoc jar.
   .github/scripts/publish-maven-central.sh signs, checksums and uploads them."
  [_]
  (clean nil)
  (doseq [{:keys [src-dirs java-dirs] :as a} [(:core artifacts) (:directives artifacts)]]
    (let [{:keys [lib class-dir jar-file basis]} (build-jar a)
          n (name lib)
          dir (format "target/central/%s/%s/%s" (string/replace (namespace lib) "." "/") n version)
          base (str dir "/" n "-" version)
          sources-dir (str "target/sources/" n)
          javadoc-dir (str "target/javadoc/" n)]
      (b/copy-file {:src jar-file :target (str base ".jar")})
      (b/copy-file {:src (format "%s/META-INF/maven/%s/%s/pom.xml" class-dir (namespace lib) n)
                    :target (str base ".pom")})
      ;; Sources: the Clojure and Java sources the jar was built from.
      (b/copy-dir {:src-dirs (concat src-dirs java-dirs) :target-dir sources-dir})
      (b/jar {:class-dir sources-dir :jar-file (str base "-sources.jar")})
      ;; Javadoc: Central requires a javadoc jar. The core library's is the
      ;; Java class's API documentation; the directive library, which has no
      ;; Java API, gets a pointer to the documentation.
      (let [documented? (when (seq java-dirs)
                          (zero? (:exit (b/process {:command-args ["javadoc" "-quiet" "-notimestamp" "-Xdoclint:none"
                                                                   "-d" javadoc-dir
                                                                   "-cp" (string/join java.io.File/pathSeparator (:classpath-roots basis))
                                                                   "-sourcepath" (first java-dirs)
                                                                   "com.pebblestream.psosf"]}))))]
        (when-not documented?
          (b/write-file {:path (str javadoc-dir "/README.md")
                         :string (str "# " n " " version "\n\n"
                                      "Documentation: " scm-url "#readme\n")})))
      (b/jar {:class-dir javadoc-dir :jar-file (str base "-javadoc.jar")})
      (println "Laid out" dir))))

(def ^:private builder-classes
  "Paths native-image supplies itself, which must not be in the jar."
  ["^org/graalvm/.*"
   "^com/oracle/.*"
   "^jdk/graal/.*"
   "^META-INF/native-image/(org\\.graalvm|com\\.oracle).*"
   "^META-INF/services/(org\\.graalvm|com\\.oracle|jdk\\.graal).*"
   "(^|.*/)module-info\\.class$"])

(defn native-jar
  "An uberjar for native-image: the library's namespaces compiled ahead of
   time with direct linking (reflection warnings printed, and they must be
   fixed) and the C entry points, but not the native-image API, which
   native-image supplies itself. native/build.sh
   turns it into libpsosf."
  [_]
  (let [class-dir "target/classes/native"
        basis     (b/create-basis {:project "deps.edn" :aliases [:native]})
        ;; A name that is also a valid Java module name (psosf.image); "native"
        ;; is a Java keyword, so psosf-native.jar could not be one.
        jar-file  "target/psosf-image.jar"]
    (b/delete {:path class-dir})
    (b/compile-clj {:basis        basis
                    :src-dirs     ["src"]
                    :class-dir    class-dir
                    :ns-compile   '[psosf.api psosf.sign psosf.core psosf.json]
                    :compile-opts {:direct-linking true}
                    :bindings     {#'clojure.core/*warn-on-reflection* true}})
    (b/javac {:src-dirs   ["src/java" "native/src/java"]
              :class-dir  class-dir
              :basis      basis
              :javac-opts ["--release" "21" "-proc:none"]})
    ;; The GraalVM SDK and image builder classes are needed to compile the
    ;; entry points, but native-image supplies them itself and refuses a jar
    ;; that carries its own copies (com.oracle.svm, org.graalvm, and their
    ;; service registrations and native-image settings).
    (b/uber {:class-dir class-dir :uber-file jar-file :basis basis
             :exclude   builder-classes})
    (println "Built" jar-file)))

