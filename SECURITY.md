# Security

These libraries read untrusted files and verify signatures, so we take security reports seriously and act on them quickly.

## Reporting a vulnerability

**Please don't report security problems in public issues.** Report them privately, either way:

- **GitHub:** this repository's **Security** tab → **Report a vulnerability**.
- **Email:** support@pebblestream.com, with "Security" in the subject.

Include what you found, how to reproduce it (a PSOSF file or a few lines of code is ideal), and which version and language you used. We'll acknowledge your report within three business days, keep you informed as we fix it, and credit you in the release notes unless you'd rather we didn't.

## What counts

Anything that breaks a guarantee the [specification](docs/pebble-stream-open-spreadsheet-format.md) or the README makes, for example:

- a file that crashes a reader, exhausts memory or hangs it, rather than being reported invalid;
- a file classified valid or compatible that breaks the specification's rules;
- a signature that verifies when it shouldn't, or content that changes without verification failing;
- different results for the same input in different languages.

## Supported versions

Fixes go into the latest release. While the libraries are at version 0.x, we don't backport fixes to earlier releases.
