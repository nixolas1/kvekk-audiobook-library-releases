# v0.12.15 — Discover series read selection

Source: feature based on `3e5740d`, included in the containing Android release commit. Android version 0.12.15 (46), package `app.mybooks`. [Artifact identity](verification-assets/0.12.15/artifacts.json) records the tested QA APK and final signed artifacts. No iOS product source or shared-core contract changed.

## Listener behavior

Discover → Next in your series → ellipsis now offers **Mark books read…** and **Not interested**. The sheet begins with known same-series/author works selected, accepts additional catalog results without resetting unchecked rows, and lets the listener leave unfinished volumes unchecked. Cancel writes nothing. Save atomically marks only checked existing books finished or adds checked metadata-only books; original audio, playback position and saved recording facts remain intact. Unchecked already-finished books stay finished. Newly discovered volumes remain available to next-unread recommendations after dismissal. Lookup incompleteness/failure is disclosed; saving waits for the initial lookup to settle.

## Actual checks

- Focused isolated Gradle compile/JVM gate: `:app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest --tests app.mybooks.data.SeriesReadSelectionTest`, using the task QA init override — passed, **4 focused JVM tests**.
- `SeriesReadJourneyTest` on `MyAudiobooks_API36` / `emulator-5554`, API 36, font scale **1.0** — **2 tests passed**, light and dark. Actual UI covered ellipsis menu, every row selected, unrelated-series exclusion from picker rows, latest-volume uncheck, Cancel/no write, reopening with all selected, Save, next unread and a fresh repository's persisted records. Assertions preserved the original track, position and narrator. The first attempt used an unscoped unrelated-title assertion that matched the dimmed background; restricting it to toggleable picker rows corrected the test.
- `python3 scripts/build_release.py` — exit 0; **822 JVM tests (820 passed, 2 skipped), 0 failures, 0 errors**, release lint passed, universal/arm64 APKs signed and verified for version 0.12.15 (46), expected release certificate and native architectures.

Actual normal-text [captures](verification-assets/0.12.15/) include light menu/all-selected/latest unchecked/next unread and dark long-title unchecked. Independent fresh-eye review and coordinator inspection passed: checkbox state, title wrapping, action placement, density and contrast are clear. No correction remained. The background's top overlap is specific to the isolated fixture rendering the screen without the production scaffold; it is not a product-layout finding.

An optional additional live Argent review attempt collided with Android UiAutomation screenshot ownership in the repeated instrumentation fixture and aborted that repeat. No gestures were sent; it does not supersede the two successful screenshot-backed journeys. No playback or live-provider capability is inferred from these checks.

## Data protection and native follow-up

Before QA installation, verified IDs `app.mybooks.redesignqa` / `.test` and debug signing SHA-256 `54b177f07f8418ba0b4134f0e02aafb19d8732ba4a40ae53bee102def7d6fbf4`. The existing real `app.mybooks` certificate was inspected read-only: `0f627b0eaef4877011b1541d58cd0090e150ae9219bf0d83240b405f62038407`. Only task-created isolated packages were installed and then removed; real books/accounts/folder grants remained untouched. Only this session's Android Argent services were stopped. Verbose logs and QA override are under `/tmp/mybooks-android-series-read/`.

The [iOS parity backlog](ios-parity-backlog.md#ios-batch-20261024-series-read--android-discover-series-completion) records this Android delta. Prior native implementation `3e5740d` is reference evidence, not verification of this new Android behavior. No native retest or iPhone deployment was performed for this Android-only batch.

## Delivery

Release tag `v0.12.15` identifies the containing source commit. The established tag/CI workflow performs publication after the authorized push. A successful tag push means **deployment handed off; hosted result not checked**; no CI monitoring or hosted-APK claim is part of this task.
