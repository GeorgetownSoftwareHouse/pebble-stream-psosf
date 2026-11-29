// Copyright 2026 Georgetown Software House, Inc.
// SPDX-License-Identifier: Apache-2.0

package com.pebblestream.psosf;

import clojure.java.api.Clojure;
import clojure.lang.ExceptionInfo;
import clojure.lang.IFn;
import clojure.lang.IPersistentMap;
import clojure.lang.Keyword;
import clojure.lang.PersistentHashMap;
import com.code_intelligence.jazzer.api.FuzzedDataProvider;

import java.io.File;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

/**
 * Coverage-guided fuzzing of the PSOSF readers with Jazzer. Each input drives
 * one reader; anything other than a result or the reader's own error is a
 * finding. See .github/workflows/fuzz.yml.
 */
public class PsosfFuzzer {

    private static IFn classify;
    private static IFn readZip;
    private static IFn readJson;
    private static IFn readCsv;
    private static final Keyword JSON_ERROR = Keyword.intern("psosf", "json-error");
    private static final Keyword CSV_ERROR = Keyword.intern("psosf", "csv-error");

    public static void fuzzerInitialize() {
        IFn require = Clojure.var("clojure.core", "require");
        for (String ns : new String[] {"psosf.core", "psosf.archive", "psosf.json", "psosf.csv"}) {
            require.invoke(Clojure.read(ns));
        }
        classify = Clojure.var("psosf.core", "classify");
        readZip  = Clojure.var("psosf.archive", "read-zip");
        readJson = Clojure.var("psosf.json", "read-str");
        readCsv  = Clojure.var("psosf.csv", "read-records");
    }

    private static boolean expected(ExceptionInfo e, Keyword key) {
        IPersistentMap data = e.getData();
        return data != null && data.containsKey(key);
    }

    public static void fuzzerTestOneInput(FuzzedDataProvider data) throws Exception {
        switch (data.consumeInt(0, 3)) {
            case 0: {
                // An archive of a few entries with fuzzed paths and contents.
                Map<String, String> entries = new HashMap<>();
                entries.put("manifest.json", data.consumeString(400));
                int n = data.consumeInt(0, 4);
                for (int i = 0; i < n; i++) {
                    entries.put(data.consumeString(40), data.consumeString(2000));
                }
                entries.put("Accounts.csv", data.consumeRemainingAsString());
                classify.invoke(PersistentHashMap.create(entries));
                break;
            }
            case 1: {
                File f = File.createTempFile("fuzz", ".psosf");
                try {
                    Files.write(f.toPath(), data.consumeRemainingAsBytes());
                    readZip.invoke(f.getPath());
                } finally {
                    f.delete();
                }
                break;
            }
            case 2: {
                try { readJson.invoke(data.consumeRemainingAsString()); }
                catch (ExceptionInfo e) { if (!expected(e, JSON_ERROR)) throw e; }
                break;
            }
            default: {
                try { readCsv.invoke(data.consumeRemainingAsString()); }
                catch (ExceptionInfo e) { if (!expected(e, CSV_ERROR)) throw e; }
            }
        }
    }
}
