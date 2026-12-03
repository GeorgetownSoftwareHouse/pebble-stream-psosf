# PSOSF conformance suite

Language-neutral test cases that every PSOSF binding must pass. They are how a
Python, C#, Janet, C or JavaScript binding proves it classifies archives
exactly as the reference Clojure implementation does.

Each case's expected result was written by hand from the
[PSOSF specification](../docs/pebble-stream-open-spreadsheet-format.md), not
recorded from the implementation.

## Layout

```
conformance/
├── cases.json                 the list of cases, and the suite version
├── cases/<name>/case.json     one case
├── cases/<name>/archive.psosf the ZIP container, for cases that test one
├── generate.clj               regenerates the cases (bb conformance:generate)
├── formulas.json              formula parsing cases
└── generate_formulas.clj      regenerates them (bb conformance:generate-formulas)
```

## Formula cases

`formulas.json` lists formulas, each with the names map to resolve it with (if any), the JSON result of `parse-formula`, and the EDN text of `parse-formula-edn`. A binding passes when its JSON result is equal to the expected data and its EDN text is identical, byte for byte. Unlike the classification cases, these expected results were recorded from the reference implementation, whose parser tests check them against Excel's rules; the API schema checks their shape. Their job is to prove every language returns the reference trees.

## Date cases

`dates.json` lists dates to convert to Excel serials (`"kind": "to-serial"`) and serials to convert to dates (`"kind": "to-date"`), each with its options (`date-system`, `number-format`, `fraction-digits`) and what `date-to-serial` or `serial-to-date` must return: the serial, number format and fraction digits, or the date and whether it was rounded; or, under `"error"`, the code it must refuse with. Numbers compare as numbers. The expected results come from `generate_dates.py`, an implementation written separately from the library's, in Python's exact rational arithmetic and its own calendar (`bb conformance:generate-dates`).

## A case

```json
{
  "name": "function-not-allowed",
  "description": "A formula calling a function missing from the allow-list.",
  "input": { "entries": { "manifest.json": "...", "Accounts.csv": "..." } },
  "options": { "allowed-functions": ["SUM"] },
  "expect": {
    "level": "valid",
    "errors": [],
    "warnings": [],
    "compatibility-errors": [
      { "code": "function-not-allowed", "file": "Accounts.csv", "line": 5, "column": "negative" }
    ]
  },
  "round-trip": { "entries": { "...": "..." } }
}
```

`input` holds either `entries` (archive path to file text) or `zip`, the name
of an `archive.psosf` file in the case's folder. `round-trip` is optional.

## Running the suite in a binding

For every name in `cases.json`:

1. **Classify.** Call the binding's classify with `input.entries` and `options`,
   or, for a `zip` input, its classify-from-ZIP with the file's bytes and
   `options`.
2. **Compare the level.** It must equal `expect.level`.
3. **Compare the findings.** For each of `errors`, `warnings` and
   `compatibility-errors`, reduce every finding in the result to its `code`,
   `file`, `line` and `column` (dropping absent keys, `message` and `fix`), and
   compare with `expect` as a multiset: the same findings, the same number of
   times, in any order. Messages and fixes are human text and may change.
4. **Round trip.** If the case has `round-trip`, read `input.entries`, write the
   resulting archive, and require the written entries to equal
   `round-trip.entries` exactly.
5. **Validate the shapes.** Check every result against
   [`schema/psosf-api-v1.schema.json`](../schema/psosf-api-v1.schema.json).

A binding conforms when every case passes.

## Signature cases

`signatures.json` lists the signature cases in `signatures/<name>/case.json`. Each holds a signed archive (`input.entries`), the signers' key records (`keys`), verification options (`received-at`, `approver-custody`) and the expected `status`, the validity of each signature in order, and, where relevant, the files `changed`, `added` or `removed`. A binding that verifies signatures must produce the same result for every case. `bb conformance:generate-signatures` regenerates them with fresh keys; the expected results stay the same.

## Versioning

`cases.json` carries the suite version. New cases may be added within a
version. Changing an existing case's expected result is a change to the
contract, and needs a new version of the suite and of the library.
