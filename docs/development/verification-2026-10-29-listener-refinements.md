# 29 October 2026 listener refinements verification

Initial isolated-QA source tested: uncommitted tree on `99c966a649f37e2486dc9eaed8df5c337dc7e822`, including the pre-existing playback-readiness changes. That initial QA stage retained the then-existing Gradle version and performed no commit/tag/publication or real-user-package installation. The subsequent authorized signed-release stage is recorded separately below.

## Artifact and environment

- Built using a task-local Gradle init script overriding app ID to `app.mybooks.redesignqa` and test ID to `app.mybooks.redesignqa.test`; no checked-in build configuration changes for QA.
- QA app APK SHA-256 `4cf69ff86b84bd96f736d49df7f5cfa937bcfb0e8c9344d8dfb8836cef889db6`; final test APK `bbd1766887dc0ff16d02bc8578468b5963c51b02fabab83dfed8d31a52b42eb8` (after test-only screenshot fixes).
- Android 36 ARM64 `MyAudiobooks_API36`, serial `emulator-5554`, normal font scale 1.0. Started existing AVD without wiping it. Fresh QA package installed. The existing release-signed `app.mybooks` and its data remained installed untouched.
- Build identity, source-content manifest, verbose logs and screenshots stored outside Git at `/tmp/myaudiobooks-20261029-refinements/`.

## Checks

- `:app:testDebugUnitTest` restricted to SoundControlsTest, SoundDspTest, SoundAudioProcessorTest, AudioReadinessTest, SeriesReadSelectionTest, PersonalDiscoveryTest and DiscoveryDismissalTest: **73 passed**. Covers speaker-only bypass, unknown/external routes, global persistence/reset/restore, five bounded boost levels, silence, ramp to exact Off bypass, existing EQ response/PCM behavior, finished-work filtering and preselected-series merging.
- `:app:assembleDebug :app:assembleDebugAndroidTest`: **passed** on final icon-inclusive tree. Initial compile caught unavailable CastDisabled icon; replaced with existing Cast glyph plus an explicit diagonal slash and rebuilt successfully.
- Explicit QA instrumentation: **17 selected tests passed**, across the initial run (16 pass, one screenshot-helper failure) and corrected `DiscoveryReadUiTest` rerun (2 pass). Classes: DiscoverHeaderTest, DiscoveryReadUiTest, SeriesReadJourneyTest, DiscoveryBookRowUiTest, SoundControlsUiTest, CastControlTest, SoundControlsDeviceTest and SoundPlaybackIntegrationTest. The failed helper assumed one Compose root while a popup creates a second root; whole-screen capture fixed it without changing product code or expectations.
- Actual Media3 fixture `SoundPlaybackIntegrationTest#soundChangesKeepPlaybackAndComposeSleepPitch` rerun with `-e mediaCaptureHoldMs 15000`: **passed**. Actual advancing playback, loudness selection/EQ/pitch changes, sleep composition and reset continued without error. Notification posting permission was granted only to QA; actual posted transport notification resolves its small icon to `app.mybooks.redesignqa:drawable/ic_notification_books`, with a media-session extra. Waiting for the active session allowed the Android media card to render and be captured.
- `git diff --check`: passed. No full lint, full JVM suite, real-user-package upgrade, physical phone or receiver checks performed.

## Audio behavior and limits

EQ begins with Bass and Treble; More bands expands the other three saved bands. Loudness is Off by default with five speaker levels. It uses a smooth bounded saturation curve with 2–10 dB small-signal makeup gain, ramped over approximately 20 ms; loud peaks receive less gain. The Off path remains bit-exact with neutral settings. Gain has no envelope follower, so it cannot pump during pauses, but louder settings intentionally alter the waveform. Pitch and balance remain independent of the EQ switch; Loudness is a global saved speaker preference and bypassed unless the actual AudioTrack route is the built-in speaker. Cast/external/unknown outputs bypass it without deleting the saved choice.

Emulator PCM fixtures and mathematical boundary checks do not establish audible quality on a physical phone, physical Bluetooth routing, protected-provider playback or receiver casting. Fresh QA installation is not a real-app upgrade test. No iOS implementation or verification occurred.

## Design critique and screenshots

Listener goal: adjust basic tone quickly, reveal detailed EQ only when needed, and raise quiet phone-speaker speech without accidentally boosting headphones. Progressive disclosure preserves editable saved middle bands while keeping Pitch, Loudness and Balance at the same hierarchy. Discovery keeps title primary, secondary series text and concise **Next unread**, with book/series read actions inside existing options. Incompatible casting remains tappable and explains the restriction through the existing snackbar pattern.

Normal-font screenshots under the task evidence directory cover EQ collapsed/expanded and saved inactive loudness; fresh QA empty and populated/long-title Discover; read options and preselected whole-series selection; light/dark series rows and preservation flows; blocked cast control and snackbar; actual playing Android media card. The cast fixture isolates its control rather than reproducing full player toolbar placement. The generated-tone playback fixture has no cover artwork; it does not demonstrate changes to book artwork.

A fresh-eye worker inspected the EQ/Cast/Discover captures: no must-fix issue or corrective change requested. The compact initial bands, explicit disclosure and speaker-only/inactive copy were accepted. The same reviewer inspected the final actual Android media-card capture: narrow triangle/spine clear at top-left with high-contrast system tint and no clipping; accepted without further edits. The approved launcher foreground, legacy icon and 24 dp white notification icon share the narrow, optically centered triangle; tiny engraving is omitted from the notification glyph for readability.

Recheck: the test-only popup capture correction reran the full read recommendation + whole-series-save interaction successfully. All adopted source changes were already in the final QA APK above. Screenshots are local evidence, not physical-device or release evidence.

## Cleanup

Both task-owned QA packages were removed after saving screenshots. The original `app.mybooks` remained installed, its session was stopped/paused (`NONE`, speed 0), and normal font scale stayed 1.0. No books, accounts, folder grants or emulator data were cleared. No Argent device services were started by this session.


## Authorized signed release — 2026.10.29 / code 64

The user subsequently requested deployment. Release target: **`v2026.10.29`**, package `app.mybooks`, versionCode **64**. All branch/tag refs were fetched first. The highest fetched remote/stable-tag code was 62; the pre-existing local candidate was 63; the reachable original emulator installation reported code 18. No physical phone was reachable. Code 64 exceeds all these known values. The release source is the integrated listener batch and pre-existing playback-readiness work; it does not include unrelated beta documentation edits in README, CONTRIBUTING, PRIVACY or issue templates.

`python3 scripts/build_release.py` passed on the final frozen release sources: **949 JVM tests, 2 skipped, zero failures/errors**, release lint, signed universal/arm64 packaging, established release-certificate validation, package/version checks and native ABI checks. The first release lint pass found two readiness-code issues, corrected without changing behavior: use `SessionError.ERROR_PERMISSION_DENIED` instead of its old SessionResult alias, and explicitly opt the monitor into Media3's unstable sink API. The complete release gate then passed. Existing lint warnings remain; no baseline or disabled lint check was introduced.

Local verified release artifacts:

| Artifact | SHA-256 |
|---|---|
| `dist/MyAudiobooks-v2026.10.29.apk` | `a0a8cea24afdb3cd50164dfde70b6c1af907a61e4ad3bbae98fd9b3fd227db37` |
| `dist/MyAudiobooks-v2026.10.29-arm64-v8a.apk` | `f719915a54abcd7c6c306f9b0edd3bae63c072f3521bd42f6feab2bfde893432` |

The earlier 17-case UI/device evidence and actual-media-card capture used the isolated debug QA artifact identified above, before the version bump and the two lint-only fixes. The signed release APKs were not installed on a user device. No new physical-device, protected-provider or cast-receiver claims follow from this build. Release logs and exact source hashes are under `/tmp/myaudiobooks-20261029-refinements/release/`.

Delivery procedure: commit the intended source/documents, push main, then push the new immutable version tag for CI publication. Stop after successful tag push; hosted CI completion and hosted APKs are outside this handoff's verification scope.
