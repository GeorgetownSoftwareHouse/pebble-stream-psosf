#!/usr/bin/env node
// Copyright 2026 Georgetown Software House, Inc.
// SPDX-License-Identifier: Apache-2.0
//
// PSOSF tools for agents, on the official libraries (@pebblestream/psosf and
// @pebblestream/psosf-directives).
//
//   node psosf.mjs check  PATH [--json] [--allow SUM,IF,...]   PATH: a folder or a .psosf file
//   node psosf.mjs pack   FOLDER OUT.psosf
//   node psosf.mjs unpack FILE.psosf FOLDER
//   node psosf.mjs diff   BEFORE AFTER [--json]                 each a folder or a .psosf file
//   node psosf.mjs to-json [FILE|-]                            PebbleScript text -> JSON Notation
//   node psosf.mjs to-text [FILE|-]                            JSON Notation -> PebbleScript text
//
// check exits 0 when the archive passed, 1 when it did not, 2 on a usage error.
// to-json and to-text read stdin when no file (or -) is given, and exit 0 on
// success, 1 when the input can't be converted (errors on stderr, by line or item).
// The libraries are loaded from PSOSF_TOOLS (default /tmp/psosf-tools) and
// installed there with npm on first use.

import { execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { pathToFileURL } from "node:url";

const TOOLS = process.env.PSOSF_TOOLS || "/tmp/psosf-tools";
const PACKAGES = ["@pebblestream/psosf", "@pebblestream/psosf-directives"];

function usage(message) {
  if (message) console.error(message);
  console.error(`Usage:
  node psosf.mjs check  PATH [--json] [--allow SUM,IF,...]
  node psosf.mjs pack   FOLDER OUT.psosf
  node psosf.mjs unpack FILE.psosf FOLDER
  node psosf.mjs diff   BEFORE AFTER [--json]
  node psosf.mjs to-json [FILE|-]
  node psosf.mjs to-text [FILE|-]`);
  process.exit(2);
}

// ---- Loading the libraries ----------------------------------------------------------

async function load(name) {
  const dir = path.join(TOOLS, "node_modules", ...name.split("/"));
  if (!fs.existsSync(path.join(dir, "package.json"))) {
    console.error(`Installing ${PACKAGES.join(" and ")} into ${TOOLS} (first use only)...`);
    fs.mkdirSync(TOOLS, { recursive: true });
    execFileSync("npm", ["install", "--silent", "--no-audit", "--no-fund", "--prefix", TOOLS, ...PACKAGES],
                 { stdio: ["ignore", "ignore", "inherit"] });
  }
  const manifest = JSON.parse(fs.readFileSync(path.join(dir, "package.json"), "utf8"));
  const entry = manifest.exports?.["."]?.import ?? manifest.module ?? manifest.main;
  return import(pathToFileURL(path.join(dir, entry)).href);
}

// ---- Folders and archives -----------------------------------------------------------

// The files a PSOSF archive may hold: the manifest, signatures, worksheet files
// in the root, and the tests folder. Hidden files (.DS_Store and the like) are
// skipped; anything else is read, so the checker can report it as unexpected.
function readFolder(root) {
  const entries = {};
  const walk = (dir, prefix) => {
    for (const d of fs.readdirSync(dir, { withFileTypes: true }).sort((a, b) => a.name.localeCompare(b.name))) {
      if (d.name.startsWith(".")) continue;
      const full = path.join(dir, d.name);
      const name = prefix + d.name;
      if (d.isDirectory()) walk(full, name + "/");
      else entries[name] = fs.readFileSync(full, "utf8");
    }
  };
  walk(root, "");
  return entries;
}

async function readPath(p) {
  const core = await load("@pebblestream/psosf");
  if (fs.statSync(p).isDirectory()) return { entries: readFolder(p), errors: [] };
  return core.unzip(new Uint8Array(fs.readFileSync(p)));
}

// ---- The report for people ----------------------------------------------------------

function levelText(level) {
  return { invalid: "not a valid PSOSF archive",
           valid: "valid PSOSF, not Pebble Stream compatible",
           compatible: "Pebble Stream compatible" }[level] ?? level;
}

function where(f) {
  const parts = [f.file ?? (f.sheet ? `worksheet "${f.sheet}"` : null),
                 f.line != null ? `line ${f.line}` : null,
                 f.column ? `column "${f.column}"` : null].filter(Boolean);
  return parts.length ? parts.join(", ") + ": " : "";
}

// The same text as the library's formatReport, for library versions without it.
function reportText(r, name) {
  const errors = r.errors ?? [], warnings = r.warnings ?? [];
  const compat = (r["compatibility-errors"] ?? []).filter((f) => f.code !== "allow-list-not-configured");
  const verdict = !r.passed && r.level === "compatible" && errors.length
    ? "the format is Pebble Stream compatible, but its PebbleScript or worksheets break the rules below"
    : levelText(r.level);
  const lines = [`${name ? name + ": " : ""}${r.passed ? "PASSED" : "FAILED"} (${verdict})`];
  const section = (title, mark, fs) => {
    if (!fs.length) return;
    lines.push("", `${title} (${fs.length})`);
    for (const f of fs) lines.push(`  ${mark} ${where(f)}${f.message}` + (f.fix ? `\n      Fix: ${f.fix}` : ""));
  };
  section("Errors", "✗", errors);
  section("Compatibility errors", "✗", compat);
  section("Warnings", "!", warnings);
  if (r.passed && !warnings.length) lines.push("No problems found.");
  return lines.join("\n");
}

// ---- Commands -----------------------------------------------------------------------

async function check(args) {
  const target = args.find((a, i) => !a.startsWith("--") && args[i - 1] !== "--allow");
  if (!target || !fs.existsSync(target)) usage(target ? `No such file or folder: ${target}` : "check needs a folder or a .psosf file");
  const allowAt = args.indexOf("--allow");
  const options = allowAt >= 0 ? { "allowed-functions": (args[allowAt + 1] ?? "").split(",").filter(Boolean) } : {};
  const directives = await load("@pebblestream/psosf-directives");
  const { entries, errors } = await readPath(target);
  const report = errors.length
    ? { passed: false, level: "invalid", errors, warnings: [], "compatibility-errors": [] }
    : directives.check(entries, options);
  if (args.includes("--json")) console.log(JSON.stringify(report, null, 2));
  else console.log((directives.formatReport ?? reportText)(report, path.basename(path.resolve(target))));
  process.exit(report.passed ? 0 : 1);
}

async function pack([folder, out]) {
  if (!folder || !out) usage("pack needs a folder and an output file");
  const core = await load("@pebblestream/psosf");
  let entries = readFolder(folder);
  const result = core.classify(entries);
  // A readable archive is rewritten in canonical form (quoting only where CSV requires it,
  // sorted manifest keys), so the same spreadsheet always produces the same bytes, which
  // signatures and round trips through Excel depend on. An unreadable one is zipped as is.
  let canonical = false;
  if (result.level !== "invalid") {
    entries = core.write(core.read(entries).archive);
    canonical = true;
  }
  fs.writeFileSync(out, core.zip(entries));
  console.log(`Wrote ${out}: ${Object.keys(entries).length} files, ${levelText(result.level)}${canonical ? ", in canonical form" : ""}.`);
  if (result.level === "invalid") console.log(`Run: node psosf.mjs check ${out}`);
}

async function unpack([file, folder]) {
  if (!file || !folder) usage("unpack needs a .psosf file and an output folder");
  const { entries, errors } = await readPath(file);
  if (errors.length) {
    console.log(reportText({ passed: false, level: "invalid", errors, warnings: [] }, path.basename(file)));
    process.exit(1);
  }
  for (const [name, text] of Object.entries(entries)) {
    const target = path.resolve(folder, ...name.split("/"));
    if (!target.startsWith(path.resolve(folder) + path.sep)) {
      console.error(`Refusing ${name}: it would be written outside ${folder}.`);
      process.exit(1);
    }
    fs.mkdirSync(path.dirname(target), { recursive: true });
    fs.writeFileSync(target, text);
  }
  console.log(`Unpacked ${Object.keys(entries).length} files into ${folder}.`);
}

// What changed between two versions: Markdown details for people, or the full
// versioned diff as JSON. Exits 0 when they are identical, 1 when they differ.
async function diff(args) {
  const [before, after] = args.filter((a) => !a.startsWith("--"));
  if (!before || !after) usage("diff needs two folders or .psosf files");
  const core = await load("@pebblestream/psosf");
  const a = await readPath(before), b = await readPath(after);
  for (const [p, r] of [[before, a], [after, b]])
    if (r.errors.length) { console.log(reportText({ passed: false, level: "invalid", errors: r.errors, warnings: [] }, path.basename(p))); process.exit(2); }
  const d = core.diff(a.entries, b.entries);
  if (args.includes("--json")) console.log(JSON.stringify(d, null, 2));
  else console.log(core.summarize(d).details);
  process.exit(d.identical ? 0 : 1);
}

// ---- PebbleScript text and JSON Notation ----------------------------------------------

async function notation() {
  const directives = await load("@pebblestream/psosf-directives");
  if (!directives.textToNotation) {
    console.error(`The installed @pebblestream/psosf-directives is too old for JSON Notation (0.1.2 or later is needed).
Update it with: npm install --prefix ${TOOLS} @pebblestream/psosf-directives@latest`);
    process.exit(2);
  }
  return directives;
}

function readInput(file) {
  return !file || file === "-" ? fs.readFileSync(0, "utf8") : fs.readFileSync(file, "utf8");
}

function failed(errors) {
  for (const e of errors)
    console.error(`${e.line ? `line ${e.line}: ` : e.item !== undefined ? `item ${e.item}: ` : ""}${e.message}`);
  process.exit(1);
}

// Text to JSON Notation: an array, one item per line. Warnings go to stderr.
async function toJson([file]) {
  const r = (await notation()).textToNotation(readInput(file));
  if (!r.ok) failed(r.errors);
  console.log(JSON.stringify(r.notation, null, 2));
  for (const w of r.warnings) console.error(`line ${w.line}: ${w.code}: ${w.message}`);
}

// JSON Notation (one item or an array) to canonical text.
async function toText([file]) {
  const r = (await notation()).notationToText(readInput(file));
  if (!r.ok) failed(r.errors);
  console.log(r.text);
}

const [command, ...args] = process.argv.slice(2);
const commands = { check, pack, unpack, diff, "to-json": toJson, "to-text": toText };
if (!commands[command]) usage(command ? `Unknown command: ${command}` : undefined);
await commands[command](args);
