# v0.8.1 UX verification — 2026-10-18

Implementation commit: `37b742dc5a0f984237db8781c8df8d959ce92243` (v0.8.1, versionCode 13). Includes the preceding unpublished player-sheet and discovery-retention changes. The final release tag may include this documentation-only follow-up.

## Checks

- 559 JVM tests and 15 Python release-tooling tests passed.
- `scripts/build_release.py` passed JVM tests, release lint, signing/certificate checks, package/version checks, and native-architecture verification for universal and arm64 APKs.
- 34 instrumentation scenarios passed on API 36 arm64 `MyAudiobooks_API36`, serial `emulator-5554`, using only isolated `app.mybooks.discoveryqa` and `app.mybooks.discoveryqa.test` packages. The initial screenshot attempt conflicted with Argent's accessibility service; after stopping that device's tooling service, the full run passed.
- Discovery coverage includes an empty fresh install, existing library and series fixtures, hide/undo, tab changes, old suggestions during a blocked refresh, cached targets beyond the initial 12 checks, empty refresh retention, partial-result persistence after closing/reopening a database, cache scope, expiry and cancellation. Fake catalogs make these deterministic; they do not certify all live providers.
- Player coverage uses real WAV audio and Media3: advancing playback, speed gestures and accessibility adjustment, starting/updating/snoozing/cancelling sleep timers, speed restoration after sleep mode, preferences/time-display access, and dismissal/reopening. Mini-player checks verify loaded image pixels and separate open/pause actions.
- Light and dark screenshots reviewed. A full-screen settings test capture caught a window transition; the stable signed-app settings screen was inspected separately through Argent.

QA artifacts were built before the version-only bump, with the same Kotlin sources/tests as the implementation commit. Kotlin source/test snapshot SHA-256: `2ee3082a0f8f658cb4dc5da1686ddd5092f3df7bc9a0fc0332d71fba345c0098` (sorted main/androidTest Kotlin paths, each path and content separated by NUL bytes).

| Tested local artifact | SHA-256 |
|---|---|
| QA app | `466dd92e576e8492d4270eee11f418495c476250aab216d2da4f1d8d4d27474a` |
| QA tests | `f9e918bd793b732912bd276cfd225d838c593e2887ed31cf5d70a154f6caa940` |
| Signed universal | `cd80c0d70bdc1d0006ee1479f82e0afd7e0dc46884e1053b6ab73d124c5395be` |
| Signed arm64 | `ac9f13e659577b362d47fff836c8829af5c935c9320cfa970bb1530edf3d2057` |

## Existing installation

The installed `app.mybooks` v0.8.0 certificate matched the project's release certificate before installing the signed local arm64 v0.8.1 APK with `adb install -r`. No uninstall or data clearing occurred. Library count remained **316 books**, dark theme and sorting remained, and an existing download opened and advanced playback before being paused. Player settings, sleep slider, cover progress and the mini-player cover were inspected in the signed app. Discover showed real saved suggestions while refreshing, then showed them again after process restart. Some live catalogs still reported failures; saved results remained visible.

Playback was left stopped/paused. Task-owned QA packages were removed after verification. No new paid-provider download, physical-phone installation, or audible-speaker test was performed. CI builds published artifacts independently; their checksums are in the release's `SHA256SUMS`.

Logs, temporary worker brief and screenshots: `/tmp/mybooks-ux-20261018`. The focused persistence-test update was delegated through Claude Code CLI Sonnet, reviewed by the coordinator, and included in the passing device run.
