#!/usr/bin/env bash
# Copyright 2026 Georgetown Software House, Inc.
# SPDX-License-Identifier: Apache-2.0
#
# Publishes a badge as shields.io endpoint JSON on the repository's `badges`
# branch, creating the branch the first time. The README renders it with
#   https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/<repo>/badges/<name>.json
#
#   publish-badge.sh NAME LABEL MESSAGE COLOR
#
# Needs GITHUB_TOKEN with contents: write, and GITHUB_REPOSITORY, both of
# which GitHub Actions provides.
set -euo pipefail
name="$1"; label="$2"; message="$3"; color="$4"

dir="$(mktemp -d)"
remote="https://x-access-token:${GITHUB_TOKEN}@github.com/${GITHUB_REPOSITORY}.git"
if ! git clone --quiet --depth 1 --branch badges "$remote" "$dir" 2>/dev/null; then
  git init --quiet "$dir"
  git -C "$dir" checkout --quiet --orphan badges
  git -C "$dir" remote add origin "$remote"
fi
cd "$dir"
git config user.name "github-actions[bot]"
git config user.email "41898282+github-actions[bot]@users.noreply.github.com"

printf '{"schemaVersion":1,"label":"%s","message":"%s","color":"%s"}\n' "$label" "$message" "$color" > "$name.json"
git add "$name.json"
if git diff --cached --quiet; then
  echo "Badge $name unchanged"
  exit 0
fi
git commit --quiet -m "Badge: $name: $message"

# Another workflow may publish a badge at the same moment: rebase and retry.
for attempt in 1 2 3; do
  if git push --quiet origin HEAD:badges; then
    echo "Published badge $name: $message"
    exit 0
  fi
  git pull --quiet --rebase origin badges
done
echo "Could not publish badge $name" >&2
exit 1
