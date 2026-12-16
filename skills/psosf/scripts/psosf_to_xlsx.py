#!/usr/bin/env python3
# Copyright 2026 Georgetown Software House, Inc.
# SPDX-License-Identifier: Apache-2.0
"""A PSOSF folder or .psosf file as an Excel workbook that Pebble Stream Zen opens as a model.

    python3 psosf_to_xlsx.py MODEL OUT.xlsx      MODEL: a folder or a .psosf file

Worksheets follow the manifest's order; headers are row 1; values are written as their
column's type; formulas lose the psosf: prefix. A date becomes the Excel serial nearest its
exact value (the 1900 date system), formatted to show it as written; a date Excel can't hold
stays text, and is reported. Each column's annotation (its PebbleScript
and comments) becomes a threaded comment on its header cell, which is what Zen expects;
Excel also keeps a legacy note for older versions. The manifest, column types and tests go
in custom XML parts, invisible in Excel and read by Zen. Text is stored in a shared string
table, as Excel stores it: openpyxl writes inline strings (t="inlineStr"), which the Pebble
Stream compiler rejects, so every one is moved into xl/sharedStrings.xml. openpyxl also writes an
empty cached value (<v></v>) after every formula; the compiler needs a value there, as a workbook
saved by Excel always has one, so each formula gets a placeholder of its column's type (0, FALSE,
or the text "0"). The workbook recalculates fully when opened, so the placeholders are never
shown. Needs openpyxl."""
import csv, datetime, io, json, os, re, sys, tempfile, uuid, zipfile
from fractions import Fraction
from xml.sax.saxutils import escape as xml_escape
from xml.sax.saxutils import escape, quoteattr
from openpyxl import Workbook
from openpyxl.comments import Comment
from openpyxl.utils import get_column_letter

# openpyxl writes numbers with 16 significant digits, which changes some floats (and so some
# dates); write the shortest text that reads back as the same float, as Excel itself does.
import openpyxl.cell._writer as _cell_writer
from openpyxl.compat import safe_string as _safe_string
def _exact_string(value):
    if isinstance(value, float) and value == value and value not in (float('inf'), float('-inf')):
        return repr(value)
    return _safe_string(value)
_cell_writer.safe_string = _exact_string

TC = 'http://schemas.microsoft.com/office/spreadsheetml/2018/threadedcomments'
PERSON = '{' + str(uuid.uuid5(uuid.NAMESPACE_URL, 'https://www.pebblestream.com/zen')).upper() + '}'

def escape(s):
    return xml_escape(s)

def legacy_text(text):
    # What Excel writes in the legacy note behind a threaded comment.
    return ('[Threaded comment]\n\nYour version of Excel allows you to read this threaded comment; '
            'however, any edits to it will get removed if the file is opened in a newer version of Excel. '
            'Learn more: https://go.microsoft.com/fwlink/?linkid=870924\n\nComment:\n    ' + text)

DATE = re.compile(r'([0-9]{4})-([0-9]{2})-([0-9]{2})(?:T([0-9]{2}):([0-9]{2}):([0-9]{2})(?:\.([0-9]{1,9}))?)?\Z')

def date_serial(f):
    """A PSOSF date field as (Excel serial, number format, decimals of seconds) in the 1900
    date system, or None when it isn't a date Excel can hold. The serial is the float nearest
    the field's exact value; the format shows the field as written."""
    m = DATE.match(f)
    if not m: return None
    y, mo, d, h, mi, sec, frac = m.groups()
    try: day = datetime.date(int(y), int(mo), int(d))
    except ValueError: return None
    if day < datetime.date(1900, 1, 1): return None
    seconds = Fraction(0)
    if h is not None:
        if int(h) > 23 or int(mi) > 59 or int(sec) > 59: return None
        seconds = int(h) * 3600 + int(mi) * 60 + int(sec) + (Fraction(int(frac), 10 ** len(frac)) if frac else 0)
    n = (day - datetime.date(1899, 12, 30)).days
    if day < datetime.date(1900, 3, 1): n -= 1          # Excel counts a 1900-02-29 that never existed
    serial = float(n + seconds / 86400)
    if serial >= 2958466: return None                     # past 9999-12-31
    digits = len((frac or '').rstrip('0'))
    if seconds == 0: return serial, 'yyyy-mm-dd', 0
    return serial, 'yyyy-mm-dd hh:mm:ss' + ('.' + '0' * min(digits, 3) if digits else ''), digits

# Functions Excel added after 2007 are stored in a file with an _xlfn. prefix. Without it, Excel
# reads the name as an unknown user-defined function (_xludf.) and the cell shows #NAME?.
FUTURE_FUNCTIONS = {
    'BASE', 'BITAND', 'BITLSHIFT', 'BITOR', 'BITRSHIFT', 'BITXOR', 'CEILING.MATH', 'CEILING.PRECISE',
    'COMBINA', 'CONCAT', 'DAYS', 'DECIMAL', 'FILTER', 'FLOOR.MATH', 'FLOOR.PRECISE', 'IFNA', 'IFS',
    'ISOWEEKNUM', 'LET', 'MAXIFS', 'MINIFS', 'MODE.MULT', 'MODE.SNGL', 'NUMBERVALUE',
    'PERCENTILE.EXC', 'PERCENTILE.INC', 'QUARTILE.EXC', 'QUARTILE.INC', 'RANK.AVG', 'RANK.EQ',
    'SEQUENCE', 'SORT', 'STDEV.P', 'STDEV.S', 'SWITCH', 'TEXTJOIN', 'UNIQUE', 'VAR.P', 'VAR.S',
    'XLOOKUP', 'XMATCH', 'XOR',
}
_FUNCTION = re.compile(r'(?<![A-Za-z0-9_.])([A-Za-z][A-Za-z0-9.]*)(?=\()')

def stored_formula(text):
    """A formula as Excel stores it: future functions get their _xlfn. prefix, outside strings."""
    parts = text.split('"')
    for i in range(0, len(parts), 2):       # even parts lie outside string literals
        parts[i] = _FUNCTION.sub(lambda m: ('_xlfn.' if m.group(1).upper() in FUTURE_FUNCTIONS else '') + m.group(1), parts[i])
    return '"'.join(parts)

# openpyxl (3.1 and later) writes every text cell as an inline string, <c t="inlineStr"><is>...</is></c>.
# The Pebble Stream compiler accepts only the shared string table Excel itself writes, and rejects
# a workbook with "unknown XML c t attribute (representing cell value type): inlineStr".
_INLINE = re.compile(r'<c ([^>]*?)t="inlineStr"([^>]*)><is>(.*?)</is></c>', re.S)
# openpyxl writes <v></v> after every formula, for the result it never calculated. The compiler
# needs a cached value after every formula, as Excel always saves one: an empty value fails with
# "empty String", and a missing one makes it read the formula text as the value ("For input string:
# ..."). So each formula gets a placeholder of its column's type; fullCalcOnLoad, which openpyxl
# sets, makes Excel replace them when the workbook opens.
_FORMULA = re.compile(r'<c r="([A-Z]+[0-9]+)"([^>]*)><f>(.*?)</f>(?:<v\s*/>|<v>[^<]*</v>)?</c>', re.S)
_EMPTY_VALUE = re.compile(r'<v\s*/>|<v>\s*</v>')
PLACEHOLDER = {'number': ('', '0'), 'date': ('', '0'), 'boolean': (' t="b"', '0'), 'text': (' t="str"', '0')}
SST_TYPE = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml'
SST_REL = 'http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings'
MAIN = 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'

def excel_cells(sheets, formula_types):
    """sheets: {part name: worksheet XML}; formula_types: {part name: {cell: PSOSF type}}.
    Returns the worksheets written as Excel writes them (every inline string replaced by an
    index into a shared string table, every formula followed by a typed cached value) and the
    shared string table's XML (or None)."""
    index, items, count = {}, [], 0
    def swap(m):
        nonlocal count
        body = m.group(3)                    # the <t> (or rich-text <r>) children, kept as they are
        if body not in index:
            index[body] = len(items); items.append(body)
        count += 1
        return f'<c {m.group(1)}t="s"{m.group(2)}><v>{index[body]}</v></c>'
    def cached(name):
        types = formula_types.get(name, {})
        def add(m):
            if ' t="' in m.group(2):
                sys.exit(f'{name}!{m.group(1)}: openpyxl gave a formula cell a type; expected none.')
            t, v = PLACEHOLDER[types.get(m.group(1), 'number')]
            return f'<c r="{m.group(1)}"{m.group(2)}{t}><f>{m.group(3)}</f><v>{v}</v></c>'   # r, s, t: Excel's order'
        return add
    out = {name: _FORMULA.sub(cached(name), _INLINE.sub(swap, xml)) for name, xml in sheets.items()}
    for name, xml in out.items():
        if 'inlineStr' in xml:
            sys.exit(f'{name}: an inline string is left that could not be moved to the shared string table.')
        if _EMPTY_VALUE.search(xml):
            sys.exit(f'{name}: a cell has an empty value.')
        if len(re.findall(r'</f>', xml)) != len(re.findall(r'</f><v>[^<]+</v>', xml)):
            sys.exit(f'{name}: a formula has no cached value.')
    if not items: return out, None
    sst = (f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<sst xmlns="{MAIN}" count="{count}" uniqueCount="{len(items)}">'
           + ''.join(f'<si>{body}</si>' for body in items) + '</sst>')
    return out, sst

def value(f, typ):
    if f == '': return None
    if f.startswith('psosf:'): return stored_formula(f[6:])
    if f.startswith("'"): return ('text', f[1:])
    if typ == 'number': return float(f) if any(c in f for c in '.eE') else int(f)
    if typ == 'boolean': return f.upper() == 'TRUE'
    if typ == 'date':
        d = date_serial(f)
        return ('date',) + d if d else ('not-a-date', f)
    return ('text', f)

def convert(src, out):
    manifest_text = open(f'{src}/manifest.json').read()
    manifest = json.loads(manifest_text)
    wb = Workbook(); wb.remove(wb.active); types = {}
    precision = {}   # sheet -> {header: most decimals of seconds in its dates}, so they come back
    reports = []
    threads = {}   # sheet index (1-based) -> [(cell, id, text)]
    formula_types = {}   # sheet index (1-based) -> {cell: PSOSF column type}, for cached values
    for index, name in enumerate(manifest['sheets'], start=1):
        rows = list(csv.reader(io.StringIO(open(f'{src}/{name}.csv', newline='').read())))
        # Python's csv reads an empty line as no fields at all, but in a one-column
        # worksheet an empty line is one empty field: a blank annotation, style or
        # value. Every row is as wide as the headers, so nothing is lost or shifted.
        width = len(rows[3])
        rows = [row + [''] * (width - len(row)) for row in rows]
        notes, line2, headers, data = rows[0], rows[1], rows[3], rows[4:]
        ws = wb.create_sheet(name); types[name] = dict(zip(headers, line2))
        for c, (h, note) in enumerate(zip(headers, notes), start=1):
            cell = ws.cell(row=1, column=c, value=h)
            if note:
                cid = '{' + str(uuid.uuid4()).upper() + '}'
                cm = Comment(legacy_text(note), 'tc=' + cid); cm.width = 320; cm.height = 160; cell.comment = cm
                threads.setdefault(index, []).append((cell.coordinate, cid, note))
            ws.column_dimensions[get_column_letter(c)].width = max(14, len(h) + 4)
        for r, row in enumerate(data, start=2):
            for c, (f, t) in enumerate(zip(row, line2), start=1):
                v = value(f, t)
                if v is None: continue
                cell = ws.cell(row=r, column=c)
                if isinstance(v, tuple) and v[0] == 'date':
                    cell.value = v[1]; cell.number_format = v[2]
                    if v[3]:
                        cols = precision.setdefault(name, {})
                        cols[headers[c - 1]] = max(cols.get(headers[c - 1], 0), v[3])
                elif isinstance(v, tuple):
                    cell.value = v[1]; cell.data_type = 's'
                    if v[0] == 'not-a-date':
                        reports.append(f'{name}!{cell.coordinate}: "{v[1]}" is not a date Excel can hold, so it was written as text.')
                else:
                    cell.value = v
                    if isinstance(v, str):
                        formula_types.setdefault(index, {})[cell.coordinate] = t
    base = out + '.base'; wb.save(base)
    NS = 'urn:pebblestream:psosf'
    parts = [f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<psosf:manifest xmlns:psosf="{NS}" format-version="1.1">'
             f'<psosf:json>{escape(manifest_text)}</psosf:json><psosf:column-types>{escape(json.dumps(types, ensure_ascii=False))}</psosf:column-types>'
             + (f'<psosf:date-precision>{escape(json.dumps(precision, ensure_ascii=False))}</psosf:date-precision>' if precision else '')
             + '</psosf:manifest>']
    if os.path.isdir(f'{src}/tests'):
        tests = []
        for t in sorted(os.listdir(f'{src}/tests')):
            d = f'{src}/tests/{t}'; x = f'<psosf:test name={quoteattr(t)}><psosf:json>{escape(open(f"{d}/test.json").read())}</psosf:json>'
            for kind, tag in (('inputs', 'input'), ('expected', 'expected')):
                if os.path.isdir(f'{d}/{kind}'):
                    for f in sorted(os.listdir(f'{d}/{kind}')):
                        x += f'<psosf:{tag} sheet={quoteattr(f[:-4])}>{escape(open(f"{d}/{kind}/{f}", newline="").read())}</psosf:{tag}>'
            tests.append(x + '</psosf:test>')
        parts.append(f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<psosf:tests xmlns:psosf="{NS}">{"".join(tests)}</psosf:tests>')
    ns = range(1, len(parts) + 1)
    now = datetime.datetime.now(datetime.timezone.utc).strftime('%Y-%m-%dT%H:%M:%S.00')
    person_xml = (f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<personList xmlns="{TC}" '
                  'xmlns:x="http://schemas.openxmlformats.org/spreadsheetml/2006/main">'
                  f'<person displayName="Pebble Stream" id="{PERSON}" userId="Pebble Stream" providerId="None"/></personList>')
    def thread_xml(items):
        body = ''.join(f'<threadedComment ref="{ref}" dT="{now}" personId="{PERSON}" id="{cid}"><text>{escape(text)}</text></threadedComment>'
                       for ref, cid, text in items)
        return f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<ThreadedComments xmlns="{TC}" xmlns:x="http://schemas.openxmlformats.org/spreadsheetml/2006/main">{body}</ThreadedComments>'

    zin = zipfile.ZipFile(base); zout = zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED)
    if 'xl/sharedStrings.xml' in zin.namelist():
        sys.exit('openpyxl wrote its own shared string table; this converter expects inline strings to move.')
    sheet_xml = {n: zin.read(n).decode() for n in zin.namelist() if re.fullmatch(r'xl/worksheets/sheet\d+\.xml', n)}
    sheet_xml, sst = excel_cells(sheet_xml, {f'xl/worksheets/sheet{i}.xml': t for i, t in formula_types.items()})
    for item in zin.infolist():
        data = zin.read(item.filename)
        if item.filename in sheet_xml:
            data = sheet_xml[item.filename].encode()
        if item.filename == '[Content_Types].xml':
            s = data.decode()
            if 'Extension="xml"' not in s:
                s = s.replace('<Default Extension="rels"', '<Default Extension="xml" ContentType="application/xml"/><Default Extension="rels"')
            data = s.replace('</Types>', (f'<Override PartName="/xl/sharedStrings.xml" ContentType="{SST_TYPE}"/>' if sst else '')
                             + ''.join(f'<Override PartName="/customXml/itemProps{n}.xml" ContentType="application/vnd.openxmlformats-officedocument.customXmlProperties+xml"/>' for n in ns)
                             + ''.join(f'<Override PartName="/xl/threadedComments/threadedComment{i}.xml" ContentType="application/vnd.ms-excel.threadedcomments+xml"/>' for i in threads)
                             + ('<Override PartName="/xl/persons/person.xml" ContentType="application/vnd.ms-excel.person+xml"/>' if threads else '')
                             + '</Types>').encode()
        if item.filename == 'xl/_rels/workbook.xml.rels':
            data = data.decode().replace('</Relationships>', (f'<Relationship Id="rIdPsosfSst" Type="{SST_REL}" Target="sharedStrings.xml"/>' if sst else '')
                                         + ''.join(f'<Relationship Id="rIdPsosf{n}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/customXml" Target="../customXml/item{n}.xml"/>' for n in ns)
                                         + ('<Relationship Id="rIdPsosfPerson" Type="http://schemas.microsoft.com/office/2017/10/relationships/person" Target="persons/person.xml"/>' if threads else '')
                                         + '</Relationships>').encode()
        m = re.fullmatch(r'xl/worksheets/_rels/sheet(\d+)\.xml\.rels', item.filename)
        if m and int(m.group(1)) in threads:
            i = int(m.group(1))
            data = data.decode().replace('</Relationships>', f'<Relationship Id="rIdPsosfThread" Type="http://schemas.microsoft.com/office/2017/10/relationships/threadedComment" Target="../threadedComments/threadedComment{i}.xml"/></Relationships>').encode()
        zout.writestr(item, data)
    if sst:
        zout.writestr('xl/sharedStrings.xml', sst)
    for n, xml in zip(ns, parts):
        zout.writestr(f'customXml/item{n}.xml', xml)
        zout.writestr(f'customXml/itemProps{n}.xml', f'<?xml version="1.0" encoding="UTF-8" standalone="no"?>\n<ds:datastoreItem ds:itemID="{{{str(uuid.uuid4()).upper()}}}" xmlns:ds="http://schemas.openxmlformats.org/officeDocument/2006/customXml"><ds:schemaRefs/></ds:datastoreItem>')
        zout.writestr(f'customXml/_rels/item{n}.xml.rels', f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/customXmlProps" Target="itemProps{n}.xml"/></Relationships>')
    for i, items in threads.items():
        zout.writestr(f'xl/threadedComments/threadedComment{i}.xml', thread_xml(items))
    if threads:
        zout.writestr('xl/persons/person.xml', person_xml)
    zout.close(); os.remove(base)
    return reports

def unpack(psosf, into):
    """A .psosf file's entries, written into a folder (names are checked to stay inside it)."""
    with zipfile.ZipFile(psosf) as z:
        for name in z.namelist():
            if name.endswith('/'): continue
            target = os.path.realpath(os.path.join(into, name))
            if not target.startswith(os.path.realpath(into) + os.sep):
                sys.exit(f'Refusing {name}: it would be written outside the folder.')
            os.makedirs(os.path.dirname(target), exist_ok=True)
            with open(target, 'wb') as f: f.write(z.read(name))

if __name__ == '__main__':
    if len(sys.argv) != 3: sys.exit('Usage: python3 psosf_to_xlsx.py MODEL OUT.xlsx   (MODEL: a folder or a .psosf file)')
    model, out = sys.argv[1], sys.argv[2]
    if os.path.isdir(model):
        reports = convert(model, out)
    else:
        with tempfile.TemporaryDirectory() as d:
            unpack(model, d); reports = convert(d, out)
    for line in reports: print(line, file=sys.stderr)
    print(f'Wrote {out}. Header annotations are threaded comments, as Zen expects.')
