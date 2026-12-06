# Download resume verification — 2026-10-24

The unpublished 0.4.6 (12) batch includes the terminal-feedback changes already documented separately, plus fixes for explicit HTTP pause/resume and truthful native torrent rechecking progress. Published 0.4.5 and earlier artifacts remain unchanged.

## Changes

HTTP downloads now wait for URLSession’s cancellation checkpoint before an immediate Resume, retain the exact current in-memory acquisition plan for an explicit pause, and reuse native resume data only with its unchanged URL. A delayed checkpoint leaves the job paused with a retry explanation. A failed/refreshed locator discards opaque checkpoint data. Finished chapters remain durable; resuming the current partial HTTP file across app relaunch is not established by this change.

Native torrents keep forced piece verification and existing payload/checkpoint paths. While checking saved pieces, the UI identifies the previously verified count, omits a network ETA, and switches to the newly checked count afterward. Received-from-peers uses libtorrent’s persistent payload total rather than a counter that resets each session. No native payload deletion defect was found.

## Checks

- Native dependency rebuilt after the C progress ABI changed; integrated Debug app/test build succeeded.
- 52 affected native tests passed, covering DownloadStore, NativeTorrentStore, DownloadContinuation, SourceTorrentAcquisition, and ListeningTerminalObserver. The earlier run had two assertions in an old suspension fixture that permanently reported foreground and expected synchronous pause; the corrected fixture enters background and awaits the durable checkpoint. Production suspension logic was unchanged by that fixture correction.
- [Real HTTP transport receipt](verification-assets/2026-10-24/download-resume/http-range-resume.json): unmodified production transport source in a scratch executable, with only a loopback-only policy substitute, paused at 262,144 bytes. Exactly one cancellation acknowledgment returned 8,627 bytes of native resume data. The next request used `Range: bytes=262144-` and the matching ETag; the 8 MiB completed body matched its original SHA-256. This proves actual Foundation checkpoint/Range behavior, not production HTTPS policy or full app lifecycle behavior. The first attempt preceded server readiness and is excluded.

All media used here consists of generated original tones or deterministic bytes. No copyrighted torrent payload, user account, real library, hardware playback, or VoiceOver speech was used.
- [Actual native partial-resume receipt](verification-assets/2026-10-24/download-resume/native-partial-resume.json): a new isolated app job was locked at 32,768 of 264,644 selected bytes (12.4%). The durable 2,305-byte resume checkpoint retained a 32,768-byte payload total. Independent comparisons proved original pieces 4 and 5 remained exact. After unlocking and Resume, the new peer connection requested only the other 15 piece indices (245,760 bytes), never pieces 4 or 5. The same job/book reached Ready with the original file SHA-256. The persistent client total was 278,528 bytes, including piece-boundary overhead. [Paused UI](verification-assets/2026-10-24/download-resume/native-paused.png) and [Ready UI](verification-assets/2026-10-24/download-resume/native-ready.png) show the preserved count and final state.

The first small-fixture pause occurred near completion and was excluded. A second run’s server aggregate initially looked like a redownload; tracing proved that the server counted queued write attempts from the old closed connection. The final gate uses per-connection requested indices and actual persistent client totals. Generated pieces are selected nonsequentially, so an unverified file prefix was never treated as proof.

Simulator lock led to a safe durable pause rather than an OS grant for uninterrupted continued processing. These checks do not establish uninterrupted downloads on every physical device, server support for every HTTP resume, current-file HTTP persistence across relaunch, or audible playback.

## Delivery

Optimized signed Release 0.4.6 (12) is built from `530175dab464950b2aad81b389694273fbc93719`. Strict signature, registered-device development profile, bundle/build, compiled icon, and monolithic Release executable were checked. The IPA is 12,445,161 bytes, SHA-256 `45a63c35ec234327fc452940a22166c5cb794bf2a8afacff5fff504b99bf8f0b`.

The [immutable GitHub release](https://github.com/nixolas1/myaudiobooks/releases/tag/ios-v0.4.6-12) contains the IPA, checksum, and [artifact receipt](verification-assets/2026-10-24/download-resume/artifact-0.4.6-12.json). GitHub reported the same uploaded IPA digest. The [sanitized anonymous installer receipt](verification-assets/2026-10-24/download-resume/anonymous-install-transport.json) records HTTP 200 for the full matching IPA, manifest, page and icon, plus matching HTTP 206 range bytes. The verified installation link was supplied before pushing main and creating the release. Prior versioned installers remain unchanged. Actual phone installation of this version awaits user confirmation; no private installer capability address is committed.
