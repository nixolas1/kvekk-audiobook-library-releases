# Libby multi-card and Hoopla Digital — 2026-12-01

## Artifact and scope

- **Branch:** `feat/libby-multicard-hoopla`, based on `81b95c86` (`81b95c86ba073423e9bfebdce32e4c7f753efefc`).
- **Commits:** one batch commit on `feat/libby-multicard-hoopla` covering both features plus this documentation/verification update; the batch was verified while uncommitted on base `81b95c86` (`81b95c86ba073423e9bfebdce32e4c7f753efefc`), so `git diff 81b95c86 -- <paths>` recovers any referenced change.
- **App configuration (`app/build.gradle.kts`):** `applicationId = "no.nixo.kvekk"`, `namespace = "app.mybooks"`, `versionName = "2026.11.30"`, `versionCode = 106`. No iOS or `shared-core` implementation files changed. No release build, tag, or website deployment was performed.
- **Related documents:** [Hoopla Digital research](../research/2026-12-01-hoopla.md) · [iOS parity backlog](ios-parity-backlog.md) · [Source logo assets](source-logo-assets.md).

## Functional results

### Node JS tests

- `app/src/test/js/libby-web-recovery-lifecycle.test.cjs`: **6 passed, 0 failed, 0 skipped** (`92.913 ms`), verifying late-code cloning/sync fencing after attempt invalidation, active clone-to-sync continuation, startup route reassertion limits, and card-scoping guards.

### Gradle build and JVM unit tests

- Initial Gradle compilation failed on integration overload ambiguity and `DashDownloader` constructor usage (`step1-gradle.log`), which were corrected before the clean compilation and unit-test pass (`step1-gradle-run2.log`).
- `:app:assembleDebug`, `:app:compileDebugUnitTestKotlin`, `:app:compileDebugAndroidTestKotlin`, and `:app:testDebugUnitTest` all passed.
- Full unit-test totals across all `230` XML result suites in `app/build/test-results/testDebugUnitTest/`: **1,622 tests, 0 failures, 0 errors, 2 skipped** (both skipped cases are in pre-existing `GoodreadsRelatedTest`).
- Branch-relevant JVM suites (all `0` failures, `0` errors, `0` skipped):
  - **Hoopla (`23` tests across `5` suites):** `HooplaAccountTest` (`2`), `HooplaClientTest` (`6`), `HooplaOfflineEngineTest` (`5`), `HooplaPlaybackTest` (`6`), `HooplaSourceTest` (`4`).
  - **Libby (`88` tests across `14` suites):** `LibbyBrowserTransferTest` (`11`), `LibbyChipRecoveryTest` (`6`), `LibbyLibrariesTest` (`8`), `LibbyPartAssociationTest` (`5`), `LibbyProtocolTest` (`12`), `LibbyTopicsTest` (`4`), `LibbyTransportFixtureTest` (`15`), `LibbyWebRecoveryTest` (`2`), `LibbyConversionTest` (`2`), `LibbyDownloadFailureMessageTest` (`2`), `LibbyBrowserPolicyTest` (`3`), `LibbyDownloadRecoveryTest` (`2`), `LibbyLoanAcquisitionTest` (`10`), `LibbyTitleScopeTest` (`6`).
  - **Shared / UI integration (`35` tests across `4` suites):** `SourceOrderTest` (`6`), `NativeSourceIntegrationTest` (`10`), `BookDetailsTest` (`15`), `LibrarySourceFilterTest` (`4`).

### Android Lint

- `:app:lintDebug` (`lint 8.13.0`, `app/build/reports/lint-results-debug.xml`) exited with **2 errors and 343 warnings**.
- Both lint errors are pre-existing `StateFlowValueCalledInComposition` findings in unchanged `androidTest` files:
  - `app/src/androidTest/java/app/mybooks/sources/libro/LibroLiveStartupTest.kt:90`
  - `app/src/androidTest/java/app/mybooks/ui/LibroSourceOrderTest.kt:138`
- **0 lint errors** occurred in any files added or modified on `feat/libby-multicard-hoopla`.

### UI design harness check (`--case sources`)

- An initial `ui_design_check.py --case sources` run failed before emulator boot (`step2-3-ui-design-check.log`).
- On `emulator-5554` (`sdk_gphone64_arm64`, API 34, font scale `1.0`), `ui_design_check.py --case sources` built and installed isolated `app.mybooks.redesignqa` and `app.mybooks.redesignqa.test` (signer SHA-256 `54b177f07f8418ba0b4134f0e02aafb19d8732ba4a40ae53bee102def7d6fbf4`), then `app.mybooks.ListenerRedesignTest#sourcesUseBriefRowsWithLibraryPresent` failed (`1` run, `1` failure, `19.295 s`, `ComposeTimeoutException` at `ListenerRedesignTest.kt:336` waiting 15,000 ms for `"Search & discovery"`). The `Sources` screen defaults to collapsed `Rows` (`SourcesLayout.DIRECTORY`), where `"Search & discovery"` is inside each source's details bottom sheet rather than inline (pre-existing test selector mismatch).

### Isolated Android instrumentation suites (`Pixel_6_API_34_B`, API 34, `emulator-5554`)

- `app.mybooks.LibbyLibrarySheetTest#searchPickAndRecoverFromFailure` (`app.mybooks.redesignqa`): **1/1 passed** in **7.988 s**, verifying initial search prompt, `"Oslo"` lookup with `Deichman` deduplication, selecting `Bergen Public Library`, empty-results copy, simulated search failure, and `"Retry"` recovery.
- `app.mybooks.ui.LibbyManagementScreenTest` (`app.mybooks.libbydesignqa` via `libbyqa.init.gradle`, built in 18 s): **13/13 passed** in **26.499 s**, verifying multi-card title management (`borrowedTitleShowsManagementForEachMatchingCard`), card/library/title/fresh-loan scoping guards, hold/borrow routing, in-progress and downloaded Play routing, light and dark themes, and signed-out state.

### Live emulator interactive verification (`Pixel_6_API_34_B`, API 34, `emulator-5554`)

- Rebuilt the normal debug APK (`no.nixo.kvekk`) in `4 s` (`step2-6-build.log`) and launched `Pixel_6_API_34_B` with audio enabled:
  - **Sources screen (`sources-screen.png`, `sources-screen-scrolled.png`):** Verified stable default order with `Libby · Deichman` (`Beta`), followed immediately by `Hoopla` (`Library`, blue `hoopla` wordmark, discovery toggle enabled), then `Downpour`, `Kobo`, `Libro.fm`, `LibriVox`, and `Internet Archive audiobooks`.
  - **Hoopla Management (`hoopla-management.png`):** Verified header (`"Not connected"`), `"Borrow audiobooks with your library card"` heading, Email/Password inputs, `"Sign in to Hoopla"`, password non-persistence notice, expandable `"How Hoopla works in Kvekk"` disclosure, and `"Open Hoopla website"` (`hoopladigital.com/my/hoopla`).
  - **Libby Management & Manage libraries sheet (`libby-management.png`, `libby-library-picker.png`):** Verified signed-out setup-code onboarding (`"Bring your loans here"`, 8-digit code field, `"Connect Libby"`, setup instructions) and tapping `"Change library"` opening the `"Manage libraries"` multi-library bottom sheet (`"Your libraries"` showing `Deichman` and `"Add a library"` search input).
  - **Live anonymous Explore search `"Dune"` (`explore-search.png`, `explore-dune-detail.png`, `explore-dune-sources.png`):** Verified live network results grouping `Dune` across `Libro.fm · Libby · Hoopla · Internet Archive audiobooks`. Opening `Dune` showed the detail metadata header (`23 h 35 min`, `Nov 24, 2026`, Goodreads `4.3 (1.7m)`) and distinct `Sources` cards, with **Hoopla** reporting `23 h 48 min`, narrator `Lykele Muus`, `"Library not connected"`, and `"Open in Hoopla"` below Libby and above Libro.fm (`23 h 35 min · 643 MB`, `USD 47.24`) and Internet Archive audiobooks (`1.1 GB`).

## Visual review and request adherence

- Inspected `19` PNG captures (alongside `dump-*.xml` UI hierarchy dumps) under the verification run's `qa-screenshots/` directory:
  - **Live emulator captures (`9`):** `sources-screen.png`, `sources-screen-scrolled.png`, `hoopla-management.png`, `libby-management.png`, `libby-library-picker.png`, `explore-search.png`, `explore-dune-detail.png`, `explore-dune-sources.png`, plus `libby-library-picker-fixture.png` from `LibbyLibrarySheetTest`.
  - **Libby management fixture captures (`10`):** `libby-management-borrow-dark.png`, `libby-management-borrow-light.png`, `libby-management-borrowed-multiple-cards-light.png`, `libby-management-downloaded-play-light.png`, `libby-management-error-dark.png`, `libby-management-hold-light.png`, `libby-management-in-progress-view-download-light.png`, `libby-management-loan-light.png`, `libby-management-signed-out-light.png`, and `libby-management-unconfirmed-dark.png`.
- **Visual assessment:** Warm parchment light and walnut dark palettes, typography, spacing, and contrast remain consistent with `DESIGN.md`. The bundled `source_logo_hoopla.png` wordmark renders crisply at `24.dp` on `Sources`, `Hoopla` management, and `BookDetails` without overlap or clipping. `libby-management-borrowed-multiple-cards-light.png` disambiguates duplicate borrowed titles per card (`Sample Library · Sample library card` and `deichman · Card ...rd-b`) with separate actions and lists cards cleanly under `Connected cards`. `libby-library-picker.png` separates active `Your libraries` from `Add a library` search. `explore-dune-detail.png` and `explore-dune-sources.png` preserve centered book metadata and isolate source-specific duration, narrator, availability, and actions across Hoopla, Libby, Libro.fm, and Internet Archive.
- **Visual review coverage limits:** Because `ListenerRedesignTest.kt:336` failed in `ui_design_check.py --case sources`, Sources visual validation came from the live emulator captures rather than the OLED `ListenerRedesignTest` script. Dark-theme visual verification covered the three dark Libby management fixtures; dark-theme live Hoopla management and Explore captures were not separately recorded.

## Still unverified / limits

- **Hoopla live authenticated flows:** Live `/core/tokens` sign-in, `/core/users` patron retrieval, live `CurrentlyBorrowed` sync, live borrow/renew/return mutations, live `/license/castlabs/upfront-auth-tokens/...` minting, live `lic.drmtoday.com` Widevine offline (`KEY_TYPE_OFFLINE`) and streaming license grants, and real protected DASH audio playback and expiration/revocation cleanup on hardware/emulator are unverified without a live account (covered by JVM `MockWebServer` and fake-backend unit tests only).
- **Libby live multi-card flows:** Live multi-code pairing against real Libby devices, live multi-library OverDrive catalog/subject fetches, live multi-card borrow/hold submissions, live partial-account sync failures with real tokens, and live multi-card audio downloads/playback remain unverified with real library cards (covered by JVM `MockWebServer` tests and Compose instrumentation fixtures).
- **Pre-existing test/lint debt outside this branch:** `LibroLiveStartupTest.kt:90` and `LibroSourceOrderTest.kt:138` lint errors, `ListenerRedesignTest.kt:336` Sources row selector failure, and `2` skipped cases in `GoodreadsRelatedTest`.
