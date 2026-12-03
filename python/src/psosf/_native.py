# Copyright 2026 Georgetown Software House, Inc.
# SPDX-License-Identifier: Apache-2.0

"""Calls into libpsosf, the PSOSF library compiled with GraalVM native-image.

Every call sends a JSON request and receives a JSON response; see psosf.h.
The library is found in the package's _lib folder, or at the path in the
PSOSF_LIBRARY environment variable.
"""

import ctypes
import json
import os
import sys
import threading
from pathlib import Path

FUNCTIONS = [
    "classify_json", "classify_file_json", "read_json", "write_json",
    "read_file_json", "write_file_json", "verify_json", "signing_message_json",
    "attach_signature_json", "sign_json", "generate_key_json",
    "diff_json", "diff_files_json", "summarize_json", "patch_json",
    "parse_formula_json", "text_to_notation_json", "notation_to_text_json", "notation_schema_json",
    "date_to_serial_json", "serial_to_date_json",
]

_NAMES = {"linux": "libpsosf.so", "darwin": "libpsosf.dylib", "win32": "libpsosf.dll"}


class PsosfError(Exception):
    """A request the PSOSF library could not carry out."""


def _library_path():
    explicit = os.environ.get("PSOSF_LIBRARY")
    if explicit:
        return explicit
    platform = "linux" if sys.platform.startswith("linux") else sys.platform
    name = _NAMES.get(platform)
    if name is None:
        raise PsosfError(f"No PSOSF library is built for {sys.platform}.")
    return str(Path(__file__).parent / "_lib" / name)


_lock = threading.Lock()
_local = threading.local()
_lib = None
_isolate = None


def _load():
    global _lib, _isolate
    with _lock:
        if _lib is not None:
            return
        lib = ctypes.CDLL(_library_path())
        vp = ctypes.c_void_p
        lib.graal_create_isolate.argtypes = [vp, ctypes.POINTER(vp), ctypes.POINTER(vp)]
        lib.graal_create_isolate.restype = ctypes.c_int
        lib.graal_attach_thread.argtypes = [vp, ctypes.POINTER(vp)]
        lib.graal_attach_thread.restype = ctypes.c_int
        for name in FUNCTIONS:
            f = getattr(lib, "psosf_" + name)
            f.argtypes = [vp, ctypes.c_char_p]
            f.restype = vp          # a pointer we must free, not a Python string
        lib.psosf_free.argtypes = [vp, vp]
        lib.psosf_free.restype = None
        isolate, thread = vp(), vp()
        if lib.graal_create_isolate(None, ctypes.byref(isolate), ctypes.byref(thread)) != 0:
            raise PsosfError("The PSOSF library could not start.")
        _local.thread = thread
        _lib, _isolate = lib, isolate


def _thread():
    thread = getattr(_local, "thread", None)
    if thread is None:
        thread = ctypes.c_void_p()
        if _lib.graal_attach_thread(_isolate, ctypes.byref(thread)) != 0:
            raise PsosfError("The PSOSF library could not attach this thread.")
        _local.thread = thread
    return thread


def call(name, request):
    """Sends a JSON request to libpsosf's psosf_<name> and returns the response."""
    _load()
    thread = _thread()
    pointer = getattr(_lib, "psosf_" + name)(thread, json.dumps(request).encode("utf-8"))
    try:
        text = ctypes.string_at(pointer).decode("utf-8")
    finally:
        _lib.psosf_free(thread, pointer)
    return _response(text)


def _response(text):
    result = json.loads(text)
    if isinstance(result, dict) and set(result) == {"error"}:
        raise PsosfError(result["error"])
    return result
