/* Copyright 2026 Georgetown Software House, Inc.
 * SPDX-License-Identifier: Apache-2.0
 *
 * A smoke test of libpsosf from C: generate a key, sign an archive and
 * verify it, then convert PebbleScript between text and JSON Notation.
 * Exits non-zero on failure.
 *   cc native/test/smoke.c -I target/native -L target/native -lpsosf -o target/native/smoke */
#include <stdio.h>
#include <string.h>
#include "psosf.h"

static int contains(const char *s, const char *part) { return strstr(s, part) != NULL; }

int main(void) {
    graal_isolate_t *isolate = NULL;
    graal_isolatethread_t *thread = NULL;
    if (graal_create_isolate(NULL, &isolate, &thread) != 0) { fprintf(stderr, "no isolate\n"); return 1; }

    char *key = psosf_generate_key_json(thread, "{}");
    char priv[64] = {0}, pub[64] = {0};
    if (sscanf(strstr(key, "\"private-key\":\"") + 15, "%63[^\"]", priv) != 1 ||
        sscanf(strstr(key, "\"public-key\":\"") + 14, "%63[^\"]", pub) != 1) { fprintf(stderr, "bad key: %s\n", key); return 1; }
    psosf_free(thread, key);

    const char *entries =
        "{\"manifest.json\":\"{\\n  \\\"format\\\": \\\"psosf\\\",\\n  \\\"format-version\\\": \\\"1.1\\\",\\n  \\\"name\\\": \\\"Ledger\\\",\\n  \\\"sheets\\\": [\\n    \\\"Accounts\\\"\\n  ]\\n}\\n\","
        "\"Accounts.csv\":\",\\ntext,number\\n,\\nid,amount\\n1,435\\n\"}";
    char request[8192];
    snprintf(request, sizeof request,
             "{\"entries\":%s,\"private-key\":\"%s\",\"key-id\":\"k1\",\"role\":\"author\","
             "\"signer\":{\"kind\":\"agent\",\"id\":\"smoke\"},\"signed-at\":\"2026-11-29T10:00:00Z\"}", entries, priv);
    char *signed_response = psosf_sign_json(thread, request);
    if (!contains(signed_response, "signatures.json")) { fprintf(stderr, "sign failed: %s\n", signed_response); return 1; }

    /* The response is {"entries": {...}}: add the keys to make the verify request. */
    char verify[16384];
    size_t n = strlen(signed_response);
    if (n + 256 > sizeof verify) { fprintf(stderr, "response too large\n"); return 1; }
    memcpy(verify, signed_response, n - 1);               /* everything but the final } */
    snprintf(verify + n - 1, sizeof verify - (n - 1),
             ",\"keys\":[{\"key-id\":\"k1\",\"public-key\":\"%s\",\"owner\":{\"kind\":\"agent\",\"id\":\"smoke\"}}]}", pub);
    char *result = psosf_verify_json(thread, verify);
    int ok = contains(result, "\"status\":\"verified\"");
    printf("verify: %s\n", ok ? "verified" : result);
    psosf_free(thread, result);
    psosf_free(thread, signed_response);

    /* PebbleScript text to JSON Notation and back. */
    char *notation = psosf_text_to_notation_json(thread,
        "{\"text\":\"pebblestream:join(Rates, id, rate-id)\"}");
    int notation_ok = contains(notation, "\"source-column\":\"rate-id\"");
    printf("text to notation: %s\n", notation_ok ? "ok" : notation);
    psosf_free(thread, notation);
    char *text = psosf_notation_to_text_json(thread,
        "{\"notation\":{\"directive\":\"sort\",\"columns\":[{\"column\":\"Date\",\"order\":\"desc\"}]}}");
    int text_ok = contains(text, "pebblestream:sort(\\\"Date\\\":desc)");
    printf("notation to text: %s\n", text_ok ? "ok" : text);
    psosf_free(thread, text);

    /* A date to an Excel serial, and a serial back to the date. */
    char *serial = psosf_date_to_serial_json(thread, "{\"date\":\"2026-10-25T12:00:00\"}");
    int serial_ok = contains(serial, "\"serial\":46320.5");
    printf("date to serial: %s\n", serial_ok ? "ok" : serial);
    psosf_free(thread, serial);
    char *date = psosf_serial_to_date_json(thread, "{\"serial\":46320.5}");
    int date_ok = contains(date, "\"date\":\"2026-10-25T12:00:00\"");
    printf("serial to date: %s\n", date_ok ? "ok" : date);
    psosf_free(thread, date);

    graal_tear_down_isolate(thread);
    return ok && notation_ok && text_ok && serial_ok && date_ok ? 0 : 1;
}
