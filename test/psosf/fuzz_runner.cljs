;; Copyright 2026 Georgetown Software House, Inc.
;; SPDX-License-Identifier: Apache-2.0

;; Runs the fuzz tests under ClojureScript and sets the exit code.
;; Needs test.check on the classpath (shadow-cljs fetches it for the fuzz build).
(ns psosf.fuzz-runner
  (:require [cljs.test :as t]
            [psosf.fuzz-test]))

(defmethod t/report [:cljs.test/default :end-run-tests] [m]
  (when-not (t/successful? m) (set! (.-exitCode js/process) 1)))

(t/run-tests 'psosf.fuzz-test)
