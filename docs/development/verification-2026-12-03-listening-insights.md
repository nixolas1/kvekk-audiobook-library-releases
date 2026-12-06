# Listening history insights verification

Android production changes are `90f29ec` through `e273143`. Verification uses the native app on `emulator-5554`, Pixel 6 API 34, at normal font scale 1.0. All seeded records and instrumentation use the isolated `app.mybooks.redesignqa` package. The real Kvekk app, accounts and books were preserved.

The focused JVM run passed all 17 tests in `ListeningInsightsTest` and `ListeningActivityTest`. Coverage includes selected-period totals, retained first-listen spans, midnight sessions, legacy identity recovery, unknown starts, manual read exclusions, rereads and histories larger than 100 rows. The build command was:

```sh
./gradlew -I build/history-insights/qa.init.gradle :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest --tests app.mybooks.data.ListeningInsightsTest --tests app.mybooks.data.ListeningActivityTest --console=plain
```

The initial six native cases passed in `ListeningInsightsUiTest`, `ListeningActivityUiTest` and `ProfileListenerRefinementsTest`. The new fixture navigates through the actual Profile into History. It seeds 5-second confirmed-interval records for a finished book across three sessions over 14 calendar days and an ongoing book. The week shows 95 minutes, the 30-day period shows 115 minutes, and the finished-book span includes its earlier session outside the selected week. Per-book events navigation reaches the separate player journal and disables returning to events for an inactive book. An existing finished library flag alone creates no measured completion.

Migration verification replays the exact four production `onUpgrade` statements against an old-schema SQLite fixture. Its automatic completion and retained removed-book session survive unchanged; the new columns have the expected nullable/default values. Kotlin legacy identity/title recovery is tested separately in `ListeningInsightsTest`. This check does not simulate Android process interruption during migration.

The temporary QA manifest assigns unique provider authorities because an unrelated installed QA package owns the repository's hardcoded fixture authorities. It does not change tracked Android manifests. Both app and test APKs use the Android Debug signer, SHA-256 `54b177f07f8418ba0b4134f0e02aafb19d8732ba4a40ae53bee102def7d6fbf4`.

Initial rendered review found that the full-finish duration could be confused with selected-period book activity, and that empty graphs consumed space without information. The final bounded correction adds a finish-span qualifier and collapses empty graphs into one message. The final `e273143` APK passed all six affected native cases. Four legacy cases passed the full final run; its empty-state case initially had an ambiguous test selector because both Profile and the modal expose the same message. After narrowing the selector, both insights cases passed again with the unchanged production APK. Logs preserve the failed selector run and successful rerun.

Functional verdict: selected-period totals, retained finish spans, period switching, inactive-book event navigation, empty measured history and updater geometry passed. Visual verdict: complete native populated walnut, 30-day walnut, ongoing-book activity, player events and empty parchment screens were inspected. The final wording separates finish totals from period activity, and the empty sheet stays compact. Request adherence verdict: the sheet uses real ledger records, preserves the existing Profile flow and player journal, and changes no playback or real-library data. No remaining visual correction was identified in the final bounded recheck.

Evidence, build/test logs, APK hashes, fixture metadata and the rerunnable exact-SQL migration proof are saved under the ignored `build/history-insights/` directory. Final screenshots are also preserved at `~/project/kvekk-audiobooks/build/history-insights/` for inline review. Synthetic interval records prove aggregation, persistence and UI behavior; this batch does not claim new audio-output, physical-device, Bluetooth or iOS verification.
