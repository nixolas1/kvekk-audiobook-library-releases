# Audible playback while downloading

Status: proposed, 2026-10-22. Baseline: `3feb01f` (v0.12.5 source). Streaming is not implemented.

## Goal and boundaries

Start listening during the encrypted download, once the index and a small audio buffer are available. Keep the implementation compact and loosely coupled to the rest of the app. Start with AAXC; retain the existing complete-download path for unsupported titles and legacy AAX.

Create one isolated `audiblestream` module/package. It owns protected-stream parsing, packet decryption, buffering and an encrypted cache. It must not depend on Compose, Room, library models, download UI or app navigation. Reuse existing Media3 playback, audio controls and notifications; do not introduce a second player or a local HTTP server unless the feasibility experiment proves it necessary.

## Small integration surface

Names below are illustrative, not existing APIs:

| Interface | Responsibility |
|---|---|
| `LicenseProvider.resolve(recordingId)` | Supplies/refreshes the authorized URL and decryption material through the existing source/secret-store adapter. Never place secrets in playback URIs or logs. |
| `ProtectedStreams.open(recordingId): Session` | Opens an opaque session. Its `mediaSource` plugs into the existing Media3 player; a small `StateFlow` exposes buffering, received bytes, completion and errors. |
| `Session.setDownloadEnabled(Boolean)` / `close()` | Controls full-book prefetch independently of playback. Pausing prefetch still permits reads needed for explicit playback. Closing releases playback ownership. |
| `Session.acquireCompletedInput()` | Returns a closeable handle to a complete, seekable encrypted file and its matching protected material for the existing conversion/export path. Unavailable before completion. |

Keep concrete adapters at the app boundary. One cache/download owner serves both playback and prefetch; do not run the current HTTP downloader in parallel against the same book. Active readers and export handles prevent cleanup until released. Removing a download explicitly stops its session before deletion.

## Implementation phases

1. **Prove early playback before committing to an engine.** Use a throttled synthetic AAXC source with both front and tail MP4 indexes. Verify first audible playback while download is incomplete, uncached seeking, stalls and reconnection. Check representative authorized Audible URLs for range support and index placement. Inspect AAXClean's non-seekable handling; it does not by itself prove early playback. Stop or fall back when tail metadata cannot be fetched early.
2. **Choose one implementation behind the session interface.** First experiment with existing FFmpeg demux/decryption and incremental playable output. Compare with a Media3 extractor that decrypts complete samples before normal decoding. Prefer direct Media3 integration if FFmpeg requires a large native bridge, server or second player. Do not maintain both production engines. A growing `.part` file or generic AES data source is insufficient.
3. **Add the encrypted cache and recovery.** Prioritize playback/seek reads; prefetch fills the remaining gaps. Use stable recording/representation identity rather than signed URLs as cache keys. Renew expired URLs without mixing different file representations. Keep missing bytes distinguishable from final EOF, bound memory/storage and retain the existing metered-network preference.
4. **Wire the app through adapters.** Offer explicit Play when startup audio is decodable; keep downloading visible independently. Preserve the existing book ID, position and chapters. After completion, pass the encrypted-file handle to existing validation/export. Let current playback retain its source; use the saved M4B on a later open rather than forcing a mid-play switch. Disable the feature to restore the existing path without changing saved books.

## Acceptance and limits

- Playback advances before the whole file is downloaded; seeking and network interruption recover without duplicated whole-book transfers.
- Existing speed, EQ, sleep timer, background playback and progress saving continue through the same player.
- Wrong keys fail cleanly. Later corruption may stop streaming; full validation remains required before declaring the exported file ready.
- Cancellation, app restart, URL refresh and final export cannot delete active data or lose listening position. Restart does not silently resume network activity or autoplay.
- Unsupported layouts/transports fall back with a clear reason. Measure startup delay, extra downloaded bytes, memory and battery/CPU on a phone before enabling by default.

Keep most verification inside the module with synthetic streams, plus one isolated app playback journey. Follow the existing [agent workflow](../development/agent-workflow.md) for build/device/release procedures rather than adding a second workflow here.

Planning estimate: 2–4 engineering days for the feasibility experiment; roughly 2–4 weeks for a robust AAXC implementation if it passes. Re-estimate after choosing the engine; legacy AAX support is separate.

## References

- [Current acquisition flow](../development/audible-source.md) and [conversion/export contract](../development/audible-conversion.md).
- [FFmpeg Audible packet decryption](https://github.com/FFmpeg/FFmpeg/blob/master/libavformat/mov.c): reusable existing engine, not evidence that this app can stream yet.
- [Media3 customization](https://developer.android.com/media/media3/exoplayer/customization): injectable media sources, extractors and data sources.
- [AAXClean](https://github.com/Mbucari/AAXClean): independent stream-based conversion reference; C#/GPL-3.0, not a drop-in Android player.
