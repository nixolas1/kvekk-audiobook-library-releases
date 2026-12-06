# v0.12.17 — Now Playing casting

Source: release commit tagged `v0.12.17`, based on `2af7a50`. Android version 0.12.17 (48), package `app.mybooks`. No iOS product source or shared-core contract changed; the iOS delta is [IOS-CAST-20261025](ios-parity-backlog.md#ios-cast-20261025--now-playing-casting-from-downloaded-files).

## Listener behavior

Now Playing shows a cast control left of Listening history only while a Google Cast device is discoverable or connected. It opens a **Play on** sheet listing devices, a searching/connecting state, and **Stop casting** with a note that equalizer/sound effects stay on the phone. Connecting moves the current book, track, position and play state to the receiver (Default Media Receiver via Media3 `CastPlayer`); a paused book loads paused. Downloaded/imported files are served from the phone over the LAN by a token-guarded, range-capable HTTP server that exposes only registered tracks and cover art. Chapters, history, progress, sleep timer and speed keep working. Ending or losing the session returns playback to the phone paused at the receiver's last reported position.

## Actual checks

- `CastMediaServerTest` (JVM): byte-range parsing and MIME mapping — passed.
- `CastMediaServerDeviceTest` on `MyAudiobooks_API36` / `emulator-5554` with isolated `app.mybooks.redesignqa` packages — 1 test passed (full and ranged fetch over the emulator LAN address, 416, wrong token/unknown key 404, three abrupt client disconnects followed by a full fetch). Task packages were removed by the run; the emulator's `app.mybooks` was untouched.
- `python3 scripts/build_release.py` on the final source tree — exit 0; **825 JVM tests (2 skipped), 0 failures, 0 errors**, release lint passed, universal (`8a83fca4…`) and arm64 (`422b1f69…`) APKs signed with the expected release certificate.
- Physical: the arm64 release APK installed with `adb install -r` over release-signed 0.12.16 (certificate `0f627b0e…` matched) on a Pixel 10 Pro, casting a local M4B to a Samsung Q935D soundbar. Observed: cast icon only with the device present; device sheet; paused handover stays paused; playing handover continues at the same position with embedded chapter 40 shown; Back 20 s seek; system volume panel controls Cast volume; Stop casting returns to paused phone playback at the same position; progress persisted across restarts.

Defects found and fixed during the physical pass: a receiver connection reset crashed the app from the server worker (now contained per request, covered by the device test); the cast playlist exposed LAN URLs so chapters fell back to a whole-file "Chapter 1" (receiver items now map back to library items); the player briefly showed its empty state before the receiver confirmed its queue (the phone's stopped book is shown meanwhile).

Limitations: equalizer/sound effects and pitch apply only locally; receiver speed is limited to 0.5–2×; remote stream-only tracks pass their source URL and can fail if it needs credentials; normal-text visual inspection only.

## Delivery

A successful `v0.12.17` tag push means **deployment handed off; hosted result not checked**.
