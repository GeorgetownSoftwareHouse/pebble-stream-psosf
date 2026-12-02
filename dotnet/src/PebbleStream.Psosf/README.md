# PebbleStream.Psosf

The official .NET library for the [Pebble Stream Open Spreadsheet Format](https://docs.pebblestream.com/docs/pebble-stream-open-spreadsheet-format) (PSOSF): read, write, classify, sign, verify and diff PSOSF archives.

```
dotnet add package PebbleStream.Psosf
```

```csharp
using PebbleStream.Psosf;

var result = Psosf.ClassifyFile("ledger.psosf");
Console.WriteLine(result["level"]);                    // invalid, valid or compatible

var (entries, errors) = Psosf.ReadFile("ledger.psosf");
var (privateKey, publicKey) = Psosf.GenerateKey();
var signer = new SigningDetails("acme/agents/ledger-bot/2026-11", "author", new Signer("agent", "ledger-bot"));
var signedEntries = Psosf.Sign(entries, privateKey, signer);

var changes = Psosf.DiffFiles("before.psosf", "after.psosf");
Console.WriteLine(Psosf.Summarize(changes).Details);  // what changed, to what, and where

// PebbleScript: JSON Notation to text, and back
var text = Psosf.NotationToText("""{"directive": "from", "sheets": ["Accounts"]}""")["text"];  // pebblestream:from("Accounts")
var notation = Psosf.TextToNotation("pebblestream:from(\"Accounts\")")["notation"];
```

It runs the same Clojure implementation as the JVM, JavaScript, Python and C libraries, on .NET through ClojureCLR, and passes the same conformance cases. Licensed under the Apache License 2.0.
