# Copyright 2026 Georgetown Software House, Inc.
# SPDX-License-Identifier: Apache-2.0

"""Dates through Excel and back: the agent skill's converter writes each date as an Excel
serial with a number format, and serial_to_date, given the cell's number format and the
precision the converter records, gives back exactly the field the archive had. Needs openpyxl."""

import importlib.util
import json
import re
import zipfile

import pytest

import psosf

openpyxl = pytest.importorskip("openpyxl")

# Fields a round trip must give back exactly: dates, times, every precision up to nine
# decimals, the 1900 edges, and the last moment Excel holds. None draws a warning from check.
FIELDS = [
    "2026-10-25", "2026-10-25T12:00:00", "2026-10-25T13:37:11", "2026-10-25T13:37:11.5",
    "2026-10-25T13:37:11.25", "2026-10-25T13:37:11.125", "2026-10-25T13:37:11.0625",
    "2026-10-25T00:00:00.001", "2026-10-25T23:59:59.999", "1900-01-01", "1900-02-28T18:00:00",
    "1900-03-01", "2024-02-29", "9999-12-31T23:59:59",
]


def _converter(repo):
    spec = importlib.util.spec_from_file_location("psosf_to_xlsx", repo / "skills/psosf/scripts/psosf_to_xlsx.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def _model(tmp_path, columns):
    """A one-worksheet model: {header: (type, [fields])}."""
    headers = list(columns)
    rows = max(len(v[1]) for v in columns.values())
    lines = [",".join("" for _ in headers), ",".join(columns[h][0] for h in headers),
             ",".join("" for _ in headers), ",".join(headers)]
    for i in range(rows):
        lines.append(",".join(columns[h][1][i] if i < len(columns[h][1]) else "" for h in headers))
    (tmp_path / "model").mkdir()
    (tmp_path / "model" / "manifest.json").write_text(json.dumps({"name": "dates", "sheets": ["Dates"]}))
    (tmp_path / "model" / "Dates.csv").write_text("\n".join(lines) + "\n")
    return tmp_path / "model"


def _cells(path):
    """Each data cell's raw stored number (not openpyxl's datetime) and number format."""
    with zipfile.ZipFile(path) as z:
        xml = z.read("xl/worksheets/sheet1.xml").decode()
        part = z.read("customXml/item1.xml").decode()
    raw = {m.group(1): m.group(2) for m in re.finditer(r'<c r="([A-Z]+[0-9]+)"[^>]*><v>([^<]*)</v>', xml)}
    ws = openpyxl.load_workbook(path)["Dates"]
    m = re.search(r"<psosf:date-precision>(.*?)</psosf:date-precision>", part)
    precision = json.loads(m.group(1).replace("&quot;", '"')) if m else {}
    return ws, raw, precision.get("Dates", {})


def test_dates_come_back_exactly(repo, tmp_path):
    out = tmp_path / "dates.xlsx"
    reports = _converter(repo).convert(str(_model(tmp_path, {"When": ("date", FIELDS)})), str(out))
    assert reports == []
    ws, raw, precision = _cells(out)
    for i, field in enumerate(FIELDS, start=2):
        cell = ws.cell(row=i, column=1)
        serial = float(raw[cell.coordinate])
        assert serial == psosf.date_to_serial(field)["serial"], field   # the converter and the library agree
        back = psosf.serial_to_date(serial, number_format=cell.number_format,
                                    fraction_digits=precision.get("When", 0))
        assert back == {"ok": True, "date": field, "rounded": False}, (field, cell.number_format, back)


def test_finer_than_milliseconds_needs_the_recorded_precision(repo, tmp_path):
    # Excel shows at most milliseconds, so seven decimals come back only with the precision
    # the converter records in the workbook; without it they round to the format's three.
    field = "2026-10-25T13:37:45.8026177"
    out = tmp_path / "fine.xlsx"
    _converter(repo).convert(str(_model(tmp_path, {"When": ("date", [field])})), str(out))
    ws, raw, precision = _cells(out)
    cell = ws.cell(row=2, column=1)
    assert precision == {"When": 7}
    assert psosf.serial_to_date(float(raw["A2"]), number_format=cell.number_format, fraction_digits=7)["date"] == field
    assert psosf.serial_to_date(float(raw["A2"]), number_format=cell.number_format)["date"] == "2026-10-25T13:37:45.803"


def test_dates_excel_cannot_hold_stay_text(repo, tmp_path):
    out = tmp_path / "text.xlsx"
    reports = _converter(repo).convert(
        str(_model(tmp_path, {"When": ("date", ["1899-12-31", "10/25/2026", "'2026-10-25"])})), str(out))
    ws = openpyxl.load_workbook(out)["Dates"]
    assert [ws.cell(row=r, column=1).value for r in (2, 3, 4)] == ["1899-12-31", "10/25/2026", "2026-10-25"]
    assert [ws.cell(row=r, column=1).data_type for r in (2, 3, 4)] == ["s", "s", "s"]
    assert len(reports) == 2   # the apostrophe asked for text, so it isn't reported
