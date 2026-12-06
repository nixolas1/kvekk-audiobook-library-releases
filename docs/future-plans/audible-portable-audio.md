# Portable enhanced Audible audio

Status: proposed, 2026-10-26. This records research alternatives, not an implementation commitment or a successful conversion. It is separate from [playback while downloading](audible-streaming.md).

## Goal and current boundary

Allow an authorized enhanced Audible download to become a normal portable audio file without needlessly losing quality. Keep the existing app-private route available and preserve the original download until a complete, validated replacement exists.

Today, enhanced audio uses Android MediaDrm with encrypted media and opaque persistent offline handles. A handle identifies platform-held keys for restoring playback; it is not a raw content key or an exportable decrypted file. The user's successful Empire download/listening report establishes the current playback route, not portable conversion. See the [current source guide](../development/audible-source.md#native-protected-audio) and [Android MediaDrm API](https://developer.android.com/reference/android/media/MediaDrm).

## Two research alternatives

### A. Integrate a Libation-style software pipeline

Investigate reusing or porting the relevant C# license/session and encrypted-MP4 processing components to Android, rather than trying to extract keys from the current MediaDrm handle. Libation's [CDM/session model](https://github.com/rmcrackan/Libation/blob/master/Source/AudibleUtilities/Widevine/Cdm.cs) exposes software content-key objects; its [download-options factory](https://github.com/rmcrackan/Libation/blob/master/Source/FileLiberator/DownloadOptions.Factory.cs) connects acquisition to the output pipeline. That architecture differs from our platform-owned decryption.

First assess the Kotlin/native port versus a C# runtime/library integration, dependency size, Android build/ABI support, cancellation, and long-book performance. Review [Libation's GPLv3 license](https://github.com/rmcrackan/Libation/blob/master/LICENSE) and every reused dependency before choosing a distribution/integration approach. Device registration, authorized credential provisioning, provider protocol changes and ongoing maintenance are feasibility requirements; do not bundle assumed device credentials or treat a working desktop implementation as Android compatibility proof. No raw keys, credentials or license bodies belong in logs or exported diagnostics.

### B. Decode through Android, then encode a portable file

Investigate MediaDrm/MediaCodec decoding into application-readable PCM and feeding a portable encoder, **only if the actual license, decoder and output policy permit that output**. Do not assume a secure decoder exposes readable PCM or that every device permits the same path. A blocked output is a failed feasibility gate, not a reason to bypass the platform restriction.

This route would reuse native decoding but require a complete offline conversion pipeline. It cannot preserve the original compressed xHE bitstream merely by saving decoded buffers.

## Output choices

| Output | Quality and compatibility tradeoff |
|---|---|
| Original xHE audio remuxed into M4B/MP4 | If permitted decryption/remux is feasible, retains the encoded audio without another lossy generation. Playback still requires xHE support. |
| AAC-LC in M4B | Broader compatibility, but decoding and lossy re-encoding introduce generation loss. Choose bitrate through listening/technical validation, not a claim of losslessness. |
| FLAC from decoded PCM | No additional loss relative to that decoded PCM, but much larger files; cannot recover information discarded by the original encoding. Validate chapter/container/player support. |

Libation's [format notes](https://github.com/rmcrackan/Libation/blob/master/docs/features/audio-file-formats.md) distinguish original-format output from transcoding. They are implementation research, not an Audible entitlement guarantee. Removing DRM and choosing a Cast-compatible codec are separate problems: an unprotected xHE file still may not play on a receiver. Verify actual receiver codec/container support before promising Cast.

## Feasibility gate before implementation

Use original synthetic fixtures and explicitly authorized provider material. Compare the alternatives, select one only after evidence, and retain the current route if neither passes.

- Complete-book conversion, chapters, duration, seeking and end-of-book integrity; no partial output published as ready.
- Loudness/DRC behavior, channel layout, clipping and matched listening checks; distinguish remux identity from transcoding quality.
- Pause, cancellation, resume, process death, expired access and storage exhaustion without deleting the original, leaking secrets or mixing representations.
- Measured conversion time, temporary/final storage and battery/thermal cost on representative Android devices.
- Provider grant/output-policy compatibility and device/decoder coverage, plus external-player and Cast receiver compatibility for each promised format.

Do not change existing downloads, defaults or portability claims until those gates pass. No portable enhanced conversion has been verified in Kvekk.
