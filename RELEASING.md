# Releasing

A release is made by pushing a version tag. The [release workflow](.github/workflows/release.yml) checks that the tag matches `VERSION` and that `CHANGELOG.md` has an entry for it, runs every test, builds every artifact on every platform, and publishes a GitHub Release.

## Making a release

1. Set the version in `VERSION`, `package.json`, `npm/psosf/package.json`, `npm/psosf-directives/package.json`, `python/pyproject.toml` and `dotnet/src/PebbleStream.Psosf/PebbleStream.Psosf.csproj`. `bb version:check` confirms they agree.
2. Add an entry to `CHANGELOG.md` headed `## <version> (<date>)`. It becomes the release's notes.
3. Commit, and push to `main`. Wait for CI and the native workflow to pass.
4. Run the release script with the version:

   ```
   ./create-release.sh 0.1.0
   ```

   It checks that the version files and `CHANGELOG.md` agree, that you are on `main` with no uncommitted changes, that `main` is in step with GitHub, and that the tag doesn't exist yet. It then shows the commit and tag and asks you to confirm before tagging and pushing. `./create-release.sh 0.1.0 --dry-run` runs the checks without tagging.

5. Watch **Actions → Release**. When it finishes, the release appears under **Releases**.

## When a release fails

If a job fails while downloading dependencies with HTTP 429 (Too Many Requests) or 403 from Maven Central, it isn't a problem in the code: Maven Central is throttling the runner, and the job already retried five times over five minutes. Re-run the failed jobs later. The dependency cache makes this rare once a run has succeeded.


Registries never accept a version twice, so what to do depends on where the release stopped.

- **Before publishing.** The release workflow checks every file and confirms that the version is new on every registry ("preflight") before it publishes anything. If preflight fails, nothing has been published: fix the cause, delete the GitHub Release and tag (`gh release delete vX.Y.Z --yes --cleanup-tag` and `git tag -d vX.Y.Z`), and tag the same version again.
- **While publishing, for a passing reason** (an expired token, a network error, a registry outage). Each registry publishes independently, and the run's summary shows which failed. Fix the cause and **re-run the release workflow** (**Re-run failed jobs**). A re-run builds the same commit, skips every registry that already has the version, and completes the rest, so every registry ends up with the same code.
- **While publishing, because of a bug in the release itself.** Fix it and release the next version everywhere, with a changelog entry saying why. Never publish different code under a version that is already public anywhere.

## What a release contains

| File | For |
|---|---|
| `psosf-<version>.jar`, `psosf-directives-<version>.jar` | Clojure and Java |
| `pebblestream-psosf-<version>.tgz`, `pebblestream-psosf-directives-<version>.tgz` | npm packages, installable with `npm install <file>` |
| `libpsosf-<version>-<platform>.zip` | The native library and its headers, for Linux, macOS and Windows |
| `pebblestream_psosf-<version>-py3-none-<platform>.whl` | Python wheels, the same ones published to PyPI, installable with `pip install <file>` |
| `PebbleStream.Psosf.<version>.nupkg` | The .NET package, installable from a local folder source |
| `SHA256SUMS` | Checksums of every file, to verify a download |

## The release environment

The publish job runs in the GitHub environment `release` (**Settings → Environments**). Set it up once:

- **Deployment branches and tags:** "Selected branches and tags", with the tag rule `v*`, so only a release tag can publish.
- **Environment secrets:** the publishing secrets live here rather than in the repository: `CENTRAL_USERNAME`, `CENTRAL_PASSWORD`, `GPG_PRIVATE_KEY`, `GPG_PASSPHRASE` and `NUGET_USER`.
- **Required reviewers (optional):** an approval before publishing starts. It gives NuGet, which has no staging, a human gate.
- **Trusted publishers:** enter `release` as the environment in the npm, NuGet and PyPI trusted publisher settings.

## Publishing to registries

The release workflow publishes to each registry that is configured; without its secrets, a registry is skipped and the release is published on GitHub only.

Clojure and Java both get the jars from Maven Central, which `deps.edn`, Leiningen, Maven and Gradle all search by default. The jars are not published to Clojars: Clojars refuses a library that is also on Maven Central ("shadowing Maven Central artifacts is not allowed"), to protect against dependency confusion. Versions 0.1.0 and 0.1.1 remain on Clojars, and a project that lists Clojars still resolves later versions from Maven Central. `clojure -T:build deploy` can still deploy to Clojars by hand, but Clojars will refuse it.

| Registry | Secrets | One-time setup |
|---|---|---|
| Maven Central | `CENTRAL_USERNAME`, `CENTRAL_PASSWORD` (a Central Portal user token, not the login), `GPG_PRIVATE_KEY` (ASCII-armored), `GPG_PASSPHRASE` | Create an account at central.sonatype.com and verify the `com.pebblestream` namespace with the DNS TXT record it gives you. Create a GPG key for signing releases, and publish its public half to a key server (`gpg --keyserver keys.openpgp.org --send-keys <id>`), where Central checks signatures. |
| NuGet | `NUGET_USER` (the nuget.org profile name; no API key) | Create a nuget.org account with two-factor authentication and an organization, `PebbleStream`, to own the package. Under **Trusted Publishing**, add a policy owned by the organization for repository `GeorgetownSoftwareHouse/pebble-stream-psosf`, workflow `release.yml`. It must be used within 7 days of creation, or re-activated on that page. Ask nuget.org to reserve the `PebbleStream.*` prefix so no one else can publish under it. |
| npm | `NPM_TOKEN` for the first release only; then none | Create the `pebblestream` organization on npm. npm is ending token-based publishing from CI (January 2027), so: publish 0.1.0 with a short-lived granular token, then configure **trusted publishing** on both packages (repository `GeorgetownSoftwareHouse/pebble-stream-psosf`, workflow `release.yml`), set the repository variable `NPM_TRUSTED_PUBLISHING` to `true`, and delete the `NPM_TOKEN` secret and the token. Every later release publishes with a short-lived credential from GitHub and carries provenance. |
| PyPI | None; set the repository variable `PYPI_TRUSTED_PUBLISHING` to `true` | Create a pypi.org account with two-factor authentication, and the organization that owns the project. Under **Publishing**, add a pending publisher (it becomes the project's trusted publisher at the first upload): project `pebblestream-psosf`, owner `GeorgetownSoftwareHouse`, repository `pebble-stream-psosf`, workflow `release.yml`, environment `release`. Do the same on test.pypi.org with workflow `testpypi.yml` and environment `testpypi`, and try a release there first (below). |

npm releases are staged, not published: the workflow runs `npm stage publish`, and each version goes public when an owner of the `pebblestream` npm organization approves it on npmjs.com, on the package's page, with two-factor authentication. The trusted publisher on each package allows staging only. Approve both packages, `@pebblestream/psosf` and `@pebblestream/psosf-directives`, for each release.

To review a Maven Central release before it goes public, set the repository variable `CENTRAL_PUBLISHING` to `USER_MANAGED` (**Settings → Secrets and variables → Actions → Variables**). The release then waits on central.sonatype.com under **Publishing → Deployments** until you choose **Publish**. Remove the variable to publish automatically again.

Publishing to a registry can't be undone: a version, once published, can't be replaced. Publish only when the GitHub Release looks right.

## Trying the Python package on TestPyPI

PyPI never accepts a version twice, so before a release that changes how the wheels are built, upload them to TestPyPI and install them on each platform:

```
gh workflow run testpypi.yml --ref main -f version=0.1.3.dev1
pip install --index-url https://test.pypi.org/simple/ pebblestream-psosf==0.1.3.dev1
python -c "import psosf; print(psosf.date_to_serial('2026-10-25'))"
```

The workflow builds the wheels exactly as a release does (in `native.yml`), under the version you give it, and uploads them with TestPyPI's trusted publisher. Each run needs a new version: `.dev1`, `.dev2` and so on, which pip only installs when asked for by name. It needs the GitHub environment `testpypi` (no secrets, no tag rule) and the pending publisher on test.pypi.org described above.

The wheels are built so they install without anything else: Linux wheels in PyPA's `manylinux_2_28` containers, checked and tagged by `auditwheel` (glibc 2.28 and later: RHEL 8, Debian 10, Ubuntu 20.04 and newer); macOS wheels tagged with the oldest macOS the library was built for; Windows wheels relying on the Visual C++ runtime Python ships with. Each platform's build installs its wheel into a fresh virtual environment and calls it before uploading it. There is no source package: building one needs GraalVM, so pip on a platform without a wheel (Alpine Linux, for example) reports that no version matches rather than failing to build.

