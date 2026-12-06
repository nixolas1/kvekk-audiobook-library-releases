# Android cover replacement — 31 October 2026

Source: `aefc3d5..v2026.10.31.2`. Android only. Release authorized after feature review; signed publication is handed to the existing tag-triggered CI workflow.

Long press the full-player cover to choose an image using the system document picker. A normal tap still toggles playback. “Change cover art” is also available in an on-device book's download dropdown and single-book library options. Series actions do not offer a bulk replacement.

The root-mounted `rememberChangeCoverArt` helper saves the target book ID across picker/activity recreation. The result never targets whichever book happens to be playing afterward. Canceling does nothing. `UserCoverStore` copies at most 20 MB to a unique private `files/covers/user-cover-*` file, validates dimensions and a sampled pixel decode before updating only `books.coverUrl`. Invalid/unreadable images and removed targets leave existing artwork intact. Audio, progress and playback are untouched; no playback restart or notification refresh is attempted. Older private images remain retained for existing readers.

Metadata sync retains the user-cover URI, including Audiobookshelf reimport/cache enrichment. Existing folder reimport skips known audio rather than replacing the book. No schema change. Portable JSON backups omit device-local file/content cover URLs, consistent with omitting private audio paths; image bytes are not backed up. Existing restore matches keep the local book and its cover.

Design: inspected `verification-assets/0.12.24/audio-cover-play-feedback-settled.png` before editing. Retain the existing cover geometry, progress and controls; expose the secondary action through long press plus a labeled menu item. Adopted: “Change cover art” long-click semantics for discoverability, and the menu action closes before launching the picker. No broader visual redesign recommended.

Checks and limitations:

- Debug APK build, focused JVM tests, and Android instrumentation Kotlin compilation passed; details below.
- Device discovery returned no connected devices; no configured AVD and no `/dev/kvm`. Actual picker interaction, activity recreation, Media3 continuity and rendered visual check **not performed**. No real installation was touched.
- Added isolated-`coverqa` instrumentation fixtures for private-copy durability after original deletion, sampled decode rejection of truncated PNG, preservation of progress/other books, and actual long-press versus tap dispatch. These require an isolated QA application ID before running; do not use ordinary connected tests on the user's installation.
- JVM fixtures cover metadata merge/progress identity and portable private-cover omission.

Feature checks before the release version bump (versionCode 68):

- `GRADLE_USER_HOME=/workspace/.gradle JAVA_HOME=/workspace/jdk ANDROID_HOME=/workspace/android-sdk ./gradlew --offline :app:assembleDebug :app:testDebugUnitTest --tests app.mybooks.data.UserCoverMetadataTest --tests app.mybooks.data.BackupCodecTest` — exit 0; 7 tests, no failures/errors/skips.
- APK: `app/build/outputs/apk/debug/app-debug.apk`, SHA-256 `3d8954c6b89d809d49801fee5f95a12f36bf1fd69c6692c2641b4cd7479c9f41`. Built only, not installed.
- `git diff --check` — passed.
- Initial wrapper lookup used the default empty cache and failed DNS; reused the prepared `/workspace/.gradle` cache. Instrumentation's missing offline dependencies required the configured HTTP proxy plus `/etc/ssl/certs/java/cacerts`; TLS validation stayed enabled. Verbose task logs are in `/tmp/cover-art/` (not tracked).

- `GRADLE_USER_HOME=/workspace/.gradle JAVA_HOME=/workspace/jdk ANDROID_HOME=/workspace/android-sdk ./gradlew -Djavax.net.ssl.trustStore=/etc/ssl/certs/java/cacerts -Dhttps.proxyHost=proxy -Dhttps.proxyPort=8080 -Dhttp.proxyHost=proxy -Dhttp.proxyPort=8080 :app:compileDebugAndroidTestKotlin` — exit 0, including both new instrumentation fixtures. Compiled only; not executed.

## Release preparation — 2026.10.31.2 (versionCode 69)

Fetched all tags and every remote branch (including branches outside the checkout's main-only fetch refspec). Remote main matched the feature base `aefc3d5`; the highest Android code across stable tags and all remote branch tips was 68. No device was reachable for an installed-version check. Allocate code 69 and the next same-day version `2026.10.31.2`; main receives the reviewed feature directly as a fast-forward, without merging unrelated branches.

- `python3 scripts/build_release.py` passed its version-history guard, then stopped with “Release signing is missing.” No local signing credentials are available. No signing keys were created and no tracked signing configuration changed.
- Full JVM suite: 986 tests, zero failures/errors, 2 skipped. Release Kotlin/Java compilation passed.
- Final gate: `GRADLE_USER_HOME=/workspace/.gradle JAVA_HOME=/workspace/jdk ANDROID_HOME=/workspace/android-sdk ./gradlew -Djavax.net.ssl.trustStore=/etc/ssl/certs/java/cacerts -Dhttps.proxyHost=proxy -Dhttps.proxyPort=8080 -Dhttp.proxyHost=proxy -Dhttp.proxyPort=8080 :app:testDebugUnitTest :app:lintRelease` — exit 0. Release lint report: `app/build/reports/lint-results-release.html` (generated, not tracked).
- Release tooling: `python3 -m unittest discover -s scripts -p 'test_*.py'` — 58 tests, zero failures, 1 skipped.
- Offline lint initially lacked its engine dependency; the configured proxy/system trust resolved it. Local `assembleRelease` reached packaging, which failed solely because `SigningConfig "release"` lacks `storeFile`. A temporary untracked unsigned override did not avoid that variant's signing requirement; packaging retries stopped. No local signed release APK is claimed.
- Existing `.github/workflows/release.yml` owns the signed release gate, certificate/ABI verification, and publication for `v2026.10.31.2`. CI and hosted artifacts are not monitored or checked after tag push.
- Actual picker/recreation, rendered UI and playback continuity checks remain unavailable without a device. The compiled instrumentation fixtures have not been executed.

## CI history correction — 2026.10.31.3 (versionCode 70)

Source: `9b5f4d8..v2026.10.31.3`. The user subsequently requested failure diagnosis, correction and monitoring; the coordinator owns remote monitoring. Failed run `41243533931`, job `124662158767`, stopped before Gradle in `prepare_ci_version_history`. Checkout fetched the commit SHA into `refs/tags/v2026.10.31.2` at depth 1, creating a lightweight tag, while origin's same tag is annotated. The subsequent tag fetch rejected replacing the lightweight ref with the annotated object (“would clobber existing tag”). The failed release tag remains unchanged.

Workflow checkout now uses `fetch-depth: 0`. The script additionally handles an older shallow checkout by fetching the current release tag into a private local namespace, checking that its peeled commit equals both the lightweight local tag and HEAD, then replacing only that matching local representation with a compare-and-swap update. Differing targets fail closed. No remote refs are modified by this repair; no forced tag fetch/push is used, and existing version-history/code checks remain in place.

A real local Git regression creates an annotated release, a depth-1 checkout with the synthetic lightweight tag, and reproduces the original fetch rejection. It then verifies successful history preparation, complete history, unchanged HEAD, restored annotated object identity and the version guard. A differing-target fixture verifies refusal without changing its tag or HEAD.

- Before fix: regression fails with the same CI history preparation error; after fix: all 59 Python tooling tests pass, 1 skipped.
- Fetched all remote branches/tags; highest known Android code is 69 (`2026.10.31.2`). Allocate `2026.10.31.3` / 70. No reachable device for an installed-code check.
- Android runtime feature sources are unchanged from the prior verified commit. Prior full JVM/lint evidence above remains applicable; no local signed packaging is retried. Existing CI owns the signed gate with the established signing identity.
- `:app:compileReleaseKotlin --offline` with the prepared JDK/SDK/Gradle cache — exit 0 (17 seconds). `check_local_version_history()` — candidate `(2026.10.31.3, 70)` accepted against 58 fetched stable tags. `git diff --check` — passed. Verbose logs remain under `/tmp/cover-art/`.
