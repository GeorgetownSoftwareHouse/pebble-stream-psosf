# Releasing

A release is made by pushing a version tag. The [release workflow](.github/workflows/release.yml) checks that the tag matches `VERSION` and that `CHANGELOG.md` has an entry for it, runs every test, builds every artifact on every platform, and publishes a GitHub Release.

## Making a release

1. Set the version in `VERSION`, `package.json`, `npm/psosf/package.json`, `npm/psosf-directives/package.json` and `python/pyproject.toml`. `bb version:check` confirms they agree.
2. Add an entry to `CHANGELOG.md` headed `## <version> (<date>)`. It becomes the release's notes.
3. Commit, and push to `main`. Wait for CI and the native workflow to pass.
4. Run the release script with the version:

   ```
   ./create-release.sh 0.1.0
   ```

   It checks that the version files and `CHANGELOG.md` agree, that you are on `main` with no uncommitted changes, that `main` is in step with GitHub, and that the tag doesn't exist yet. It then shows the commit and tag and asks you to confirm before tagging and pushing. `./create-release.sh 0.1.0 --dry-run` runs the checks without tagging.

5. Watch **Actions → Release**. When it finishes, the release appears under **Releases**.

If the release workflow fails, fix the cause, delete the tag (`git push --delete origin v0.1.0` and `git tag -d v0.1.0`), and tag again.

## What a release contains

| File | For |
|---|---|
| `psosf-<version>.jar`, `psosf-directives-<version>.jar` | Clojure and Java |
| `pebblestream-psosf-<version>.tgz`, `pebblestream-psosf-directives-<version>.tgz` | npm packages, installable with `npm install <file>` |
| `libpsosf-<version>-<platform>.zip` | The native library and its headers, for Linux, macOS and Windows |
| `pebblestream_psosf-<version>-py3-none-<platform>.whl` | Python wheels, installable with `pip install <file>` |
| `SHA256SUMS` | Checksums of every file, to verify a download |

## Publishing to registries

The release workflow also publishes to Clojars and npm when their tokens are configured as repository secrets (**Settings → Secrets and variables → Actions**). Without them, those steps are skipped and the release is published on GitHub only.

| Registry | Secrets | One-time setup |
|---|---|---|
| Clojars | `CLOJARS_USERNAME`, `CLOJARS_PASSWORD` (a deploy token, not the account password) | Clojars only accepts new libraries in a verified group. Verify `com.pebblestream` by adding the TXT record Clojars gives you to the `pebblestream.com` DNS. |
| npm | `NPM_TOKEN` (an automation token) | Create the `pebblestream` organization on npm, so the `@pebblestream/` packages can be published. |
| PyPI | — | Not yet: PyPI needs Linux wheels built in a `manylinux` container, so they run on older Linux systems. Until then, the wheels are attached to the GitHub Release. |
| Maven Central | — | Later, if Java users ask for it: it needs `com.pebblestream` namespace verification and signed artifacts. |

Publishing to a registry can't be undone: a version, once published, can't be replaced. Publish only when the GitHub Release looks right.
