#!/usr/bin/env bash
# Copyright 2026 Georgetown Software House, Inc.
# SPDX-License-Identifier: Apache-2.0
#
# Tags a release and pushes the tag, which starts the release workflow.
#
#   ./create-release.sh 0.1.0            check, confirm, tag and push
#   ./create-release.sh 0.1.0 --dry-run  check only
#
# Refuses to tag unless the version files and CHANGELOG.md agree, the
# working tree is clean, and main is in step with GitHub. See RELEASING.md.
set -euo pipefail
cd "$(dirname "$0")"

fail() { echo "create-release: $*" >&2; exit 1; }

version="${1:-}"
dry_run="${2:-}"
[ -n "$version" ] || fail "usage: ./create-release.sh <version> [--dry-run], e.g. ./create-release.sh 0.1.0"
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || fail "\"$version\" is not a version like 0.1.0"
[ -z "$dry_run" ] || [ "$dry_run" = "--dry-run" ] || fail "unknown option \"$dry_run\""
tag="v$version"

# ---- the version files agree ------------------------------------------------
json_version() { sed -n 's/^  "version": "\([^"]*\)".*/\1/p' "$1" | head -1; }
check_version() {
  local file="$1" found="$2"
  [ "$found" = "$version" ] || fail "$file has version \"$found\", not $version. Update it, commit, and run this again."
}
check_version VERSION "$(tr -d '[:space:]' < VERSION)"
check_version package.json "$(json_version package.json)"
check_version npm/psosf/package.json "$(json_version npm/psosf/package.json)"
check_version npm/psosf-directives/package.json "$(json_version npm/psosf-directives/package.json)"
check_version python/pyproject.toml "$(sed -n 's/^version = "\([^"]*\)".*/\1/p' python/pyproject.toml | head -1)"
check_version dotnet/src/PebbleStream.Psosf/PebbleStream.Psosf.csproj "$(sed -n 's/.*<Version>\([^<]*\)<\/Version>.*/\1/p' dotnet/src/PebbleStream.Psosf/PebbleStream.Psosf.csproj | head -1)"
grep -q "^## $version " CHANGELOG.md || fail "CHANGELOG.md has no entry headed \"## $version (date)\"."

# ---- the repository is ready ------------------------------------------------
[ "$(git rev-parse --abbrev-ref HEAD)" = "main" ] || fail "releases are tagged on main; you are on $(git rev-parse --abbrev-ref HEAD)."
[ -z "$(git status --porcelain)" ] || fail "there are uncommitted changes. Commit or stash them first."
git fetch --quiet origin main --tags
[ "$(git rev-parse HEAD)" = "$(git rev-parse origin/main)" ] || fail "main is not in step with GitHub. Push or pull first."
if git rev-parse -q --verify "refs/tags/$tag" >/dev/null; then
  fail "the tag $tag already exists."
fi

echo "Ready to release PSOSF $version:"
echo "  commit  $(git log -1 --format='%h %s')"
echo "  tag     $tag, pushed to $(git remote get-url origin)"
echo "Pushing the tag starts the release workflow, which publishes a public GitHub Release."

if [ "$dry_run" = "--dry-run" ]; then
  echo "Dry run: nothing was tagged."
  exit 0
fi

read -r -p "Release $version? [y/N] " answer
[[ "$answer" =~ ^[Yy]$ ]] || { echo "Cancelled."; exit 1; }

git tag -a "$tag" -m "PSOSF $version"
git push origin "$tag"
echo "Pushed $tag. Follow the release under Actions → Release."
