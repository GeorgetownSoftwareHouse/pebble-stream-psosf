#!/usr/bin/env bash
# Copyright 2026 Georgetown Software House, Inc.
# SPDX-License-Identifier: Apache-2.0
#
# Signs, checksums and uploads target/central/ (from clojure -T:build
# central-bundle) to Maven Central through the Central Portal.
#
# Environment:
#   CENTRAL_USERNAME, CENTRAL_PASSWORD   a Central Portal user token (not the login)
#   GPG_PRIVATE_KEY                      the ASCII-armored signing key
#   GPG_PASSPHRASE                       its passphrase
#   CENTRAL_PUBLISHING                   AUTOMATIC (publish once validated) or
#                                        USER_MANAGED (wait for a click); default AUTOMATIC
set -euo pipefail
cd "$(dirname "$0")/../.."

[ -d target/central ] || { echo "Run clojure -T:build central-bundle first." >&2; exit 1; }
version="$(tr -d '[:space:]' < VERSION)"

# Import the signing key into a throwaway keyring.
export GNUPGHOME="$(mktemp -d)"
printf '%s' "$GPG_PRIVATE_KEY" | gpg --batch --quiet --import

# Sign every jar and pom, then checksum every file, signatures included.
find target/central -type f \( -name '*.jar' -o -name '*.pom' \) | while read -r f; do
  gpg --batch --yes --quiet --pinentry-mode loopback --passphrase "$GPG_PASSPHRASE" --armor --detach-sign "$f"
done
find target/central -type f ! -name '*.md5' ! -name '*.sha1' | while read -r f; do
  md5sum  < "$f" | cut -d' ' -f1 > "$f.md5"
  sha1sum < "$f" | cut -d' ' -f1 > "$f.sha1"
done

bundle="target/central-bundle-$version.zip"
rm -f "$bundle"
(cd target/central && zip -q -r "../$(basename "$bundle")" .)

token="$(printf '%s:%s' "$CENTRAL_USERNAME" "$CENTRAL_PASSWORD" | base64 | tr -d '\n')"
deployment="$(curl --fail-with-body --silent --show-error \
  -H "Authorization: Bearer $token" \
  -F "bundle=@$bundle" \
  "https://central.sonatype.com/api/v1/publisher/upload?name=psosf-$version&publishingType=${CENTRAL_PUBLISHING:-AUTOMATIC}")"
echo "Uploaded $bundle to Maven Central as deployment $deployment."
echo "Central validates it, then publishes; follow it at https://central.sonatype.com/publishing/deployments"
