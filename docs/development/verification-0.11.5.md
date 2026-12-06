# Clickable library series verification — v0.11.5

Tested on 21 October 2026 against the source tagged `v0.11.5`, versionCode 29. Sources were frozen before final builds. Current behavior lives in [library care](library-care.md).

- Manual QA on API 36 arm64 `MyAudiobooks_API36` / `emulator-5554`: tapped a seeded “The Journey” library heading and observed the series catalog with both books in numbered order and Follow series. Returning to Library retained its shelf display and sort. Standalone books remained a non-clickable heading; the series options menu remained a separate control.
- Three existing Android checks passed: both `LibraryHeaderTest` cases (fresh/populated library and filter/search/display navigation) and `ListenerRedesignTest.seriesActionsKeepImportedOriginalsAndHistoryUntilLibraryRemoval`.
- All 706 JVM tests and release lint passed through `scripts/build_release.py`; signed universal and arm64 APKs passed package/version, certificate and architecture checks.
- Only isolated `app.mybooks.redesignqa` and its test package were installed and seeded. Both were removed after verification; the real app was untouched. This run did not test physical-phone installation or provider search results.

Task-local logs and fixture setup are under `/tmp/myaudiobooks-series-title/`. [Release](https://github.com/nixolas1/myaudiobooks/releases/tag/v0.11.5).
