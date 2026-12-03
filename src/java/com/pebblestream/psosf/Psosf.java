// Copyright 2026 Georgetown Software House, Inc.
// SPDX-License-Identifier: Apache-2.0

package com.pebblestream.psosf;

import clojure.java.api.Clojure;
import clojure.lang.ExceptionInfo;
import clojure.lang.IFn;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads, writes, classifies, signs, verifies and diffs Pebble Stream Open Spreadsheet Format
 * (PSOSF) archives from Java.
 *
 * <p>An archive is held as <em>entries</em>: a {@code Map<String, String>} from archive path to
 * file text, such as {@code "manifest.json"} and {@code "Accounts.csv"}. Results are ordinary
 * Java collections: {@code Map<String, Object>} and {@code List<Object>} holding strings,
 * {@code Long} numbers, booleans and {@code null}, in the shapes of the library's JSON API
 * ({@code schema/psosf-api-v1.schema.json}). Results are immutable. Callers never handle
 * Clojure types.
 *
 * <pre>{@code
 * Map<String, Object> result = Psosf.classifyFile("ledger.psosf");
 * String level = (String) result.get("level");      // "invalid", "valid" or "compatible"
 *
 * Map<String, String> entries = Psosf.readFile("ledger.psosf").entries();
 * Map<String, String> keys = Psosf.generateKey();
 * Psosf.SigningDetails who = new Psosf.SigningDetails("acme/agents/bot/2026-11", "author", "agent", "bot");
 * Map<String, String> signed = Psosf.sign(entries, keys.get("private-key"), who);
 *
 * Map<String, Object> changes = Psosf.diffFiles("before.psosf", "after.psosf");
 * System.out.println(Psosf.summarize(changes).get("details"));
 * }</pre>
 *
 * <p>The {@code ...Json} methods take and return JSON text instead, for callers that already
 * work in JSON.
 */
public final class Psosf {

    /** A request the PSOSF library could not carry out, such as a diff that doesn't apply. */
    public static final class PsosfException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        PsosfException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * The details recorded in a signature. Immutable: {@link #model} and {@link #signedAt}
     * return a copy.
     */
    public static final class SigningDetails {
        private final String keyId;
        private final String role;
        private final String signerKind;
        private final String signerId;
        private final String signerModel;
        private final String signedAt;

        /**
         * @param keyId      the signing key's id, as registered
         * @param role       {@code "author"} or {@code "approver"}
         * @param signerKind {@code "human"} or {@code "agent"}
         * @param signerId   the signer's identifier, such as an email address or an agent's name
         */
        public SigningDetails(String keyId, String role, String signerKind, String signerId) {
            this(keyId, role, signerKind, signerId, null, null);
        }

        private SigningDetails(String keyId, String role, String signerKind, String signerId,
                               String signerModel, String signedAt) {
            this.keyId = keyId;
            this.role = role;
            this.signerKind = signerKind;
            this.signerId = signerId;
            this.signerModel = signerModel;
            this.signedAt = signedAt;
        }

        /** For an agent, the model it runs on. */
        public SigningDetails model(String model) {
            return new SigningDetails(keyId, role, signerKind, signerId, model, signedAt);
        }

        /**
         * The signing time, in ISO 8601 UTC; the current time when not set. Pass the same time to
         * {@link Psosf#signingMessage} and {@link Psosf#attachSignature}.
         */
        public SigningDetails signedAt(String time) {
            return new SigningDetails(keyId, role, signerKind, signerId, signerModel, time);
        }

        Map<String, Object> toRequest() {
            Map<String, Object> signer = new HashMap<>();
            signer.put("kind", signerKind);
            signer.put("id", signerId);
            if (signerModel != null) {
                signer.put("model", signerModel);
            }
            Map<String, Object> request = new HashMap<>();
            request.put("key-id", keyId);
            request.put("role", role);
            request.put("signer", signer);
            request.put("signed-at", signedAt != null ? signedAt
                                                     : Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
            return request;
        }
    }

    /** A .psosf file's entries and any errors found reading it. */
    public static final class ReadResult {
        private final Map<String, String> entries;
        private final List<Object> errors;

        ReadResult(Map<String, String> entries, List<Object> errors) {
            this.entries = entries;
            this.errors = errors;
        }

        /** The entries read: archive path to file text. */
        public Map<String, String> entries() {
            return entries;
        }

        /** Errors found reading the file, each a map with "code", "message" and "file". Empty when none. */
        public List<Object> errors() {
            return errors;
        }
    }

    private static final IFn CALL;
    private static final IFn PARSE_JSON;
    private static final IFn WRITE_JSON_TEXT;
    private static final IFn CLASSIFY_JSON;
    private static final IFn READ_JSON;
    private static final IFn WRITE_JSON;
    private static final IFn DIFF_JSON;
    private static final IFn SUMMARIZE_JSON;
    private static final IFn PATCH_JSON;
    private static final IFn TEXT_TO_NOTATION_JSON;
    private static final IFn NOTATION_TO_TEXT_JSON;
    private static final IFn DATE_TO_SERIAL_JSON;
    private static final IFn SERIAL_TO_DATE_JSON;

    static {
        IFn require = Clojure.var("clojure.core", "require");
        require.invoke(Clojure.read("psosf.api"));
        CALL = Clojure.var("psosf.api", "call-java");
        PARSE_JSON = Clojure.var("psosf.api", "parse-json-java");
        WRITE_JSON_TEXT = Clojure.var("psosf.api", "write-json-java");
        CLASSIFY_JSON = Clojure.var("psosf.api", "classify-json");
        READ_JSON = Clojure.var("psosf.api", "read-json");
        WRITE_JSON = Clojure.var("psosf.api", "write-json");
        DIFF_JSON = Clojure.var("psosf.api", "diff-json");
        SUMMARIZE_JSON = Clojure.var("psosf.api", "summarize-json");
        PATCH_JSON = Clojure.var("psosf.api", "patch-json");
        TEXT_TO_NOTATION_JSON = Clojure.var("psosf.api", "text-to-notation-json");
        NOTATION_TO_TEXT_JSON = Clojure.var("psosf.api", "notation-to-text-json");
        DATE_TO_SERIAL_JSON = Clojure.var("psosf.api", "date-to-serial-json");
        SERIAL_TO_DATE_JSON = Clojure.var("psosf.api", "serial-to-date-json");
    }

    private Psosf() {}

    // ---- Calling the shared code --------------------------------------------------------

    private static PsosfException failure(RuntimeException e) {
        Throwable cause = e;
        while (!(cause instanceof ExceptionInfo) && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return new PsosfException(cause.getMessage(), e);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> call(String function, Map<String, Object> request) {
        try {
            return (Map<String, Object>) CALL.invoke(function, request);
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    private static String callText(IFn fn, String requestJson) {
        try {
            return (String) fn.invoke(requestJson);
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    private static Map<String, Object> request(Object... keysAndValues) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            if (keysAndValues[i + 1] != null) {
                m.put((String) keysAndValues[i], keysAndValues[i + 1]);
            }
        }
        return m;
    }

    private static Map<String, Object> options(Collection<String> allowedFunctions) {
        return allowedFunctions == null
            ? Collections.emptyMap()
            : request("allowed-functions", new ArrayList<>(allowedFunctions));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> entriesOf(Map<String, Object> result) {
        return (Map<String, String>) result.get("entries");
    }

    // ---- Reading, writing and classifying -----------------------------------------------

    /**
     * Classifies an archive as {@code "invalid"}, {@code "valid"} or {@code "compatible"},
     * checking formulas against Pebble Stream's supported functions.
     *
     * @return {@code {"level", "errors", "warnings", "compatibility-errors", "archive"}}
     */
    public static Map<String, Object> classify(Map<String, String> entries) {
        return classify(entries, null);
    }

    /**
     * Classifies an archive, checking formulas against the given functions.
     *
     * @param allowedFunctions the functions formulas may use; Pebble Stream's supported functions when null
     */
    public static Map<String, Object> classify(Map<String, String> entries, Collection<String> allowedFunctions) {
        return call("classify", request("entries", entries, "options", options(allowedFunctions)));
    }

    /** Reads a .psosf file as untrusted input and classifies it. */
    public static Map<String, Object> classifyFile(String path) {
        return classifyFile(path, null);
    }

    /** Reads a .psosf file as untrusted input and classifies it against the given functions. */
    public static Map<String, Object> classifyFile(String path, Collection<String> allowedFunctions) {
        return call("classify-file", request("path", path, "options", options(allowedFunctions)));
    }

    /** Reads an archive into data: {@code {"archive", "errors", "warnings"}}. */
    public static Map<String, Object> read(Map<String, String> entries) {
        return call("read", request("entries", entries));
    }

    /** Writes an archive's data, as {@link #read} returns it, in canonical form. */
    public static Map<String, String> write(Map<String, Object> archive) {
        return entriesOf(call("write", request("archive", archive)));
    }

    /** Reads a .psosf file in memory, with size limits, as untrusted input. */
    @SuppressWarnings("unchecked")
    public static ReadResult readFile(String path) {
        Map<String, Object> r = call("read-file", request("path", path));
        return new ReadResult(entriesOf(r), (List<Object>) r.get("errors"));
    }

    /** Writes entries to a .psosf file. */
    public static void writeFile(String path, Map<String, String> entries) {
        call("write-file", request("path", path, "entries", entries));
    }

    // ---- Signatures ----------------------------------------------------------------------

    /**
     * Verifies an archive's signatures against the signers' key records.
     *
     * @param keys key records, each {@code {"key-id", "public-key", "owner", "custody"?, "revoked-at"?}}
     * @return {@code {"status", "signatures", "digests", "errors"}}; status is
     *         {@code "unsigned"}, {@code "verified"} or {@code "failed"}
     */
    public static Map<String, Object> verify(Map<String, String> entries, List<? extends Map<String, ?>> keys) {
        return verify(entries, keys, null, null);
    }

    /**
     * Verifies an archive's signatures.
     *
     * @param receivedAt      when the archive was received, ISO 8601 UTC; a key revoked later still vouches for it
     * @param approverCustody custodies an approver's key may have, such as {@code "device"}; any when null
     */
    public static Map<String, Object> verify(Map<String, String> entries, List<? extends Map<String, ?>> keys,
                                             String receivedAt, Collection<String> approverCustody) {
        return call("verify", request("entries", entries, "keys", keys, "received-at", receivedAt,
                                      "approver-custody", approverCustody == null ? null : new ArrayList<>(approverCustody)));
    }

    /**
     * The exact text to sign, for a key the library never holds (a key service, a hardware key).
     * Sign its UTF-8 bytes with Ed25519, then pass the signature to {@link #attachSignature} with the
     * same details, including the same signing time.
     */
    public static String signingMessage(Map<String, String> entries, SigningDetails details) {
        Map<String, Object> request = details.toRequest();
        request.put("entries", entries);
        return (String) call("signing-message", request).get("message");
    }

    /**
     * Adds a signature made over {@link #signingMessage}.
     *
     * @param signatureBase64 the Ed25519 signature, Base64
     * @param publicKey       the signer's public key, Base64 of its raw 32 bytes; when given, a
     *                        signature that does not verify is refused. May be null.
     */
    public static Map<String, String> attachSignature(Map<String, String> entries, String signatureBase64,
                                                      SigningDetails details, String publicKey) {
        Map<String, Object> request = details.toRequest();
        request.put("entries", entries);
        request.put("signature", signatureBase64);
        if (publicKey != null) {
            request.put("public-key", publicKey);
        }
        return entriesOf(call("attach-signature", request));
    }

    /**
     * Adds a signature with a private key held as the Base64 of its raw 32-byte Ed25519 seed. Every
     * other file must be final; signing never changes them, and existing signatures are kept.
     */
    public static Map<String, String> sign(Map<String, String> entries, String privateKeyBase64,
                                           SigningDetails details) {
        Map<String, Object> request = details.toRequest();
        request.put("entries", entries);
        request.put("private-key", privateKeyBase64);
        return entriesOf(call("sign", request));
    }

    /** A new Ed25519 key pair: {@code {"private-key", "public-key"}}, each the Base64 of its raw 32 bytes. */
    @SuppressWarnings("unchecked")
    public static Map<String, String> generateKey() {
        return (Map<String, String>) (Map<String, ?>) call("generate-key", Collections.emptyMap());
    }

    // ---- Diffs and patches ---------------------------------------------------------------

    /**
     * The changes between two archives: a complete, versioned description. Pass it to
     * {@link #summarize} for people, or to {@link #patch} to apply it.
     */
    public static Map<String, Object> diff(Map<String, String> from, Map<String, String> to) {
        return call("diff", request("from", from, "to", to));
    }

    /** The changes between two .psosf files, each read as untrusted input. */
    public static Map<String, Object> diffFiles(String fromPath, String toPath) {
        return call("diff-files", request("from", fromPath, "to", toPath));
    }

    /**
     * A diff for people: {@code {"summary", "details", "report"}}. The summary is one paragraph; the
     * details are Markdown saying which formulas, data, directives and columns changed, to what, and
     * where; the report is one line per change.
     */
    public static Map<String, Object> summarize(Map<String, Object> diff) {
        return call("summarize", request("diff", diff));
    }

    /** As {@link #summarize}, listing at most {@code maxRows} changes per section. */
    public static Map<String, Object> summarize(Map<String, Object> diff, int maxRows) {
        return call("summarize", request("diff", diff, "options", request("max-rows", (long) maxRows)));
    }

    /**
     * Applies a diff to the archive it was made from.
     *
     * @throws PsosfException when the archive isn't the one the diff expects
     */
    public static Map<String, String> patch(Map<String, String> entries, Map<String, Object> diff) {
        return entriesOf(call("patch", request("entries", entries, "diff", diff)));
    }

    // ---- Formulas ------------------------------------------------------------------------

    /**
     * Parses an Excel formula (text beginning with =) into its syntax tree:
     * {@code {"ok": true, "ast": node}} or {@code {"ok": false, "error": {"message", "position"}}}.
     * Node types are strings ("binary", "cell"), and numbers keep their exact text.
     */
    public static Map<String, Object> parseFormula(String formula) {
        return parseFormula(formula, null);
    }

    /**
     * As {@link #parseFormula(String)}, resolving named formulas.
     *
     * @param names each name and its formula text, such as {@code "interest" -> "ROUND(A23-17,2)"};
     *              may be null
     */
    public static Map<String, Object> parseFormula(String formula, Map<String, String> names) {
        return call("parse-formula", request("formula", formula, "names", names));
    }

    /**
     * The syntax tree as EDN text, for Clojure readers: {@code {:ast node}} or
     * {@code {:error {:message ... :position ...}}}, identical on every platform.
     */
    public static String parseFormulaEdn(String formula) {
        return parseFormulaEdn(formula, null);
    }

    /** As {@link #parseFormulaEdn(String)}, resolving named formulas; {@code names} may be null. */
    public static String parseFormulaEdn(String formula, Map<String, String> names) {
        return (String) call("parse-formula", request("formula", formula, "names", names, "format", "edn")).get("edn");
    }

    // ---- PebbleScript: text and JSON Notation ------------------------------------------

    /**
     * Textual PebbleScript (an annotation, one item per line) as JSON Notation:
     * {@code {"ok": true, "notation": [item, ...], "warnings": [...]}} or
     * {@code {"ok": false, "errors": [{"line", "message"}, ...]}}. Lines that aren't
     * directives become {@code {"comment": text}} items.
     */
    public static Map<String, Object> textToNotation(String text) {
        return call("text-to-notation", request("text", text));
    }

    /**
     * JSON Notation as canonical textual PebbleScript: {@code {"ok": true, "text": text}} or
     * {@code {"ok": false, "errors": [{"item"?, "message"}, ...]}}.
     *
     * @param notation one item (a {@code Map}, such as {@code {"directive": "from", "sheets": ["Accounts"]}}
     *                 or {@code {"comment": "..."}}) or a {@code List} of items
     */
    public static Map<String, Object> notationToText(Object notation) {
        if (notation == null) {
            throw new IllegalArgumentException("notation is null; pass an item or a list of items.");
        }
        return call("notation-to-text", request("notation", notation));
    }

    /** The JSON Schema (2020-12) of PebbleScript JSON Notation. */
    public static Map<String, Object> notationSchema() {
        return call("notation-schema", Collections.emptyMap());
    }

    /** {@code {"text": ...}} to the {@link #textToNotation} result, as JSON text. */
    public static String textToNotationJson(String requestJson) {
        return callText(TEXT_TO_NOTATION_JSON, requestJson);
    }

    /** {@code {"notation": item or [items]}} to the {@link #notationToText} result, as JSON text. */
    public static String notationToTextJson(String requestJson) {
        return callText(NOTATION_TO_TEXT_JSON, requestJson);
    }

    // ---- Dates and Excel serials ---------------------------------------------------------

    /**
     * A PSOSF date field ({@code 2026-10-25}, or {@code 2026-10-25T13:37:11} with up to nine
     * decimals of seconds) as an Excel serial: {@code {"ok": true, "serial", "number-format",
     * "fraction-digits"}}, the serial being the double nearest the date's exact value and the
     * number format the one that shows it as written; or {@code {"ok": false, "error": {"code",
     * "message"}}}.
     *
     * @param dateSystem the workbook's date system, 1900 or 1904
     */
    public static Map<String, Object> dateToSerial(String date, int dateSystem) {
        return call("date-to-serial", request("date", date, "date-system", dateSystem));
    }

    /** {@link #dateToSerial(String, int)} in the 1900 date system, Excel's default. */
    public static Map<String, Object> dateToSerial(String date) {
        return dateToSerial(date, 1900);
    }

    /**
     * An Excel serial as a PSOSF date field: {@code {"ok": true, "date", "rounded"}} or
     * {@code {"ok": false, "error": {"code", "message"}}}. The time is written unless the serial is
     * exactly midnight, rounded (halves up) to the second, or to as many decimals as the cell's
     * number format shows or {@code fractionDigits} asks for, whichever is more. {@code rounded}
     * is true when the date doesn't read back as exactly the same serial.
     *
     * @param dateSystem     the workbook's date system, 1900 or 1904
     * @param numberFormat   the cell's Excel number format, or null
     * @param fractionDigits decimals of seconds to keep at least, 0 to 9; 0 rounds to the second
     */
    public static Map<String, Object> serialToDate(double serial, int dateSystem, String numberFormat, int fractionDigits) {
        return call("serial-to-date", request("serial", serial, "date-system", dateSystem,
                                              "number-format", numberFormat, "fraction-digits", fractionDigits));
    }

    /** {@link #serialToDate(double, int, String, int)} in the 1900 date system, to the second. */
    public static Map<String, Object> serialToDate(double serial) {
        return serialToDate(serial, 1900, null, 0);
    }

    /** {@code {"date", "date-system"?}} to the {@link #dateToSerial} result, as JSON text. */
    public static String dateToSerialJson(String requestJson) {
        return callText(DATE_TO_SERIAL_JSON, requestJson);
    }

    /** {@code {"serial", "date-system"?, "number-format"?, "fraction-digits"?}} to the {@link #serialToDate} result, as JSON text. */
    public static String serialToDateJson(String requestJson) {
        return callText(SERIAL_TO_DATE_JSON, requestJson);
    }

    // ---- JSON ----------------------------------------------------------------------------

    /** JSON text as Java collections, in the form this class returns. */
    public static Object fromJson(String json) {
        try {
            return PARSE_JSON.invoke(json);
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    /** Java collections as canonical JSON text: sorted keys, two-space indentation. */
    public static String toJson(Object value) {
        try {
            return (String) WRITE_JSON_TEXT.invoke(value);
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    /** {@code {"entries": {...}, "options"?: {...}}} as JSON text, to a classification result as JSON text. */
    public static String classifyJson(String requestJson) {
        return callText(CLASSIFY_JSON, requestJson);
    }

    /** {@code {"entries": {...}}} to {@code {"archive", "errors", "warnings"}}, as JSON text. */
    public static String readJson(String requestJson) {
        return callText(READ_JSON, requestJson);
    }

    /** {@code {"archive": {...}}} to {@code {"entries": {...}}}, as JSON text. */
    public static String writeJson(String requestJson) {
        return callText(WRITE_JSON, requestJson);
    }

    /** {@code {"from": entries, "to": entries}} to the diff between them, as JSON text. */
    public static String diffJson(String requestJson) {
        return callText(DIFF_JSON, requestJson);
    }

    /** {@code {"diff": diff, "options"?: {"max-rows"}}} to {@code {"summary", "details", "report"}}, as JSON text. */
    public static String summarizeJson(String requestJson) {
        return callText(SUMMARIZE_JSON, requestJson);
    }

    /** {@code {"entries": entries, "diff": diff}} to {@code {"entries": patched}}, as JSON text. */
    public static String patchJson(String requestJson) {
        return callText(PATCH_JSON, requestJson);
    }
}
