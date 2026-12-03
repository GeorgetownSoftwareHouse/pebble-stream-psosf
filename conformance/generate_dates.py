# Copyright 2026 Georgetown Software House, Inc.
# SPDX-License-Identifier: Apache-2.0
"""Writes the date conversion cases into conformance/dates.json.

    python3 conformance/generate_dates.py      (bb conformance:generate-dates)

The expected results come from this script, written separately from the
library from the specification's rules, in exact rational arithmetic
(fractions.Fraction, whose float() is correctly rounded) and Python's own
calendar (datetime.date). Each case says what a converter must produce:

  to-serial   date (+ date-system)                       -> serial, number-format, fraction-digits
  to-date     serial (+ date-system, number-format,
              fraction-digits)                           -> date, rounded

or "error": the code a converter must refuse it with. The cases cover the
edges by hand and sweep the rest with a fixed random seed, so the file is
reproducible."""
import datetime, json, math, random, re
from fractions import Fraction as F

LAST = datetime.date(9999, 12, 31)


def day_serial(d, system):
    """A date's whole serial, or None outside the date system."""
    if system == 1900:
        if d < datetime.date(1900, 1, 1):
            return None
        n = (d - datetime.date(1899, 12, 30)).days
        return n - 1 if d < datetime.date(1900, 3, 1) else n  # Excel's 1900-02-29 is serial 60
    return (d - datetime.date(1904, 1, 1)).days if d >= datetime.date(1904, 1, 1) else None


def serial_day(n, system):
    if n > day_serial(LAST, system):
        return 'outside-excel'
    if system == 1900:
        if n < 1:
            return 'time-only'
        if n == 60:
            return 'fictitious-date'
        d = datetime.date(1899, 12, 31) + datetime.timedelta(n) if n < 60 else datetime.date(1899, 12, 30) + datetime.timedelta(n)
    else:
        d = datetime.date(1904, 1, 1) + datetime.timedelta(n)
    return d


FIELD = re.compile(r'([0-9]{4})-([0-9]{2})-([0-9]{2})(?:T([0-9]{2}):([0-9]{2}):([0-9]{2})(?:\.([0-9]{1,9}))?)?\Z')


def parse(s):
    m = FIELD.match(s)
    if not m:
        return None
    y, mo, d, h, mi, sec, frac = m.groups()
    try:
        day = datetime.date(int(y), int(mo), int(d))
    except ValueError:
        return None
    if h is None:
        return day, F(0), 0
    if int(h) > 23 or int(mi) > 59 or int(sec) > 59:
        return None
    frac = frac or ''
    seconds = int(h) * 3600 + int(mi) * 60 + int(sec) + (F(int(frac), 10 ** len(frac)) if frac else 0)
    return day, F(seconds), len(frac.rstrip('0'))


def write(day, seconds, digits):
    """A canonical field: no time at midnight, no trailing zeros."""
    if seconds == 0:
        return day.isoformat()
    whole = int(seconds)
    text = f'{day.isoformat()}T{whole // 3600:02d}:{whole % 3600 // 60:02d}:{whole % 60:02d}'
    frac = seconds - whole
    if frac:
        text += '.' + str(int(frac * 10 ** digits)).rjust(digits, '0').rstrip('0')
    return text


def to_serial(s, system):
    p = parse(s)
    if p is None:
        return {'error': 'not-a-date'}
    day, seconds, digits = p
    n = day_serial(day, system)
    if n is None or day > LAST:
        return {'error': 'outside-excel'}
    serial = float(F(n) + seconds / 86400)
    if serial >= day_serial(LAST, system) + 1:
        return {'error': 'outside-excel'}
    canonical = write(day, seconds, digits)
    fmt = 'yyyy-mm-dd' if 'T' not in canonical else 'yyyy-mm-dd hh:mm:ss' + ('.' + '0' * min(digits, 3) if digits else '')
    return {'serial': serial, 'number-format': fmt, 'fraction-digits': digits}


def format_digits(fmt):
    if not fmt:
        return 0
    f = re.sub(r'"[^"]*"', '', fmt)
    f = re.sub(r'\\.', '', f)
    f = re.sub(r'[_*].', '', f)
    f = re.sub(r'\[([hHmMsS]+)\]', r'\1', f)
    f = re.sub(r'\[[^\]]*\]', '', f)
    m = re.search(r'[sS]\.(0+)', f.split(';')[0])
    return len(m.group(1)) if m else 0


def to_date(v, system=1900, number_format=None, fraction_digits=0):
    if system not in (1900, 1904) or not 0 <= fraction_digits <= 9:
        return {'error': 'bad-option'}
    if v < 0 or v > 3e6:
        return {'error': 'not-a-date'}
    cap = min(9, max(fraction_digits, format_digits(number_format)))
    exact = F(v)
    whole = math.floor(exact)
    frac = exact - whole
    for k in range(cap + 1):
        units = math.floor(frac * 86400 * 10 ** k + F(1, 2))  # halves up
        n = whole
        if units == 86400 * 10 ** k:
            n, units = whole + 1, 0
        back = float(F(n) + F(units, 86400 * 10 ** k))
        if k == cap or back == v:
            break
    day = serial_day(n, system)
    if isinstance(day, str):
        return {'error': day}
    if day > LAST:
        return {'error': 'outside-excel'}
    return {'date': write(day, F(units, 10 ** k), k), 'rounded': back != v}


def case(kind, name, given, expect):
    return {'name': f'{kind}-{name}', 'kind': kind, **given, 'expect': expect}


def main():
    cases = []

    # ---- PSOSF to Excel: by hand -------------------------------------------------
    hand_serial = [
        ('date', '2026-10-25'), ('date-time', '2026-10-25T13:37:11'),
        ('midnight-is-the-date', '2026-10-25T00:00:00'), ('noon', '2026-10-25T12:00:00'),
        ('milliseconds', '2026-10-25T13:37:11.250'), ('one-decimal', '2026-10-25T13:37:11.5'),
        ('nanoseconds', '2026-10-25T13:37:11.123456789'), ('last-second', '2026-10-25T23:59:59'),
        ('first-day', '1900-01-01'), ('before-the-fictitious-day', '1900-02-28'),
        ('after-the-fictitious-day', '1900-03-01'), ('fictitious-day-is-not-a-date', '1900-02-29'),
        ('before-1900', '1899-12-31'), ('leap-day', '2024-02-29'), ('not-a-leap-day', '2100-02-29'),
        ('leap-century', '2000-02-29'), ('last-day', '9999-12-31'),
        ('last-millisecond', '9999-12-31T23:59:59.999'), ('rounds-past-the-last-day', '9999-12-31T23:59:59.999999999'),
        ('month-13', '2026-13-01'), ('day-0', '2026-01-00'), ('hour-24', '2026-10-25T24:00:00'),
        ('leap-second', '2026-12-31T23:59:60'), ('us-format', '10/25/2026'), ('no-seconds', '2026-10-25T13:37'),
        ('ten-decimals', '2026-10-25T13:37:11.1234567890'), ('time-zone', '2026-10-25T13:37:11Z'),
        ('space-separator', '2026-10-25 13:37:11'), ('two-digit-year', '26-10-25'), ('blank', ''),
    ]
    for name, s in hand_serial:
        cases.append(case('to-serial', name, {'date': s}, to_serial(s, 1900)))
    for name, s in [('1904-first-day', '1904-01-01'), ('1904-noon', '1904-01-01T12:00:00'),
                    ('1904-before-its-epoch', '1903-12-31'), ('1904-date', '2026-10-25'), ('1904-1900-02-28', '1900-02-28')]:
        cases.append(case('to-serial', name, {'date': s, 'date-system': 1904}, to_serial(s, 1904)))

    # ---- Excel to PSOSF: by hand --------------------------------------------------
    D = 46320  # 2026-10-25
    t = lambda h, m, s, extra=F(0): float(F(D) + (h * 3600 + m * 60 + s + extra) / 86400)
    hand_date = [
        ('whole-day-is-the-date', D * 1.0, {}),
        ('noon', D + 0.5, {}),
        ('rounds-to-the-second-by-default', t(13, 37, 11, F(4, 10)), {}),
        ('rounds-halves-up', float(F(D) + F(1, 256)), {}),                 # 00:05:37.5 exactly
        ('rounds-up-into-the-next-day', t(23, 59, 59, F(6, 10)), {}),
        ('rounds-down-to-midnight', t(0, 0, 0, F(4, 10)), {}),
        ('format-shows-milliseconds', t(13, 37, 11, F(25, 100)), {'number-format': 'yyyy-mm-dd hh:mm:ss.000'}),
        ('format-milliseconds-written-shortest', t(13, 37, 11, F(5, 10)), {'number-format': 'hh:mm:ss.000'}),
        ('format-elapsed-seconds', t(13, 37, 11, F(25, 100)), {'number-format': '[ss].00'}),
        ('format-quoted-text-is-not-seconds', t(13, 37, 11, F(25, 100)), {'number-format': '"ss.00" hh:mm:ss'}),
        ('format-first-section-only', t(13, 37, 11, F(25, 100)), {'number-format': 'hh:mm:ss;hh:mm:ss.00'}),
        ('format-date-only-keeps-the-time', t(13, 37, 11), {'number-format': 'mm/dd/yyyy'}),
        ('option-milliseconds', t(13, 37, 11, F(123456, 1000000)), {'fraction-digits': 3}),
        ('option-shortest-that-reads-back', t(13, 37, 11, F(25, 100)), {'fraction-digits': 9}),
        ('option-nine-digits', 46320.567891234, {'fraction-digits': 9}),
        ('option-beats-a-coarser-format', t(13, 37, 11, F(125, 1000)), {'fraction-digits': 3, 'number-format': 'hh:mm:ss.0'}),
        ('format-beats-a-coarser-option', t(13, 37, 11, F(125, 1000)), {'fraction-digits': 1, 'number-format': 'hh:mm:ss.000'}),
        ('serial-1', 1.0, {}), ('serial-59', 59.0, {}), ('serial-60-fictitious', 60.0, {}), ('serial-61', 61.0, {}),
        ('serial-59-late-evening', 59.75, {}),
        ('time-only', 0.5, {}), ('zero', 0.0, {}), ('negative', -1.0, {}),
        ('last-day', 2958465.0, {}), ('past-the-last-day', 2958466.0, {}),
        ('bad-fraction-digits', D * 1.0, {'fraction-digits': 10}),
        ('bad-date-system', D * 1.0, {'date-system': 1901}),
        ('1904-zero', 0.0, {'date-system': 1904}), ('1904-noon-on-its-epoch', 0.5, {'date-system': 1904}),
        ('1904-date', 44858.0, {'date-system': 1904}),
    ]
    for name, v, opts in hand_date:
        cases.append(case('to-date', name, {'serial': v, **opts},
                          to_date(v, opts.get('date-system', 1900), opts.get('number-format'), opts.get('fraction-digits', 0))))

    # ---- Sweeps: fields there and back, and arbitrary serials ----------------------
    rnd = random.Random(20261203)
    for i in range(300):
        system = 1900 if i % 4 else 1904
        day = datetime.date(1905, 1, 1) + datetime.timedelta(rnd.randrange((LAST - datetime.date(1905, 1, 1)).days))
        digits = i % 10
        s = day.isoformat()
        if i % 5:
            s += f'T{rnd.randrange(24):02d}:{rnd.randrange(60):02d}:{rnd.randrange(60):02d}'
            if digits:
                s += '.' + ''.join(str(rnd.randrange(10)) for _ in range(digits))
        r = to_serial(s, system)
        given = {'date': s} if system == 1900 else {'date': s, 'date-system': 1904}
        cases.append(case('to-serial', f'sweep-field-{i}', given, r))
        # and back, keeping the field's own precision: the canonical field again
        back_opts = {} if system == 1900 else {'date-system': 1904}
        if r.get('fraction-digits'):
            back_opts['fraction-digits'] = r['fraction-digits']
        cases.append(case('to-date', f'sweep-field-{i}-back', {'serial': r['serial'], **back_opts},
                          to_date(r['serial'], system, None, r.get('fraction-digits', 0))))
    for i in range(300):
        v = rnd.uniform(1, 2958466) if i % 3 else rnd.uniform(40000, 50000)
        k = i % 10
        given = {'serial': v} if k == 0 else {'serial': v, 'fraction-digits': k}
        cases.append(case('to-date', f'sweep-serial-{i}', given, to_date(v, 1900, None, k)))

    names = [c['name'] for c in cases]
    assert len(names) == len(set(names)), 'duplicate case names'
    with open('conformance/dates.json', 'w') as f:
        json.dump({'version': '1', 'cases': cases}, f, indent=2, ensure_ascii=False)
        f.write('\n')
    print(f'Wrote {len(cases)} date cases to conformance/dates.json.')


if __name__ == '__main__':
    main()
