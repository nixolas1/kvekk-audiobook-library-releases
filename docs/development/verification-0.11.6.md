# Compact series shelves verification — v0.11.6

Tested on 21 October 2026 against the source tagged `v0.11.6`, versionCode 30. Sources were frozen before the final build. Current behavior lives in [library care](library-care.md).

- All 12 existing Android checks passed in `LibraryHeaderTest` and `ListenerRedesignTest`, covering fresh/populated libraries, filter/search/display navigation, series actions, book details and playback/history.
- Manual QA on API 36 arm64 `MyAudiobooks_API36` / `emulator-5554` inspected a seeded series and standalone section at normal and 150% text sizes. Shelf counts and series subtitles are absent; standalone author text remains. Saved bookmark badges, finished badges and cover Play appear correctly. The global collection count remains under the sort control.
- Tapping the cover Play button opened the player and advanced the four-second local WAV fixture. Android media-session state was PLAYING with a nonzero position; completion produced the finished badge.
- All 706 JVM tests and release lint passed through `scripts/build_release.py`; signed universal and arm64 APKs passed package/version, certificate and architecture checks.
- QA used only `app.mybooks.redesignqa` and its test package. Both were removed afterward, font scale returned to 1.0, and the real app remained installed and untouched. This run did not test physical-phone installation or provider downloads.

Task-local build/test logs and fixture setup are under `/tmp/myaudiobooks-compact-shelves/`. Screens were inspected through Argent during the session. Per the user's deployment preference, the release tag is handed off to CI without monitoring publication or checking hosted APKs. Local artifact verification does not imply hosted release completion.
