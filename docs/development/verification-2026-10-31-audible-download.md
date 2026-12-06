# Audible download and Cast feedback — 2026-10-31

Historical source snapshot: `codex/recovery-main-pending-20261101` (`cbe0502`), based on `f041f70`. This report records the earlier artifact and checks below, not the current release. During checkout consolidation on2026-11-01, only its Audible preflight/progress/duplicate-preparation batch was integrated atop `3baab43`; the old Cast/cover variants were superseded by the released implementations and were not merged. Current consolidation checks:48 focused JVM tests passed and app/instrumentation Kotlin compilation passed; no new device run, app version, tag or publication.

## Listener outcome

Saved-book and catalog Audible actions show the `HQ · DRM` tag when Enhanced audio is preferred (standard `HQ preferred` otherwise), provider metadata size estimate or explicit unknown size, and the recording's live transfer state. Preparation blocks duplicate requests. Successful enqueue exposes Library → Downloads and closes the covering detail sheets; preparation/sign-in/folder cancellation retains the sheet. Pre-enqueue exceptions use the existing Audio availability dialog instead of a root snackbar covered by details; cancellation propagates and preparation state always clears. Reopened details offer Downloads for current work or failure recovery.

The metadata preflight only reads `/1.0/content/{asin}/metadata`, signed for the current account, requesting `quality=High`, `content_reference`, and the selected `Adrm`/`Widevine` family. It never requests a licence, activation or audio URL. Only positive `content_size_in_bytes` for the exact ASIN and supported requested-family codec becomes an estimate. It does not copy size from another offer, calculate bytes from runtime, or promise the final fallback format/size.

Schema references: [AudibleApi metadata DTO](https://github.com/rmcrackan/AudibleApi/blob/master/AudibleApi.Common/MetadataDtoV10.generated.cs), [Audible API client endpoint documentation](https://audible.readthedocs.io/en/latest/misc/external_api.html#content). These are implementation references, not a live-provider verification claim.

## Design review

Goal: compare the recording's download preference and likely storage requirement, then start a transfer and reach its progress. Kept the established theme and compact tag/size/status/action grouping. Compared remaining in the modal after enqueue with dismissing it into Downloads; selected dismissal with live state on reopening to avoid covering transfer controls.

Normal-text component renderings cover a long title, size estimate, preparation, live progress, dark unknown size and failure. Review found a top-aligned unknown-size row and competing failed-download actions. Adopted centered row alignment and a single Open Downloads recovery action. Preserved the existing source-page link in the owned Audible card header. Blocked Cast actions now own an AlertDialog above the player instead of a covered root snackbar; eligible receiver routing and visibility remain unchanged. The corrected dark state and navigation are rechecked below.

## Cast feedback

Protected/offline audio already supplied a user-facing rejection reason, but Player routed it to the root Scaffold snackbar beneath its full-screen sheet. `CastAction` now owns a modal “Casting unavailable” explanation with the existing reason and OK dismissal. Production and fixtures tap the same stateful boundary; a blocked tap cannot open the receiver picker.

## Checks and limitations

Logs, temporary Gradle QA override, artifacts and screenshots live under `/tmp/myaudiobooks-audible-20261031/`. The QA package is `app.mybooks.redesignqa`; instrumentation package `app.mybooks.redesignqa.test`. Device: `MyAudiobooks_API36`, serial `emulator-5554`, Android text scale `1.0`.

The existing `app.mybooks` release installation was not replaced, cleared or uninstalled. Its certificate SHA-256 was `0f627b0eaef4877011b1541d58cd0090e150ae9219bf0d83240b405f62038407`; QA debug certificate SHA-256 is `54b177f07f8418ba0b4134f0e02aafb19d8732ba4a40ae53bee102def7d6fbf4`.

- Focused JVM gate: metadata ASIN/family/size validation, signed metadata-only request, Audible acquisition/AAX fallback, active-vs-historical state and offer boundaries: 80 passed, 0 skipped.
- QA app and instrumentation compile/assemble passed.
- Additional Cast/media-server/protected-offline/state JVM gate: 8 passed, 0 skipped (`cast-build-tests.log`).
- Android device cases: both Audible action fixtures passed; all 8 Cast visibility/routing/dialog/dismissal cases passed (`final-device-tests.log`). Final MainActivity journey passed after fixing fixture selectors and modal screenshot root (`final-journey-test.log`): actual saved Audible action enqueued, covering details disappeared, Downloads was selected and visible, reopening showed the failed synthetic job, and Open Downloads returned to recovery controls.
- After the device-tested APK, the final bounded preparation-error catch in `App.kt` was compiled and its focused metadata/state tests passed (6/6, `preparation-error-check.log`). That last error-routing branch was not exercised in the APK/device run; it reuses the existing Audio availability dialog.
- Device-tested QA APK SHA-256: `94216015426b6a13248141bfff5aa43879f4a618acc30718fb38456e275bf95f`; final instrumentation APK SHA-256: `362b2807605b240e6c8d229939756f3d1fe90a09cdb4463822e89b1106c3d4f7` (`SHA256SUMS`).
- Captures in the scratch `screenshots/` directory: `audible-download-estimate.png` (exact HQ · DRM tag), `audible-download-preparing.png`, `audible-download-progress.png`, corrected `audible-download-unknown-failed.png`, `audible-journey-downloads.png`, `audible-journey-reopened.png`, and `cast-blocked-{light,dark}-explanation.png`.
- Coordinator reviewed the final estimate/failure and both alert themes; corrections accepted with no remaining visual issue in those states. The populated-library navigation was verified structurally and by actual button interaction; the isolated package began without a library, and the fixture restored its own rows/preferences/registration. No separate migration or existing-user upgrade claim.
- The `audible-journey-reopened.png` bitmap captured the underlying library rather than the modal window despite selecting its semantics root. It is not visual evidence of the reopened sheet. The reopened state and Downloads action passed semantics/interaction assertions; component captures provide the inspected status layout.
- Captures saved before teardown; both task-owned QA package uninstall commands succeeded and an immediate package listing showed only real `app.mybooks`. A later read-only check found the QA app/test packages present again, with no installation performed by this worker or coordinator in between. They were left untouched because ownership of that reappearance is unknown; final QA absence is not claimed. Real `app.mybooks` remained installed. No device settings changed.

No live-account metadata/licence/transfer or audio playback was performed. The app navigation fixture uses a synthetic owned recording and deliberately incomplete registration, which fails locally; it proves enqueue/navigation/recovery, not successful provider transfer or playable audio. iOS remains pending in the parity backlog.
