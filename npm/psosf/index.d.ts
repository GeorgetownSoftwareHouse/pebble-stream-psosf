// Copyright 2026 Georgetown Software House, Inc.
// SPDX-License-Identifier: Apache-2.0
//
// Types for @pebblestream/psosf. The implementation is ClojureScript; these
// declarations describe the JSON-shaped contract defined in psosf.api.

/** Archive path to file text, e.g. { "manifest.json": "...", "Accounts.csv": "..." }. */
export type Entries = Record<string, string>;

export type Level = "invalid" | "valid" | "acceptable";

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
  /** Why a valid archive is not acceptable. */
  "acceptance-errors": Finding[];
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

/** Classifies an archive as invalid, valid or acceptable. */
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
