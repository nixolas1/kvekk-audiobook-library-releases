# Repository Map & Operations Cheat Sheet

Single-home index of Kvekk project constants, copy-paste commands, verified file locations, and recurring gotchas. For procedures and policy, see [agent workflow](agent-workflow.md) and [public distribution](public-distribution.md).

## Project constants

| Setting | Value | Source of truth |
|---|---|---|
| Android `applicationId` | `no.nixo.kvekk` (legacy `app.mybooks` must never be uninstalled or cleared) | `app/build.gradle.kts` |
| Android `namespace` | `app.mybooks` | `app/build.gradle.kts` |
| Android SDK & JDK | `minSdk 26`, `compileSdk 36`, `targetSdk 36`, JDK 17 | `app/build.gradle.kts` |
| Android NDK | Install pinned NDK `27.0.12077973` for release native-library stripping | `app/build.gradle.kts` |
| Android stack | Kotlin, Jetpack Compose, Room, Media3 | `app/build.gradle.kts` |
| Current version | Dynamic — read `versionName` / `versionCode` in `app/build.gradle.kts` | `app/build.gradle.kts` |
| Private source repo | `nixolas1/kvekk-audiobook-library` | Git remote |
| Public release repo | `nixolas1/kvekk-audiobook-library-releases` | `scripts/deploy-defaults.json` |
| Production website | `https://kvekk.no` (Vercel project `kvekk-site`, scope `nico-eltonapps-projects`) | `scripts/deploy-defaults.json` |
| Release signer SHA-256 | `0f627b0eaef4877011b1541d58cd0090e150ae9219bf0d83240b405f62038407` | [release-signing.sha256](release-signing.sha256) |
| Play internal testing | `:app:bundlePlayRelease` (`play` Gradle flavor; opt-in via `scripts/prepare_play_internal.py`) | `app/build.gradle.kts`, [Play internal testing](play-internal-testing.md) |
| F-Droid distribution | `:app:assembleFdroidRelease` (`fdroid` Gradle flavor; FLOSS build without Cast/updater) | `app/build.gradle.kts`, [F-Droid distribution](f-droid-distribution.md) |

## Common commands

```sh
# Android debug builds & JVM unit tests across direct, play, and fdroid flavors
./gradlew :app:assembleDirectDebug :app:assemblePlayDebug :app:assembleFdroidDebug :app:testDirectDebugUnitTest :app:testPlayDebugUnitTest :app:testFdroidDebugUnitTest

# Release lint (clean gate; prefer over lintDebug for release checks)
./gradlew :app:lintDirectRelease :app:lintPlayRelease :app:lintFdroidRelease

# Isolated UI design capture (side-effect-free plan; drop --plan to run)
python3 scripts/ui_design_check.py --case book-details --serial <serial> --output /tmp/<dir> --plan

# Website checks, build, discovery generation, and dist staging
cd website && bun install --frozen-lockfile && bun test src/lib/pond-life.test.ts && node --test backend/backend.test.mjs && bun run build && python3 backend/generate-discovery.py && node backend/stage.mjs

# Python tooling unit tests
python3 -m unittest discover -s scripts -p 'test_*.py'

# Enable local smart pre-push checks once per clone (runs affected tests/lint before push)
git config core.hooksPath .githooks

# Local Mac deploy — default on a real machine (offline plan first, then execute)
python3 scripts/deploy.py
python3 scripts/deploy.py --execute --notes /tmp/public-notes.md
# Add --skip-checks when JVM tests & lint already ran on this exact commit

# Cloud signed build + authenticated local publication (production approval still required)
python3 scripts/ship.py --notes "..." --watch
# Manual cloud runs retain artifacts; use ship.py --from-run <id> --watch to publish
gh workflow run deploy.yml --ref main -f release_notes="..."
gh workflow run deploy.yml --ref main -f preflight_only=true
gh workflow run deploy.yml --ref main -f dry_run=true
```

## Codebase map

### Top-level modules

| Path | Owns |
|---|---|
| `app/` | Primary native Android application (Kotlin, Compose, Room, Media3) |
| `shared-core/` | Cross-platform shared Kotlin/core logic consumed by Android and iOS |
| `website/` | Astro marketing site, discovery generator, and Vercel serverless endpoints (`kvekk.no`) |
| `marketplace/` | Bundled source add-on catalog, plugin packages, validator, and templates ([guide](../../marketplace/AGENTS.md)) |
| `scripts/` | Build, release, verification, UI capture, FFmpeg bundle, and iOS helper tooling |
| `ios/` | Native SwiftUI iPhone app and parity tests ([plan](../future-plans/ios-app.md), [backlog](ios-parity-backlog.md)) |
| `.github/workflows/` | CI/release workflows (`release.yml` private tag build, `deploy.yml` remote public deploy) |

### Android feature-to-file index

All paths below live under `app/src/main/java/app/mybooks/` unless noted otherwise.

| Area | Verified paths |
|---|---|
| Entry & Navigation | `AudiobookApp.kt`, `MainActivity.kt`, `ui/App.kt` |
| Library & Room | `data/Library.kt`, `data/LibraryBackup.kt`, `data/WeeklyBackupManager.kt`, `data/FolderImport.kt`, `ui/LibraryScreen.kt`, `ui/LibraryHeader.kt`, `ui/LibraryShelves.kt`, `ui/BackupScreen.kt` |
| Discovery & Book Details | `ui/DiscoverScreen.kt`, `ui/DiscoveryHome.kt`, `ui/BookDetails.kt`, `ui/BookDetailSourceCard.kt`, `ui/SeriesDetailScreen.kt`, `ui/PickBooksScreen.kt`, `ui/ReleaseAgenda.kt` |
| Playback, EQ, Sleep & Android Auto | `playback/AudioService.kt`, `playback/PlaybackConnection.kt`, `playback/DrivingMediaService.kt`, `playback/DrivingCatalog.kt`, `playback/SoundAudioProcessor.kt`, `playback/SleepController.kt`, `playback/ListeningHistory.kt`, `playback/ProtectedOfflinePlayback.kt`, `ui/Player.kt`, `ui/PlayerSheet.kt`, `ui/ChangeCoverArt.kt`, `ui/CoverSearchSheet.kt` |
| Companion book (EPUB from the Player's ⋮ menu) | Direct flavor only: `app/src/direct/java/app/mybooks/companion/{LibGenClient,CompanionSearch,CompanionRanking,EpubAnalyzer,ChapterMatcher,CompanionRepository,CompanionDownloader,CompanionStore,CompanionModels}.kt`, `app/src/direct/java/app/mybooks/ui/{CompanionViewer,CompanionEpubWebView,CompanionImages,CompanionPlayer}.kt`; tests in `testDirect` / `androidTestDirect`, real LibGen fixtures under `app/src/testDirect/resources/companion/libgen/` |
| Downloads & Transfers | `downloads/DownloadCoordinator.kt`, `downloads/TransferService.kt`, `downloads/TorrentEngine.kt`, `downloads/TorBoxEngine.kt`, `downloads/HttpDownloader.kt`, `downloads/HttpSetEngine.kt`, `downloads/StreamEngine.kt`, `downloads/ProtectedAudioEngine.kt`, `downloads/AudibleAudioConverter.kt`, `downloads/LibbyAudioConverter.kt`, `ui/DownloadsScreen.kt` |
| Sources & Adapters | `sources/SourceRegistry.kt`, `sources/CombinedCatalog.kt`, `sources/AcquisitionPlanner.kt`, `sources/audible/`, `sources/audiobookshelf/`, `sources/downpour/`, `sources/goodreads/`, `sources/hoopla/`, `sources/kobo/`, `sources/libby/`, `sources/librarything/`, `sources/libro/`, `sources/marketplace/`, `sources/plugins/`, `sources/purchase/`, `ui/SourcesScreen.kt`, `ui/SourceOrderScreen.kt` |
| In-App Updates (`direct` flavor) | `app/src/direct/java/app/mybooks/updates/` (`AppUpdate.kt`, `UpdateInstaller.kt`, `UpdateSection.kt`) |
| Support & Notices | `support/Diagnostics.kt`, `support/DependencyNotices.kt`, and repo-root `OPEN_SOURCE_NOTICES.txt` |

### Website files

| Path | Role |
|---|---|
| `website/src/config.ts` | Site metadata, release version, and public download URLs |
| `website/api/download.js` | Vercel download redirect endpoint |
| `website/api/ios-interest.js` | Vercel iOS interest signup endpoint |
| `website/src/pages/` | Astro routes and landing pages |
| `website/src/components/` | Reusable site UI components |
| `website/backend/generate-discovery.py` | Generates discovery feed data for the site build |
| `website/backend/stage.mjs` | Stages `website/dist` and serverless files for Vercel deployment |

### Key scripts

| Script | Purpose |
|---|---|
| `scripts/deploy.py` | Local Mac deploy CLI (offline plan by default; `--execute` runs full resumable deploy) |
| `scripts/deploy_pipeline.py` | Shared orchestration logic for version allocation, staging, release, and website deploy |
| `scripts/ship.py` | Resumable cloud build handoff, local authenticated protected tag/publication, anonymous verification and release PR |
| `scripts/deploy_ci.py` | Shared cloud signed-build/staging and authenticated publication helpers |
| `scripts/build_release.py` | Runs flavor JVM tests and `lintDirectRelease`/`lintPlayRelease`/`lintFdroidRelease`, signs `direct` universal + arm64 APKs, verifies certs/ABIs, writes `dist/` |
| `scripts/verify_fdroid_apk.py` | Verifies an unsigned/signed `fdroid` APK excludes GMS/Cast/updater, `DEPENDENCY_INFO_BLOCK`, and meets 16 KB/marketplace invariants |
| `scripts/verify_public_release.py` | Anonymously downloads and verifies public release APKs, `update.json`, checksums, and notices |
| `scripts/verify_website_release.py` | Verifies live `https://kvekk.no` responses, version/links, and homepage screenshot |
| `scripts/build_ffmpeg_source_bundle.py` | Assembles and verifies the deterministic FFmpeg corresponding-source archive |
| `scripts/ui_design_check.py` | Builds/installs isolated QA APK and captures repeatable native design screenshots |
| `scripts/prepare_play_internal.py` | Opt-in Google Play internal testing bundle preparation (disabled unless requested) |

## Known gotchas

- **Real-app safety:** Never uninstall or clear `no.nixo.kvekk` or legacy `app.mybooks` to resolve a signature mismatch; user books, accounts, and folder grants live there. Run instrumentation only on a disposable emulator or isolated QA package.
- **`lintDebug` vs release lint:** `androidTest` files contain pre-existing `StateFlowValueCalledInComposition` lint findings when running debug lint; `:app:lintDirectRelease`, `:app:lintPlayRelease`, and `:app:lintFdroidRelease` are the clean release lint gates.
- **`release.yml` vs `deploy.yml`:** `release.yml` manually builds without publication; `deploy.yml` manually builds and retains a signed publication handoff. `ship.py --watch` creates the protected tag, publishes and anonymously verifies with local GitHub authentication. The website deploys independently.
- **Play distribution flavor:** `play` is a separate Gradle product flavor built only via `:app:bundlePlayRelease` / `scripts/prepare_play_internal.py`; ordinary GitHub/website deploys build `direct`.
- **Website staging:** Always run `bun run build`, `python3 backend/generate-discovery.py`, and `node backend/stage.mjs` inside `website/` so `website/dist` is complete before deploying to Vercel.
- **Landing PRs:** After merging a PR with `gh pr merge <n> --rebase`, fast-forward the main checkout with `git pull --ff-only`.
