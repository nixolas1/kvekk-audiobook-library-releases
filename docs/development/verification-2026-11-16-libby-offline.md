# Libby borrowing and offline download recovery, 2026-11-16

Initial Android fixture source: `0480323`, based on `8081791`. Later live and source-only follow-ups are distinguished below. Version `2026.11.15`, code 93, with an isolated QA application ID. No release or deployment was performed. No iOS or shared-core code changed.

## Behavior

The title-specific Libby page offers **Borrow and download** when the connected card has an eligible native borrowing offer, **Place hold** when appropriate, and an official-title fallback otherwise. Loading and refresh failures remain explicit. A successful borrow starts its download callback only after a fresh loan response contains exactly the requested card, title and library. Missing or mismatched confirmation stays on the page with recovery guidance. Existing confirmed loans still use the app's direct download path.

Downloads gives a refused Libby loan a primary **Continue download** action when its exact official library page is known. The follow-up browser flow delegates a separate browser session from the connected native account, opens the exact borrowed title, prepares its audio and resumes the existing queue automatically. The original three-step manual browser header was superseded. Without a verified library page, the row asks the listener to refresh Libby loans instead of advertising an unavailable action. Retry and Open in Libby remain available.

Streaming is excluded. The requested player is Kvekk's native player; a separate Libby web playback option does not meet that scope. Assisted browser preparation remains a download-recovery step.

## Final live result

On source `4ae2f89`, APK SHA-256 `04e73c7b6ca03bb160656b89a9ef1f350461e9a52902ebbe9fdc8cbbcc48df3d`, the reconnected existing loan completed automatic recovery on its first attempt. The user confirmed that the book plays and has audio. Details and retained evidence follow the chronological checks below.

## Initial fixture checks and artifacts

- `:app:assembleDebug` passed for the initial fixture source, including the restored existing-loan fast path.
- Focused JVM suite passed **92 tests**, zero failures or skips: `:app:testDebugUnitTest --tests '*Libby*' --tests '*DownloadCoordinatorTest*'`.
- Isolated instrumentation passed **11 tests** on `Pixel_6_API_34_B`, serial `emulator-5556`, normal font scale `1.0`: `LibbyManagementScreenTest` and `LibbyDownloadRecoveryUiTest`.
- APK IDs and matching Android Debug signing certificates were checked before installing. The isolated package was `app.mybooks.libbydesignqa`; this initial install preserved existing packages. Its later emulator snapshot rollback is recorded below.
- App APK SHA-256: `bba683bc8b0fea039539b83fb6e9ac8315d0cab95d3b7f5b807ec2e2b883111b`.
- Test APK SHA-256: `d1dd804d4811bf6a832df36b6f4b21f633c0ebff92ad2a58d5179f1a2897d2f7`.

Retained local evidence: `~/.codex/visualizations/2026/11/16/01a1e604-69e4-7a31-8907-39d3fd2ae343/libby-offline/`. Its manifest records source and image hashes, APK identity and state labels. `captures/` contains signed-out, borrow light/dark, confirmed loan, hold, refresh error, unconfirmed borrow and download-recovery states with/without a verified library URL.

The default Android test source set has unrelated compile errors in Audiobookshelf and old listener fixtures. The focused QA build used the retained scratch init script to set both Java and Kotlin androidTest source directories to a copy of just the two test classes and `design/DesignCapture.kt`. A minimal scratch manifest omits unrelated hardcoded document providers, avoiding collisions with existing QA installations. For a disposable target only, copy those current files to `/tmp/kvekk-libby-20261116/test-src/{ui,design}/`, use the retained `qa.init.gradle` and `AndroidManifest.xml`, then run:

```sh
./gradlew -I /tmp/kvekk-libby-20261116/qa.init.gradle :app:assembleDebug :app:assembleDebugAndroidTest
adb -s DISPOSABLE_SERIAL shell am instrument -w -r \
  -e class app.mybooks.ui.LibbyManagementScreenTest,app.mybooks.ui.LibbyDownloadRecoveryUiTest \
  app.mybooks.libbydesignqa.test/androidx.test.runner.AndroidJUnitRunner
```

Never run instrumentation on the user’s connected emulator. Verify a disposable target serial, package IDs, certificates and absence of unknown QA data before installing. This command assumes the validated isolated APKs have been installed explicitly; it does not authorize replacing an existing real app.

## Design review and limits

Initial fixture functional verdict: synthetic HTTP responses verified exact-scope borrow-to-download routing, mismatch rejection, hold without a download callback, signed-out setup disclosure, refresh recovery, and failed-download Continue/Open/Retry actions. These are callback and UI tests, not live lending or audio proof.

Initial fixture visual verdict: complete contextual fixtures were inspected in light, dark and OLED themes at normal text size. They render the real management/download content with native surrounding title/navigation chrome; they do not establish actual `MyAudiobooks` navigation. The single critique led to removal of a misleading empty-loan message during refresh failure, suppression of an empty secondary loans section in title context, and concise URL-aware download recovery. The adopted results were rechecked. Earlier captures affected by another app using `emulator-5554` were rejected; final evidence comes from the dedicated second emulator.

Initial fixture request-adherence verdict: retained native themes, recording scope, the existing-loan download fast path and assisted download recovery. No web streaming option remains. These initial fixtures did not exercise a live account or real audio. The later live check below established a narrower set of real results.

## Final follow-up source checks

Source `4ae2f89` includes automatic exact-loan browser delegation, a visible-reader readiness guard, cancellation-safe pending callbacks, the resume-refresh race fix and chapter entity decoding. It compiled with `:app:assembleDebug`; **99 focused JVM tests** passed, with zero failures or skips. Five semantic JavaScript checks passed against the embedded adapter scripts: three retained lifecycle checks and two task-local readiness checks. The delayed-sync/resume Android regression also passed once on separate disposable `emulator-5558`; it was never run on the user's signed-in emulator.

Final QA APK SHA-256: `04e73c7b6ca03bb160656b89a9ef1f350461e9a52902ebbe9fdc8cbbcc48df3d`. Package `app.mybooks.libbydesignqa`, version code 93, retained the same verified Android Debug certificate. The final live verification below subsequently passed first-attempt recovery and saved chapter decoding on this artifact. The earlier successful live artifact is distinguished in the chronology.

## Live user-assisted check and automatic recovery

The user connected Libby on the visible Pixel 6 emulator (`Pixel_6_API_34_B`, then `emulator-5556`) and authorized borrowing/downloading **Don't Trust Fish** by Neil Sharpson only. Actual Discover search and Book Details showed its Deichman audiobook offer. After the user's borrowing action, the real Libby management page listed that exact title under Your loans. No second borrow, hold or return was submitted by the agent.

From actual Book Details, **Borrow or download** took the existing-loan fast path and opened Android's folder picker. Selecting the existing Audiobooks folder and granting access reached Downloads. The native loan-authorization endpoint returned `403 missing_chip`, followed by `403 whoa` after identity refresh. The row displayed **Continue download**. All logged pairing/sync responses had `setCookiePresent=false`; a cookie-jar fix was not supported by that evidence.

The original recovery page had a separate browser session with no cards or loans. The initial login handoff was superseded by automatic browser-session delegation. On APK `eeb0d1d4fa167cf62211cd0f52d1c8c37ab550758a9ee25b461f5a4a61f540ed`, pressing the existing failed row's **Continue download** connected that browser session and opened the exact title's official player without manual sign-in or Listen. The first attempt failed before reader collection. One visible **Try again** then collected five parts, with exact edition/title checks and all five part probes verified. The browser closed into the same queue automatically, which reached **Ready to play · 7 MB on device**.

The saved managed M4B was 7,715,709 bytes and 946.128980 seconds, or 15:46, with a decodable MP3 audio stream. Full-file decode completed; the first 20 seconds measured mean -19.1 dB and peak -0.3 dB, and silence detection found brief transitions rather than a silent recording. Five chapters ended at 29.074, 496.691, 868.544, 879.828 and 946.126 seconds. Two embedded chapter titles contained the literal `&apos;` entity. This was a file metadata defect, not only a display problem.

Actual Kvekk Media3 playback reached PLAYING at 11,749 ms; the visible timeline advanced. Pausing near 28 seconds and dragging the native slider moved the paused position to 9,196 ms. Resuming advanced to 14,901 ms and into the next chapter before playback was paused again. These results establish native file playback/seek, not physical audibility. The emulator was launched with `-noaudio`, while Android's music stream was unmuted at 5/15 on its speaker route. Physical speaker output remained unverified.

## Source-only follow-up before reconnection

The latest source adds a single visible, viewport-intersecting trusted reader-frame readiness gate, bounded cancellation cleanup for async browser callbacks, decoded chapter entities, updated automatic-preparation copy and an initial-refresh/lifecycle race fix. The final local APK SHA-256 is `04e73c7b6ca03bb160656b89a9ef1f350461e9a52902ebbe9fdc8cbbcc48df3d`. It retains the isolated package/version and the established Android Debug certificate.

- Final `:app:assembleDebug` passed. Focused JVM checks passed **99 tests**, zero failures/skips, using the Libby and DownloadCoordinator filters above.
- JavaScript checks passed **5 tests**: three tracked lifecycle/cancellation tests in `app/src/test/js/libby-web-recovery-lifecycle.test.cjs` plus two retained readiness-script checks at `/tmp/kvekk-libby-native-audit/readiness.test.cjs`. They reject blank/unrelated/hidden/offscreen/ambiguous frames and wrong scope, and accept a single trusted visible reader for the exact loan.
- The lifecycle regression `resumedEntryWithDelayedSyncKeepsBorrowingOptions` passed on separate disposable `Pixel_6_API_34`, serial `emulator-5558`, before the final reader/chapter-only changes. No instrumentation ran on the user's emulator during the automatic recovery verification.
- At this source-only checkpoint, the final readiness/chapter fixes had not had a fresh live download. The later final live verification below supersedes that limitation; the earlier five-part download required one visible retry on the preceding APK.

## Verification interruption and emulator state loss

Earlier narrowly read-only diagnostic instrumentation runs interrupted the app while the user was operating it. ActivityManager recorded force-stops for `start instr` and `finished inst`; no corresponding Kvekk exception appeared. This closure came from verification tooling. Subsequent device work used normal UI only.

To address the muted emulator, the agent invoked a forced boot of the same AVD. The tool launched QEMU with `-force-snapshot-load -no-snapshot-save`, restoring its only `default_boot` snapshot from November 1. The visible QA installation, local account session and downloaded file disappeared from the emulator. No uninstall, clear-data or wipe-data command was issued, but the snapshot restore still lost the current visible state. This preservation failure was reported immediately; all emulator changes were then paused and cross-chat ownership coordination began.

Current userdata/encryption QCOW2 files and their backing files were preserved privately outside Git at `/tmp/kvekk-libby-recovery-20261116/`. That copy was made after the rollback and is not a verified pre-rollback backup. The successfully downloaded M4B remains locally retained at `/tmp/kvekk-libby-auto-20261116/dont-trust-fish.m4b`; it was not published. At that checkpoint, live reconnection and final recovery/chapter/audio-output checks were pending. The later final live verification below records their completion.

Evidence beside the earlier fixture directory includes `libby-login-ready.png`, `libby-web-login-ready.png`, and `live/{confirmed-loan,browser-empty-shelf}.png`. Additional real-result screenshots are retained under `/tmp/kvekk-libby-auto-20261116/` as `automatic-player-open-preparation-failed.png`, `download-ready.png` and `native-player-progress.png`. No credentials or card identifiers are included in these screenshots. Build/test logs and decoded audio measurements are retained in that task scratch directory.

After cross-chat device ownership was coordinated, this final QA APK was installed on the owned Pixel 6 and opened through actual Profile → Sources → Libby. It is left installed at the empty setup-code connection screen for the user to reconnect. No prior audio was imported to substitute for the pending live check. `libby-reconnect-ready.png` records this handoff beside the other local evidence.

## Final live verification after reconnection

The user reconnected the native Libby account on `Pixel_6_API_34_B`, serial `emulator-5556`. The existing **Don't Trust Fish** loan remained available, so no second borrow or hold was submitted. The agent used actual Discover search → Book Details → the Libby **Borrow or download** action, selected the existing Audiobooks folder through Android's normal picker, and granted access.

The native authorization path still failed. One **Continue download** tap at 22:56:06 UTC+1 then automatically connected the separate official browser session, opened the exact loan's player, verified the reader, collected five parts and resumed the existing queue. There was no manual browser sign-in, Listen, navigation or Try again. The queue reached **Ready to play · 7 MB on device** on this first attempt. The phase log records edition/title match and five verified parts.

The freshly downloaded M4B was 7,715,689 bytes and 946.128980 seconds, or 15:46. Its SHA-256 is `5135fc2e350670c17cc187eed0fd64d5da4a41561ed3be66aa0d76891b342d25`. The five embedded chapter titles were **Don't Trust Fish**, **Don’t Trust Fish Amended**, **Don't Trust Fish Verbatim**, **Dedication**, and **Credits**. Apostrophes were decoded in the actual saved metadata, with no literal `&apos;` remaining. Chapter boundaries matched the earlier five-part output.

The native player was observed playing with its timeline at 0:13. The user then explicitly confirmed, “book plays and has audio.” This establishes audible output through the emulator, beyond the prior file waveform and Media3 position evidence. Android's music stream was unmuted on the speaker at 5/15, and the emulator no longer had a no-audio boot flag. The earlier native slider seek remains the seek evidence; it was not repeated while the user was operating the final player.

The agent stopped device interaction once the user took control. The installed app, connected account, loan, library and managed audio were retained. No final reset, restart, instrumentation, reborrow, return or deletion occurred. The earlier snapshot rollback remains part of the record; reconnection and this fresh download resolved the pending live verification rather than restoring an old audio file.

Final verdicts: functional recovery passed on the first attempt; actual Book Details, Downloads and native player were inspected in context; the final saved chapter metadata is corrected and the user confirmed audible playback. Streaming remains excluded. This verifies this audiobook/account/emulator combination, not every provider loan or physical-device/background scenario. Native passport authorization still depends on the automatic browser fallback.

Final evidence is retained at `~/.codex/visualizations/2026/11/16/01a1e604-69e4-7a31-8907-39d3fd2ae343/libby-offline/final-live/`: `download-ready.png`, `native-player-paused.png`, `book-details.png`, `download-recovery.png`, `audio-probe.json`, `recovery-phases.log` and `manifest.json`. The contextual Book Details image is a smaller live interaction capture; the ready/player captures are full resolution. Audio remains private in `/tmp/kvekk-libby-final-live-20261116/` and was not added to Git or published.

## Default automatic preparation follow-up

Source `f5a0fe3` makes the official browser preparation the default Libby download path. New/restored/expired jobs enter `WAITING_LIBBY` without native passport authorization; prepared audio requires the exact job and an unexpired exact loan. Publish/library retries keep their staged work. The actual browser Activity shows the title, spinner, progress status, reassurance and accessible Cancel action, while browser touch/accessibility is blocked except for the explicit sign-in state.

The first live Book Details **Download** immediately opened this overlay with no failed-first row or Continue tap. Its official reader startup remained on the library route and reached the 180-second timeout. Sanitized read-only inspection found the exact loan, matching library, one matching bifocal fulfillment and reachable network, but no reader frame. The helper now waits for router readiness, opens the official exact-loan route directly and permits one bounded startup reassertion. It does not alter focus as a workaround.

The final APK SHA-256 is `325fa8f5d12a3d9e3bfc4fb431477871c351e5f5fe2c2d5d8fbee55e1e9cce08`. Build passed; **122 focused JVM tests**, **6 tracked JavaScript lifecycle/routing checks**, and **2 task-local reader checks** passed. Four isolated Android renderer/recovery tests passed on disposable 5558 before the final helper-only fix. They prove touch locking, sign-in unlocking, cancellation and WAITING-row behavior using a synthetic local page; they do not duplicate the Activity's final visual. The actual live Activity overlay was separately inspected and accepted, with readable hierarchy and no clipping; minor status alignment was deferred.

On owned 5556, a same-certificate update retained the account, loan, book and history. The authorized fresh test deleted only its managed audio through **Delete download**; no library record or original was deleted. Following the startup fix, one normal waiting-row **Continue download** at 23:19:51 opened the exact reader automatically, verified five parts and returned to **Ready to play** by 23:20:15. No web Listen/navigation, manual sign-in or further retry was required in this final attempt. The initial default Book Details launch and final waiting-row completion are distinct observations; a second fresh Book Details run was not repeated. Native passport was bypassed by this default path.

The newly saved file is 7,715,689 bytes, 946.128980 seconds (15:46), with five correctly decoded chapter labels. Native playback visibly progressed 0:00 to 0:25, then was paused. The user's earlier explicit audible confirmation applies to this same recording/emulator; a new physical speaker claim was not inferred from position. The app remains installed with the connected loan and new managed audio intact. No instrumentation, boot, reset or account mutation ran on 5556 in this follow-up.

Evidence: `~/.codex/visualizations/2026/11/16/01a1e604-69e4-7a31-8907-39d3fd2ae343/libby-offline/default-auto/` contains actual overlay, earlier timeout, final READY/player captures, honest synthetic renderer captures, sanitized diagnostics, chapter probe and artifact manifest. The private audio remains outside Git under `/tmp/kvekk-libby-default-auto-20261116/`.

After rebasing onto merged Libro.fm main `ea73e04`, source `4e4ec04` and evidence commit `306900d` compiled successfully; all 123 focused JVM tests passed again. The rebased APK SHA-256 is `043261dd89de2afa0a6caeeaf947e67b6680f68b8526e0b1dcfeac51c6517f5a`. Only the iOS backlog insertion conflicted; both provider entries were retained. Main’s preview host, book menu, source callbacks and Downloads migrations remain intact. This rebased artifact was not installed: live evidence remains tied to the tested pre-rebase APK above, with the same Libby helper/UI logic.
