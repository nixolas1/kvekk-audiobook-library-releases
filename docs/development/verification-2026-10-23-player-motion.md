# Player motion and library efficiency — 23 October 2026

## Tested source and environment

Android baseline: `7a809e9` (v0.12.10 / 41). Integrated implementation source: `0a4109c`. The comparison build used style A; the user subsequently selected C (16 dp lift plus fade). Final selected-style/version source: `7583c43` (v0.12.11 / 42). The comparison preceded the signed release gate recorded below.

The tested isolated QA APK (`app.mybooks.redesignqa`) SHA-256 is `ea51bd2700dc861bd115dd2ffe087f1bcac3ba65d3bd6eceebd8c3975241581b`. It was built with the temporary, validated application-ID override in `/tmp/mini-player-20261023/qa.init.gradle`. The real `app.mybooks` package was not replaced, cleared or uninstalled.

Environment: existing MyAudiobooks API36 emulator, serial `emulator-5554`, 1080×2400, density 420. These are debug emulator observations, not physical-phone frame-rate or battery measurements. Native recordings use a real `MainActivity` and wall-clock pointer/Back events; the Compose test clock does not accelerate them. The fixture has 2,000 metadata books across 140 series plus one two-file playable book with local artwork/audio.

## Observed timing

Times below run from the harness request to the relevant accessibility node becoming available. They include input dispatch and accessibility observation, so they are not exact animation/frame durations.

| Tree | Cold activity launch → player accessible | Minimize request → Library mini accessible |
|---|---:|---:|
| Baseline, Library reconstructed at exit | 1,231 ms | 1,404 ms |
| Retained Library with synchronous projection, repeat | 2,540 ms | 421 ms |
| Retained Library with off-main projection | 1,571 ms | 385 ms |
| Final header correction, same 2,000-book repeat | 1,390 ms | 452 ms |

The first post-install retained/synchronous run took 4,940 ms to expose the player; installation/JIT warm-up makes that run unsuitable as a clean cold comparison. The repeated numbers motivated moving the entire Library projection off the UI thread. Remaining cold variance is reported rather than claimed eliminated.

Central-screen frame comparison on the baseline recording remained unchanged for about 1.067 seconds after the nominal minimize request. The final recording was already changing near that request marker, consistent with removing the visible freeze. Screenrecord start/encoder alignment is uncertain by roughly 100 ms; this is not a claim of zero input latency.

The system animator scale zero native run passed open/minimize/reopen/Back, with 189 ms request-to-Library observation and no manual animation delay. The prior absent animator setting was restored afterward.

## Checks and rendered review

- QA compile: `assembleDebug` and `assembleDebugAndroidTest` passed sequentially.
- Focused JVM gate: 21 tests passed across `PlayerEntranceGateTest`, `LibraryProjectionTest`, `LibraryShelvesTest`, `LibrarySourceFilterTest` and `LibraryOrderingTest`. A final focused recheck of the two entrance identity tests passed after the test cleanup. The 5,000-input-book JVM projection diagnostic reported 49.4 ms; this is a diagnostic, not device performance proof.
- Eight integrated device tests passed: all four `LibraryHeaderTest` cases (empty/populated, source toggles, search/download state and removal), paused restoration/minimize/open/Back/actual playback progress/pause, normal/enlarged artwork, and background UI polling.
- The background fixture observes real Media3 advancement through a second controller while the inactive UI position remains fixed for 1.2 seconds; foreground refresh catches up immediately. Paused position remains stable over 700 ms and a paused seek still updates. This establishes eliminated UI polling work and continued playback, not a battery-runtime percentage.
- Three actual native A/B/C captures passed on the same 2,000-book fixture. A uses fade plus .97→1 scale; B uses fade only; C uses a 16 dp lift plus fade. All share a title-first sequence, time/secondary fades and paired outward seek/skip movement. Main play has no inner entrance transform. Reopening the same book does not repeat the inner sequence; selection/session identity is covered by the focused gate tests.
- Fresh-eye review accepted the title hierarchy and recommended A. A late chapter-label shift was corrected by reserving one 48 dp metadata slot; extracted final frames keep that slot stable from first visible content through the settled frame. Obscured Library semantics are absent in the existing full-player checks; Back, retained-screen pointer guards and keyboard preview guards remain in place. Physical keyboard/TalkBack hardware behavior was not separately measured.

## Evidence

Persistent media lives under `~/.codex/visualizations/2026/10/23/01a169b5-07b5-75e2-8017-b07a638bbca2/`: `player-entrance-A.mp4`, `player-entrance-B.mp4`, `player-entrance-C.mp4` (1.5-second native style comparisons), `player-large-before.mp4`, `player-motion-final-raw.mp4` and `player-minimize-after.mp4`. Style comparisons predate the final chapter-slot/projection correction; the final raw/minimize captures verify the integrated tree.

Verbose build/test logs, request markers and extracted frame contacts remain outside Git under `/tmp/mini-player-20261023/`. No generated APK, recording, credential or temporary Gradle override is tracked.

## Selected C release gate

The user selected C; the production default is `PlayerCoverEntrance.LIFT` (16 dp lift plus fade). No other entrance timing or performance behavior changed from the accepted native captures and header correction.

On source commit `7583c43`, `python3 scripts/build_release.py` passed once: 805 JVM tests, zero failures/errors, two skipped; release lint; signed universal/arm64 APK packaging; certificate and native-architecture verification. The build took 1 min 57 s. The selected default was checked directly in `PlaybackMotion.kt`; the existing actual native C capture supplies the style evidence. No redundant native large-library run was added for this selector-only change.

Local signed artifact identities:

- `dist/MyAudiobooks-v0.12.11.apk`, versionCode 42, SHA-256 `762a6a8d1f288f2278a3d2e2c0688fa7961da0df85e1efd13b2d73f618179edd`.
- `dist/MyAudiobooks-v0.12.11-arm64-v8a.apk`, versionCode 42, SHA-256 `860b09d37ac0c1f1b9311dcd717953c46b79e707ca50774e861c797151046cdd`.

Release logs remain outside Git at `/tmp/mini-player-20261023/release-motion.log`. Hosted publication is a separate CI result and is not established by these local checks.
