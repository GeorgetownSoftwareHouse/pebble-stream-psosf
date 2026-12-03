/*
 * Copyright 2026 Georgetown Software House, Inc.
 * SPDX-License-Identifier: Apache-2.0
 *
 * libpsosf: read, write, classify, sign and verify PSOSF archives from C.
 *
 * The library is built from the PSOSF Clojure library with GraalVM
 * native-image, so it applies exactly the same rules as the JVM and
 * JavaScript libraries. native-image also writes libpsosf.h and
 * graal_isolate.h; this header includes them and documents their use.
 *
 * USING IT
 *
 *   graal_isolate_t *isolate = NULL;
 *   graal_isolatethread_t *thread = NULL;
 *   if (graal_create_isolate(NULL, &isolate, &thread) != 0) { ... }
 *
 *   char *response = psosf_classify_json(thread,
 *       "{\"entries\": {\"manifest.json\": \"...\"}, \"options\": {}}");
 *   ... read the JSON response ...
 *   psosf_free(thread, response);
 *
 *   graal_tear_down_isolate(thread);
 *
 * THREADS. Create one isolate per process. A thread other than the one that
 * created it must first call graal_attach_thread(isolate, &its_thread), and
 * pass its own thread to every call; graal_detach_thread when done.
 *
 * MEMORY. Every psosf_ function except psosf_free returns a NUL-terminated
 * UTF-8 JSON string that the caller owns and must release with psosf_free.
 * Requests are NUL-terminated UTF-8 JSON; the library does not keep them.
 *
 * ERRORS. A request the library cannot carry out returns {"error": "..."}.
 *
 * FUNCTIONS. Each takes and returns the JSON of the psosf.api function of
 * the same name; see schema/psosf-api-v1.schema.json for the shapes.
 *
 *   psosf_classify_json          {"entries", "options"?}       -> classify result
 *   psosf_classify_file_json     {"path", "options"?}          -> classify result
 *   psosf_read_json              {"entries"}                   -> {"archive", "errors", "warnings"}
 *   psosf_write_json             {"archive"}                   -> {"entries"}
 *   psosf_read_file_json         {"path"}                      -> {"entries", "errors"}
 *   psosf_write_file_json        {"path", "entries"}           -> {}
 *   psosf_verify_json            {"entries", "keys", "received-at"?, "approver-custody"?}
 *                                                              -> verification result
 *   psosf_signing_message_json   {"entries", "key-id", "role", "signer", "signed-at"}
 *                                                              -> {"message"}
 *   psosf_attach_signature_json  {..., "signature", "public-key"?} -> {"entries"}
 *   psosf_sign_json              {..., "private-key"}          -> {"entries"}
 *   psosf_generate_key_json      {}                            -> {"private-key", "public-key"}
 *   psosf_diff_json              {"from": entries, "to": entries} -> diff
 *   psosf_diff_files_json        {"from": path, "to": path}    -> diff
 *   psosf_summarize_json         {"diff", "options"?}          -> {"summary", "report"}
 *   psosf_patch_json             {"entries", "diff"}           -> {"entries"}
 *   psosf_parse_formula_json     {"formula", "names"?, "format"?}
 *                                -> {"ok", "ast"} | {"ok", "error"}, or with
 *                                   "format": "edn", {"ok", "edn": EDN text}
 *   psosf_text_to_notation_json  {"text"}                      -> {"ok": true, "notation", "warnings"}
 *                                                                 | {"ok": false, "errors"}
 *   psosf_notation_to_text_json  {"notation": item or [items]} -> {"ok": true, "text"}
 *                                                                 | {"ok": false, "errors"}
 *   psosf_notation_schema_json   {}                            -> the JSON Schema of JSON Notation
 *   psosf_date_to_serial_json    {"date", "date-system"?}       -> {"ok": true, "serial", "number-format",
 *                                                                   "fraction-digits"} | {"ok": false, "error"}
 *   psosf_serial_to_date_json    {"serial", "date-system"?, "number-format"?, "fraction-digits"?}
 *                                                              -> {"ok": true, "date", "rounded"}
 *                                                                 | {"ok": false, "error": {"code", "message"}}
 *
 * The notation functions convert between textual PebbleScript and JSON
 * Notation (docs/pebblescript-reference.md). A conversion that fails is a
 * response with "ok": false and errors naming the line or item, not {"error"}.
 *
 * Keys are the Base64 of their raw 32 bytes: the Ed25519 seed for a private
 * key, the public key as WebCrypto exports it. Two-step signing
 * (signing_message, then attach_signature) keeps the private key out of the
 * library entirely.
 */
#ifndef PSOSF_H
#define PSOSF_H

#include "graal_isolate.h"
#include "libpsosf.h"

#endif
