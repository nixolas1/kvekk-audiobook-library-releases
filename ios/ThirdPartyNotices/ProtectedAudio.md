# Native protected-audio preparation dependency

The preparation bridge links the official FFmpeg libraries in process. It does not invoke an executable or use FFmpegKit command sessions, argument histories, remote services, or a bundled Python/Rust CLI.

- Upstream: https://github.com/FFmpeg/FFmpeg
- Release: `n9.0.2`
- Pinned revision: `946fcce07b6dcd0331c8cc609192aeff5e1924f8`
- Source archive: https://codeload.github.com/FFmpeg/FFmpeg/tar.gz/946fcce07b6dcd0331c8cc609192aeff5e1924f8
- Archive SHA-256: `0aa2b1de2a5698b20a23e93d539a9a8e82ca0117496c5bdf05d198805f42bb3b`
- License for this configuration: LGPL 2.1 or later. GPL, nonfree and version-3-only components are disabled. The full LGPL text is bundled as `FFmpeg-LGPL-2.1.txt`; upstream copyright and license notices remain in the corresponding source.
- Packaging reference: FFmpegKitNext `v9.0.1` Apple device/simulator split. Its command wrapper is not linked. https://github.com/arthenica/ffmpeg-kit-next/tree/v9.0.1/apple

## Reproduce and relink

The designated build worker runs `python3 scripts/build_ios_protected_audio.py --jobs 4` from the repository root. Existing Xcode command-line tools/SDKs, `make`, and Python 3 are sufficient; the helper installs no global packages. It verifies the source archive, builds only arm64 iPhone and arm64 simulator slices, and emits `ios/ThirdParty/ProtectedAudio/MAFFmpeg.xcframework` with a build manifest and upstream license files. The ignored source/build cache is `ios/ThirdParty/.build/protected-audio`.

Enabled components are local-file I/O, MOV/AAX/AAXC, MPEG-TS, raw AAC, Ogg, MP3, FLAC and Matroska/WebM demuxing, AAC, Vorbis, MP3, Opus and FLAC parsing/decoding, AAC bitstream handling, sample conversion, and MP4/M4B remuxing. The separate local offline-audio bridge remuxes downloaded finite AAC stream segments to M4B, and transcodes validated Ogg Vorbis and incompatible stream parts to compressed AAC/M4B companions while preserving compressed originals. Audio passes through a bounded resampling/FIFO buffer; it does not expand a whole audiobook to PCM. Multiple finite DASH periods and HLS discontinuities are demuxed independently and joined with continuous output timestamps. The native AAC encoder is included; output bytes and estimated encoded duration are checked against available storage. HTTPS manifests and segments are fetched and checked by native Swift code; FFmpeg receives only app-owned local files. AES-128 HLS segment decryption uses the system CommonCrypto library with transient in-memory keys. No network transport, external codec library, video component or CLI executable is required. `scripts/build_ios.py` regenerates/builds the native project using this local static XCFramework. To relink a modified compatible FFmpeg build, regenerate the library slices and XCFramework at the same path, then rebuild the app from the matching app source and Xcode project configuration. Retain the dependency manifest, corresponding FFmpeg source and license texts with redistributed artifacts, together with the application build/relink materials appropriate to the selected licenses.

## Credential and validation boundary

AAX activation bytes and AAXC key/IV are transient typed inputs. They are never stored in the queue ledger, task descriptions, portable backups or diagnostic messages. The C bridge sets demuxer options directly and suppresses FFmpeg diagnostic logging. Successful remux is followed by native full audio decoding and duration verification before generation-guarded library attachment. Cancellation or failure removes only the app-owned temporary output and preserves the input and existing library audio.

Synthetic fixtures exercise our own generated AAC tone and test credentials. They do not establish compatibility with a real Audible account, every AAC profile, or every protected recording variant; those require separately identified evidence.
