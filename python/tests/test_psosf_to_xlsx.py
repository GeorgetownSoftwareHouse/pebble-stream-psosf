# Copyright 2026 Georgetown Software House, Inc.
# SPDX-License-Identifier: Apache-2.0

"""The agent skill's Excel converter on worksheets whose lines Python's csv reads as no
fields at all: in a one-column worksheet, a blank annotation, style or value is an empty
line. Needs openpyxl."""

import importlib.util
import json

import pytest

openpyxl = pytest.importorskip("openpyxl")


def _convert(repo, tmp_path, csv_text):
    spec = importlib.util.spec_from_file_location("psosf_to_xlsx", repo / "skills/psosf/scripts/psosf_to_xlsx.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    model = tmp_path / "model"
    model.mkdir()
    (model / "manifest.json").write_text(json.dumps({"name": "map", "sheets": ["Map"]}))
    (model / "Map.csv").write_text(csv_text, newline="")
    out = tmp_path / "map.xlsx"
    module.convert(str(model), str(out))
    return openpyxl.load_workbook(out)["Map"]


def test_one_column_with_a_blank_annotation_keeps_its_header(repo, tmp_path):
    # Line 1 (annotation) and line 3 (style) are empty lines, as are blank values.
    ws = _convert(repo, tmp_path, "\ntext\n\nRegion\nNorth\n\nSouth\n")
    assert ws["A1"].value == "Region"
    assert ws["A1"].comment is None
    assert [ws.cell(row=r, column=1).value for r in (2, 3, 4)] == ["North", None, "South"]


def test_one_column_with_an_annotation(repo, tmp_path):
    ws = _convert(repo, tmp_path, "pebblestream:unique\ntext\n\nRegion\nNorth\n")
    assert ws["A1"].value == "Region"
    assert "pebblestream:unique" in ws["A1"].comment.text


def test_a_short_row_is_padded_not_shifted(repo, tmp_path):
    ws = _convert(repo, tmp_path, ",\ntext,number\n,\nName,Amount\nA,1\n\nB,2\n")
    assert [ws.cell(row=1, column=c).value for c in (1, 2)] == ["Name", "Amount"]
    assert [[ws.cell(row=r, column=c).value for c in (1, 2)] for r in (2, 3, 4)] == [["A", 1], [None, None], ["B", 2]]
