# Library header verification — v0.11.4

Tested on 21 October 2026. Source is the commit tagged `v0.11.4`, versionCode 28. Application/test sources were frozen for the final builds; this evidence record was added afterward. Current behavior lives in [library care](library-care.md); design lives in [listener redesign](listener-redesign.md).

## Verified

- All 706 JVM tests and 24 Python release-tool tests passed.
- All 12 targeted Android tests passed: `LibraryHeaderTest` and `ListenerRedesignTest`. They cover fresh and populated libraries, search, filters, Downloads round trips, sort/display selection, series actions, book details and actual playback/history fixtures.
- Both header tests passed again at Android font scale 1.5. Normal and enlarged screenshots were inspected in OLED black theme, including the empty state. The header has a bold title, search/options actions, one scrolling filter strip and a separate sort/display row. Chips retain visible surfaces against black, and enlarged text wraps without clipping the header controls. Font scale was restored to 1.0.
- Search text and the selected library filter survive a trip to Downloads. Closing search clears its query; opening search from Downloads returns to the library. Import remains accessible in an empty library.
- `scripts/build_release.py` passed JVM tests and release lint and verified signed universal/arm64 APKs, package/version, architectures and the established certificate.
- QA used only `app.mybooks.redesignqa` and its test package on API 36 arm64 `MyAudiobooks_API36` / `emulator-5554`. Both QA packages were removed afterward. The real `app.mybooks` installation remains installed and was not modified.

Sonnet implemented the bounded header instrumentation tests; a ChatGPT subagent reviewed state handling and integration. The coordinator inspected the tests, rendered screens and release artifacts.

Task-local evidence is in `/tmp/myaudiobooks-library-header/`: build/release logs, `device-tests.log`, `large-font-tests.log`, screenshots, Python results and the Sonnet brief/report. Temporary evidence may be removed later.

## Limits

Visual and interaction verification used deterministic local fixtures on the emulator. Physical-phone installation and provider downloads were not exercised in this run. Playback behavior was not changed.

[Release](https://github.com/nixolas1/myaudiobooks/releases/tag/v0.11.4). Hosted binaries must be checked against their published checksums and the established certificate; CI and local APKs may differ byte-for-byte.
