// Copyright 2026 Georgetown Software House, Inc.
// SPDX-License-Identifier: Apache-2.0

import com.pebblestream.psosf.Psosf;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The shared conformance suites and the signing, diff and patch round trips, run through the
 * Java class exactly as a Java program calls it. Run from the repository root; exits 1 on failure.
 */
public final class PsosfJavaTest {

    private static int checks = 0;
    private static int failures = 0;

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL: " + what);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> load(Path path) throws Exception {
        return (Map<String, Object>) Psosf.fromJson(new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
    }

    /** Findings as the suites compare them: code, file, line and column, sorted. */
    private static List<String> projections(Object findings) {
        List<String> out = new ArrayList<>();
        if (findings != null) {
            for (Object f : (List<?>) findings) {
                Map<?, ?> m = (Map<?, ?>) f;
                StringBuilder b = new StringBuilder();
                for (String k : new String[] {"code", "file", "line", "column"}) {
                    b.append(m.get(k) == null ? "-" : String.valueOf(m.get(k))).append('|');
                }
                out.add(b.toString());
            }
        }
        Collections.sort(out);
        return out;
    }

    /** JSON values compared as JSON compares them: 10 and 10.0 are the same number. */
    private static boolean sameJson(Object a, Object b) {
        if (a instanceof Number && b instanceof Number) {
            return ((Number) a).doubleValue() == ((Number) b).doubleValue();
        }
        if (a instanceof Map && b instanceof Map) {
            Map<?, ?> x = (Map<?, ?>) a, y = (Map<?, ?>) b;
            if (!x.keySet().equals(y.keySet())) return false;
            for (Object k : x.keySet()) if (!sameJson(x.get(k), y.get(k))) return false;
            return true;
        }
        if (a instanceof List && b instanceof List) {
            List<?> x = (List<?>) a, y = (List<?>) b;
            if (x.size() != y.size()) return false;
            for (int i = 0; i < x.size(); i++) if (!sameJson(x.get(i), y.get(i))) return false;
            return true;
        }
        return a == null ? b == null : a.equals(b);
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        Path conformance = Paths.get("conformance");

        // Classification cases
        for (Object n : (List<?>) load(conformance.resolve("cases.json")).get("cases")) {
            String name = (String) n;
            Path dir = conformance.resolve("cases").resolve(name);
            Map<String, Object> c = load(dir.resolve("case.json"));
            Map<String, Object> options = (Map<String, Object>) c.get("options");
            List<String> allowed = options == null ? null : (List<String>) options.get("allowed-functions");
            Map<String, Object> input = (Map<String, Object>) c.get("input");
            Map<String, Object> result = input.containsKey("zip")
                ? Psosf.classifyFile(dir.resolve((String) input.get("zip")).toString(), allowed)
                : Psosf.classify((Map<String, String>) input.get("entries"), allowed);
            Map<String, Object> expect = (Map<String, Object>) c.get("expect");
            check(expect.get("level").equals(result.get("level")), name + ": level " + result.get("level"));
            for (String key : new String[] {"errors", "warnings", "compatibility-errors"}) {
                check(projections(expect.get(key)).equals(projections(result.get(key))),
                      name + ": " + key + " " + projections(result.get(key)));
            }
        }

        // Signature cases
        for (Object n : (List<?>) load(conformance.resolve("signatures.json")).get("cases")) {
            String name = (String) n;
            Map<String, Object> c = load(conformance.resolve("signatures").resolve(name).resolve("case.json"));
            Map<String, Object> options = (Map<String, Object>) c.get("options");
            Map<String, Object> result = Psosf.verify(
                (Map<String, String>) ((Map<String, Object>) c.get("input")).get("entries"),
                (List<Map<String, Object>>) c.get("keys"),
                (String) options.get("received-at"),
                (List<String>) options.get("approver-custody"));
            Map<String, Object> expect = (Map<String, Object>) c.get("expect");
            check(expect.get("status").equals(result.get("status")), name + ": status " + result.get("status"));
            List<Object> valid = new ArrayList<>();
            for (Object s : (List<?>) result.get("signatures")) {
                valid.add(((Map<?, ?>) s).get("valid"));
            }
            check(expect.get("valid").equals(valid), name + ": valid " + valid);
        }

        // The signing message every platform must produce
        Map<String, Object> fixture = load(conformance.resolve("signatures").resolve("signing-message.json"));
        Map<String, Object> d = (Map<String, Object>) fixture.get("details");
        Map<String, Object> signer = (Map<String, Object>) d.get("signer");
        Psosf.SigningDetails details = new Psosf.SigningDetails(
            (String) d.get("key-id"), (String) d.get("role"), (String) signer.get("kind"), (String) signer.get("id"))
            .signedAt((String) d.get("signed-at"));
        Map<String, String> entries = (Map<String, String>) fixture.get("entries");
        check(fixture.get("message").equals(Psosf.signingMessage(entries, details)), "signing message");

        // Sign, verify, tamper, and write and read a file
        Map<String, String> keyPair = Psosf.generateKey();
        Psosf.SigningDetails bot = new Psosf.SigningDetails("k1", "author", "agent", "bot").signedAt("2026-11-30T10:00:00Z");
        Map<String, Object> owner = new HashMap<>();
        owner.put("kind", "agent");
        owner.put("id", "bot");
        Map<String, Object> record = new HashMap<>();
        record.put("key-id", "k1");
        record.put("public-key", keyPair.get("public-key"));
        record.put("owner", owner);
        List<Map<String, Object>> keys = Collections.singletonList(record);
        Map<String, String> signed = Psosf.sign(entries, keyPair.get("private-key"), bot);
        check("verified".equals(Psosf.verify(signed, keys).get("status")), "sign then verify");
        Map<String, String> tampered = new HashMap<>(signed);
        tampered.put("Accounts.csv", tampered.get("Accounts.csv").replace("435", "436"));
        check("failed".equals(Psosf.verify(tampered, keys).get("status")), "tampering is detected");
        Path file = Files.createTempFile("psosf", ".psosf");
        try {
            Psosf.writeFile(file.toString(), signed);
            Psosf.ReadResult read = Psosf.readFile(file.toString());
            check(read.errors().isEmpty(), "read back without errors");
            check("verified".equals(Psosf.verify(read.entries(), keys).get("status")), "verify after a file round trip");
        } finally {
            Files.deleteIfExists(file);
        }
        try {
            Psosf.attachSignature(entries, java.util.Base64.getEncoder().encodeToString(new byte[64]), bot,
                                  keyPair.get("public-key"));
            check(false, "a wrong signature is refused");
        } catch (Psosf.PsosfException e) {
            check(e.getMessage().contains("does not verify"), "a wrong signature is refused: " + e.getMessage());
        }

        // Formulas: the same trees as every other implementation
        @SuppressWarnings("unchecked")
        List<Object> formulaCases = (List<Object>) ((Map<String, Object>) Psosf.fromJson(
                new String(Files.readAllBytes(Paths.get("conformance", "formulas.json")), StandardCharsets.UTF_8))).get("cases");
        for (Object o : formulaCases) {
            @SuppressWarnings("unchecked") Map<String, Object> c = (Map<String, Object>) o;
            @SuppressWarnings("unchecked") Map<String, String> names = (Map<String, String>) c.get("names");
            String formula = (String) c.get("formula");
            check(c.get("json").equals(Psosf.parseFormula(formula, names)), "formula " + c.get("name") + ": JSON");
            check(c.get("edn").equals(Psosf.parseFormulaEdn(formula, names)), "formula " + c.get("name") + ": EDN");
        }

        // PebbleScript text and JSON Notation, in both directions
        @SuppressWarnings("unchecked")
        List<Object> notationCases = (List<Object>) ((Map<String, Object>) Psosf.fromJson(
                new String(Files.readAllBytes(Paths.get("conformance", "notation.json")), StandardCharsets.UTF_8))).get("cases");
        for (Object o : notationCases) {
            @SuppressWarnings("unchecked") Map<String, Object> c = (Map<String, Object>) o;
            String name = "notation " + c.get("name");
            Object notation = c.get("notation");
            if (Boolean.TRUE.equals(c.get("error"))) {
                Map<String, Object> r = c.containsKey("text")
                        ? Psosf.textToNotation((String) c.get("text"))
                        : Psosf.notationToText(notation);
                check(Boolean.FALSE.equals(r.get("ok")) && r.get("errors") != null, name + ": refused");
                continue;
            }
            Object items = notation instanceof Map ? Collections.singletonList(notation) : notation;
            Map<String, Object> toNotation = Psosf.textToNotation((String) c.get("text"));
            check(Boolean.TRUE.equals(toNotation.get("ok")), name + ": text -> JSON " + toNotation.get("errors"));
            check(sameJson(items, toNotation.get("notation")), name + ": text -> JSON gives " + toNotation.get("notation"));
            Object canonical = c.containsKey("canonical-text") ? c.get("canonical-text") : c.get("text");
            check(canonical.equals(Psosf.notationToText(notation).get("text")), name + ": JSON -> text");
        }
        check(Psosf.notationSchema().containsKey("$defs"), "the notation schema");
        check(Psosf.notationToTextJson("{\"notation\": {\"directive\": \"unique\"}}").contains("pebblestream:unique"),
              "notationToTextJson");
        try {
            Psosf.textToNotationJson("{}");
            check(false, "a request without text is refused");
        } catch (Psosf.PsosfException e) {
            check(e.getMessage().contains("\"text\""), "a request without text is refused: " + e.getMessage());
        }

        // Dates and Excel serials, both ways
        @SuppressWarnings("unchecked")
        List<Object> dateCases = (List<Object>) ((Map<String, Object>) Psosf.fromJson(
                new String(Files.readAllBytes(Paths.get("conformance", "dates.json")), StandardCharsets.UTF_8))).get("cases");
        for (Object o : dateCases) {
            @SuppressWarnings("unchecked") Map<String, Object> c = (Map<String, Object>) o;
            @SuppressWarnings("unchecked") Map<String, Object> want = (Map<String, Object>) c.get("expect");
            int system = c.containsKey("date-system") ? ((Number) c.get("date-system")).intValue() : 1900;
            Map<String, Object> r = "to-serial".equals(c.get("kind"))
                    ? Psosf.dateToSerial((String) c.get("date"), system)
                    : Psosf.serialToDate(((Number) c.get("serial")).doubleValue(), system, (String) c.get("number-format"),
                                         c.containsKey("fraction-digits") ? ((Number) c.get("fraction-digits")).intValue() : 0);
            String name = "date " + c.get("name");
            if (want.containsKey("error")) {
                @SuppressWarnings("unchecked") Map<String, Object> e = (Map<String, Object>) r.get("error");
                check(Boolean.FALSE.equals(r.get("ok")) && e != null && want.get("error").equals(e.get("code")), name + ": " + r);
            } else {
                boolean same = Boolean.TRUE.equals(r.get("ok"));
                for (Map.Entry<String, Object> kv : want.entrySet()) same &= sameJson(kv.getValue(), r.get(kv.getKey()));
                check(same, name + ": expected " + want + ", got " + r);
            }
        }
        check("2026-10-25T13:37:11".equals(Psosf.serialToDate(46320.56748842593).get("date")), "serialToDate defaults");

        // Diff, summarize and patch
        Map<String, String> after = new HashMap<>(entries);
        after.put("Accounts.csv", after.get("Accounts.csv").replace("435", "436"));
        Map<String, Object> diff = Psosf.diff(entries, after);
        check(Long.valueOf(1).equals(diff.get("psosf-diff")), "the diff is versioned");
        Map<String, Object> summary = Psosf.summarize(diff);
        check(((String) summary.get("summary")).contains("1 row changed"), "summary: " + summary.get("summary"));
        // An input worksheet (no formulas): the details give the affected row, not every value.
        check(((String) summary.get("details")).contains("Values changed in row 2"), "details: " + summary.get("details"));
        check(Boolean.TRUE.equals(Psosf.diff(Psosf.patch(entries, diff), after).get("identical")), "patch reproduces the second archive");
        try {
            Psosf.patch(after, diff);
            check(false, "a diff doesn't apply to the wrong archive");
        } catch (Psosf.PsosfException e) {
            check(e.getMessage().contains("doesn't apply"), "a diff doesn't apply to the wrong archive");
        }

        System.out.println(checks + " checks, " + failures + " failures");
        System.exit(failures == 0 ? 0 : 1);
    }
}
