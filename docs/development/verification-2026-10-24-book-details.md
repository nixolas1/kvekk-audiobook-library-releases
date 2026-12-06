# Book details refinement verification — 2026-10-24

Initial Android QA base: `a1c51b2`, with the then-uncommitted details/source/model/test batch. No release, commit or publication was performed during that initial QA phase; the later authorized release preparation is recorded below. Exact changed source/test files and hashes are saved outside Git in `/workspace/scratch/details-refinement/source-files.sha256`; manifest SHA-256: `46b2d77a3555ced3a80a31b453967663a7c034b44044a0d8efdd04f57f1aa3a4`. This manifest excludes documentation and the independent cloud-setup work.

## Artifacts and environment

- JDK 17.0.16, Gradle 8.13, Android SDK 36/build-tools 36.0.0; Linux. Per-command environment used `JAVA_HOME=/workspace/jdk`, `ANDROID_HOME` and `ANDROID_SDK_ROOT=/workspace/android-sdk`, `GRADLE_USER_HOME=/workspace/.gradle`; Gradle used `-Djavax.net.ssl.trustStore=/etc/ssl/certs/java/cacerts` and the existing HTTP/HTTPS proxy properties. The default home had no cached wrapper; the JDK's bundled truststore could not resolve the new multiplatform marker. The system truststore resolved this without changing project configuration.
- QA application IDs verified from APKs: `app.mybooks.redesignqa` and `app.mybooks.redesignqa.test`; both debug certificate SHA-256 `a57accab87b09516f3de94c4ad92d75c8ab580e7163418d569d051b0c0f26e8c`. Temporary override: `/workspace/scratch/details-refinement/qa.init.gradle`.
- App APK SHA-256: `1424deaa75ecb36ac5e8b19984f2306a1615a9d5eb3ada7b2423a5bcc1f44fea`. Final test APK: `b65e8552e5ea472ba05ecffe73ced6ae11c19dc9601c382d7e6f2b57af620caf`. Preserved under scratch `artifacts/`. Version remains 0.12.11 / 42; these are local QA artifacts.
- Disposable `DetailsRefinementAPI28` x86_64 AVD, software graphics/CPU, serial `emulator-5580`, 1080×1920, font scale **1.0 only**. Existing API28 system image was reused; API36 image directory was empty. No existing AVD/device was available. Package checks found no real `app.mybooks`; it was never installed over, cleared or uninstalled.

## Actual checks

- `:app:assembleDebug :app:assembleDebugAndroidTest` with the isolated QA init script: passed. Later instrumentation-only builds for author-edge and full-facts capture changes passed.
- Focused `:app:testDebugUnitTest`, filtered to `BookDetailOfferFactsTest`, `BookDetailsTest`, `AudibleMetadataTest`, `HtmlAudiobookBayPluginTest`, `DeclarativeSourceTest`, `DeclarativePluginsTest`, `HtmlSourcePackageTest`: **105 passed, zero skipped/failures/errors**. `:shared-core:jvmTest`: **18 passed**. Final log: scratch `jvm-final.log`.
- Initial focused run exposed a stale size-cap fixture: it inserted padding by replacing ABB version `1.0.0`, which had changed. The source owner made padding independent of version; the parser's 64 KB UTF-8 cap remains enforced and the final run passed. This was a test correction, not a relaxed assertion.
- Explicit `am instrument` selected `BookDetailsRefinementTest`: **5 passed** in 30.919 seconds. It covers independent author browse targets/punctuation, Audible rating→Goodreads fallback, sources toggle versus refresh callbacks, acquisition versus exact-page/More results actions and absent external page, and unowned Audible sign-in→library refresh without acquisition. No live provider, account or library writes are used.
- Focused author rerun: **1 passed** in 9.04 seconds. Actual touch clicks one pixel inside the lower edge of the first author and upper edge of the second resolved to their respective clean author callbacks. This checks compact neighboring targets at normal text; it does not claim a full touch accessibility matrix.
- Existing rating fixture updated to render actual Length/Released facts beside the provider rating; focused rerun: **1 passed** in 7.702 seconds. Both Audible and Goodreads captures fit and center the full three-column row.
- `git diff --check`: passed.

## Rendered evidence and limits

Six root captures are preserved in scratch `screenshots/`: `book-details-authors.png`, `book-details-abb-actions.png`, `book-details-unowned-audible.png`, `book-details-sources-expanded.png`, `book-details-audible-rating.png`, and `book-details-goodreads-fallback.png`. Inspected normal-text dark fixtures show centered compact comma/newline authors, ABB language/upload/zero-seeder facts, a filled acquisition button with distinct right external action, and rounded Audible logo with library-refresh behavior. Fresh-eye visual review found no blocking defect; the two Audible external actions remain deliberately consistent with the requested source-page icon.

These are isolated composable fixtures, not full catalog/saved-library journeys. No live website, browser launch, paid-provider download or persistence/upgrade behavior is claimed. Header toggle fixtures verify callback/state presentation; JVM release-date boundaries verify the future-date decision, while repository-backed future-release opening is not exercised end to end. The frontend-design skill was unavailable. iOS shared-framework/Swift consumer compilation and `HTMLSourceCatalogTests` could not run: this Linux environment has neither Swift nor Xcode. New native initializer nil arguments and tolerant HTML keys are implemented, unverified; see [IOS-D01](ios-parity-backlog.md#book-detail-comparison-refinement-delta).

Cleanup: saved all screenshots/APKs before removing the two isolated QA packages and stopping only task emulator `emulator-5580`. The disposable AVD and logs remain under scratch; no user device/app state was changed. Build/device ownership then transferred to the cloud-setup worker for its separate Gradle-help smoke.

## Metadata spacing correction — later 2026-10-24

The user found the centered metadata too cramped. The narrow `GoodreadsRating.kt` correction restores start-aligned labels/values and distributes natural-width columns evenly with horizontal insets, preserving rating behavior. Earlier fixture images are retained as historical evidence; they do not represent this corrected layout.

The existing rating/fallback fixture now renders a real `formatLength` value (`8 h 35 min`), `Feb 24, 2026`, the book header and generous vertical context in a 360 dp container with 24 dp side insets (312 dp available). Captures cover Audible 4.6/(26), the existing 4.8/(1.2k) case, and Goodreads fallback 4.1/(200), all at font scale 1.0. Revised files are separately named `metadata-spacing-360dp-context.png`, `metadata-spacing-360dp-large-count.png`, and `metadata-spacing-360dp-goodreads.png` in the same scratch screenshot directory. Inspected all three: one row fits, labels align with their own values, gutters distinguish the facts, and nothing clips or wraps. The context image is the preferred current visual handoff.

Affected app and instrumentation assembly passed; the existing rating/fallback instrumentation case passed **1/1 in 11.334 seconds**. No broader JVM suites were repeated for this presentation-only correction. App APK SHA-256 `ac0ee2b0669830bfb7753b319c2cf168de5f3c6c68e0722026f1f016722fc4ed`; test APK `2a1ae2883da8206e0a408dc524b44204a52f20c3ed26828bb355f2ac81b1118f`. Both IDs/debug signers were reverified before isolated install. Artifacts are saved as `artifacts/metadata-spacing-qa{,-test}.apk`; exact revised UI/fixture source hashes are in scratch `metadata-spacing-source.sha256`. The original batch manifest above describes the earlier build and is not relabeled as this correction.

After saving evidence, removed both task-owned QA packages and stopped only the task AVD `emulator-5580`. No real app/library installation was present or modified. Existing Linux/iOS and isolated-fixture limitations remain unchanged.


## Authorized v0.12.12 release preparation

Final source/version commit: `14122d27d7388f73054dffa887ff0a6263ebbf26`, Android `0.12.12` / `43`, correct release package `app.mybooks`. It includes the finalized metadata-spacing correction, source contracts and managed-cloud helpers. The initial QA artifact hashes above remain version 0.12.11 / 42 and are not represented as signed 0.12.12 release artifacts.

On the frozen final source tree, `python3 scripts/build_release.py` was invoked once and stopped before compilation because local release signing was missing. No signing credentials were read into tool output and no debug signing fallback was used. The existing tag workflow retains CI signing/architecture/version verification; local signed APK production is therefore not claimed.

Fallback local gates, without the QA init override: `./gradlew --no-daemon :app:testDebugUnitTest :app:lintRelease :shared-core:jvmTest` passed in 2m 35s. Full Android JVM results: 812 tests, zero failures/errors, two skipped (810 passed); shared JVM: 18 passed. `python3 -m unittest discover -s scripts -p 'test_*.py'`: 28 passed. Logs: scratch `release-gates.log`, `release-python.log`, `release-build.log`. Diff/whitespace and ABB example/bundled package/checksum consistency passed. Xcode/Swift consumer compile/tests remain unavailable and explicitly unverified as in IOS-D01.

Release delivery uses explicit fast-forward `HEAD:main` plus a new `v0.12.12` tag targeting the final source-and-evidence history. CI owns signing and release asset creation. The authorized handoff ends on successful tag push; no workflow monitoring or hosted asset/result verification is part of this task.
