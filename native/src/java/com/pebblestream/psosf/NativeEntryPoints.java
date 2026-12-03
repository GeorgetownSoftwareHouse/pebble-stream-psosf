// Copyright 2026 Georgetown Software House, Inc.
// SPDX-License-Identifier: Apache-2.0

package com.pebblestream.psosf;

import clojure.java.api.Clojure;
import clojure.lang.IFn;
import org.graalvm.nativeimage.IsolateThread;
import org.graalvm.nativeimage.UnmanagedMemory;
import org.graalvm.nativeimage.c.function.CEntryPoint;
import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.nativeimage.c.type.CTypeConversion;

import java.nio.charset.StandardCharsets;

/**
 * The C interface of libpsosf, built with GraalVM native-image.
 *
 * <p>Every function takes the calling thread's isolate thread and a
 * NUL-terminated UTF-8 JSON request, and returns a NUL-terminated UTF-8 JSON
 * response that the caller must release with {@code psosf_free}. A failure is
 * returned as {@code {"error": "..."}}. Requests and responses are those of
 * the {@code psosf.api} functions of the same names.
 *
 * <p>This class is initialized when the image is built, so the Clojure
 * namespaces are loaded then, not at run time.
 */
public final class NativeEntryPoints {

    private static final IFn CLASSIFY;
    private static final IFn CLASSIFY_FILE;
    private static final IFn READ;
    private static final IFn WRITE;
    private static final IFn READ_FILE;
    private static final IFn WRITE_FILE;
    private static final IFn VERIFY;
    private static final IFn SIGNING_MESSAGE;
    private static final IFn ATTACH_SIGNATURE;
    private static final IFn SIGN;
    private static final IFn GENERATE_KEY;
    private static final IFn WRITE_JSON;
    private static final IFn DIFF;
    private static final IFn DIFF_FILES;
    private static final IFn SUMMARIZE;
    private static final IFn PATCH;
    private static final IFn PARSE_FORMULA;
    private static final IFn TEXT_TO_NOTATION;
    private static final IFn NOTATION_TO_TEXT;
    private static final IFn NOTATION_SCHEMA;
    private static final IFn DATE_TO_SERIAL;
    private static final IFn SERIAL_TO_DATE;

    static {
        Clojure.var("clojure.core", "require").invoke(Clojure.read("psosf.api"));
        Clojure.var("clojure.core", "require").invoke(Clojure.read("psosf.json"));
        CLASSIFY         = Clojure.var("psosf.api", "classify-json");
        CLASSIFY_FILE    = Clojure.var("psosf.api", "classify-file-json");
        READ             = Clojure.var("psosf.api", "read-json");
        WRITE            = Clojure.var("psosf.api", "write-json");
        READ_FILE        = Clojure.var("psosf.api", "read-file-json");
        WRITE_FILE       = Clojure.var("psosf.api", "write-file-json");
        VERIFY           = Clojure.var("psosf.api", "verify-json");
        SIGNING_MESSAGE  = Clojure.var("psosf.api", "signing-message-json");
        ATTACH_SIGNATURE = Clojure.var("psosf.api", "attach-signature-json");
        SIGN             = Clojure.var("psosf.api", "sign-json");
        GENERATE_KEY     = Clojure.var("psosf.api", "generate-key-json");
        WRITE_JSON       = Clojure.var("psosf.json", "write-compact");
        DIFF             = Clojure.var("psosf.api", "diff-json");
        DIFF_FILES       = Clojure.var("psosf.api", "diff-files-json");
        SUMMARIZE        = Clojure.var("psosf.api", "summarize-json");
        PATCH            = Clojure.var("psosf.api", "patch-json");
        PARSE_FORMULA    = Clojure.var("psosf.api", "parse-formula-json");
        TEXT_TO_NOTATION = Clojure.var("psosf.api", "text-to-notation-json");
        NOTATION_TO_TEXT = Clojure.var("psosf.api", "notation-to-text-json");
        NOTATION_SCHEMA  = Clojure.var("psosf.api", "notation-schema-json");
        DATE_TO_SERIAL   = Clojure.var("psosf.api", "date-to-serial-json");
        SERIAL_TO_DATE   = Clojure.var("psosf.api", "serial-to-date-json");
    }

    private NativeEntryPoints() {}

    private static CCharPointer toCString(String s) {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        CCharPointer p = UnmanagedMemory.malloc(bytes.length + 1);
        for (int i = 0; i < bytes.length; i++) {
            p.write(i, bytes[i]);
        }
        p.write(bytes.length, (byte) 0);
        return p;
    }

    private static CCharPointer call(IFn fn, CCharPointer request) {
        try {
            // The image's default charset is UTF-8.
            return toCString((String) fn.invoke(CTypeConversion.toJavaString(request)));
        } catch (Throwable t) {
            String message = t.getMessage() == null ? t.getClass().getName() : t.getMessage();
            return toCString((String) WRITE_JSON.invoke(clojure.lang.PersistentHashMap.create("error", message)));
        }
    }

    @CEntryPoint(name = "psosf_classify_json")
    public static CCharPointer classify(IsolateThread thread, CCharPointer request) { return call(CLASSIFY, request); }

    @CEntryPoint(name = "psosf_classify_file_json")
    public static CCharPointer classifyFile(IsolateThread thread, CCharPointer request) { return call(CLASSIFY_FILE, request); }

    @CEntryPoint(name = "psosf_read_json")
    public static CCharPointer read(IsolateThread thread, CCharPointer request) { return call(READ, request); }

    @CEntryPoint(name = "psosf_write_json")
    public static CCharPointer write(IsolateThread thread, CCharPointer request) { return call(WRITE, request); }

    @CEntryPoint(name = "psosf_read_file_json")
    public static CCharPointer readFile(IsolateThread thread, CCharPointer request) { return call(READ_FILE, request); }

    @CEntryPoint(name = "psosf_write_file_json")
    public static CCharPointer writeFile(IsolateThread thread, CCharPointer request) { return call(WRITE_FILE, request); }

    @CEntryPoint(name = "psosf_verify_json")
    public static CCharPointer verify(IsolateThread thread, CCharPointer request) { return call(VERIFY, request); }

    @CEntryPoint(name = "psosf_signing_message_json")
    public static CCharPointer signingMessage(IsolateThread thread, CCharPointer request) { return call(SIGNING_MESSAGE, request); }

    @CEntryPoint(name = "psosf_attach_signature_json")
    public static CCharPointer attachSignature(IsolateThread thread, CCharPointer request) { return call(ATTACH_SIGNATURE, request); }

    @CEntryPoint(name = "psosf_sign_json")
    public static CCharPointer sign(IsolateThread thread, CCharPointer request) { return call(SIGN, request); }

    @CEntryPoint(name = "psosf_generate_key_json")
    public static CCharPointer generateKey(IsolateThread thread, CCharPointer request) { return call(GENERATE_KEY, request); }

    @CEntryPoint(name = "psosf_diff_json")
    public static CCharPointer diff(IsolateThread thread, CCharPointer request) { return call(DIFF, request); }

    @CEntryPoint(name = "psosf_diff_files_json")
    public static CCharPointer diffFiles(IsolateThread thread, CCharPointer request) { return call(DIFF_FILES, request); }

    @CEntryPoint(name = "psosf_summarize_json")
    public static CCharPointer summarize(IsolateThread thread, CCharPointer request) { return call(SUMMARIZE, request); }

    @CEntryPoint(name = "psosf_patch_json")
    public static CCharPointer patch(IsolateThread thread, CCharPointer request) { return call(PATCH, request); }

    @CEntryPoint(name = "psosf_parse_formula_json")
    public static CCharPointer parseFormula(IsolateThread thread, CCharPointer request) { return call(PARSE_FORMULA, request); }

    @CEntryPoint(name = "psosf_text_to_notation_json")
    public static CCharPointer textToNotation(IsolateThread thread, CCharPointer request) { return call(TEXT_TO_NOTATION, request); }

    @CEntryPoint(name = "psosf_notation_to_text_json")
    public static CCharPointer notationToText(IsolateThread thread, CCharPointer request) { return call(NOTATION_TO_TEXT, request); }

    @CEntryPoint(name = "psosf_notation_schema_json")
    public static CCharPointer notationSchema(IsolateThread thread, CCharPointer request) { return call(NOTATION_SCHEMA, request); }

    @CEntryPoint(name = "psosf_date_to_serial_json")
    public static CCharPointer dateToSerial(IsolateThread thread, CCharPointer request) { return call(DATE_TO_SERIAL, request); }

    @CEntryPoint(name = "psosf_serial_to_date_json")
    public static CCharPointer serialToDate(IsolateThread thread, CCharPointer request) { return call(SERIAL_TO_DATE, request); }

    /** Releases a response returned by any psosf_ function. */
    @CEntryPoint(name = "psosf_free")
    public static void free(IsolateThread thread, CCharPointer response) {
        UnmanagedMemory.free(response);
    }
}
