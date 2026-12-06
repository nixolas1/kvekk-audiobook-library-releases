# v0.11.0 listener redesign verification

Verified 21 October 2026 for versionCode 24, from the source tagged `v0.11.0`. The design and work split were written before implementation in [listener redesign](listener-redesign.md); ChatGPT workers handled details/playback and Claude Code Sonnet handled OLED plus a bounded series-action review. The coordinator integrated, built, tested and published.

## Checks

- 667 JVM tests passed, including matching/recording integrity, next-series ambiguity/gaps, series scope, pause schedules, decoder-settling tolerance and completion predicates.
- 10 targeted Android instrumentation tests passed on `MyAudiobooks_API36`, arm64, Android API 36, serial `emulator-5554`, using isolated `app.mybooks.redesignqa` / `.test` packages. The real `app.mybooks` was not replaced, uninstalled or cleared.
- Device checks covered empty OLED library (pure-black pixel assertion), populated series shelves, long press, file deletion retaining imported originals/book/history, series removal, scroll-resistant details, author links, compact source facts, automatically loaded next-series, configurable rewind, actual Media3 pause/resume/automatic rewind and final completion opening Finished details once. Journal lifetime tests rejected delayed writes after removal and allowed deliberate same-ID restoration.
- An isolated in-place versionCode 23 → 24 QA update preserved a saved book, finished status, position, series follow and preferences; the preferences remained byte-for-byte identical before app launch.
- Debug assembly/lint and signed release assembly/lint passed. `scripts/build_release.py` reran JVM tests, verified the established certificate and package, and checked universal/arm64 native architectures. All 24 Python release/tooling tests passed.
- Inspected settled device screenshots of fresh/series/book/source/history/settings/finished layouts. The player heading is removed. A 7 ms real Media3 pause-settling difference reproduced a rejected rewind; the final fix accepts at most 250 ms while retaining identity/seek safeguards, with accepted/rejected boundary tests.

## Tested artifacts

Device instrumentation used the debug QA variant of this source at version 0.11.0. Signed release artifacts were independently built and validated (not installed over the user's app):

```
52857da6d0afb64bfe3a3fdc84e61d4b0e76f4c8c7cc4e1d5dea3a8f36b92edd  MyAudiobooks-v0.11.0.apk
3e5591a2c9cd6751d7a0bd502715808e05c342a1a7c14024250071a197edd792  MyAudiobooks-v0.11.0-arm64-v8a.apk

```

The GitHub tag workflow rebuilds and publishes its own immutable APKs and checksum file; release downloads should be checked against that published `SHA256SUMS`.

## Limits

These checks do not establish live signed-in Audible/ABB downloads, cross-provider catalog completeness, physical-phone gestures/audio routing, headset hardware, long overnight battery behavior, or API 26 compatibility. Automatic lookup uses existing provider deadlines and may show partial results; next-in-series refuses missing or ambiguous numbered positions.

The local action journal retains 2,000 events and is not yet in portable backups. Existing Off rewind choices remain Off. Normal data-preserving signed-update certificate validation passed; the executed data-retention upgrade was the isolated QA variant.
