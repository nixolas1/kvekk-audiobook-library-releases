# Version 0.1 verification — 2026-10-15

This records the initial build. The newer account-source implementation is covered in [version 0.2 verification](provider-verification.md).

## Build and automated checks

Commands completed successfully with JDK 17 and Android SDK 36:

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
./gradlew :app:connectedDebugAndroidTest
```

- 109 JVM tests passed, with no failures or errors.
- Android lint: zero errors, 36 warnings. Warnings include available dependency updates, optional KTX suggestions, storage allocation guidance, backup configuration, and the exported media service. No lint baseline suppresses errors.
- Eight instrumentation tests passed on each of Android 14 (API 34, Pixel_6_API_34) and Android 16 (API 36, MyAudiobooks_API36), both arm64 emulators.
- Device tests cover navigation, original-file preservation, real playback/progress, idempotent download attachment with history retained, revoked folder access, native torrent binding/file verification/resume data, and HLS/DASH playback after the fixture server shuts down.

APK: `app/build/outputs/apk/debug/app-debug.apk`, version 0.1.0, debug signed, arm64-v8a and x86_64, minimum API 26. Android 8 compatibility is declared and statically checked; runtime checks were on Android 14 and 16.

## Manual checks

- Live AudiobookDB title search for “Dungeon Crawler Carl” returned catalog results in the Android app.
- Selected an Audiobooks folder using Android's Storage Access Framework picker.
- Downloaded a public sample through the full HTTPS download UI. Verified the ordinary Ogg file existed in the selected folder with the expected 22,512-byte size. Removed this test file after verification.
- Installed `examples/sources/librivox-archive.source.json` using the Android file picker and domain preview. The installed source survived a force-stop and relaunch.
- Inspected the actual library, discovery, download, settings, and source screens. Final library/source screenshots are in `screenshots/`.

## Limits

No real torrent swarm transfer was exercised: native tests verify a generated torrent against an existing local fixture, and queue tests use a controlled torrent engine. Physical shake gestures, EQ output, overnight sleep behavior, long background transfers, battery restrictions, and 16 KB memory-page devices still need testing. HLS/DASH checks use short, unprotected VOD fixtures; portable export and DRM licenses are unsupported.

No Audible, AudiobookBay, TorBox, paid-store, Libby, or Deichman account integration is implemented. Existing catalogs provide metadata, not access to paid audio. Recommendation ranking currently uses follows over search candidates; it is not a complete personalized discovery feed.

## Parallel implementation

Claude CLI with `-p --model claude-sonnet-5-5` was used for two parallel implementation tasks (sources/recommendations and core downloads), followed by a separate code review. The main agent integrated changes and ran the reported checks.
