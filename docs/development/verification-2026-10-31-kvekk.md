# Kvekk branding verification — 31 October 2026

Source: implementation commits `d84d20c` through `9b8c511` on `codex/kvekk-branding`. Product sources were frozen for the build; four marketplace instrumentation copy expectations were updated before rebuilding the test APK. Initial UI checks used `2026.10.31` / code 67. The subsequently authorized Android release is `2026.10.31.1` / code 68.

## Android

- Production debug compilation passed. Manifest changes only replace the visible label with `@string/app_name`; production application ID remains `app.mybooks`.
- A task-local Gradle init script set application/test IDs to `app.mybooks.redesignqa` / `.test`. Verified both APK IDs and matching Android debug certificates before explicit QA-only installation on `emulator-5554` (`MyAudiobooks_API36`, API 36). The real `app.mybooks` installation was preserved.
- `:app:testDebugUnitTest --tests '*BackupCodec*' --tests '*InstallLink*' --tests '*Audiobookshelf*'`: **30 passed**.
- Explicit instrumentation runner: `LibraryHeaderTest#freshEmptyLibraryHeaderAndOptionsAreAccessible`, `LibraryHeaderTest#seededLibraryHeaderFiltersSearchesAndKeepsStateAcrossDownloads`, and `SourceMarketplaceProvenanceTest`: **4 passed**. The header checks exercise search, options, filtering, sort/display and Downloads return behavior; marketplace checks cover the renamed official copy.
- Instrumentation-tested QA APK at `d84d20c` SHA-256: `ff8179e28ad65870096d97443f8d59e29252ea7e0659500d8b095779a82d55b8`; test APK: `2d39ea909776717884864f8e5e0610b589ad7444d4bd3cde2827456f9bc44b58`.

Normal-text (`font_scale=1.0`) rendered captures:

- [Empty Library](verification-assets/kvekk-branding/android-library-empty.png)
- [Populated Library](verification-assets/kvekk-branding/android-library-populated.png)
- [Selected Profile](verification-assets/kvekk-branding/android-profile.png)
- [Launcher circle mask](verification-assets/kvekk-branding/android-launcher.png)

Launcher follow-up: the user requested more padding to match the original concept. Commit `c6e092c` reduces only launcher artwork scale; the final Android QA build and data-preserving QA update passed. Final APK SHA-256: `5977ecd3269a56d56188ad984feddc56e199781f445d337a5a24fbf885fa225f`. The launcher capture above was replaced with this final artifact and the coordinator approved the added breathing room. In-app mark sources/layout are unchanged, so the prior header/navigation checks remain applicable.

Optical follow-up: the user approved the final launcher-only shift of +40 canonical X / -8 canonical Y, preserving scale and generous padding. Offline Android QA compilation and QA-only update passed; the linked launcher capture now records this approved revision. QA APK SHA-256: `71954b9d7137a72a157aeb17c917885ecc6fcb082b9d220f2bb1b3e323158abc`. In-app glyph/layout remain unchanged. iOS export/vector previews were inspected; the known native build limitations below remain.

Design verdict: the angular mark remains readable beside the dominant Library title and inside the selected Profile pill; its eye and internal slit remain visible. No clipping or spacing corrections were needed after coordinator visual review. The launcher shows the short Kvekk label and an intact circle-masked glyph. The old My Audiobooks launcher entry belongs to the untouched real package. Other launcher masks and a rendered notification card were not exercised; monochrome resource presence was checked in source. These checks establish branding and navigation behavior, not playback or provider-account behavior.

## iOS

The asset catalog (including final padded AppIcon and KvekkMark) compiled under Xcode 26.5 for the named `My Audiobooks QA` simulator, `EBBB9165-34C6-4E50-B2C3-DBCD857A6B2C`. The full Debug app build is **blocked by pre-existing source errors**:

- `ios/MyAudiobooks/Downloads/DownloadContinuation.swift:212`: `BGTaskScheduler.shared.submitTaskRequest(submission.request) { error in ... }` produces “extra trailing closure passed in call” with the installed SDK.
- `ios/MyAudiobooks/UI/BookArtworkLoader.swift:78`: `let count = lock.withLock { count += 1; return self.count }` produces “cannot reference invalid declaration 'count'”.

Both files are byte-identical to `origin/main` at `f041f70755bba6d470bcb8a4705fd0e1a4752365` (`git diff origin/main -- <both paths>` is empty; exact offending lines confirmed with `git show`). They were left unchanged to keep this PR scoped to branding. **iOS runtime, empty/populated Library, Profile and installed launcher visual checks were not performed.** The exported icon was visually reviewed, but that does not establish native rendered behavior or parity.

Build preparation: the standard helper first failed against an incomplete shared temporary NativeTorrent source cache. A copied prebuilt framework then exposed stale bridge headers. Running `python3 scripts/build_ios_torrent.py --work /tmp/kvekk-branding/native-build --jobs 6` from fresh task-owned source extraction successfully rebuilt both current native slices and generated its real receipt; no receipt was fabricated. The final `xcodebuild ... -derivedDataPath /tmp/kvekk-branding/DerivedData ... build` used those frameworks and reached the baseline errors above. ProtectedAudio cache validation also passed. No personal iOS simulator storage or physical device was touched.

## Delivery

The user subsequently authorized merging and an Android release. Release gate and handoff results are recorded below; no real-device install or iOS distribution. Verbose local logs and temporary build helpers live under `/tmp/kvekk-branding`.

## Authorized Android release gate

`python3 scripts/build_release.py` passed on clean source commit `9b8c511` for `2026.10.31.1` / code 68: **983 JVM tests, 2 skipped, zero failures/errors**, release lint, package/version/ABI checks and both established-certificate checks passed. The fetched inventory included 56 stable Android tags; code 68 exceeds every known branch/tag code (maximum 67) and the reachable emulator real app code 18. No physical phone was reachable in ADB.

Both non-debuggable APKs retain package `app.mybooks` and release certificate SHA-256 `0f627b0eaef4877011b1541d58cd0090e150ae9219bf0d83240b405f62038407`. Artifacts are in ignored `dist/`:

- `MyAudiobooks-v2026.10.31.1.apk`: `8407a52f734b205e3c36f88c9995a2f4369da298f7892ef243ed787bc804a6ab`
- `MyAudiobooks-v2026.10.31.1-arm64-v8a.apk`: `19c16084042d0e4d9c340d0ecaacc6ed8bd458a1ddb0950e8195232d3b353f14`

The user authorized PR merge and Android deployment. The release tag targets the merged main tree only after equality with the verified PR branch tree is checked. After successful tag push, deployment is handed off to CI; hosted output is not monitored or claimed verified.
