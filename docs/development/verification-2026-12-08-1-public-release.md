# Kvekk 2026.12.08.1 release

Published Android version `2026.12.08.1`, versionCode `116`, package `no.nixo.kvekk`.

Source: `24a2eee43a359c11627025d19381221184f7850c`. Receipt label: `public-android-v2026.12.08.1`.

Public release: https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/tag/v2026.12.08.1

## Signed build and anonymous verification

- Direct JVM suite: 1,850 tests, zero failures/errors, two skips.
- Play JVM suite: 1,777 tests, zero failures/errors, two skips.
- Direct and Play release lint passed; universal and arm64 APKs passed package, version, ABI and signing checks.
- Anonymous downloads of both APKs, update manifest, notices and checksums matched the staged hashes. The anonymous latest manifest also resolved to this version/code.
- Release certificate SHA-256: `0f627b0eaef4877011b1541d58cd0090e150ae9219bf0d83240b405f62038407`.

| Artifact | SHA-256 |
|---|---|
| `Kvekk-v2026.12.08.1.apk` | `114c1b8d60a42d86cc3fe2eb4c725e9d890463946ce01bf0ee094215d41d2f24` |
| `Kvekk-v2026.12.08.1-arm64-v8a.apk` | `6418e066a5a3cfddce76c2ce2715accc0c97a30bd911c8fc17079f388fabd7d1` |
| `update.json` | `75d6083dca9a392517da2e11e740ccda344ab76a9787ee3107978080cb789014` |
| `OPEN_SOURCE_NOTICES.txt` | `ad1183a7aad7f2a043aa715866f633d0aed63ff58310e2d9f541b6565b98a851` |
| `SHA256SUMS` | `c2447622aa6ea08fb67c56ca1753c2ccf292cee88a4417de21d069544d7d1d30` |

## Production website

On 2026-12-08, `https://kvekk.no` and its public routes passed the read-only production check. `HEAD /api/download` returned HTTP 302 to this release's universal APK, which returned HTTP 200; its URL matched the anonymous latest manifest. A contextual 1440 × 1100 browser screenshot showed the homepage, Download APK action and app previews.

The website remains independently deployed. This Android release did not redeploy it or change its settings. No device installation was performed during deployment.
