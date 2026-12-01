// Copyright 2026 Georgetown Software House, Inc.
// SPDX-License-Identifier: Apache-2.0

using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text.Json.Nodes;
using PebbleStream.Psosf;
using Xunit;
using Xunit.Abstractions;

namespace PebbleStream.Psosf.Tests;

/// <summary>
/// Differential fuzzing: .NET must classify the JVM's generated inputs exactly as the JVM did.
/// Runs when PSOSF_DIFFERENTIAL names a cases file from <c>clojure -M:differential</c>; the nightly
/// fuzzing job sets it. .NET has its own ZIP reader, number parsing and regular-expression engine,
/// which is where platforms diverge.
/// </summary>
public class DifferentialTests
{
    private readonly ITestOutputHelper output;

    public DifferentialTests(ITestOutputHelper output) => this.output = output;

    private static string Projection(JsonNode? f) =>
        string.Join("|", new[] { "code", "file", "line", "column" }.Select(k =>
            f?[k] is JsonValue v ? (v.TryGetValue<string>(out var s) ? s : v.ToJsonString()) : "-"));

    private static List<string> Projections(JsonNode? findings) =>
        (findings?.AsArray() ?? new JsonArray()).Select(Projection).OrderBy(s => s, StringComparer.Ordinal).ToList();

    [Fact]
    public void DotNetAgreesWithTheJvm()
    {
        var path = Environment.GetEnvironmentVariable("PSOSF_DIFFERENTIAL");
        if (string.IsNullOrEmpty(path)) return; // only in the nightly fuzzing job

        var cases = JsonNode.Parse(File.ReadAllText(path))!["cases"]!.AsArray();
        var mismatches = new List<string>();
        foreach (var c in cases)
        {
            JsonNode result;
            if (c!["zip"] is JsonNode zip)
            {
                var file = Path.Combine(Path.GetTempPath(), Guid.NewGuid() + ".psosf");
                File.WriteAllBytes(file, Convert.FromBase64String(zip.GetValue<string>()));
                try { result = Psosf.ClassifyFile(file); }
                finally { File.Delete(file); }
            }
            else
            {
                var entries = c["entries"]!.AsObject().ToDictionary(kv => kv.Key, kv => kv.Value!.GetValue<string>());
                result = Psosf.Classify(entries);
            }
            var expect = c["expect"]!;
            var same = expect["level"]!.GetValue<string>() == result["level"]!.GetValue<string>()
                && new[] { "errors", "warnings", "compatibility-errors" }.All(k =>
                       expect[k]!.AsArray().Select(x => x!.GetValue<string>()).SequenceEqual(Projections(result[k])));
            if (!same)
                mismatches.Add($"{c["name"]}:\n  JVM:  {expect.ToJsonString()}\n  .NET: level {result["level"]}, " +
                               $"errors {string.Join(", ", Projections(result["errors"]))}");
        }
        foreach (var m in mismatches.Take(10)) output.WriteLine(m);
        Assert.True(mismatches.Count == 0, $"{mismatches.Count} of {cases.Count} cases differ from the JVM:\n" +
                                           string.Join("\n", mismatches.Take(10)));
    }
}
