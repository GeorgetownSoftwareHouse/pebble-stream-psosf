# Changelog

## Unreleased

- **Converting between PebbleScript text and JSON Notation, in every language.** Text to JSON Notation and back: `text->notation` and `notation->text` in Clojure (`pebblestream.directives.notation`), `textToNotation` and `notationToText` in JavaScript, `text_to_notation` and `notation_to_text` in Python, `Psosf.textToNotation` and `notationToText` in Java, `Psosf.TextToNotation` and `NotationToText` in .NET, `psosf_text_to_notation_json` and `psosf_notation_to_text_json` in C, `bb notation to-json`/`to-text` on the command line, and `to-json`/`to-text` in the agent skill's tool, each with the JSON Schema of JSON Notation (`notationSchema()` and its equivalents). Text to JSON reads a whole annotation and accepts every textual form; JSON to text writes canonical text, quoting and escaping so it always reads back exactly, and numbers in plain decimal. Both refuse what they can't convert exactly, naming the line or item. The schema `schema/pebblescript-json-notation-v1.schema.json` is generated from the converter, and the API schema gains the requests and results of both functions. `conformance/notation.json` holds 96 cases, 51 of them the PebbleScript reference's own examples, which the JVM, JavaScript, Python, Java and .NET tests all run; the tests also round-trip every directive with awkward text, numbers and cell references in every argument, check that everything written is valid PebbleScript under the directive registry, and check the schema refuses every case the converter refuses.
- The directive parser and the converter (`pebblestream.parse-str`, `pebblestream.directives.parse` and `pebblestream.directives.notation`) moved from the directives library into the core library, so every language's library has them; their namespaces are unchanged, and `psosf-directives` still provides them through its dependency on `psosf`.
- The directive parser reads an unquoted integer exactly, the same on every platform, and refuses one beyond ±9,007,199,254,740,991 (the largest JavaScript holds exactly) instead of silently rounding it in JavaScript or failing on the JVM. On .NET it now reads unquoted numbers at all.
- The directive registry now accepts what the parser produces and the reference documents: an unquoted number for a cell value, a filter value or an allowed value, and an operator joined to a cell reference (`">="&Limits!$B$2`) as a predicate. The PebbleScript reference gains the missing second JSON object in its `pivot` example.

- **One ZIP reader for every platform.** Reading the container is now shared code (`psosf.archive/read-zip-bytes`) on the JVM, in JavaScript and on .NET, so every platform accepts and refuses exactly the same archives; each platform supplies only raw decompression. Differential fuzzing found the three platforms' ZIP libraries disagreeing: .NET read compressed data the JVM refused, and JavaScript disagreed with the JVM on 547 of 6,253 generated inputs, in some cases accepting corrupted archives as compatible. The shared reader implements the specification's reading rules in full: it checks each local header against the central directory; verifies each entry's size and CRC-32; refuses duplicate names (now on every platform), overlapping entries, data before the first entry, symbolic links (new code `symbolic-link`), encryption, ZIP64 and unknown compression; and never decompresses more than an entry's stated size. Nine new conformance cases (61 in all) cover these rules, including the archive that first exposed the difference.
- CI caches the Maven and git dependencies and retries downloads with backoff when Maven Central throttles a runner (HTTP 429 or 403); the Clojure CLI (1.12.6.1673) and babashka (1.13.229) are pinned rather than `latest`.
- Builds are reproducible: every development tool is pinned to an exact version, `package-lock.json` records the npm tree, and CI installs with `npm ci`. Dependabot proposes upgrades, only for versions at least 14 days old. (An unpinned shadow-cljs had picked up a release published the day before, whose dependencies Maven Central wasn't yet serving.)
- **Formula parsing in every language**: `parse-formula` returns a formula's syntax tree as JSON, and `parse-formula-edn` as EDN text with keywords, for Clojure readers, identical on every platform. They are available in JavaScript (`parseFormula`), Python (`parse_formula`, `parse_formula_edn`), Java (`parseFormula`, `parseFormulaEdn`), .NET (`ParseFormula`, `ParseFormulaEdn`) and C (`psosf_parse_formula_json`), with TypeScript types and schema definitions. `conformance/formulas.json` holds 34 cases every language must reproduce exactly.
- **A formula parser** (`psosf.formula`), in portable Clojure for every platform: formulas are parsed and checked as Excel would check them, since Pebble Stream's compiler expects formulas Excel accepted. New compatibility errors `formula-syntax` (with the character where the formula goes wrong), `wrong-argument-count`, and `array-not-supported`, `implicit-intersection-not-supported` and `union-not-supported` for valid Excel syntax Pebble Stream doesn't run (the archive stays valid, but not compatible; intersections are supported), and a `bounded-range` warning for ranges such as `B2:B100`. The parser resolves named formulas: `(parse formula {:names {"interest" "ROUND(A23-17)"}})` replaces each name in the map with a `named` node holding its parsed formula, matching names without regard to case, resolving names inside names, and reporting a name that refers to itself at its position in the original formula. Every node's span covers exactly the text it came from, including a parenthesized node's parentheses and the values inside array constants. Numbers keep the exact text they were written with, so the runtime decides how to represent them (as doubles or BigDecimals) without losing digits. Worksheet dependencies now come from the parsed formula. Seven new conformance cases (52 in all).
- **Input worksheets hold data only.** A new worksheet rule, matching the compiler: a worksheet that no directive produces and whose formulas refer to no other worksheet is an input worksheet, and none of its cells is calculated. `bb check` now reports formulas on it (`input-worksheet-formula`) and `fail` or `warn` on it (`input-worksheet-check`), each with a fix. The PebbleScript reference has a new "Input worksheets" section, and the specification's example is now an input worksheet plus a worksheet that calculates from it, since the old single-worksheet example was exactly the pattern the rule rejects.
- **The PSOSF agent skill** (`skills/psosf/`): teaches AI agents to create, check, fix, review and diff PSOSF archives, with a Node.js tool built on these libraries and a worked example.
- The skill converts models to Excel workbooks for Zen (`scripts/psosf_to_xlsx.py`), writing each column's annotation as a threaded comment on its header cell, since Zen currently reads comments only, and the manifest, column types and tests as custom XML parts.
- The specification allows a header cell's annotation in either a threaded comment or a note (new section "Comments and notes"): converters read either, and write threaded comments.
- The skill's `pack` writes archives in canonical form, so the same spreadsheet always produces the same bytes, as signatures and round trips through Excel require.
- `bb check` prints a report for people by default, with `--json` for scripts and agents; `formatReport` in JavaScript.
- A header argument that differs from a header only in letter case or spacing now gets a "Did you mean" fix, and suggestions are the same on every platform.
- Diff details say "1 row" rather than "1 rows".

## 0.1.1 (2026-12-01)

The first release of the official libraries for the Pebble Stream Open Spreadsheet Format (PSOSF). Version 0.1.0 was never completed: its publishing stopped part-way, and registries never accept a version twice, so the first complete release is 0.1.1. Use 0.1.1 or later.

### Reading, writing and classifying

- Read and write PSOSF archives, treating every archive as untrusted input: entries are read in memory only, with limits on entry count, size, total size and compression ratio, and path traversal, reserved names and duplicate entries are refused.
- Classify an archive at one of three levels: **invalid**; **valid**, well-formed and convertible to Excel; or **compatible**, also passing every Pebble Stream check that needs no compilation (the function allow-list, references outside the spreadsheet, directive names).
- The function allow-list is Pebble Stream's published list of 135 supported spreadsheet functions, each with the first runtime version that supports it, checked by default.
- Field escaping (`psosf:` formulas, apostrophe-escaped text), canonical writing, and reading of version 1.0 archives.
- Character and length rules: no control characters, no field over Excel's 32,767-character limit, no Unicode direction controls outside data values, strict UTF-8, and warnings for names that mix Latin, Cyrillic or Greek letters.
- `psosf.model`: build, traverse and edit archives as plain Clojure data.

### Diffs and patches

- `diff` compares two archives as spreadsheets: columns matched by header, rows aligned so an insertion is one change, formulas compared relative to their own cell.
- A diff is complete, versioned data: `patch` applies it to reproduce the second archive, refusing when the first isn't the archive it was made from, and `summary` and `report` turn it into text for people.
- `bb diff`, `bb summarize` and `bb patch`; `diff`, `summarize` and `patch` in every language.

### PebbleScript checks

- The directive registry, with every directive's signature, exclusions, requirements, execution order and status.
- A PebbleScript directive parser, with both escape styles and warnings for ambiguous backslashes.
- `bb check`: one report of structural, directive and worksheet-rule errors, with a suggested fix for each, as text for people or JSON (`--json`) for scripts and AI agents (`formatReport` in JavaScript), including header arguments that don't match a header, formulas in transformed columns, repeated directives, `join` with `outer-join`, cycles between worksheets, and replacements for deprecated directives.

### Signatures

- Verify and sign archives with Ed25519 over the archive's digest list, in author and approver roles, with key custody (`device` or `service`) and an approver custody policy.
- Two-step signing for keys the library never holds: a key service, a hardware key, the Zen service.
- `bb verify`: check a signed archive against the signers' key records.

### Languages and platforms

- **Clojure and Java:** `com.pebblestream/psosf` and `com.pebblestream/psosf-directives`. The Java class `com.pebblestream.psosf.Psosf` covers every operation with ordinary Java collections in and out, and is tested from Java in CI.
- **JavaScript and TypeScript:** `@pebblestream/psosf` and `@pebblestream/psosf-directives`, for Node and browsers, with TypeScript types.
- **C:** `libpsosf`, a native shared library with a JSON interface, for Linux (x64, ARM64), macOS (x64, ARM64) and Windows (x64).
- **Python:** `pebblestream-psosf`, on `libpsosf`.
- **C# and .NET:** `PebbleStream.Psosf` on NuGet, running the shared Clojure code on ClojureCLR, with Ed25519 from BouncyCastle; the directive checks are not yet included.
- **Java on Maven Central:** both libraries are published there, signed, with sources jars, so Maven and Gradle need no extra repository.
- One implementation, written in Clojure and compiled for each platform, so every language applies exactly the same rules.

### Assurance

- A language-neutral conformance suite of 45 cases and 9 signature cases, which every language passes, and a JSON Schema of the API contract.
- Fuzzing on every build and nightly, on the JVM and in JavaScript, plus coverage-guided fuzzing of the JVM readers and differential fuzzing, in which .NET and the native library must agree with the JVM on thousands of generated inputs. Fuzzing found five bugs before release, all fixed: a stack overflow on deeply nested JSON, a regular expression built from a test's name, a directory entry that slipped past the checks, version 1.0 archives accepting tests and writing back without a name, and JSON integers too large to be read the same on every platform (now limited to ±(2⁵³ − 1)).
- Browser tests in Chromium, Firefox and WebKit, and native tests on all five platforms.
