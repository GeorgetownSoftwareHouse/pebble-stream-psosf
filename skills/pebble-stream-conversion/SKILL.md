---
name: pebble-stream-conversion
description: 'Convert an existing Excel model (or a COBOL batch program) into a Pebble Stream spreadsheet that sizes itself from its inputs and matches the original. Use this skill whenever the user wants to convert, migrate, port or rebuild a workbook, financial model or legacy calculation for Pebble Stream or Zen, or asks why a converted model has fixed rows or does not match the original, even if they never say "convert". Use it together with the psosf skill, which builds and checks the archive.'
---

# Converting a model to Pebble Stream

Version 1.0.0, 2026-12-11. The current version is always at https://docs.pebblestream.com/llms.txt.

A converted model is right when it does two things: it **matches the original** at every input the original accepts, and it **behaves like Pebble Stream**. Pebble Stream creates rows from data, so a converted model sizes itself from its inputs and does not copy the original's layout. A conversion that matches only the base case, with the same fixed number of years typed in as rows, has missed the point. When the user asks for 36 years, it either breaks or quietly computes the wrong answer.

This skill covers the conversion: what to look for, how to redesign it, and how to prove it. It relies on the **psosf** skill for building and checking the archive itself (worksheet files, escaping, directives, `check`, `pack`, and the Excel converter). If you can't load that skill, follow the [PSOSF specification](https://docs.pebblestream.com/docs/pebble-stream-open-spreadsheet-format) and the [PebbleScript Reference](https://docs.pebblestream.com/docs/pebblescript-reference).

## The checklist

Go through this list before you build, again before you report, and include it in your report:

1. **Find every dimension.** A dimension is anything the original repeats: periods (years, months, quarters), projects, assets, scenarios, tranches, claims, accounts. Each one becomes rows in Pebble Stream, never columns.
2. **Create each dimension's rows from data.** Rows come from an input (`generate-rows` with a cell reference), from another worksheet (`from`), from a combination of worksheets (`cartesian-product`), or by keeping a subset (`filter`).
3. **Never type a fixed number of rows.** A calculating worksheet holds only its drag-down template, which is usually one or two rows. Every worksheet's row count must come from an input or from another worksheet; the one exception is a one-row summary. Fix any other worksheet with a fixed row count, or explain why it needs one.
4. **Make reference tables cover the maximum.** A table looked up by period (such as a depreciation schedule, a degradation curve or a rate step-down) needs a row for every period up to the largest horizon the inputs allow, not only up to the original's base case.
5. **Aggregate whole columns.** Use `SUM(Sheet!E:E)` and `SUMIFS(Sheet!E:E, Sheet!A:A, A2)`, never `E2:E31`. A bounded range silently misses rows once the row count changes, and the check warns about it.
6. **Guard every input's range.** Put data checks (`not-blank`, `allowed-values`) on input worksheets. Put a `fail` column on a calculating worksheet that rejects any value the model can't compute, with a header that explains the rejection, such as `Useful life outside 1 to 50 years`.
7. **Check against the original at the edges.** Compare at the minimum, base, typical and maximum of each input's range, plus one value just past the maximum to show the guard rejects it. Checking the base case alone isn't enough.

## The conversion, step by step

Never change the original workbook. A conversion always writes a new workbook or archive.

### 1. Analyse the original

Read every worksheet, including hidden ones, defined names, data tables, macros and scenario switches. Write down:

- **Layout:** periods across columns, input forms (labels in one column and values in the next), blocks repeated per project or scenario, and summary sheets.
- **Dimensions:** for each one, which input sets its size (for example, *Useful Life Years* sets the number of years) and the largest value it can take.
- **Inputs:** each one's base value, and the range the original accepts. Read data validation, notes and the formulas that use the input to find that range. If you can't tell, ask the user.
- **Outputs:** the numbers people use the model for, which are the ones the parity check compares.
- **Unsupported functions and features:** check every function against the [supported functions](https://docs.pebblestream.com/docs/supported-functions). Look for goal seek and solver targets, circular references and iterative calculation, data tables, array formulas and spills, macros (VBA), external links, and volatile references such as `INDIRECT`. Functions that are often missing from the list include `IRR`, `XIRR`, `MIRR`, `LOOKUP`, `XLOOKUP`, `TEXT`, `VALUE`, `INDIRECT`, `SEQUENCE`, `FILTER` and `UNIQUE`.

### 2. Propose a design, and wait for approval

Before building anything, show the user a design and ask them to approve it or change it. The design lists:

- **Worksheets:** each one's role (input, reference, calculating or output) and **what drives its row count**, such as "Years: `generate-rows` from Inputs Useful Life Years".
- **Inputs that set dimensions,** with their allowed ranges and the guard for each.
- **Replacements** for unsupported functions and features, and **what can't be converted**, with the reason.
- **Improvements that come from working the Pebble Stream way,** offered but not imposed. For example, one Inputs row per project turns a single-project model into a portfolio model, and one row per scenario replaces a data table.
- **The parity plan:** the input points you'll compare, and the outputs.

Don't build until the user agrees. A wrong design costs more to fix after it's built.

### 3. Build

Use the psosf skill: write the archive as a folder, check it, then pack it. When the user wants a workbook, convert it with that skill's Excel converter.

- **Inputs** become tabular input worksheets: one row of named columns for a single case, or one row per entity (project, scenario or account). They hold data only, never formulas, not even a constant such as `=0`: type the value. A worksheet whose formulas refer to no other worksheet is an input worksheet.
- **Each dimension** becomes a worksheet whose rows come from the inputs, as in the recipes below.
- **Calculations** go on worksheets that read the inputs with `from`, `join` or `cartesian-product`, with one formula row (or an opening row and then a repeating row) as the drag-down template.
- **Directives and notes** go in **comments** (threaded comments) on the header cells, not in notes, because Zen reads comments only.
- **Rename with `header-map` only to a name the worksheet doesn't already use**, in any case; to swap two names, rename both in one `header-map`.
- **Name generated columns** so that no source worksheet uses the same name in any letter case, since Pebble Stream matches headers without regard to case (`Loc Eff` beside a joined `LOC Eff` is one column, filled by the join). Copy the headers of filled columns exactly, including case and units.

### 4. Validate

Check the archive (with the psosf skill's `check`, or with **Validate** in Zen) and fix every finding until it passes with no warnings. A passing check proves that the model is well formed, but not that it's right. The next step checks that.

### 5. Check against the original

For each input that sets a dimension or has a range, choose its minimum, base value, a typical value and its maximum, plus one value past the maximum. For example, for a useful life of 20 to 35 years with a base case of 25: 20, 25, 30, 35 and 36. Vary one input at a time and hold the others at their base values. Add a few combined points if the inputs interact.

At each point:

1. Set the original's inputs and recalculate it. Excel, or LibreOffice in headless mode, gives the expected outputs.
2. Run the converted model with the same inputs: **Execute** in Zen, or the model's tests. Zen writes the created rows and keeps their formulas, and Excel calculates them, so both sides are computed by the same engine and any difference comes from the conversion's logic.
3. Compare each output. Report the largest absolute difference per output across all points. Any difference beyond rounding needs an explanation or a fix.

The point past the maximum must be rejected by its `fail` guard with a clear message, not computed quietly. Where the original itself breaks at a point (for example, its year columns run out), say so. Don't count that point as a mismatch.

**Save the points as tests** in the archive (`tests/<name>/`, with `inputs/` and `expected/`, expecting `pass`, or `fail` for the point past the maximum), so that anyone can repeat the check.

### 6. Review it once more

Go through the checklist again with the finished model in front of you. Each calculating worksheet has a row count that comes from an input or from another worksheet; no formula uses a bounded vertical range; every reference table covers the maximum; every input has a guard; and no generated column shares a name, in any case, with a column of a worksheet it reads. The check passes with no warnings.

### 7. Report

Tell the user:

- what was converted, worksheet by worksheet, and what drives each worksheet's rows;
- what wasn't converted and why (for example, IRR or a goal-seek solve), and what the model gives instead;
- the parity table, with each input point, each output's value in the original and in the conversion, and the largest difference per output;
- the tests saved in the archive;
- next steps, such as running the model on Flow.

Keep a conversion log (the design, decisions made along the way, and the parity results) next to the output, so the next person can see why the model looks the way it does.

## Recipes

### Periods across columns become one row per period

The original has years in columns D to AH, with one row per line item. The conversion turns this around: one row per year, with one column per line item.

```
Inputs        (input: one row)   Useful Life Years, Capacity (kW), Capital Cost ($), Discount Rate, ...
                                 Useful Life Years: pebblestream:not-blank, pebblestream:allowed-values(">=1")
Years         pebblestream:generate-rows("'Inputs'!$A$2")
              Year: =ROW()-1  (one template row, so even a one-year life keeps it)
Cash Flows    pebblestream:from("Years")
              one formula column per line item, reading Inputs!$B$2 and other single input cells, and
              the previous row for roll-forwards (opening balance in row 2, =G2+E3 from row 3)
              Useful life outside 1 to 50 years: =OR(Inputs!$A$2<1, Inputs!$A$2>50), with pebblestream:fail
Summary       one row: =SUM('Cash Flows'!H:H), =SUMPRODUCT('Cash Flows'!H:H, 'Cash Flows'!K:K), ...
```

`generate-rows` reads its count when the model runs, so the number of years follows the input. The range guard goes on a calculating worksheet as a `fail` column, because an input worksheet can't carry `fail`. Its upper limit is the largest period the reference tables cover.

### Input forms become an Inputs table

A form with labels in column A and values in column B becomes a worksheet with **one column per input** and one data row. Formulas read single cells, such as `Inputs!$C$2`. If the form repeats per project or scenario, use one row per project or scenario instead, which is the portfolio recipe.

### A single project becomes a portfolio

A Pebble Stream model handles many projects as easily as one, so offer this when the original is a single-project model:

```
Projects        (input: one row per project)  Project, Useful Life Years, Capacity (kW), ...
Horizon         one row: Max Life = MAX(Projects!B:B)
Years           pebblestream:generate-rows("'Horizon'!$A$2");  Year: =ROW()-1
Project Years   pebblestream:from("Projects")
                pebblestream:cartesian-product("Years")
                pebblestream:filter("Year", "<="&"Useful Life Years")
Cash Flows      pebblestream:from("Project Years"), then the line-item formulas
Project Results pebblestream:from("Cash Flows"), pebblestream:group("Project"), pebblestream:sum(...)
```

Every project gets exactly its own number of years. Use `SUMIFS` over whole columns, or `group` with `sum`, to total by project.

`out` on Project Results makes it the only output: once any worksheet carries `out`, the outputs are exactly the worksheets that carry it. If the model should also return Cash Flows, or a Summary that nothing else uses, put `out` on those too.

### Lookups become joins or whole-column lookups

- **A row-wise lookup by key** (such as a rate for each claim, or the schedule value for each year) is best done with `join`, or with `outer-join` when a key may be missing. Treat the resulting blanks as zero: `=IF(ISBLANK(D2), 0, D2)`. A join is clearer than a lookup and usually faster.
- **A worksheet can hold only one join.** For a second lookup, or a fallback to a default row, do the first join on an intermediate worksheet and start the next worksheet from it.
- **`LOOKUP` and `XLOOKUP`** become `INDEX`/`MATCH` or `VLOOKUP` with exact match over whole columns, or `SUMIFS` when the key is unique and the value is a number.
- **Constants used everywhere** (a rates table with one row) enter once, through `cartesian-product` on the first calculating worksheet, and are carried forward by `from`.

### Rounded allocations become `balance`

Models that share a total out by percentages often round each share and then patch the difference by hand, with a plug row or a formula that pushes the remainder onto the largest share. In Pebble Stream, calculate the unrounded allocation on one worksheet, then on the next use `group` on the total's key with `balance("allocation", "balanced", "adjustment")`. Each row gets the whole number closest to its allocation such that the group's balanced amounts add up exactly to its rounded total. The adjustment column shows where balancing moved an amount away from ordinary rounding (`balanced = ROUND(allocation, 0) + adjustment`, so -1, 0 or +1). `balance` expects allocations of zero or more: if the original can allocate negative amounts, such as losses, guard their sign with a `fail` column on the source worksheet and report how the original handles them. It works in whole units; to balance to the cent, multiply the allocation by 100 on the source worksheet and divide the balanced amount by 100 in a formula column. When you check against the original, compare the totals exactly; individual rows can differ by a unit where the original placed its plug on a different row, and the nonzero adjustments show exactly which rows those are.

### Unsupported features

| In the original | In Pebble Stream |
|---|---|
| Data table (what-if grid) | A Scenarios input worksheet with one row per case, combined by `cartesian-product`. This is often an improvement, because every case is computed and kept. |
| Goal seek or solver (for example, the price that hits a target return) | It can't be converted directly. Report it as not converted, and give the outputs at the user's chosen value. If the relationship can be solved in closed form, use that formula instead, and say so. |
| `IRR`, `XIRR`, `MIRR` | Not supported. Report it as not converted. Give NPV at the user's discount rates (a discount factor column and a whole-column `SUMPRODUCT`) where that helps. |
| Circular references or iterative calculation | Not allowed: no worksheet may depend on itself. Break the cycle with a roll-forward (the previous row's value) or with a separate worksheet that comes later in the flow. |
| `TEXT` for padding codes | `RIGHT("000000" & A2, 6)`. |
| `VALUE` | `NUMBERVALUE`. |
| Hidden worksheets | Convert them like any other worksheet if the model uses them. Leave out a worksheet that isn't connected to the model, or mark it `ignore`. |
| Macros (VBA) | Not carried over. Express the logic as worksheets, or report it as not converted. |
| Array formulas, spills, `@`, unions | Rewrite them as one value per row and whole-column functions. |

### COBOL batch programs

Records in, records out:

- the input record layout (copybook) becomes an input worksheet, with one column per field;
- tables in copybooks become reference worksheets joined by key;
- each paragraph or step becomes a worksheet that starts `from` the previous one;
- the output record becomes an output worksheet.

In an interest calculation, for example, balances are joined to their rates by key. If a missing key falls back to a default rate, that is a second join, on an intermediate worksheet. Interest is then a formula on each row, totaled by account with `group` and `sum`.

Keep COBOL's arithmetic: a `COMPUTE ... ROUNDED` becomes `ROUND` to the field's decimals, and a `COMPUTE` without `ROUNDED` becomes `ROUNDDOWN` to the field's decimals. Use the original program's own test data, or the outputs of the system it feeds, as the expected results.

## What Zen supports

- **Functions:** only those on the [supported functions](https://docs.pebblestream.com/docs/supported-functions) list.
- **Directives:** those in the [PebbleScript Reference](https://docs.pebblestream.com/docs/pebblescript-reference). Look up a directive there before you use it.
- **Comments, not notes:** Zen reads PebbleScript from threaded comments on header cells. Directives written in notes are not read.
- **Excel's limits:** Zen runs in Excel, so a model run in Zen is limited to Excel's 1,048,576 rows per worksheet. The Pebble Stream runtime and Flow compute larger models.
- **Template rows:** Zen stops a run that would remove template rows. Keep each calculating worksheet to its drag-down template, and make sure the smallest input point creates at least as many rows as the template has.
- **Filter values:** Zen doesn't support `?` as a `filter` or `prune` value, alone or after an operator (`"<>?"`). To keep rows by a test that a literal value can't express, add a TRUE/FALSE column and filter on it with no predicate. Because `filter` runs before formulas, compute that column on one worksheet and filter on the next.
- **Input worksheets hold data only.** A worksheet that both holds inputs and calculates looks right in Excel and computes nothing in Pebble Stream.

## Worked examples

**A project cash-flow model.** The original has annual cash flows across columns for its base-case useful life. Its inputs are on a form, and it solves for the cost of energy with goal seek.

- **Converted:** an Inputs table; Years created from *Useful Life Years*; reference schedules (such as depreciation) extended to the maximum life; cash flows with one row per year; and a one-row Summary.
- **Not converted:** IRR and the goal-seek solve. The report lists them, and the model gives the outputs at the user's chosen cost of energy.
- **Parity:** checked at the lowest life, the base case, a typical life and the highest life the schedules cover. The value past the maximum is rejected by its `fail` guard, and the points are saved as tests.
- **Offered improvement:** the portfolio version, with one Inputs row per project, where every project gets exactly its own number of years.

**A COBOL batch program, such as AWS CardDemo.** Record layouts become input and reference worksheets, steps become a chain of worksheets joined by `from`, and lookups become joins. COBOL's rounding is kept as `ROUND` and `ROUNDDOWN`. Parity is checked against the original program's outputs on the same records, including records that should be rejected.

## Related

- [PSOSF specification](https://docs.pebblestream.com/docs/pebble-stream-open-spreadsheet-format), including its "Notes for agents".
- [PebbleScript Reference](https://docs.pebblestream.com/docs/pebblescript-reference): "Drag-down templates", "Input worksheets", the "Directive catalog" and "Authoring practices".
- [Supported functions](https://docs.pebblestream.com/docs/supported-functions).
- The psosf agent skill and the PSOSF libraries: https://github.com/GeorgetownSoftwareHouse/pebble-stream-psosf
