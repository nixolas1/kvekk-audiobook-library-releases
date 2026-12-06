# Audible download details release — 2026-11-01

Candidate: `2026.11.01.6`/code77, package `no.nixo.kvekk`, on integrated main `5a142f2`. The batch retains the current recording-specific metadata preflight, preferred-format/estimated-size display, preparation duplicate guard and Downloads progress/recovery handoff. No iOS or shared-core code changed.

## Focused UI evidence

Disposable `Pixel_6_API_34_B`, rediscovered as emulator-5554, font1.0. Both real app IDs and QA IDs absent before setup. Task-local validated Gradle override produced app.mybooks.redesignqa and app.mybooks.redesignqa.test; both debug certificate fingerprints were checked before install. No real app was replaced or cleared.

Component fixtures cover long title, preferred DRM format/estimated size and fallback caveat, disabled preparation action,42% active progress with Open Downloads, dark unknown-size retry and failure recovery. Journey uses a synthetic owned recording and invalid fixture signing key so acquisition fails locally; it checks enqueue, detail dismissal into Downloads, reopening the saved recording and recovery navigation. It is not a live Audible transfer/account or playback check.

Fixture updates handle fresh welcome and the actual Android notification permission prompt. An initial missing permission response and an Android UiAutomation collision were resolved by handling the system dialog and stopping only the task device’s Argent service before instrumentation. No production assertion was removed. Full-device screenshots replace cropped Compose-root captures; a capture-only400ms wait settles native window entrance animation outside the Compose clock.

Final fixture run:3 tests passed,0 skipped/failures,7.7s. Parent review of estimate/progress and local review of light/dark recovery states found clear grouping/actions without clipping; no product polish changes requested. Stable full-device reopened modal capture now verifies the visible recovery state, supplementing its successful navigation assertions.

Evidence and verbose logs: `/tmp/kvekk-audible-release-77/`; inspected screenshots under `evidence/`. Historical pre-consolidation checks remain in [the earlier report](verification-2026-10-31-audible-download.md).

## Release gate

Final signed build, hosted delivery and cleanup results are recorded below after completion.

Full signed gate passed2m17s:1,034 JVM tests,0 failures/errors,2 skipped; release lint and both APK package/version/certificate/architecture checks passed. QA rendering artifact used code76 metadata with the same integrated application logic; its SHA-256 was `5affa20805c5f1732348b6b7ea643d442936d51a8e3a2193284d97b9d2568e1c`. The final signed release differs by the77 version bump and is checked separately below.

Signed76→77 `adb install -r` succeeded on disposable B without clearing/uninstalling the app. The skipped-welcome disposition survived and the app opened Library. This is a narrow empty-library preference check, not populated-library/account migration evidence.

Universal SHA-256: `54125aaf0c889d29cd4a099554124305ce31f18ff37d84a833183547e7e5c38c`; arm64: `7286552b82d6fba45ff386de244859403ccea97c419f5205fb0e006ec84fa929`. Both use the established certificate from release-signing.sha256.

Release source/tag: `c55e3a7` / `v2026.11.01.6`; private CI handed off after successful tag push and not monitored. Manual public release is hosted in `nixolas1/kvekk-audiobook-library-releases`, with its tag targeting public commit `564cd77289e0de2004e3c6a1052185d1d9201e53`. No private source history or generated private notes were published.

Hosted verification: exactly two Kvekk APKs, update.json and SHA256SUMS; all anonymous HEAD200, APK Content-Disposition filenames correct, all GitHub asset SHA-256 digests equal local verified bytes. Latest manifest GET exactly equals the local package/version/primary-URL manifest. Hosted APKs were not downloaded again; server digests matched. The exact installed signed77 app’s manual check completed with “No newer public version is available”; `evidence/signed77-live-update-current.png` records it. No physical device, live account download, playback or future-version browser installation was newly verified.

Cleanup: preserved all six UI captures and signed77 live-check screenshot outside the checkout, removed only task-owned QA app/test and disposable signed-app installation, stopped scoped Argent services and shut down B cleanly. Real app.mybooks/no.nixo.kvekk data and other devices were untouched. No browser session was needed.

Website owner deployed prepared source `a2e04a9` to `https://kvekk.no` (deployment `dpl_7RasmM7SVrnUBCDot5Vt2reDTM87`). Reported checks: home/About/Privacy/Markdown200 and exact build match; softwareVersion2026.11.01.6; HEAD /api/download302 to the exact Kvekk77 primary APK without incrementing download count; metadata/security404 checks and6 pond+12 backend tests passed. The site retained the previously approved consolidated footer interaction; this release’s website edits were version/download/metadata paths only.
