# Listening timeline verification — v0.11.1

Tested on 21 October 2026. Source is the commit tagged `v0.11.1`, versionCode 25; builds used its application/test source tree before the documentation/commit step. Current behavior lives in [library care](library-care.md); design intent lives in [listener redesign](listener-redesign.md).

## Change

History now presents a newest-first connected timeline with a Latest marker, action icons, timestamps, before/after seek locations, and explicit Return to buttons. Playback captures the pre-action file and position; a return keeps playing/paused state and rejects another book's stale event. Existing serialized entries remain readable and visibly offer their recorded position. File transitions/completion return one second before the file boundary. Decoder adjustments do not create duplicate seek events. Optional chapter enrichment updates both locations without recreating removed history.

## Checks and evidence

- All 671 JVM tests passed, including four new serialization/return-position tests for legacy, cross-file, mixed-history and zero-position cases.
- All 11 targeted emulator tests passed in `ListenerRedesignTest` and `ListeningHistoryLifecycleTest`. The additional walnut/legacy test passed separately, for 12 device checks total.
- The real Media3 fixture seeks from file 1 at 1 second to file 2 at 2.5 seconds, presses the visible return button, and verifies file 1/1 second while paused. It also checks return while playing, stale-book rejection and returning inside the previous file after natural auto-advance.
- Completion, dynamic rewind and explicit-seek suppression, history-removal races, OLED fresh-install UI, detail/source flows and series library actions remain covered by the targeted suite.
- A long chapter title in walnut theme was visually inspected; a legacy row explicitly labels Recorded position and returns to its saved point. The black timeline screenshot shows Latest, Before/After and working Return to controls.
- All 24 release-tool Python tests passed. `scripts/build_release.py` passed JVM tests and release lint, and verified signed universal/arm64 APK package, version, architecture and established certificate.
- QA used only `app.mybooks.redesignqa` and its test package on `MyAudiobooks_API36` / `emulator-5554` (API 36 arm64). Both task packages were removed afterward. The real `app.mybooks` installation was neither installed over nor cleared, and remains installed. Scoped Argent services were stopped.

Task-local evidence is under `/tmp/myaudiobooks-timeline-20261021/`: `device-tests.log`, `legacy-device.log`, `timeline-black.png`, `timeline-walnut.png`, `release-build.log`, `python-tests.log` and the Sonnet read-only review. Temporary evidence is not a permanent artifact.

Local signed artifact SHA-256:

```text
39496b88e94a8fd246bb2407a9fcc99a41ba2b5c79d6a06295a6c4321a9800cb  MyAudiobooks-v0.11.1.apk
f0a120db2115c920fbffd9e7befe2d1263bb90bcf8c55c4c931014d8a35cf6a4  MyAudiobooks-v0.11.1-arm64-v8a.apk
```

CI-produced APKs may have different bytes; verify published assets against their own `SHA256SUMS` and the established certificate. [Release](https://github.com/nixolas1/myaudiobooks/releases/tag/v0.11.1).

## Limits

Old log entries cannot recover a pre-action position that was never saved. This run used local audio fixtures and an emulator, not paid-provider accounts or the user's physical phone. No new physical-device or in-place old-version APK upgrade claim is made; legacy serialized journals and the existing-library UI were tested explicitly. History remains local and is not included in portable backups.
