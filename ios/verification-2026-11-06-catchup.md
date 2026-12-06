# Native iOS catch-up — 6 November 2026

Status: bounded native tests, simulator journeys, selected-photo persistence, final artifact identity, and light/dark captures completed with the limits below. This is evidence for the selected [implementation plan](../docs/development/ios-implementation-plan-2026-11-06.md), not full Android parity or physical-iPhone verification.

## Source and artifacts

Implementation began on `15d32988fb29023e216027e25a8e349acdc953a2` plus uncommitted iOS changes. The final Debug manifest records base `d43f828159eae02a1b15f2c73b187e9ea88c3f9f` plus the uncommitted native batch; intervening commits concern unrelated website work. The isolated performance baseline is `7e8e185d38d6bfe190f0ca8cc12bc95e3b0db5b3` plus SDK compatibility and test-harness patches. The baseline is not an untouched released binary. Compatibility changes covered `BookArtworkLoader` reference qualification, the SDK 26 download-continuation submission fallback, and a typed `SourceViews` match key; a dedicated performance target/helper supplied the matching measurement harness. `baseline-identity.json` records each baseline compatibility/harness file hash; `after-identity.json` records changed source-file hashes and aggregate source identity.

Durable evidence root: `~/Documents/Codex/2026-11-06/kvekk-ios/outputs/`. Test commands, logs, and result bundles originate under `/tmp/kvekk-ios-20261106/`. Compact durable manifests distinguish optimized measurements from the final Debug artifact. Exact argument arrays, working directories, and setup/restore commands are in [commands.json](~/Documents/Codex/2026-11-06/kvekk-ios/outputs/commands.json). [validation-results.json](~/Documents/Codex/2026-11-06/kvekk-ios/outputs/validation-results.json) and the `validation/` result summaries retain the gate accounting. Commands cover baseline/changed optimized measurement, broad native checks, focused native/light UI checks, final settled selected-cover journey, and final dark-only journey.

| Artifact | Executable SHA-256 | Scope |
|---|---|---|
| Baseline optimized simulator | `3716743150e6b72942c18d1e0f231615604b6d5d24f4536c78f375c053007bf5` | Release performance harness |
| Changed optimized simulator | `e982b627745efe3ae6b5977cfd0fc6a7f472dfc53356652a922fe36d610aaa65` | Release performance harness |

Both use bundle `app.mybooks.ios`, arm64 simulator/ad-hoc signing, target `3E16AD9C-66C5-4AF0-B619-6B992FE45282`, and Release optimization with testability enabled. The changed performance source-tree SHA-256 is `3158ba5d4c14df648cfd68b827f55afe09e65f1178f061de20cdff90d60fdd46`. These identities describe performance artifacts before later icon/date cosmetics, not the final Debug UI captures. Playback implementation was unchanged by those cosmetic corrections.

The final Debug artifact is iOS version `0.4.15` / build `21`, arm64 simulator/ad-hoc. `final-debug-identity.json` records all bundle/source hashes: bundle-tree SHA-256 `6977f17734b9c3320728c22fa4d90f21b9deb1ba0c3184e08a4297ba73715df1`, source-tree SHA-256 `9823b720c71fba19e45ef9638d737e361c36dd4406ef5985a1f3ab8c0590e495`. The measured playback files match the optimized measurement inputs. The worker froze final artifacts and restored simulator appearance to light; no phone installation or release occurred.

## Performance result

`playback-comparison.json` contains two consecutive 22-second windows per optimized artifact, using the same neutral mono WAV and disk-backed SwiftData checkpoints. XCTest selected the service's inactive/background policy programmatically; this is not an OS background-admission or phone-energy experiment.

| Measurement | Baseline runs | Changed runs |
|---|---|---|
| Process CPU | 1.883%, 1.950% | 2.001%, 1.820% |
| Wall-clock reads per window | 44, 44 | 0, 0 |
| Durable checkpoints | 4, 5 | 4, 5 |
| Maximum checkpoint gap | 5.001s, 5.001s | 4.954s, 4.906s |

Process CPU was effectively unchanged. The implementation removes repeated wall-clock work while retaining source advancement and durable checkpoints. It does not demonstrate lower whole-app CPU, iPhone battery use, or physical output improvement.

## Native tests and observed playback

The first broad Debug native run executed 576 tests with eight skipped. It failed with 11 assertions across seven methods. Playback, welcome, cover-store, and font checks passed. Follow-up triage separated invalid fixtures and stale expected contracts from production behavior. The focused rerun passed all 44 native tests and three UI journeys. Its additional Photos automation failed to select a system-picker thumbnail; a repaired separate selection gate passed as recorded below. Production download behavior was unchanged apart from SDK compatibility fixes.

The series conflict fixture now supplies two eligible canonical numbered labels. Separate coverage rejects wrong-number and unsupported-label evidence. Source tests preserve explicit prior choices, including all-off, while keeping native catalogs available. Release-date presentation tests cover timestamp/date equivalence, timezone-stable written dates, year-only precision, and invalid calendar values.

Four original UI journeys passed. They exercised fresh welcome completion/replay, populated Library/player tools, catalog recording/save state, and Profile context. The player journey continued actual native playback across six seconds at Home and restored the paused position after relaunch. This establishes the observed simulator journey, not locked-phone reliability or physical audible output.

The repaired selected-photo journey passed separately: one test, zero failures in `cover-selected-final.xcresult`, followed by the final settled-Library recheck in `final-cover-settled.xcresult` (one passed). It selected an original three-band QA image through the real Photos picker and verified the override in player, Library, and paused relaunch. The first failure was the automation target for a non-hittable system-picker image; the repaired test tapped its runtime frame. The generated image was added only to the dedicated simulator. The restored-player capture was inspected and shows the selected artwork. The genuine dark-only journey also passed separately: one test, zero failures in `dark-final.xcresult`, followed by `final-dark-static.xcresult` (one passed) after the scoped static-firefly correction.

## Rendered review

Normal-text complete-screen fixtures cover fresh welcome, populated Library, saved/catalog details, speed/chapters, source rows, Profile, and cover-selection context. The first catalog capture exposed a raw ISO release timestamp wrapping a lone `Z`; display-only human date formatting fixed that defect without altering recording metadata. Final light captures were rechecked and accepted.

The first images named dark were actually light and are invalid dark evidence. They are superseded by `captures-final/fixture-profile-top-dark.png` and `fixture-profile-pond-dark.png`; both complete-screen images were inspected and show dark system surfaces and the dark pond context. The last correction adds six small static firefly glows in dark Profile only, with no idle animation timer. The final dark-only test passed in 12.1 seconds; the settled selected-photo/Library test passed in 37.3 seconds. `captures-final/manifest.json` records 19 complete-screen captures with their source result IDs. The final pond image shows all six; the settled Library capture shows the selected cover in its shelf and mini player. This is a native performance adaptation, not animated-firefly parity. Fixture catalog/source data is not a live-provider verification. A two-contributor long-name layout was not visually exercised. Companion gameplay remains compile-only for this handoff; the user owns extended gameplay validation.

## Limits and request adherence

The selected native changes preserve existing-library, account, audio, and history boundaries. Backup recovery and mutations, Audiobookshelf, protected-HQ Audible acquisition, Android/website changes, and release/distribution were excluded. No new Audible size-preflight API was added; unavailable size stays explicit. No physical iPhone, Bluetooth, sensor, live paid-provider, or public-release claim is made.

Functional verdict: bounded native tests and the four original simulator journeys passed, subject to the initial broad-run failures and focused rerun accounting above. Visual verdict: final light fixtures, genuine dark Profile with six static glows, and selected-photo rendering/relaunch accepted. Request adherence: selected native scope implemented with the stated exclusions; remaining verification limits remain explicit.
