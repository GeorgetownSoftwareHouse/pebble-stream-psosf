#!/usr/bin/env bash
# Copyright 2026 Georgetown Software House, Inc.
# SPDX-License-Identifier: Apache-2.0
#
# Builds libpsosf (shared library and headers) into target/native/ with
# GraalVM native-image, then runs the C smoke test where a C compiler is
# available. Needs GraalVM 21 or later with native-image, and the Clojure CLI.
#   native/build.sh
set -euo pipefail
cd "$(dirname "$0")/.."

# Name the stage that fails. In GitHub Actions the ::error line becomes an
# annotation on the run's summary page, so the failing command shows there
# without opening the log.
stage="starting"
on_error() {
  local code=$?
  echo "::error title=native build failed::${stage} failed with exit code ${code}. Open this job's log and search for '>>> ${stage}' to find the error."
  exit "$code"
}
trap on_error ERR
begin() { stage="$1"; echo ">>> ${stage}"; }

# The Clojure CLI: `clojure` where it is on the PATH; otherwise babashka's
# built-in copy, which is how this script runs in bash on Windows, where the
# CLI is a PowerShell module.
if command -v clojure >/dev/null 2>&1; then
  CLOJURE=(clojure)
else
  CLOJURE=(bb clojure)
fi

case "$(uname -s)" in
  Linux*)  lib=libpsosf.so;    native_image=native-image ;;
  Darwin*) lib=libpsosf.dylib; native_image=native-image ;;
  *)       lib=libpsosf.dll;   native_image=native-image.cmd ;;
esac

begin "building the jar (clojure -T:build native-jar)"
"${CLOJURE[@]}" -T:build native-jar
mkdir -p target/native
cp native/psosf.h target/native/

begin "compiling with native-image"
"$native_image" \
  --shared \
  -cp target/psosf-native.jar \
  -o target/native/libpsosf \
  --no-fallback \
  --features=clj_easy.graal_build_time.InitClojureClasses \
  --initialize-at-build-time=com.pebblestream.psosf.NativeEntryPoints \
  -H:+ReportExceptionStackTraces

echo "Built target/native/$lib"

if command -v cc >/dev/null 2>&1 && [ "$lib" != "libpsosf.dll" ]; then
  begin "compiling the C smoke test"
  cc native/test/smoke.c -I target/native -L target/native -lpsosf -o target/native/smoke
  begin "running the C smoke test"
  if [ "$lib" = "libpsosf.dylib" ]; then
    DYLD_LIBRARY_PATH=target/native target/native/smoke
  else
    LD_LIBRARY_PATH=target/native target/native/smoke
  fi
fi
