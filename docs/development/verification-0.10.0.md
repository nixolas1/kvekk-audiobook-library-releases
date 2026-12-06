# v0.10.0 hardening verification — 20 October 2026

Implementation is recorded by release tag `v0.10.0` (versionCode 23), based on `16c4f8b`. The original [production audit](../research/2026-10-20-production-readiness.md) remains a historical snapshot. See [library care](library-care.md) for behavior and limitations and [contributing](../../CONTRIBUTING.md) for standalone add-ons.

## Checks performed

- 646 JVM tests passed, including backup codec validation, resume-rewind rules, metered-network changes with MockWebServer, bookmark rules, safe diagnostics, dependency notices, and the standalone template through the actual `SourcePackage.parse` installer.
- 24 Python checks passed. Both the existing five-package catalog validator and the new standalone checker passed. The placeholder template passes structural checks and fails strict publication checks, as intended. The checker is a subset; no real provider was tested through the template.
- Debug and release builds/lint passed, with zero lint errors. Existing/style/dependency/localization warnings remain; this is not a warning-free build.
- 42 distinct device checks passed across targeted runs on API 36 arm64 emulator `emulator-5554`, isolated package `app.mybooks.hardeningqa`. Included library migrations, concurrent duplicate saves, concurrent progress/audio attachment, portable backup round trip and merge, hot-progress invalidation, startup restore, listener journeys, navigation, file ownership and generated-audio playback. The final library suite was rerun after indexing restore lookups.
- The grouped player preferences test also passed at 200% font size. Inspected the dark settings panels, light About screen, fresh/empty startup cases and populated player. Enabled the emulator hole-cutout overlay and verified Now playing's drag handle below the status/cutout area; the handle bounds were y=194–205 px on the 1080×2400 display. Inspected a settled screenshot, not only a callback. Restored font scale 1.0 and disabled the temporary cutout overlay afterward.
- Created a named bookmark in the running QA player and verified it appeared at the captured position.
- Deliberately replaced only the QA database with known corrupt bytes. MainActivity showed recovery UI; the database bytes were unchanged. Used Android's document picker to export a recovery ZIP and verified its `library.db` entry exactly matched the corrupt fixture. Removed that export afterward.
- Removed only the task's QA packages. The real `app.mybooks` installation, signing identity, books, accounts and folder grants were preserved; it remained paused. No real commercial-provider downloads or account changes were performed.
- `scripts/build_release.py` built and verified universal and arm64 APKs with versionCode 23 and the established release certificate. `scripts/generate_dependency_notices.py --check` passed against the resolved release model.

## Remaining work and boundaries

No My Audiobooks account, Play distribution changes, or repository-visibility changes were introduced. GitHub Issues is enabled; the private repository still requires access. The app uses PolyForm Noncommercial 1.0.0, which is source-available rather than OSI open source. Native dependency source/provenance gaps remain explicitly listed in the offline notices (notably the FFmpeg fork and libtorrent bundle); the inventory is not a compliance certification.

No physical-device overnight/battery/thermal/Bluetooth testing, API 26 test, tablet/RTL sweep, Play pre-launch report, or measured frame-time/battery performance claim is made. The progress-table test establishes that periodic writes do not invalidate the catalog; it does not establish a physical-device performance budget. Localization extraction is incremental. Backups intentionally exclude audio, provider sign-ins, plugins, jobs and Series picks rankings. The template's endpoints and fixtures are labelled placeholders, and its agent prompt has not been tested by publishing an independently generated add-on.
