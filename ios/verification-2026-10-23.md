# Native iPhone foundation verification — 23 October 2026

This records a local feasibility slice, not complete Android parity or a signed phone release. Product scope and remaining work live in the [iPhone plan](../docs/future-plans/ios-app.md) and [parity backlog](../docs/development/ios-parity-backlog.md).

## Tested source and environment

Baseline Git commit: `e585285e5780ba414a5c60168c9b538c4cfbf05c`, plus the intended working tree. Final source-manifest SHA-256: `01a44d02993e87374947c4a2b2f6ed7cf837c505a5dbebbbaa71d595a7b37865`.

The manifest hashes 31 files: Swift app/test sources and synthetic fixtures under `ios/MyAudiobooks*`, `shared-core/src`, `ios/project.yml`, the shared/root/settings/app Gradle files, Android `CombinedCatalog.kt` and `GoodreadsRating.kt`, and `scripts/build_ios.py`. It also records deletion of the two Android-local files moved to common code (`SourceModels.kt`, `SearchRanking.kt`). Documentation and generated outputs are excluded. The final change after test execution was removal of an extra blank line at the end of the extracted identity file; final simulator/device builds were repeated, and both main executable hashes remained unchanged; full-bundle manifest hashes below were refreshed for those final builds.

The full manifest, build/test logs, result bundles, screenshot exports and bundle manifests are local evidence under `/tmp/myaudiobooks-ios-20261023/`; they are not committed artifacts.

Environment: Xcode 26.5 / iOS 26.5 SDK, Kotlin 2.2.10, Swift language mode 5, minimum iOS 26.0. Dedicated iPhone 17 simulator: `EBBB9165-34C6-4E50-B2C3-DBCD857A6B2C`, iOS 26.5. No Android installation or real user library was changed. Android checks completed at 09:08 local time; a separate, unstaged Android `ui/Player.kt` cover-size edit appeared at 09:13 afterward and is excluded from this milestone and its tested-source claim.

## Checks actually run

| Check | Result and local evidence |
|---|---|
| `./gradlew :shared-core:jvmTest :shared-core:iosSimulatorArm64Test :app:compileDebugKotlin :app:testDebugUnitTest` | Passed: 18 JVM common tests, 18 iOS-native common tests, Android compilation, 797 Android unit cases with zero failures and two skipped. `integration-gradle-final.log`. |
| `:shared-core:linkDebugFrameworkIosSimulatorArm64` and `:shared-core:linkDebugFrameworkIosArm64` | Passed. Both target frameworks also built through Xcode's prebuild task. |
| `python3 scripts/build_ios.py test --destination 'platform=iOS Simulator,id=EBBB9165-34C6-4E50-B2C3-DBCD857A6B2C' --result-bundle /tmp/myaudiobooks-ios-20261023/tests-integrated-final.xcresult` | Passed 22 tests: nine data/persistence, eleven real audio-engine, one Swift/KMP bridge, one UI journey. `xcode-integrated-final.log`. |
| Same helper with `--only-testing MyAudiobooksUITests --result-bundle /tmp/myaudiobooks-ios-20261023/tests-ui-accessibility-final.xcresult` | Passed the final UI journey after the adaptive-layout/touch-target and typed-plist corrections. `xcode-ui-accessibility-final.log`. No data/playback/shared rule changes followed their passing suites. |
| `python3 scripts/build_ios.py device-build` | Final unsigned generic iPhone build passed. `xcode-device-final.log`. |
| Artifact metadata and signing | Both app bundles report `app.mybooks.ios`, minimum 26.0, `UIDeviceFamily=[1]`, and typed `UIBackgroundModes=["audio"]`. Device bundle is unsigned, confirmed by `codesign -dv`. Declaration does not prove background behavior. |
| Helper/patch checks | Python compilation, explicit physical-destination rejection, and `git diff --check` passed. |

The common tests cover composed/decomposed accents, punctuation, non-Latin text, compatibility ligatures in identity, unknown-author fallback, author-order matching, recording annotations, ranking and deterministic tie/series ordering. A genuine Kotlin/Native runtime failure in Java-style Unicode category regex initialization was corrected with Foundation regex category replacement; JVM behavior remains on Java normalization/regex. The Swift bridge test exercises the actual framework, including Foundation string conversion.

Native tests cover deletion authority and path/symlink boundaries, missing/empty audio, partial-import rollback, persistence/reload, idle checkpoints versus actual listening recency, paused restore, stale completion callbacks, multi-file completion, seek-to-end, source-frame timing/rate, interruptions and input validation. Original synthetic MP3 and AAC-in-M4B fixtures exercise native load, duration, seek, rate and pause; no copyrighted sample or live provider was used. These fixtures do not establish arbitrary codec compatibility, long-book seeking or chapter support.

## Interaction and visual evidence

The UI journey uses DEBUG-only UUID-isolated persistent QA storage and a generated 90-second WAV imported through the ordinary importer. It verifies empty library, populated library, title search, details, actual advancing engine position, pause, forward 30 seconds, back 20 seconds and paused cold restoration at the saved position. It never uninstalls or clears the default library. Screenshots are retained in the result bundles and exported to `screenshots-ui-final/`.

A fresh-eye rendered critique found an invalid rewind symbol and an empty accessory pill; both were corrected and rechecked. Largest accessibility Dynamic Type (`UICTContentSizeCategoryAccessibilityXXXL`) was then applied only through launch arguments on this simulator. It exposed per-letter wrapping in the player tool row; accessibility sizes now use stacked rows. Transport targets are at least 44 points, with 64-point Play/Pause. Final normal and largest-type screenshots under `screenshots-final/` show readable controls; scrolling reaches the tools and an Argent tap opens Sound. The library wraps the title and retains the full accessibility author label even when the visible author truncates. Enlarged-text player controls and normal layout were rechecked after correction.

Simulator accessibility inspection required a data-preserving Argent reboot after Xcode UI automation. The app was finally launched at normal text size with the separate demo library `5E9C65F6-1A59-4B70-BAEF-14A6F73EAE63`, paused. QA fixtures remain isolated; no reset/cleanup of user data occurred.

## Final local artifacts

| Artifact | SHA-256 |
|---|---|
| `ios/DerivedData/Build/Products/Debug-iphonesimulator/MyAudiobooks.app/MyAudiobooks` | `d116febe3306197f3b236cc2b7cb44e89e4ee0a7ffba807bad188d04028a6b9e` |
| Simulator complete-bundle manifest | `d8666c5d857cfe954d6209fa88f905bbc2e0fcf9fac6a6f7411f1cd43c9cc8c0` |
| `ios/DerivedData/Build/Products/Debug-iphoneos/MyAudiobooks.app/MyAudiobooks` | `08ff76f24bf5496e013ca7efada02cb0b2414285e77816d5dcb93dd08f0008ca` |
| Unsigned device complete-bundle manifest | `d8750496ba483123a5e583faa92b88a89288801c8d17c5fb5b2abe71f1fc7c0d` |

The simulator test command installed/updated the local simulator host. The device artifact was only built; it cannot be installed as-is. No signing identities were available, and the paired iPhone XS runs iOS 18.7.4, below this app's minimum. No physical audio, Bluetooth, lock-screen/background, overnight sleep, provider accounts/downloads, Android-backup transfer or broad feature parity was verified. iOS 26.0's accessory fallback compiled, but rendered testing used 26.5. Landscape, dark theme and long-title combinations remain outside this bounded render check. Audible playback while downloading remains proposed and unimplemented. No APK release, hosted iOS CI or distribution was dispatched.
