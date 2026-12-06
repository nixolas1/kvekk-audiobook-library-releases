# Audiobookshelf integration

Status: initial Android implementation is locally verified on `feat/audiobookshelf`, implementation commit `7932f01`; see the [29 October branch evidence](../development/verification-2026-10-29-audiobookshelf.md). The user authorized implementation after the proposal. This branch is not shipped or release-authorized. The broader acceptance matrix below remains open where the evidence does not establish it. Native iPhone work is tracked separately in the [iOS parity backlog](../development/ios-parity-backlog.md#ios-abs-20261029--optional-audiobookshelf-source).

## Current branch implementation

Implemented in source with focused local JVM, emulator fixture and rendered evidence:

- Profile → Sources connection card and focused server browser; JWT username/password or advanced API key, authenticated book-library selection, paged search, successful empty state, selected import and explicit counted import-all confirmation.
- Atomic no-backup connection/mapping/outbox state, encrypted credentials, namespace-isolated recording identity, generation invalidation, direct authenticated media descriptors, fresh scoped file resolution and existing app-owned transfer/player integration. Existing Room books and schema stay intact.
- Durable progress/completion outbox with distinct actual listening time, observe-before-write, uncertain-write retention, confirmation reread and explicit phone/server conflict review. Verified protocol source provides local-session submission with stable UUID and cumulative listening time; focused emulator fixtures verify the stated outbox/conflict/readiness boundaries; live two-client synchronization remains unverified. A paced process-lifetime pump resumes pending work on the next app launch; execution while the process is killed is not guaranteed.
- Manual foreground upload of complete ordinary local audio files, explicitly confirmed in book details; protected/offline packages are excluded, originals stay in place, and accepted/uncertain receipts persist across restart. Upload acceptance does not prove server scanning. Linking a server-confirmed ingest back to the existing local book remains pending; automatic title matching is forbidden.

An authorized follow-up in implementation-fix commit `2ae16aa` also verified API-key upload/scan, streaming, scoped download/offline playback and progress/conflict/session accounting against a real v2.35.0 server using only generated synthetic audio; see the [live evidence and cleanup limits](../development/verification-2026-10-29-audiobookshelf.md#authorized-live-synthetic-round-trip-follow-up). A later user-entered physical HTTPS username/password sign-in, library selection, empty browse and Refresh also passed on the Pixel 10 Pro; token rotation/refresh and independent two-client behavior remain unverified.

A further physical round trip (`850f44c`) used a retained public Peter Rabbit MP3: actual HTTP→SAF download, ordinary app upload and server scan, authenticated output-readiness-confirmed streaming, app Refresh of API-assisted public metadata/collection artwork, and actual Audiobookshelf coordinator→SAF publication to the same book/progress. After process restart, local content-URI playback advanced with connectivity still enabled. This verifies that completed happy path, not interrupted/grant-loss scheduling, all codecs or network-disabled playback. The observed unknown-size Download label remains a display limitation; see the [physical round-trip evidence](../development/verification-2026-10-29-audiobookshelf.md#retained-audiobook-physical-downloaduploaddownload-round-trip).

Native Discover search includes the optional server through a catalog adapter with namespaced result identities and explicit import/download routing.

Installed Sources (`c3329bc`) now uses one compact card presentation for native adapters and plugins: distinct semantic icons, marketplace kind labels, concise descriptions, account status/actions on one row and a small Installed section heading; AudiobookDB remains last. Audiobookshelf previously differed because its hardcoded card was outside the source loop and did not observe its repository connection. Its shared card now reacts to that actual connection state with Manage or Connect. The underlying server/account/library workflow remains native; this is not evidence that generic plugins acquired authenticated server playback or progress synchronization.

The 30 October refinement (`1d5b28b`) separates Connection, Listening progress and Browse books; labels the Sync progress action; uses symmetric Use phone / Use server choices; places a counted Import all books action before recording rows; and moves the full-width Send to Audiobookshelf action below primary book controls. The shorter upload confirmation retains local-original, same-name replacement, keep-open and non-linking consequences, with whole-row destination radio choices. The cross-book `key(book.id)` lifetime fix remains in place.

Authenticated artwork is implemented through scoped, token-free Coil references. The client retains the approved origin/path prefix, adds bearer authentication privately, bounds raster responses to 4 MiB and validates PNG/JPEG/WebP before atomically caching them. Cache identity includes endpoint, connection, account, library and item; generation checks prevent stale account responses or image memory-cache reuse. Imported books retain private local artwork across disconnect/offline use. Missing/invalid/denied artwork falls back to the existing generated cover and does not block import or playback. This is app-private caching, not portable artwork backup; automatic artwork TTL/revalidation remains pending. See the [refinement evidence](../development/verification-2026-10-29-audiobookshelf.md#30-october-interface-and-authenticated-artwork-refinement).

Pending integration or broader verification: server-confirmed upload linking, full process-kill/reboot and interrupted-download/SAF fixtures, live two-client progress evidence and physical token rotation/refresh. Local fixtures cover recording identity, durable repository recreation, A→B→A isolation, readiness-gated progress, actual scoped download and offline Media3 playback; see the evidence for their limits. Direct source audio is the initial playback path; server transcoding/codec fallback is not implemented. Only exact observed results may be promoted to verified.

Production uses HTTPS. Debug builds can attempt an explicitly consented numeric private HTTP endpoint only when Android's existing per-host network policy permits that host. The current debug policy does not enable arbitrary LAN hosts. A task-local QA policy/forwarding setup is evidence for that artifact only; it does not establish release LAN HTTP support.

## Listener outcome and scope

Connect an optional personal Audiobookshelf server, browse its books, add selected books to the ordinary Library, stream when connected, download for offline listening, and reconcile progress with other clients. Kvekk must continue to work without a server.

Keep the existing Library, Discover, details, Downloads and player. Put connection management under Profile → Sources. A dedicated server tab would make browsing prominent but split the listener's library and duplicate player/download flows; a source card and scoped search fit the existing journey with fewer destinations.

Initial scope is book libraries, account connection, metadata, authenticated audio, offline downloads and progress/completion sync. Exclude podcasts, server administration and server deletion. A later user instruction added manual portable-audio uploads; the limited initial behavior and pending ingest-linking gate are recorded above. Importing records never downloads audio automatically. The default is browse and add selected books; offer a separate, explicit “Import all books” confirmation showing the count and that audio remains on the server.

## How people use it, and product fit

Audiobookshelf serves an existing, user-provided media library; it does not supply audiobooks. Its [official introduction](https://audiobookshelf.org/docs/documentation/introduction/) describes a self-hosted audiobook/podcast server with individual progress and editable metadata/chapters. An empty server first needs media added and scanned through the server workflow; [server management](https://audiobookshelf.org/docs/faq/app/) stays outside this mobile integration. Someone without a server gains nothing from connecting an empty one solely to use Kvekk.

The practical audience is an existing server owner who wants their curated library in a preferred phone player: commute downloads, browser-to-phone handoff, long series, and multiple family members sharing media while retaining their own progress. Offline use is an explicit scenario in the [shared-storage guide](https://audiobookshelf.org/docs/documentation/mobile-apps/shared-storage/). Respect server distinctions: [collections are public within a library, playlists private, and progress individual](https://audiobookshelf.org/docs/documentation/libraries/common-content/playlists/). Preserve curated metadata and isolate every account; initial integration need not implement collection/playlist editing.

Other clients already target this audience. [Absorb](https://github.com/pounat/absorb) advertises offline use, multiple accounts, Android Auto and rich playback controls; [Prologue](https://prologue.audio/) offers Audiobookshelf/Plex playback, downloads and per-book settings. EQ or a sleep timer alone is therefore not a distinctive reason to build this. Our fit is the existing combination of local imports, source comparison/acquisition and server-owned availability in one browse → compare → download → play journey. On an owned title, Resume should outrank finding another source. Keep onboarding browse-first, make bulk import explicit, and prioritize reliable offline audio and understandable sync/recovery over a second server-management interface.

Qualitative community reports illustrate test cases: [web/Android downloaded-book handoff](https://www.reddit.com/r/audiobookshelf/comments/1qhwgkf/audiobookshelf_android_app_sync_issue_work_around/), [internal/external URL identity](https://www.reddit.com/r/audiobookshelf/comments/1u91nbz/frustrating_experience_with_android_app/), and [large background downloads](https://www.reddit.com/r/audiobookshelf/comments/1ucih5m/syncpod_new_update_coming_out_soon_audiobookshelf/). These are individual anecdotes, not measured prevalence or verified defects in the current official app. Use them to motivate restart, identity and handoff fixtures.

Android Auto is a meaningful competing-client expectation, but current `playback/AudioService.kt` extends `MediaSessionService` without a media-library browsing service. Notification/session controls do not establish car browsing support. Assess Android Auto in a separately scoped follow-up; do not claim parity in this proposal. The [official third-party client guidance](https://audiobookshelf.org/docs/documentation/community/community-apps/) also warns about outdated endpoints affecting statistics: validate the supported server version and keep listening-session elapsed time separate from playback position, skips and seeks.

## Current foundation and evidence

`sources/CatalogSource.kt` defines search/topics; `sources/SourceRegistry.kt` coordinates sources and accounts. `ui/App.kt` contains Sources management and the Audible library-sync precedent. `data/Library.kt` stores source identity, local tracks and progress; `mergeSourceBooks()` preserves local records while refreshing metadata. Acquisition plans feed app-owned transfers and playback; see the [source architecture](../architecture/source-plugins.md).

The existing declarative runtimes do not provide generic authenticated HTTP headers for acquisition or server progress sync. Use a native Audiobookshelf adapter plus core synchronization, rather than representing the complete integration as an installable manifest. Existing work grouping is insufficient to establish recording equivalence.

At repository baseline `8752793` on 29 October 2026, a read-only connection check reached a LAN server under `/audiobookshelf/`: status reported Audiobookshelf 2.35.0, initialized with local authentication; authenticated account lookup and library listing succeeded, with download permission and one book library. A bounded library-items request independently returned zero total items and an empty results list. This establishes connectivity and authenticated discovery only. Login/refresh from the Android app, actual audio, chapters, downloads and progress synchronization remain untested. Do not put private server addresses, account identifiers, credentials or credential locations in committed evidence.

## Interface specification

Connection starts from a source card. Use a focused setup sheet/screen instead of exposing account fields permanently among installed sources:

```text
Profile → Sources
Audiobookshelf                       [Connect]
Your books from a personal server

Connect Audiobookshelf
Server URL  [https://example.invalid/audiobookshelf/]
Username    [                                  ]
Password    [                                  ]
[Connect]
Advanced: API key

Choose library
(•) MyAudiobooks
[Browse books]          Import all books…
```

Validate the server before submitting credentials. Show connection errors beside the relevant field; preserve the URL and username on retry, never reveal the password. After connection, show selected library, last successful sync, pending changes and “Change library”, “Sync now”, “Reconnect” and “Disconnect”. Do not label a stored token as proof the server is reachable. A permission error explains which action is unavailable without blocking allowed browsing/playback.

```text
MyAudiobooks
No books on this server yet
Add audiobook files to your Audiobookshelf library,
then refresh here.
[Refresh]                     [Connection settings]
```

This is a successful empty state, distinct from loading, an unreachable server, lost access or an empty search result. Do not create placeholder books. Discover's Audiobookshelf scope can browse/search the selected server library; ordinary mixed-source results show “In your Audiobookshelf library” only for the specific matched server offer. Metadata matches must not imply that another recording is owned.

```text
Book details                     Audiobookshelf · MyAudiobooks
On server                        [Play] [Download] [Add to Library]
Downloading · 42%                [View download]
Available offline                [Play] [Remove download…]
Server unavailable · no download [Retry] [Connection settings]
Offline · available on phone     [Play]

Progress needs review
This phone: Chapter 4 · 18:20     changed while offline
Server: Chapter 6 · 03:10         changed on another client
[Use this phone] [Use server] [Decide later]
```

Show applicable actions only: saved records do not need “Add” again; download requires permission and a destination. Prefer complete local audio for Play, including when online. Remove download keeps the record/progress; removing the local book never deletes a server item. Pending sync remains unobtrusive beside source status; a conflict blocks progress uploads for that item, not local listening. Choosing server progress seeks only after explicit confirmation if playback is active. At normal text size, inspect empty/populated states, long titles, loading/errors, conflicts and both themes using the [design verification workflow](../development/agent-workflow.md#design-critique-and-visual-verification).

## Connection and security contract

Use the server's supported normal JWT login/refresh lifecycle with token rotation, following the [official authentication migration discussion](https://github.com/advplyr/audiobookshelf/discussions/4460). Verify the exact 2.35.0 request/response contract against fixtures before implementation. Serialize refresh per account; atomically persist rotated credentials, retry an authorized request at most once, and show Reconnect when refresh is invalid. API keys are an advanced/testing option, not the primary listener flow.

Store credentials using `sources/auth/AndroidSecretStore.kt`; exclude passwords, tokens, keys and authenticated URLs from logs, diagnostics, Room records, transfer checkpoints and portable backups. An account switch must cancel old work and isolate caches, outboxes and token refresh. Never send an old account's writes using a new account's credentials.

Retain the configured base path for every status, authentication, library, progress, cover and audio request. Treat a server URL as an approved origin plus path prefix: root-relative API paths must not accidentally discard `/audiobookshelf/`. Resolve and validate provider-returned URLs before use; attach credentials only inside the approved server boundary, rechecking redirects. Reject credential-bearing cross-origin/out-of-prefix redirects. Do not retain token query strings as stable playback identities.

`app/src/main/AndroidManifest.xml` currently disables cleartext traffic, and `sources/UrlPolicy.kt` assumes HTTPS source URLs. A LAN HTTP server therefore needs an explicit production networking feasibility gate; a separate debug policy does not establish release support. Arbitrary user-entered hosts cannot simply be enumerated in static per-domain XML. Prefer HTTPS. If optional LAN HTTP support is implemented, require deliberate per-server consent and restrict its dedicated client to the approved LAN endpoint; determine a narrowly scoped Android network-security configuration before enabling it. Do not globally relax existing source URL validation or TLS certificate checks. If Android's policy cannot express the required restriction safely, require HTTPS for the first release and state that limitation in setup.

## Identity, audio and progress contracts

Assign a persistent connection ID and namespace remote mappings by connection, authenticated account, library and item ID. Keep the canonical endpoint on the connection; changing endpoints requires identity validation, not automatic matching by hostname or title. Proposed mapping rows associate this namespace with a stable local `Book.id`. Separate servers, accounts and distinct recordings remain separate even when title/author match. Offer explicit linking of a verified existing recording; never merge progress by title, search grouping or maximum position. Preserve recording-specific narrator, duration, encoding and size.

Keep remote whole-book milliseconds and ordered track offsets/durations. Convert to/from local track index and position using verified media order, not chapter names; chapters and physical files are different boundaries. Missing/changed durations require a metadata refresh or a surfaced mapping error, not a guessed seek. Record a media revision/fingerprint so replacement audio cannot silently inherit incompatible offsets.

Persist a durable progress outbox containing account/item namespace, local event sequence, position/completion intent, event time, media revision and the last observed remote baseline. Enqueue actual listening progress only after output advancement is established by the player; play requests/buffering alone do not count. Explicit seeks and mark-read/unread are distinct user actions and may legitimately move progress backwards. Report actual listening-session time separately from position; seeking forward must not inflate listening statistics. Use version-tested session/progress endpoints, not deprecated compatibility routes.

Before an upload, reread remote progress and compare against the baseline. If remote changed while local work is dirty, retain both and require the conflict choice above; never choose the larger position. If unchanged, submit a coalesced latest local state, then reread/confirm and advance the baseline only after success. Preserve the outbox through process death and uncertain responses. A reread is not an atomic compare-and-swap: establish whether the server offers conditional writes; without them, document the remaining concurrent-write race and detect a divergent confirmation rather than claiming conflict-free synchronization. Do not replay an ambiguous older write over newly observed progress.

When no local state is dirty, remote position may become the next resume position while idle. Do not pull unsolicited jumps during active playback. Synchronize completion as explicit finished/un-finished intent with source timestamps/action meaning; a timestamp is evidence for conflict review, not permission to override a concurrent action. Local clocks may differ. Completion must not be inferred solely from a download, a playback callback or remote position being greater than local position.

The core owns streaming, transfers, validation, storage and library handoff. Persist stable remote file/item descriptors; resolve current authenticated URLs on each run, scope request credentials to the approved connection and refresh expired authorization. Download complete ordered audio sets, validate before attaching to the existing book, and retain resumable state without secrets. A media revision change invalidates incompatible partial staging. Prefer complete local tracks over network playback; losing connectivity must not discard local files or progress. Removing audio while offline exposes a clear server-required state.

Disconnect cancels remote searches, streams/transfers and sync work, invalidates in-flight generations, deletes credentials and disables queued writes. Keep local books, completed audio and listening history. Reconnection must verify the same namespace before offering to resume retained pending progress; another account must never inherit it. No local operation sends a remote delete.

## Implementation phases and ownership

This is the original phase plan, retained as design history. Paths are relative to `app/src/main/java/app/mybooks/` unless stated otherwise; the implemented branch may combine these proposed seams in the files described above. Keep one worker responsible for builds/devices and follow the [delegation workflow](../development/agent-workflow.md#delegation-and-handoff).

| Phase | Existing integration points | Proposed files and outcome | Depends on |
| --- | --- | --- | --- |
| 0. Feasibility gate | `sources/UrlPolicy.kt`, release manifest/network policy, existing Media3 progress boundary | Establish production LAN HTTP approach, version-tested API/auth behavior, conditional-write support and residual concurrency limits before committing implementation scope | Approved investigation scope |
| 1. Protocol and connection | `sources/auth/AndroidSecretStore.kt`, `sources/SourceRegistry.kt`; manifest and URL policy | `sources/audiobookshelf/AudiobookshelfClient.kt`, `AudiobookshelfAuth.kt`, `AudiobookshelfModels.kt`, `AudiobookshelfUrlPolicy.kt`; base-path-safe client, refresh, permission and HTTP feasibility fixtures | Phase 0; approved implementation scope; verified auth/API contracts |
| 2. Identity and read-only browsing | `sources/CatalogSource.kt`, `sources/SourceRegistry.kt`, `data/Library.kt`, `ui/App.kt`, `ui/ProfileScreen.kt` | `sources/audiobookshelf/AudiobookshelfSource.kt`, `data/AudiobookshelfConnection.kt`, `data/AudiobookshelfMapping.kt`, `ui/AudiobookshelfConnectionScreen.kt`; additive Room migration, library picker, empty state, scoped search and explicit import | Phase 1 |
| 3. Audio and offline acquisition | `sources/AcquisitionPlanner.kt`, `downloads/DownloadCoordinator.kt`, `downloads/HttpDownloader.kt`, `downloads/TransferModels.kt`, `playback/PlaybackConnection.kt`, `playback/AudioService.kt`, `playback/ChapterRepository.kt` | `sources/audiobookshelf/AudiobookshelfAcquisition.kt`, `playback/AudiobookshelfDataSource.kt`; scoped authenticated audio, ordered complete offline sets, existing player/details actions | Phases 1–2; representative audio fixtures |
| 4. Durable progress and conflicts | `data/Library.kt`, `playback/PlaybackConnection.kt`, `playback/AudioService.kt` | `data/AudiobookshelfSyncState.kt`, `sources/audiobookshelf/AudiobookshelfProgressSync.kt`, `ui/AudiobookshelfConflictSheet.kt`; durable outbox, baseline checks, explicit resolution and restart recovery | Phases 2–3; measured output advancement and offset mapping |
| 5. Hardening and handoff | Existing backup, diagnostics and download/network preference boundaries; source/details UI | Focused JVM/MockWebServer fixtures and isolated Android journeys; normal-text rendered critique; dated evidence identifying final commit/artifact | All earlier acceptance gates |

These names define bounded implementation seams, not a mandate to add parallel frameworks. Inspect final data ownership before choosing Room entities/version and a background scheduling mechanism. Do not grow `ui/App.kt` with networking or reconciliation logic. A release or live-server mutation needs applicable later authorization. Starting branch implementation does not authorize either.

## Acceptance matrix

| Boundary | Required evidence before claiming support |
| --- | --- |
| Empty server | Authenticated book-library selection and independently verified zero items; successful empty state, refresh, no phantom import/download |
| Representative audio | Deterministic multi-file fixtures with chapters spanning file boundaries; correct whole-book/track seek and resume; actual Media3 output advancement and local/offline playback |
| Authentication | Login, rotated refresh, simultaneous requests, invalid/revoked token, permission denial, atomic credential replacement and redacted failures |
| Reverse proxy and URL policy | `/audiobookshelf/` retained on all routes/covers/audio; encoded IDs, trailing slash, rejected foreign redirects, no credential leak; verified permitted LAN HTTP path or clear HTTPS requirement |
| Progress concurrency | Local dirty + remote advanced/backward seek/completion change; observe-before-write, stale/uncertain write, confirmation reread, explicit resolution; document any lack of conditional-write guarantee |
| Active playback | Incoming progress does not cause unsolicited seek; output-not-ready does not upload playback advance; explicit seek/read actions retain their intent |
| Process death | Kill/restart with queued progress, rotated credentials, pending conflict and partial download; no lost local state or replay under the wrong account |
| Existing installation | Additive migration retains books, tracks, folder grants, bookmarks and history; disconnected local-only app remains usable; backup contains no secrets |
| Account/server switching | Namespaced identities and caches; stale responses ignored; old outbox cannot upload to another account; disconnect preserves local audio/history |
| Download/network loss | Expired link re-resolution, refresh mid-transfer, partial-stage revision change, lost folder grant, offline restart and completed-local preference; no premature Ready state |
| Deletion semantics | Remove local entry/download and disconnect never delete server media; reconnect/import does not silently resurrect intentionally removed local records without an explicit import policy |
| Interface | Empty/populated, long-title, loading/error, offline and conflict states inspected at normal text size, with actions walked in both relevant themes |

Use fixtures for populated libraries because the available server was verified empty. Separately record live authenticated browsing, live audio/download and two-client synchronization evidence when each is actually exercised. Local fixture passes do not prove those live capabilities. The initial proposal had no app/device evidence; the [implementation verification](../development/verification-2026-10-29-audiobookshelf.md) now records the exact local build, fixture, playback and rendered checks without closing untested rows.
