// Copyright 2026 Georgetown Software House, Inc.
// SPDX-License-Identifier: Apache-2.0

using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text.Json.Nodes;
using clojure.lang;
using ClojureApi = clojure.clr.api.Clojure;

namespace PebbleStream.Psosf;

/// <summary>A request the PSOSF library could not carry out, such as a diff that doesn't apply.</summary>
public sealed class PsosfException : Exception
{
    /// <summary>Creates the exception.</summary>
    public PsosfException(string message, Exception? inner = null) : base(message, inner) { }
}

/// <summary>Who signs: a person or an agent.</summary>
/// <param name="Kind">"human" or "agent".</param>
/// <param name="Id">The signer's identifier, such as an email address or an agent's name.</param>
/// <param name="Model">For an agent, the model it runs on; optional.</param>
public sealed record Signer(string Kind, string Id, string? Model = null);

/// <summary>The details recorded in a signature.</summary>
/// <param name="KeyId">The signing key's id, as registered.</param>
/// <param name="Role">"author" or "approver".</param>
/// <param name="Signer">Who signs.</param>
/// <param name="SignedAt">ISO 8601 UTC time; the current time when null. Pass the same value to
/// <see cref="Psosf.SigningMessage"/> and <see cref="Psosf.AttachSignature"/>.</param>
public sealed record SigningDetails(string KeyId, string Role, Signer Signer, string? SignedAt = null);

/// <summary>A diff for people.</summary>
/// <param name="Text">One paragraph.</param>
/// <param name="Details">Markdown: which formulas, data, directives and columns changed, to what, and where.</param>
/// <param name="Report">One compact line per change.</param>
public sealed record Summary(string Text, string Details, IReadOnlyList<string> Report);

/// <summary>
/// Reads, writes, classifies, signs, verifies and diffs PSOSF archives. An archive is held as
/// entries: archive path to file text, such as <c>{"manifest.json": "...", "Accounts.csv": "..."}</c>.
/// Results are the JSON shapes of the library's API (schema/psosf-api-v1.schema.json).
/// </summary>
public static class Psosf
{
    // Held so the assembly is demonstrably used; see the static constructor.
    private static readonly System.Reflection.Assembly BouncyCastle;

    private static readonly IFn ClassifyFn, ClassifyFileFn, ReadFn, WriteFn, ReadFileFn, WriteFileFn,
        VerifyFn, SigningMessageFn, AttachSignatureFn, SignFn, GenerateKeyFn,
        DiffFn, DiffFilesFn, SummarizeFn, PatchFn, ParseFormulaFn,
        TextToNotationFn, NotationToTextFn, NotationSchemaFn, DateToSerialFn, SerialToDateFn;

    static Psosf()
    {
        // ClojureCLR finds classes only in loaded assemblies, so load BouncyCastle by name before the
        // sources need it. (A bare typeof would not do: in Release builds the JIT may drop it.)
        BouncyCastle = System.Reflection.Assembly.Load("BouncyCastle.Cryptography");

        // The shared sources are copied to clojure/ beside this assembly.
        var dir = Path.Combine(AppContext.BaseDirectory, "clojure");
        var path = Environment.GetEnvironmentVariable("CLOJURE_LOAD_PATH");
        Environment.SetEnvironmentVariable("CLOJURE_LOAD_PATH",
            string.IsNullOrEmpty(path) ? dir : dir + Path.PathSeparator + path);

        ClojureApi.var("clojure.core", "require").invoke(ClojureApi.read("psosf.api"));
        IFn Api(string name) => ClojureApi.var("psosf.api", name);
        ClassifyFn = Api("classify-json");
        ClassifyFileFn = Api("classify-file-json");
        ReadFn = Api("read-json");
        WriteFn = Api("write-json");
        ReadFileFn = Api("read-file-json");
        WriteFileFn = Api("write-file-json");
        VerifyFn = Api("verify-json");
        SigningMessageFn = Api("signing-message-json");
        AttachSignatureFn = Api("attach-signature-json");
        SignFn = Api("sign-json");
        GenerateKeyFn = Api("generate-key-json");
        DiffFn = Api("diff-json");
        DiffFilesFn = Api("diff-files-json");
        SummarizeFn = Api("summarize-json");
        PatchFn = Api("patch-json");
        ParseFormulaFn = Api("parse-formula-json");
        TextToNotationFn = Api("text-to-notation-json");
        NotationToTextFn = Api("notation-to-text-json");
        NotationSchemaFn = Api("notation-schema-json");
        DateToSerialFn = Api("date-to-serial-json");
        SerialToDateFn = Api("serial-to-date-json");
    }

    // ---- Calling the shared code -------------------------------------------------------

    private static JsonNode Call(IFn fn, JsonObject request)
    {
        string text;
        try
        {
            text = (string)fn.invoke(request.ToJsonString());
        }
        catch (Exception e)
        {
            var inner = e;
            while (inner is not ExceptionInfo && inner.InnerException != null) inner = inner.InnerException;
            throw new PsosfException(inner.Message, e);
        }
        return JsonNode.Parse(text) ?? throw new PsosfException("The library returned no result.");
    }

    private static JsonObject ToJson(IReadOnlyDictionary<string, string> entries)
    {
        var o = new JsonObject();
        foreach (var (path, text) in entries) o[path] = text;
        return o;
    }

    private static IReadOnlyDictionary<string, string> ToEntries(JsonNode? node) =>
        node is JsonObject o
            ? o.ToDictionary(kv => kv.Key, kv => kv.Value?.GetValue<string>() ?? "")
            : throw new PsosfException("The library returned no entries.");

    private static JsonObject Options(IEnumerable<string>? allowedFunctions)
    {
        var o = new JsonObject();
        if (allowedFunctions != null) o["allowed-functions"] = new JsonArray(allowedFunctions.Select(f => (JsonNode?)f).ToArray());
        return o;
    }

    private static JsonObject Details(SigningDetails d)
    {
        var signer = new JsonObject { ["kind"] = d.Signer.Kind, ["id"] = d.Signer.Id };
        if (d.Signer.Model != null) signer["model"] = d.Signer.Model;
        return new JsonObject
        {
            ["key-id"] = d.KeyId,
            ["role"] = d.Role,
            ["signer"] = signer,
            ["signed-at"] = d.SignedAt ?? DateTime.UtcNow.ToString("yyyy-MM-dd'T'HH:mm:ss'Z'"),
        };
    }

    // ---- Reading, writing and classifying ----------------------------------------------

    /// <summary>Classifies an archive as invalid, valid or compatible.</summary>
    /// <param name="entries">The archive's entries.</param>
    /// <param name="allowedFunctions">The functions formulas may use; Pebble Stream's supported functions when null.</param>
    public static JsonNode Classify(IReadOnlyDictionary<string, string> entries, IEnumerable<string>? allowedFunctions = null) =>
        Call(ClassifyFn, new JsonObject { ["entries"] = ToJson(entries), ["options"] = Options(allowedFunctions) });

    /// <summary>Reads a .psosf file as untrusted input and classifies it.</summary>
    public static JsonNode ClassifyFile(string path, IEnumerable<string>? allowedFunctions = null) =>
        Call(ClassifyFileFn, new JsonObject { ["path"] = path, ["options"] = Options(allowedFunctions) });

    /// <summary>Reads an archive into data: <c>{"archive", "errors", "warnings"}</c>.</summary>
    public static JsonNode Read(IReadOnlyDictionary<string, string> entries) =>
        Call(ReadFn, new JsonObject { ["entries"] = ToJson(entries) });

    /// <summary>Writes an archive's data in canonical form, returning its entries.</summary>
    public static IReadOnlyDictionary<string, string> Write(JsonNode archive) =>
        ToEntries(Call(WriteFn, new JsonObject { ["archive"] = archive.DeepClone() })["entries"]);

    /// <summary>Reads a .psosf file into its entries and any errors, in memory, with size limits.</summary>
    public static (IReadOnlyDictionary<string, string> Entries, JsonArray Errors) ReadFile(string path)
    {
        var r = Call(ReadFileFn, new JsonObject { ["path"] = path });
        return (ToEntries(r["entries"]), r["errors"]?.AsArray() ?? new JsonArray());
    }

    /// <summary>Writes entries to a .psosf file.</summary>
    public static void WriteFile(string path, IReadOnlyDictionary<string, string> entries) =>
        Call(WriteFileFn, new JsonObject { ["path"] = path, ["entries"] = ToJson(entries) });

    // ---- Signatures -------------------------------------------------------------------

    /// <summary>Verifies an archive's signatures against the signers' key records.</summary>
    /// <param name="entries">The archive's entries.</param>
    /// <param name="keys">Key records: <c>{"key-id", "public-key", "owner", "custody"?, "revoked-at"?}</c>.</param>
    /// <param name="receivedAt">When the archive was received (ISO 8601 UTC); a key revoked later still vouches for it.</param>
    /// <param name="approverCustody">Custodies an approver's key may have, such as "device".</param>
    public static JsonNode Verify(IReadOnlyDictionary<string, string> entries, JsonArray keys,
                                  string? receivedAt = null, IEnumerable<string>? approverCustody = null)
    {
        var request = new JsonObject { ["entries"] = ToJson(entries), ["keys"] = keys.DeepClone() };
        if (receivedAt != null) request["received-at"] = receivedAt;
        if (approverCustody != null) request["approver-custody"] = new JsonArray(approverCustody.Select(c => (JsonNode?)c).ToArray());
        return Call(VerifyFn, request);
    }

    /// <summary>The exact text to sign, for a key the library never holds. Sign its UTF-8 bytes with
    /// Ed25519, then pass the signature to <see cref="AttachSignature"/> with the same details.</summary>
    public static string SigningMessage(IReadOnlyDictionary<string, string> entries, SigningDetails details)
    {
        var request = Details(details);
        request["entries"] = ToJson(entries);
        return Call(SigningMessageFn, request)["message"]!.GetValue<string>();
    }

    /// <summary>Adds a signature made over <see cref="SigningMessage"/>. With <paramref name="publicKey"/>
    /// (Base64, raw 32 bytes), a signature that does not verify is refused.</summary>
    public static IReadOnlyDictionary<string, string> AttachSignature(IReadOnlyDictionary<string, string> entries,
        string signatureBase64, SigningDetails details, string? publicKey = null)
    {
        var request = Details(details);
        request["entries"] = ToJson(entries);
        request["signature"] = signatureBase64;
        if (publicKey != null) request["public-key"] = publicKey;
        return ToEntries(Call(AttachSignatureFn, request)["entries"]);
    }

    /// <summary>Adds a signature with a private key given as the Base64 of its raw 32-byte seed.</summary>
    public static IReadOnlyDictionary<string, string> Sign(IReadOnlyDictionary<string, string> entries,
        string privateKeyBase64, SigningDetails details)
    {
        var request = Details(details);
        request["entries"] = ToJson(entries);
        request["private-key"] = privateKeyBase64;
        return ToEntries(Call(SignFn, request)["entries"]);
    }

    /// <summary>A new Ed25519 key pair, each key the Base64 of its raw 32 bytes.</summary>
    public static (string PrivateKey, string PublicKey) GenerateKey()
    {
        var r = Call(GenerateKeyFn, new JsonObject());
        return (r["private-key"]!.GetValue<string>(), r["public-key"]!.GetValue<string>());
    }

    // ---- Diffs and patches ------------------------------------------------------------

    /// <summary>The changes between two archives: a complete, versioned description. Pass it to
    /// <see cref="Summarize"/> for people, or to <see cref="Patch"/> to apply it.</summary>
    public static JsonNode Diff(IReadOnlyDictionary<string, string> from, IReadOnlyDictionary<string, string> to) =>
        Call(DiffFn, new JsonObject { ["from"] = ToJson(from), ["to"] = ToJson(to) });

    /// <summary>The changes between two .psosf files, each read as untrusted input.</summary>
    public static JsonNode DiffFiles(string fromPath, string toPath) =>
        Call(DiffFilesFn, new JsonObject { ["from"] = fromPath, ["to"] = toPath });

    /// <summary>A diff for people: a paragraph, Markdown details, and one line per change.</summary>
    /// <param name="diff">A diff from <see cref="Diff"/>.</param>
    /// <param name="maxRows">The most changes listed per section; 50 for details and 20 for the report when null.</param>
    public static Summary Summarize(JsonNode diff, int? maxRows = null)
    {
        var request = new JsonObject { ["diff"] = diff.DeepClone() };
        if (maxRows != null) request["options"] = new JsonObject { ["max-rows"] = maxRows };
        var r = Call(SummarizeFn, request);
        return new Summary(r["summary"]!.GetValue<string>(), r["details"]!.GetValue<string>(),
                           r["report"]!.AsArray().Select(l => l!.GetValue<string>()).ToList());
    }

    /// <summary>Applies a diff to the archive it was made from. Throws <see cref="PsosfException"/>
    /// when the archive isn't the one the diff expects.</summary>
    public static IReadOnlyDictionary<string, string> Patch(IReadOnlyDictionary<string, string> entries, JsonNode diff) =>
        ToEntries(Call(PatchFn, new JsonObject { ["entries"] = ToJson(entries), ["diff"] = diff.DeepClone() })["entries"]);

    // ---- Formulas ----------------------------------------------------------------------

    private static JsonObject FormulaRequest(string formula, IReadOnlyDictionary<string, string>? names, string format)
    {
        var request = new JsonObject { ["formula"] = formula, ["format"] = format };
        if (names != null && names.Count > 0) request["names"] = ToJson(names);
        return request;
    }

    /// <summary>Parses an Excel formula (text beginning with =) into its syntax tree:
    /// <c>{"ok": true, "ast": node}</c> or <c>{"ok": false, "error": {"message", "position"}}</c>.
    /// Node types are strings ("binary", "cell"), and numbers keep their exact text.</summary>
    /// <param name="formula">The formula, beginning with =.</param>
    /// <param name="names">Named formulas to resolve: each name and its formula text.</param>
    public static JsonNode ParseFormula(string formula, IReadOnlyDictionary<string, string>? names = null) =>
        Call(ParseFormulaFn, FormulaRequest(formula, names, "json"));

    /// <summary>The syntax tree as EDN text, for Clojure readers: <c>{:ast node}</c> or
    /// <c>{:error {:message ... :position ...}}</c>, identical on every platform.</summary>
    /// <param name="formula">The formula, beginning with =.</param>
    /// <param name="names">Named formulas to resolve: each name and its formula text.</param>
    public static string ParseFormulaEdn(string formula, IReadOnlyDictionary<string, string>? names = null) =>
        Call(ParseFormulaFn, FormulaRequest(formula, names, "edn"))["edn"]!.GetValue<string>();

    // ---- PebbleScript: text and JSON Notation ---------------------------------------------

    /// <summary>Textual PebbleScript (an annotation, one item per line) as JSON Notation:
    /// <c>{"ok": true, "notation": [item, ...], "warnings": [...]}</c> or
    /// <c>{"ok": false, "errors": [{"line", "message"}, ...]}</c>. Lines that aren't directives
    /// become <c>{"comment": text}</c> items.</summary>
    /// <param name="text">The annotation's text.</param>
    public static JsonNode TextToNotation(string text) =>
        Call(TextToNotationFn, new JsonObject { ["text"] = text ?? throw new ArgumentNullException(nameof(text)) });

    /// <summary>JSON Notation as canonical textual PebbleScript: <c>{"ok": true, "text": text}</c> or
    /// <c>{"ok": false, "errors": [{"item"?, "message"}, ...]}</c>.</summary>
    /// <param name="notation">One item, such as <c>{"directive": "from", "sheets": ["Accounts"]}</c> or
    /// <c>{"comment": "..."}</c>, or an array of items. It is copied, not changed.</param>
    public static JsonNode NotationToText(JsonNode notation) =>
        Call(NotationToTextFn, new JsonObject
        {
            ["notation"] = (notation ?? throw new ArgumentNullException(nameof(notation))).DeepClone()
        });

    /// <summary>As <see cref="NotationToText(JsonNode)"/>, from JSON text.</summary>
    /// <param name="notationJson">One item or an array of items, as JSON text.</param>
    public static JsonNode NotationToText(string notationJson) =>
        NotationToText(JsonNode.Parse(notationJson ?? throw new ArgumentNullException(nameof(notationJson)))
                       ?? throw new ArgumentException("notation is JSON null; pass an item or an array of items.", nameof(notationJson)));

    /// <summary>The JSON Schema (2020-12) of PebbleScript JSON Notation.</summary>
    public static JsonNode NotationSchema() => Call(NotationSchemaFn, new JsonObject());

    // ---- Dates and Excel serials ----------------------------------------------------------

    /// <summary>A PSOSF date field (<c>2026-10-25</c>, or <c>2026-10-25T13:37:11</c> with up to nine
    /// decimals of seconds) as an Excel serial: <c>{"ok": true, "serial", "number-format",
    /// "fraction-digits"}</c>, the serial being the double nearest the date's exact value and the number
    /// format the one that shows it as written; or <c>{"ok": false, "error": {"code", "message"}}</c>.</summary>
    /// <param name="date">The date field.</param>
    /// <param name="dateSystem">The workbook's date system, 1900 or 1904.</param>
    public static JsonNode DateToSerial(string date, int dateSystem = 1900) =>
        Call(DateToSerialFn, new JsonObject
        {
            ["date"] = date ?? throw new ArgumentNullException(nameof(date)),
            ["date-system"] = dateSystem,
        });

    /// <summary>An Excel serial as a PSOSF date field: <c>{"ok": true, "date", "rounded"}</c> or
    /// <c>{"ok": false, "error": {"code", "message"}}</c>. The time is written unless the serial is exactly
    /// midnight, rounded (halves up) to the second, or to as many decimals as the cell's number format
    /// shows or <paramref name="fractionDigits"/> asks for, whichever is more. <c>rounded</c> is true when
    /// the date doesn't read back as exactly the same serial.</summary>
    /// <param name="serial">The cell's number.</param>
    /// <param name="dateSystem">The workbook's date system, 1900 or 1904.</param>
    /// <param name="numberFormat">The cell's Excel number format, or null.</param>
    /// <param name="fractionDigits">Decimals of seconds to keep at least, 0 to 9; 0 rounds to the second.</param>
    public static JsonNode SerialToDate(double serial, int dateSystem = 1900, string? numberFormat = null, int fractionDigits = 0)
    {
        var request = new JsonObject
        {
            ["serial"] = serial,
            ["date-system"] = dateSystem,
            ["fraction-digits"] = fractionDigits,
        };
        if (numberFormat != null) request["number-format"] = numberFormat;
        return Call(SerialToDateFn, request);
    }
}
