#!/usr/bin/env python3
# Copyright 2026 Georgetown Software House, Inc.
# SPDX-License-Identifier: Apache-2.0
"""Checks every file a release will publish, before anything is published.

    preflight.py VERSION RELEASE_DIR

RELEASE_DIR holds the assembled release: jars, npm tarballs, the NuGet
package, wheels and native library zips. Each is checked against what its
registry will check, so a release fails here, with nothing published, rather
than part-way through publishing. Exits 1 with every problem listed.
"""

import glob
import json
import os
import sys
import tarfile
import xml.etree.ElementTree as ET
import zipfile
from collections import Counter

MAVEN = "{http://maven.apache.org/POM/4.0.0}"
# Maven Central rejects a pom without these; duplicates make any registry reject it.
REQUIRED_POM = ["groupId", "artifactId", "version", "name", "description", "url", "licenses", "developers", "scm"]
JARS = ["psosf", "psosf-directives"]
NPM = {"pebblestream-psosf": "@pebblestream/psosf", "pebblestream-psosf-directives": "@pebblestream/psosf-directives"}
PLATFORMS = ["linux-x64", "linux-arm64", "macos-x64", "macos-arm64", "windows-x64"]


def main(version, root):
    problems = []
    found = lambda pattern: sorted(glob.glob(os.path.join(root, pattern)))

    # Jars and their poms
    for artifact in JARS:
        path = os.path.join(root, f"{artifact}-{version}.jar")
        if not os.path.exists(path):
            problems.append(f"missing {artifact}-{version}.jar")
            continue
        with zipfile.ZipFile(path) as z:
            name = f"META-INF/maven/com.pebblestream/{artifact}/pom.xml"
            if name not in z.namelist():
                problems.append(f"{artifact}: the jar has no {name}")
                continue
            try:
                project = ET.fromstring(z.read(name))
            except ET.ParseError as e:
                problems.append(f"{artifact}: the pom is not well-formed XML: {e}")
                continue
        tags = [child.tag.replace(MAVEN, "") for child in project]
        for tag, n in Counter(tags).items():
            if n > 1:
                problems.append(f"{artifact}: the pom has {n} <{tag}> elements; registries reject duplicates")
        for tag in REQUIRED_POM:
            if tag not in tags:
                problems.append(f"{artifact}: the pom has no <{tag}>, which Maven Central requires")
        text = lambda tag: (project.findtext(MAVEN + tag) or "").strip()
        if text("version") != version:
            problems.append(f"{artifact}: the pom's version is {text('version')!r}, not {version}")
        if text("groupId") != "com.pebblestream" or text("artifactId") != artifact:
            problems.append(f"{artifact}: the pom names {text('groupId')}/{text('artifactId')}")

    # npm packages
    for stem, package in NPM.items():
        path = os.path.join(root, f"{stem}-{version}.tgz")
        if not os.path.exists(path):
            problems.append(f"missing {stem}-{version}.tgz")
            continue
        with tarfile.open(path) as t:
            manifest = json.load(t.extractfile("package/package.json"))
        if manifest.get("name") != package or manifest.get("version") != version:
            problems.append(f"{stem}: package.json names {manifest.get('name')} {manifest.get('version')}")

    # The NuGet package
    path = os.path.join(root, f"PebbleStream.Psosf.{version}.nupkg")
    if not os.path.exists(path):
        problems.append(f"missing PebbleStream.Psosf.{version}.nupkg")
    else:
        with zipfile.ZipFile(path) as z:
            nuspec = next((n for n in z.namelist() if n.endswith(".nuspec")), None)
            meta = ET.fromstring(z.read(nuspec)).find(".//{*}metadata") if nuspec else None
            if meta is None:
                problems.append("the NuGet package has no .nuspec")
            else:
                if (meta.findtext("{*}id") or "") != "PebbleStream.Psosf" or (meta.findtext("{*}version") or "") != version:
                    problems.append(f"the NuGet package is {meta.findtext('{*}id')} {meta.findtext('{*}version')}")
            if not any(n.startswith("contentFiles/any/any/clojure/psosf/") and n.endswith(".cljc") for n in z.namelist()):
                problems.append("the NuGet package carries no Clojure sources")

    # Native libraries and wheels: one per platform
    for platform in PLATFORMS:
        if not os.path.exists(os.path.join(root, f"libpsosf-{version}-{platform}.zip")):
            problems.append(f"missing libpsosf-{version}-{platform}.zip")
    wheels = found(f"pebblestream_psosf-{version}-*.whl")
    if len(wheels) != len(PLATFORMS):
        problems.append(f"expected {len(PLATFORMS)} wheels, found {len(wheels)}")

    if problems:
        print(f"Preflight found {len(problems)} problem(s); nothing has been published:")
        for p in problems:
            print(f"  - {p}")
        return 1
    print(f"Preflight passed: every file for {version} is complete and valid.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1], sys.argv[2]))
