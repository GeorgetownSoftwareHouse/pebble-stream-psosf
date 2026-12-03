// Copyright 2026 Georgetown Software House, Inc.
// SPDX-License-Identifier: Apache-2.0

using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text.Json.Nodes;
using PebbleStream.Psosf;
using Xunit;

namespace PebbleStream.Psosf.Tests;

/// <summary>The shared, language-neutral conformance suites, run through the .NET library.</summary>
public class ConformanceTests
{
    private static readonly string Repo = FindRepo();

    private static string FindRepo()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        while (dir != null && !File.Exists(Path.Combine(dir.FullName, "conformance", "cases.json"))) dir = dir.Parent;
        return dir?.FullName ?? throw new InvalidOperationException("Can't find the repository's conformance folder.");
    }

    private static JsonNode Load(params string[] parts) =>
        JsonNode.Parse(File.ReadAllText(Path.Combine(new[] { Repo }.Concat(parts).ToArray())))!;

    private static IReadOnlyDictionary<string, string> Entries(JsonNode? node) =>
        node!.AsObject().ToDictionary(kv => kv.Key, kv => kv.Value!.GetValue<string>());

    /// <summary>A finding as the suites compare it: code, file, line and column.</summary>
    private static string Projection(JsonNode? f) =>
        string.Join("|", new[] { "code", "file", "line", "column" }
            .Select(k => f?[k] is JsonNode v ? v.ToJsonString() : "-"));

    private static List<string> Projections(JsonNode? findings) =>
        (findings?.AsArray() ?? new JsonArray()).Select(Projection).OrderBy(s => s, StringComparer.Ordinal).ToList();

    [Fact]
    public void ClassificationCases()
    {
        foreach (var name in Load("conformance", "cases.json")["cases"]!.AsArray().Select(n => n!.GetValue<string>()))
        {
            var c = Load("conformance", "cases", name, "case.json");
            var allowed = c["options"]?["allowed-functions"]?.AsArray().Select(f => f!.GetValue<string>()).ToList();
            var input = c["input"]!;
            var result = input["zip"] is JsonNode zip
                ? Psosf.ClassifyFile(Path.Combine(Repo, "conformance", "cases", name, zip.GetValue<string>()), allowed)
                : Psosf.Classify(Entries(input["entries"]), allowed);
            var expect = c["expect"]!;
            Assert.True(expect["level"]!.GetValue<string>() == result["level"]!.GetValue<string>(), $"{name}: level");
            foreach (var key in new[] { "errors", "warnings", "compatibility-errors" })
                Assert.True(Projections(expect[key]).SequenceEqual(Projections(result[key])),
                            $"{name}: {key} expected {string.Join(", ", Projections(expect[key]))}, got {string.Join(", ", Projections(result[key]))}");
        }
    }

    [Fact]
    public void SignatureCases()
    {
        foreach (var name in Load("conformance", "signatures.json")["cases"]!.AsArray().Select(n => n!.GetValue<string>()))
        {
            var c = Load("conformance", "signatures", name, "case.json");
            var options = c["options"]!;
            var result = Psosf.Verify(Entries(c["input"]!["entries"]), c["keys"]!.AsArray(),
                options["received-at"]?.GetValue<string>(),
                options["approver-custody"]?.AsArray().Select(x => x!.GetValue<string>()));
            var expect = c["expect"]!;
            Assert.True(expect["status"]!.GetValue<string>() == result["status"]!.GetValue<string>(), $"{name}: status");
            var valid = result["signatures"]!.AsArray().Select(s => s!["valid"]!.GetValue<bool>());
            Assert.True(expect["valid"]!.AsArray().Select(v => v!.GetValue<bool>()).SequenceEqual(valid), $"{name}: valid");
        }
    }

    [Fact]
    public void SigningMessageMatchesEveryOtherPlatform()
    {
        var fixture = Load("conformance", "signatures", "signing-message.json");
        var d = fixture["details"]!;
        var details = new SigningDetails(d["key-id"]!.GetValue<string>(), d["role"]!.GetValue<string>(),
            new Signer(d["signer"]!["kind"]!.GetValue<string>(), d["signer"]!["id"]!.GetValue<string>()),
            d["signed-at"]!.GetValue<string>());
        Assert.Equal(fixture["message"]!.GetValue<string>(), Psosf.SigningMessage(Entries(fixture["entries"]), details));
    }

    [Fact]
    public void SignVerifyAndTamper()
    {
        var entries = Entries(Load("conformance", "signatures", "signing-message.json")["entries"]);
        var (privateKey, publicKey) = Psosf.GenerateKey();
        var details = new SigningDetails("k1", "author", new Signer("agent", "bot"), "2026-11-29T10:00:00Z");
        var keys = new JsonArray(new JsonObject
        {
            ["key-id"] = "k1", ["public-key"] = publicKey, ["owner"] = new JsonObject { ["kind"] = "agent", ["id"] = "bot" },
        });
        var signed = Psosf.Sign(entries, privateKey, details);
        Assert.Equal("verified", Psosf.Verify(signed, keys)["status"]!.GetValue<string>());

        var tampered = signed.ToDictionary(kv => kv.Key, kv => kv.Value);
        tampered["Accounts.csv"] = tampered["Accounts.csv"].Replace("435", "436");
        Assert.Equal("failed", Psosf.Verify(tampered, keys)["status"]!.GetValue<string>());

        var path = Path.Combine(Path.GetTempPath(), Guid.NewGuid() + ".psosf");
        try
        {
            Psosf.WriteFile(path, signed);
            var (readBack, errors) = Psosf.ReadFile(path);
            Assert.Empty(errors);
            Assert.Equal("verified", Psosf.Verify(readBack, keys)["status"]!.GetValue<string>());
        }
        finally { File.Delete(path); }
    }

    [Fact]
    public void AttachSignatureRefusesAWrongSignature()
    {
        var entries = Entries(Load("conformance", "signatures", "signing-message.json")["entries"]);
        var (_, publicKey) = Psosf.GenerateKey();
        var details = new SigningDetails("k1", "author", new Signer("agent", "bot"), "2026-11-29T10:00:00Z");
        var e = Assert.Throws<PsosfException>(() =>
            Psosf.AttachSignature(entries, Convert.ToBase64String(new byte[64]), details, publicKey));
        Assert.Contains("does not verify", e.Message);
    }

    [Fact]
    public void DiffSummarizeAndPatch()
    {
        var before = Entries(Load("conformance", "cases", "compatible-basic", "case.json")["input"]!["entries"]);
        var after = before.ToDictionary(kv => kv.Key, kv => kv.Value);
        after["manifest.json"] = after["manifest.json"].Replace("\"Conformance\"", "\"Ledger\"");
        after["Accounts.csv"] = after["Accounts.csv"].Replace("435", "436");

        var diff = Psosf.Diff(before, after);
        Assert.Equal(1, diff["psosf-diff"]!.GetValue<int>());
        var summary = Psosf.Summarize(diff);
        Assert.Equal("1 manifest field changed (name). In \"Accounts\", 1 row changed.", summary.Text);
        Assert.Contains("- C2 (amount): `435` changed to `436`.", summary.Details);

        var patched = Psosf.Patch(before, diff);
        Assert.True(Psosf.Diff(patched, after)["identical"]!.GetValue<bool>());
        var e = Assert.Throws<PsosfException>(() => Psosf.Patch(after, diff));
        Assert.Contains("doesn't apply", e.Message);
    }

    [Fact]
    public void FormulaCases()
    {
        // The same trees as every other implementation: equal JSON data, and
        // byte-identical EDN text.
        foreach (var c in Load("conformance", "formulas.json")["cases"]!.AsArray())
        {
            var name = c!["name"]!.GetValue<string>();
            var formula = c["formula"]!.GetValue<string>();
            var names = c["names"] is JsonObject n ? Entries(n) : null;
            Assert.True(JsonNode.DeepEquals(c["json"], Psosf.ParseFormula(formula, names)), $"{name}: JSON");
            Assert.Equal(c["edn"]!.GetValue<string>(), Psosf.ParseFormulaEdn(formula, names));
        }
    }

    /// <summary>JSON values compared as JSON compares them: 10 and 10.0 are the same number.</summary>
    private static bool SameJson(JsonNode? a, JsonNode? b)
    {
        switch (a, b)
        {
            case (null, null): return true;
            case (JsonObject x, JsonObject y):
                return x.Count == y.Count && x.All(kv => y.ContainsKey(kv.Key) && SameJson(kv.Value, y[kv.Key]));
            case (JsonArray x, JsonArray y):
                return x.Count == y.Count && x.Zip(y).All(p => SameJson(p.First, p.Second));
            case (JsonValue x, JsonValue y):
                var kind = x.GetValueKind();
                if (kind != y.GetValueKind()) return false;
                return kind switch
                {
                    System.Text.Json.JsonValueKind.Number => x.GetValue<double>() == y.GetValue<double>(),
                    System.Text.Json.JsonValueKind.String => x.GetValue<string>() == y.GetValue<string>(),
                    _ => x.ToJsonString() == y.ToJsonString(),
                };
            default: return false;
        }
    }

    [Fact]
    public void NotationCases()
    {
        // PebbleScript text and JSON Notation, both ways, as every other implementation converts them.
        foreach (var c in Load("conformance", "notation.json")["cases"]!.AsArray())
        {
            var name = c!["name"]!.GetValue<string>();
            var notation = c["notation"];
            if (c["error"] is JsonNode error && error.GetValue<bool>())
            {
                var refused = c.AsObject().ContainsKey("text")
                    ? Psosf.TextToNotation(c["text"]!.GetValue<string>())
                    : Psosf.NotationToText(notation!);
                Assert.False(refused["ok"]!.GetValue<bool>(), name);
                Assert.NotEmpty(refused["errors"]!.AsArray());
                continue;
            }
            var items = notation is JsonObject ? new JsonArray(notation.DeepClone()) : notation;
            var toNotation = Psosf.TextToNotation(c["text"]!.GetValue<string>());
            Assert.True(toNotation["ok"]!.GetValue<bool>(), $"{name}: {toNotation.ToJsonString()}");
            Assert.True(SameJson(items, toNotation["notation"]), $"{name}: text -> JSON gives {toNotation["notation"]!.ToJsonString()}");
            var canonical = (c["canonical-text"] ?? c["text"])!.GetValue<string>();
            var toText = Psosf.NotationToText(notation!);
            Assert.True(toText["ok"]!.GetValue<bool>(), $"{name}: {toText.ToJsonString()}");
            Assert.Equal(canonical, toText["text"]!.GetValue<string>());
        }
    }

    [Fact]
    public void NotationErrorsNameTheirLineAndItem()
    {
        var r = Psosf.TextToNotation("Totals.\npebblestream:sum(\"a\", \"b\", \"c\")");
        Assert.False(r["ok"]!.GetValue<bool>());
        Assert.Equal(2, r["errors"]![0]!["line"]!.GetValue<int>());
        var t = Psosf.NotationToText("[{\"comment\": \"x\"}, {\"directive\": \"nope\"}]");
        Assert.Equal(1, t["errors"]![0]!["item"]!.GetValue<int>());
        Assert.NotNull(Psosf.NotationSchema()["$defs"]!["directive-join"]);
    }

    [Fact]
    public void DateCases()
    {
        // PSOSF dates to Excel serials and back, as every other implementation converts them.
        var cases = Load("conformance", "dates.json")["cases"]!.AsArray();
        Assert.True(cases.Count > 900);
        foreach (var c in cases)
        {
            var name = c!["name"]!.GetValue<string>();
            var system = c["date-system"]?.GetValue<int>() ?? 1900;
            var result = c["kind"]!.GetValue<string>() == "to-serial"
                ? Psosf.DateToSerial(c["date"]!.GetValue<string>(), system)
                : Psosf.SerialToDate(c["serial"]!.GetValue<double>(), system, c["number-format"]?.GetValue<string>(),
                                     c["fraction-digits"]?.GetValue<int>() ?? 0);
            var want = c["expect"]!.AsObject();
            if (want.ContainsKey("error"))
            {
                Assert.False(result["ok"]!.GetValue<bool>(), name);
                Assert.Equal(want["error"]!.GetValue<string>(), result["error"]!["code"]!.GetValue<string>());
                continue;
            }
            Assert.True(result["ok"]!.GetValue<bool>(), $"{name}: {result.ToJsonString()}");
            foreach (var (key, value) in want)
                Assert.True(SameJson(value, result[key]), $"{name}: {key} expected {value!.ToJsonString()}, got {result.ToJsonString()}");
        }
    }
}

