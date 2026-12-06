# Audible AAXC and AAX conversion

`AudibleAudioConverter` (`app/src/main/java/app/mybooks/downloads/AudibleAudioConverter.kt`) turns a
downloaded Audible AAXC or classic AAX file into an ordinary M4B with FFmpegKit
(`dev.ffmpegkit-maintained:ffmpeg:6.0.4`, package `com.arthenica.ffmpegkit`).

The core download path is licence → encrypted temporary key cache → HTTPS → on-device FFmpeg → fully decoded M4B → chosen folder. See [current live results](../research/2026-10-17-audible-librisync.md).

## Format
AAXC is an MP4 whose major brand is `aaxc`. Each audio packet is AES-128-CBC encrypted using the
per-book key and IV; only full 16-byte blocks are encrypted, trailing bytes stay clear, and every
packet restarts from the same IV. FFmpeg's mov demuxer decrypts this when given
`-audible_key <32 hex>` and `-audible_iv <32 hex>` before `-i`.

Classic AAX uses the account activation value, exactly 8 hex characters, passed as `-activation_bytes`. It shares the same remux, cancellation and full validation pipeline. AAX and AAXC credential forms are mutually exclusive.

## Pipeline
1. Validate the appropriate key/IV or activation form; reject missing/empty input and non-MP4 downloads.
2. Remux to `<output>.<uuid>.part` with `-c:a copy -map_metadata 0 -map_chapters 0 -f ipod`
   (no re-encode, metadata and chapters kept). Arguments are passed as an array, never a shell string.
3. Decode the whole partial with `-xerror -err_detect explode -f null -` and require a non-zero
   duration. If Android MediaMetadataRetriever cannot read duration, FFprobe supplies it. This is essential: a wrong key still *remuxes* successfully (decryption yields garbage
   packets), and only decoding exposes it.
4. Rename into place. Any failure or cancellation deletes the partial; the output never exists
   unless fully validated.

Only one conversion runs at a time (global `Mutex`) because FFmpegKit log/session state is global.
Logging is `QUIET`, log redirection is off, and `clearSessions()` runs after each conversion so the
key (present in the session command) is not retained. Errors are `AudibleConversionException` with fixed
messages containing no key, IV, path, or command. `onProgress` receives the preparation step, processed media time and total duration in ms.
Callers should not log the key/IV themselves.

## Download and preparation progress

Downloads and the foreground notification identify four steps: download, prepare audio, check audio and save to library. The card percentage describes the current step; the notification bar shows progress through the four milestones. HTTPS and destination-copy progress use bytes, while preparation and checking use native FFmpeg media timestamps.

Total remaining time includes future phases only when the device has measured their throughput on completed work. Until calibration is available, the UI explicitly says the total is being estimated and labels the current-step estimate separately. Estimates reset between passes and after pause/resume. Audio preparation runs under the foreground transfer service and can continue in the background, subject to Android limits. Playback starts explicitly with Play after saving; there is no autoplay checkbox.

Full decoding still scales with the book's duration and device speed; this progress work does not shorten validation or benchmark 1 GB books. The synthetic native fixture verifies real callbacks from both passes, and UI/unit fixtures cover percentages, estimated time and step resets. The live account downloads linked above predate these progress changes.

Completed items in Library → Downloads offer Delete download. Confirmation deletes app-managed audio or its offline package, stops playback and settles related transfers, while retaining the saved book, listening history and imported originals. Failed file deletion retains the remaining links and reports the failure.

Older downloaded books remain available here after their completed queue history is trimmed. See [development verification](verification-2026-10-17-discovery-downloads.md) for the tested artifact and limitations.

## Fixture
`scripts/create-audible-fixture.py FFMPEG_BINARY` builds `app/src/androidTest/assets/audible-fixture/`
from original generated audio (two sine tones, 6 s, mono AAC-LC, two chapters): it encrypts the
audio-track samples (located via stsz/stsc/stco) with a synthetic key/IV from `fixture.json` and sets
the `aaxc` brand. Requires `pycryptodome`. It contains no Audible content or credentials. Verified
locally: the right key remuxes and decodes cleanly; the wrong key fails decoding.

Tests: `AudibleConversionTest` (convert + Media3 playback, wrong key never publishes, malformed
keys, cancellation). All 4 pass on Android 16 (API 36). Run only on a disposable emulator or test device: `./gradlew :app:connectedDebugAndroidTest` can wipe app data, so never use an emulator holding real accounts.

## Licensing
Implementation is original; the format description above was derived from observing FFmpeg's
documented `audible_key`/`audible_iv` options and behaviour. No FFmpeg source is copied. FFmpegKit
builds carry their own (LGPL/GPL depending on build) license; check the AAR variant's notices
before distribution.
