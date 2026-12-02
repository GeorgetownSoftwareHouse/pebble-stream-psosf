# Contributing

Thank you for helping. Bug reports, conformance cases, fixes and documentation are all welcome.

## Reporting a bug

Open an issue with the smallest file or code that shows the problem, what you expected, what happened, and the version and language you used. For security problems, follow [SECURITY.md](SECURITY.md) instead.

## How the code is organized

There is one implementation, in Clojure, and every language's library is built from it: the JVM directly, JavaScript with ClojureScript, .NET with ClojureCLR, and C and Python through a GraalVM native library. So a fix is made once, in `src/` or `directives/src/`, and reaches every language. The README's repository layout section maps the folders.

## Building and testing

You need the [Clojure CLI](https://clojure.org/guides/install_clojure) and [babashka](https://babashka.org). Node.js, the .NET SDK, Python and GraalVM are needed only for those languages' tests.

```
bb test            # every JVM and JavaScript suite, including the conformance cases
bb test:jvm        # the core library on the JVM only
bb test:cljs       # the core library in JavaScript only
bb fuzz            # a short fuzzing run
```

CI runs everything, on every platform, for every pull request.

## Dependencies

Every dependency is pinned to an exact version, and `package-lock.json` records the whole npm tree, so every build installs the same code. CI installs with `npm ci`, which refuses to run when the lock file is out of date. To upgrade a tool, run `npm install <package>@<version>` and commit both files. Dependabot proposes upgrades weekly, only for versions at least two weeks old. The Clojure CLI and babashka versions are pinned in the workflows' setup-clojure steps; update them by hand, to releases at least two weeks old.

CI caches the Maven and git dependencies (`.github/actions/clojure-deps`), keyed on the dependency files, so most runs download nothing. When a run does download, it retries with backoff if Maven Central throttles it (HTTP 429) or refuses a request (403); GitHub's runners share IP addresses, so throttling can come from other projects' traffic.

## What a good pull request includes

- **A test that fails without the change.** For a change to what's valid, add a conformance case in `conformance/generate.clj` and regenerate the cases with `bb conformance:generate`, so every language is held to it.
- **The specification, when behavior changes.** The rules live in `docs/pebble-stream-open-spreadsheet-format.md`; the code follows them.
- **A line in `CHANGELOG.md`**, under the next version.

## Licensing of contributions

This project is licensed under the [Apache License 2.0](LICENSE). Under section 5 of that license, a contribution you submit is licensed under the same terms, unless you state otherwise. Only submit work you have the right to license this way.
