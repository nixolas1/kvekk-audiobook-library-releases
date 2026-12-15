# iOS parity backlog

The [native iPhone plan](../future-plans/ios-app.md) owns scope and architecture. This file owns actionable Android-to-iOS deltas, platform fallbacks and implementation evidence. Android remains primary; iOS catch-up must not hold an unrelated Android release.

## IOS-LIBRARY-SUGGESTIONS-20261215 — Optional on-device Library suggestions

Android commit `5ff30fd8` covers `assistant/LibraryAssistant.kt`, `ui/{LibrarySuggestionsSettings,LibraryScreen,LibraryAssistantSheet,SaveSuggestedList}.kt` and `data/{Library,Preferences}.kt`. The [Android walkthrough](../design/reference/2026-12-15-library-suggestions/21-next.png) shows basic suggestions. Native iOS Library parity is pending.

- [ ] Offer [Library suggestions](library-care.md#library-suggestions-on-android) as an opt-in. Preserve local picks with reading order, match reasons and keyword lists when no model is available. Only offer mood matching and summaries with a ready on-device model.
- [ ] Keep results when returning from book details. Let listeners rename a draft and review its membership before saving. Disabling suggestions must preserve saved lists.

## IOS-LISTENER-CONTROLS-20261214 — Adaptive resume rewind, Nth-chapter sleep, detail action placement

Android reference: `6f60d21b` on `playback-sleep-rewind-refinements`; [PR #43](https://github.com/nixolas1/kvekk-audiobook-library-releases/pull/43) owns review and Android evidence. Focused paths: `playback/{ResumeRewindPreference,SleepController,SleepSession,AudioService}.kt`, `ui/{ResumeRewindSettings,PlayerSettingsSheets,Player,BookDetails,DiscoverScreen,App}.kt`, `ui/sources/NativeSourceUi.kt` plus per-source native UIs, and `data/{Preferences,WelcomePreferences,LibraryBackup}.kt`. Status / owner: **pending / native iOS Player and source owners**. No shared-core API changed; Android verification does not establish iOS parity.

- [ ] Make automatic rewind on resume scale with pause length: reach the configured maximum rewind (capped at 1 minute) after 15 minutes to 12 hours away in 15-minute steps, log it as an automatic rewind, keep explicit seeks exempt, and preserve the profile across app upgrades and backup/restore. References are [ResumeRewindPreference](../../app/src/main/java/app/mybooks/playback/ResumeRewindPreference.kt), [ResumeRewindSettings](../../app/src/main/java/app/mybooks/ui/ResumeRewindSettings.kt) and [AudioService](../../app/src/main/java/app/mybooks/playback/AudioService.kt).
- [ ] Let End-of-chapter sleep target the end of the Nth chapter with a chapter stepper, per-chapter estimated duration and the computed stop target, keeping existing Duration targets and running-timer controls. References are [SleepController](../../app/src/main/java/app/mybooks/playback/SleepController.kt), [SleepSession](../../app/src/main/java/app/mybooks/playback/SleepSession.kt) and [PlayerSettingsSheets](../../app/src/main/java/app/mybooks/ui/PlayerSettingsSheets.kt).
- [ ] Keep unowned provider notices and check-library/buy actions inside the provider source card, promote top Download/Play actions only for owned/downloaded books, and leave "Open book details" out of the Now Playing cover long-press menu. References are [BookDetails](../../app/src/main/java/app/mybooks/ui/BookDetails.kt), [NativeSourceUi](../../app/src/main/java/app/mybooks/ui/sources/NativeSourceUi.kt) and [Player](../../app/src/main/java/app/mybooks/ui/Player.kt).

## IOS-PERFORMANCE-20261213 — Lifecycle-aware background work

Android reference is an uncommitted batch on `7d638988`, documented in [android-listener-review.md](../design/android-listener-review.md). Scope covers the Sleep refinement, three behavior fixes inside the existing Library, history and Downloads layouts, and idle-path background-work reductions (single lifecycle-gated NighttimeAppearance clock and idle Audiobookshelf dirty/retry pumps). Playback-path performance changes (`AudioReadiness`, `AudioService` metadata/book-state projections, `PlaybackConnection` polling/handoff changes, and UI Audiobookshelf flow projections in `Player.kt`/`App.kt`) were reverted back to `7d638988` on Android and are excluded from this parity item. Status is pending with native iOS Player, Library, Downloads and sync owners. No iOS implementation or verification is claimed.

- [ ] Preserve restored Library list selection until the first loaded list arrives. Read active-book history position only while the sheet is visible, apply the first fresh playing position on foreground return, keep the 10-second playing refresh and update immediately at rest. Base Libby Web preparation on the durable download phase so staged-audio publication retries skip browser preparation, keeping exact-loan, cancellation and stale-request checks with existing refresh/retry feedback. References are [App](../../app/src/main/java/app/mybooks/ui/App.kt), [ProfileScreen](../../app/src/main/java/app/mybooks/ui/ProfileScreen.kt), [ListeningHistorySheet](../../app/src/main/java/app/mybooks/ui/ListeningHistorySheet.kt), [JobStore](../../app/src/main/java/app/mybooks/downloads/JobStore.kt) and [LibbyDownloadRecovery](../../app/src/main/java/app/mybooks/ui/LibbyDownloadRecovery.kt).
- [ ] Separate Duration and End of chapter Sleep targets, keep running-timer actions distinct, keep unavailable states actionable, preserve a visible chapter-rejection message across chapter changes, and retain native sheet and EQ controls. Reference is [PlayerSettingsSheets](../../app/src/main/java/app/mybooks/ui/PlayerSettingsSheets.kt).
- [ ] Share one lifecycle-gated optional UI clock across launch, loading, recovery and main screens. Let idle Audiobookshelf sync wait for dirty or eligible work with durable checkpoints, restart recovery and backoff bound to one connection. References are [MainActivity](../../app/src/main/java/app/mybooks/MainActivity.kt), [NighttimeAppearance](../../app/src/main/java/app/mybooks/ui/NighttimeAppearance.kt), [AudiobookshelfRepository](../../app/src/main/java/app/mybooks/sources/audiobookshelf/AudiobookshelfRepository.kt), [AudiobookshelfWriteCoalescer](../../app/src/main/java/app/mybooks/sources/audiobookshelf/AudiobookshelfWriteCoalescer.kt) and [AudiobookshelfBackgroundWork](../../app/src/main/java/app/mybooks/sources/audiobookshelf/AudiobookshelfBackgroundWork.kt).

Historical pre-revert Android performance measurements and pre-revert verification (`a2e8e99c`, `e84737f6`) live in [android-listener-review.md](../design/android-listener-review.md#performance-and-verification-boundaries), with retained runtime fixtures in [NighttimeAppearanceLifecycleTest](../../app/src/androidTest/java/app/mybooks/ui/NighttimeAppearanceLifecycleTest.kt) and [AudiobookshelfBackgroundWorkTest](../../app/src/test/java/app/mybooks/sources/audiobookshelf/AudiobookshelfBackgroundWorkTest.kt). Those historical Android records predate the playback-path revert and establish neither reliable CPU/battery gains nor native iOS parity.

## IOS-SOURCE-HISTORY-20261212 — Source actions and listening history

Android reference: `64fd9b3f..a892d82d`; [PR #31](https://github.com/nixolas1/kvekk-audiobook-library-releases/pull/31) owns review and Android evidence. Focused paths: `ui/BookDetailSourceCard.kt`, `sources/{downpour,audible}/`, native source action rows, `ui/{ProfileScreen,ListeningHistorySheet,ListeningHistoryFormat,ListeningHeatmaps}.kt`, and `data/{ListeningActivityRepository,ListeningHeatmaps}.kt`. Status / owner: **pending / native iOS source and Player owners**. No shared-core API changed; Android verification does not establish iOS parity.

- [ ] Use concise source action icons with accessible labels; retain each recording's own storefront price and known access while preserving separate acquisition and product-page actions.
- [ ] Present the shared Player/Profile event journal as session cards with a separate clock column, session-start daypart/date headings, clear actions and chapter-local positions. Preserve journal order, explicit seek-before returns, missing-file guards and sleep-timer-start returns; never infer devices or unrecorded interruptions.
- [ ] Add a complete January–December listening calendar and selectable weekday/hour heatmap with exact durations and retained-year navigation. Record measured local-hour slices without filling pauses; migrate existing rows without inventing historical hours, label legacy approximations and retain empty states. Coalesce hour/day slices into compact recent sessions with per-book events.

## IOS-SERIES-COVER-ENTRANCE-20261210 — Series cover fan

Android commit `1d9416f0` adds the entrance to [SeriesDetailScreen.kt](../../app/src/main/java/app/mybooks/ui/SeriesDetailScreen.kt). The [Android frame fixture](../../app/src/androidTest/java/app/mybooks/SeriesReadJourneyTest.kt) is `coversFanOutOncePerSeriesVisit`. Native iOS implementation and verification are pending.

- [ ] When a series first has multiple covers, open the centered stack into its fan with the center cover on top. Keep a single cover still and honor Reduce Motion.
- [ ] Keep the fan open through catalog refreshes and scrolling. On a fresh visit, replay the entrance. Check the stack, opening and settled positions in the native series view.

## IOS-LIBBY-DOWNLOAD-METHOD-20261210 — Explicit Web and Native route

- **Android reference:** PR #21; `data/Preferences.kt`, `downloads/{DownloadCoordinator,JobStore}.kt`, `ui/{SourcesScreen,DownloadsScreen}.kt`.
- **Status / owner:** pending / native iOS source and download owner. Android-only change; no iOS verification claimed.
- [ ] Offer Web and Native download methods in Libby settings, independently of original parts/single M4B. Persist the selection, snapshot it per queued loan, and retain it through retries and restarts.
- [ ] Start the selected route from normal download actions; expired Web preparation requires Web preparation again. Never silently authorize through the other route. Preserve existing loans, queued output and completed audio.

## IOS-PLAYER-MOTION-20261209 — Mini-player expansion

- **Android reference:** `786170f1` and preference follow-up `162d9508`; `ui/{App,Player,PlayerSheet,PlaybackMotion}.kt` and `data/Preferences.kt` under `app/src/main/java/app/mybooks/`. Motion reference: the user's 5.9-second video in the task conversation. [Android round-trip recording](https://github.com/user-attachments/assets/677717be-a908-47e1-90ad-d452d617f084).
- **Status / owner:** pending / native iOS Player owner. Native equivalence and rendered interaction verification remain pending.
- [ ] Coordinate mini-player artwork growth into the full cover with the background gradient and bottom navigation movement; delay the title and playback controls until the cover has cleared them. Preserve a continuous reverse transition and drag interruption without duplicate artwork or exposed Library seams.
- [ ] Add an Appearance toggle for the artwork gradient, on by default, and persist the listener's choice across app restarts. Verify both settings during player expansion and collapse.
- [ ] Verify native expansion, collapse and interrupted gestures against the reference video, including control interaction and accessibility availability during the transition. Android evidence does not establish native iOS equivalence.

## IOS-COMPANION-BOOK-20261207 — Companion book (EPUB) with nearby illustrations

- **Android reference:** direct Android source set, `app/src/direct/java/app/mybooks/companion/{LibGenClient,CompanionRanking,EpubAnalyzer,ChapterMatcher,CompanionRepository,CompanionDownloader,CompanionStore,CompanionModels}.kt`, `app/src/direct/java/app/mybooks/ui/{CompanionViewer,CompanionEpubWebView,CompanionImages}.kt`, and the Player toolbar overflow in `ui/Player.kt`.
- **Status / owner:** pending / native iOS Player owner. No iOS or shared-core changes; Android evidence does not establish iOS parity.
- [ ] Replace the Player's history and settings toolbar buttons with an overflow menu (Title Details, Companion book, Listening history, Player settings); keep Cast and Bookmarks as direct actions. Title Details opens the current recording and Back returns to Now Playing without interrupting playback.
- [ ] On first open, search Library Genesis for the audiobook title with an "illustrated" pass followed by a plain pass, rank EPUB candidates (author-compatible, illustrated query, size, year, language), download with progress that survives closing the viewer, and fall back to the next candidate (up to three) when a file is not an EPUB.
- [ ] Analyze the EPUB (package document, spine, nav/NCX, per-document images with dimensions, cover vs illustration vs decoration, front/back matter), match audiobook chapter titles to the table of contents with numeral-aware fuzzy matching and a fraction fallback, and cache the model beside the book file.
- [ ] Show a full-screen reader for the matched chapter with a strip of nearby illustrations (front/end matter chips, current chapter selected), chapter previous/next, jump-to-my-chapter, follow-listening, a sectioned illustration overview grid and a pinch-zoom image view that honours EXIF rotation; offer the next larger or illustrated candidate when the edition has no interior illustrations.
- [ ] Swipe between full-screen illustrations in EPUB reading order. Open the exact occurrence of a repeated image, pan while zoomed, and restore the reader's position on close. “Show in chapter” jumps to the displayed illustration. Android implementation `eab10623` and [gesture fixtures](../../app/src/androidTestDirect/java/app/mybooks/ui/CompanionViewerUiTest.kt).
- [ ] Render EPUB documents with network access blocked (synthetic origin, ZIP-backed resource loading, publisher scripts stripped) and show truthful searching, downloading, not-found, unreachable and error states. Verify populated, text-only, loading and error states at normal text size.

## IOS-LISTENING-INSIGHTS-20261203 — Profile history insights

- **Android reference:** `90f29ec` through `e273143`; `ui/ProfileScreen.kt`, `data/ListeningActivityRepository.kt`, and the associated listening-insights domain/UI tests. [Android verification](verification-2026-12-03-listening-insights.md).
- **Status / owner:** pending / native iOS Profile owner. No iOS or shared-core changes; Android evidence does not establish iOS parity.
- [ ] Present listening history as a native insights sheet with the selected period, daily listening, completed-book pace and ongoing books. Derive every value from recorded sessions/completions; preserve truthful empty states and keep manual read flags out of measured completions.
- [ ] Include retained listening before the selected period when calculating a completed book's days to finish, while keeping the selected period's time/completion totals scoped correctly. Keep per-book player action history accessible and preserve dismissal/navigation.
- [ ] Verify populated and empty native screens, period changes, prior-period completion calculations and player-events navigation at normal text size.

## IOS-LISTENER-REFINEMENTS-20261203 — Library navigation, sleep, statistics and source preparation

- **Android reference:** `31557141`; `ui/{LibraryScreen,LibraryListsUi,ProfileScreen,SourceResultsSheet,SourceSearchSuggestions,BookDetails}.kt`, source search, sleep preferences, and Libby preparation/final processing. No native iOS parity is established by these Android changes.
- **Android follow-up:** implementation `8d11fab`, with still transfer-card artwork in the authorized follow-up release; `ui/{DownloadsScreen,AudioPreparationScene,AudioPreparationArtwork,BookDetails,BookDetailPreview,DiscoverScreen,App}.kt`, `downloads/LibbyAudioConverter.kt`, and the normal `scripts/ui_design_check.py --case book-details` harness. Publication is tracked by the deployment receipt.
- **Status / owner:** pending / native iOS Library, Player, Profile and Sources owners.
- [ ] Open Continue playing as a dedicated list and restore the preceding Library view on Back. Space and round All lists rows while preserving list membership, listening progress and existing navigation state.
- [ ] Offer Open book details from cover long-press actions in both Library and Player, keeping the existing playback and artwork actions.
- [ ] Offer optional automatic sleep after a chosen local time when playback starts while charging. Apply the sleep mode only to that playback session, preserving the saved manual sleep preference; define and verify native iOS charging/background behavior without claiming Android lifecycle parity.
- [ ] Offer rolling 30-day, six-month and twelve-month listening statistics plus the current calendar year. Preserve the selected period and derive totals from actual listening records.
- [ ] Show measured transfer bytes/rates and phase progress in themed Downloads cards; distinguish transfer startup, joining/preparing, checking and saving. Keep the Pond Reader illustration still in transfer cards while allowing animation in the dedicated preparation view; genuine progress still changes its workload. Keep preparation part counts and available cancellation controls. Retain account/card isolation and actual playback verification.
- [ ] Probe independent Libby parts with at most two concurrent workers, preserve input order, and await native cancellation before releasing shared native state or deleting temporary files. Retain compatible MP3 stream-copy, ordered chapters, full output decoding and AAC fallback. Android emulator evidence on 44 × 60-second MP3 parts: pre-probing fell from 7.05 to 3.50 seconds on the first pass and 6.99 to 2.06 seconds warm; full conversion improved 4.0% and 12.8%, with identical compressed-packet hash, duration and 44 chapters. Verification still dominates; these fixed-order emulator measurements do not establish physical-phone performance.
- [ ] Search Soulseek only after an explicit action, keeping peer search latency out of general book-detail lookup. Build the query from the real work title plus author before stripping series/marketing decorations, and never append the same author surname twice in shorter-search suggestions. Show each peer recording's own file type, reported bitrate and size in search results. Native Soulseek integration remains separately tracked below.
- [ ] Follow-up source eligibility: turning a source off hides its manual search, cached recording offers, provider disclosures and open source-search sheets in catalog and saved details. Preserve downloaded books and offline playback. Cover off/on/off transitions and stale responses in the normal native book-details harness, rather than relying only on isolated source-card fixtures.

## IOS-SOULSEEK-20261202 — Native Soulseek peer-to-peer download source

- **Android reference:** branch `t3/seeker-book-source` rebased on `3c657917`; `sources/soulseek/`, `downloads/{DownloadCoordinator,TransferModels,UrlRules}.kt`, `sources/{DetailCatalogSearch,DiscoverySelection,SourceRegistry}.kt`, `data/SourceOrderPreferences.kt`, `ui/{App,BookDetailOfferFacts,BookDetailSourceCard,BookDetails,LibrarySourceFilter,SourceLogo,SourcesScreen,WelcomeScreen}.kt`, `support/Diagnostics.kt`, `AudiobookApp.kt`, and `res/drawable/source_logo_soulseek.xml`.
- **Status / owner:** pending / native iOS Sources and Downloads owners. No iOS or shared-core changes. Android verification: 41/41 Soulseek unit/socket/coordinator tests, full JVM unit suite + `lintDebug`, isolated emulator UI captures, plus live user-authenticated Soulseek search, peer download, playback, and deletion verified on Android emulator.
- [ ] Implement an opt-in, download-only Soulseek P2P source (compatible with existing Soulseek/Seeker credentials, off by default behind the one-time source terms prompt, placed immediately after AudiobookBay in default source order). Keep it out of broad Explore/Discover broadcasts and metadata enrichment; query peers through an explicit Book details search action when enabled and signed in (plus explicit Soulseek-filtered search), grouping peer audio files by folder with truthful size/duration/format/bitrate/availability facts and never inventing cover, synopsis, series, or narrator metadata.
- [ ] Download selected peer folders through the native Downloads queue with per-file byte-offset resume, strict audio magic-byte sniffing, and non-destructive attachment to the target saved book (preserving work metadata from other catalogs).

## IOS-LIBBY-DOWNLOADS-SOURCES-SECTIONS-20261202 — Libby multi-part download reliability and Sources section grouping

- **Android reference:** `uncommitted on 538a53c0` (branch `fix/libby-downloads-and-sources-sections`); `sources/libby/{LibbyClient,LibbyEmbeddedReader,LibbyWebRecovery,LibbyBrowserTransfer,LibbyPartAssociation,LibbyProtocol}.kt`, `downloads/{DownloadCoordinator,LibbyAudioConverter}.kt`, `ui/{LibbyBrowserActivity,SourcesScreen}.kt`.
- **Status / owner:** pending / native iOS Sources and Downloads owners. No iOS or shared-core changes. Android verification: 8/8 Node JS tests, 144/144 targeted JVM unit tests, 19/19 isolated emulator instrumentation tests (`LibbyConversionPlaybackTest`, `LibbyPreparationPresentationTest`, `LibbyDownloadRecoveryUiTest`, `LibbyManagementScreenTest`), 0 lint errors in modified files, and live emulator Sources custom-order verification; live paired Libby account download remains pending user setup code.
- [ ] Keep Sources ordered by section (`Audiobook sources` before `Metadata & recommendations`, and contiguous groups in grouped layouts) before applying saved custom source order so adding new sources never splits section headings.
- [ ] Make Libby preparation resilient to large multi-part books (e.g. 48+ spine segments): scale timeouts with part count, exclude already-claimed URLs from prioritized per-part candidates, allow transient probe retries and seek retries, sync existing browser sessions / clone across multi-card accounts before requiring manual sign-in, and match `baseKey`/`preferredKey` library keys.
- [ ] Make Libby part downloads resilient: support bounded concurrent downloads with per-part retries, byte/part progress, `*.cdn.overdrive.com` allowlist, relaxed weak/missing ETag comparison, equal-duration chunk support with duplicate-content checks, and lossless MP3 copy when parts include embedded cover art.

## IOS-LIBBY-MULTICARD-20261201 — Multiple simultaneous Libby library cards

- **Android reference:** uncommitted on `81b95c86` at verification; landed as part of the single Libby multi-card + Hoopla batch commit on `feat/libby-multicard-hoopla`; `sources/libby/{LibbyClient,LibbyLibraries,LibbyProtocol}.kt`, `sources/SourceRegistry.kt`, `ui/{LibbyAccountSheet,LibbyLibrarySheet,BookDetailSourceCard,BookDetails,App,SourcesScreen,WelcomeScreen,PickBooksScreen}.kt`, and `AudiobookApp.kt`. [Android evidence](verification-2026-12-01-libby-multicard-hoopla.md).
- **Status / owner:** pending / native iOS Sources and Downloads owners. No iOS or shared-core changes.
- [ ] Store and sync multiple paired Libby accounts/chips simultaneously in encrypted storage (`chip/sync` aggregation across accounts), deduplicating re-paired overlapping cards by card ID and supporting scoped single-account disconnect without purging unrelated cards or their browser transfers.
- [ ] Allow managing multiple selected Libby libraries (add/remove, auto-merge connected card libraries without overwriting explicit user selections), search selected libraries concurrently with `libraryKey:titleId` scoped IDs, and merge subjects across up to three active libraries while preserving per-library browse scope.
- [ ] Show library and conditional card disambiguation on loans, filter chips by library when multiple libraries or loans exist, render separate per-library Libby comparison cards in book details, and keep card-scoped lending, download, and browser-recovery routing strictly isolated to the owning account/card.

## IOS-HOOPLA-20261201 — Hoopla Digital native source and offline Widevine playback

- **Android reference:** uncommitted on `81b95c86` at verification; landed as part of the single Libby multi-card + Hoopla batch commit on `feat/libby-multicard-hoopla`; `sources/hoopla/`, `data/SourceOrderPreferences.kt`, `downloads/{DownloadCoordinator,JobStore,TransferModels,UrlRules}.kt`, `playback/{AudioService,ProtectedOfflinePlayback}.kt`, `sources/NativeSourceIntegration.kt`, `ui/{App,BookDetailSourceCard,LibrarySourceFilter,SourceLogo,WelcomeScreen,WorldCatLookupAction}.kt`, and `res/drawable-nodpi/source_logo_hoopla.png`. [Hoopla research](../research/2026-12-01-hoopla.md) · [Android evidence](verification-2026-12-01-libby-multicard-hoopla.md).
- **Status / owner:** pending / native iOS Sources, Downloads, and Playback owners. No iOS or shared-core changes.
- [ ] Support anonymous Hoopla audiobook catalog search, genre browsing, and title detail via GraphQL (`patron-api-gateway.hoopladigital.com/graphql`, `kindId: 8`) without fabricating availability when signed out, plus authenticated patron sign-in (`/core/tokens`, `/core/users`), patron-card selection, `CurrentlyBorrowed` sync, and borrow/renew/return actions with `"Open in Hoopla"` fallback.
- [ ] Implement protected Hoopla playback and offline downloads using iOS-native DRM equivalents (**FairPlay Streaming / `AVContentKeySession`** or platform-authorized encrypted offline playback equivalent instead of Android's Widevine `OfflineLicenseHelper` + `DashDownloader`). 
- [ ] Place Hoopla immediately after Libby in the default source order across Sources, Explore filters, and recording comparison cards, using the bundled official logo asset.

## IOS-CAR-AUDIO-20261129 — Car browsing and chapter playback

- **Android reference:** `255bc367`, landed from PR #64; `playback/Driving{MediaService,Catalog,ArtworkProvider,BridgeCommands,ChapterClock}.kt`, `AudioService.kt` and `SessionChapterLabel.kt`. [Android evidence](verification-2026-11-29-android-auto.md).
- **Status / owner:** pending / native iOS playback owner. No iOS or shared-core changes.
- [ ] Evaluate native CarPlay audio browsing and platform eligibility. Offer downloaded, readable recordings with saved covers, Continue listening and whole-book progress; acquisition and account setup remain on the phone.
- [ ] Keep one underlying player and durable listening position. Provide chapter selection, chapter-relative time and configured rewind/forward controls on the car surface without changing the phone player's clock.



## IOS-AUDIBLE-STOREFRONTS-20261129 — All Audible stores

- **Android reference:** branch based on `2a3f60cd3c0e9176ebb31a0668597f357505dd92`; `sources/audible/AudibleModels.kt`, `AudibleMarketsTest.kt` and `AudibleSourceTest.kt`. [Storefront contract](audible-source.md#storefronts). Android retains US/UK/DE IDs and adds CA/BR/FR/IT/ES/AU/IN/JP.
- [ ] Extend native iOS `AudibleMarket.all` with all 11 storefronts and the documented marketplace IDs; preserve saved account identifiers.
- [ ] Verify selected/restored storefront routing for sign-in, callback validation, registration, catalog, library, download metadata/licensing, refresh and sign-out.
- [ ] Check the native picker with the longer store list and retain access to cancel/sign-in controls. Run affected native tests and record evidence. Android's focused JVM protocol checks do not establish iOS parity.

## IOS-WEEKLY-BACKUP-20261126 — Optional rolling document backup

- **Android reference:** `38123bb`, released in `v2026.11.26`; `data/WeeklyBackupManager.kt`, `ui/{BackupScreen,WeeklyBackupSection}.kt` and `res/values/weekly_backup_strings.xml`. [Android acceptance evidence](verification-2026-11-26-weekly-backup.md) covers document identity, truncation, scheduling, recovery and UI states. No iOS or shared-core source changed.
- [ ] Offer an optional weekly backup in Backup & restore, preserving manual save/restore. Select or create one document through the native picker, explicitly confirm existing-file replacement, save immediately and keep updating that same file. Provide disable, change file, last success, error recovery and an immediate backup action.
- [ ] Choose a native iOS document/background scheduling equivalent and explain OS scheduling delays and provider availability. Preserve portable-backup exclusions; do not imply version history, cloud-upload confirmation or cross-device synchronization. Verify persisted access and native success/failure flows before marking parity complete.

## IOS-COVER-SEARCH-20261210 — Choose artwork for a saved book

- Android reference: `e131da40` in `ui/{ChangeCoverArt,CoverSearchSheet}.kt`, `sources/{CoverSearch,InternetArchiveCovers}.kt` and `data/UserCover.kt`.
- [ ] Offer matching artwork from enabled catalogs and Internet Archive, show its source, and apply the listener’s selection to the saved book. Keep the native image picker available offline and preserve audio and progress.

## IOS-LIBRARY-LISTS-20261120 — Named library lists

- **Android reference:** current integrated work in `data/{Library,LibraryLists,LibraryBackup}.kt` and Library/detail UI. Verification is pending; this entry does not establish iOS parity.
- [ ] Support custom named lists with many-to-many membership in existing library recordings, an All lists view and a Default view for unfiled books. Preserve completion, progress and audio. Explicit assignment to one or more custom lists saves a read-status-only record to Library and protects it from later rating undo/removal; passive migration and empty assignments leave read-status-only records unchanged.
- [ ] Make membership edits atomic; deleting a list keeps books. Preserve narrow legacy saved/download identity aliases without merging unrelated recordings.
- [ ] Include lists in portable backups; read older documents, remap restored book IDs, merge lists by stable IDs and keep newer local names. Remove library data also removes lists.
- [ ] Revisit the completed-book detail and list picker in native iOS layouts after Android behavior is verified. Android APK downloading and package-installer handoff are platform-specific and are not an iOS parity requirement.


## IOS-RECORDING-CARDS-20261119 — Compact comparisons, prices and listener progress

- **Android reference:** `8f507c1`, based on `cf493cb1`; paths under `app/src/main/java/app/mybooks/`: `ui/{BookDetailSourceCard,BookDetails,DownloadProgressIndicator,DownloadsScreen,Player}.kt`, `ui/sources/KoboAcquisitionActions.kt`, `sources/{libro,kobo,downpour,purchase}/`, and `playback/ChapterNumbering.kt`.
- **Status / owner:** pending / native Sources, Downloads and Player owners. Android-only changes; no shared-core or iOS edits. [Android checks and screenshots](verification-2026-11-19-recording-cards.md).
- [ ] Use a compact native recording comparison with edition selection, recording-specific prices/facts and clear ownership actions. Preserve one primary acquisition group and exact source boundaries.
- [ ] Retain explicit unavailable, signed-out and confirmed ownership states. Treat exact Kobo ownership separately from other owned editions. Default currency-omitted Libro public amounts to USD while preserving explicit currencies.
- [ ] Simplify unambiguous repeated filename-style chapter labels without changing timing or playback identity.
- [ ] Show active transfer progress with native motion and retain indeterminate startup behavior until measurable progress exists.

## IOS-LISTENER-FOLLOWUPS-20261118 — Offline status, source matching, and series actions

- **Android reference:** commits `c304370` through `252451d`, based on `5800588`; focused paths under `app/src/main/java/app/mybooks/`: `ui/{App,LibbyAccountSheet,LibbyLoanAcquisition,SeriesDetailScreen,LibraryScreen,LibraryShelves}.kt`, plus shared source matching in `shared-core/src/commonMain/kotlin/app/mybooks/sources/DetailOfferMatching.kt`. Final paths and Android evidence are recorded in [the verification handoff](verification-2026-11-18-listener-followups.md).
- **Status / owner:** pending / native Sources, Downloads, series, and Library owners. Final Android (1,501 tests, two skipped) and shared-core (46 tests) JVM gates passed. Focused requested UI paths passed; six actual rendered screenshots are linked in the handoff. An unrelated broader Audiobookshelf timeout is recorded separately. Native iOS consumer checks are unavailable on the Linux host. No native iOS parity is established by this batch.
- [ ] Show downloaded/offline and Play from persisted exact-loan audio even after completed queue rows disappear. Route active or recoverable jobs to Downloads. Preserve card/library boundaries and do not claim offline readiness for missing audio.
- [ ] Automatically find ABB **Chrysalis Book 1 - The Antventure Begins** from Audible **Chrysalis: The Antventure Begins: A LitRPG Adventure**, by RinoZ, book 1. Preserve volume/author safeguards and recording-specific facts.
- [ ] Place ordered series books higher in the overview and expose an accessible follow icon with persisted follow state.
- [ ] Offer **Go to series** in Library book menus only with usable series metadata, opening the correctly scoped ordered overview.
- [ ] Use **Mark as not finished** for finished Library books. Persist the unfinished state while preserving the book, audio, progress, bookmarks, and rating.

## IOS-LISTENER-REFINEMENTS-20261117 — Library, source order, player and Profile

- **Android reference:** commit `1a9fbca`; paths under `app/src/main/java/app/mybooks/`: `ui/{App,SourcesScreen,SourceOrderScreen,Player,BookDetails,BookDetailPreview,LibraryProjection,LibraryShelves,ProfileScreen,WelcomeScreen}.kt`, `data/{Library,LibraryOrdering,SeriesReadSelection,Preferences,ListeningActivityRepository}.kt`, `downloads/{JobStore,TransferProgress,TransferService}.kt` and `updates/`.
- **Status / owner:** pending / native Library, Sources, Player and Profile owners. No iOS or shared-core changes. Android integrated QA build and 85 selected JVM tests passed; all seven selected isolated instrumentation tests passed after fixture selector fixes. Root reviewed Profile, Library, Downloads, Sources and chapter drag at normal text size. An opt-in live Libro.fm temporary-target test verified startup and real bytes before cancellation while preserving original audio. A real-catalog native sample-layout test and full-screen review passed. Nine distinct instrumentation tests passed in total; sample audio playback and full Libro.fm download completion remain unverified. [Android evidence](verification-2026-11-17-listener-refinements.md).
- [ ] Reorder Sources by dragging inline, retain keyboard/accessibility move actions and reset; share the persisted order across existing source consumers.
- [ ] Let chapter-sheet list scrolling win while the list has content above; allow downward sheet dismissal at the top and retain Back dismissal.
- [ ] Keep read-status-only series marks in Previously read below normal Library content. Preserve historical Library membership. Explicit Add to library promotes the same record while preserving Finished status and progress. Library unread promotes a status-only row; catalog unmark removes only pristine status-only rows with undo and preserves listener data.
- [ ] Place the outlined sample action beneath the book title for playable previews, retaining recording-specific preview data.
- [ ] Show truthful Libro.fm preparation/connection progress until bytes transfer; do not leave an indefinite determinate zero-percent transfer display before transfer starts.
- [ ] Show a compact Profile update notice only for a newer published version, with version, two-line expandable real release notes and the normal update action. Share one persisted notice preference between onboarding and general settings; retain manual checking. iOS update distribution must follow its platform mechanism rather than copying Android APK delivery.
- [ ] Make Last 7 days inclusive of today and the previous six recorded calendar dates. Match chart buckets to the selected period, use honest day/week/month labels and preserve recording-time dates after timezone travel.

## IOS-LIBRO-SOURCE-ORDER-20261116 — Libro.fm and preferred source order

- **Android reference:** `9c71608` and `e756fc1..d0e04fe`, plus integration in the commit containing this entry; paths under `app/src/main/java/app/mybooks/`: `sources/libro/`, `data/SourceOrderPreferences.kt`, `ui/{SourceOrderScreen,SourcesScreen,SourceLogo,App,BookDetails}.kt` and `AudiobookApp.kt`.
- **Status / owner:** pending / native sources, download and settings owners. No iOS or shared-core changes. [Provider research](../research/2026-11-16-libro-fm.md) and [Android evidence](verification-2026-11-16-libro-source-order.md).
- [ ] Add Libro.fm to native Explore and recording comparisons; keep connection and existing account books under Sources. Open purchases on the exact official product page. Keep blocked catalog access, signed-out, unknown entitlement and exact owned recording states distinct.
- [ ] Encrypt account tokens without saving passwords; sync exact account recording identities and resolve fresh supported M4B delivery through the normal durable Downloads queue. Preserve saved book metadata, existing audio and listening progress. Fixture checks do not establish live account download or playback.
- [ ] After returning from the provider or choosing Check library, refresh exact ownership and automatically check supported delivery. Show Download when ready without queuing audio. Share an account-scoped snapshot for concurrent offers, expire it after two minutes and invalidate it on account changes. Android follow-up `ca96f51..377a519` verifies real owned-recording preflight, not full-book transfer.
- [ ] Let listeners move sources up/down and reset the default order. Persist source IDs independently of discovery switches, account state and source display style; use the preference consistently across source lists, Explore filters and recording offers. Preserve positions for temporarily unavailable sources.

## IOS-LIBBY-OFFLINE-20261116 — Borrowing and download recovery

- **Android reference:** initial UI `0480323`, automatic recovery/race/chapter follow-up `4ae2f89`, default protected preparation `f5a0fe3` (rebased `4e4ec04`); `ui/{LibbyAccountSheet,BookDetails,DownloadsScreen,LibbyBrowserActivity}.kt` and `downloads/LibbyDownloadFailureMessage.kt`. [Android fixture evidence](verification-2026-11-16-libby-offline.md).
- **Status / owner:** Android final live recovery verified for the authorized Deichman loan; iOS pending / native Sources and Downloads owners. No iOS or shared-core implementation changed.
- [ ] Offer native borrow-and-download or hold only for eligible connected-card offers; confirm the exact card/title/library from fresh loans before starting a download. Keep loading, unconfirmed requests and refresh errors explicit.
- [ ] Give refused downloads a primary recovery action only with a verified exact library page; otherwise ask the listener to refresh loans. Keep browser preparation separate from native offline playback.
- [ ] Start confirmed-loan downloads directly in automatic official browser preparation, without a native authorization failure first. Persist a waiting state across restore/cancel and preserve publish/library retry work. Block browser touches/accessibility behind native status and Cancel controls; unlock only explicit sign-in. Android final automatic completion, rendered Activity overlay and isolated interaction checks passed.
- [ ] Preserve direct downloads for already-confirmed loans. Do not add Libby web streaming as native-player parity.
- [ ] Automatically delegate the connected account into an official browser session only for a fresh exact loan, then open and verify that exact card/title/library/edition before preparing parts. Require one trusted visible reader frame, stage/resume once, and invalidate pending callback/code state on cancellation or retry. Keep sign-in as a fallback when delegation cannot complete.
- [ ] Start the first title refresh before accepting resume-driven refreshes; stale generations must not replace the loading/result state.
- [ ] Decode HTML entities once in provider chapter labels before embedding metadata; preserve literal markup and unknown entities. Android's local regression and final regenerated live chapter metadata pass; native iOS remains pending.
- [ ] Verify the corresponding native screens, navigation, live borrowing and downloaded playback on iPhone before marking this batch implemented or verified.

## IOS-PROFILE-LISTENED-FINISHED-20261114 — Playback-only finished count

- **Android reference:** commit `9912432`; paths `app/src/main/java/app/mybooks/data/ListeningActivityRepository.kt` and `app/src/main/java/app/mybooks/ui/ProfileScreen.kt`. [Android evidence](verification-2026-11-14-profile-listened-finished.md).
- **Status / owner:** pending / native Profile owner. No iOS or shared-core code changed.
- [ ] Count distinct works completed by confirmed playback within the selected period. Exclude manual read marks, including existing retained records, while preserving read flags, manual undo and listening duration. Explain the distinction in About activity.

## IOS-PLAYER-LIBRARY-REFINEMENTS-20261114 — Sleep stop marker, OLED mini player, Later releases, Continue shelf, source requests

- **Android reference:** commit `6974fd3` (2026-11-14, on base `7b31b92`). Paths under `app/src/main/java/app/mybooks/`: `ui/{Player,PlayerTimes,PlayerSheet,Theme,LibraryScreen,ReleaseAgenda,SourcesScreen}.kt`, `support/SupportLinks.kt`. **Status / owner:** pending / player, Library, Releases and Sources owners. No iOS or shared-core source changed. [Android verification](verification-2026-11-14-player-library-refinements.md).
- [ ] While a sleep timer runs, fade the unplayed timeline toward its projected stop and mark it with a dot. Minute timers project remaining wall-clock time times playback speed; end-of-chapter uses its book position. Draw only inside the visible chapter/file scope: past the edge fade without a dot, and with unknown length or a stop behind the thumb draw nothing. Keep the ended-session fade.
- [ ] In the pure-black (OLED) theme give the minimized player a barely lifted warm fill (`#1B1511`), including the sheet-to-mini transition; other themes keep their container colour.
- [ ] Render Later upcoming releases as compact cards in the featured style (blurred cover backdrop, cover tile, amber date with days, 48 pt reminder and overflow), about half the featured height.
- [ ] Let the Library Continue listening shelf scroll away with the list instead of pinning.
- [ ] End Sources with a **Request a source** action opening the public repository's `source-request` issue list.

- [ ] **Follow-up (release `v2026.11.14.1`; `git diff 3832bb0 v2026.11.14.1 -- app/src/main/java/app/mybooks/ui/{Player,PlayerTimes,ReleaseAgenda}.kt`):** while a timer is active also fade the timeline just past the stop dot, recovering to full opacity over 60 s of listening (scaled by playback speed; clipped at the edge, ended-session fade unchanged).
- [ ] **Follow-up:** upcoming-release bells sit top-right on featured and Later cards (12 pt top, 16 pt right, 48 pt target); no arrow or bell beside the countdown; overflow lower right; featured reason text bottom-aligned with the overflow dots.
- [ ] **Selected: variant B with revisions** (release `v2026.11.14.1`; `git diff 3832bb0 v2026.11.14.1 -- app/src/main/java/app/mybooks/ui/ReleaseAgenda.kt`): upcoming cards show dates as `Nov 18th` (English ordinals; other locales keep `18. nov`; year only when not current). Featured: white `4 days left` countdown left (32 sp number, 18 sp suffix), amber `Nov 18th` beside the right-hand bell; compact: `11 days · Nov 25th` ( Tomorrow / Scheduled for today / Date passed wording, month-only `December 2026`, unknown `Date to be announced` never show a countdown) on the bell's top row. Featured: 96 dp cover left, 20 sp bold title (3 lines), series and author on separate lines, reason bottom-left aligned with the overflow dots. Later cards keep their compact arrangement with the same date line and separate series/author lines. Released cards unchanged. [Evidence](verification-2026-11-14-player-library-refinements.md#selected-variant-b-uncommitted-on-3832bb0).

Android evidence is synthetic full-screen fixtures on one emulator, not iOS parity or playback.

## IOS-KOBO-NORMAL-DOWNLOADS-20261114 — Account libraries and recording metadata

- **Android reference:** commits `195c548..0db4314` inclusive. **Status / owner:** pending / native source, library and download owners; no iOS implementation is established. [Android verification](verification-2026-11-14-kobo-downloads.md) and [current Kobo workflow](kobo-backup.md).
- [ ] Keep discovery in Explore with source filters. Sources manages connections and existing account shelves. This replaces the earlier Sources **Find books** entry point and standalone Kobo backup workflows.
- [ ] Download an owned Kobo recording from its account shelf or normal book details through the shared queue, reusing the configured audiobook folder and selecting one only when missing. Attach audio to the intended saved book; preserve playable audio, metadata and listening progress.
- [ ] Persist provider artwork for offline use and use matching provider navigation titles, falling back to Chapter N. Repair older Kobo technical chapter labels and missing provider covers during normal sync without renaming audio, changing track URIs or resetting progress; preserve chosen local covers.
- [ ] Queue supported verified Downpour downloads directly. Keep browser/local-import recovery for unsupported delivery and never infer ownership from catalog metadata.

Android evidence covers one real Kobo recording, offline cover/playback and a reconstructed prior-record repair. Positive Downpour transfers use deterministic fixtures. It does not establish iOS parity.

## IOS-NATIVE-STORE-ACQUISITION-20261113 — Source search and saved-book downloads

- **Android reference:** commits `ff7069a..13544cf` (inclusive); paths under `app/src/main/java/app/mybooks/`: `ui/{SourcesScreen,SourcesCatalogSearch,BookDetails,SourceLogo}.kt`, `ui/sources/{NativeSourceUi,KoboNativeUi,KoboAcquisitionActions}.kt`, `sources/kobo/{KoboSource,KoboLibraryRepository,KoboNativeIntegration}.kt`, `sources/downpour/{DownpourDownloads,DownpourNativeUi}.kt`, `downloads/kobo/{KoboBackup,KoboTransferTransport}.kt`, `data/Library.kt` and `AudiobookApp.kt`.
- **Status / owner:** pending / native source, library and download owners. No iOS or shared-core source changed. Android evidence: [native acquisition verification](verification-2026-11-13-native-store-acquisition.md).
- [ ] Provide **Find books** in enabled Kobo and Downpour source details. Keep each submitted query scoped to that provider; open the selected recording in normal book details. Show the bundled official source marks in Sources and source identities.
- [ ] Resolve Kobo owned recordings by account recording identity. A title/author match may offer an explicitly named owned alternative but cannot grant access to a public recording. Add the selected recording through the durable Downloads queue and attach its tracks to the intended saved book without changing metadata, listening progress or originals. Retry resolves fresh account delivery links; signed delivery requests restrict credentials and redirects.
- [ ] Allow Downpour acquisition for its own saved books and selected cross-source offers. Preserve the target book ID, metadata and progress through provider verification, retry, queue publication and local playback. Keep Play-only, unverified and downloadable provider evidence distinct.
- [ ] Keep direct Kobo management backup separate: it saves to a new folder while its page is open and needs explicit single-book folder import. Normal book-detail **Download from Kobo** uses the durable queue and attaches audio automatically.

## IOS-KOBO-BACKUP-20261113 — Local Kobo audio backup

- **Android reference:** commits `7e75a1a..6d3fb95` (inclusive); paths `app/src/main/java/app/mybooks/ui/sources/KoboNativeUi.kt`, `ui/sources/KoboAccountPanel.kt`, `sources/kobo/{KoboAccount,KoboLibraryExport}.kt` and `downloads/kobo/KoboBackup.kt` under the same Java root.
- **Status / owner:** pending / native source and file-import owners. No shared-core contract changed. Android build and rendered checks remain with the current batch verification owner.
- [ ] Connect Kobo through browser activation, check pending activation, sync supported owned audiobooks and back up a selected title to a user-chosen local folder. Encrypt account authorization and restrict it to that account-owned selection; disconnect removes credentials and selection while preserving saved files. Keep private kobodl export/manual link routes optional and unauthenticated. Do not remove audio protection.
- [ ] Show preparation, chapter progress, cancellation, actionable errors and completion with the existing folder-import route. Preserve existing audio, books and progress; do not add library records during backup. Treat export files and signed links as private, transient inputs.

## IOS-BOOK-SUPPORT-20261113 — External store and library actions

- **Android reference:** commits `315111b..8cb1591` on `codex/finished-book-sources`. Paths under `app/src/main/java/app/mybooks/`: `data/{BookSupportLinks,Library,LibraryBackup}.kt`, `downloads/{TransferModels,JobStore,DownloadCoordinator}.kt`, `ui/{BookSupportActions,App,DiscoverScreen}.kt`, `sources/audiobookshelf/AudiobookshelfRepository.kt`, `sources/{SourceRegistry,NativeSourceIntegration}.kt`, `sources/{downpour,kobo}/`, `ui/sources/{NativeSourceUi,KoboNativeUi}.kt` and `AudiobookApp.kt`.
- **Status / owner:** pending / native book-details and library owners. Android implementation does not establish iOS parity. [Source research and live checks](../research/2026-11-13-kobo-worldcat.md) own provider evidence and limitations.
- [ ] Offer native Downpour and Kobo catalogs alongside Goodreads purchase options and WorldCat search. Downpour cards automatically inspect matching visible official-page controls using the browser's current session. Keep unverified, signed-out, observed library access, app-only and downloadable states distinct. A Play control establishes library access, not transferable audio. Show Download only after matching the recording to a scoped full-audio library control, then require the user's provider download gesture for the ordinary-file handoff. Expire/invalidate verification across time and session changes; unsupported hosts or protected delivery use official browser download/local import or the provider app. No title-only or absence-based ownership inference. Treat a settled explicit empty-library notice as an observation, not proof that a title is unowned; exclude loading, filters and hydrated shelf items. Wait for loaded signed-in shelf evidence before checking an exact product, retaining that sign-in fact separately from title ownership.
- [ ] Keep Kobo public search and exact audiobook-product lookup/add-details, with in-place browser fallback preserving the submitted query. Official Kobo library sign-in does not establish Kvekk download capability. No supported Kvekk Kobo activation or audio export was verified. Preserve unknown recording facts, prices and entitlements.
- [ ] Show the persistent heart insight below Listen again for finished, liked books only when a recorded completed acquisition establishes AudiobookBay origin, including existing likes. Remove it after unlike or unfinish. Show matched native edition actions and provider-returned retailer links, distinguishing known audiobook versus unknown format; retain successful public links during failed refresh. Keep WorldCat with library sources beside Libby, outside purchase rows. Do not infer acquisition origin from enriched catalog metadata or unknown legacy records.
- [ ] Preserve acquisition-source provenance through downloads and local library updates without changing existing audio, progress or completion state. Portable backup drops local acquisition IDs, URLs, kinds and source provenance, so restored books must not acquire support-prompt eligibility from that backup. Keep provider-specific recording facts separate.

## IOS-LISTENER-DISCOVERY-SETTINGS-20261111 — Discovery and listening controls

- **Android reference:** `cde81e3..d567848` on `codex/listener-discovery-settings`; paths under `app/src/main/java/app/mybooks/`: `ui/{SourcesScreen,SourcePresentation,BookDetailSourceCard,ProfileScreen,PlayerSettingsSheets,PickBooksScreen,ExploreDialScreen,RecommendationListRow,SeriesReadSelectionSheet}.kt`, `data/{DiscoveryRepository,PickBooksFeed,CatalogPickFeedProvider,RecommendationArchive}.kt`, `sources/{RecommendationOwnership,ExploreDialRanking,PersonalDiscovery}.kt` and `app/src/main/res/values/backup_strings.xml`.
- **Status / owner:** pending / native discovery, Profile and playback owners. Android implementation and verification do not establish native iOS parity. No iOS source or shared-core contract changed in this batch.
- [ ] Show an external-open glyph on the unowned Audible store action; route Goodreads to its public shelf import rather than a password form. Keep public profile limits explicit.
- [ ] Keep a compact Languages subtitle and separate Profile time/book statistics, a seven-day chart from actual activity, existing period/history controls, and an honest empty state.
- [ ] Exclude all library-owned works, including unread and newly added books, from recommendations. Match recording IDs and established cross-source work identity without merging different volumes or unrelated colon titles.
- [ ] Classify Close, Step out and Far out into disjoint work sets. Support long-press recommendation actions and separate Archive from recommendation-only thumbs-down feedback; neither action marks a book finished.
- [ ] Dismiss read confirmations after three seconds while retaining explicit Undo and Done actions.
- [ ] Add a private Fresh start rating session with its own random feed, ratings and navigation state. Keep persistent library/ratings unchanged until an explicit Add to library; end/reset discards private state and restores the normal session.
- [ ] Group player settings under Display and Skip buttons, retain Time display navigation, and show independent saved rewind/forward values with all existing choices.

- [ ] Profile title typography preview (`ea11046..636c213`): duration alone bold; smaller Medium “listened” and underlined selected period share a baseline, with a small chevron, one 2-physical-pixel underline spanning only the accented period word; “this” is neutral; the accented chevron is unlined; All retained accents/underlines its full label, and 48 dp period target. Finished count is bold inline with smaller Medium singular/plural book(s) finished; date/since rows and the separate undated finished-library row are removed; History-to-divider spacing is reduced by 8 dp, with 8 dp added above the History/About row. [Android preview evidence](verification-2026-11-11-profile-title-typography.md).

## Native implementation checkpoint — 0.6.0 (23)

The previously requested broad feature batch is implemented and bounded-verified; [native 0.6 evidence](../../ios/verification-2026-11-10-ios-0.6.0.md) records119 distinct passing native cases, actual contextual normal-text journeys and exact fake-service component boundaries. The historical unchecked lists below preserve original acceptance detail; they are not a statement that all listed code is missing.

| Group | Current implementation / verified boundary |
|---|---|
| Discovery, rating and series | Distance/Fresh Start, guarded rating/Undo/provenance, interested membership, Following cache/order, shared live series route, language filters, topic/tag/cover-wall views implemented; deterministic source/projection tests and sampled real navigation passed. |
| Releases and activity | Market/date-precision agenda, opt-in scheduler/deep-link/reveal contracts, source/market reconciliation and confirmed local listening ledger implemented. Actual retained-agenda source toggle passed; delivery and physical listening are not proven by scheduling/clock tests. |
| Library care | Exact complete reviewed folder reconnect and per-file/bulk explicit deletion with authority/shared/stale safeguards implemented; generated-file invariants passed and actual review Close kept original audio hash. |
| Optional providers | Libby connection/loans/offline/multipart, ABS account/browse/stream/offline/progress/upload, LT two-liked-work recommendations/quota/cache implemented. Fake transport/coordinator and useful production-view component tests passed; live account breadth remains unverified. |
| Output | Native AirPlay plus local-file Google Cast handoff and revocable LAN ranges implemented. Software handoff/range/cancellation tests passed; physical receiver/output unverified. Local Cast serving pauses on background; provider streaming does not promise phone DSP effects. |
| Newly arrived upstream refinements | IOS-TEST-ROUND-20261110 immediately below remains pending. Later Android UI changes were preserved by merge, not silently claimed ported. |

## IOS-ABB-ROWS-20261111 — Resolve torrents after long tracker tables

- **Android reference:** `021e856`; focused paths `app/src/main/java/app/mybooks/sources/plugins/html/HtmlParsers.kt` and `app/src/test/java/app/mybooks/sources/plugins/html/HtmlAudiobookBayPluginTest.kt`.
- **Status:** Android implemented; native pending. [Android evidence](verification-2026-11-11-abb-infohash.md).
- [ ] In `ios/MyAudiobooks/Sources/HTMLSourceRuntime.swift`, scan all detail-table rows of the bounded HTML response rather than truncating at 200, so a late info hash remains discoverable.
- [ ] Bound retained tracker values by configured `maxTrackers`, preserving valid distinct URLs and rejection of conflicting explicit-magnet/table hashes. Cover hundreds of tracker/file rows before the hash.

## IOS-TEST-ROUND-20261110 — Book sources, source search, series shelves, Explore at scale

- **Android reference:** `f373048..bad02a1` on `washi/test-round-nov10-fixes`; focused paths under `app/src/main/java/app/mybooks/`: `ui/{BookDetails,BookDetailSourceCard,GoodreadsRating,Format,SourceResultsSheet,SourceSearchSuggestions,LibraryShelves,LibraryScreen,ExploreDialScreen,RecommendationListRow,DiscoverScreen}.kt`, `sources/{ExploreDialRanking,PersonalDiscovery}.kt`.
- **Status:** Android implemented, unit-tested and checked on the emulator. Native pending.
- [ ] Book details: a future release date gets an accented Releases cell with a calendar icon and an "in N weeks" pill; the language tag sits above the library status; every "More results" has a search icon and reads "Show results" when a source found books but none matched.
- [ ] Book details sources: audiobook sources first (AudiobookBay, then Libby, including the `no.deichman.libby` plugin), metadata sources (Goodreads, AudiobookDB, Open Library) in a separate "Book info" group; "Add to library" is a filled button.
- [ ] Source search sheet: Explore-style rounded field with clear and search buttons, cursor at the end, no help text, "Best match" only with results; no results offers tappable shorter titles (title + number, title, series, author).
- [ ] Library: the shelf for books outside a series is called "Standalones"; series shelf cards drop the series name ("Book 9: …"), allow 3 title lines.
- [ ] Explore with ~500 library and ~3000 catalog books: rank, key and filter off the UI thread; filling visible slots stops at the first free picks; Your recommendations shows placeholder rows while loading instead of a brief empty message; Mark as read and Undo update the list at once without waiting for the next ranking.

## IOS-REVIEW-20261110 — Series bouquet, Following notice, Explore row, language filter

- **Android reference:** uncommitted on `088a246`; focused paths under `app/src/main/java/app/mybooks/`: `ui/{SeriesDetailScreen,RelatedBooksSheet,FollowingShelves,RecommendationListRow,ExploreDialScreen,GoodreadsRating,LanguageSettingsScreen,ProfileScreen,DiscoveryHome,DiscoverScreen}.kt`, `sources/BookLanguage.kt`, `data/LanguagePreferences.kt`.
- **Status:** Android implemented, native pending. Android build and rendered checks remain with the designated verifier.
- [ ] Series detail fans up to 5 existing covers with centred title, author and progress, and no partial-catalog banner.
- [ ] Following shows one catalog notice with Retry; per-author retry appears only for empty failed authors.
- [ ] Explore list rows use a compact title, narrator links, provider rating such as "4.7 ★ (9k)" plus release, Mark as read toggle and Mark series as read… menu, and no source line. Explore list rows show at most 3 narrator names, then '…'.
- [ ] Mark as read in Explore shows a 'Marked read · Undo' notice; Undo restores read flags and removes untouched books the action added (single book and series sheet).
- [ ] Profile → Languages lists English, Norwegian, Spanish, German, French, Swedish, Danish, Dutch, Italian, Portuguese first, then the remaining languages and keeps unknown languages by default. Apply the filter to discovery surfaces and search with hidden-count reveal, never to Library.

## IOS-EXPLICIT-AUDIO-DELETE-20261109 — Reviewed permanent file deletion

- [ ] **Finished archive follow-up (2026-11-26):** Android commit `b59bee1`, paths `sources/audiobookshelf/{AudiobookshelfRepository,AudiobookshelfStore}.kt`, `data/AudioFileDeletionEngine.kt`, `ui/{App,AudiobookshelfUploadAction}.kt`. Offer the reviewed finished-book upload/delete action; wait for indexing, verify complete bytes before cleanup, retain shared/changed/inaccessible files, and preserve same-book remote playback, progress and history. Android: nine deterministic archive instrumentation cases, one complete-screen interaction case plus spacing recheck, and 13 deletion-engine JVM tests passed. Native iOS implementation and verification remain pending. See [listener behavior](library-care.md).

- **Android reference:** uncommitted on `bd31d04`; focused paths: `app/src/main/java/app/mybooks/data/{AudioFileDeletionEngine,AndroidAudioDeletionAccess,MediaAudioItem}.kt`, `ui/LibraryFileDeletionFlow.kt`, and the Library/App routing. Native verification is pending the designated verifier; Android permissions are not an iOS authority model. Behavior home: [library care](library-care.md).
- [ ] Offer a separate explicit permanent deletion review naming distinct imported/downloaded originals, require exact writable authority and reconfirm after grants, and keep files referenced by unselected books. Reject collection/folder/query targets and unverifiable aliases.
- [ ] Verify individual file removal before replacing its exact chapter slot with a missing-audio reference. Preserve library records, metadata, original duration/size, progress, completion, notes/bookmarks and history. Report partial results, keep failed references, reconcile completed work on cancellation, and retry only remaining real files. Ordinary remove-audio/library-removal paths remain conservative.

## IOS-FOLLOWING-SHELVES-20261109 — Author catalogs in Following

- **Android reference:** uncommitted on `bd31d04`; focused paths: `app/src/main/java/app/mybooks/ui/{DiscoveryHome,FollowingShelves}.kt`, `app/src/test/java/app/mybooks/ui/FollowingShelvesTest.kt`.
- **Status:** Android source implemented; focused tests, build and contextual render/interaction checks pending the designated batch verifier. Native iOS work pending. Behavior home: [personal discovery](personal-discovery.md).
- [ ] Give each followed author a horizontal recording shelf and a heading/arrow opening that author's detail, with Unfollow in detail. Preserve series/narrator entries, their navigation, and existing library data.
- [ ] Sort released recordings newest first, then upcoming dates, then undated recordings. Persist the global Recent releases/Alphabetical choice; Recent releases sorts authors by latest already released recording, so distant preorders and bibliographic metadata dates cannot elevate them.
- [ ] Load per-author cached/current catalogs even when Following is visited before For you, with at most two active target queries and source/market scoping. Keep exact author matching, recording-specific facts, usable cached results on failures, explicit checking/empty/undated/error states, and retries.

## IOS-FOR-YOU-20261109 — Explore Dial, finished ratings, and personal discovery

- **Android reference:** uncommitted on `bd31d04`; focused paths under `app/src/main/java/app/mybooks/`: `ui/{DiscoverScreen,ExploreDialScreen,PickBooksScreen,RecommendationListRow,DiscoveryHome,ForYouShelves,ReleaseAgenda}.kt`, `sources/ExploreDialRanking.kt`, and `data/{DiscoveryRepository,Library,FinishedRatingActions,FinishedRatingOrigin,PickBooksFeed,LibraryBackup}.kt`. Focused Android tests: `app/src/test/java/app/mybooks/{sources/ExploreDialRankingTest,ui/ForYouShelvesTest}.kt`; contextual fixtures: `app/src/androidTest/java/app/mybooks/design/`. Inspect `git diff bd31d04 -- <paths>` for the integrated batch.
- **Status:** Android source implemented; build, focused JVM tests and rendered checks pending the designated batch verifier. No native iOS parity claim. Behavior reference: [personal discovery](personal-discovery.md). Android evidence and verification limits belong to the designated batch verifier; this entry tracks pending native work.
- [ ] Implement native Explore Close to home / A step out / Far afield with evidence-based explanations, source-attributed rating strength and volume, explicit-dislike exclusion, and honest thin-signal/unsupported states. Far afield needs a supported affinity bridge, not genre distance alone.
- [ ] Preserve visible recommendations for each source/dial/category session, expose newly eligible items explicitly, and append without replacing viewed covers. Keep source/genre/author/series browsing reachable through progressive disclosure.
- [ ] Add a separate session-only genre fresh start that ignores library habits, follows, and verdicts for ranking, visibly identifies the active mode, and ends without deleting personal data. Preserve explicit dislike exclusion according to the Android contract.
- [ ] Open a dedicated Search destination from Discover’s magnifier with a native Back arrow inside the leading end of the high, rounded search field. Hide the Discover title/tabs and rating shortcut while typing or viewing results; arrow/system Back returns directly to the exact For you, Following, or Explore origin. Retain source filters, sorting, detail navigation, and the Library query handoff. Android paths: `ui/{App,ExploreSearchSession,DiscoveryHome,DiscoverScreen}.kt`; native verification remains pending.
- [ ] Provide the finished-rating entry and dedicated cover grid: tap liked, hold disliked, separate title/author preview, consistently rounded artwork/placeholder/pressed bounds, visible button alternatives and native accessible actions. Save Finished plus verdict durably, toggle repeated verdicts, and offer Undo that restores prior feedback/read state without undoing later playback.
- [ ] Keep preview opens neutral. Add to library remains a strong signal; Interested remains a separate lighter signal set from preview. Keep the single Add/Added and Interested row pinned above the detail sheet’s bottom/system inset, immediately reachable on first open even with long titles, with a filled shortlist icon/state for Interested and no duplicate lower action. Preserve separate Interested and Rated lists, source-specific recording facts, preview metadata, and normal book details/acquisition actions.
- [ ] Put one nearest known upcoming recording inline in For you, with a subdued cover-derived dark backdrop, a compact two-column header with fixed96/112dp clean square jacket beside a two-line bold title/arrow and prominent date, followed by an inline countdown/unit and distinct adjacent 48dp reminder action, overflow/hide, and See agenda. Keep the text field clear of artwork and retain honest unknown-date/cover states. Share the agenda's explicit opt-in and denied-notification behavior; scheduled dates never assert availability.
- [ ] Add a short Because you liked/finished shelf only when a named seed actually contributes the recommendation. Exclude disliked/hidden and saved works; omit the shelf when no supported matches exist.
- [ ] Add New from Audible only for relevant recordings with their own exact release date in the last two calendar months and matching official marketplace provenance. Keep existing series/library shelves and recording-specific facts.

- [ ] Show rating badges optimistically for liked/disliked/clear, sequence durable writes and Undo in gesture order, roll back failed saves, and retain pending writes when leaving the rating screen. Keep completion notices overlaid so the grid does not jump; title/author previews have a visible arrow. Move expensive feed reranking and Following catalog preparation off the UI thread and keep viewport freezing independent of the scoring lock.

- [ ] Keep a distinct compact rating stage with See recommendations opening the tailored Dial-ranked list. Use larger covers, untruncated titles, author, known narrator/tags, separate source ratings/counts and exact recording dates. Keep preview, Interested and explicit Add to library actions; opening the list must not rate or save anything. Preserve stable list paging, separate scroll anchors, Rate more, native Back, current likes and live source retrieval. Distinguish the rating notice's Dismiss action from the stage transition.

- [ ] Persist the first active rating's pre-rating membership/completion provenance using local record IDs, progress fences and addition integrity hashes. Switching verdicts keeps that baseline; unrating restores guarded prior flags and removes only pristine rating-only additions. Preserve independent saves/manual completion, audio/downloads, notes/bookmarks, playback/history and later edits. Undo clear/rating must respect later operations and rapid toggles, including after restart. Treat legacy/imported feedback without provenance conservatively, and strip local removal authority from portable feedback.

- [ ] Show a noninteractive bookmark on rating covers for actual Library membership, including unfinished works and matched editions. Keep it distinct from immediate liked/disliked badges, announce In your library, and never infer membership from Interested alone.

## IOS-LISTENING-RELEASES-20261109 — Agenda, series, activity, and cover walls

Latest Android row refinement: uncommitted on `93b9447`; `ui/{SeriesDetailScreen,SeriesEditionList}.kt` and `app/src/androidTest/java/app/mybooks/RelatedBooksSheetTest.kt`. Native read/language/edition-row parity remains pending; Android compile, interaction and contextual capture checks belong to the designated verifier.

- **Android reference:** `469dd59..0d3ebe8` on `codex/listening-releases` (parent `469dd59`, including the committed activity ledger). Paths under `app/src/main/java/app/mybooks/`: `sources/{ReleaseEvidence,SeriesAuthorIdentity}.kt`, `data/{ReleaseRepository,SeriesReadSelection,ListeningActivityRepository}.kt`, `releases/`, and `ui/{ReleaseAgenda,SeriesDetailScreen,CoverWall,GoodreadsRelatedScreen,DiscoveryHome,DiscoverScreen,RelatedBooksSheet,ProfileScreen}.kt`.
- **Status / owner:** pending / native discovery, playback, and Profile owners. Android branch implementation is not a publication or verification claim. Behavior: [personal discovery](personal-discovery.md); activity retention and backup scope: [library care](library-care.md#listening-activity).
- [ ] Present recording-and-market release evidence with date precision and separate availability, the compact Discover entry, agenda tabs, full covers, and selected-recording details.
- [ ] Port opt-in local reminder persistence, permission denial, date/source/market reconciliation, silent baselines, grouped reveal suppression, and notification deep links using native scheduling. Android's inexact 10:00 device-local alarm is a platform implementation, not an iOS delivery guarantee.
- [ ] Use one ordered series overview for Library, Explore, Following, and details, with complete-author scope, edition facts, extras/conflicts, conservative next unread, local Resume/Play versus Find audio, read review/undo, offline saved members, and exact Back restoration. Keep Read/Unread, the displayed recording’s language, and its edition-count/chevron control together on one row below each book’s details; preserve edition expansion and recording-specific metadata.
- [ ] Add a confirmed-playback ledger and Profile periods/session History with a visible tracking boundary, 365-day local retention, separate undated read flags, collection/clear controls, and no historical or backup backfill. Preserve later playback when undoing a manual read action.
- [ ] Offer cover walls for provider Similar books and actual topic results, retaining provider order, conservative work matching, readable titles, list fallback, and standard details. Keep ordinary text search behavior.

## IOS-REVIEW-20261108 — Detail queries and series editions

- **Android/shared reference:** uncommitted on `e9ba421`; focused paths: `shared-core/src/commonMain/kotlin/app/mybooks/sources/DetailOfferMatching.kt`, `SeriesEditions.kt`, `app/src/test/java/app/mybooks/sources/DetailOfferMatchingTest.kt`. Design: [review plan C1/C3](review-round-2026-11-08-plan.md).
- **Status:** shared logic implemented; Android and iOS consumer gates pending the designated build owner. No native iOS UI or device verification claimed.
- [ ] Verify iOS consumes the generic-subtitle query fallback while preserving distinctive subtitles such as Fugitive Telemetry.
- [ ] Present series positions in reading order, prefer real cover/full metadata/newest edition, expand other editions with language labels, and keep all recording facts attached to their edition.

## Current remaining work

The selected November batch is implemented; unchecked historical acceptance lists below are not a reliable inventory of missing code. Recent group annotations distinguish implemented subsets, excluded work and checks that still need evidence. See the [catch-up evidence](../../ios/verification-2026-11-06-catchup.md) and [final CPU/UI evidence](../../ios/verification-2026-11-06-background-cpu.md).

| Category | What remains |
|---|---|
| Requested batch: performance target | 0.5% CPU is unmet. The earlier optimized mean was 1.0897% (47.5% below its original baseline); the final all-five mean is 1.10445%, approximately 1.1% retained. Physical iPhone CPU/battery results are not established. |
| Requested batch: verification | Corrected centered-frog dark rendering; long two-contributor detail geometry and exact latest spacing states; broader rapid-cannon/lifecycle checks. Physical playback/lock-screen/Bluetooth/sensor behavior and live paid-provider breadth remain unverified. Gameplay testing belongs to the user. These are evidence limits, not declarations that the features are absent. |
| Historical November6 exclusions | Backup recovery/mutations and Audiobookshelf were excluded then; native 0.6 now implements them with the bounded evidence above. Protected-HQ Audible breadth and real paid-account acquisition remain unverified. |
| New all-five batch: bounded verified | Remote configured skips/seek, discovery finished/series actions, bookmark focus/chapter labels, signed portable Audible metadata-only estimates and compact speaker sound controls passed the stated native/fixture checks in the [listener-feature evidence](../../ios/verification-2026-11-06-listener-features.md). 122 native tests and four automated UI journeys passed across targeted runs; bookmark Edit focus was completed directly after the known harness selector failure. Live account/hardware scope remains unverified. |
| Implemented newer detail subset | Native format/DRM help, outlined save/non-mutating saved state, adjacent options, rating row and 48pt/8pt acquisition/save treatment exist in source. Exact latest Android geometry and affected long-name states need focused native visual reconciliation; do not label the whole detail feature unimplemented. Protected-HQ alternatives remain excluded. |
| Broader historical parity | Native0.6 adds Cast/AirPlay and broad discovery/library-care/provider features; hardware/account and newly arrived upstream refinement limits remain explicit. Old pending labels alone are not proof of absence. |

## IOS-LISTENER-FEATURES-20261106 — Five selected listener additions

Status: **implemented, bounded verified**. Configured remote next/previous/seek, canonical recommendation/series finished actions, bookmark focus/chapter-relative labels, metadata-only portable Audible estimates and compact EQ/speaker-only loudness passed the recorded native/fixture gates. Exact files, identities, synthetic-vs-live boundaries and results are in the [listener-feature report](../../ios/verification-2026-11-06-listener-features.md) and [batch plan](ios-implementation-plan-2026-11-06.md#authorized-follow-up--all-five-listener-deltas). This batch passed 122/122 native tests and four automated UI journeys across targeted runs. The bookmark journey reached Save/chapter row before an Edit-selector failure; final Edit focus was verified directly on the same app/store, and the future selector correction was not rerun. Final neutral CPU averaged 1.10445% (approximately 1.1% retained), with the 0.5% target still open. No hardware, paid-provider, release or broad-parity claim follows.

## IOS-NATIVE-CATCHUP-20261106 — Selected native listener batch

- **Native source:** uncommitted `ios/` changes on `15d3298`; inspect `git diff 15d3298 -- ios/`. Implementation plan: [6 November selected scope](ios-implementation-plan-2026-11-06.md).
- **Status / owner:** selected source implementation complete; bounded native tests, four original simulator journeys, and light captures checked; selected-photo rendering/relaunch, final artifact identity, and dark/settled-Library rechecks checked / designated native build/device worker. Evidence: [native catch-up](../../ios/verification-2026-11-06-catchup.md). Historical groups below retain their individual acceptance scope. No shared-core contract changed.
- **Android reference:** `176f033`, `c085e10`, `3c30561`, `b7f6429`, `523339e`, `2e86bb8`, plus the current welcome/player implementations. Performance baseline: isolated `7e8e185` with compatibility/harness identities and results recorded separately in the native report.

Implemented deltas; each remains limited to the native evidence linked above:

- Playback maintenance/motion lifecycle and neutral-balance processing changes, plus centralized optional manual/motion snooze confirmation. This first catch-up artifact had flat CPU and zero repeated wall-clock reads. The later `IOS-CPU-UI-20261106` entry supersedes its performance result with the measured 47.5% reduction. Physical audible output remains unverified.
- Library pull refresh and On device scan/picker, independent failure/cancellation handling, natural-ratio shelf slots, conservative complete-library display series recovery, omitted-series preservation on Audible refresh, and whole-candidate folder overlap protection. Paths: `UI/LibraryBrowserView.swift`, `UI/LibraryProjection.swift`, `UI/LibraryRefreshCoordinator.swift`, `Data/LibrarySeriesRecovery.swift`, `Data/LibraryStoreAudibleSync.swift`, `Imports/FolderLibrary/FolderImportService.swift`.
- Compact centered detail contributors/facts, explicit save/saved status with overflow, lower reversible rating feedback, portable-format help and existing acquisition progress. Owned catalog acquisition precedes save and Sources. Paths: `UI/BookDetailView.swift`, `UI/BookDetailMetadata.swift`, `UI/BookActionsViews.swift`, `UI/Sources/SourceViews.swift`.
- Speed preset grid, bounded chapter sheet/current-row positioning, per-book display-only intro numbering, cover tap/long-press actions, and compact player artwork. Paths: `UI/PlayerView.swift`, `UI/PlayerSettingsSheets.swift`, `UI/PlayerControlStyles.swift`, `UI/CompactPlayerView.swift`, `UI/ChapterNumbering.swift`.
- Compact source directory/details, explicit all-off preference preservation, and safe obsolete Guild retirement. Paths: `UI/Sources/SourcesSettingsView.swift`, `Sources/SourceCatalog.swift`, `Sources/SourceMarketplace.swift`.
- Optional resumable welcome/replay, illustrated Ready and the earlier Profile scene, lifecycle-gated companion/game motion, plus private custom-cover selection. Existing-install detection and corrupt cover-index file preservation have source fixes and passing bounded native tests. The earlier dark Profile pond had six static firefly glows. The later user-requested centered frog/cannon supersedes that scene; current dark rendering is not established by those older captures. Paths: `App/MyAudiobooksApp.swift`, `UI/RootView.swift`, `UI/WelcomeState.swift`, `UI/WelcomeView.swift`, `UI/ProfileView.swift`, `UI/PondScene.swift`, `UI/FrogGame*.swift`, `UI/UserCoverStore.swift`, `UI/CoverSelectionView.swift`, `UI/BookArtwork.swift`. System-media overrides use the validated local image store and cover identity; store replacement/removal and stale-operation checks passed; selected-photo/render/relaunch checks passed in the separate repaired Photos journey.

**Exclusions and limits:** backup recovery and backup mutations, Audiobookshelf, protected-HQ Audible acquisition, Android/website changes, and release/distribution are excluded. No new Audible size-preflight API was implemented: only available recording metadata is shown, otherwise size remains explicitly unavailable. No physical-phone output, lock-screen reliability, Bluetooth, live paid-provider or gameplay claim follows from these source changes. Current measured performance is recorded separately in `IOS-CPU-UI-20261106`. Fresh/populated normal-text light UI evidence and focused native results are recorded; selected-photo/render/relaunch and genuine dark Profile checks passed. Do not mark the older broad parity groups verified from this entry.

## IOS-CPU-UI-20261106 — Native playback, background observation and chosen Library B

- **Native source:** uncommitted changes on `135f89765f6cfe391068941976a1c17ef0e36b91`; exact final source/Debug/Release hashes are in the [background CPU evidence](../../ios/verification-2026-11-06-background-cpu.md).
- **Verified:** final focused 42-test native run and one foreground-return/default-B/cannon UI journey passed. Neutral 1× AVAudioPlayer plus lazy DSP/presentation observation gates reduced true-background simulator mean process CPU from 2.0769% to 1.0897% (47.5%). The 0.5% target remains open. Final profiler exports are complete: queried background graph-update stacks were absent after gating, with remaining main-thread samples largely checkpoint persistence. Sample weights remain distinct from process CPU counters.
- **Current UI decision:** user-selected B is the production Library layout. A/capture switches are removed. Profile now has only a centered branded frog and its word cannon; this supersedes the earlier scene/firefly direction. Final default-B and corrected Profile idle/press light captures passed review. Dark, physical output and broader lifecycle/gameplay claims remain outside this evidence.

## IOS-DETAIL-20261106 — Compact download choices and format help

- **Android source:** `v2026.11.06`; paths: `app/src/main/java/app/mybooks/ui/{AudibleBookDownloadAction,DiscoverScreen,DiscoveryHome,BookDetails,App}.kt`.
- **Status / owner:** implemented native subset; exact latest layout reconciliation remains / native listener UI owner. No shared contract changed. `PortableAudioFormatHelp` and `BookSaveAction` in `UI/BookDetailMetadata.swift`, plus detail/source acquisition groups, implement format help, save state and 48pt/8pt controls. Protected-HQ alternatives are excluded. The unchecked items retain broader layout acceptance, not absent-code claims.
- [ ] Remove Preferred and inline format helpers; put the existing protection/export/conversion explanation behind one question-circle “About file types and DRM” action below the download choices.
- [ ] Keep Book Details Audible source states explicit: checkmark plus In your library only for confirmed ownership, Not in Audible library only for confirmed absence, and distinct signed-out/unknown/unavailable states. Use only the selected recording’s language tag and facts. Give actual download groups one visible provider heading, preserve custom borrow/hold labels beneath Get it from provider, use a borderless secondary format action, and suppress only the exact recording already represented by primary/native provider download actions. Android refinement remains uncommitted on `93b9447`; focused paths `ui/{BookDetailSourceCard,BookDetailOfferFacts,AudibleBookDownloadAction,BookDetails,App}.kt`, `ui/sources/NativeSourceUi.kt`, and `sources/audiobookshelf/AudiobookshelfNativeUi.kt`; native verification pending.
- [ ] Match 48dp download/save button heights, 8dp gaps between download choices and 8dp before the save action. Use outlined Add to library before saving and readable tonal Added to library afterward in both catalog/Library details; keep the saved status non-mutating and group the Library overflow menu beside it. Center the complete personal rating row while retaining discovery feedback.
- **Evidence:** [Android detail checks](verification-2026-11-06-book-details.md). Native subset and bounded rendering: [native catch-up evidence](../../ios/verification-2026-11-06-catchup.md). Exact newest spacing and long-name states remain for focused reconciliation. This replaces the older Preferred/helper layout target only.

## IOS-PCM-20261104 — Neutral audio processing fast path

- **Android source:** `6f6fe86`; focused paths: `app/src/main/java/app/mybooks/playback/SoundDsp.kt`, `app/src/test/java/app/mybooks/playback/SoundDspNeutralTest.kt`.
- **Status / owner:** native equivalent implemented and bounded verified / native playback owner. Neutral 1× uses AVAudioPlayer with a lazy DSP graph for effects; final native tests and true-background counters are in [final CPU/UI evidence](../../ios/verification-2026-11-06-background-cpu.md). The unchecked Android-oriented PCM acceptance remains broader than the native implementation; no shared-core contract changed.
- [ ] Assess the native neutral-audio path and add an equivalent fast path where useful, preserving channel layout, PCM sample values, active effects, live setting ramps and filter reset/tail behavior.
- **Evidence:** Android: 31 focused JVM tests and two emulator Media3 checks passed; full JVM gate: 1,055 tests, zero failures, two skipped; release lint passed. Same-certificate signed `2026.11.04-cpu-test` (code 81) installed in place on the phone; neutral effects verified. Process CPU measured 28.35% before, 28.0% initially after, and 29.8% settled: no demonstrated overall CPU saving. No release or tag published. Native assessment/implementation and bounded tests/counters are complete within the linked native limits; the 0.5% target and physical audio validation remain open.

## IOS-LIBRARY-20261103 — Stable shelves, series safety and themed artwork

- **Android source:** `176f033f33530218cf1f970be60b1bc9b68888b6` (`v2026.11.03`, code 80); focused paths: `ui/LibraryScreen.kt`, `ui/LibraryShelves.kt`, `data/LibrarySeriesRecovery.kt`, `data/Library.kt`, `data/LibraryBackup.kt`, `ui/FrogArtwork.kt`, `ui/FrogPondScene.kt`, `ui/FrogGameDialog.kt`, `ui/WelcomeFrogIllustration.kt`, `ui/ProfileScreen.kt` under `app/src/main/java/app/mybooks/`.
- **Status / owner:** shelf/series subset implemented with bounded verification / native library owner. See [native catch-up evidence](../../ios/verification-2026-11-06-catchup.md). Display-only recovery and refresh preservation do not complete excluded backup-restore changes. Profile pond/firefly acceptance is superseded by the user-selected centered frog/cannon in [final CPU/UI evidence](../../ios/verification-2026-11-06-background-cpu.md). No shared-core contract changed.
- [ ] Keep horizontal shelves stable across mixed cover ratios and title lengths; center narrow natural artwork within each slot while preserving controls.
- [ ] Use an honest unknown-series fallback; conservatively recover display-only numbered membership from complete-library evidence before filtering. Preserve known series when refresh omits it and fill only missing series on exact-record restore without resetting progress, bookmarks, tracks or metadata.
- [ ] Apply native theme-appropriate illustration colors and the scoped Profile action-to-scene spacing while retaining daytime composition. Add six quiet decorative fireflies only to the dark/OLED Profile pond, with no frog feeding/targeting, bounded drawing cost and lifecycle/visibility/reduced-motion gating.
- **Evidence:** [Android checks and limitations](verification-2026-11-03-library-series-artwork.md). Native shelf/series tests and selected captures are in the catch-up evidence. Broader acceptance is retained below; old pond-specific checks are superseded.

## Status and ownership

**2026-10-24 native update:** the listening/source/library batch is implemented with 130/130 native tests and real public-search/recording-comparison/Series Picks UI evidence. [Current native verification](../../ios/verification-2026-10-24-native.md) supersedes older “pending” implementation descriptions below, while preserving their acceptance targets. The 0.2.0 signed physical upgrade, launch and actual installed icon are verified; complete physical playback remains unverified; see explicit runtime/device gates there.

Native parity development now builds on checkpoint `46ee6b4` plus the current verified downloads/sleep/account/protected-audio batch; see [dated parity evidence](../../ios/verification-2026-10-23-parity.md). It includes bounded simulator checks and an unsigned generic iPhone build, not full parity or physical behavior. Android independently shipped `f5dc0c1` / v0.12.8. The original seed inventory used Android baseline `e585285`; historical reports retain their stated versions.

The coordinator implementing an Android change owns recording its iOS delta before handoff. The iOS implementer updates status and evidence when that delta is addressed. Use `pending`, `in progress`, `implemented, unverified`, `verified`, or `fallback accepted`; only mark verified with a tested commit/artifact, environment and actual result. A fallback needs the concrete user-visible behavior and limitation recorded.

Use one compact entry per related Android batch: stable ID, source commit/range and paths, status/owner, behavioral checklist, and evidence link. Use `uncommitted on <base commit>` temporarily, then replace it with the committed range. Checklist items describe the native acceptance target; checked items need native evidence. See the [handoff procedure](agent-workflow.md#android-first-and-ios-parity). Existing historical entries need not be reformatted.

## IOS-2026-11-07-LIBBY-IN-APP — Libby loans, conversion and source redesign

Android source: **`135f897..84aedc6`** (Android `2026.11.07` / code 83); paths: `app/src/main/java/app/mybooks/sources/libby/`, `downloads/{DownloadCoordinator,TransferModels,UrlRules}.kt`, `ui/{LibbyAccountSheet,LibbyBrowserActivity,LibbyLibrarySheet,SourcesScreen,SourcePresentation,WelcomeScreen,ExternalActionHandoff,App}.kt`.
Status / owner: pending / native source and download owners. Evidence: [7 November verification](verification-2026-11-07-libby.md) and the [provider verification](provider-verification.md) Libby section.

- [ ] Pair a Libby card with a setup code, explain where to enter it and link Libby's setup guide/website; keep connection state truthful.
- [ ] Download active loans, convert multipart audio to one chaptered book on device and open it in the normal player.
- [ ] From Explore/book details, open the exact title in Libby (or borrow/place hold when a connected card allows) and refresh loans on return.
- [ ] Rounded source cards with one primary action ("Connect to listen" / "Your loans" / "Manage connection") and a single short description; Welcome copy names Libby listening.

## IOS-2026-11-02-DOWNLOAD-CHOICES-COPY — Format choice and recovery clarity

Android source: **`ecba442..3c30561e728cfe24c00e3732161073a5a1ace55e`**; paths: `app/src/main/java/app/mybooks/ui/{AudibleBookDownloadAction,BookDetailOfferFacts,SourcePresentation,SourcesScreen,BackupScreen,FolderLibraryImportPanel}.kt`, `sources/audible/AudibleAudioChoice.kt`, `downloads/{DownloadCoordinator.kt,audible/AudibleOfflineEngine.kt}`, `data/DownloadIdentity.kt`, `sources/SourceStore.kt`, `marketplace/`.
Status / owner: implemented native detail/source subset with bounded verification; backup recovery and protected-HQ choices excluded / native listener/source owners. Format help/save treatment follows the newer `IOS-DETAIL-20261106` entry, not the old Preferred/helper target. See [native catch-up evidence](../../ios/verification-2026-11-06-catchup.md). Evidence: [Android batch checks and limits](verification-2026-11-02-download-choices-copy.md).

- [ ] Preserve centered two-contributor/three-fact book metadata; remove the visible detail header/X while retaining native swipe/Back dismissal. Match the scoped spacing and centered Preferred/helper grouping in root DESIGN.md.
- [ ] Present explicit protected-HQ versus portable-M4B choices, truthful per-format size/unknown state and immediate preparation/progress; preserve chosen format across resume/retry without duplicating library books. Do not imply early playback.
- [ ] Match concise backup/recovery disclosure and one-time folder scan wording; selecting a scan folder must preserve the download destination.
- [ ] Match source capability/connection subtitles and retire installed Guild adapters while preserving saved books/audio. Direct obsolete Guild bundle resource references/tests were removed in this batch because shared package/fixture files were deleted; native Guild retirement and explicit preference preservation have bounded passing coverage in the linked catch-up evidence.

## IOS-2026-11-01-PUBLIC-UPDATES — Android distribution

Android source: `420372b..9c83530`; paths: `app/src/main/java/app/mybooks/updates/`, `ui/AboutHelpScreen.kt`, `app/src/main/res/values/update_strings.xml`.
Status / owner: fallback accepted / distribution. Evidence: [Android release checks](verification-2026-11-01-public-updates.md).

- Android direct distribution has a manual About update check using a public immutable release manifest and an official APK link. iOS keeps its existing local distribution; do not port APK installation or introduce hosted iOS distribution. No shared-core contract changed.

## IOS-2026-11-01-UPDATE-REDIRECT — Android update channel rename

Android source: `a5830fd..c085778`; paths: `app/src/main/java/app/mybooks/updates/`, `app/src/test/java/app/mybooks/updates/AppUpdateTest.kt`.
Status / owner: fallback accepted / distribution. Evidence: [Android redirect regression](verification-2026-11-01-update-redirect.md).

- Android direct-download updater accepts the known public repository rename and historic immutable manifests while offering canonical download links. iOS keeps its existing local distribution; no shared contract or iOS distribution change.

## IOS-2026-11-01-APK-NAME — Android filename compatibility

Android source: `898aaa7..0faf195`; paths: `scripts/build_release.py`, `.github/workflows/release.yml`, `app/src/main/java/app/mybooks/updates/AppUpdate.kt`.
Status / owner: fallback accepted / distribution. Evidence: [APK branding verification](verification-2026-11-01-apk-branding.md).

- Android APKs use Kvekk filenames with legacy aliases and compatible update metadata. iOS distribution is unchanged; no shared contract change or APK behavior to port.

## IOS-2026-10-31-COVER-ART — device cover replacement

Android source: `aefc3d5..v2026.10.31.2`; paths: `data/UserCover.kt`, `data/Library.kt`, `data/LibraryBackup.kt`, `ui/ChangeCoverArt.kt`, `ui/Player.kt`, `ui/DownloadsScreen.kt`, `ui/LibraryScreen.kt`, `ui/LibraryShelves.kt`, `ui/App.kt`, `sources/audiobookshelf/AudiobookshelfRepository.kt` under `app/src/main/java/app/mybooks/`.
Status / owner: implemented; bounded store tests and real Photos-selection/render/relaunch checks passed / native cover owner. See [native catch-up evidence](../../ios/verification-2026-11-06-catchup.md). Overrides stay separate from catalog metadata and outside portable backup payloads. Unchecked items retain broader recreation/concurrency acceptance; they do not mean the picker/store is missing. Evidence: [Android implementation and limits](verification-2026-10-31-cover-art.md).

- [ ] Long press full-player artwork and on-device book “Change cover art” action open a native image picker; normal tap still toggles playback and long press never toggles it.
- [ ] Preserve the target book across picker recreation; canceled/invalid selection keeps the old cover. Copy validated image bytes into private durable storage without changing progress or restarting playback.
- [ ] Retain user artwork during metadata refresh/reimport; portable backups omit device-private artwork references (image bytes are not included).

## IOS-2026-10-31-KVEKK — product identity

Android source: `d84d20c..c6e092c`; paths: `app/src/main/res/drawable/ic_kvekk.xml`, `app/src/main/java/app/mybooks/ui/LibraryHeader.kt`, `branding/kvekk-mark.svg`.
Status / owner: implemented with later native builds and contextual captures / native identity. The build-blocker paragraph below is historical and superseded by [native catch-up evidence](../../ios/verification-2026-11-06-catchup.md) and [final CPU/UI evidence](../../ios/verification-2026-11-06-background-cpu.md). Current Profile navigation uses the native-sized frog variants; the Library retains the angular K mark.

- [x] Native display name and current support/backup copy use Kvekk; About uses Kvekk Audiobook Library. Bundle/module identifiers, source-install links and backup formats remain stable.
- [x] App icon and template mark reuse the canonical angular K SVG. Library uses a compact native inline title with the mark to its left; Profile uses the same mark with its existing label.
- [ ] Compile the native target and inspect empty/populated Library, Profile selection and the installed icon at normal text size. Asset catalog compiled with Xcode 26.5, but the full build is blocked by unchanged baseline SDK/API and shadowing errors; runtime verification remains pending. Exported launcher icon reviewed with added padding. See [31 October evidence](verification-2026-10-31-kvekk.md).

## Baseline parity groups

All baseline groups remain pending for full parity; the initial foundation work does not complete a group. Split each into bounded implementation deltas as work starts. Acceptance below is a target, not a completed check.

| ID | Android baseline group | iOS change / acceptance target |
|---|---|---|
| IOS-001 | Library import, scan, durable books, filters, sorting, list/series shelves, follows, completion and removal | Native document import and durable access; preserve progress and imported originals across restart/removal; inspect empty and populated states. |
| IOS-002 | Discover, author/series catalogs, upcoming/recent audio, next-series picks, feedback/dismissal and offline series rankings | Preserve ranking intent and immediate dismissal across shelves; stale results cannot restore hidden works; unknown provider availability remains explicit. |
| IOS-003 | Combined search, recording grouping, details, author/narrator navigation and offer comparison | Run shared matching fixtures and native navigation; retain query/sort; preserve source-specific price/narrator/size/encoding and diagnostics. |
| IOS-004 | Source marketplace, declarative manifests, permission preview, install links, updates and uninstall | Validate supported contracts and permissions; preview before install; removal preserves library; document unsupported plugin capabilities rather than execute arbitrary downloaded code. |
| IOS-005 | Audible/ABB accounts, Goodreads imports, provider library sync and encrypted sessions | Define each native provider capability separately; secure credentials; logout/retry preserve books/progress. Provider sync here is account-library import, not cross-device app sync. Native Audible sync and validated `release_date` refresh now preserve existing local recording identity and progress; the current evidence records 312 synced books and real Lobsters playback. Other provider/account breadth remains open. |
| IOS-006 | HTTP files/chapter sets, queue, file selection, progress/ETA, ready Play and safe deletion | Durable native transfers; ordered files and truthful stages; cancellation/retry/removal cannot recreate a deleted book or delete originals. |
| IOS-007 | Native torrents, optional TorBox, HLS/DASH packages and protected Audible preparation | Feasibility decision per engine/provider with authorization and background limits; verify real playable output or record an explicit external/unavailable fallback. Never equate a preview with audio. |
| IOS-008 | Playback, cold-start paused resume, mini/full player, multi-file order, embedded chapters and time display | Native playback advances with actual audio; persist chapter/position; verify seeking, completion, restart and offline playback. |
| IOS-009 | Background audio, system media controls, interruptions and output routes | Actual iPhone playback continues as permitted; lock-screen actions, calls/interruption recovery and route changes have observed evidence. |
| IOS-010 | Speed, pause rewind, sleep countdown/fade/snooze, night mode and sleep EQ | Match timing rules with fixtures; phone-test actual timer stop/fade; explicitly document unavailable sensor/background behaviors. |
| IOS-011 | Five-band/per-output EQ, independent pitch and balance | Confirm native audio-engine and route feasibility, saved settings and actual audible effects; document accepted limitations per control. |
| IOS-012 | Listening timeline, return positions, bookmarks/notes, ratings and finished-book actions | Persist and restore positions/notes; actual seeking and safe audio deletion work without losing history. |
| IOS-013 | Portable backup/restore, missing-audio relinking and saved preferences | Android v1 import/export and missing-audio relink implemented in `46ee6b4`; real Android codec fixture → iOS restore/export → Android decoder, V1 database upgrade, metadata/progress retention and cleanup checks passed. Supported preferences restore optionally; unknown portable settings survive without claiming native UI support. See [parity checkpoint evidence](../../ios/verification-2026-10-23-parity.md). Broader full-parity gate remains open; no automatic sync. |
| IOS-014 | Parchment/walnut/OLED appearance, cover shapes, enlarged text, support, diagnostics and licenses | Native SwiftUI rendering and interaction critique; readable accessibility states; diagnostics redact secrets; accurate third-party notices. |

## IOS-AUDIO-20261026 — Playback controls, resume and sound settings

- **Android source:** `a6629ef..v0.12.18`; focused paths: `ui/Player.kt`, `ui/PlayerSettingsSheets.kt`, `ui/ResumeRewindSettings.kt`, `ui/SoundControls.kt`, `playback/AudioService.kt`, `playback/ResumeRewindPreference.kt`, `playback/SoundSettings.kt` under `app/src/main/java/app/mybooks/`.
- **Pending native checklist:** artwork tap toggles playback with brief action feedback; speed/EQ/Sleep icon-over-label tools; centered skip interval arrows; progress-only player/system card and deliberate chapter selection; flat shared skip/resume preferences; rewind reaches selected maximum within 1–60 minutes with sliders; pitch ±4 semitones and balance in 5% increments; preserve independent global pitch/balance with output-specific EQ; Explore clear search and reset after 15 minutes away while retaining quick returns; one unknown AAXC preparation estimate instead of duplicate estimating labels.
- **Evidence:** Android focused tests, normal-text rendering and the signed release gate passed in [audio batch record](verification-2026-10-26-audio.md). No shared-core contract or native iOS source changed; Android evidence does not establish iOS parity.

## IOS-HEADSET-20261030 — Configured headset skips

- **Android source:** `8752793..HEAD`; `playback/AudioService.kt`, `playback/SessionSeekPlayer.kt` under `app/src/main/java/app/mybooks/`.
- **Status:** pending / native playback owner.
- [ ] Standard headset next/previous and rewind/fast-forward use the current asymmetric back/forward settings; preserve paused state, seek history and file bounds. Explicit chapter controls remain chapter navigation.
- **Evidence:** [Android routing regression](../../app/src/test/java/app/mybooks/playback/SessionSeekPlayerTest.kt) and existing [history/bounds regressions](../../app/src/test/java/app/mybooks/playback/HistorySeekCommandsTest.kt). Android command-availability/listener regressions compile in [instrumentation coverage](../../app/src/androidTest/java/app/mybooks/playback/SessionSeekPlayerAvailabilityTest.kt) but were not run on a device. Physical Bluetooth and native iOS behavior remain unverified.

## IOS-LISTENER-20261031 — Library search and listener controls

- **Android source:** `v2026.10.31` (code 67), with task changes recoverable as `git diff f500f54 v2026.10.31 -- <paths>`; focused paths under `app/src/main/java/app/mybooks/`: `ui/LibraryHeader.kt`, `ui/LibraryScreen.kt`, `ui/LibraryProjection.kt`, `ui/App.kt`, `ui/DiscoveryHome.kt`, `ui/PlayerSettingsSheets.kt`, `ui/Player.kt`, `ui/SoundControls.kt`, `playback/SoundSettings.kt`, `sources/audible/AudibleParsers.kt`, `sources/audible/AudibleTitles.kt`, `sources/PersonalDiscovery.kt`.
- **Status / owner:** pending / native iOS implementer. No native implementation requested in this Android batch.
- [ ] Empty library search offers primary Search in Explore with the current query and secondary clear search; Saved follows Downloads; Not started includes saved/imported unfinished books only when no playback history or track/position progress exists. Downloads and On device remain distinct.
- [ ] Speed presets use a two-column button grid without the redundant step caption. Chapters open at the current row in a bounded sheet; scrolling upward through earlier rows does not dismiss the sheet, while dragging its header downward can dismiss it.
- [ ] Balance appears above speaker-only Loudness and follows optional output-specific EQ profiles; pitch remains global. Preserve legacy balance values until a profile is edited and do not overwrite global defaults from an unknown route.
- [ ] Audible JSON null subtitles and legacy trailing null artifacts never appear as title text; preserve legitimate title text and other providers' recording metadata. Finished status stays compact and centered below the author in book details.
- **Evidence:** [Android verification record](verification-2026-10-31-listener-fixes.md): 55 focused JVM checks and 9 unique instrumentation checks passed, with normal-text visual review. No shared-core contract changed and no iOS compile, native tests or visual checks were performed for this batch.

## Active foundation deltas

The [dated foundation verification](../../ios/verification-2026-10-23.md) owns the tested Android baseline, working-tree manifest, commands/results, simulator environment and artifact paths. This file tracks remaining work; do not duplicate the evidence here or extend its claims to later changes.

| ID | Scope and current behavior | Status / owner | Acceptance and remaining gate |
|---|---|---|---|
| IOS-F01 | Narrow `shared-core` models/ranking/normalization/work identity and native bridge; Android consumer extraction | Verified for initial extraction / shared-core worker | Bounded rule tests and both consumers passed; further shared API changes still require both consumers and affected regressions. See dated verification. |
| IOS-F02 | SwiftUI import → SwiftData library → local search → detail → local playback; paused full-player cold restore | Initial slice verified; broad parity pending / native workers | Isolated simulator import, actual engine progress/seek, paused relaunch, and rendered/interaction checks passed. Embedded chapters and richer listening flows now have bounded native checks in the parity record; remaining provider breadth and physical background behavior stay open. |
| IOS-F03 | Coordinated background-worker import, path/symlink containment, metadata-preserving audio deletion, durable checkpoints and non-destructive startup failure | Initial data checks verified / native data worker | Targeted safety/rollback/progress/recency tests passed. Startup preserves data by design; a real database failure/recovery scenario is not claimed tested. |
| IOS-F04 | Local XcodeGen/build helper and isolated DEBUG QA namespace | Implemented and locally verified / build worker | Simulator checks and unsigned generic iPhone build passed. Signed installation remains separate; see dated verification for identities and commands. |
| IOS-F05 | Speed/sleep/pitch/EQ, background/system controls and completion callbacks | Initial engine checks verified; parity in progress / playback worker | Focused engine/codec/completion checks passed. Preference persistence, physical interruptions/routing/output effects, embedded chapters and richer sleep behavior remain. |
| IOS-F06 | Personal iPhone deployment | Signed upgrade/launch/icon verified; physical audio gates open / build-device worker | Initial and0.2.0(2) wireless installs succeeded, same bundle/no uninstall. Inventory, launch and actual installed AppIcon fetched/inspected. Physical playback remains unobserved. See [current native evidence](../../ios/verification-2026-10-24-native.md). |
| IOS-F07 | Portable backup/restore, providers and broader discovery | Pending / unassigned | Separate implementation batches with versioned backup fixtures/provider-specific evidence. No sync or remote CI. |

## Player artwork balance delta

- **IOS-015 — centered Now Playing artwork.** Android source: `f5dc0c1` / v0.12.8, `ui/Player.kt`. Native `UI/PlayerView.swift` now has adaptive normal/big artwork budgets, preserved real-image aspect, a smaller placeholder and an optional hidden-metadata mode. Equal flexible gaps center the full artwork/metadata block above chapter/transport/tools, with scrolling when content exceeds the viewport.
- **Required behavior:** preserve artwork proportions and distinct reduced normal/big sizes; center artwork plus visible metadata between the top toolbar and bottom chapter/transport/tools group. Retain scroll access when content exceeds the viewport. **Status/owner:** implemented in the current iOS checkpoint; targeted normal/enlarged-text render/action checks passed / native playback owner.
- **Acceptance:** inspect both artwork settings at normal and enlarged text, verify balanced upper/lower gaps around the complete block, stable bottom tools at fitting heights, and reachability on compact screens. Android checks passed: `:app:assembleDebug :app:assembleDebugAndroidTest` with isolated QA override; three focused `StartupPlaybackUiTest` cases on `MyAudiobooks_API36` / `emulator-5554`; group-gap equality at font scales 1.0/1.3, stable tool row, and compact scroll reachability. Inspected four centered frames plus compact states under `/tmp/mybooks-smaller-covers/centered/`. QA APK SHA-256 `aca48df4d5d499203222aec07f838c1691fc45e787fd5b6f74779a013bc54712`, based on `9e46a93` plus this uncommitted delta. The current iOS checkpoint passed normal and largest-text single/multi-chapter presentation checks: chapter navigation is one compact normal-size row with 44pt targets, with an accessibility fallback and roughly 53×47pt targets; Next moved Opening (1 of 2) → Finale (2 of 2) at both sizes. Single-chapter arrows are hidden, normal tools fit and enlarged-text tools remain reachable after scrolling. Independent rendered review passed. Captures: `/tmp/myaudiobooks-ios-batch1/render-review/player-compact-chapters-{normal,xxxl,xxxl-tools}.png` and `player-single-public-xxxl.png`. This targeted evidence resolves the detached chapter-controls feedback; both artwork modes with actual square/portrait covers and the full compact-viewport matrix still need separate rendered evidence. See the [iOS checkpoint record](../../ios/verification-2026-10-23-parity.md).

## IOS-L01 — library credits and compact book details

Android source: **`e971722` / v0.12.13 (44)**, integrated onto `b68b632` (v0.12.12). Paths under `app/src/main/java/app/mybooks/ui/`: `LibraryShelves.kt`, `BookDetails.kt`, `App.kt`, `DiscoverScreen.kt`, `DiscoveryHome.kt`, `RelatedBooksSheet.kt`. Inspect `git show e971722 -- app/src/main/java/app/mybooks/ui/` and current source; the preceding source-fact refinement remains separately tracked in IOS-D01. This batch consolidates the earlier IOS-L01/L02/L03 notes.

Status / owner: **implemented; bounded native tests and normal-text browse/detail/Series Picks UI verified / native iOS workers**. Physical listening and unobserved UI actions remain open in [current native evidence](../../ios/verification-2026-10-24-native.md). No shared-core contract changed.

- [ ] Series membership ignores explicit nonauthor role credits, normalizes explicit author labels and retains the complete canonical author set. Mixed Audible/ABB forms of the 11 Player Reached the Top books share a shelf; identical series names by other authors, unknown authors or a shared coauthor alone cannot merge bulk actions. Preserve stored credits, files, progress and history; include hidden books in the intended author set.
- [ ] Author/narrator links share size and weight at normal text size, remain readable with long names, and independently browse/return without losing the book or selected tab.
- [ ] Saved-book completion retains independent icon-only like/dislike toggles. Catalog details use a separate full-width Add to library action below the owned-recording download group, or standalone before Sources when no promoted download exists; saved state is In library. Lower feedback icons are outlined when unselected and filled only for the selected verdict. Completion/feedback persist without changing playback position.
- [ ] Author/series sheets retain reversible follow/unfollow with state-specific icons. Remove duplicate book-level follow and bottom View series actions.
- [ ] Sources title collapses/reopens its complete section; refresh remains independent and preserves collapse state.
- [ ] Next up in series heading opens the series sheet; its next-book card opens that book. Similar books follows the next-book region and remains available without series metadata.

Android evidence: [series credits and typography](verification-2026-10-24-series-credits.md), [compact layout/actions](verification-2026-10-24-series-credits.md#local-book-details-layout-addendum). Native evidence: [bounded native unit, interaction and rendered checks](../../ios/verification-2026-10-24-parity.md). The unchecked items retain their full acceptance scope; do not infer every listed Android fixture was repeated.

## Batch entry template

```text
## IOS-<stable ID> — <related batch>
Android source: <commit/range, or uncommitted on base>; paths: <focused paths>.
Status / owner: pending / <native area owner>.
- [ ] <required listener behavior and acceptance boundary>
Evidence: <Android evidence link>; native: pending / <native evidence link>.
```

The [agent workflow](agent-workflow.md#android-first-and-ios-parity) owns when to update this file and which platform checks block handoff. Add current native differences, shared-contract impact or an explicit platform fallback only where they help implement the batch.

## Compact mini-player delta

- ID: IOS-P01. Android source commits: `f337b78`; `8c74d05` adds 8 dp of row height (8 dp top/bottom padding).
- Feature: compact mini player; Android-only presentation using existing whole-book timing rules.
- Current iOS behavior: compact cover/title/time-left, configured numbered rewind, filled toggle and independent opening/minimizing are implemented. Normal-size paused/playing/cold-restore and remaining-time frames passed; wider timing/preferences acceptance remains bounded by the evidence.
- Required change: left-aligned compact cover, tight single-line title and whole-book time left, configured numbered rewind and filled circular play/pause. Preserve full-player opening/minimizing. Unknown duration stays unknown; listening-time preference adjusts remaining time for playback speed.
- Status / owner: bounded native controls verified / iOS playback implementer; see [24 October evidence](../../ios/verification-2026-10-24-parity.md).
- Acceptance: inspect long titles at normal text size, verify separate rewind/toggle/open targets, multi-file remaining time, unknown durations and speed preference. Verify the native iOS artifact locally; Android evidence does not establish iOS parity.

## Player motion and large-library efficiency delta

- ID: IOS-P02. Android source commits: `0a4109c` (integrated behavior), `7583c43` (selected C, v0.12.11 / 42).
- Required behavior: first session/new book title-first entrance; reopening the same selection skips the inner entrance. Honor reduced motion, wait for actual cover decode or failure, fade time/secondary labels, and move paired seek/skip controls outward with one timing curve while the main play button stays stable. Selected cover style C is a 16 dp lift plus fade, with no scale, bounce or rotation.
- Navigation: minimize/back returns promptly to a retained, prepared browse screen; obscured screens cannot receive accessibility, keyboard or Back actions. Reserve a stable chapter/file label slot through metadata loading.
- Large libraries: prepare source counts, filtering, sorting, shelves and series-action membership away from the UI thread; display only the current query/filter snapshot and preserve scroll while it prepares. Native SwiftUI may use its own equivalent cached projection.
- Background efficiency: stop UI-only position polling when inactive or paused, refresh immediately on foreground return and retain paused seek updates. Audio service playback, progress persistence and timers remain independent; avoid unnecessary wall-clock conversions when automatic sleep is ineligible.
- Current iOS subset: cached off-main library projection and background presentation/position observation gates are implemented, with actual background counters and immediate foreground-return checks in [final CPU/UI evidence](../../ios/verification-2026-11-06-background-cpu.md). Exact Android entrance/reopen motion and the full navigation/scroll/accessibility matrix remain for scoped reconciliation; do not treat the whole group as unimplemented.
- Acceptance: real native entrance/reopen/new-book and reduce-motion checks, hidden-screen navigation/accessibility checks, populated-library cold/minimize measurements, source/query membership and scroll regressions, actual background audio plus immediate foreground position/paused seek. Android evidence: [dated verification](verification-2026-10-23-player-motion.md); no iOS parity is claimed.

- **Library covers (IOS-001/014):** real cover loading is implemented and observed in the preserved 312-book Review library. Cache/failure/performance breadth remains separate; see [current evidence](../../ios/verification-2026-10-24-parity.md).

- **IOS-005/007 incremental native slice:** Goodreads public RSS preview/selection/additive import and optional TorBox secure account/manual magnet/cloud selection/durable queue are implemented. Controlled native journeys and queue/cancellation regressions passed; one live public RSS preview loaded 9 books. Direct native torrents now pass an original controlled peer journey: metadata before payload, explicit selected audio, paused cold resume, verified attachment/hash and actual player progress. Background admission/expiry and staging cleanup have focused regression coverage; actual system denial→pause→resume was observed. Final unsigned iPhone build and preservation-safe Review update passed. Real external torrent/provider compatibility, live TorBox cloud and full transfer parity remain open. See dated parity evidence for actual artifact identities.
- **Native torrent refinement:** storage/copy capacity checks, a native-only unmetered network preference and `.opus` acquisition passed affected tests and an original Opus peer→native playback journey. Generic `.ogg/.oga` remain excluded because the native Vorbis probe failed. The final refinement passed a preservation-safe Review update after Mac unlock; its 312-book library, signed-in account and paused local audio were retained. See the final dated evidence section for the exact boundary.

## Native AudioBookBay source slice

- IOS-004/005/007: included ABB HTML package now supports native public search, recording-bound detail/resolve and direct native torrent file selection. Optional website sign-in uses independent protected-page verification and exact cookie-host Keychain storage. Live public search/detail/resolve, controlled original audio download/playback and preserving Review installation passed; real-account authentication, external recording payload compatibility and physical behavior remain unverified. See [dated source evidence](../../ios/verification-2026-10-23-parity.md#native-audiobookbay-source-integration) and the [source guide](audiobookbay-source.md). Existing enabled-source choices are preserved; new ABB can require explicit enabling. Other parity work remains open.

## Book detail comparison refinement delta

- **IOS-D01 — compact details and recording-source actions.** Android source: `14122d27d7388f73054dffa887ff0a6263ebbf26` (v0.12.12 / 43); exact source manifest and Android artifact evidence are in [the dated verification](verification-2026-10-24-book-details.md). Status / owner: implemented; source-fact/identity fixtures and live comparison UI verified, remaining physical/acquisition UI gates recorded in [native evidence](../../ios/verification-2026-10-24-native.md) / native iOS source and detail implementer.
- Required native behavior: individually browseable comma-separated authors on compact centered lines; centered detail facts; future-release Sources initially collapsed with an explicit toggle; suppress only Audible duration/release/narrator facts already shown above, preserving differing recording facts. Retain a rounded Audible mark, language when supplied, ABB upload date/seeders (including zero), and clear More results navigation. Use a filled acquisition action and a separate exact recording landing-page action; never substitute a provider homepage or magnet/audio locator. Unowned Audible keeps sign-in/library-refresh behavior instead of offering download.
- Shared contract: `CatalogBook` adds nullable `sourceUrl`, `language`, ISO `uploadDate`, and `seeders` with defaults. Android declarative/HTML mappings retain source-specific metadata. Native `SourceBook.shared` and saved portable facts now retain the optional fields; native tests preserve exact source identity and zero seeders. Native ABB HTML contract parsing tolerates the optional metadata keys; its regression is added, not yet executed here.
- Acceptance: local iOS shared-framework and Swift consumer compile; run affected native HTML catalog tests; retain fields end to end when native mapping is implemented; inspect normal-text compact/long-author details, future/past release toggle behavior, differing/duplicate offers, missing metadata, zero seeders, acquisition versus exact external actions, and unowned Audible sign-in/refresh. Linux verification cannot run the Xcode/Swift consumer gate; Android/shared JVM results do not establish native compatibility or parity.


## IOS-N24 — unified native listener journey

Source range: `9e452c0..HEAD` at the containing commit (this completed batch). Paths: native `Sources`, `UI`, `Downloads`, `Imports/FolderLibrary`, `Playback`, `Data`; shared `DetailOfferMatching` extraction. Status / owner: **bounded batch locally verified / native workers; build/device owner**. Android consumer compile and focused matcher passed; no Android runtime behavior/version/release changed.

- [x] Saved/catalog and real Audible-account details automatically find enabled-source offers; preserve destination identity and selected-provider retry provenance. Controlled saved metadata → ABB original-file download → actual player progress and paused restore passed.
- [x] Native public Audible catalog, source install-link warm permission review/cancel, common queue ready actions, general unmetered policy and measured current-step ETA have focused checks. Cold synthetic-link routing/error preservation was observed separately from permission review.
- [x] Additive native Files folder preview/import/unchanged rescan preserves original bytes; seven safety/recovery/path tests pass. Changed audio requires explicit relink and removed records explicit reimport.
- [x] Natural final-file completion opens Finished details; Listen again begins at zero. Scoped series/book mutations preserve data boundaries and invalidate in-flight producers before destructive actions.
- [x] Native library/mini/discovery/offline ranking slices have focused tests and normal-size captures; actual Review upgrade preserved 312 books/account/source preferences/paused progress.
- [ ] Full baseline groups remain open: stream formats beyond the verified finite AAC/fMP4 HLS/DASH path, generic Vorbis, external download destinations/continuous watching, complete motion/performance, wider provider compatibility and physical lifecycle/output evidence. Manual HTTPS files, bounded genre/topic discovery and About & Help/diagnostics are verified in the [follow-up](../../ios/verification-2026-10-24-followup.md); their original absence is superseded by that record.

Evidence: [24 October native verification](../../ios/verification-2026-10-24-parity.md), with actual test/artifact hashes and preserved-library observations. Portable personal feedback is thumbs liked/disliked/hidden; provider numeric ratings are separate recording metadata.


## IOS-N24B — follow-up checkpoint

Base `e5e7342`; user-requested source checkpoint `8328043` preceded native gates. Bookmark names/confirmation, journal ordering, portable/player time settings, remaining sort options and About & Help are implemented with focused tests added. Discovery/category and manual acquisition changes join the coordinated batch. **Bounded verification complete:**112 focused native methods,2UI journeys, normal manual/category/help frames, unsigned iPhone build and preserving312-book Review update passed. Full baseline groups and stream/hardware/provider breadth remain open; see [follow-up record](../../ios/verification-2026-10-24-followup.md). The prior batch evidence remains scoped to its tested commit.

### Finite stream follow-up — 24 October 2026

Bounded manual finite AAC/fMP4 HLS/DASH acquisition is verified: parser/queue/retry/bounds tests, complete original-fixture decode, actual native playback advancement/seeking, Ready queue and format selector, unsigned iPhone build and preserving312-book update. See [separate evidence](../../ios/verification-2026-10-24-streams.md). Master/live/encrypted/TS HLS and broader DASH layouts, Vorbis, external destinations, continuous folder watching and physical/provider breadth remain open. Earlier artifact claims are unchanged.

## Main integration and visual alignment — reviewed native slice

Upstream `e5e7342` is merged with the tested offline engines and data-preserving source acquisition. Native Library / Discover / Profile, flat compact detail/source/download/settings layouts, Roboto/Noto Serif fonts, Android palette and pinned Material controls are implemented. Normal-text actual Android v0.12.13 light/dark references and native rendered critique/correction cover the documented states; 181 selected native tests passed. Canonical Audible alias migration preserves disabled choices; same-ASIN markets remain separate. Wireless 0.3.0(3) upgrade succeeded. Complete live-provider, physical audio/background/routing and universal screen/codec parity remain separate gates; see the [dated native evidence](../../ios/verification-2026-10-24-native.md#android-visual-alignment-and-main-integration--030-3). Earlier0.2 screenshots are historical evidence, not proof of this visual batch.

- **Search-result opening correction:** the physical0.3.0 regression reproduced as runaway SwiftUI session construction plus repeated related-book projections. Lifecycle-owned read-only sessions and a cancellable linear related projection pass46 focused native cases and exact live single/grouped open→settle→Close→reopen checks; settled simulator footprint124–139MB versus failing5–8GB. Replacement0.3.1(4) delivery is recorded in the dated evidence. Physical playback/live-account gates remain separate.

## Acquisition / responsiveness follow-up — 0.3.2(5)

- Implemented and exercised: bounded/cancellable per-source lookup, cached off-main grouping, truthful partial/complete status, scoped More results with candidate identity preserved, owned/free/purchase offer order, full-row and icon hit rectangles, protected manual HTTP/HLS/DASH retry.
- Exact Carl metadata→ABB single-volume decorated-title match is fixed without accepting bundles/episodes/conflicting volumes or rewriting recording facts. Actual direct torrent-selection action observed; payload not downloaded in this gate.
- Official LibriVox API added alongside Archive. Both actual public-domain MP3 selections downloaded, attached to their correct saved book and fully decoded; Ready/Play states inspected.74 affected native tests passed. See [dated acquisition evidence](../../ios/verification-2026-10-24-native.md#free-acquisition-and-responsiveness-follow-up--032-5) for hashes, captures, measured responsiveness and installation receipt. Account-required providers/physical output are not implied verified.


## Main / listening parity integration — 24 October 2026

Main `f7cbfb7` and listening parity `923dbae` integrated with both native acquisition paths, main data/retry/history safeguards and feature listener UI preserved. Android/shared trees are unchanged. Merged simulator compile,101 selected unit methods (1additional explicit host skip), natural finish/deletion-cancel/Listen again journey and bounded normal-text review passed. See [merged artifact evidence](../../ios/verification-2026-10-24-integration.md); historical branch installations do not establish this merged artifact's physical behavior.

## IOS-BATCH-20261024-SERIES-READ — Android Discover series completion

Android source: **`v0.12.15` release commit, based on `3e5740d`**; focused paths `ui/DiscoveryHome.kt`, `ui/SeriesReadSelectionSheet.kt`, `data/SeriesReadSelection.kt`, `data/Library.kt`. Status: **Android implemented; native catch-up comparison pending**. Discover's next-series row now has an ellipsis menu with Mark books read and Not interested; the picker starts with known same-series/author books selected, permits deselecting unfinished volumes, persists only checked completion flags/metadata additions atomically, and keeps the next unread suggestion. Preserve existing audio/progress and unchecked completion; handle lookup partial/failure/cancel and retain newly found volumes.

- [ ] Compare this final Android implementation with prior bounded native implementation `3e5740d`; its [native evidence](../../ios/verification-2026-10-24-series-read.md) is a reference, not verification of this new Android delta.
- [ ] Recheck native menu, initial selection, uncheck-last/Cancel/Save, source lookup failure/late arrivals, recording/progress safety and next unread after any required native adaptation.

No shared-core contract or iOS product source changed in this Android batch. Android checks and artifact identity: [v0.12.15 evidence](verification-0.12.15.md).

## IOS-CAST-20261025 — Now Playing casting from downloaded files

Android source: **`v0.12.17` release commit, based on `2af7a50`**; recover with `git diff 2af7a50 v0.12.17 -- app/build.gradle.kts app/src/main/AndroidManifest.xml app/src/main/java/app/mybooks/AudiobookApp.kt app/src/main/java/app/mybooks/playback/AudioService.kt app/src/main/java/app/mybooks/playback/CastMediaServer.kt app/src/main/java/app/mybooks/playback/CastSupport.kt app/src/main/java/app/mybooks/ui/CastControl.kt app/src/main/java/app/mybooks/ui/Player.kt`. Status / owner: **Android implemented; native pending** / native playback owner. Android uses Google Cast (Default Media Receiver) via Media3 `CastPlayer`; a token-guarded LAN HTTP server serves `file://`/`content://` tracks with byte ranges because the receiver cannot read phone storage. No shared-core contract changed.

- [ ] Now Playing toolbar shows a cast control immediately left of Listening history only while a cast device is discoverable or connected; it shows a connected/connecting state and opens a "Play on" sheet (device list, searching state, Stop casting).
- [ ] Connecting moves the current book/track/position/play state to the receiver; a paused book stays paused (no receiver autoplay). Disconnecting or losing the receiver returns playback to the phone **paused** at the receiver's last reported position, never playing from the phone speaker unexpectedly.
- [ ] Downloaded/imported local files play on the receiver via a LAN URL scoped to registered tracks only; remote stream URLs pass through. Each item carries a MIME type; cover art is served too when local.
- [ ] Progress saving, listening history (seek/skip/chapter/rewind-on-resume), sleep timer and speed keep working while casting; equalizer/sound effects stay phone-only and the sheet says so. Selecting another book while casting loads it on the receiver.
- [ ] Native choice to make: iOS can offer AirPlay (`AVRoutePickerView`, many Samsung soundbars support AirPlay 2) with no server, and/or the Google Cast iOS SDK, which needs a local HTTP server plus `NSLocalNetworkUsageDescription` and `NSBonjourServices` (`_googlecast._tcp`, `_<app-id>._googlecast._tcp`).

Evidence: Android JVM `CastMediaServerTest`; emulator `CastMediaServerDeviceTest` (LAN fetch, ranges, 404/416, abrupt client disconnects); signed 0.12.17 (48) on a Pixel 10 Pro casting a local M4B to a Samsung Q935D soundbar: discovery icon, paused and playing handover, embedded chapters retained, seek, Stop casting back to paused phone playback, progress saved. Android evidence: [v0.12.17](verification-0.12.17.md). Native: pending.

## IOS-AUDIBLE-NATIVE-20261026 — Conditional native protected audio

- Android adds an experimental, default-off Enhanced Audible audio option and app-private Widevine/xHE download/playback route only when the provider grants a compatible persistent offline license; existing portable downloads and in-progress legacy work are preserved. Native ciphertext/opaque platform handles are never exported or sent to Cast; chapters/position persist, renewal is explicit and leaves playback paused.
- iOS needs its own supported provider/platform entitlement and DRM feasibility decision; Android Widevine, handles and APIs are not portable. Preserve the same account binding, transactional readiness, denial/fallback, pause/cancel, offline restoration and explicit renewal behavior. Do not present Android support as iOS parity or an established quality fix.
- Android evidence separates clear USAC production-player success and public encrypted AAC-LC offline restoration from unverified Audible encrypted-USAC entitlement/renewal. See the [single evidence home](verification-2026-10-26-audio.md#native-protected-audio-follow-up--emulator-only).


### Enhanced audio recovery follow-up — 0.12.20

Android native provisioning now uses the current Media3 JSON POST contract and reports sanitized operation-specific HTTP/timeout failures. Media CDN/provisioning denials are distinct from account authentication; pause/cancellation keeps pending downloads. This is an Android technical correction, not a new iOS provider entitlement or evidence that Empire succeeds. Keep equivalent actionable error categories if a supported native iOS protected-audio path is implemented; see the [single evidence home](verification-2026-10-26-audio.md#enhanced-audio-recovery-follow-up--01220-code-51).

## IOS-20261026-DP — Downloads and sleep controls

Android source: **`v0.12.21`**, version 0.12.21/code 52; focused paths `ui/DownloadsScreen.kt`, `ui/DownloadNames.kt`, `ui/Player.kt`, `ui/PlayerSettingsSheets.kt`, `sources/audible/AudibleParsers.kt`, and `downloads/audible/NativeAudioHttp.kt`. Status / owner: **pending / native iOS downloads and playback owners**. No shared contract changed.

- [ ] Preserve distinct Audible subtitles in the complete title without duplicating a subtitle already present; prefer a more complete saved title for the same download. Normal metadata refresh repairs old generic metadata.
- [ ] Show known saved audio bytes directly in Downloads; report partial/unknown sizes truthfully, retain full-title wrapping and direct Play. Style Delete and its confirmation as destructive; keep saved book/history/imported originals.
- [ ] Group running Sleep countdown, Snooze and Cancel; dismiss after Start/Update and preserve reopening, expiry and actual playback behavior. Mute inactive bottom player tools and accent active speed/EQ/timer.
- [ ] Review native protected-audio download request headers and byte/range behavior where equivalent transport is implemented; Android evidence does not establish native iOS download success.

Evidence: [Android batch verification](verification-2026-10-26-downloads-player.md); native verification pending.


### Enhanced audio wording follow-up — 0.12.22

Android range `v0.12.21..v0.12.22` removes the Experimental prefix after the user reported Empire downloaded and sounded better on Android 0.12.21. Keep provider/new-download availability and app-private/no-export/no-Cast consequences explicit; default remains off. This changes wording only and establishes no iOS entitlement, measured fidelity improvement or renewal proof. See the [dated evidence](verification-2026-10-26-audio.md#user-reported-empire-success--01222-code-53).

## IOS-20261026-DP2 — stable Downloads rows and bottom-tab roots

Android source: **`v0.12.22`**, version 0.12.22/code 53; paths `ui/DownloadsScreen.kt`, `ui/Player.kt`, `ui/App.kt`. Status / owner: **pending / native iOS downloads and playback owners**. No shared contract changed.

- [ ] Completed and active Downloads share a stable trailing primary control and overflow; expanded selected files/details stay inside their row and do not shift the primary/overflow positions. Keep direct playback, truthful bytes and red deletion confirmation.
- [ ] Accent active bottom speed/EQ/timer icons and labels strongly enough to distinguish them from inactive controls in dark/light themes. Preserve existing toggle and sheet behavior.
- [ ] Reselecting the current bottom tab returns to its default root (Library Books/no query, Profile menu, Discover For you); switching to a different tab preserves its prior child/filter/query state.

Evidence: [Android batch verification](verification-2026-10-26-downloads-v2.md); native verification pending. Enhanced-audio wording scope remains in the preceding 0.12.22 follow-up entry.

### IOS-20261026-DP2 clarification — icon-only active state

Android source `v0.12.23`, path `ui/Player.kt`: the user explicitly rejected active tool panels and colored labels. Preserve transparent active/open tool backgrounds and neutral labels; apply stronger primary color to active icons only, muted color to inactive icons. This supersedes the panel/label part of the 0.12.22 target above. Native status remains pending. See the [Android addendum](verification-2026-10-26-downloads-v2.md#icon-only-active-state--01223code-54).

### IOS-20261026-DP2 cover/metadata follow-up

Android source `v0.12.24`: `ui/Player.kt` and `ui/App.kt`. Pending native behavior: cover-tap play/pause confirmation fades/scales smoothly; Appearance uses the positive switch **Display book name and author in player**, preserving existing inverse hide preference; showing/hiding metadata retains the same smaller cover dimensions. See [Android evidence](verification-2026-10-26-downloads-v2.md#cover-feedback-and-explicit-metadata-display--01224code-55). Native verification remains pending.

### IOS-20261026-DP2 seek clarification

Android source `v0.12.25`, `ui/Player.kt`: the in-app full-player timeline must remain draggable and seek within the current chapter/file while preserving pause/play state. The artwork progress strip and Android system notification timeline remain read-only; system rewind/forward/chapter commands remain enabled. Review the native in-app seek interaction separately from iOS system media capabilities rather than copying the Android notification restriction blindly. Native follow-up pending; [Android evidence](verification-2026-10-26-downloads-v2.md#restore-in-app-seeking--01225code-56).


## IOS-20261026-PLAYER-SHEET — draggable Now Playing transition

Android source: **`3d5273ec2e2348da6ab282be3eb3e69ea68239f2`** (v0.12.27/code 58, based on `a648e5f`); focused paths `ui/App.kt`, `ui/Player.kt`, `ui/PlaybackMotion.kt`, and new `ui/PlayerSheet.kt` under `app/src/main/java/app/mybooks/`. Status / owner: **pending / native iOS playback owner**. No shared-core contract or iOS implementation changed. Recover the Android delta with `git diff a648e5f 3d5273e -- app/src/main/java/app/mybooks/ui/App.kt app/src/main/java/app/mybooks/ui/Player.kt app/src/main/java/app/mybooks/ui/PlaybackMotion.kt app/src/main/java/app/mybooks/ui/PlayerSheet.kt`.

- [ ] Present fullscreen Now Playing as a draggable sheet over the prepared Library; preserve library state and existing playback, seeking and tool actions. Top-left minimize and Back return to the mini-player.
- [ ] Move and scale one opaque cover between mini-player and fullscreen bounds, preserving its aspect ratio and metadata-display preference. Expanded controls fade in late during expansion and fade out early during collapse; animate every reopen, including the same book.
- [ ] Keep the cover inside the interpolated sheet bounds through late collapse and reversal; blend the sheet background into the actual mini-player row while keeping outer strips opaque. Reveal mini-player text/controls only after the cover clears their space, avoiding title overlap or a navigation seam.
- [ ] Expand from an upward mini-player drag using the same continuous sheet transition; short/cancelled drags return to the mini-player and sufficiently long/fast upward drags expand. Preserve mini-player play/rewind taps.
- [ ] Reveal the bottom tab bar progressively from below during the same downward pull, reversing smoothly if the player returns to fullscreen; allow tab interaction only after collapse.
- [ ] A downward pull follows the finger and settles into the mini-player or springs back to fullscreen according to the completed gesture. Verify both outcomes, interrupted transitions and repeated reopening at normal text size with empty and populated libraries.

Evidence: [Android sheet verification](verification-2026-10-26-player-sheet.md) records the final QA artifact, coordinator-inspected build and four selected instrumentation passes, plus corrected normal-text rendered states and a worker-reported portrait/animations-disabled capture check. Android results do not establish native iOS parity.


## IOS-20261028-LISTENER-TOOLS — folder import, Explore topics and support

Android source: **`9bc2d61a20362a4db94c819fab6191c48fe5a58e`**, final integrated Android version `2026.10.28.3` / code 62. Status / owner: **pending / native iOS library, discovery and playback owners**. Focused paths under `app/src/main/java/app/mybooks/`: `data/FolderImport.kt`, `data/Library.kt`, `ui/ImportAudioSheet.kt`, `ui/App.kt`, `sources/ExploreSuggestions.kt`, `sources/CatalogSource.kt`, `sources/SourceRegistry.kt`, `sources/libby/LibbyLibraries.kt`, `sources/plugins/html/HtmlCatalogSource.kt`, `ui/DiscoverScreen.kt`, `ui/PlayerSettingsSheets.kt`, `data/Preferences.kt`, `playback/SleepController.kt`, `ui/AboutHelpScreen.kt` and `support/Diagnostics.kt`. Recover with `git diff 8e34a0f 9bc2d61a20362a4db94c819fab6191c48fe5a58e -- <paths>`; new files are included in that commit. No shared-core API changed.

- [ ] Import a selected book folder as one book, natural audio order and local cover; review/edit metadata and preserve the original files, progress and durable folder access on repeat import/restart.
- [ ] Browse provider-native tags/subjects through explicit references; expose personal, related and further topics. Derive authors/series from saved/followed/related metadata; keep unsupported provider behavior explicit and avoid keyword-search masquerading as tag browsing.
- [ ] Bound normal speed to 0.50–2.00×, preserve 0.85× as a selectable slow preset, add 0.01× controls and clear 1× reset without changing the listener’s default to 0.85×. Keep sleep pace independent.
- [ ] Provide safe device-model and source loaded/auth-state diagnostics, no credentials/account identities; link tracked notices while retaining required distributed legal texts.

Android evidence: [28 October listener tools verification](verification-2026-10-28-listener-tools.md). Native implementation and rendered/interaction verification remain pending. Android calendar versioning is a build/distribution policy; do not silently change native iOS version policy.

### IOS-20261028-LISTENER-TOOLS diagnostics simplification

Android follow-up **2026.10.28.1 / code 60**, included in implementation `9bc2d61a20362a4db94c819fab6191c48fe5a58e`: `support/Diagnostics.kt`, `sources/SourceRegistry.kt`, `ui/AboutHelpScreen.kt`. Pending native target: one Plugins heading with friendly static names and one local status per line (signed in/out, enabled, disabled); only show a nonzero load-failure count. Do not copy repeated booleans/runtime descriptions or expose a selected library/account name. This does not imply a provider connectivity probe. See the [Android evidence addendum](verification-2026-10-28-listener-tools.md#compact-diagnostics-follow-up--202610281code60).

### IOS-20261028-LISTENER-TOOLS playback and series follow-up

Android `2026.10.28.3` / code62, implementation `9bc2d61a20362a4db94c819fab6191c48fe5a58e`: `playback/PlaybackStart.kt`, `PlaybackConnection.kt`, `AudioService.kt`, `ProtectedOfflinePlayback.kt`, `ui/PlaybackMotion.kt`, `Player.kt`, `PlayerSettingsSheets.kt`, `DiscoveryBookRow.kt`, `DiscoverCatalog.kt`, `DiscoverScreen.kt`, `DiscoveryHome.kt`. Native follow-up remains pending: use **0.05×** adjustments (supersedes 0.01×), preserve 0.85×/reset/presets, order tools Speed/Sleep/EQ, show cancellable real startup/buffering feedback without stale/duplicate requests, and place genuine series/position above author in discovery rows. No shared-core API changed. See the [Android evidence](verification-2026-10-28-listener-tools.md#playback-startup-and-series-rows--202610283code62); physical successful protected decoding was not retested in this batch.


## IOS-20261029-DISCOVERY-READ — compact rows and recommendation read actions

Android release target: **2026.10.29 / code 64**, source **`v2026.10.29`** (based on `99c966a649f37e2486dc9eaed8df5c337dc7e822`); focused paths under `app/src/main/java/app/mybooks/`: `ui/DiscoveryBookRow.kt`, `ui/DiscoveryHome.kt`, `sources/PersonalDiscovery.kt`, `data/Library.kt`, `data/SeriesReadSelection.kt`. Status / owner: **pending / native iOS discovery owner**. No shared-core contract changed.

- [ ] Keep title primary, use regular secondary series text, shorten reading-order copy to **Next unread**, and combine state/reason while retaining release information and native touch targets.
- [ ] Offer **Mark read**, **Mark series read…** and existing hide feedback from For you recommendation options; reuse the series selection flow with all known books selected and an incomplete-catalog caveat.
- [ ] Remove newly finished works from retained recommendations immediately using the same cross-source work identity as next-series logic. A finished edition wins over unread duplicates. Preserve existing audio and progress when marking read; only add a metadata library row for an unknown work.

Behavior: [personal discovery](personal-discovery.md). Android focused JVM checks and isolated-emulator rendered/interaction checks passed; see [29 October verification](verification-2026-10-29-listener-refinements.md). Native implementation and verification remain pending.


### IOS-20261029-LISTENER-SOUND-CAST-ICON — speaker boost and player affordances

Android release target: **2026.10.29 / code 64**, source **`v2026.10.29`** (based on `99c966a649f37e2486dc9eaed8df5c337dc7e822`); focused `app/src/main/java/app/mybooks/` paths: `ui/SoundControls.kt`, `ui/CastControl.kt`, `ui/Player.kt`, `playback/SoundSettings.kt`, `playback/SoundDsp.kt`, `playback/AudioService.kt`; approved Android icon resources: `app/src/main/res/drawable/ic_app_foreground.xml`, `ic_app.xml`, `ic_notification_books.xml`. Status: **pending native implementation and verification**. No shared-core API changed.

- [ ] Start EQ with Bass/Treble and reveal three remaining saved bands through a chevron; retain established native theme and Pitch/Balance hierarchy.
- [ ] Add default-Off Loudness with five levels at Pitch hierarchy, save globally and apply only to an actual built-in speaker route. Bypass unknown/external/cast routes without changing the saved choice; use bounded, smoothly ramped processing with exact neutral bypass. Android DSP behavior is an outcome reference, not a mandate to copy its PCM pipeline to iOS.
- [ ] Keep incompatible casting discoverable through a slashed, tappable control and a plain explanation; preserve eligible casting behavior.
- [ ] Apply the approved narrower optically centered icon to appropriate native app/media branding surfaces while retaining audiobook artwork; review native icon requirements separately.

Android evidence: [29 October listener refinements verification](verification-2026-10-29-listener-refinements.md), including mathematical PCM boundaries, actual emulator Media3 playback, output routing contracts and actual posted media-card icon. Native audio routes, visual behavior and device playback remain unverified.

### IOS-20261030-CAST-BOOKMARK-FOCUS — conditional cast and bookmark entry

Android source: **`971899e..HEAD`**; focused paths: `app/src/main/java/app/mybooks/ui/CastControl.kt`, `ui/BookmarksSheet.kt`. Status: **pending native implementation and verification**. No shared-core contract changed.

- [ ] Hide casting without available receivers or an active connection/connection attempt, including incompatible books. Where casting is available, make the incompatible-book slash distinct while retaining its tappable explanation.
- [ ] Focus Name and present the keyboard each time a new or existing bookmark editor opens; keep entered text and note focus during ordinary updates, and retain the blank-name default.

Android regression fixtures: [CastControlTest](../../app/src/androidTest/java/app/mybooks/ui/CastControlTest.kt), [BookmarkEditorTest](../../app/src/androidTest/java/app/mybooks/ui/BookmarkEditorTest.kt). App/instrumentation compilation and focused bookmark JVM checks passed. On `MyAudiobooks_API36` (`emulator-5554`, isolated `app.mybooks.redesignqa`, normal text), all 12 focused cast/bookmark/session-availability instrumentation cases passed; the two bookmark cases passed again with explicit IME-visible checks. Coordinator reviewed rendered light/dark cast components; create/edit captures show focused Name and the keyboard. Local evidence: `/tmp/mybooks-cast-bookmark/` (temporary, not a durable repository report). Full-player, real receiver playback and physical keyboard paths were not exercised.

## IOS-ABS-20261029 — Optional Audiobookshelf source

- **Status / owner:** iOS pending / unassigned. Android initial branch implementation is locally verified within the linked fixture/rendering limits, not released.
- **Android source:** implementation range `7932f01..2ae16aa` (including the live/session-accounting follow-up), upload-state fix `f831676`, and interface/artwork refinement `1d5b28b`, compact Sources cards `c3329bc`; branch `feat/audiobookshelf`; focused paths under `app/src/main/java/app/mybooks/`: `sources/audiobookshelf/`, `ui/AudiobookshelfConnectionScreen.kt`, `ui/AudiobookshelfUploadAction.kt`, `ui/SourcesScreen.kt`, `ui/App.kt`, `AudiobookApp.kt`, affected `downloads/` and `playback/` integration. No shared-core API changes are intended.
- **Pending native checklist:** optional server card in source management; secure JWT/API-key connection and account isolation; base-path-safe scoped requests; choose/browse/search library and explicit imports without title merging; authenticated direct audio and complete local preference; ordered offline transfers; durable output-confirmed progress/completion, distinct listening time, persisted actual event timestamps and observed session start across speed/seek changes, stable per-install device identity, explicit conflicts and uncertain-write recovery; disconnect keeps local books/audio/history. Preserve HTTPS production behavior and define any native LAN fallback explicitly.
- **Pending native interface/artwork checklist:** use consistent compact installed-source cards with truthful kind/status labels and reactive connected Manage/Connect; keep AudiobookDB last, omit redundant installed text and preserve account/import/library/remove controls; retain the native theme while clearly grouping connection, listening-progress and browse controls; visible sync and symmetric conflict choices; counted import-all before results; upload after main listening actions with whole-row destination choices. Implement authenticated artwork with token-free references, approved URL boundaries, endpoint/account/library/item cache isolation, stale-generation rejection and local imported-cover retention. Android private cover files do not establish portable artwork backup or native iOS caching behavior.
- **Upload scope:** Android initial foreground portable-file upload retains originals and durable accepted/uncertain receipts; protected/offline packages are excluded. Synthetic server scan confirmation is Android-live-verified within the evidence; linking to an existing local recording remains pending. Native scan/link behavior is unimplemented.
- **Native extension handoff:** Android extraction `d223178`; focused contracts: `sources/NativeSourceIntegration.kt`, `downloads/ScopedHttpTransport.kt`, `playback/NativeDataSourceFactory.kt`, `ui/sources/NativeSourceUi.kt` and the provider-owned Audiobookshelf core/UI adapters. Preserve optional capability dispatch, ephemeral scoped transport, output-confirmed event semantics, stale-account rejection and composition-only registration in any native equivalent; do not copy Android classes or claim manifests gained authentication/code support. Android's second fake adapter/transport/UI/data-source fixtures passed within the dated evidence; this is not a real second provider or an iOS implementation. No shared-core API changed.
- **Evidence:** [Android branch verification](verification-2026-10-29-audiobookshelf.md) and [remaining acceptance gates](../future-plans/audiobookshelf.md). Focused Android fixtures/rendering do not establish native iOS parity; no iOS behavior has been implemented or verified for this batch.


## KVEKK-WELCOME-2026-11-01 — optional setup and frog companion

Status: **native welcome/replay, source preferences, folder workflow, companion and private covers implemented with bounded verification** in [native catch-up evidence](../../ios/verification-2026-11-06-catchup.md). Profile scenery/object acceptance below is superseded by the user-requested centered frog/cannon in [final CPU/UI evidence](../../ios/verification-2026-11-06-background-cpu.md). Exact Android copy/geometry and broad acceptance remain separate; unchecked items are not absent-code claims. Current Android source range is **`2e3a7be..v2026.11.01.1`**, authorized release candidate **`2026.11.01.1` / code `72`** (tag prospective at verification). Its baseline is released `v2026.11.01` / code `71`, commit `2e3a7be097a35129afe2c00f56be0b136cc6629c`. Native iOS owner: selected native welcome/listener workers. [Design contract](kvekk-welcome-design.md) and [verification record](verification-2026-11-01-kvekk-welcome.md#final-code-72-gate--202611011) separate earlier revision-8 device evidence, later preview-only refinements and the final 1,016-JVM/lint/signature gate. User owns further gameplay testing; no hosted publication is claimed; native results are limited to the linked evidence.

Source paths: Android `ui/WelcomeScreen.kt`, `ui/App.kt`, `data/WelcomePreferences.kt`, `sources/DiscoverySelection.kt`, `sources/SourceRegistry.kt`, `AudiobookApp.kt`, `ui/SourcesScreen.kt`, `ui/FrogArtwork.kt`, `ui/FrogPondScene.kt`, `ui/FrogGame*.kt`, `ui/ProfileScreen.kt`, `ui/AboutHelpScreen.kt`, `ui/Player.kt`, upstream `ui/ChangeCoverArt.kt`/`data/UserCover.kt`, existing atomic `data/Library.kt` cover update, `ui/WelcomeSessionHost.kt`, new `data/FolderRootImport.kt`/`ui/FolderLibraryImportPanel.kt`, `playback/BluetoothOutputChooser.kt` and `ui/CastControl.kt`. The duplicate development cover store is excluded from the final source.

- [ ] Native skippable four-page Welcome/Sources/Folder/Ready setup, with horizontal swipe/button navigation, current pill/other dots, settled-forward source-draft apply and no swipe completion on Ready; existing empty/populated installs bypass automatic wizard; migrate old step 3/4 to new Ready 3 once using the stored schema, preserve process/recreation progress and temporary-route session state, and restart from Help without resetting library, accounts, folders or settings.
- [ ] Genuine persistent source discovery preferences, explicit recommended action, all-off empty guidance and consistent enabled-provider search/recommendation/cache behavior; preserve saved-book acquisition and accounts.
- [ ] Concise optional folder destination with visible selected-folder/change control and a shared mutation-free candidate preview followed by explicit confirmation. Recheck normalized identities transactionally, exclude whole overlapping book candidates without fragmenting chapters, retain independent flat-root files, and preserve originals/progress. No automatic watcher claim; native folder permissions differ from Android URIs.
- [ ] Remove Make it yours from onboarding while retaining native playback/sleep settings elsewhere. Keep truthful optional Audible sign-in copy (public details do not require sign-in), smaller provider icons and a full **Libby** provider card after Audiobookshelf, with simple title/current library/Change library action, using the existing native chooser; selection/cancel must retain setup state.
- [ ] Revised warm storybook welcome with bundled substantial Fraunces serif for page titles only, matching the K logo (revision 5 restores supporting subtitle/benefit/provider/group/note titles to native sans; no rounded font is required), centered K/title/**Audiobook Library** lockup, exact current benefit titles/copy including **Everything on device**, illustrated folder page and tranquil forest-pond Ready scene with 2–3 small original geometric/logo-lineage frogs, followed by centered burnt-orange serif title **All set.** and sans subtitle **Go find your next listen!**. Compact side-by-side nonclickable **Early access** Lab note says **Thanks for trying Kvekk. Send feedback or report bugs in About & Help.** with no direct feedback URL, bottom-anchored within the scrollable content viewport above the independent footer (short-height content must scroll without overlap); first-run dominant **Browse books** enters discovery, replay returns to Help.
- [ ] Revised audio-first source composition: Audible, AudiobookBay, Audiobookshelf in order, then secondary audio and grouped metadata; separate truthful account/server actions and discovery toggles. Revision 4 removes the two small welcome availability/network-address footnotes without changing downstream torrent consent. **Start with free sources** excludes torrent/account/server/store/library providers, and explicit all-off remains empty. Audiobookshelf setup returns to the preserved draft/step using native routing.
- [ ] Edge-to-edge cohesive Profile pond with natural canopy silhouette, padded settings content, brand-brown and actual K-logo frogs among the tappable inhabitants; explicit frog hop/Kvekk response, apple drop, log motion and right-rolling rock revealing a blue diamond with a separate explicit website action; independent rapid Kvekk projectiles use fixed local random fonts, velocity/spin and measured lifetimes. No idle/parallax loop; offscreen/background/reduced-motion equivalents and meaningful hit targets. Profile icon outline/fill crossfade follows selection; Ready/Lab motion is visible/resumed gated.
- [ ] About arena retains points/Close only, tap/hold/key/accessibility equivalents and lifecycle pause/explicit resume; smooth continuous speed growth, speed-based fly rewards, grounded-safe flying hazards from 10 points, progressively bundled app/player/logo/book/cover/source obstacles and actual K-logo player at 100 points; retain deterministic passability/collision/scoring protections and user-owned gameplay validation.
- [ ] Stable unslashed output icon, with truthful separate Cast limitations and Bluetooth/phone routing. Match native platform capabilities: Android uses API34+ system output chooser or settings fallback, not arbitrary bonded-device app reconnection; an iOS equivalent needs its own route/receiver evidence.
- [ ] Full-player cover long-press options preserve tap playback behavior; device image change persists without replacing concurrent book/progress state or deleting an attached image if its saving task is cancelled after commit; global title/author visibility matches existing appearance preference. Current Android JSON backup does not bundle copied custom cover images; native backup behavior needs its own truthful explanation.

Android work does not establish native iOS parity. No iOS source or shared business contract changed in this batch.

## IOS-2026-11-01-ANDROID-ID — Android application identity

Android source: `5a4ae9f..287091a`; paths: `app/build.gradle.kts`, Android updater and release scripts.
Status / owner: Android-only fallback / distribution. Evidence: [identity verification](verification-2026-11-01-application-id.md).

- Android changes its installed application ID to `no.nixo.kvekk` with a fresh installation and no automatic migration. Kotlin namespace remains unchanged. iOS bundle identity/distribution and shared-core are unchanged; no iOS rename is authorized.

## IOS-AUDIBLE-DOWNLOAD-20261031 — Audible download details and progress

Android source: `3baab43..c55e3a7`, recovered from `cbe0502`; focused paths: `sources/audible/AudibleDownloadInfo.kt`, `AudibleSource.kt`, `ui/AudibleBookDownloadAction.kt`, `App.kt`, `BookDetails.kt`, `BookDetailSourceCard.kt`, `DiscoverScreen.kt`.

Native status: preparation/transfer states, duplicate-enqueue guards and portable handoff exist with bounded catch-up evidence; signed metadata-only size preflight now has bounded parser/signed-transport/cache and synthetic native UI verification in the new [listener-feature batch](../../ios/verification-2026-11-06-listener-features.md). Size stays explicit when unavailable. See [native catch-up evidence](../../ios/verification-2026-11-06-catchup.md).

- [ ] Show recording-specific preferred format and estimated size from signed metadata-only preflight, with truthful unknown-size/retry and final-size caveat; no licence request for a size estimate.
- [ ] Show preparation/active/terminal transfer state, guard duplicate preparation across owned/catalog offers, and hand off to Downloads only after enqueue. Preserve source-page access.

Evidence: [historical UI and current integration checks](verification-2026-10-31-audible-download.md). Consolidation passed48 focused JVM tests and instrumentation compilation. The subsequent [Android release verification](verification-2026-11-01-audible-release.md) records fresh isolated UI checks and the signed release; historical UI evidence remains version-specific. The old Cast feedback variant was not ported into current Android. Current iOS implements the portable workflow subset linked above; metadata-only format/size preflight passed bounded synthetic/native gates, while live paid-account preflight and broader provider verification remain open. No shared-core parity is inferred.


## IOS-20261102-RESTORE-SNOOZE-SOURCES — recovery and source management

Android source: `adc035f..v2026.11.02`; focused paths under `app/src/main/java/app/mybooks/`: `data/BackupAudioReconnect.kt`, `data/LibraryBackup.kt`, `ui/BackupScreen.kt`, `ui/App.kt`, `playback/SleepController.kt`, `ui/SourcesScreen.kt`. Status: **native snooze/source subset implemented with bounded verification; backup recovery/mutations excluded**. See [native catch-up evidence](../../ios/verification-2026-11-06-catchup.md). Manual and motion snooze share the optional cue/duck/restore path; physical audible/sensor behavior remains unverified. Compact directory/details and explicit all-off preferences are implemented. Unchecked rows retain broader/excluded acceptance. No shared-core contract changed. Android evidence: [2 November verification](verification-2026-11-02-restore-snooze-sources.md).

- [ ] On portable backup restore, rescan the locally selected audio folder and reconnect only a complete, exact, unambiguous recording match; preserve progress, bookmarks, imported originals and current sign-ins. Offer choosing a folder after restore. Keep enhanced/private Audible audio missing until it is acquired again on that installation.
- [ ] Explain that portable backup omits sign-ins/source add-ons, with an explicit route to source management after restore.
- [ ] Expose Delete files in book-list, series-shelf and Continue listening long-press menus for local audio. Explicitly review exact filenames, downloaded/imported-original counts and shared/access exclusions before permanent user-requested deletion, with writable document/tree or Android media-consent recovery followed by a fresh review and confirmation. Keep shared files referenced by unselected books, preserve book/progress/history and track positions, and report each successful/skipped/failed file. Imported-original deletion is permitted only through this explicit workflow; ordinary Remove from library and automatic cleanup still preserve originals. Android UI refinement is uncommitted on `93b9447` in `ui/{LibraryScreen,LibraryShelves,LibraryFileDeletionFlow,App}.kt` with the separate data deletion engine; native verification pending.
- [ ] Apply optional snooze confirmation to manual and motion snooze. Keep the short cue audible over resumed media, briefly lower the book volume, restore timer-derived volume, and retain the listener's off choice. Confirm real native output separately.
- [ ] Compact source directory with discovery switches and a clear Search & discovery heading; source details expose truthful account state, discovery scope and native account/management actions. Android debug builds retain three comparison previews; released Android defaults to Rows.

Android emulator evidence does not establish iOS parity, physical audio routing, live provider authentication or paid downloads. Website-only torrent copy and footer interaction do not require a native port.

## Android library refresh and catalog actions — 2026-11-06

Android source: the “Refresh library folders and clarify book detail actions” commit based on `b7f6429`; `ui/App.kt`, `LibraryScreen.kt`, `LibraryRefresh.kt`, `DiscoverScreen.kt`, `BookDetails.kt`, `DiscoveryHome.kt`. Status / owner: **implemented native subset with bounded tests/rendering / native library and detail owners**. Pull refresh, On device scan/picker, duplicate/progress protection and catalog save/rating treatment are in [native catch-up evidence](../../ios/verification-2026-11-06-catchup.md); chosen Library B/default/foreground-return checks are in [final CPU/UI evidence](../../ios/verification-2026-11-06-background-cpu.md). The checklist retains broader provider/error acceptance, not a declaration that these controls are absent.

- [ ] Pulling down a library list refreshes the configured audiobook folder and connected provider libraries; independent provider failures retain useful results and cancellation stops pending work.
- [ ] On device offers a scan icon beside display controls even when empty. One click scans/imports the configured folder with duplicate and progress protection. Missing folder opens the system folder picker and scans after selection; cancellation preserves the library. Keep recent/source-filter empty-state recovery when local audio exists.
- [ ] Catalog Add to library precedes Sources, following the promoted owned Audible download group when present. Retain distinct acquisitions in other source cards. Lower independent thumb toggles follow an inline **Rate:** label, use outline/selected-fill states and retain reversible feedback. The compact finished-book row also retains the Rate: label beside its thumbs. Omit the separate Check sizes again control; unavailable download size remains explicit, and transfer-recovery actions remain available.

Android bounded evidence: [library refresh and catalog actions](verification-2026-11-06-library-actions.md). Android evidence does not establish iOS parity.


## IOS-20261118-LISTENER-IDENTITY — listener completion, comparison and saved recordings

Android source: listener fixes building on PRs #40/#41; final source/artifact identity belongs in the [batch verification record](verification-2026-11-19-listener-fixes.md). Focused paths under `app/src/main/java/app/mybooks/`: `data/LibraryIdentity.kt`, `data/Library.kt`, `playback/PlaybackConnection.kt`, `playback/PlaybackStart.kt`, `sources/TextSanitizer.kt`, `sources/downpour/DownpourSource.kt`, `sources/libro/LibroNativeUi.kt`, and `ui/{App,BookDetails,BookDetailSourceCard,BookDetailOfferFacts,BookSummary,BookmarksSheet,LibbyAccountSheet,ProfileScreen}.kt`. Status / owner: **pending / native iOS library, playback and detail owners**. No shared-core contract changed. This entry describes Android behavior; batch verification and publication evidence belong in the release verification record.

- [ ] Label the rolling listening period **Last 7 days** and include today plus the preceding six local calendar dates. Keep the daily chart independent of the selected totals period.
- [ ] Settle the mini-player's starting state on terminal playback. Late audio-readiness callbacks must not restore its spinner or startup anchor; retain natural-completion details behavior.
- [ ] Consolidate Libro.fm recordings into one source card with explicit edition access. Edition selection updates that recording's own facts and acquisition target. Omit generic availability filler; use accessible refresh icons for Audible library checks and Libro.fm not-owned, failed-check and Files states. Retry access for the selected recording without inferring ownership; retain meaningful ownership/release/error states.
- [ ] Preserve paragraph breaks from newly fetched descriptions and present long older flattened summaries in readable paragraphs without rewriting saved text or inventing prose.
- [ ] Expose **Manage loan(s)** on matching borrowed Libby cards through the existing loan flow, including downloaded books; keep Play primary when local audio is available.
- [ ] Reuse an unambiguous empty Audible save for its matching ABB download. Present older unique saved/downloaded pairs as one item while retaining original IDs, source references, files, progress, history and bookmarks. Route explicit finished/unread, bookmark access and library removal through retained members. Refuse ambiguous matches, bundles, conflicting known volumes/narrators/abridgement and two acquired recordings; preserve distinct editions.

Behavior homes: [saved/downloaded identity and listening activity](library-care.md#saved-books-and-downloaded-recordings), [source cards and summaries](listener-redesign.md#book-details). Android implementation does not establish native iOS behavior, live-provider success or physical audio verification.
