# 28 October 2026 — listener tools

Tested source: **uncommitted on `8e34a0f`**, Android `2026.10.28` / code **59**. Frozen source-input manifest: `/tmp/myaudiobooks-20261028-batch/source-inputs.sha256`, SHA-256 `5ac222d41028ca87791c97dcdd00143722ed9692a2a4b1de60d4b5becbbbf881`. No commit, tag, push or publication was performed.

## Build and deterministic checks

- Final `python3 scripts/build_release.py`: passed; full JVM **924 tests: 922 passed, 2 skipped**, release lint, signed universal/arm64 assembly, version/certificate/ABI checks. Earlier isolated debug main/test assembly and lint passed (0 errors, 146 warnings).
- Python tooling: **58 tests: 56 passed, 2 skipped**; the 35 release-tooling tests were rerun after the final calendar suffix guard change and passed.
- **Six distinct UI tests passed across focused rounds**: import choice/review (2), personal/native topics and empty entities (2), diagnostics (1), and actual Media3 speed controls (1). The speed fixture exercised 0.85×, 0.01× adjustment, reset, range endpoints, persistence when reopening and continued real playback.
- Full-suite obsolete keyword-fallback expectations were updated to assert explicit native browsing/unsupported behavior. Two pre-existing fixture-only Compose lint errors were corrected with static snapshots outside composition.

Signed arm64 artifact: `dist/MyAudiobooks-v2026.10.28-arm64-v8a.apk`, SHA-256 `ffe08ed1415718c8dc1ee4639e98883db168f0567f0d618fd2b46e6b5205be59`. Universal: `dist/MyAudiobooks-v2026.10.28.apk`, SHA-256 `c9d70bed802f8a0ceede0e590ea0b50de104ea81f2a94384f81642e51161dfe8`. Debug QA artifact: `dist/MyAudiobooks-2026.10.28-debug-qa.apk`.

## Emulator: real folder import and rendered checks

`MyAudiobooks_API36`, arm64/API 36, serial `emulator-5554`, normal font scale **1.0**. Only isolated `app.mybooks.redesignqa` / `.test` packages were installed after APK IDs, compiled instrumentation target and signing identity checks. The real emulator installation was preserved.

Actual Library → Import audio → Android folder picker → Allow → review imported two synthetic WAVs plus a cover as one book. Review inferred the folder title and parent author; playback opened **Part 2 before Part 10** and advanced. Force-stop/relaunch retained the book and persisted read permission. Repeating the real picker/import showed “already in your library”; before/after SQLite snapshots confirmed one identical book ID, chapter 0, **1033 ms** position and completion status.

A new synthetic DocumentsProvider instrumentation fixture failed its Android permission/bootstrap boundary and was removed rather than weakening production checks or leaving a failing test. The real picker, restart, repeat-import and playback observations above replace that fixture's claimed coverage.

Visual critique accepted the themed smooth speed slider, two-column presets and compact fine controls. It found and corrected stale topic results under empty Authors/Series, explicit dark-theme heading contrast, and standalone fixture insets/content color. Corrected renders were rechecked; no must-fix remained. Existing “1 books” grammar was deferred outside this batch.

## Authorized Pixel 10 Pro upgrade and populated library

Verified installed `app.mybooks` `0.12.27` / code 58 and established release certificate SHA-256 `0f627b0eaef4877011b1541d58cd0090e150ae9219bf0d83240b405f62038407`. Matching signed **in-place `adb install -r`** to code 59 succeeded. No uninstall, clear-data, instrumentation or file import was performed against the phone's real installation.

The **380-book library** loaded. Native **ABB Romance tag** and **Libby Juvenile Fiction subject** returned real provider results; unsupported source/topic combinations reported that boundary. Personal/related topic groups and library-derived author/series selections rendered and worked. About showed **Pixel 10 Pro**, version/code and installed source enabled/loaded/local sign-in state without account names or secrets. Source availability was not probed by diagnostics. The folder-import entry and 0.85× / reset-to-1× / 2× controls were checked.

The original **0.90×** speed and **paused chapter 66, 4:34** position were restored and visually confirmed. No real listening position or transport was changed. Normal text size only was used.

Evidence and concise logs: `/tmp/myaudiobooks-20261028-batch/`, screenshots under `screenshots/` and `screenshots/device-external-final/`. Phone screenshots are kept locally because they contain library content. Both task QA packages and `Documents/MyBooksQA28` were removed; session-owned Argent services stopped. The real phone app remains installed and paused.

The notices button targets repository file [`OPEN_SOURCE_NOTICES.txt`](../../OPEN_SOURCE_NOTICES.txt). That new GitHub file has **not been committed/pushed**, so its hosted link is not yet published. Bundled legal assets remain distributed. Native iOS parity remains [pending](ios-parity-backlog.md#ios-20261028-listener-tools--folder-import-explore-topics-and-support).


## Compact diagnostics follow-up — 2026.10.28.1/code60

User feedback simplified the plugin report to one **Plugins** heading and one line per source, such as `Audible · signed in`, `ABB · signed out`, or `Libby · enabled`. Known providers use static friendly names (including Audiobook Guild); unknown plugins use a validated public source ID. Typed optional authentication state replaces verbose runtime/auth strings. Disabled state remains explicit, and a load-failure count appears only when nonzero. Platform facts remain unchanged; no live connectivity claim is introduced.

Final `python3 scripts/build_release.py` passed: **926 JVM tests: 924 passed, 2 skipped**, including all **6 diagnostics tests**, plus release lint, signing, architectures and calendar-suffix packaging validation. The About instrumentation assertion was adapted to the compact header, but was not rerun for this formatting-only follow-up. Source-input manifest `/tmp/myaudiobooks-20261028-batch/source-inputs-diag-compact.sha256` has SHA-256 `46191d4358f002263849b3a0507a86576a0804c52196eb688471b72e62f27e7a`.

Verified `app.mybooks` code59 and the established matching certificate before successful signed **in-place install-r** of code60 on the authorized Pixel 10 Pro. No library, listening position, speed, transport, account or folder-grant action was taken. The phone was actively being used in another app, so **the compact report was not visually rechecked on the phone**; no taps were issued to that unrelated app. The earlier box/layout verification above remains evidence for code59 only. No new emulator session or broad QA matrix was started.

Artifacts: `dist/MyAudiobooks-v2026.10.28.1-arm64-v8a.apk`, SHA-256 `e3f0d29eb59f8d370230edaa31acf9ba5193a4ba4e3f48ed3283a67fdae5f825`; universal `dist/MyAudiobooks-v2026.10.28.1.apk`, SHA-256 `5fd4fbc65db2f85a2894367340f863a318f3714975bd069b899b4bc553c08a07`. No commit, push, tag or publication. Session-owned phone services were stopped; the real installation remains intact.


## Playback adjustment follow-up — 2026.10.28.2/code61

The corrected requested increment is **0.05×** for the smooth, unticked slider and ± buttons. Opening/reopening preserves the exact 0.85× shortcut and stored speed; 1× reset and existing presets remain. The signed gate passed **928 JVM tests: 926 passed, 2 skipped**, release lint and artifact checks. One actual Media3 speed fixture passed, including 0.85→0.90→0.85, slider movement, reset and reopen. The normal-scale capture is `screenshots/speed-sheet-005-light.png` in task scratch. Matching signed in-place phone installation succeeded; no phone app launch or playback setting was changed. This supersedes the earlier 0.01× adjustment target.

## Playback startup and series rows — 2026.10.28.3/code62

Final Android implementation source: `9bc2d61a20362a4db94c819fab6191c48fe5a58e` (the committed form of the exact integrated inputs built and tested before committing). The player tool order is **Speed, Sleep, EQ**. Immediate loading intent is keyed to the selected book/generation until real Media3 events settle; full and mini play buttons show the native cancellable spinner. Duplicate starts while pending are ignored. Pause/cancel, playing, preparation failure, stop/book changes and terminal controller failure clear loading; stale generation-tagged failures cannot overwrite a newer request. Protected item resolution remains inside the service.

Explore and Next in series rows now show genuine series/position above the author, with stronger series emphasis, readable long labels and no invented series for standalone books.

Final signed gate: **933 JVM tests: 931 passed, 2 skipped**, release lint and package/version/certificate/ABI checks passed. **Four distinct selected UI tests passed**: actual loading lifecycle, existing 0.05× speed fixture, and light/dark series-row fixtures. A first series fixture attempt had an ambiguous title matcher because cover placeholders repeat the title; the fixture was corrected without weakening hierarchy/wrap/action assertions. Spinner captures use two manual-clock phases because the automatic test clock skips infinite animations; native widget behavior was unchanged.

The gated HTTP/WAV Media3 fixture proved immediate pre-connection play/cancel/retry, pending full+mini UI, cancel without autoplay, actual advancing playback after retry, real missing-protected-package preparation failure, and successful subsequent book playback. The unit tracker covers stale failure/book generations and state transitions. **Successful encrypted Audible decoding/startup on the physical phone was not retested**; the protected fixture verifies the failure/recovery boundary only.

Rendered normal-text evidence: `/tmp/myaudiobooks-20261028-batch/screenshots/startup-series-final/`, `playback-loading-{full,mini}.png` and `-phase2.png`, and `discovery-series-hierarchy-{light,dark}.png`. The bounded fresh-eye review and coordinator recheck passed; no further changes were required.

Signed arm64 SHA-256: `4836b6d2bff6f9648bb84435373e8e673d0124dafc6b673080c60cf5c2b6fdc1`; universal: `e0666557b7f82554b89aa90e3b3e99673bba5e9e0564c08037259c4a586bea6e`. Artifacts are `dist/MyAudiobooks-v2026.10.28.3{,-arm64-v8a}.apk`. Verified installed phone code61 and matching release certificate, then **install-r to code62 succeeded**. Before updating, the read-only media-session check reported no target-app session; no phone UI was launched and no transport, position, speed, accounts or library data was changed.

The user subsequently authorized installation and deployment. This release includes the repository notices file and hands publication to the existing tag-triggered CI workflow; hosted completion is not checked here.

Task-owned emulator QA packages were removed after captures. The release tag `v2026.10.28.3` hands deployment to CI; hosted completion is intentionally not monitored.
