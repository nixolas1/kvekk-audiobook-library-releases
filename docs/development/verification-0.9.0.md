# v0.9.0 series-picks verification — 2026-10-18

Implementation commit: `509a3554f090b4a5d1f009ef141ba731b675ce11` (v0.9.0, versionCode 14). The release tag also includes this documentation-only evidence update.

## Checks

- **581 JVM tests** passed, including 20 new series scoring/identity scenarios and two upstream-format import scenarios. **15 Python release-tooling tests** passed.
- Debug assembly, Android test assembly and debug lint passed. `scripts/build_release.py` passed JVM tests, release lint, universal/arm64 assembly, certificate, package/version and native-architecture checks.
- **18 instrumentation scenarios** passed on API 36 arm64 `MyAudiobooks_API36`, serial `emulator-5554`, against isolated `app.mybooks.seriesqa` and `app.mybooks.seriesqa.test`: five new series-picks tests, eight AppSmokeTest scenarios (including real fixture playback), three DiscoverUpdatesTest scenarios and two DiscoverScrollTest scenarios (including 1,000-book fixtures).
- New device coverage includes a fresh first-use prompt requiring explicit catalog loading; S/F replacement and removal; recommendation explanations and exclusions; completion filter and its qualification; exact existing-library callback; source-search callback; and preference persistence through repository recreation. The new series-library Play check is a callback/identity check, not itself proof of playback. Existing AppSmokeTest scenarios separately exercised playback.
- Light/dark UI captures inspected. The signed app was browsed with Argent. Its Android accessibility tree occasionally lagged the screenshot; restarting only that device's tooling services refreshed it. An initial UI wait timed out on this stale tree although the catalog had already loaded successfully.

## Full catalog and offline behavior

Explicit first-use download succeeded in QA and the signed app from the pinned upstream commit. SHA-256 validation and parsing accepted 3,516 distinct series/standalone identities and 909 community lists. The private reduced JSON cache measured 1,565,359 bytes. Ranking Cradle S in QA changed recommendations and displayed shared-tag explanations. Find audiobooks opened native Discover with the chosen title (Beware of Chicken).

After the regression fixtures, the already-downloaded QA cache was restored to that same QA package. With both Wi-Fi and mobile data disabled, a process restart reopened the retained Cradle ranking and explained recommendations from disk. Both network settings were restored to their recorded enabled states. The signed app's library matches included He Who Fights with Monsters (12 saved books) and Defiance of the Fall (15). No test tiers were assigned in the real app.

## Existing installation and artifacts

Before installation, verified the current device, APK package/version and that the installed v0.8.1 and new local arm64 v0.9.0 APKs matched the established release signing certificate. Installed using `adb install -r`, without uninstalling or clearing data. **316 books** remained before and after; dark theme and newest-added sorting remained. Existing sign-ins/folder grants were left in place; no account recovery or folder selection was performed.

| Tested local artifact | SHA-256 |
|---|---|
| Final QA app | `beae9ade000bc7fe7786cd24c04dcde6ebd27fee89f33a25ce9aab07b9c22edc` |
| QA tests | `c3160aca3064e85b7ac3c354775ded18e361cf453f68c24285c17d2d83b4a7bf` |
| Signed universal | `1cf504e331ca0a254dd4f0b8e0d71870f4d40349f956a7969eeb68ab47d4bf9a` |
| Signed arm64 | `b5f17f2ee124d0c2b2f922c6066f3a1396f96f293d1ef3691cef3db18fb29936` |

CI builds release artifacts independently; published hashes are recorded in the release's `SHA256SUMS`. This turn did not verify a physical-phone install, new paid-provider download, audible speakers, or every upstream tag/status. Catalog details are estimates from the dated snapshot, not current availability guarantees.

The upstream audit and focused scoring tests were delegated to Claude Code CLI Sonnet, reviewed and integrated by the coordinator. Scratch briefs, logs, APK baseline and screenshots are in `/tmp/myaudiobooks-loot-table`. Task-owned QA packages are removed during final cleanup; the real app remains installed with playback stopped/paused.
