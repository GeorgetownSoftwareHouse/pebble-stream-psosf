# Copyright 2026 Georgetown Software House, Inc.
# SPDX-License-Identifier: Apache-2.0

"""The agent skill's Excel converter on worksheets whose lines Python's csv reads as no
fields at all: in a one-column worksheet, a blank annotation, style or value is an empty
line. Needs openpyxl."""

import importlib.util
import json
import re
import zipfile

import pytest

openpyxl = pytest.importorskip("openpyxl")


def _module(repo):
    spec = importlib.util.spec_from_file_location("psosf_to_xlsx", repo / "skills/psosf/scripts/psosf_to_xlsx.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def _write(repo, tmp_path, csv_text):
    module = _module(repo)
    model = tmp_path / "model"
    model.mkdir()
    (model / "manifest.json").write_text(json.dumps({"name": "map", "sheets": ["Map"]}))
    (model / "Map.csv").write_text(csv_text, newline="")
    out = tmp_path / "map.xlsx"
    module.convert(str(model), str(out))
    return out


def _convert(repo, tmp_path, csv_text):
    return openpyxl.load_workbook(_write(repo, tmp_path, csv_text))["Map"]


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


def test_future_functions_get_their_prefix(repo):
    """Functions Excel added after 2007 are stored as _xlfn.NUMBERVALUE and so on, as Excel
    writes them; text inside a string is left alone, and a prefix is never doubled."""
    stored = _module(repo).stored_formula
    assert stored('=NUMBERVALUE(BASE(A2,8))') == '=_xlfn.NUMBERVALUE(_xlfn.BASE(A2,8))'
    assert stored('=IF(B2="BASE(",SUM(A:A),_xlfn.STDEV.S(C:C))') == '=IF(B2="BASE(",SUM(A:A),_xlfn.STDEV.S(C:C))'
    assert stored('=stdev.s(A:A)+MAX(1,2)') == '=_xlfn.stdev.s(A:A)+MAX(1,2)'


def test_the_workbook_stores_the_prefix(repo, tmp_path):
    out = _write(repo, tmp_path, ",\ntext,number\n,\nCode,Value\n'12,psosf:=NUMBERVALUE(A2)\n")
    with zipfile.ZipFile(out) as z:
        sheet = next(n for n in z.namelist() if n.startswith("xl/worksheets/sheet"))
        assert "<f>_xlfn.NUMBERVALUE(A2)</f>" in z.read(sheet).decode()


def test_cells_are_written_as_excel_writes_them(repo, tmp_path):
    """The compiler rejects openpyxl's inline strings and empty cached values: text goes to the
    shared string table, and every formula carries a cached value of its column's type."""
    out = _write(repo, tmp_path,
                 ",,\ntext,number,boolean\n,,\nName,Amount,Large\nA,psosf:=1+1,psosf:=B2>1\n")
    with zipfile.ZipFile(out) as z:
        sheet = next(n for n in z.namelist() if n.startswith("xl/worksheets/sheet"))
        xml = z.read(sheet).decode()
        assert "inlineStr" not in xml
        assert "<v></v>" not in xml and "<v/>" not in xml
        assert xml.count("</f>") == len(re.findall(r"</f><v>[^<]+</v>", xml)) == 2
        assert 't="b"><f>B2&gt;1</f><v>0</v>' in xml
        assert "xl/sharedStrings.xml" in z.namelist()
        assert "<t>Name</t>" in z.read("xl/sharedStrings.xml").decode()
    ws = openpyxl.load_workbook(out)["Map"]
    assert [ws.cell(row=1, column=c).value for c in (1, 2, 3)] == ["Name", "Amount", "Large"]
