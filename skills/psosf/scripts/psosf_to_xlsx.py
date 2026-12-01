#!/usr/bin/env python3
# Copyright 2026 Georgetown Software House, Inc.
# SPDX-License-Identifier: Apache-2.0
"""A PSOSF folder or .psosf file as an Excel workbook that Pebble Stream Zen opens as a model.

    python3 psosf_to_xlsx.py MODEL OUT.xlsx      MODEL: a folder or a .psosf file

Worksheets follow the manifest's order; headers are row 1; values are written as their
column's type; formulas lose the psosf: prefix. Each column's annotation (its PebbleScript
and comments) becomes a threaded comment on its header cell, which is what Zen expects;
Excel also keeps a legacy note for older versions. The manifest, column types and tests go
in custom XML parts, invisible in Excel and read by Zen. Needs openpyxl."""
import csv, datetime, io, json, os, re, sys, tempfile, uuid, zipfile
from xml.sax.saxutils import escape as xml_escape
from xml.sax.saxutils import escape, quoteattr
from openpyxl import Workbook
from openpyxl.comments import Comment
from openpyxl.utils import get_column_letter

TC = 'http://schemas.microsoft.com/office/spreadsheetml/2018/threadedcomments'
PERSON = '{' + str(uuid.uuid5(uuid.NAMESPACE_URL, 'https://www.pebblestream.com/zen')).upper() + '}'

def escape(s):
    return xml_escape(s)

def legacy_text(text):
    # What Excel writes in the legacy note behind a threaded comment.
    return ('[Threaded comment]\n\nYour version of Excel allows you to read this threaded comment; '
            'however, any edits to it will get removed if the file is opened in a newer version of Excel. '
            'Learn more: https://go.microsoft.com/fwlink/?linkid=870924\n\nComment:\n    ' + text)

def value(f, typ):
    if f == '': return None
    if f.startswith('psosf:'): return f[6:]
    if f.startswith("'"): return ('text', f[1:])
    if typ == 'number': return float(f) if any(c in f for c in '.eE') else int(f)
    if typ == 'boolean': return f.upper() == 'TRUE'
    return ('text', f)

def convert(src, out):
    manifest_text = open(f'{src}/manifest.json').read()
    manifest = json.loads(manifest_text)
    wb = Workbook(); wb.remove(wb.active); types = {}
    threads = {}   # sheet index (1-based) -> [(cell, id, text)]
    for index, name in enumerate(manifest['sheets'], start=1):
        rows = list(csv.reader(io.StringIO(open(f'{src}/{name}.csv', newline='').read())))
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
                if isinstance(v, tuple): cell.value = v[1]; cell.data_type = 's'
                else: cell.value = v
    base = out + '.base'; wb.save(base)
    NS = 'urn:pebblestream:psosf'
    parts = [f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<psosf:manifest xmlns:psosf="{NS}" format-version="1.1">'
             f'<psosf:json>{escape(manifest_text)}</psosf:json><psosf:column-types>{escape(json.dumps(types, ensure_ascii=False))}</psosf:column-types></psosf:manifest>']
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
    for item in zin.infolist():
        data = zin.read(item.filename)
        if item.filename == '[Content_Types].xml':
            s = data.decode()
            if 'Extension="xml"' not in s:
                s = s.replace('<Default Extension="rels"', '<Default Extension="xml" ContentType="application/xml"/><Default Extension="rels"')
            data = s.replace('</Types>', ''.join(f'<Override PartName="/customXml/itemProps{n}.xml" ContentType="application/vnd.openxmlformats-officedocument.customXmlProperties+xml"/>' for n in ns)
                             + ''.join(f'<Override PartName="/xl/threadedComments/threadedComment{i}.xml" ContentType="application/vnd.ms-excel.threadedcomments+xml"/>' for i in threads)
                             + ('<Override PartName="/xl/persons/person.xml" ContentType="application/vnd.ms-excel.person+xml"/>' if threads else '')
                             + '</Types>').encode()
        if item.filename == 'xl/_rels/workbook.xml.rels':
            data = data.decode().replace('</Relationships>', ''.join(f'<Relationship Id="rIdPsosf{n}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/customXml" Target="../customXml/item{n}.xml"/>' for n in ns)
                                         + ('<Relationship Id="rIdPsosfPerson" Type="http://schemas.microsoft.com/office/2017/10/relationships/person" Target="persons/person.xml"/>' if threads else '')
                                         + '</Relationships>').encode()
        m = re.fullmatch(r'xl/worksheets/_rels/sheet(\d+)\.xml\.rels', item.filename)
        if m and int(m.group(1)) in threads:
            i = int(m.group(1))
            data = data.decode().replace('</Relationships>', f'<Relationship Id="rIdPsosfThread" Type="http://schemas.microsoft.com/office/2017/10/relationships/threadedComment" Target="../threadedComments/threadedComment{i}.xml"/></Relationships>').encode()
        zout.writestr(item, data)
    for n, xml in zip(ns, parts):
        zout.writestr(f'customXml/item{n}.xml', xml)
        zout.writestr(f'customXml/itemProps{n}.xml', f'<?xml version="1.0" encoding="UTF-8" standalone="no"?>\n<ds:datastoreItem ds:itemID="{{{str(uuid.uuid4()).upper()}}}" xmlns:ds="http://schemas.openxmlformats.org/officeDocument/2006/customXml"><ds:schemaRefs/></ds:datastoreItem>')
        zout.writestr(f'customXml/_rels/item{n}.xml.rels', f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/customXmlProps" Target="itemProps{n}.xml"/></Relationships>')
    for i, items in threads.items():
        zout.writestr(f'xl/threadedComments/threadedComment{i}.xml', thread_xml(items))
    if threads:
        zout.writestr('xl/persons/person.xml', person_xml)
    zout.close(); os.remove(base)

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
        convert(model, out)
    else:
        with tempfile.TemporaryDirectory() as d:
            unpack(model, d); convert(d, out)
    print(f'Wrote {out}. Header annotations are threaded comments, as Zen expects.')
