# Synthetic Audible protocol fixtures

Copied unchanged from https://github.com/mkb79/audible-rs/tree/4f4dde3f95d3d89edb1d8c3ec39741cf2421f7f0/tests/fixtures under its MIT license (included). No real account, voucher, book or credentials are present. The upstream scripts/gen_fixtures.py explicitly generates a throwaway RSA key, invented ADP token, synthetic device/user IDs and a synthetic encrypted voucher.

Upstream revision: 4f4dde3f95d3d89edb1d8c3ec39741cf2421f7f0. Source paths: tests/fixtures/signing.json and tests/fixtures/voucher.json. Native tests use these as independent protocol goldens. No AGPL/GPL implementation code is copied.

## Additional independent balanced-key fixture

`audible-balanced-signing.json` contains an original synthetic2048-bit key generated locally with `/usr/bin/openssl genrsa 2048`. Expected signatures were computed independently using `/usr/bin/openssl dgst -sha256 -sign <temporary-synthetic-key>` over the exact newline-separated request bytes. No encoder/tool is needed to run the native tests. Request cases and invented ADP token retain the upstream MIT fixture attribution; the original upstream JSON files remain unchanged.

The original upstream Python-generated key has1088/960-bit primes. On the tested iOS simulator, Apple Security imports it, but direct private signing fails with `errSecParam (-50)`. Its unchanged expected signatures are all verified using the corresponding native public key, including changed-message rejection. The separate balanced fixture tests exact native private signatures in both PKCS#1 and PKCS#8 forms; a native Apple-generated key separately exercises export/import and signing. This is a demonstrated restriction for that particular key, not a general claim about every unbalanced key or actual Audible credentials. No live account was used.
