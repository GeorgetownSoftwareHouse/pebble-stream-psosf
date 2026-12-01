# Copyright 2026 Georgetown Software House, Inc.
# SPDX-License-Identifier: Apache-2.0

"""Differential fuzzing: the native library must classify the JVM's generated
inputs exactly as the JVM did. Runs when PSOSF_DIFFERENTIAL names a cases
file from `clojure -M:differential`; the nightly fuzzing job sets it."""

import base64
import json
import os
import tempfile

import pytest

import psosf

CASES = os.environ.get("PSOSF_DIFFERENTIAL")


def _projection(finding):
    return "|".join("-" if finding.get(k) is None else str(finding[k])
                    for k in ("code", "file", "line", "column"))


def _expectation(result):
    out = {"level": result["level"]}
    for key in ("errors", "warnings", "compatibility-errors"):
        out[key] = sorted(_projection(f) for f in result.get(key, []))
    return out


@pytest.mark.skipif(not CASES, reason="PSOSF_DIFFERENTIAL is not set")
def test_native_library_agrees_with_the_jvm():
    with open(CASES, encoding="utf-8") as f:
        cases = json.load(f)["cases"]
    mismatches = []
    for case in cases:
        if "zip" in case:
            with tempfile.NamedTemporaryFile(suffix=".psosf", delete=False) as t:
                t.write(base64.b64decode(case["zip"]))
            try:
                result = psosf.classify_file(t.name)
            finally:
                os.unlink(t.name)
        else:
            result = psosf.classify(case["entries"])
        got = _expectation(result)
        if got != case["expect"]:
            mismatches.append((case["name"], case["expect"], got))
    for name, expect, got in mismatches[:10]:
        print(f"{name}:\n  JVM:    {expect}\n  native: {got}")
    assert not mismatches, f"{len(mismatches)} of {len(cases)} cases differ from the JVM"
