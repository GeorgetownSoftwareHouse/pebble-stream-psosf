// Copyright 2026 Georgetown Software House, Inc.
// SPDX-License-Identifier: Apache-2.0
//
// Types for @pebblestream/psosf-directives. The implementation is
// ClojureScript, compiled from pebblestream.directives.check.

/** Archive path to file text, e.g. { "manifest.json": "...", "Accounts.csv": "..." }. */
export type Entries = Record<string, string>;

export interface Options {
  /** Excel functions Pebble Stream accepts; compared without regard to case. */
  "allowed-functions"?: string[];
}

export interface Finding {
  /** A stable identifier, safe to match on, e.g. "unknown-header". */
  code: string;
  /** Written for people; may change between versions. */
  message: string;
  /** The worksheet the finding is on. */
  sheet?: string;
  /** The header of the column the finding refers to. */
  column?: string;
  /** The directive line the finding is about, as written. */
  directive?: string;
  /** The header argument that matched no header. */
  argument?: string;
  /** A suggested fix, when one is known. */
  fix?: string;
  /** For structural findings: the archive file and line. */
  file?: string;
  line?: number;
}

export interface Report {
  /** True when the archive is well-formed, breaks no rule, and has no compatibility errors other than a missing allow-list. */
  passed: boolean;
  level: "invalid" | "valid" | "compatible";
  errors: Finding[];
  warnings: Finding[];
  /** Why a valid archive is not compatible. */
  "compatibility-errors": Finding[];
}

export type Argument =
  | string
  | number
  | { ref: string }
  | { column: string; order: "asc" | "desc" }
  | { operator: string; column: string }
  | { operator: string; ref: string };

export type ParsedLine =
  | {
      directive: string;
      syntax: "bare" | "paren" | "colon";
      args: Argument[];
      warnings: { code: string; message: string; index: number }[];
    }
  | { error: string; text: string };

/** Checks an archive given as entries. */
export function check(entries: Entries, options?: Options): Report;
/** Unzips an archive in memory, then checks it. */
export function checkZip(bytes: Uint8Array, options?: Options): Report;
/** Parses one line of textual PebbleScript. */
export function parseLine(text: string): ParsedLine;
/** A check report as text for people: the verdict, then every finding with where it is and how to fix it. */
export function formatReport(report: Report, name?: string): string;

/** A cell reference: always sheet-qualified, e.g. "Inputs!B2" or "'Rate Table'!$C$4". */
export interface CellRef { ref: string; }

/** One line of an annotation that is not a directive. */
export interface NotationComment { comment: string; }

/**
 * A directive in JSON Notation: "directive" names it and every argument has a
 * named key. The exact keys per directive are in the PebbleScript reference and
 * in the schema notationSchema() returns.
 */
export interface NotationDirective { directive: string; [key: string]: unknown; }

export type NotationItem = NotationComment | NotationDirective;

export type TextToNotationResult =
  | {
      ok: true;
      notation: NotationItem[];
      warnings: { line: number; code: string; message: string }[];
    }
  | { ok: false; errors: { line: number; message: string }[] };

export type NotationToTextResult =
  | { ok: true; text: string }
  /** "item" is the index of the failing item when an array was given. */
  | { ok: false; errors: { item?: number; message: string }[] };

/** Textual PebbleScript (an annotation, one line per item) as JSON Notation. */
export function textToNotation(text: string): TextToNotationResult;
/** JSON Notation (one item, an array, or a JSON string of either) as canonical textual PebbleScript. */
export function notationToText(notation: NotationItem | NotationItem[] | string): NotationToTextResult;
/** The JSON Schema (2020-12) for JSON Notation. */
export function notationSchema(): object;
