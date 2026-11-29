# Copyright 2026 Georgetown Software House, Inc.
# SPDX-License-Identifier: Apache-2.0

"""Test setup. With PSOSF_TEST_BACKEND=bb, calls go to the same psosf.api
functions through babashka instead of libpsosf, for working on the Python
package without a native build. CI always tests against libpsosf."""

import json
import os
import subprocess
from pathlib import Path

import pytest

import psosf
from psosf import _native

REPO = Path(__file__).resolve().parents[2]


def _bb_call(name, request):
    fn = name.replace("_", "-")
    script = f"(require 'psosf.api) (print ((resolve 'psosf.api/{fn}) (slurp *in*)))"
    out = subprocess.run(["bb", "-cp", str(REPO / "src"), "-e", script],
                         input=json.dumps(request), capture_output=True, text=True, cwd="/tmp")
    if out.returncode != 0:
        message = next((l.split("Message:", 1)[1].strip() for l in out.stderr.splitlines() if "Message:" in l), out.stderr)
        raise psosf.PsosfError(message)
    return _native._response(out.stdout)


@pytest.fixture(autouse=True)
def backend(monkeypatch):
    if os.environ.get("PSOSF_TEST_BACKEND") == "bb":
        monkeypatch.setattr(_native, "call", _bb_call)
    yield


@pytest.fixture
def repo():
    return REPO
