# Changelog

## 0.1.0

- Read, write and classify PSOSF archives on the JVM and in JavaScript.
- Three levels: invalid, valid (well-formed and convertible to Excel), acceptable (passes the Pebble Stream checks that need no compilation).
- Hostile-input archive reading, field escaping, canonical writing, version 1.0 reading.
- `psosf.model`: pure functions to build, traverse and edit archives as Clojure data.
- `psosf.api`, a JSON-shaped contract for language adapters; a Java entry point; an npm package with TypeScript types.
- The API contract as JSON Schema (version 1), and a language-neutral conformance suite of 34 cases.
- Worksheet rules: `pebblestream.directives.schema/spreadsheet-errors` checks repeated directives, join with outer-join, header arguments against actual headers, formulas in transformed columns, cycles formed by directives or formula references, `ignore` on connected worksheets, formula references to worksheets missing from the archive (such as a fragment's undeclared dependency), `blank` in `allowed-values`, and suggests replacements for deprecated `group-*` directives.
- `pebblestream.directives.check` and `bb check`: one report of structural, directive and worksheet-rule errors for an archive, as JSON, with fixes; a PebbleScript directive-line parser (`pebblestream.directives.parse`).
- Signatures: `psosf.sign` verifies and signs archives (Ed25519 over the digest list, as specified) on the JVM and in JavaScript (WebCrypto), with key custody (`device` or `service`) and an approver custody policy; `bb verify` checks a signed archive; nine signature conformance cases.
- README badges: build, native and nightly fuzzing status, plus live counts of conformance cases passed and fuzzing inputs checked.
- Character and length rules: no control characters, no field over 32,767 characters, no direction controls outside data values, strict UTF-8, warnings for mixed-script names; seven new conformance cases (41 in all).
- Fuzzing: property tests on the JVM and in JavaScript on every run, long nightly runs and a Jazzer harness; JSON nesting is now limited to 256 levels, after fuzzing found a stack overflow.
- Two-step signing (`signing-message`, `attach-signature`) on every platform, for keys held in a key service or hardware.
- `libpsosf`: the library as a native shared library with a C interface, built with GraalVM native-image for Linux, macOS and Windows.
- The Python package `pebblestream-psosf`, on `libpsosf`: classify, read, write, sign and verify, tested against the shared conformance suites.
- Browser tests: the conformance and signature suites in Chromium, Firefox and WebKit.
- `time-series`: the Data Service directive, in the registry, the checks and the PebbleScript Reference.
- `@pebblestream/psosf-directives`: the check and the directive parser as an npm package for Node and the browser, with TypeScript types.
- `psosf-directives`: the PebbleScript directive registry and the directive string parser.
