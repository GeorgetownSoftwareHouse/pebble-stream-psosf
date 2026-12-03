# Copyright 2026 Georgetown Software House, Inc.
# SPDX-License-Identifier: Apache-2.0

"""The shared conformance suites, run through the Python package."""

import json
from collections import Counter

import pytest

import psosf

COMPARED = ("code", "file", "line", "column")


def _load(repo, *parts):
    return json.loads(repo.joinpath(*parts).read_text(encoding="utf-8"))


def _projection(finding):
    return tuple((k, finding[k]) for k in COMPARED if finding.get(k) is not None)


def _mismatches(expect, result):
    problems = []
    if expect["level"] != result["level"]:
        problems.append(f"level: expected {expect['level']}, got {result['level']}")
    for key in ("errors", "warnings", "compatibility-errors"):
        if Counter(map(_projection, expect[key])) != Counter(map(_projection, result.get(key, []))):
            problems.append(f"{key}: expected {expect[key]}, got {[dict(_projection(f)) for f in result.get(key, [])]}")
    return problems


def test_classification_cases(repo):
    for name in _load(repo, "conformance", "cases.json")["cases"]:
        case = _load(repo, "conformance", "cases", name, "case.json")
        allowed = case["options"].get("allowed-functions")
        if "zip" in case["input"]:
            result = psosf.classify_file(repo / "conformance" / "cases" / name / case["input"]["zip"], allowed)
        else:
            result = psosf.classify(case["input"]["entries"], allowed)
        assert _mismatches(case["expect"], result) == [], name
        if "round-trip" in case:
            archive = psosf.read(case["input"]["entries"])["archive"]
            assert psosf.write(archive) == case["round-trip"]["entries"], name


def test_signature_cases(repo):
    for name in _load(repo, "conformance", "signatures.json")["cases"]:
        case = _load(repo, "conformance", "signatures", name, "case.json")
        options = case["options"]
        result = psosf.verify(case["input"]["entries"], case["keys"],
                              received_at=options.get("received-at"),
                              approver_custody=options.get("approver-custody"))
        expect = case["expect"]
        assert result["status"] == expect["status"], name
        assert [s["valid"] for s in result["signatures"]] == expect["valid"], name
        for key in ("changed", "added", "removed"):
            if key in expect:
                assert result["digests"][key] == expect[key], name


def test_signing_message_matches_the_jvm(repo):
    fixture = _load(repo, "conformance", "signatures", "signing-message.json")
    d = fixture["details"]
    message = psosf.signing_message(fixture["entries"], key_id=d["key-id"], role=d["role"],
                                    signer=d["signer"], signed_at=d["signed-at"])
    assert message == fixture["message"]


def test_sign_and_verify(repo, tmp_path):
    entries = _load(repo, "conformance", "signatures", "signing-message.json")["entries"]
    private_key, public_key = psosf.generate_key()
    keys = [{"key-id": "k1", "public-key": public_key, "owner": {"kind": "agent", "id": "bot"}}]
    signed = psosf.sign(entries, private_key, key_id="k1", role="author",
                        signer={"kind": "agent", "id": "bot"}, signed_at="2026-11-29T10:00:00Z")
    assert psosf.verify(signed, keys)["status"] == "verified"

    path = tmp_path / "signed.psosf"
    psosf.write_file(path, signed)
    read_back, errors = psosf.read_file(path)
    assert errors == [] and read_back == signed
    assert psosf.verify(read_back, keys)["status"] == "verified"

    tampered = dict(signed, **{"Accounts.csv": signed["Accounts.csv"].replace("435", "436")})
    assert psosf.verify(tampered, keys)["status"] == "failed"


def test_attach_signature_refuses_a_wrong_signature(repo):
    entries = _load(repo, "conformance", "signatures", "signing-message.json")["entries"]
    _, public_key = psosf.generate_key()
    with pytest.raises(psosf.PsosfError, match="does not verify"):
        psosf.attach_signature(entries, b"\x00" * 64, key_id="k1", role="author",
                               signer={"kind": "agent", "id": "bot"}, signed_at="2026-11-29T10:00:00Z",
                               public_key=public_key)


def test_diff_summarize_and_patch(repo, tmp_path):
    before = _load(repo, "conformance", "cases", "compatible-basic", "case.json")["input"]["entries"]
    after = dict(before, **{"manifest.json": before["manifest.json"].replace('"Conformance"', '"Ledger"'),
                            "Accounts.csv": before["Accounts.csv"].replace("435", "436")})
    d = psosf.diff(before, after)
    assert d["psosf-diff"] == 1 and not d["identical"]
    text = psosf.summarize(d)
    assert text["summary"] == '1 manifest field changed (name). In "Accounts", 1 row changed.'
    assert '  ~ row 2: amount "435" → "436"' in text["report"]
    patched = psosf.patch(before, d)
    assert psosf.diff(patched, after)["identical"]
    with pytest.raises(psosf.PsosfError, match="doesn't apply"):
        psosf.patch(after, d)
    psosf.write_file(tmp_path / "a.psosf", before)
    psosf.write_file(tmp_path / "b.psosf", after)
    assert psosf.diff_files(tmp_path / "a.psosf", tmp_path / "b.psosf") == d


def test_formula_cases(repo):
    # The same trees as every other implementation: equal JSON data, and
    # byte-identical EDN text.
    for case in _load(repo, "conformance", "formulas.json")["cases"]:
        names = case.get("names")
        assert psosf.parse_formula(case["formula"], names) == case["json"], case["name"]
        assert psosf.parse_formula_edn(case["formula"], names) == case["edn"], case["name"]



def test_notation_cases(repo):
    # PebbleScript text and JSON Notation, both ways, as every other
    # implementation converts them. Python's == already treats 10 and 10.0 as
    # the same number, as JSON does.
    for case in _load(repo, "conformance", "notation.json")["cases"]:
        name = case["name"]
        if case.get("error"):
            result = (psosf.text_to_notation(case["text"]) if "text" in case
                      else psosf.notation_to_text(case["notation"]))
            assert result["ok"] is False and result["errors"], name
            continue
        notation = case["notation"]
        items = [notation] if isinstance(notation, dict) else notation
        to_notation = psosf.text_to_notation(case["text"])
        assert to_notation["ok"] is True, (name, to_notation)
        assert to_notation["notation"] == items, name
        assert psosf.notation_to_text(notation) == {"ok": True, "text": case.get("canonical-text", case["text"])}, name


def test_notation_errors_and_schema():
    result = psosf.text_to_notation('Totals.\npebblestream:sum("a", "b", "c")\npebblestream:coalesce')
    assert result["ok"] is False
    assert [e["line"] for e in result["errors"]] == [2]
    result = psosf.notation_to_text([{"comment": "x"}, {"directive": "nope"}])
    assert [e.get("item") for e in result["errors"]] == [1]
    assert "directive-join" in psosf.notation_schema()["$defs"]


def test_date_cases(repo):
    # PSOSF dates to Excel serials and back, as every implementation converts
    # them. Python's == compares 46320 and 46320.0 as the same number.
    cases = _load(repo, "conformance", "dates.json")["cases"]
    assert len(cases) > 900
    for case in cases:
        system = case.get("date-system", 1900)
        if case["kind"] == "to-serial":
            result = psosf.date_to_serial(case["date"], system)
        else:
            result = psosf.serial_to_date(case["serial"], system, case.get("number-format"),
                                          case.get("fraction-digits", 0))
        want = case["expect"]
        if "error" in want:
            assert result["ok"] is False and result["error"]["code"] == want["error"], (case["name"], result)
        else:
            assert result["ok"] is True, (case["name"], result)
            assert {k: result[k] for k in want} == want, (case["name"], result)
