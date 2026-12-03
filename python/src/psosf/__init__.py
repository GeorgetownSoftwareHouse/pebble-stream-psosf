# Copyright 2026 Georgetown Software House, Inc.
# SPDX-License-Identifier: Apache-2.0

"""Read, write, classify, sign and verify PSOSF archives.

An archive is held as entries: a dict from archive path to file text, such as
{"manifest.json": "...", "Accounts.csv": "..."}. Results are the JSON shapes
defined in the library's schema/psosf-api-v1.schema.json, as dicts.

Keys are Base64 strings of their raw 32 bytes (bytes are accepted too): an
Ed25519 private key seed, or a public key as WebCrypto exports it.
"""

import base64
from datetime import datetime, timezone

from . import _native
from ._native import PsosfError

__all__ = [
    "PsosfError", "classify", "classify_file", "read", "write", "read_file",
    "write_file", "verify", "signing_message", "attach_signature", "sign",
    "generate_key", "diff", "diff_files", "summarize", "patch",
    "parse_formula", "parse_formula_edn",
    "text_to_notation", "notation_to_text", "notation_schema",
    "date_to_serial", "serial_to_date",
]


def _call(name, request):
    return _native.call(name, request)


def _b64(value):
    return base64.b64encode(value).decode("ascii") if isinstance(value, (bytes, bytearray)) else value


def _options(allowed_functions):
    return {} if allowed_functions is None else {"allowed-functions": list(allowed_functions)}


def _now():
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


# ---- Reading, writing and classifying ---------------------------------------

def classify(entries, allowed_functions=None):
    """Classifies an archive as invalid, valid or compatible."""
    return _call("classify_json", {"entries": entries, "options": _options(allowed_functions)})


def classify_file(path, allowed_functions=None):
    """Reads a .psosf file as untrusted input and classifies it."""
    return _call("classify_file_json", {"path": str(path), "options": _options(allowed_functions)})


def read(entries):
    """Reads an archive into data: {"archive", "errors", "warnings"}."""
    return _call("read_json", {"entries": entries})


def write(archive):
    """Writes an archive in canonical form, returning its entries."""
    return _call("write_json", {"archive": archive})["entries"]


def read_file(path):
    """Reads a .psosf file into (entries, errors), in memory, with size limits."""
    result = _call("read_file_json", {"path": str(path)})
    return result["entries"], result["errors"]


def write_file(path, entries):
    """Writes entries to a .psosf file."""
    _call("write_file_json", {"path": str(path), "entries": entries})


# ---- Diffs and patches -----------------------------------------------------------

def diff(entries_from, entries_to):
    """The changes between two archives: a complete, versioned description, as
    a dict. Pass it to summarize for people, or to patch to apply it."""
    return _call("diff_json", {"from": entries_from, "to": entries_to})


def diff_files(path_from, path_to):
    """The changes between two .psosf files, each read as untrusted input."""
    return _call("diff_files_json", {"from": str(path_from), "to": str(path_to)})


def summarize(d, max_rows=None):
    """A diff for people: {"summary": paragraph, "details": Markdown saying which
    formulas, data, directives and columns changed, to what, and where, and
    "report": compact lines, one per change}."""
    request = {"diff": d}
    if max_rows is not None:
        request["options"] = {"max-rows": max_rows}
    return _call("summarize_json", request)


def patch(entries, d):
    """Applies a diff to the archive it was made from, returning the patched
    entries. Raises PsosfError when the archive isn't the one the diff expects."""
    return _call("patch_json", {"entries": entries, "diff": d})["entries"]


# ---- Formulas -------------------------------------------------------------------

def parse_formula(formula, names=None):
    """Parses an Excel formula (text beginning with =) into its syntax tree:
    {"ok": True, "ast": node} or {"ok": False, "error": {"message", "position"}}.
    Node types are strings ("binary", "cell"), and numbers keep their exact
    text. names maps a name to its formula text, to resolve named formulas."""
    request = {"formula": formula}
    if names:
        request["names"] = names
    return _call("parse_formula_json", request)


def parse_formula_edn(formula, names=None):
    """The syntax tree as EDN text, for Clojure readers: {:ast node} or
    {:error {:message ... :position ...}}, identical on every platform."""
    request = {"formula": formula, "format": "edn"}
    if names:
        request["names"] = names
    return _call("parse_formula_json", request)["edn"]


# ---- PebbleScript: text and JSON Notation ------------------------------------------

def text_to_notation(text):
    """Textual PebbleScript (an annotation, one item per line) as JSON Notation:
    {"ok": True, "notation": [item, ...], "warnings": [...]} or
    {"ok": False, "errors": [{"line", "message"}, ...]}. Lines that aren't
    directives become {"comment": text} items."""
    return _call("text_to_notation_json", {"text": text})


def notation_to_text(notation):
    """JSON Notation as canonical textual PebbleScript: {"ok": True, "text": text}
    or {"ok": False, "errors": [{"item"?, "message"}, ...]}. notation is one
    item, such as {"directive": "from", "sheets": ["Accounts"]} or
    {"comment": "..."}, or a list of items."""
    return _call("notation_to_text_json", {"notation": notation})


def notation_schema():
    """The JSON Schema (2020-12) of PebbleScript JSON Notation, as a dict."""
    return _call("notation_schema_json", {})


# ---- Dates and Excel serials ------------------------------------------------------

def date_to_serial(date, date_system=1900):
    """A PSOSF date field ("2026-10-25", or "2026-10-25T13:37:11" with up to
    nine decimals of seconds) as an Excel serial: {"ok": True, "serial",
    "number-format", "fraction-digits"}, the serial being the float nearest the
    date's exact value and the number format the one that shows it as written;
    or {"ok": False, "error": {"code", "message"}}. date_system is the
    workbook's, 1900 or 1904."""
    return _call("date_to_serial_json", {"date": date, "date-system": date_system})


def serial_to_date(serial, date_system=1900, number_format=None, fraction_digits=0):
    """An Excel serial as a PSOSF date field: {"ok": True, "date", "rounded"} or
    {"ok": False, "error": {"code", "message"}}. The time is written unless the
    serial is exactly midnight, rounded (halves up) to the second, or to as
    many decimals as the cell's number_format shows or fraction_digits (0 to 9)
    asks for, whichever is more. "rounded" is True when the date doesn't read
    back as exactly the same serial."""
    request = {"serial": serial, "date-system": date_system, "fraction-digits": fraction_digits}
    if number_format is not None:
        request["number-format"] = number_format
    return _call("serial_to_date_json", request)


# ---- Signatures ---------------------------------------------------------------

def verify(entries, keys, received_at=None, approver_custody=None):
    """Verifies an archive's signatures against the signers' key records.

    received_at: ISO 8601 UTC time the archive was received; a key revoked
    after it still vouches for the archive. approver_custody: custodies an
    approver's key may have, such as ["device"].
    """
    request = {"entries": entries, "keys": list(keys)}
    if received_at is not None:
        request["received-at"] = received_at
    if approver_custody is not None:
        request["approver-custody"] = list(approver_custody)
    return _call("verify_json", request)


def _details(key_id, role, signer, signed_at):
    return {"key-id": key_id, "role": role, "signer": signer, "signed-at": signed_at or _now()}


def signing_message(entries, *, key_id, role, signer, signed_at):
    """The exact text to sign, for signing in two steps. Sign its UTF-8 bytes
    with Ed25519, then pass the signature to attach_signature with the same
    details, including the same signed_at."""
    return _call("signing_message_json", {"entries": entries, **_details(key_id, role, signer, signed_at)})["message"]


def attach_signature(entries, signature, *, key_id, role, signer, signed_at, public_key=None):
    """Adds a signature made over signing_message(...). With public_key, a
    signature that does not verify is refused with PsosfError."""
    request = {"entries": entries, "signature": _b64(signature), **_details(key_id, role, signer, signed_at)}
    if public_key is not None:
        request["public-key"] = _b64(public_key)
    return _call("attach_signature_json", request)["entries"]


def sign(entries, private_key, *, key_id, role, signer, signed_at=None):
    """Adds a signature with a private key given as its raw 32-byte seed."""
    request = {"entries": entries, "private-key": _b64(private_key), **_details(key_id, role, signer, signed_at)}
    return _call("sign_json", request)["entries"]


def generate_key():
    """A new Ed25519 key pair, as (private_key, public_key) Base64 strings."""
    result = _call("generate_key_json", {})
    return result["private-key"], result["public-key"]
