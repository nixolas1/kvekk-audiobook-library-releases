# 5 November Android listener polish

Source: uncommitted on `2e77d62`; this report is a working verification record, not a release receipt. No deployment is authorized before the actual screenshots are shown. Android only; no native iOS changes.

## Artifact and environment

The integrated isolated QA app/test build passed in 2m34s. Seventeen focused Sleep JVM checks passed (11 fade/turn, four pause-reason, two mode). QA app SHA-256 `79d71e576de0d10798fd00a7139464a75ddfef589e36cbdc482a032906230f17`; test APK `2b483e25caf78fcf611f84fa61792b6931793b0a38b57dae13e89a7185aa4a9c`. Both APKs have the same local debug signer, `ca89828aa73c79c13e35a7f5cfed3d420bf24d7adbb8f86222509e551b19b61d`, and isolated `app.mybooks.redesignqa` / `.test` IDs. Version2026.11.03/code80 was retained.

No device was initially connected. Verification uses a new task-owned Android28 x86_64 software emulator, `kvekk_verify_20261105`, serial `emulator-5556`; KVM and physical Android hardware are unavailable. Existing AVD data and the real app installations were not modified. Normal text1.0 only. Detailed logs, tested patch, source hash manifest, original screenshots and PCM are under `/tmp/kvekk-2026-11-05/`.

The first UI run was rejected: a System UI ANR overlaid its images and caused Back-injection permission failures. Those frames do not establish product visual behavior. The task emulator was recovered at its native1080×1920/420dpi resolution before a bounded warm retry.

## Chapter names: identified gap, no implementation

The Android-profile M4B licence request asks for the chapter tree, but `AudibleLicense` currently parses runtime only; the transfer model therefore lacks those chapter names. Conversion preserves embedded chapters, including generic titles. The enhanced path retains API leaf titles. A future fix should carry the exact recording's chapter titles and align their timestamps before displaying or embedding them. Missing metadata may need a manual title/intro override. Chapter duration alone does not identify an introduction; no heuristic or chapter editor was implemented in this batch.

## Runtime evidence

The warm run passed all three `ListenerPolishCaptureTest` cases: populated author and series windows and EQ/help interactions. These are explicit offline component fixtures rendered in native full-screen sheet windows, not parent app navigation. Main inspected the author, EQ and Pitch help captures and accepted the scoped spacing, adjacent question icons and readable disclosure. On-device list/options and connection-prompt images use actual app navigation; upload is visible and opens the connection prompt. The finished-book case initially reached those states then failed on a test selector matching both the row and a dialog title. Its fix explicitly closes the options dialog and selects the clickable book row; production was unchanged. The revised test-only APK is `136350807b9d7d171048c6dab746f218cae4cb25468e6ce396f4ac6d4eafab72`.

The locked sensor case passed in20.22s. A real loaded220Hz Media3 fixture was playing before the screen was switched off; external emulator acceleration samples were delivered through SensorManager to `onSensorChanged`, first during the remaining20second window and then after expiry. Both stages reset the timer/resumed actual playback while `PowerManager.isInteractive` remained false. An independent power dump reported Asleep. Reflection is used only to advance the timer deadline; the test never invokes the private motion callback. This is screen-off emulation, not a credential-lock or physical-device suspend test.

Separate gRPC mixed-output capture yielded14.128s of44.1kHz stereo PCM with two440Hz cue bursts over the220Hz book, at6.5–6.7s and9.2–9.3s. Peak cue/book band-energy ratios were6.18 and3.71. This establishes actual emulator output beyond callbacks/volume changes. It did not reproduce the user's inaudible physical cue. This passing loaded-cue reproduction did not identify a production defect by itself; the separate startup failure below led to a bounded pending-load fix. physical device, Bluetooth routing, acoustic output, modern vendor suspend behavior and credential-lock behavior remain unverified.

Inspected originals are under `/tmp/kvekk-2026-11-05/warm-captures/design-captures/`: `listener-polish-dark-author-sheet.png`, `listener-polish-dark-series-sheet.png`, `listener-polish-dark-equalizer.png`, `listener-polish-dark-pitch-help.png`, `listener-polish-dark-loudness-help.png`, `listener-polish-dark-output-memory-help.png`, `book-actions-on-device-list.png`, `book-actions-on-device-options.png` and `book-actions-upload-connect.png`. Matching JSON files label theme, fixture, scope and normal text. PCM, stage log, results and analysis are `locked-sensor.wav`, `locked-logcat.log`, `locked-instrumentation.log` and `locked-audio-analysis.json` in the evidence root.


## Final UI verdict

- Functional: all three listener-polish cases passed in the warm run; the corrected finished-book journey passed in56.533s. Upload opens the Audiobookshelf connection prompt. The delete confirmation's Keep files action preserves fixture bytes, finished state and tracks. No live Audiobookshelf server upload was exercised.
- Visual: main inspected the populated author window, EQ/Pitch disclosure, on-device options, finished detail top and its scrolled local-action section. Spacing/separators, adjacent help icons and action hierarchy were accepted without product corrections. Author/series/EQ are component windows; on-device and finished detail are actual app navigation. The local-action image is explicitly scrolled.
- Request adherence: preserves existing theme, cover and centered metadata. Ratings are above Listen again; delete/upload are together before Sources; on-device upload is visible in options. No chapter-name implementation is claimed. The separate snooze pending-load change and its verification are recorded below.

Finished originals: `book-actions-finished-detail-top.png`, `book-actions-finished-detail-local.png` and `book-actions-delete-confirmation.png` in the same warm-captures directory. No publication, signed release build or production deployment was performed.

## Immediate/manual cue failure — reproduced before fix

The existing manual/off/cancel boundary case failed twice at its first immediate snooze. On the diagnostic retry, final internal state was `dingReady=true, pendingDingUntil=0, dingUntil=0`, with book volume1.0 instead of0.12. Separate mixed PCM contained4.868s of actual book output and no440Hz cue windows. This establishes a missing startup cue on the software emulator, beyond a volume-poll failure; it does not establish the precise load latency or the cause of the user's physical locked-screen symptom. The one-second pending-load deadline is a plausible path and requires a targeted fix/recheck. Later off/cancel assertions were not reached in these failed runs. Diagnostic test APK SHA-256 `a694441dd7fc1d1cb0a96c4e734808298cdb274648ec73b4fc54176789aea997`; production app remained unchanged during that diagnostic run. Logs: `sleep-boundaries.log`, `sleep-boundaries-diagnostic.log`; output: `manual-boundary.wav`. Two identical failures ended retries rather than weakening the test.


## Pending-load correction and final gate

A confirmation requested before SoundPool finishes loading is now retained for up to5seconds, consumed at most once and checked against the current sound preference. Start/cancel/detach invalidate it. Already-ready playback and the350ms book duck are unchanged. Six deterministic JVM tests cover delayed readiness after2seconds, once-only use, expiration, lifecycle cancellation, replaced requests, disabled sound and clock boundaries; together with the17Sleep tests, **23JVM checks passed**. Final integrated app/test build passed in16s.

Final QA app SHA-256 `4422a67aa25f05788e10c46385b6bf3bfa193ffba7ce9da0df735f488b7697f0`; test APK `a62e8b6262b6b8360e3023fc19b0f272fe4bc52cdc7dbc706743d4ff92bc8b80`. IDs, unchanged80/version2026.11.03 and debug signer were verified before isolated in-place updates. UI sources are identical to the accepted screenshot artifact above; the final APK differs in the pending-load playback change. Existing screenshots were retained with their original artifact identity.

The full immediate/manual/motion/preference-off/cancel boundary test **passed in6.438s** on the final APK. Only its initial waiting bound was changed from3 to6seconds to cover the supported5second pending policy plus scheduling margin; cue, volume and restoration assertions remain. Actual final PCM3.933s contains three440Hz cue bursts, matching the three enabled snoozes; the initial startup burst is at0.1–0.3s, motion at1.5–1.7s and re-enabled snooze at1.9–2.0s. The original missing-cue capture remains preserved. Evidence: `sleep-boundaries-final.log`, `manual-final.wav`, `manual-final.analysis.json`.

Final locked sensor/output recheck **passed in21.159s** on this final APK: actual SensorManager samples triggered both playing and expired snoozes while the screen stayed off. Final mixed PCM15.379s contains two440Hz cues at7.8–8.0s and10.4–10.6s; peak cue/book energy ratios2.20 and1.35. Evidence: `locked-instrumentation.log`, `locked-logcat.log`, `locked-sensor.wav` and `locked-sensor.analysis.json`; earlier loaded-cue evidence is preserved in `locked-before/`. Across the batch, four distinct UI cases and two final audio cases passed, plus23focused JVM cases. Whole-tree whitespace check passed. No broad lint/release gate was run for this unreleased QA batch. This correction addresses a reproduced startup cue loss; it does not establish the cause of the user's physical locked-screen silence.

Only task-owned QA packages and disposable emulator were cleaned after retaining evidence; existing AVD data, real app installs, books, accounts and grants were preserved.

Four key originals and provenance manifest are copied without image editing to `dist/listener-polish-review/` for handoff (author, EQ, scrolled finished-local actions and on-device options). The manifest preserves the exact UI artifact and test identity separately from the final playback APK.
