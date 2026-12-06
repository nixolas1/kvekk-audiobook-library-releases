# Profile playback-only finished count, 2026-11-14

Source tested: implementation commit `9912432` on base `e451891ac35610509062e9dfe02118f1b192204d`, branch `codex/profile-listened-finished`. No version change or release.

Profile totals now include only `kind=playback` completion records, deduplicated by work within the selected period. Existing and future manual marks remain stored and retain their undo behavior. Listening duration and library finished flags are unchanged. The existing AudioService automatic-completion path requires confirmed output; this change adds no duration threshold or progress inference.

## Functional result

- `ListeningActivityTest`: 6 tests passed, no skips/failures. Covers 47 manual marks across all periods, duplicate/mixed completions and period isolation, plus existing confirmed-output clock and calendar-boundary checks.
- `ListeningActivityUiTest`: 2 tests passed on `emulator-5558`. The repository fixture persists 47 manual marks and verifies zero finished, then adds one synthetic automatic completion and verifies one finished. Undoing manual marks preserves that count, 90 seconds of seeded duration and the book's finished flag. Existing-library empty activity remains zero; History and About activity work through real Profile navigation.
- Build succeeded with JDK 17 using `:app:testDebugUnitTest --tests app.mybooks.data.ListeningActivityTest :app:assembleDebug :app:assembleDebugAndroidTest` and the inspected isolated QA init override. Explicit runner used `app.mybooks.redesignqa.test/androidx.test.runner.AndroidJUnitRunner`.
- Installed QA and built APK package/signature verified before `adb install -r`. Both use certificate SHA-256 `54b177f07f8418ba0b4134f0e02aafb19d8732ba4a40ae53bee102def7d6fbf4`. Real app packages/data were untouched; QA remains installed.

## Visual result

Inspected complete native Profile screens at normal font scale 1.0: populated walnut, expanded About activity walnut and empty parchment. Text, counts, action spacing and navigation are readable with no clipping in the affected area. The adopted recommendation was to replace the disclosure's misleading marked-read claim with explicit playback-only counting. Established layout and styling are preserved; no further layout change is needed.

Screenshots, source/artifact manifest and logs are under `/tmp/kvekk-profile-finished-20261114/`: `listening-profile-sample-walnut.png`, `listening-profile-about-sample-walnut.png` and `listening-profile-empty-parchment.png`. Captures use DesignCapture with sample-data labels. APK SHA-256 is recorded in `manifest.json`.

## Request adherence and limits

The count excludes manual-only records immediately without deleting the ledger or altering read status. Seeded intervals and automatic completion establish repository/presentation behavior, not newly measured audio playback. Actual audio, physical hardware and iOS were not exercised in this batch. No merge, deployment or public release performed.
