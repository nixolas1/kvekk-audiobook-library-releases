# Native iOS catch-up implementation plan — 6 November 2026

See [current iOS status](ios-parity-backlog.md#current-ios-status) for the latest implementation and evidence. The scope and results below describe the November builds.

The selected native batch and five listener additions passed bounded checks. Neutral background simulator playback averaged 1.10445% process CPU (approximately 1.1%, within the preceding optimized batch’s range); the 0.5% target remains open. Library B was the chosen default. Profile showed the centered 92pt branded frog and word cannon. Tested source and artifact identities, tests, counters and light UI results are in the [listener-feature evidence](https://github.com/nixolas1/kvekk-audiobook-library-releases/blob/6d339154a93e158e5faaedae97b492cbe2bbebb6/ios/verification-2026-11-06-listener-features.md); the [previous CPU evidence](https://github.com/nixolas1/kvekk-audiobook-library-releases/blob/6d339154a93e158e5faaedae97b492cbe2bbebb6/ios/verification-2026-11-06-background-cpu.md) retains its earlier optimization and profiler exports.

**Historical first catch-up:** implementation began on `15d3298` plus uncommitted `ios/` changes. The [earlier native evidence](https://github.com/nixolas1/kvekk-audiobook-library-releases/blob/6d339154a93e158e5faaedae97b492cbe2bbebb6/ios/verification-2026-11-06-catchup.md) records selected-photo persistence, welcome/library/player journeys and the then-current dark Profile pond with six static fireflies. Its `7e8e185` compatibility/harness baseline showed flat CPU while wall-clock reads fell from 44 to zero. That CPU result and pond direction describe the earlier artifact; the later CPU reduction and centered frog supersede them.

This plan retains original assignments and acceptance conditions below. The [parity backlog](ios-parity-backlog.md#current-remaining-work) owns current remaining work; the [iPhone plan](../future-plans/ios-app.md) owns architecture and distribution scope.

## Selected scope and boundaries

Prioritize performance, then complete the selected listener, source, welcome, Profile, companion, and custom-cover features. Welcome and companion work remain part of this task; phase order does not remove them from scope.

Exclude backup recovery and backup mutations, Audiobookshelf, the protected-HQ Audible acquisition pipeline, Android changes, website changes, and releases. Keep the existing portable Audible acquisition and its truthful limitations. Do not alter iOS bundle identity, add hosted CI, or infer authorization for physical-phone installation.

The audit inspected current Swift source and Android commits including `176f033`, `c085e10`, `3c30561`, `b7f6429`, `523339e`, and `2e86bb8`. Several historical backlog items already exist in Swift. Inspect each affected implementation before assigning work; port the remaining behavior rather than recreating the baseline.

## P0: establish performance and protect build ownership

The existing background/playback worker owns `ios/MyAudiobooks/Playback/PlaybackService.swift`, `Playback/SleepMotionMonitor.swift`, the balance DSP implementation, their focused tests, snooze confirmation, and all sequential builds and device interaction. Confirm exact DSP/test paths with that worker before assigning adjacent files. No other worker edits these files or runs builds, tests, simulator actions, or publication commands.

1. Freeze all source writers before the baseline build and measurement. Record Git identity plus a patch identity for uncommitted inputs, artifact, toolchain, simulator/device, fixture, and measurement method.
2. Measure populated-library idle, paused player, active playback, background playback, and Profile visibility independently. Use representative existing local audio. Record simulator findings separately from physical output and power claims.
3. Fix measured recurring work first: polling, observation invalidation, motion monitoring, DSP work, and offscreen animation. Preserve progress persistence and actual playback. A neutral DSP fast path needs measured justification and sample/channel/effect equivalence.
4. Freeze again for the worker's focused checks and repeat the same measurements. Preserve the baseline and resulting logs outside tracked source. Do not claim an improvement from code inspection alone.

Other workers can prepare bounded source changes between freeze windows. The coordinator announces each freeze and release of the build window. Reassess new animation or observation cost as later phases integrate.

## P1A: refresh the library and preserve series

Library worker owns these existing files: `ios/MyAudiobooks/UI/LibraryBrowserView.swift`, `UI/LibraryProjection.swift`, `UI/LibraryPresentation.swift`, `Imports/FolderLibrary/FolderImportService.swift`, `Imports/FolderLibrary/FolderScanner.swift`, and `Data/LibraryStoreAudibleSync.swift`. It can add `UI/LibraryRefreshCoordinator.swift`, `Data/LibrarySeriesRecovery.swift`, and focused library-refresh/series tests. Request coordinator review before editing another data owner.

Add pull-to-refresh using remembered accessible folders and connected supported library providers. Keep useful results when one provider fails, cancel outstanding work on cancellation, and prevent duplicate refreshes. Add an On device scan action beside display controls, including empty states. Without a folder, open the native picker; cancellation preserves state. Reuse candidate preview and explicit import semantics where the native folder workflow requires them.

Keep fixed shelf slots while preserving each cover's natural ratio and controls. Recover display-only numbered series membership conservatively from complete-library evidence before filters. Preserve known series when refreshed metadata omits it. Do not change backup restore or merge rules.

Acceptance: cover mixed ratios, long titles, ambiguous series, explicit nonauthor credits, hidden/source-filtered books, empty library, missing folder access, cancellation, one provider failure, duplicate import, and retained progress. Reuse existing author-set normalization rather than replacing it.

## P1B: compact details and portable acquisition

Details worker owns `ios/MyAudiobooks/UI/BookDetailView.swift`, `UI/BookActionsViews.swift`, `UI/Sources/SourceViews.swift`, and focused detail/action tests. Add small focused components rather than growing the source browser root. Coordinate any `BookArtwork` changes with the custom-cover owner.

Use compact centered contributor and recording facts, consistent acquisition/save heights and spacing, one primary action group, outlined Add to library and a readable non-mutating saved state with adjacent overflow. Preserve independent reversible feedback and the inline Rate label. Retain native Back/swipe dismissal while removing redundant detail chrome where appropriate. Keep source acquisition and recovery actions distinct.

Place format/protection/export explanations behind one named help action. Present only formats the existing native portable pipeline supports. Omit a protected-HQ choice and do not make new protected-audio promises. Preserve truthful unknown sizes, current preparation/progress, duplicate-enqueue guards, and source-page access. Metadata-only size preflight is allowed only if it can reuse the existing portable contract without requesting a license; otherwise retain explicit unknown size and record the limit.

Acceptance: saved/catalog/owned/missing-audio detail origins, unavailable size, loading/error, active transfer, long contributors, saved status without mutation, and successful portable handoff. Preserve recording-specific narrator, size, price, and encoding.

## P1C: refine the player UI

Player UI worker owns `ios/MyAudiobooks/UI/PlayerView.swift`, `UI/PlayerSettingsSheets.swift`, `UI/CompactPlayerView.swift`, and focused presentation tests. It does not edit `PlaybackService.swift`, sleep motion, or DSP. It integrates the Welcome worker's cover-picker contract in `PlayerView.swift` without transferring file ownership.

Match current Android listener outcomes for the two-column speed preset grid, bounded chapter selection opening at the current row, earlier-row scrolling without accidental dismissal, chapter-number interpretation and selection, artwork/metadata balance, configured rewind labels, and compact controls. Retain native player navigation. Propose any new playback-service contract to the coordinator and its owner before implementation.

The existing playback worker completes manual and motion snooze confirmation through one shared path, retains the off preference, briefly ducks the book, restores timer-derived volume, and covers paused/playing/expired boundaries. UI workers do not duplicate this logic.

Acceptance: speed persistence, current and previous chapter selection, cancellation, paused/playing states, mini/full player transitions, actual local playback, and retained position/history. Simulator tests do not establish physical audible cue, lock-screen reliability, or Bluetooth behavior.

## P2: compact sources and retire obsolete Guild

Source worker owns `ios/MyAudiobooks/UI/Sources/SourcesSettingsView.swift`, `Sources/SourceCatalog.swift`, `Sources/SourceMarketplace.swift`, and focused source-preference/retirement tests. Coordinate edits to `UI/Sources/SourceViews.swift` after the details worker finishes.

Create a compact Search & discovery directory with clear enabled state. Put account state, capability, connection, and management actions in source details. Preserve genuine persistent discovery choices across search and recommendations, including explicit all-off behavior and saved-book acquisition. Retire obsolete Guild installation state safely while keeping saved records, audio, accounts for other providers, and history. Do not add Audiobookshelf.

Acceptance: fresh and existing preferences, all-off, reinstall/removal, metadata-only source labels, signed-in/out states, Libby chooser cancellation, stale search cancellation, and preserved saved-book acquisition.

## P3: complete welcome, Profile, companion, and custom covers

Current status: native welcome/replay, companion and private covers are implemented with bounded evidence. The Profile scene brief below is historical and superseded by the user-requested centered frog/cannon. Remaining acceptance limits are in the current backlog and final evidence.

The assigned Welcome worker owns all three groups below, including `App/MyAudiobooksApp.swift` for startup integration only, associated new tests, and assets. All remain required selected work. `PlayerView.swift` and `BookDetailView.swift` stay with the listener UI worker; the Welcome worker supplies the cover integration contract for that worker to apply.

- Welcome owner: new `ios/MyAudiobooks/UI/WelcomeView.swift`, `UI/WelcomeIllustrations.swift`, `Data/WelcomePreferences.swift`, plus `UI/RootView.swift` and `UI/AboutHelpView.swift`. Add a resumable, skippable four-step Welcome/Sources/Folder/Ready setup with native paging, preserved source draft, explicit folder preview/confirmation, settled navigation, and safe replay from Help. Existing installations bypass automatic setup. Exclude Audiobookshelf from source composition. Preserve accounts, library, folder access, and settings during replay/cancellation. Use existing native routing and the source worker's approved preferences contract.
- Profile/companion owner: `ios/MyAudiobooks/UI/ProfileView.swift`, new `UI/ProfilePondScene.swift`, `UI/FrogCompanionView.swift`, `UI/FrogGameView.swift`, and focused deterministic companion/game tests. Port the warm illustrated scene and meaningful frog/apple/log/rock interactions, separate website action, Profile selection treatment, and optional About game. Preserve settings reachability. Match the agreed geometric K-lineage artwork. Include dark/OLED illustration variants and six quiet decorative fireflies. User owns extended gameplay testing; compile and check bounded interaction/lifecycle behavior.
- Custom covers: `ios/MyAudiobooks/UI/BookArtwork.swift`, `UI/BookArtworkLoader.swift`, new `Data/UserCoverStore.swift`, and new cover files/tests/assets. Use a separate local override store rather than replacing catalog metadata. The planned `BookArtwork` contract adds optional `bookID`; obtain its precise signature from the Welcome worker, then have the listener UI worker pass book identity from Library, details, and player. Any `Data/LibraryStore.swift` seam needs explicit coordinator ownership first. Long press opens the native image picker without toggling playback; normal tap retains playback. Validate and copy private durable image data, retain the target through recreation, and preserve concurrent progress/book edits. Cancellation keeps the previous cover. Metadata refresh and reimport retain chosen art. Do not change backup code or claim image bytes are portable.

All motion runs only while its surface is visible and the app is active. Reduced motion uses a still or restrained equivalent. Avoid idle/parallax loops; bound particle/projectile lifetime and drawing cost. Test rapid interactions and dismissal without background work. Welcome title serif, native supporting typography, Early access note, footer spacing, and source/folder language follow current design guidance rather than a literal Compose reconstruction.

## Assigned execution order

The listener UI worker executes P1A first, P1B and P2 second, then P1C. These file groups are sequential under one owner. The Welcome worker owns P3 in parallel after the baseline freeze ends, with the integration seams above. The performance worker retains sole build/device ownership throughout. No worker starts source edits while the baseline freeze is active.

## Integration and completion gates

The coordinator resolves ownership and contracts before each assignment. Only the designated worker builds or interacts with devices. After each source freeze, use the workflow's smallest relevant checks. Shared-core changes require both consumers' gates; prefer native-only changes when no shared rule needs alteration.

Inspect fresh-install and populated-library behavior at normal text size. Capture complete screens for Library, saved/catalog details, player sheets, source directory/details, every welcome step, Profile light/dark, and custom-cover states. Include affected long-title, loading/error, cancellation, and selected/saved states. Label fixtures honestly and retain artifact/source identity.

Run one proportional design critique and correction pass using native screenshots, then recheck adopted changes. Inspect alignment, metadata, spacing before primary actions, reachability, and accidental dismissal. Show verified complete-screen images inline at handoff. Update individual backlog items with actual evidence; do not mark broad groups complete from a successful build.

Report functional, visual, and request-adherence verdicts separately. Include measured performance results and unresolved limits. No release, backup-recovery claim, protected-HQ claim, physical-output claim, or personal-phone deployment follows from this plan.

## Active follow-up — verified CPU reduction and chosen native UI

This follow-up supersedes the earlier Profile scene direction. Prior batch evidence above remains a record of its tested artifact. The [background CPU verification](https://github.com/nixolas1/kvekk-audiobook-library-releases/blob/6d339154a93e158e5faaedae97b492cbe2bbebb6/ios/verification-2026-11-06-background-cpu.md) owns exact source/artifact hashes, tests, counters and comparison limits.

- **Performance:** native AVAudioPlayer handles neutral local 1× playback; effects retain a lazily created DSP engine. Presentation observation gates reduce hidden collection work. Final true-background simulator counters measured 1.0674% / 1.1120%, mean 1.0897%, versus the original 2.0504% / 2.1033%, a 47.5% mean reduction. The 0.5% target was not reached. Identical-AAC Files/QuickLook combined counters averaged 2.9939%; shared media-server CPU is excluded. Final profiler export is complete. It shows 45ms of main-thread sample weight over about 57.7 seconds, largely checkpoints; queried final stacks no longer contain the earlier graph-update path. Sampling is separate from the verified counter percentages.
- **Native checks:** the final focused run passed 42 native tests, including three observation tests. One native UI foreground-return/default-B/cannon journey passed. Saved background progress advanced 21.8124 → 65.9982 seconds with nine revisions over two counter windows totaling 44.0201 seconds. Physical iPhone and battery behavior remain unverified.
- **Profile:** one centered 92pt Kvekk frog in a 176pt region replaces the woodland scene. Normal SwiftUI image rendering preserves the jaw/word cannon while Canvas draws emitted words. Corrected light idle/press captures show the frog and one emitted word; dark and broader lifecycle/rapid-shot claims require separate evidence. The companion game is unchanged.
- **Library:** the user chose B after seeing both native alternatives. B is the production default: stronger collection heading, one count, readable current sort and compact source/display controls. A and the DEBUG capture switch are removed. The final default-B light screenshot passed visual review; filters, checkmarks, source semantics, display choices and folder scanning remain in place.

The performance worker remains the sole build/device owner. Final counters, profiler interpretation and task cleanup are recorded in the evidence; the CPU target is still open. No Android, website, release or physical-phone deployment follows from this work.

## Authorized follow-up — all five listener deltas

The user authorized these five bounded native additions after the completed CPU/UI batch. All five deltas are implemented with bounded verification: 122/122 native tests, four automated UI journeys across targeted runs, and direct same-app/store completion of the bookmark Edit-focus step after a known harness selector failure. The [listener-feature report](https://github.com/nixolas1/kvekk-audiobook-library-releases/blob/6d339154a93e158e5faaedae97b492cbe2bbebb6/ios/verification-2026-11-06-listener-features.md) records exact identities, results and limits. Earlier evidence above is not proof of these additions.

| Delta | Owner and files | Acceptance |
|---|---|---|
| 1. Remote transport commands | `background_review`: PlaybackService, PlaybackPreferences and focused tests | Native next/previous and seek obey configured skips, paused state and listening-history rules. Preserve chapter/recording behavior and current playback progress. |
| 2. Discovery read actions | `ios_gap_review`: DiscoveryBooks, DiscoverSourcesViews, feed/discovery projections, SeriesReadSelection and focused data extension/tests | Mark finished and series selection share canonical work identity; finished editions immediately leave retained recommendations without losing audio/progress or adding duplicates. |
| 3. Bookmark focus and chapter labels | `ios_gap_review`: bookmarks and chapter presentation/tests | Native name focus/keyboard on entry, stable entered text and truthful chapter labels/selection. Injected typing is not proof of physical Mac keyboard input. |
| 4. Portable Audible metadata-only estimate | Welcome/preflight worker: AudibleAPI, AudibleAccountService, new AudibleDownloadInfo, detail/source views, compact estimate helper and fixture tests | Signed High/Adrm metadata GET only; recording/account/market isolation, cancellation and generation rejection; truthful encoded-source estimate/unknown/retry; no licence/key/audio request merely for size and no download blocking. |
| 5. Compact EQ and speaker boost | `background_review`: PlayerSettingsSheets, PlaybackPreferences, balance DSP and focused tests | Bass/Treble first, advanced saved bands available, default-off five-level boost only on a confirmed built-in speaker. Bound/ramp output and bypass unknown/external routes without changing the saved preference. |

The playback worker remains the sole build/device owner for all five deltas. Other workers do not build or interact with the simulator. Integrate every source change before one frozen build/test batch; use the owned simulator at normal text size for native captures and relevant playback/UI checks. Physical-phone installation is not authorized. Actual hardware routing/audible limits remain explicit.

For delta 4, the metadata endpoint is signed `GET /1.0/content/{ASIN}/metadata` with `response_groups=content_reference`, `quality=High`, `drm_type=Adrm`. Cache keys include the opaque account generation, marketplace, ASIN and High/Adrm family; memory holds at most 64 entries (known size ten minutes, unknown one minute, errors uncached). Retry bypasses cache. Account changes clear entries and invalidate visible tasks. Missing reference ASIN yields unknown, not an invalid-response/download failure: Android's known parser requires that identity echo, and no native fixture establishes an identity-less size as safe. Explicit mismatches or unsupported/protected-HQ codecs never supply a size. Estimates remain private presentation data and never replace shared/recording metadata; final prepared M4B size may differ. Existing chapter/licence/download scope is unchanged.

Synthetic metadata payload/signed-request/cache tests and native presentation fixtures passed; they do not establish live paid-account preflight. No live account mutation or download was used to verify the estimate. Preserve the batch exclusions: new backup recovery/mutations, Audiobookshelf, protected-HQ acquisition, Android/website changes, releases and physical-phone deployment.

Final all-five neutral background counters measured 1.10377% / 1.10512%, mean 1.10445%, within the preceding batch's two-window range. Approximately 1.1% neutral CPU is retained; no meaningful regression or further saving is demonstrated, and the 0.5% target remains unmet. Final source/Debug/Release identities, progress/checkpoints, corrected light captures and cleanup are recorded in the listener-feature evidence. Physical headset/speaker/keyboard behavior, live paid-provider breadth and prior dark/geometry limits remain unverified.
