# FFmpegKit 6.0.4 Kvekk audio corresponding sources

This archive accompanies Kvekk's audio-focused FFmpeg libraries. Original app code has its separate license. `FFMPEG-DISTRIBUTION.txt` grants permission to repackage/relink application object code and debug modified LGPL portions.

## Contents and identity

`source-lock.json` pins the checked-in custom AAR, its original upstream parent, every source archive, native library and build recipe. `native-sha256.json` records all 20 AAR native libraries across arm64-v8a and x86_64. The recipe replaces seven FFmpeg libraries per ABI. Every other parent AAR member, including Java wrapper classes, consumer rules, resources, FFmpegKit JNI wrappers and its C++ runtime, remains byte-identical; the lock records those preserved member hashes. The parent AAR is `dev.ffmpegkit-maintained:ffmpeg:6.0.4`, SHA-256 `dc8cab0b42bf26f7035345145a2f4a6388fdbad4f1f9fcdaf545465595303044`.

The parent source is `ffmpegkit-maintained/ffmpeg`, tag `v6.0.4-lts-android`, commit `093636898e2c8db3afc04d5cbec6e4d5fd629269`. Included archives contain its complete tagged repository, FFmpeg `n6.1.6`, Speex `Speex-1.2.1`, and the other original dependency sources. The audio variant retains FFmpeg's built-in audio decoders, external Speex, AAC/PCM encoding, local file/pipe/SAF access, probing and chapter/container operations. It omits video decoders and external video codec libraries, and limits output muxers to MP4, iPod/M4B, MOV, null and hash. Input demuxers, parsers and audio decoders remain available. The exact configuration and feature checks live in `build_ffmpeg_audio_candidate.py`.

The recipe applies both bundled FFmpeg security patches, the parent's thread-local log-level change and its Android SAF adaptations. It builds LGPLv3 shared libraries without GPL/nonfree configuration. Its checks require 16 KB ELF load alignment and resolution of every original FFmpegKit wrapper import against the resulting FFmpeg libraries.

## Rebuild

Use macOS or Linux with Python 3.11+, Git, make, pkg-config, autoconf/automake/libtool, nasm for x86_64, and Android NDK r27c `27.2.12479018`. Toolchains are obtained separately under their own terms. The recipe requires a new scratch directory outside the source checkout and accepts only the locked parent AAR. Obtain that AAR from `upstreamAarUrl` in the lock and verify `parentAarSha256` before use.

From this source archive's root, run:

```sh
python3 scripts/build_ffmpeg_audio_candidate.py \
  --lock source-lock.json --scratch /tmp/kvekk-ffmpeg-rebuild \
  --cache /tmp/kvekk-ffmpeg-source-cache \
  --aar /path/to/original-ffmpeg-6.0.4.aar --ndk /path/to/android-ndk-r27c
```

Populate the cache with the included `archives/` files first. `--fetch` can obtain missing archives from the immutable commits in the lock, with mandatory SHA-256 validation. The recipe includes exact compilation settings and produces both ABI libraries, a wrapped AAR, configuration logs and a manifest. No private app checkout is required. The checked-in recipe is byte-identical to the recipe used to build the final native candidate. Bit-for-bit native rebuild reproducibility has not been established.

## Release source assembly

The application repository checks in the compact AAR, so a fresh checkout does not require native compilation. `scripts/build_ffmpeg_source_bundle.py` verifies its AAR/native/recipe hashes and each source archive before deterministic packaging. The saved deployment pipeline assembles this archive locally, fetches only missing hash-pinned source inputs, verifies the configured archive SHA-256, then compares the archive lock and each native library with both signed APKs. No unpublished source-archive URL is needed. The app's merged C++ runtime is checked separately against the explicit hashes in deployment defaults.

## Replace libraries and relink

For ABI-compatible changes, rebuild the shared libraries and replace matching `lib/<abi>/*.so` entries in a copy of the release APK. Keep each architecture's libraries together. Wrapper source is included in the FFmpegKit archive; wrapper changes require its Android Java build and replacement DEX classes. The distributed bytecode can be disassembled and reassembled with tools such as apktool. Native replacement/relinking of the distributed application has not been verified by these source-assembly checks.

Remove obsolete signatures, align with Android SDK `zipalign`, and sign with your own key using `apksigner`. Production signing material is neither supplied nor needed. A differently signed APK cannot update the production installation. Use a disposable device or a separately repackaged application ID, preserving the user's library and original audio.

The explicit LGPL modification/debugging permission is in `FFMPEG-DISTRIBUTION.txt`. Read the included license texts for their complete terms. This package records source and build provenance; it does not claim a legal audit or device validation of arbitrary replacements.
