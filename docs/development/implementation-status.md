# Android implementation status — 0.6.4

The initial app is a Kotlin/Compose Android project with Room and Media3. It is intentionally a working foundation, not the full product described in the research.

## First-version scope

- Local audio import, folder scan, persistent saved books, author/series follows, completion status, and progress.
- System/light/dark appearance, library text search and seven sort orders, plus duration/size/release/narrator details. Room v1→v2 migration preserves existing books and history; source sync fills catalog metadata, while downloaded files supply measured size/duration. Unknown values stay unknown.
- A larger player with cover art, seek controls, speed choices, sleep tools and five adjustable EQ bands, pitch and stereo balance. A real ABB download of All Systems Red plays from the chosen folder. Seeking, speed, sleep mode, nighttime timer and restart persistence were checked on the account emulator. Real Audible acquisition is working with the AAX fallback and Android recovery registration; see the October 17 investigation.
- Embedded chapter display, selection, previous/next, chapter seeking and timing, with one-file-per-chapter fallback and cached local metadata. See [chapter playback](chapter-playback.md).
- Background playback, file navigation, speed control, separate sleep-mode speed/pitch, configurable nighttime timer, shake snooze, and persistent software EQ/pitch/balance controls. See [sound controls](sound-controls.md).
- Combined search across installed sources, conservatively merged work cards and a source/recording chooser. Five bundled marketplace plugins supply ABB torrents, Deichman/Libby loans, Goodreads ratings/public shelves, LibriVox chapter downloads and Open Library metadata.
- Account support: Audible official-page sign-in with PKCE, signed library sync and local logout; AudiobookBay member-form sign-in and encrypted session cookies. Both sign-ins were verified live (Audible synced 312 books, which persist across restart).
- AudiobookBay release pages resolve to magnets using their published info hash and trackers; the core queue handles torrent file selection and downloads.
- Personalized Discover prioritizes upcoming/recent audio from followed or listened-to authors and next unread books in library series, including older titles. Following opens author/series catalogs; local descriptive ranking, explicit feedback and cached retrieval support related discoveries. See [current behavior and limits](personal-discovery.md).
- Core transfer engines and a persistent queue: resumable HTTPS audio files, native magnet transfers with audio-file selection, and HLS/DASH VOD offline packages. Interrupted transfers remain paused until resumed. See [verification](verification.md) for test coverage and limits.
- Native Audible download pipeline: signed AAXC licence request with authenticated AAX fallback, Android recovery sign-in, encrypted ephemeral keys, HTTPS transfer, on-device FFmpeg conversion and full validation, then a normal M4B in the chosen folder. Real downloads completed for The Dispatcher and If This Isn't Nice, What Is?; see [Audible conversion](audible-conversion.md).
- Optional TorBox downloader: encrypted API-key sign-in, cloud torrent file selection, selected HTTPS audio downloads, durable remote ID for resume, verified folder publication. Mock API and queue tests cover the flow; a real TorBox account downloaded The Dispatcher into the selected folder, and Media3 playback progress/seek were verified. Local cancellation leaves the cloud copy in the account.
- User-selected folder for normal audio files; explicitly separate app-private streaming packages.

## Still required for the full product

Hardcover integration and stronger recommendation candidate generation; recording-aware canonical matching; ratings and review-count preferences; automatic release refresh/notifications; library availability and account integrations; TorBox queued-job support; store purchase flows; broader Audible title/account coverage; ZIP extraction; .torrent-file URLs; portable HLS/DASH-to-audio-file export; richer plugin authentication and update distribution; broader Android background/battery testing.

No catalog samples are seeded into the production library. Test audio is generated locally and included only in the instrumentation test APK.

## Storage behavior

Choose a folder in Settings before starting a transfer. HTTP and torrent audio is verified and published there as ordinary files. Streaming downloads currently use Media3’s app-private cache; they cannot yet be exported as portable audio files. Imported audio is linked, never deleted by the app. Removing an app-managed download preserves its library record, completion, progress, and source reference. A revoked folder grant is reported rather than silently forgetting the file.

## Source packages today

Browse the marketplace, add a GitHub repository/Pages URL or custom public catalog URL, or install a local source file. All five marketplace plugins are kept in one separate repository (`nixolas1/myaudiobooks-sources`) and bundled with the app. JSON and HTML runtimes validate source domains/capabilities before installation. HTML plugins support form login and verified encrypted sessions; ABB now runs exclusively as a plugin. Audible remains native. Updates require explicit reinstall, and uninstall persists across restarts.

LibriVox resolves all chapter files to core `HTTP_SET` downloads; files remain in declared order, publish together and play as one audiobook. Library offers open exact provider pages. Native Libby setup links an existing account and lists its audiobook loans; eligible normal loans and holds can be requested natively for an explicitly selected title and matching library card. Unsupported or restricted offers open that exact title in official Libby. See [provider verification](provider-verification.md#native-libby-downloads) for the owning behavior and limits. Loan downloads use the durable queue and convert ordered parts into a verified, chaptered M4B before the normal library handoff. This implementation does not establish live-account download or playback verification. See [architecture](../architecture/source-plugins.md) and [handoff](plugin-marketplace-handoff.md).

## Account providers

See [Audible](audible-source.md), [AudiobookBay](audiobookbay-source.md), and [account-source verification](provider-verification.md). The earlier Audible denial was overcome on October 17: The Dispatcher downloaded and played through the AAX fallback; fresh Android recovery sign-in then enabled the previously failing If This Isn't Nice, What Is? to download and convert. All 314 library records and existing files were preserved. See the [investigation and live evidence](../research/2026-10-17-audible-librisync.md).

## Verification caution

Run `connectedDebugAndroidTest` only on a disposable emulator or test device, never one holding real accounts or library data.

## Live torrent diagnostic

On 2026-10-15 a metadata-only native probe on the disposable API 36 emulator obtained the All Systems Red torrent metadata in about five seconds (28 DHT nodes and one tracker reply). The account emulator’s source magnets timed out. This confirms that the native dependency and at least one emulator network path work; it does not verify audio download or playback. The opt-in `TorrentNetworkProbeTest` is skipped during normal instrumentation runs.

## Verified ABB download and playback

The normal saved-book → Download audio → torrent → audio-file selection flow now downloaded All Systems Red (Martha Wells) from ABB, with no TorBox connection. The selected M4B is 94,254,441 bytes, matching its file entry in the torrent; total transferred torrent pieces were 94,294,292 bytes. It is stored at `Audiobooks/All Systems Red/All Systems Red (Unabridged).m4b` in shared storage. The library remains at 314 records and retains this release's author, cover, source reference, and measured duration (about 3 h 18 min).

The core tries all tracker tiers supplied by a source, preserves DHT session state in memory across idle shutdown, and saves bounded per-job peer hints from metadata discovery for the payload handoff. This matters for releases with obsolete first trackers or the private flag. It does not change the torrent's info hash or private flag. Hints expire after a day and are removed with staging files. A native loopback regression verifies fetching metadata, shutting down for file selection, then transferring generated audio from the retained peer.

The real M4B played with advancing position, successful forward seeking, 1.25× speed, and sleep mode reported by the Android media session at 0.85×. Playback from the retained folder file also succeeded after an app update/restart. Dark-mode player and system-bar contrast were visually verified: [player screenshot](screenshots/live-player-dark.png).


## Simpler download flow and ordering — 2026-10-16

Book-page downloads now use the source title and saved destination directly. If no destination exists, Android asks for folder access once, and the download continues immediately after selection. Pasted links can omit the title; the app uses an audio filename or magnet display name. One-audio-file torrents and TorBox releases skip selection; multi-file releases open the audio picker with all audio selected. Source identity and saved library metadata remain attached.

Library defaults to newest added first (other sort choices remain available), and download jobs display newest first while transfer scheduling stays FIFO. Chapter files are naturally ordered by full source path before flattening into the destination: Chapter 2 precedes Chapter 10, and Disc 1 stays before Disc 2. The player treats them as one book, advances automatically, and retains chapter index and position.

## Phone distribution — 0.6.4

Signed private GitHub releases are built from version tags and can be installed/updated with Obtainium using a read-only repository token. Release signing is independent of the account emulator’s debug signing. See [phone setup](phone-updates.md). The light/dark palettes, launch window, icon and fallback covers now use parchment, brown and orange tones.

Release verification: 498 JVM tests passed and release lint reported zero errors (57 warnings). The signed, non-debuggable APK installed and launched on disposable API 36; main light/dark text and button contrast ratios range from 5.4:1 to 13.4:1.
