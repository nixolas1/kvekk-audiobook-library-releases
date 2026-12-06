# Discovery and downloads verification — 2026-10-17

Tested working tree based on `cac62a1ae05fa53dd2f23078b3faaeab06f17d18`, including uncommitted discovery, scrolling, Audible progress and download-deletion changes. This is development verification, not a published release.

Device: `emulator-5554`, MyAudiobooks_API36, Android 16/API 36 arm64. Only isolated `app.mybooks.discoveryqa` and `.test` were installed. Final tested QA APK SHA-256: `13cbf61d67e1dd6ee36f988e06feb556ea1d97cd2e76dd6270e2590e8d42d7cc`.

## Results

- Build, 559 JVM tests and lint passed. The final UI-only additions were rebuilt and linted; all 20 Downloads/discovery UI and deletion tests passed on the final QA APK.
- Native Audible fixture tests passed: both processing passes emitted measured progress and duration, converted audio played through Media3, wrong keys were rejected, and cancellation/malformed-input checks passed. The fixture is six seconds of synthetic AAXC, not a 1 GB account download. Classic AAX dispatch is covered by a mocked converter.
- Real managed-file deletion preserved the imported original, saved book and listening history. UI checks cover confirmation, keeping the download, imported-only entries, active-job Cancel, and deletion after completed queue history has been trimmed. Manual inspection confirmed older downloads and the confirmation dialog in the running app.
- Discovery persistence/migration tests and AppSmokeTest passed in the initial batch; its single series-navigation failure was fixed and the complete discovery UI suite subsequently passed. The fix captures immutable catalog inputs before off-thread page preparation, avoiding an empty page when cache results clear and restore within a frame.
- Long-catalog scrolling, incoming-result anchoring, source-switch cancellation and library-status updates passed. The combined discovery/regression/journey run reported 17 cases with one empty-library assumption skip because QA fixture books were present; the other 16 passed. Fresh installation was subsequently inspected manually after reinstalling only the QA package.
- Final discovery UI checks include upcoming audio before next-in-series, older missing series entries, numbered order/extras, hide/undo, metadata-only details and Find audio sources navigation. Light/dark fixture screenshots were visually reviewed.

Logs, QA APKs and screenshots are in `/tmp/myaudiobooks-download-delete` and `/tmp/myaudiobooks-discovery-build`; earlier progress evidence is in `/tmp/myaudiobooks-progress`. The normal `app.mybooks` debug APK was rebuilt after QA verification, but not installed over the user's app. QA packages and scoped Argent services were removed; the real installation and its data were preserved.

## Limits

No paid model inference, authenticated Hardcover lookup, new live Audible account download or large-book processing-speed benchmark was performed. Progress estimates describe the current pass, not total download-to-play time. Discovery catalog completeness and language handling remain bounded as described in [Personal discovery](personal-discovery.md). The Sonnet CLI handled bounded adapter/test tasks; the coordinator reviewed changes and owned all builds and device checks.
