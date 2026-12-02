// Copyright 2026 Georgetown Software House, Inc.
// SPDX-License-Identifier: Apache-2.0
//
// Types for @pebblestream/psosf. The implementation is ClojureScript; these
// declarations describe the JSON-shaped contract defined in psosf.api.

/** Archive path to file text, e.g. { "manifest.json": "...", "Accounts.csv": "..." }. */
export type Entries = Record<string, string>;

export type Level = "invalid" | "valid" | "compatible";

export interface Finding {
  code: string;
  message: string;
  file?: string;
  line?: number;
  /** The header of the column the finding refers to. */
  column?: string;
  fix?: string;
}

export interface Content {
  kind: "text" | "formula";
  /** For a formula, the formula text beginning with "=". */
  text: string;
}

export interface AnnotationLine {
  kind: "directive" | "comment";
  text: string;
}

export interface Column {
  header: string;
  type: "text" | "number" | "boolean" | "date";
  annotation: AnnotationLine[];
  /** The line 3 style object, or null. */
  style: Record<string, unknown> | null;
}

export interface Sheet {
  name: string;
  columns: Column[];
  rows: Content[][];
}

export interface Test {
  json: Record<string, unknown> | null;
  inputs: Record<string, string>;
  expected: Record<string, string>;
}

export interface Archive {
  version: "1.0" | "1.1";
  manifest: Record<string, unknown> | null;
  sheets: Sheet[];
  tests: Record<string, Test>;
  signatures: string | null;
}

export interface Options {
  /** Excel functions Pebble Stream accepts; compared without regard to case. */
  "allowed-functions"?: string[];
}

export interface ClassifyResult {
  level: Level;
  errors: Finding[];
  warnings: Finding[];
  /** Why a valid archive is not compatible. */
  "compatibility-errors": Finding[];
  archive: Archive;
}

export interface ReadResult {
  archive: Archive;
  errors: Finding[];
  warnings: Finding[];
}

export interface Limits {
  maxEntries?: number;
  maxEntryBytes?: number;
  maxTotalBytes?: number;
  maxRatio?: number;
}

export interface UnzipResult {
  entries: Entries;
  errors: Finding[];
}

/** A signer's public key, as the Zen service returns it for a key id. */
export interface KeyRecord {
  "key-id": string;
  /** Base64 of the raw 32-byte Ed25519 public key. */
  "public-key": string;
  owner?: { kind: "human" | "agent"; id: string };
  "registered-at"?: string;
  "revoked-at"?: string | null;
  /** Who holds the private key: the signer's device, or the Zen service. Default "device". */
  custody?: "device" | "service";
}

export interface Signer {
  kind: "human" | "agent";
  id: string;
  /** For an agent: the model that produced the work. */
  model?: string;
}

export interface VerifyOptions {
  /** ISO 8601 UTC time the archive was received; a key revoked after this still vouches for it. */
  receivedAt?: string;
  /** Custodies an approver's key may have, e.g. ["device"]. Any when absent. */
  approverCustody?: ("device" | "service")[];
}

export interface SignatureResult {
  "key-id": string;
  role: "author" | "approver";
  signer: Signer;
  "signed-at": string;
  custody?: "device" | "service";
  valid: boolean;
  /** Why the signature is invalid. */
  reason?: string;
}

export interface VerifyResult {
  status: "unsigned" | "verified" | "failed";
  digests?: { match: boolean; changed: string[]; added: string[]; removed: string[] };
  signatures: SignatureResult[];
  errors: { code: string; message: string }[];
}

export interface SignOptions {
  /** A WebCrypto Ed25519 private key; it may be non-extractable. */
  privateKey: CryptoKey;
  keyId: string;
  role: "author" | "approver";
  signer: Signer;
  /** ISO 8601 UTC time. Defaults to now. */
  signedAt?: string;
}

/** Verifies an archive's signatures. */
export function verify(
  entries: Entries,
  keys: KeyRecord[] | ((keyId: string) => KeyRecord | null | Promise<KeyRecord | null>),
  options?: VerifyOptions
): Promise<VerifyResult>;
/** Adds a signature, without changing any other file. */
export function sign(entries: Entries, options: SignOptions): Promise<Entries>;
/** A cell in PSOSF field form: "psosf:=C2<0" for a formula, "'=x" for escaped text, "435" for plain text. */
export type Field = string;

/** One worksheet's changes. Rows are numbered as in Excel: the header row is row 1. */
export interface SheetChanges {
  sheet: string;
  rows: { from: number; to: number };
  columns: { from: string[]; to: string[] };
  "columns-added"?: Array<{ column: string; header: string; type: string; annotation: string; style?: unknown; values: Record<string, Field> }>;
  "columns-removed"?: Array<{ column: string; header: string; type: string; annotation: string; style?: unknown }>;
  "columns-changed"?: Array<{
    column: string;
    type?: { from: string; to: string };
    style?: { from: unknown; to: unknown };
    annotation?: { from: string; to: string };
  }>;
  "rows-changed"?: Array<{
    "from-row": number;
    "to-row": number;
    cells: Array<{ column: string; from: Field; to: Field; kind: "value" | "formula" | "formula-to-value" | "value-to-formula" }>;
  }>;
  "rows-added"?: Array<{ row: number; cells: Record<string, Field> }>;
  "rows-removed"?: Array<{ row: number; cells: Record<string, Field> }>;
}

/** A complete, versioned description of the changes between two archives; patch applies it. */
export interface Diff {
  "psosf-diff": 1;
  identical: boolean;
  comparable: boolean;
  manifest?: Array<{ field: string; from?: unknown; to?: unknown }>;
  "sheet-order"?: { from: string[]; to: string[] };
  "sheets-added"?: Array<{ sheet: string; columns: unknown[]; rows: Field[][] }>;
  "sheets-removed"?: Array<{ sheet: string; columns: unknown[]; rows: Field[][] }>;
  "sheets-changed"?: SheetChanges[];
  tests?: { added?: Record<string, unknown>; removed?: Record<string, unknown>; changed?: Record<string, { from: unknown; to: unknown }> };
  signatures?: { from: string | null; to: string | null };
  /** Present when either archive can't be read; such a diff can't be applied. */
  errors?: { from: unknown[]; to: unknown[] };
  files?: { added?: string[]; removed?: string[]; changed?: string[] };
}

/** The changes between two archives. */
export function diff(from: Entries, to: Entries): Diff;
/** The changes between two .psosf files' bytes. */
export function diffZip(from: Uint8Array, to: Uint8Array): Diff;
/**
 * A diff for people: a one-paragraph summary; details in Markdown, saying which formulas,
 * data, directives and columns changed, to what, and where (input worksheets give row
 * numbers); and a compact report, one line per change.
 */
export function summarize(diff: Diff, options?: { maxRows?: number }): { summary: string; details: string; report: string[] };
/** Applies a diff to the archive it was made from. Throws when the archive isn't the one the diff expects. */
export function patch(entries: Entries, diff: Diff): Entries;

/** A node of a parsed formula. start and end are character offsets into the formula (0 is the =),
 * with end just past the node; positions inside a named node's expr count from the start of its
 * formula. Numbers keep their exact text, so the runtime decides how to represent them. */
export interface FormulaNode {
  type: "number" | "string" | "boolean" | "error" | "ref" | "range" | "name" | "named" | "function" | "missing"
      | "unary" | "percent" | "binary" | "intersect" | "union" | "array" | "implicit" | "spill";
  start: number;
  end: number;
  op?: string;
  name?: string;
  text?: string;
  value?: string | boolean;
  kind?: "cell" | "columns" | "rows";
  sheet?: string;
  col?: string;
  row?: number;
  "to-col"?: string;
  "to-row"?: number;
  "col-abs?"?: boolean;
  "row-abs?"?: boolean;
  formula?: string;
  parens?: boolean;
  args?: FormulaNode[];
  items?: FormulaNode[];
  rows?: FormulaNode[][];
  arg?: FormulaNode;
  left?: FormulaNode;
  right?: FormulaNode;
  from?: FormulaNode;
  to?: FormulaNode;
  expr?: FormulaNode;
}

export type ParseFormulaResult =
  | { ok: true; ast: FormulaNode }
  | { ok: false; error: { message: string; position: number } };

export interface ParseFormulaOptions {
  /** Named formulas to resolve: each name and its formula text, such as { interest: "ROUND(A23-17,2)" }. */
  names?: Record<string, string>;
}

/** Parses an Excel formula (text beginning with =) into its syntax tree. */
export function parseFormula(formula: string, options?: ParseFormulaOptions & { format?: "json" }): ParseFormulaResult;
/** The syntax tree as EDN text, for Clojure readers: {:ast node} or {:error {:message ... :position ...}},
 * identical on every platform. */
export function parseFormula(formula: string, options: ParseFormulaOptions & { format: "edn" }): string;

export interface SigningDetails {
  keyId: string;
  role: "author" | "approver";
  signer: Signer;
  /** ISO 8601 UTC time. Pass the same value to signingMessage and attachSignature. */
  signedAt: string;
  /** Base64 of the raw 32-byte public key; when given, attachSignature checks the signature first. */
  publicKey?: string;
}

/** Signing in two steps, for a key the library cannot hold: the exact text to sign. Sign its UTF-8 bytes with Ed25519. */
export function signingMessage(entries: Entries, details: SigningDetails): Promise<string>;
/** Adds a signature made over signingMessage(entries, details), given as Base64. */
export function attachSignature(entries: Entries, details: SigningDetails, signature: string): Promise<Entries>;

/** The Base64 of a public key's raw 32 bytes, the form registered with the Zen service. */
export function exportPublicKey(publicKey: CryptoKey): Promise<string>;

/** Classifies an archive as invalid, valid or compatible. */
export function classify(entries: Entries, options?: Options): ClassifyResult;
/** Reads an archive into data. */
export function read(entries: Entries): ReadResult;
/** Writes an archive in canonical form, as format version 1.1. */
export function write(archive: Archive): Entries;
/** Reads a ZIP archive into entries, in memory, with size and ratio limits. */
export function unzip(bytes: Uint8Array, limits?: Limits): UnzipResult;
/** Writes entries to a ZIP archive, in path order. */
export function zip(entries: Entries): Uint8Array;
/** Unzips, then classifies. */
export function classifyZip(bytes: Uint8Array, options?: Options): ClassifyResult;

// ---- PebbleScript: text and JSON Notation ---------------------------------------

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
