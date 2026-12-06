# Kvekk APK download filenames — 2026-11-01

Candidate `2026.11.01.4` / code75, package `app.mybooks`, source commit `0faf195`, based on `898aaa7`.

The release packager now emits `Kvekk-v<VERSION>.apk` and `Kvekk-v<VERSION>-arm64-v8a.apk` as primary downloads. Byte-identical `MyAudiobooks-…` universal and arm64 aliases preserve code74's strict updater and existing Obtainium filename filters. Historic tags/assets are unchanged. The manifest remains schema1 with its compatible legacy `apkUrl`; optional `brandedApkUrl` advertises the exact Kvekk asset to code75, which validates the same repository/version/filename boundaries and prefers it. Missing optional metadata retains historic filenames; malformed branded URLs reject the entire manifest.

## Local verification

- Focused updater: 13 tests passed, including legacy manifest fallback, direct Kvekk assets, preferred branded assets and rejection of wrong repository/host/scheme/tag/name/query/fragment/architecture in the optional URL.
- Focused release tooling: 38 tests passed, including the exact code74 manifest contract and matching canonical publisher/checker repository configuration. Full Python suite: 63 tests passed.
- `scripts/build_release.py`: exit0 in1m27s; 1,029 JVM tests, zero failures/errors, two skipped; release lint; package/version/certificate/architecture checks. The generated schema1 manifest contains code75, a real legacy universal alias and the exact branded primary URL. The private workflow uploads all four APK names and the generated manifest/checksums.
- Actual packaged SHA-256 values confirm both aliases are byte-identical to their primary APKs: universal `b9613c59ba1990e1bb246024560c9eb8971d21a240f01b0bc42c66dd2703c92c`; arm64 `ed624e7a5157420448848d77842eca3e8f82ad29da7ff72248135d5269b9b289`.

Disposable `Pixel_6_API_34_B` was rediscovered as emulator5554, initially without the app, font1.0. Established signed code74 was installed for a subsequent actual compatibility check against the published75 manifest. No real installation or library was changed. Before publication, this record establishes local verification only; hosted availability and actual old/new checker outcomes are recorded separately after handoff.

Logs and evidence: `/tmp/kvekk-apk-name-2026-11-01/`. No physical-phone or broad playback/library suite was run for this filename/manifest change.

## Public handoff and actual compatibility

Complete source commit `0faf195` and private tag `v2026.11.01.4` were pushed successfully using existing command-scoped SSH authentication; CI was handed off without monitoring. The exact verified local APKs were published at [public2026.11.01.4](https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/tag/v2026.11.01.4), targeting public repository commit `479c1bab4baa16ef28b327a0f2fa978d95efcc43`. All six uploaded asset digests match local checksums. Anonymous HEAD returned HTTP200 for all four APK names. The two primary responses explicitly report `Content-Disposition: attachment; filename=Kvekk-v2026.11.01.4.apk` and `…Kvekk-v2026.11.01.4-arm64-v8a.apk`. The anonymous latest manifest is schema1/code75 with the legacy compatibility URL and exact Kvekk branded URL. Large hosted APKs were not downloaded again; GitHub's server digests matched the local files.

Actual installed code74 successfully checked that published manifest and offered version2026.11.01.4 with a Download update action, proving the additional field does not break the previous checker. The same disposable installation then accepted `Kvekk-v2026.11.01.4-arm64-v8a.apk` as an in-place signed update to code75; completed welcome persisted. Code75 checked the published branded manifest and correctly reported no newer version. New75 selection of a future branded APK is covered by unit tests, not a subsequent-version device download.

Normal-text About states were inspected and before/after screenshots saved under the evidence directory. No layout changes were needed. The task-owned app and scoped Argent session were removed/stopped and the disposable emulator shut down afterward. Real app/device data was untouched.
