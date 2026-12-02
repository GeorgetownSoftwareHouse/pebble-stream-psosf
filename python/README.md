# pebblestream-psosf

Read, write, classify, sign and verify [Pebble Stream Open Spreadsheet Format](https://docs.pebblestream.com/docs/pebble-stream-open-spreadsheet-format) (PSOSF) archives from Python.

```
pip install pebblestream-psosf
```

```python
import psosf

result = psosf.classify_file("ledger.psosf", allowed_functions=["SUM", "IF"])
print(result["level"])                       # invalid, valid or compatible

entries, errors = psosf.read_file("ledger.psosf")
private_key, public_key = psosf.generate_key()
signed = psosf.sign(entries, private_key, key_id="acme/agents/ledger-bot/2026-11",
                    role="author", signer={"kind": "agent", "id": "ledger-bot"})
report = psosf.verify(signed, keys=[{"key-id": "acme/agents/ledger-bot/2026-11",
                                     "public-key": public_key,
                                     "owner": {"kind": "agent", "id": "ledger-bot"}}])
print(report["status"])                      # verified

# PebbleScript: JSON Notation to text, and back
psosf.notation_to_text({"directive": "from", "sheets": ["Accounts"]})["text"]   # 'pebblestream:from("Accounts")'
psosf.text_to_notation('pebblestream:from("Accounts")')["notation"]           # [{'directive': 'from', 'sheets': ['Accounts']}]
```

For a key the library should never see (a key service, a hardware key), sign in two steps:

```python
message = psosf.signing_message(entries, key_id=key_id, role="approver", signer=signer, signed_at=when)
signature = my_key_service.sign(message.encode("utf-8"))      # Ed25519
signed = psosf.attach_signature(entries, signature, key_id=key_id, role="approver",
                                signer=signer, signed_at=when, public_key=public_key)
```

The package wraps `libpsosf`, built from the same Clojure library as the JVM and JavaScript packages, so all three classify and verify identically. Licensed under the Apache License 2.0.
