# Regression corpus

Every input that made the Jazzer harness fail is kept here. Each run of the
nightly fuzzing job replays all of them first, so a bug that returns fails
the run at once, with an input already known.

| File | Found | Fixed |
|---|---|---|
| `regex-from-test-name` | A test's name was used in a regular expression, so `pebb[le` broke it | Test paths are matched with plain string operations |
| `json-integer-too-large-1`, `-2` | A JSON integer too large for 64 bits threw a platform exception | JSON numbers are limited to ±(2⁵³ − 1) and finite decimals |

When the fuzzer finds a new failing input, fix the bug, then add the input here
(from `target/fuzz-findings/`, or the Base64 the log prints) with a row above.
