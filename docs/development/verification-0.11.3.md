# Compact listening history verification — v0.11.3

Tested on 21 October 2026. Source is the commit tagged `v0.11.3`, versionCode 27. Application/test sources were frozen for the final builds; this evidence record was added afterward. Current behavior lives in [library care](library-care.md); design lives in [listener redesign](listener-redesign.md).

## Verified

- All 706 JVM tests passed. New tests cover compact chapter labels, signed movement across known/unknown file lengths, local date grouping, legacy entries, command validation and matching actual seek destinations.
- All 23 targeted Android tests passed: 22 together in `ListenerRedesignTest`, `CompactHistoryTest`, `ListeningHistoryLifecycleTest`, `ChapterPlaybackTest` and `ChapterControlsIntegrationTest`; `StartupHistoryControlsTest` passed separately in a fresh instrumentation process to exercise cold startup without a leftover media session.
- Actual Media3 fixtures verify distinct skip/chapter/restore events and their pre-action positions, unchanged play/pause state, cross-file returns, stale-book rejection, no-op skips at both file endpoints, natural embedded chapter boundaries and replacing a book in an existing service.
- The cold-start check restores a saved book idle and paused, then skips, selects a chapter, restores history and scrubs without starting playback. Explicit changes persist; startup itself does not change the journal.
- The compact timeline was visually inspected in walnut theme with long numbered chapter titles. Content-sized buttons, inline clock times, signed seek amounts and conditional chapter changes are visible. The return test also passed with Android system font scale set to 1.5; the screenshot shows wrapping without clipping. Font scale was restored to 1.0 afterward. Existing black-theme, empty-library and legacy-journal checks passed.
- All 24 Python release-tool tests passed. `scripts/build_release.py` passed JVM tests and release lint and verified signed universal/arm64 APKs, package/version, architectures and the established certificate.
- QA used only `app.mybooks.redesignqa` and its test package on API 36 arm64 `MyAudiobooks_API36` / `emulator-5554`. Both QA packages were removed afterward. The real `app.mybooks` installation remains installed and was not modified.

Review caught and corrected idle-loaded command rejection and zero-movement endpoint entries. Device checks exposed chapter metadata depending on an earlier Started event; selected-book metadata now loads independently with cancellation and stale-result guards. Two existing assertions were adjusted for non-unique contextual labels and asynchronous command completion.

Task-local evidence is in `/tmp/myaudiobooks-compact-history/`: build/release logs, `device-tests-verified.log`, `startup-verified.log`, `large-font-test.log`, screenshots, Python results and the Sonnet formatter-test brief/report. Temporary evidence may be removed later.

## Limits

Playback and visual verification used deterministic local fixtures on the emulator. Physical headset controls, phone installation and paid-provider downloads were not tested in this run. Old history entries without pre-action snapshots continue to offer their recorded position rather than inventing one. Cross-file seek amounts remain omitted when a crossed file length is unknown.

[Release](https://github.com/nixolas1/myaudiobooks/releases/tag/v0.11.3). Hosted binaries must be checked against their published checksums and the established certificate; CI and local APKs may differ byte-for-byte.
