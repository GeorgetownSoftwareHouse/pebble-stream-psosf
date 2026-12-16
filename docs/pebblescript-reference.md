---
title: PebbleScript Reference
excerpt: How PebbleScript directives work, drag-down templates, the rules every worksheet must follow, spreadsheet fragments, the text and JSON notations, every directive, and authoring practices.
---

# PebbleScript Reference

PebbleScript directives turn a spreadsheet into governed, executable logic. This reference covers how directives work and how a worksheet is computed, the rules every worksheet must follow, how a spreadsheet decomposes into fragments, the two notations directives are written in, every directive, and practices for building worksheets.

## Two notations

Directives are written in textual PebbleScript, in Excel header notes and PSOSF files. PebbleScript JSON Notation is the same language in a structured form, for AI agents and tools.

Every directive in JSON Notation corresponds to exactly one directive in textual PebbleScript, and each can be converted to the other mechanically.

The two forms have different jobs:

| Form | Used for |
|---|---|
| **JSON Notation** | Inference and tool calls: an agent proposing, reviewing or editing directives, and APIs that accept directives as structured data. |
| **Textual PebbleScript** | Storage: Excel header notes and line 1 of [PSOSF](https://docs.pebblestream.com/docs/pebble-stream-open-spreadsheet-format) worksheet files. |

JSON Notation is never written to a PSOSF archive or an Excel workbook. A tool that receives JSON Notation converts it to textual PebbleScript before writing.

Why a second form? Textual PebbleScript passes arguments by position. In `pebblestream:join("Rates", "id", "rate-id", "date", "rate-date")`, nothing but position says which values pair up. JSON Notation names every argument and groups repeated ones, so the same directive can be validated exactly with JSON Schema and is harder for an agent to get wrong.

---

## PebbleScript is declarative

PebbleScript describes what a worksheet is, not a sequence of steps to perform. Where a directive is written, and in what order, has no effect on when it runs: the same directives produce the same result whether they appear in one annotation or spread across several columns, and in any order.

Transformative directives on a worksheet always run in this fixed order:

1. [from](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#from)
2. [cartesian-product](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#cartesian-product)
3. [join](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#join)
4. [outer-join](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#outer-join)
5. [filter](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#filter)
6. [sort](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#sort)
7. [group](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#group), together with the directives that run within it:
   [sum](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#sum),
   [ratio](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#ratio),
   [mult](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#mult),
   [equal](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#equal),
   [yield](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#yield),
   [npv](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#npv),
   [pivot](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#pivot) and
   [regex](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#regex). The order among these does not matter. They may read the same column, but no two may write to the same column. `pivot` cannot be combined with any of the others.
8. [group-unique](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#group-unique) (deprecated)
9. [group-sum](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#group-sum) (deprecated)
10. [group-ratio](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#group-ratio) (deprecated)
11. [header-map](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#header-map)
12. [split](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#split) (deprecated)
13. [prune](https://github.com/GeorgetownSoftwareHouse/pebble-stream-documentation#prune), which always runs last

A worksheet with [`time-series`](#time-series) takes its rows from the Pebble Stream Data Service instead of from another worksheet, in place of `from`.

All transformative directives run before the worksheet's formulas. A worksheet is computed in three stages:

1. The transformative directives run, in the order above.
2. The generated columns are calculated for every row from the worksheet's [drag-down template](#drag-down-templates).
3. Annotative directives that check cell values run on the completed worksheet.

For example, on a worksheet with `join`, `filter` and `group`, rows are joined first, then filtered, then grouped, however the three are written. So a filter can test a column brought in by the join, but it always sees rows before they are grouped and cannot test a group's total. To remove groups by their total, use `prune`, which runs after grouping: `pebblestream:prune("total", ">=0")` keeps only groups with a non-negative total. Neither `filter` nor `prune` can test a formula column, since both run before formulas are calculated; to remove rows by a formula's result, compute it on one worksheet and filter on a second worksheet that reads from it.

After the transformative directives run, the drag-down template fills every generated column for every transformed row automatically. This is implied by the design; don't write `match-rows` to get it. An explicit `match-rows` cannot be combined with a transformative directive on the same worksheet.

Annotative directives that check cell values, such as `fail`, `warn`, `not-blank`, `unique` and `allowed-values`, run on the completed worksheet, after its transformative directives.

`fail` and `warn` are evaluated on formula cells. They annotate a formula column and test that column's formulas after the formulas have been filled down to the transformed rows. They never check a cell produced directly by a transformative directive. To check a value a transformative directive produces, such as a group's total, add a formula column that tests it and put `fail` or `warn` on that column:

| | A | B | C |
|---|---|---|---|
| **Note** | `pebblestream:from("Accounts")`<br>`pebblestream:group("type")`<br>`pebblestream:sum("amount", "total")` | | `pebblestream:fail` |
| **1** | **type** | **total** | **total is negative** |
| **2** | | | `=B2<0` |

`type` and `total` are produced by the group step; `total is negative` is a formula, filled down to one row per group, and `fail` stops the run for any group whose total is negative.

Annotative directives that do not check cell values, such as `hint`, `out` and the template directives, have no order. A worksheet may have `fail` and `warn` on as many columns as it needs.

When writing JSON Notation, order directives in the sequence above for readability. The order of items in an annotation array preserves where comments sit; it never changes what the worksheet computes.

The position of the remaining transformative directives in this order will be documented as it is confirmed.

### Drag-down templates

In a spreadsheet, a column of formulas is usually written once and dragged down. Pebble Stream works the same way: it finds the rows that define a worksheet's generated columns, its **drag-down template**, and computes every row of the worksheet from them, however many rows the data produces. (Drag-down templates are unrelated to the templating directives, which pull irregular data into rectangular worksheets and push rectangular data into irregular ones.)

**Which columns take part.** Every generated column: every column the worksheet's directives do not fill. Transformed columns are filled by the directives and do not take part. A generated column usually holds formulas, but it may hold plain values, including blanks; a value is part of the template like a formula.

**Finding the template.**

1. Each row is compared with the row above it, cell by cell across the generated columns.
2. Differences that come only from the natural change of relative references when a row is dragged down are ignored: `=B2*C2` in one row and `=B3*C3` in the next are the same formula.
3. The leading rows that differ from one another are all part of the template.
4. The first row that does not differ from the row below it is the **last template row**.
5. Only the first 100 rows are examined. If no row repeats within them, the last row examined is the last template row.

**Applying the template.**

- The rows before the last template row are used as they are.
- The last template row is dragged down for every remaining row: its formulas with their relative references adjusted row by row, and its plain values, blanks included, repeated as they are.
- Rows after the last template row in the workbook are ignored. They may hold sample values, or formulas copied down for convenience; neither affects the result.

**One formula row.** The most common case: a header, then rows whose formulas are the same apart from their relative references. The first formula row repeats, so it is the last template row.

| Row | Generated column `Net Incurred` |
| --- | --- |
| 1 | header |
| 2 | `=H2-J2` |
| 3 | `=H3-J3` (same as row 2) |

The template is row 2.

**An opening row, then a repeating row.** A roll-forward whose first row starts from an opening balance and whose later rows build on the row above. Row 2 differs from row 3, and row 3 repeats, so rows 2 and 3 form the template and row 3 is dragged down.

| Row | Generated column `Closing Balance` |
| --- | --- |
| 1 | header |
| 2 | `=C2+D2` (opening balance plus movement) |
| 3 | `=E2+D3` (previous closing balance plus movement) |
| 4 | `=E3+D4` (same as row 3) |

The template is rows 2 and 3.

### Declared columns determine the result

A worksheet's headers determine which columns appear after its transformation. A column from the source worksheet appears in the result only if the worksheet declares it as a header; any other source column is left out. The one requirement is that every column a transformative directive writes to must be declared.

In the `fail` example above, `total` must be declared because `sum` writes to it. `type`, the grouping column, is not a target, so it may be left out; include it when consumers of the output need to know which group each row belongs to. The same holds for `header-map`: each new header it writes must be declared, while source columns it does not touch are optional.

For example, take two worksheets with two columns each:

| fund | manager |
|---|---|
| Fund A | Lee |
| Fund B | Okafor |

| period | end date |
|---|---|
| Q1 | 2026-03-31 |
| Q2 | 2026-06-30 |

A worksheet that takes their cartesian product can declare just one of the four columns:

| | A |
|---|---|
| **Note** | `pebblestream:from("Funds")`<br>`pebblestream:cartesian-product("Periods")` |
| **1** | **fund** |

Its result is the single `fund` column. The rows are still the full product, one per fund and period, so `Fund A` and `Fund B` each appear twice. Leaving columns out changes which columns appear, not how many rows there are.

---

## Rules every worksheet must follow

These rules apply to every worksheet that uses PebbleScript directives, whichever notation they are written in. Pebble Stream's validation reports each rule a worksheet breaks, naming the worksheet and the column. For advice on following them, see [Authoring practices](#authoring-practices).

The key words **MUST**, **MUST NOT**, **SHOULD**, **SHOULD NOT** and **MAY** are used as described in [RFC 2119](https://www.rfc-editor.org/rfc/rfc2119).

### Columns

In a worksheet that uses a transformative directive, every column is either transformed or generated.

- A **transformed column** is created by a transformation directive: `from` brings over the source worksheet's rows, `join` and `outer-join` add the joined worksheet's columns, `group` and its sub-directives produce the grouped rows and their values, `header-map` renames columns, and `time-series` fills `path`, `field`, `raw` and `value`. A transformed column **MUST NOT** contain formulas or references. In a workbook it **MAY** hold sample data for authoring and testing; Pebble Stream replaces it with the directive's result at run time.
- A **generated column** is every column the directives do not fill. It usually holds formulas, but it **MAY** hold plain values or blanks. Its rows are produced from the worksheet's [drag-down template](#drag-down-templates), after the transformative directives run or when rows are produced by `match-rows`, `generate-rows` or `stop`; a value in the last template row is repeated in every row, and a blank stays blank.
- A directive fills a column only when the column's header matches a header in its source, or the directive writes that column. Headers match without regard to case, so a generated column named `Loc Eff` is filled from a source column `LOC Eff`, and its formula is lost. Give generated columns names that no source worksheet uses, in any case.

Validation reports a formula in a transformed column as: *cell 'Sheet'!A2 has a formula, but its column is generated by directives.*

### Input worksheets

An **input worksheet** is one whose rows no directive produces (it has no transformative, generative or data directive) and whose formulas refer to no other worksheet. Its values come from the caller at run time, or it is a reference table; either way, **none of its cells is calculated**.

- An input worksheet **MUST NOT** contain formulas. They would never run, though Excel shows their results, so a model can look right in Excel and compute nothing in Pebble Stream. A formula that refers to no other worksheet doesn't make a worksheet calculate: a worksheet whose only cell is `=0` is an input worksheet, so write the value `0` instead.
- An input worksheet **MUST NOT** carry `fail` or `warn`, which test formula cells.
- An input worksheet **SHOULD** carry the checks that test data, such as `not-blank`, `unique` and `allowed-values`, which catch bad input before any calculation runs.

Calculate on a separate worksheet that reads the input with `from`. A worksheet that holds the data and also calculates on it does neither: the data arrives, and the calculation never happens.

```
Funds            (input: data only, with not-blank and allowed-values)
Fund Fees        pebblestream:from("Funds"), a fee formula, and fail on a formula column
Family Fees      pebblestream:from("Fund Fees"), pebblestream:group("Fund Family")
```

Ignored and `do-not-compile` worksheets aren't compiled at all, so these rules don't apply to them.

Validation reports a formula on an input worksheet as: *"Funds" is an input worksheet, so its cells are never calculated: the formulas in column "Annual Fee ($)" would never run.*

### Formula references

Pebble Stream creates worksheets in dependency order: a worksheet is created after every worksheet it depends on. A worksheet depends on the worksheets its directives read (`from`, `cartesian-product`, `join`, `outer-join`, `match-rows`), and on every worksheet its formulas refer to. A reference or range to another worksheet is itself a dependency, which makes that worksheet be created first.

- A formula **MAY** refer to any column, cell or range of any worksheet, including its own.
- Together, directives and formula references **MUST NOT** form a cycle: no worksheet may depend on itself, directly or through other worksheets. A formula that refers to a worksheet which depends on the formula's own worksheet closes a cycle.

### Headers

- Directive arguments that name columns **MUST** match the header text exactly, including units. If the header is `Average Net Assets ($)`, the argument is `"Average Net Assets ($)"`, not `"Average Net Assets"`.
- Group sub-directives **MUST** name the source column, as it is before any renaming. `header-map`, which takes any number of source and target pairs, then renames columns for the worksheet. A renamed column is still a transformed column.

```
pebblestream:from(FundExpensesShared)
pebblestream:group("Fund ID")
pebblestream:sum("Annual Amount ($)")
pebblestream:header-map("Annual Amount ($)", "Total Shared Expense ($)")
```

### How often a directive may appear

- These directives **MUST NOT** appear more than once on a worksheet: `from`, `cartesian-product`, `join`, `outer-join`, `group`, `sort`, `header-map`, `paths`, `apportion`, `relieve`, `expand`, `generate-rows`, `match-rows`, `template-name`, `workflow-filter` and `time-series`.
- A worksheet **MUST NOT** contain more than one join: it has one `join` or one `outer-join`, never both.
- A worksheet with `time-series` **MUST NOT** contain any other directive that fills its rows: `from`, `join`, `outer-join`, `cartesian-product`, `generate-rows`, `match-rows`, `template-name`, or a connector verb.
- These directives **MUST NOT** appear on more than one worksheet of a spreadsheet, nor more than once: `workflow-all`, `workflow-each`, `workflow-group` and `workflow-iterate`. `workflow-group` annotates every column of the group key on its one worksheet.
- Directives that write a column **MAY** repeat, but each **MUST** write a different column. These are the group sub-directives (including `pivot`, `yield`, `npv` and `balance`, which require `group`) and `paths-operation`.
- `pivot` **MUST NOT** be combined with any other group sub-directive. Pivots that share a category column **MUST** pull from the same value column.

### Grouping behavior

- `group` coalesces each group into one row. `coalesce` is therefore redundant: it remains accepted so existing worksheets compile, and **SHOULD NOT** be used in new worksheets.
- `ratio` and `balance` are the group sub-directives that keep every row of the group: `ratio` gives each row its share of the group's total, and `balance` gives each row its balanced amount. Their results are never coalesced.
- `expand` makes `group` return every row of each group, with the group's computed values repeated on each row.
- `group-sum`, `group-ratio` and `group-unique` are deprecated and **SHOULD** be replaced:

| Deprecated | Replacement |
| --- | --- |
| `group-sum("Fund ID", "Annual Amount ($)")` | `group("Fund ID")` and `sum("Annual Amount ($)")` |
| `group-ratio("Fund ID", "Average Net Assets ($)")` | `group("Fund ID")` and `ratio("Average Net Assets ($)")` |
| `group-unique("Fund ID", "Fund Name")` | `group("Fund ID", "Fund Name")` |

### Validation directives

- `not-blank`, `unique` and `allowed-values` **MUST** be placed on the column they check.
- `allowed-values` has no keyword for an empty cell: `"blank"` **MUST NOT** be used as one. To require a value, use `not-blank`. Ranges are written as comparisons, such as `pebblestream:allowed-values(">=0")` for a column that cannot be negative.
- `fail` and `warn` evaluate formula cells on the completed worksheet, and **MUST** be placed on a generated column whose formula is `TRUE` when something is wrong. A run stops on `fail`, and continues with a warning on `warn`.

### Ignored worksheets

`ignore` **MUST** be applied only to an isolated worksheet: one that no formula or directive connects to the rest of the spreadsheet, in either direction.

---

## Spreadsheet fragments

A Pebble Stream spreadsheet is a collection of **fragments**. A fragment is one worksheet together with the worksheets it depends on directly. Fragments are the unit in which a spreadsheet can be built, computed and tested independently, by people or by agents.

### What a fragment is

A fragment has exactly one **output worksheet** and zero or more **input worksheets**: the output worksheet's direct dependencies. Worksheet *B* is a direct dependency of worksheet *A* when *A* uses *B* without going through another worksheet:

- **through directives:** a directive on *A* names *B*, for example `pebblestream:from(B)`, `pebblestream:join(B, …)` or `pebblestream:outer-join(B, …)`;
- **through formulas:** a formula on *A* refers to a column, cell or range of *B*, for example a lookup into a reference table.

Within a fragment, every input worksheet is treated as already computed. It supplies values only; any formulas or directives it has belong to its own fragment. A worksheet with no dependencies, such as an input of the spreadsheet or a reference table, forms a fragment with no input worksheets.

### Decomposing a spreadsheet

Every spreadsheet decomposes into fragments, one per worksheet: each worksheet, with its direct dependencies from its directives and its formulas' references, forms its fragment. Because the dependency graph has no cycles, the fragments can be placed in dependency order, so that every fragment's input worksheets are outputs of fragments earlier in the order, or inputs of the spreadsheet. A worksheet can be an input to many fragments, but is the output of exactly one.

For example, a `ClaimCession` worksheet defined by:

```
pebblestream:from(Claims)
pebblestream:join(Treaties, "Line of Business", "Line of Business")
```

forms a fragment with `ClaimCession` as its output worksheet and `Claims` and `Treaties` as its inputs. A `LossesByLine` worksheet defined by `pebblestream:from(ClaimCession)` with `group` and `sum` forms another fragment, whose single input, `ClaimCession`, supplies values only.

### Computing a fragment

A fragment is computed exactly as its output worksheet would be within the whole spreadsheet:

1. **Transformation.** The output worksheet's transformative directives run against the input worksheets, producing the rows and the transformed columns.
2. **Generation.** The generated columns are calculated for every row from the worksheet's drag-down template, including formulas that refer to input worksheets.
3. **Checks.** The output worksheet's validation directives run, including `fail` and `warn`.

Given the same input values, computing a fragment produces the same output worksheet as computing the whole spreadsheet. A spreadsheet can therefore be built and tested fragment by fragment, and assembled with confidence.

Computing a fragment returns the output worksheet's rows and values, the result of every `fail` and `warn` check, and any issues found, each with its worksheet, cell, rule, severity and message. When expected outputs are supplied, it also returns the differences between the computed and expected values. A reference to a worksheet the fragment does not include is reported as an issue, so a missing direct dependency is found at once.

A fragment is carried as a PSOSF archive; see [Fragment archives](https://docs.pebblestream.com/docs/pebble-stream-open-spreadsheet-format#fragment-archives) in the PSOSF specification.

### Rules checked on the whole spreadsheet

Some rules concern the spreadsheet as a whole, and are checked when the assembled spreadsheet is validated rather than when a fragment is computed:

- the dependency graph has no cycles;
- worksheet names are unique;
- the outputs: inferred, or exactly the worksheets marked `pebblestream:out` when any is;
- process directives such as `pebblestream:ignore` and `pebblestream:do-not-compile`;
- workflow directives (`pebblestream:workflow-*`), which apply once per spreadsheet.

---

## Directives in JSON Notation

A directive is a JSON object. The `directive` key names it, without the `pebblestream:` prefix. Every other key is an argument.

```
pebblestream:join("Rates", "id", "rate-id", "date", "rate-date")
```

```json
{
  "directive": "join",
  "sheet": "Rates",
  "on": [
    {"column": "id", "source-column": "rate-id"},
    {"column": "date", "source-column": "rate-date"}
  ]
}
```

Rules:

- Keys are lowercase and hyphenated.
- Each directive accepts only the keys listed for it in the [catalog](#directive-catalog). Unknown keys are an error.
- An argument repeated in text (such as the sheets in `from`) is a JSON array. A repeated group of arguments (such as the column pairs in `join`) is an array of objects.
- An optional argument is omitted when absent. It is never `null`.
- Header names, sheet names and other text are JSON strings. Numbers are JSON numbers.
- Any argument may instead be a [cell reference](#cell-references).

## Cell references

Any argument can be a cell reference instead of a literal value. In JSON Notation a reference is an object with a single `ref` key holding the reference in Excel's A1 notation:

```
pebblestream:filter("amount", ">0", "fund", Inputs!B2)
pebblestream:generate-rows("'Run Settings'!$B$1")
```

```json
{"directive": "filter",
 "conditions": [{"column": "amount", "predicate": ">0"},
                {"column": "fund", "predicate": {"ref": "Inputs!B2"}}]}

{"directive": "generate-rows", "count": {"ref": "'Run Settings'!$B$1"}}
```

The object form keeps a reference distinct from a string that happens to look like one: `{"ref": "Inputs!B2"}` is a reference, while `"Inputs!B2"` is the literal text `Inputs!B2`.

In text, a reference is usually written without quotes. The exception is `generate-rows`, whose count is written inside quotes when it is a reference, as above; see [generate-rows](#generate-rows).

Rules:

- `ref` holds one cell, always qualified by its worksheet's name, and optionally absolute (`Inputs!B2`, `Inputs!$B$2`). A sheet name containing spaces or punctuation is enclosed in single quotes, with any single quote inside it doubled, as in Excel. Without a worksheet name, text such as `B2` is not a reference; it is read as a name.
- A reference can stand anywhere a literal can, including inside arrays (`{"directive": "from", "sheets": [{"ref": "Setup!A2"}, "Accounts"]}`) and inside repeated groups.
- In the catalog's key tables, each key's type describes the literal it accepts. Every key also accepts a reference.

## Annotations

An annotation is the full content of one column's header note: directives and free-form comments, in order. In JSON Notation it is an array whose items are either a directive object or a comment object.

```
Totals of all ledger balances, by account type.
pebblestream:from("Accounts")
pebblestream:group("type")
pebblestream:sum("amount")
Rebuilt nightly from the general ledger extract.
```

```json
[
  {"comment": "Totals of all ledger balances, by account type."},
  {"directive": "from", "sheets": ["Accounts"]},
  {"directive": "group", "columns": ["type"]},
  {"directive": "sum", "column": "amount"},
  {"comment": "Rebuilt nightly from the general ledger extract."}
]
```

A comment object holds exactly one line of text. Its text must not contain a line break, and must not begin (after leading whitespace) with `pebblestream:`, since that line would be read back as a directive.

An empty annotation is an empty array.

---

## Converting between JSON and text

### JSON to text

Each item becomes one line, in order. A comment item becomes its text. A directive item becomes:

1. `pebblestream:` followed by the directive name.
2. If the directive has no arguments present, nothing more. This is the bare form, e.g. `pebblestream:unique`.
3. Otherwise, the arguments in the directive's positional order, separated by `, ` and enclosed in parentheses. Repeated groups are flattened in array order, and an absent optional argument is left out.
4. Strings are enclosed in double quotes; numbers are written without quotes; cell references are written without quotes, exactly as held in `ref`. A column predicate is written as its quoted operator, `&`, and the quoted header (`"<="&"Balance"`). A sort order on a `sort` column is written as its `:asc` or `:desc` suffix.

The colon form (`pebblestream:name:a:b`, with arguments separated by colons) is deprecated and is never produced.

### Text to JSON

A converter accepts every form textual PebbleScript allows: bare, parentheses, and the deprecated colon form. Which form was used is not recorded in JSON Notation.

A quoted argument becomes a string. A worksheet or column name that contains no space may also be written without quotes (`pebblestream:from(Accounts)`), and becomes the same string. An unquoted number becomes a number, an unquoted cell reference becomes a `{"ref": ...}` object, and an operator joined to a header with `&` becomes a column predicate object.

### Quotes and backslashes in text

Inside a quoted string argument:

- A quote is written as two quotes, as in an Excel formula: `"12"" pipe"` is `12" pipe`. A backslash before the quote also works: `"12\" pipe"`.
- A backslash escapes the character after it, so a literal backslash is written as two: `"C:\\data"` is `C:\data`.
- A quote that is neither doubled nor escaped makes the directive invalid.

A backslash before any other character is removed, so `"C:\data"` reads as `C:data`. Because that is rarely what was meant, the compiler warns whenever it happens.

When converting JSON to text, a string is written with its quotes doubled and its backslashes doubled, so it always reads back exactly and never draws the warning. A name written without quotes must contain no space; quote any name that contains punctuation.

### Round trips

- **JSON → text → JSON** returns the same JSON, apart from key order.
- **Text → JSON → text** returns the same directives, in canonical form: a directive written with the colon form comes back with parentheses, and `pebblestream:unique()` comes back as `pebblestream:unique`.

Because the second round trip normalizes the text, converters that move annotations between PSOSF and Excel copy the text verbatim and never pass it through JSON Notation. Normalization happens only when an agent's JSON is written as new text.

### Converters

The official libraries convert in both directions, following the rules above:

| Where | Text to JSON | JSON to text |
|---|---|---|
| Command line | `bb notation to-json FILE` | `bb notation to-text FILE.json` |
| Clojure (`pebblestream.directives.notation`) | `text->notation` | `notation->text` |
| JavaScript (`@pebblestream/psosf`) | `textToNotation` | `notationToText` |
| Python | `psosf.text_to_notation` | `psosf.notation_to_text` |
| Java | `Psosf.textToNotation` | `Psosf.notationToText` |
| .NET | `Psosf.TextToNotation` | `Psosf.NotationToText` |
| C | `psosf_text_to_notation_json` | `psosf_notation_to_text_json` |
| The PSOSF agent skill | `node psosf.mjs to-json FILE` | `node psosf.mjs to-text FILE.json` |

Text to JSON takes a whole annotation, one item per line, and returns `{"ok": true, "notation": [...], "warnings": [...]}`; every warning and error names its line. JSON to text takes one item or an array and returns `{"ok": true, "text": "..."}`; an error names the array index of the item it is about. A converter refuses anything it can't convert exactly, rather than guessing: an unknown directive or key, a missing argument, a value of the wrong type, `null`, an empty array, a cell reference without its worksheet, a worksheet name Excel doesn't allow (1 to 31 characters, none of `\ / ? * [ ] :`), a number it can't write so that every platform reads it back exactly (an integer beyond ±9,007,199,254,740,991, the largest JavaScript holds exactly; text to JSON refuses such an integer too), and a deprecated directive that has no JSON Notation (the error says what to write instead).

Numbers are written in plain decimal, never with an exponent: `0.0001`, not `1E-4`. The JSON Schema for JSON Notation is `schema/pebblescript-json-notation-v1.schema.json` (also `bb notation schema`, and `notationSchema()` and its equivalents in every language). It is generated from the converter, so the two always agree. `conformance/notation.json` holds the cases every converter must reproduce in both directions; most of them are the examples in this reference.

---

## Directive catalog

Each entry shows the textual form and its JSON Notation, followed by the directive's keys in positional order.

Argument names marked *provisional* are placeholders. The directive's arguments are positional in text, and their meanings have not yet been named; the names will change before this notation is final.

### Sources

#### from

```
pebblestream:from("Accounts", "Adjustments")
```
```json
{"directive": "from", "sheets": ["Accounts", "Adjustments"]}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `sheets` | array of sheet names, at least one, distinct | Yes | All arguments |

#### cartesian-product

```
pebblestream:cartesian-product("Funds", "Periods")
```
```json
{"directive": "cartesian-product", "sheets": ["Funds", "Periods"]}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `sheets` | array of sheet names, at least one, distinct | Yes | All arguments |

#### join and outer-join

`join` combines each row of the `from` worksheet with the matching rows of another worksheet (an inner join); `outer-join` also keeps rows that have no match. Rows match on the column pairs given in `on`. When `on` is omitted, they match on every header the two worksheets have in common. A worksheet may contain only one join: one `join` or one `outer-join`, never both.

```
pebblestream:join("Orders")
pebblestream:join("Taxable", "From", "Account From", "To", "Account To")
```
```json
{"directive": "join", "sheet": "Orders"}

{"directive": "join", "sheet": "Taxable",
 "on": [{"column": "From", "source-column": "Account From"},
        {"column": "To", "source-column": "Account To"}]}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `sheet` | sheet name | Yes | 1 |
| `on` | array of pairs | No; when omitted, rows match on the headers both worksheets share | 2 onward, two per pair |
| `on[].column` | header on the `from` worksheet | Yes | First of each pair |
| `on[].source-column` | header on `sheet` | Yes | Second of each pair |

`outer-join` has the same keys.

### Selecting, ordering and renaming rows

#### filter and prune

`filter` keeps only the rows that meet every one of its conditions. To keep rows that meet any of several sets of conditions, write one `filter` per set: separate `filter` directives on a worksheet are combined with OR.

A condition tests one column against a predicate:

- A literal predicate compares the column with a value: `">0"`, `"<60"`, or `"blue"` for equality.
- A column predicate compares the column with another column in the same row. In text it joins an operator to a quoted header with `&`, as in `"<="&"Balance"`; in JSON it is an object with `operator` and `column`.
- A condition with no predicate keeps rows where the column's value is `TRUE`. It must be the directive's only condition.

Zen does not support `?` as a literal predicate value, alone or after an operator (`"?"`, `"<>?"`), and the check reports it as `unsupported-filter-value`. To keep rows by a test that a literal predicate can't express, add a `boolean` column whose formula is `TRUE` for the rows to keep, and filter on that column with no predicate.

```
pebblestream:filter("Active")
pebblestream:filter("Amount", ">0", "Color", "blue", "Amount", "<="&"Balance")
```
```json
{"directive": "filter", "conditions": [{"column": "Active"}]}

{"directive": "filter",
 "conditions": [{"column": "Amount", "predicate": ">0"},
                {"column": "Color", "predicate": "blue"},
                {"column": "Amount", "predicate": {"operator": "<=", "column": "Balance"}}]}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `conditions` | array, at least one | Yes | All arguments, two per condition |
| `conditions[].column` | header | Yes | First of each pair |
| `conditions[].predicate` | literal predicate (text), or column predicate (object) | No, only when it is the sole condition | Second of each pair |
| `conditions[].predicate.operator` | `=`, `<>`, `<`, `<=`, `>` or `>=` | Yes, in a column predicate | Before the `&` |
| `conditions[].predicate.column` | header on the same worksheet | Yes, in a column predicate | After the `&` |

`prune` has the same keys and works the same way as `filter`, but always runs last, after every other transformative directive and before formulas are calculated. Use `filter` to remove rows before they are joined or grouped, and `prune` to remove rows from the transformed result, for example groups whose total fails a test.

#### sort

Columns are sorted in the order given: by the first column, then by the second within it, and so on. Each column sorts ascending unless it carries the `:desc` suffix; `:asc` may be written explicitly.

```
pebblestream:sort("Last", "First", "Date":desc)
```
```json
{"directive": "sort",
 "columns": [{"column": "Last"},
             {"column": "First"},
             {"column": "Date", "order": "desc"}]}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `columns` | array of sort columns, at least one, distinct headers | Yes | All arguments, in sort priority order |
| `columns[].column` | header | Yes | The quoted header |
| `columns[].order` | `"asc"` or `"desc"` | No; ascending when omitted | The `:asc` or `:desc` suffix |

An `order` key is written as a suffix only when present, so `{"column": "Date", "order": "asc"}` becomes `"Date":asc` and `{"column": "Date"}` becomes `"Date"`. Both sort ascending, and each round-trips to itself.

#### header-map

```
pebblestream:header-map("Acct No", "account", "Bal", "amount")
```
```json
{"directive": "header-map",
 "mappings": [{"column": "Acct No", "new-column": "account"},
              {"column": "Bal", "new-column": "amount"}]}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `mappings` | array, at least one | Yes | All arguments, two per mapping |
| `mappings[].column` | existing header | Yes | First of each pair |
| `mappings[].new-column` | new header | Yes | Second of each pair |

A new name **MUST NOT** be a name the worksheet already uses: a column its sources bring in that is not itself renamed, a column another directive writes, or another mapping's new name. Names are compared without regard to case. The worksheet would otherwise have two columns of one name, and the check reports `header-map-duplicate`. To swap two names, rename both columns in the same `header-map`.

### Grouping

#### group

`group` collapses the worksheet's rows into one row per group: one row for each distinct combination of values in the grouping columns. Groups appear in the order their first row appears, the same way every time. The directives that run within `group`, such as `sum`, compute a value for each group.

Three directives keep the group's rows instead of collapsing them: the sub-directives `ratio` and [`balance`](#balance), whose results are never coalesced, and [`expand`](#expand), which returns every row of each group alongside its computed values.

```
pebblestream:group("fund", "type")
```
```json
{"directive": "group", "columns": ["fund", "type"]}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `columns` | array of headers, at least one, distinct | Yes | All arguments |

#### group-unique, group-sum and group-ratio (deprecated)

These directives are deprecated. Existing worksheets that contain them still compile, but new worksheets should use `group` with a sub-directive instead:

| Deprecated | Replacement |
| --- | --- |
| `group-sum("Fund ID", "Annual Amount ($)")` | `group("Fund ID")` and `sum("Annual Amount ($)")` |
| `group-ratio("Fund ID", "Average Net Assets ($)")` | `group("Fund ID")` and `ratio("Average Net Assets ($)")` |
| `group-unique("Fund ID", "Fund Name")` | `group("Fund ID", "Fund Name")` |

In JSON Notation the replacement for `group-sum("Fund ID", "Annual Amount ($)")` is:

```json
[
  {"directive": "group", "columns": ["Fund ID"]},
  {"directive": "sum", "column": "Annual Amount ($)"}
]
```

#### sum, min, max, average, mult, equal and ratio

```
pebblestream:sum("amount")
pebblestream:sum("amount", "total")
```
```json
{"directive": "sum", "column": "amount"}
{"directive": "sum", "column": "amount", "new-column": "total"}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `column` | header | Yes | 1 |
| `new-column` | header | No | 2 |

`min`, `max`, `average`, `mult`, `equal` and `ratio` have the same keys.

Within the group step, several directives may read the same column, but no two may write to the same column. A directive writes to `new-column` when it is given, and otherwise to `column`. So `sum` and `ratio` can both read `amount` if they write to different new columns:

```json
[
  {"directive": "sum", "column": "amount", "new-column": "total"},
  {"directive": "ratio", "column": "amount", "new-column": "share"}
]
```

But two directives writing to `total`, or two directives on `amount` that both omit `new-column`, are an error.

#### balance

`balance` splits a total into rounded shares that add up exactly, as accountants and financial analysts do when a total is shared out by percentages that add up to 1. Given an allocated amount on each row of a group, where the group's allocations add up to its total, it gives each row a whole-number balanced amount so that the balanced amounts add up exactly to the group's total, rounded to a whole number.

It uses optimal rounding under integer constraints (Cont and Heidari, [arXiv:1501.00014](https://arxiv.org/abs/1501.00014)), which gives the whole numbers closest to the allocations:

1. Round every allocation down to a whole number.
2. Find the shortfall: the rounded total minus the sum of the rounded-down amounts.
3. Add 1 to that many rows, taking them in decreasing order of fractional part, and breaking ties by decreasing whole-number part. Rows that tie on both are taken in the group's row order, which is fixed, so the same inputs always balance the same way.

`balance` expects allocations of zero or more. It does not handle negative amounts: to balance amounts that can be negative, such as losses, check their sign before `balance` runs, for example with a `fail` column on the source worksheet.

The second new column holds the adjustment, measured from ordinary rounding:

`balanced = ROUND(allocation, 0) + adjustment`

So the adjustment is -1, 0 or +1, and nonzero only where balancing moved an amount away from ordinary rounding. A reviewer sees exactly which amounts were moved, and can move an adjustment to another row after `balance` finishes.

`balance` requires `group`, which decides the rows it balances: each group is balanced on its own. Like `ratio`, it keeps every row of the group, and its results are never coalesced.

`balance` always balances to whole units, such as whole dollars for tax reporting. To balance to the cent, multiply the allocation by 100 in a column of the source worksheet, balance that column, and divide the balanced amount by 100 in a formula column.

```
pebblestream:group("feeder")
pebblestream:balance("allocation", "balanced", "adjustment")
```
```json
[
  {"directive": "group", "columns": ["feeder"]},
  {"directive": "balance", "column": "allocation", "new-column-1": "balanced", "new-column-2": "adjustment"}
]
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `column` | header: the allocated amount | Yes | 1 |
| `new-column-1` | header: receives the balanced amount | Yes | 2 |
| `new-column-2` | header: receives the adjustment from ordinary rounding (-1, 0 or +1) | Yes | 3 |

#### expand

`expand` makes `group` return every row of each group, with the group's computed values repeated on each row, instead of one row per group. Each row then carries its group's totals directly, so later formulas on the worksheet need no lookup to find them.

For example, an `Order` worksheet has three rows for order `o1`, with amounts 1, 2 and 3. A worksheet with these directives:

```
pebblestream:from("Order")
pebblestream:group("order id")
pebblestream:sum("amount", "total")
```

returns one row: `o1` with a total of 6. Adding `pebblestream:expand` returns all three rows, each with the group's total:

| order id | amount | total |
|---|---|---|
| o1 | 1 | 6 |
| o1 | 2 | 6 |
| o1 | 3 | 6 |

A formula column such as `share` (`=B2/C2`) can then compute each row's share of its order directly.

```
pebblestream:expand
```
```json
{"directive": "expand"}
```

No keys.

#### yield and npv

```
pebblestream:yield("cash-flow", "date", "price", "settlement", "yield")
```
```json
{"directive": "yield",
 "column-1": "cash-flow", "column-2": "date",
 "column-3": "price", "column-4": "settlement",
 "new-column": "yield"}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `column-1` | header (*provisional*) | Yes | 1 |
| `column-2` | header (*provisional*) | Yes | 2 |
| `column-3` | header (*provisional*) | Yes | 3 |
| `column-4` | header (*provisional*) | Yes | 4 |
| `new-column` | header | Yes | 5 |

`npv` has the same keys.

`yield` and `npv` run within `group`, and each may be used more than once on a worksheet, as long as each writes a different column.

#### pivot

`pivot` runs within `group`, and cannot be combined with any other directive that runs within `group`. It may be used more than once on a worksheet. Pivots that share a category column must also share its value column: one category column cannot pull from different value columns.

```
pebblestream:pivot("period", "Q1", "amount", "number")
pebblestream:pivot("period", "Q2", "amount", "number")
```
```json
{"directive": "pivot",
 "category-column": "period", "value": "Q1", "value-column": "amount",
 "filter-type": "number"}

{"directive": "pivot",
 "category-column": "period", "value": "Q2", "value-column": "amount",
 "filter-type": "number"}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `category-column` | header | Yes | 1 |
| `value` | cell value (*provisional*) | Yes | 2 |
| `value-column` | header | Yes | 3 |
| `filter-type` | data type (*provisional*) | Yes | 4 |
| `filter-value` | value (*provisional*) | No | 5 |

### Allocation and paths

#### apportion and relieve

```
pebblestream:apportion("partner", "amount", "ratio", "period")
```
```json
{"directive": "apportion",
 "column-1": "partner", "column-2": "amount", "column-3": "ratio", "column-4": "period"}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `column-1` … `column-4` | headers, distinct (*provisional*) | Yes | 1–4 |

`relieve` has the same keys.

#### paths

```
pebblestream:paths("parent", "child", "weight")
```
```json
{"directive": "paths", "column-1": "parent", "column-2": "child", "column-3": "weight"}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `column-1` … `column-3` | headers, distinct (*provisional*) | Yes | 1–3 |

#### paths-operation

```
pebblestream:paths-operation("product", "effective-ownership")
```
```json
{"directive": "paths-operation", "operation": "product", "new-column": "effective-ownership"}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `operation` | paths operation | Yes | 1 |
| `new-column` | header | Yes | 2 |

`paths-operation` may be used more than once on a worksheet, as long as each writes a different column.

### Generating rows

#### match-rows

```
pebblestream:match-rows("Accounts")
```
```json
{"directive": "match-rows", "sheet": "Accounts"}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `sheet` | sheet name | Yes | 1 |

#### generate-rows

`generate-rows` makes a fixed number of rows, each filled from the worksheet's drag-down template. The count is a number, or a reference to a cell that holds it. A reference is written **inside quotes**, and the cell may hold a value or a formula; its value is read when the worksheet runs, so a worksheet can size itself to its input.

```
pebblestream:generate-rows(12)
pebblestream:generate-rows("'Program Length'!$A$2")
```
```json
{"directive": "generate-rows", "count": 12}
{"directive": "generate-rows", "count": {"ref": "'Program Length'!$A$2"}}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `count` | number, or a cell reference | Yes | 1, a reference written in quotes |

A quoted count that isn't a cell reference, such as `"ten"`, is an error. Readers also accept a reference written without quotes, from older spreadsheets, and write it back with quotes.

#### stop

`stop` annotates a column, and may appear on more than one column of a worksheet. The first column to evaluate to true, in execution order, stops the worksheet's execution. Execution order follows the dependencies between formulas, not the columns' positions, so a stop column to the left of another is not necessarily evaluated first.

The optional number is the most rows the worksheet will generate. When it is omitted, the limit configured for the runtime applies. Always set it, so the worksheet's behavior doesn't depend on how the runtime is configured.

```
pebblestream:stop(1000)
pebblestream:stop
```
```json
{"directive": "stop", "max-rows": 1000}
{"directive": "stop"}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `max-rows` | number | No; the runtime's limit applies when omitted | 1 |

### Data

#### time-series

Pulls a time-series dataset from the Pebble Stream Data Service into the worksheet that holds the directive. The pull fills the worksheet's columns headed `path`, `field`, `raw` and `value`, with the data starting in row 2. Those columns may be in any order, and any of them may be left out. A worksheet holds one `time-series` directive.

**On one date.** The observation for exactly that date. A date with no observation returns none, and the response's unpublished row says so.

```
pebblestream:time-series("treasury.par-yield-curve@1", "run-time", "on", "2026-11-27")
```
```json
{"directive": "time-series", "dataset": "treasury.par-yield-curve@1", "known-at": "run-time",
 "mode": "on", "date": "2026-11-27"}
```

**As of a date.** The latest observation on or before the date, returned under its own date: a holiday comes back as the preceding business day's row, unchanged.

```
pebblestream:time-series("freddiemac.pmms@1", "run-time", "as-of", "2026-11-25")
```
```json
{"directive": "time-series", "dataset": "freddiemac.pmms@1", "known-at": "run-time",
 "mode": "as-of", "date": "2026-11-25"}
```

**Between two dates.** Every observation in the range, inclusive, exactly; dates without observations are absent.

```
pebblestream:time-series("ecb.estr@1", "run-time", "between", "2026-11-01", "2026-11-27")
```
```json
{"directive": "time-series", "dataset": "ecb.estr@1", "known-at": "run-time",
 "mode": "between", "start": "2026-11-01", "end": "2026-11-27"}
```

**Pinned to what was known at a moment.** Reproduces exactly what the service knew then.

```
pebblestream:time-series("boe.sonia@1", "2026-11-24T12:00:00Z", "on", "2026-11-20")
```
```json
{"directive": "time-series", "dataset": "boe.sonia@1", "known-at": "2026-11-24T12:00:00Z",
 "mode": "on", "date": "2026-11-20"}
```

**Every argument from cells.** The model's inputs decide the pull.

```
pebblestream:time-series(Inputs!B1, Inputs!B2, Inputs!B3, Inputs!B4, Inputs!B5)
```
```json
{"directive": "time-series", "dataset": {"ref": "Inputs!B1"}, "known-at": {"ref": "Inputs!B2"},
 "mode": {"ref": "Inputs!B3"}, "start": {"ref": "Inputs!B4"}, "end": {"ref": "Inputs!B5"}}
```

When `mode` comes from a cell, the JSON keys for the dates follow the mode the cell is expected to hold: `date` for `on` and `as-of`, and `start` and `end` for `between`.

| Key | Type | Required | Text position |
|---|---|---|---|
| `dataset` | contract identifier, `<root>.<publication>@<version>` (text), or a cell reference | Yes | 1 |
| `known-at` | `"run-time"`, an ISO date-time with a zone (text), an Excel date-time serial (number), or a cell reference | Yes | 2 |
| `mode` | `"on"`, `"as-of"` or `"between"` (text), or a cell reference | Yes | 3 |
| `date` | date: ISO `yyyy-mm-dd` (text), an Excel date serial (number), or a cell reference | With `on` and `as-of` | 4 |
| `start` | date, as for `date` | With `between` | 4 |
| `end` | date, as for `date`; not before `start` | With `between` | 5 |

In a workbook, a date usually comes from a cell holding an Excel date, which arrives as a serial number; ISO text and serials are both accepted.

**Rules**

- **The version is required.** `dataset` must name a contract version (`@1`). The service refuses a version it doesn't serve rather than answer with another, so a directive never silently receives a different contract.
- **The dataset must be a time series.** Its contract must declare the dataset a time series, or the directive is a compile error.
- **`known-at` is required.** Every pull states its knowledge pin. `"run-time"` is resolved when the directive runs and recorded as the concrete time applied, so re-running the recorded request reproduces the answer. An ISO date-time must carry its zone (`Z` or an offset such as `-05:00`).
- **The number of dates follows the mode.** `on` and `as-of` take exactly one date; `between` takes exactly two, and `start` must not be after `end`. A literal mode is checked when the workbook compiles. A mode taken from a cell is checked when the directive runs, and a mismatch fails the directive with a message; it never returns something unexpected.
- **Dates follow the dataset's period.** Daily and weekly datasets read a date as an observation date, so `on` a day with no observation returns none. Monthly datasets read any date as the month containing it. Treasury Reporting Rates of Exchange compares `as-of` against each rate's effective date, so it returns the rate actually in effect. The service's `/v1/datasets` listing publishes each contract's period and as-of date.
- **No filtering.** The directive returns the whole dataset for the requested dates. To select rows, use `pivot` on a later worksheet.
- **One per worksheet.** The pull fills the worksheet's rows, so the worksheet holds one `time-series` directive and no other directive that fills its rows. Counting the values in any column the pull fills, less the header (for example `COUNTA(A:A) - 1` when column A is `path`), gives the response's row count, which proves the pull arrived whole.
- **The response is verified before it lands.** The response's headers, the row count (the rows received, the service's count, and the in-sheet `rowcount` row), the contract named, and the delivery's signature must all check out, or the directive fails.

### Annotating columns and worksheets

#### Directives without arguments

These directives take no arguments. In JSON Notation they have only the `directive` key, and in text they are written bare.

```
pebblestream:not-blank
```
```json
{"directive": "not-blank"}
```

`unique`, `grouped`, `warn`, `fail`, `not-blank`, `ignore`, `do-not-compile`, `out`

`fail` and `warn` may each appear on more than one column of a worksheet.

#### sorted

`sorted` stops execution if the column it annotates is not in order. It checks ascending order unless `order` is `desc`. When several columns on a worksheet carry `sorted`, they form one combined sort key, and `priority` gives each column's place in it for breaking ties (lower first).

```
pebblestream:sorted
pebblestream:sorted("desc", 2)
```
```json
{"directive": "sorted"}
{"directive": "sorted", "order": "desc", "priority": 2}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `order` | `asc` or `desc` | No; ascending when omitted | 1 |
| `priority` | number | No; needed when several columns carry `sorted` | 2, or 1 when `order` is omitted |

#### allowed-values

```
pebblestream:allowed-values("individual", "corporate")
```
```json
{"directive": "allowed-values", "values": ["individual", "corporate"]}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `values` | array, at least one | Yes | All arguments |

There is no keyword for an empty cell: don't list `"blank"`, and use `not-blank` to require a value. Ranges are written as comparisons, such as `">=0"` for a column that cannot be negative.

#### hint

`hint` attaches a named annotation to a worksheet for agents and other tools to read. Each hint has a key and an optional value; hints with the same key on one worksheet are collected into a list of values for that key.

```
pebblestream:hint("balance", "Use the closing balance, not the average balance.")
pebblestream:hint("reviewed")
```
```json
{"directive": "hint", "key": "balance", "value": "Use the closing balance, not the average balance."}
{"directive": "hint", "key": "reviewed"}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `key` | text | Yes | 1 |
| `value` | text | No; recorded as empty when omitted | 2 |

#### identical-columns

```
pebblestream:identical-columns("Budget", "Actuals")
```
```json
{"directive": "identical-columns", "sheets": ["Budget", "Actuals"]}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `sheets` | array of sheet names, at least one | Yes | All arguments |

#### id

`id` marks a column as part of a worksheet's primary key. Every column marked with the same `id` forms one key, and the combination of their values must be unique across the worksheet. This is a stronger check than `unique`, which checks a single column on its own. A worksheet can have more than one key by giving each a group name.

```
pebblestream:id
pebblestream:id("account key")
```
```json
{"directive": "id"}
{"directive": "id", "group": "account key"}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `group` | text | No; columns without a group form the worksheet's unnamed key | 1 |

#### Column types: text, number, boolean and date

These directives set the type of the values in the column they annotate, overriding the type Excel would otherwise give them. Where possible, rely on the column's declared type instead.

```
pebblestream:date
```
```json
{"directive": "date"}
```

No keys. `text`, `number` and `boolean` are the same. A column annotated with `date` accepts text dates in the forms `yyyy-MM-dd`, `yyyy/MM/dd`, `MM/dd/yyyy` and `MM-dd-yyyy`, with or without leading zeros on the month and day, and converts them to Excel dates.

### Workflows

Workflow directives tell Pebble Stream Flow how to execute a spreadsheet within a workflow. They take effect when the spreadsheet runs in Flow and do not change what a single execution computes.

#### workflow-each, workflow-group and workflow-all

These directives annotate the driving input worksheet, and decide how its rows are divided among executions.

| Directive | Placed on | Effect |
|---|---|---|
| `workflow-each` | The driving input worksheet | One execution per row, run in parallel. |
| `workflow-group` | Each column holding part of the group key | One execution per group of rows sharing the same key values, run in parallel. |
| `workflow-all` | The driving input worksheet | One execution for all rows. This is the default, so it rarely needs to be written. |

Only one of the three can be used in a spreadsheet, on one worksheet: the driving input worksheet.

```
pebblestream:workflow-each
pebblestream:workflow-group
pebblestream:workflow-all
```
```json
{"directive": "workflow-each"}
{"directive": "workflow-group"}
{"directive": "workflow-all"}
```

No keys.

#### Iteration: workflow-iterate, workflow-terminate and workflow-filter

An iterative workflow runs repeatedly until it is told to stop. A spreadsheet containing `workflow-iterate` or `workflow-terminate` is the workflow's iteration spreadsheet. A workflow has at most one, and Flow runs it before every execution of the workflow, including the first. Iteration spreadsheets are meant to be small and quick; they decide whether and how the workflow runs again, not the workflow's main processing.

`workflow-iterate` and `workflow-terminate` cannot be used in the same spreadsheet.

##### workflow-iterate

Runs the workflow a fixed number of times. It may appear only once in a spreadsheet.

```
pebblestream:workflow-iterate(10)
```
```json
{"directive": "workflow-iterate", "iterations": 10}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `iterations` | number | Yes | 1 |

##### workflow-terminate

Annotates a column of the iteration spreadsheet. The workflow stops when any cell in that column evaluates to `TRUE`, so when to stop is computed by the column's formulas. The number is a safety limit: the workflow never runs more than this many times, even if no cell becomes `TRUE`.

```
pebblestream:workflow-terminate(10)
```
```json
{"directive": "workflow-terminate", "max-iterations": 10}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `max-iterations` | number | Yes | 1 |

##### workflow-filter

Annotates a worksheet of the iteration spreadsheet. Its headers name key columns, and its rows give the key values to process in the next iteration. For every input worksheet in the workflow that has all of those columns, only rows matching one of the filter rows are sent to the workflow; several filter rows are combined with OR. Without `workflow-filter`, each iteration receives the whole input again.

```
pebblestream:workflow-filter
```
```json
{"directive": "workflow-filter"}
```

No keys. `workflow-filter` can be used with either `workflow-iterate` or `workflow-terminate`.

### Templates

#### template-name

```
pebblestream:template-name("Capital Account Statement")
```
```json
{"directive": "template-name", "name": "Capital Account Statement"}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `name` | template name | Yes | 1 |

#### template-out-style

```
pebblestream:template-out-style("number.percentage", "number.currency")
```
```json
{"directive": "template-out-style", "styles": ["number.percentage", "number.currency"]}
```

| Key | Type | Required | Text position |
|---|---|---|---|
| `styles` | array | No | All arguments |

#### Template directives without arguments

`block-id`, `template-row`, `template-column`, `leftmost-column`, `rightmost-column`, `top-row`, `bottom-row`, `block-row-count`, `row-oriented-headers`, `column-oriented-headers`, `template-out-header`, `template-out-cell`, `template-out-down`, `template-out-right`, `template-out-group`, `template-out-value-type`, `template-out-generate-clean`

```
pebblestream:template-out-down
```
```json
{"directive": "template-out-down"}
```

---

## Validating JSON Notation

Because every argument is named and every repeated group is an array of objects, each directive's JSON Notation can be described exactly in JSON Schema. For `join`:

```json
{
  "type": "object",
  "properties": {
    "directive": {"const": "join"},
    "sheet": {"anyOf": [{"$ref": "#/$defs/sheet"}, {"$ref": "#/$defs/cell-ref"}]},
    "on": {
      "type": "array",
      "minItems": 1,
      "items": {
        "type": "object",
        "properties": {
          "column": {"anyOf": [{"$ref": "#/$defs/header"}, {"$ref": "#/$defs/cell-ref"}]},
          "source-column": {"anyOf": [{"$ref": "#/$defs/header"}, {"$ref": "#/$defs/cell-ref"}]}
        },
        "required": ["column", "source-column"],
        "additionalProperties": false
      }
    }
  },
  "required": ["directive", "sheet"],
  "additionalProperties": false
}
```

Here `#/$defs/cell-ref` is an object with one required key, `ref`, whose value matches the A1 notation described under [Cell references](#cell-references), and no other keys.

JSON Schema checks the shape of a directive. It cannot check rules that depend on the spreadsheet, such as whether `source-column` exists on the sheet named in `sheet`, or whether a directive's requires and excludes are satisfied by the other directives on the worksheet. The compiler checks those; submit the worksheet to the compiler service's validate endpoint before deploying.

---

## Directives not yet in this reference

The Board directives and the connector directives will be added once their signatures are confirmed. `div/0`, `header-count` and `split` are deprecated and have no JSON Notation. `coalesce` is deprecated too: `group` now collapses each group into one row by default, so `coalesce` is redundant alongside it. Worksheets that already use it continue to work; leave it out of new worksheets. `regex` is disabled.

---

## Authoring practices

These practices make the [rules](#rules-every-worksheet-must-follow) easy to follow and the results easy to read. Zen's **Validate** reports any rule a worksheet breaks. Outside Zen, the open-source [PSOSF library](https://github.com/GeorgetownSoftwareHouse/pebble-stream-psosf) checks a PSOSF archive against the same rules (`bb check FILE.psosf`) and reports each error as JSON with a suggested fix, which makes it a convenient feedback loop for scripts and AI agents.

### Name generated columns so they can't be mistaken

A directive fills every column whose header matches a header in its source, and a column it fills must not contain a formula. Give each generated column a header that no source uses, so it is always clear which columns hold formulas. For example, put a generated `New Score` beside a transformed `Prior Score`, rather than reusing `Score`.

When you need a source column under another name, rename it with `header-map`, which takes any number of pairs:

```
pebblestream:header-map("Stage", "Prior Stage", "Score", "Prior Score")
```

A renamed column is still a transformed column, so it still must not contain a formula.

### Write drag-down templates deliberately

- **Put special rows first.** A row that must differ from the rest, such as an opening period or a first allocation step, belongs above the repeating rows.
- **Repeat the dragged-down row at least once,** so the end of the template is explicit rather than relying on the 100-row limit.
- **Keep transformed columns as data.** They are filled by the directives and are not part of the template, so their sample values may differ on every row.
- **A constant in a generated column is repeated.** A value typed into a generated column (a rate, a label, a flag) in the last template row appears in every row, which is a deliberate way to give every row the same value.
- **One or two formula rows are usually enough.** A worksheet that needs many distinct rows of formulas is often clearer split into several worksheets.

### Build a spreadsheet fragment by fragment

1. Sketch the data flow: the spreadsheet's inputs, intermediate worksheets and outputs.
2. Prepare sample values for the inputs, and expected results for a few hand-checked cases.
3. Compute each fragment in dependency order. Once a fragment passes, use its output values as inputs to the fragments that depend on it.
4. Keep each fragment's inputs and expected outputs as fixtures; they become the spreadsheet's tests.
5. Assemble the spreadsheet, validate it as a whole, and compile it.

When a worksheet changes later, recompute its fragment and the fragments downstream of it; the rest of the spreadsheet is unaffected.

### Copy header text exactly

Arguments must match headers exactly, so copy them rather than retyping them, and keep units such as `($)`. `"Average Net Assets"` does not match the header `Average Net Assets ($)`. When Validate reports an unknown header, it suggests the header you probably meant.

### Refer to worksheets earlier in the flow

A formula can refer to any column, cell or range of any worksheet. Each reference to another worksheet is a dependency: Pebble Stream creates that worksheet first. The one thing to avoid is a cycle, such as a formula that refers to a later step that starts `from` its own worksheet. That would make each worksheet wait for the other.

When a check or calculation needs values from a later step, put it on that later worksheet, or on a new worksheet that comes after both.

### Two joins: use an intermediate worksheet

A worksheet can contain only one join. When it needs a second, do the first join on an intermediate worksheet, and start the original worksheet from it:

```
ClassNIIWithShares:    pebblestream:from(ClassNII)
                       pebblestream:join(FundClasses, "Fund ID", "Fund ID", "Share Class", "Share Class")

PerShareDistribution:  pebblestream:from(ClassNIIWithShares)
                       pebblestream:join(ClassROCAllocation, "Fund ID", "Fund ID", "Share Class", "Share Class")
```

Name the intermediate worksheet for what it holds, as here, so the flow reads clearly.

### Outer joins leave gaps

When `outer-join` finds no matching row, the joined columns are empty. Generated columns that use them should treat an empty value as zero, false or blank, as the calculation needs. For example, `=IF(ISBLANK(D2), 0, D2)`.

### Building grouped worksheets

Name the source column in each group sub-directive, then rename the result with `header-map`:

```
pebblestream:from(FundExpensesShared)
pebblestream:group("Fund ID")
pebblestream:sum("Annual Amount ($)")
pebblestream:header-map("Annual Amount ($)", "Total Shared Expense ($)")
```

`group` already collapses each group into one row, so there is no need for `coalesce`. Use `expand` when later formulas need each row alongside its group's total, and `ratio` when each row needs its share of the total.

In older worksheets, replace `group-sum`, `group-ratio` and `group-unique` with `group` and a sub-directive, as shown in the [rules](#grouping-behavior). Validate suggests the replacement for each.

### Which worksheets are outputs

Without `pebblestream:out`, the outputs are inferred: every worksheet that no other worksheet uses, through a directive or a formula. A worksheet that others use is **transient**, even when it is a result you want.

`pebblestream:out` replaces inference rather than adding to it. Once any worksheet carries `out`, the outputs are exactly the worksheets that carry it, and no others. So if you use `out` at all, put it on every worksheet you want returned, including any that would otherwise have been inferred. The check warns (`out-not-marked`) about a worksheet that no other worksheet uses but that lacks `out` when other worksheets carry it.

To return a transient worksheet, either add `out` to it, or copy it to its own output worksheet with `from`. A `from` copy runs in constant time, costs effectively no extra memory, and can carry exactly the columns callers need, renamed with `header-map`, for example to match the input they will update next time. If the spreadsheet uses `out` anywhere, the copy needs `out` as well:

  ```
  CompanyUpdate:  pebblestream:from(CompanyTotals)
                  pebblestream:header-map("New Zen Users", "Zen Users", "New Calls", "Calls")
                  pebblestream:out
  ```

### Checking values

- Put `not-blank`, `unique` and `allowed-values` on input worksheets, where they catch bad data before any calculation runs.
- Use comparisons for ranges in `allowed-values`, such as `">=0"`, and `not-blank` to require a value.
- Use `fail` and `warn` to check the integrity of internal worksheets: put them on a generated column whose formula is `TRUE` when something is wrong. A run stops on `fail` and continues with a warning on `warn`.

### Keep expected results as data

`ignore` applies only to a worksheet that nothing connects to the rest of the model. A worksheet of expected results that compares itself with the outputs by formula is connected, so it can't be ignored. Keep expected results as plain data, or in the PSOSF archive's tests, and compare them outside the workbook.
