#!/usr/bin/env bash
# Copyright 2026 Georgetown Software House, Inc.
# SPDX-License-Identifier: Apache-2.0
#
# Is a version already published on a registry?
#
#   published.sh clojars psosf 0.1.1
#   published.sh central psosf 0.1.1
#   published.sh npm psosf 0.1.1              (the package @pebblestream/psosf)
#   published.sh nuget PebbleStream.Psosf 0.1.1
#
# Exits 0 when it is published, 1 when it is not, and 2 when the registry
# couldn't be asked. The release workflow uses it before publishing anything
# (preflight) and before publishing to each registry (so re-running a release
# completes the registries that failed and skips those that succeeded).
set -uo pipefail
registry="$1"; name="$2"; version="$3"

http_status() { curl -s -o /dev/null -w '%{http_code}' --max-time 30 "$1"; }

case "$registry" in
  clojars)
    code="$(http_status "https://repo.clojars.org/com/pebblestream/$name/$version/$name-$version.pom")" ;;
  central)
    # Central's API knows at once; the public repository can lag by half an hour.
    if [ -n "${CENTRAL_USERNAME:-}" ] && [ -n "${CENTRAL_PASSWORD:-}" ]; then
      token="$(printf '%s:%s' "$CENTRAL_USERNAME" "$CENTRAL_PASSWORD" | base64 | tr -d '\n')"
      body="$(curl -s --max-time 30 -H "Authorization: Bearer $token" \
        "https://central.sonatype.com/api/v1/publisher/published?namespace=com.pebblestream&name=$name&version=$version")"
      case "$body" in
        *'"published":true'*)  exit 0 ;;
        *'"published":false'*) exit 1 ;;
      esac
    fi
    code="$(http_status "https://repo1.maven.org/maven2/com/pebblestream/$name/$version/$name-$version.pom")" ;;
  npm)
    code="$(http_status "https://registry.npmjs.org/@pebblestream%2F$name/$version")" ;;
  nuget)
    id="$(printf '%s' "$name" | tr '[:upper:]' '[:lower:]')"
    code="$(http_status "https://api.nuget.org/v3-flatcontainer/$id/$version/$id.$version.nupkg")" ;;
  *)
    echo "published.sh: unknown registry \"$registry\"" >&2; exit 2 ;;
esac

case "$code" in
  200) exit 0 ;;
  404) exit 1 ;;
  *)   echo "published.sh: couldn't tell whether $registry has $name $version (HTTP $code)" >&2; exit 2 ;;
esac
