# Implement listening, series, and releases

Status: implemented on Android branch `codex/listening-releases`, parent `469dd59`, through `0d3ebe8`. Integrated QA is pending. This records source implementation, not a release or completed acceptance checks. The [product design](listening-series-and-releases.md) owns behavior and visual decisions. Current behavior and limits live in [personal discovery](../development/personal-discovery.md) and [library care](../development/library-care.md#listening-activity); native iOS work remains [pending](../development/ios-parity-backlog.md#ios-listening-releases-20261109--agenda-series-activity-and-cover-walls).

## Implemented shape and departures from the proposed stack

- The work is integrated on one branch rather than seven stacked PR branches. The numbered PR sections below retain the original slicing and acceptance targets; they are not evidence that each target passed.
- Release observations, reminder choices, and delivery/reveal acknowledgements use the separate `release-agenda-v1` SharedPreferences store in `data/ReleaseRepository.kt`. Activity uses `listening-activity-v1.db` through `SQLiteOpenHelper` in `data/ListeningActivityRepository.kt`. Neither changes the library Room schema, which remains version 4. The proposed Room migrations below were not implemented.
- Release evidence currently accepts native Audible recordings whose source URL matches the selected marketplace. Other provider dates are excluded until their adapters supply equivalent provenance. Unknown release zones remain unknown; passing a scheduled date does not confirm availability. The broader provider coverage and source-removal acceptance below remain separate requirements.
- Reminders use one inexact daytime `AlarmManager` window, reconciled after app entry, reboot, and clock changes. WorkManager and exact-alarm permission are not used. Choices stay on this device; no background catalog polling or cross-device reminder synchronization is implemented.
- Shared Series detail, Profile listening/session History, and the optional Similar books/topic cover walls are included in this branch. The cover walls have a list fallback and leave ordinary text search unchanged. Their inclusion does not establish visual acceptance or publication.

All Kotlin paths in this document are relative to `app/src/main/java/app/mybooks/` unless stated otherwise. Consult the current source before using the original proposed filenames or branch commands below.

## Original parent and sequencing plan

The original planning snapshot below predates the resolved parent `469dd59` and is retained for context. Its active-chat descriptions and working-tree observations are historical.

The predecessor is [PR #5, Implement the 8 November listener review](https://github.com/nixolas1/kvekk-audiobook-library/pull/5), with [its review plan](../development/review-round-2026-11-08-plan.md). At inspection, checkout `codex/review-round-2026-11-08` has HEAD `ba84765e593bc4ea9f3d82cd357e14002d6abd71`. Its working tree also contains ongoing review, local-output, Libby, and QA edits. That SHA is an orientation reference, not the final implementation base.

The coordinator confirmed an active Codex chat, "Implement latest plan and design", using this checkout. Coordinate its final handoff before implementation. "Research read-along features" is idle and research-only. Do not overwrite, reset, cherry-pick unidentified edits, or treat the current dirty tree as a stable parent.

1. Ask the predecessor owner for its final commit, retained changes, tested artifact, and unresolved failures. Reinspect `git status`, PR #5's current head, and the files named below.
2. After PR #5 merges, create `codex/releases-contract` from its actual merge commit on updated `main`. Before merge, branch from its agreed final head and target PR #5's branch. Record that parent SHA in the PR.
3. Stack subsequent branches on the accepted preceding commit. If PR #5 changes or merges by squash, rebase the stack onto its actual final commit, retarget the first PR to `main`, and rerun affected checks. Do not replay commits already contained in the merge.
4. Use bounded implementation workers with explicit file ownership. Assign one worker all Gradle builds, device interaction, and any later authorized publication. Serialize changes to `ui/App.kt`, `data/Library.kt`, and `playback/AudioService.kt`.

Retain the predecessor's search-mode, edition-grouping, Library, player, and source fixes. Its current changes do not implement this agenda: `ui/DiscoveryHome.kt` still constructs the mixed "Upcoming and new audio" shelf through `PersonalDiscovery.releases()`. Existing `CatalogBook.releaseDate` and `Book.releaseDate` strings do not establish recording, region, date precision, or verified availability.

The sections below describe the original proposed slices and their acceptance targets. Use the implemented-shape section above for current storage and provider scope.

## Land the release agenda first

### PR 1: recording identity and release evidence

Branch `codex/releases-contract`, parent PR #5's resolved final commit. Own new proposed `sources/ReleaseEvidence.kt`, proposed `data/ReleaseRepository.kt`, focused provider adapters, and the necessary Room migration in `data/Library.kt`.

Define work identity separately from recording identity. Store provider and provider item ID, selected region, language, date precision, release-zone evidence, availability evidence, checked time, and attribution. Represent exact, month-only, unknown, and removed dates explicitly. Keep print publication dates outside audiobook day groups. An unknown release timezone must not become an invented regional midnight.

Reuse conservative matching from `sources/DiscoveryMetadata.kt` and `sources/DiscoverySelection.kt`. Preserve alternative recordings and conflicting dates. Persist release observations separately from library membership. Cache refresh must not add books, overwrite recording facts, or reset progress. Add explicit relevance reasons and hidden-release choices. Followed series and authors qualify; listened-series matches need confident evidence. Saved unread authors do not silently qualify.

`data/Library.kt` currently defines Room version 4 and migrations through `MIGRATION_3_4`. Choose the next version from the final parent, export its schema, and register the migration. Do not hard-code version 5 before rechecking concurrent work. Establish a silent initial observation baseline now for later reveal eligibility.

Acceptance: trimmed provider fixtures cover audio versus print dates, differing regions/languages, ambiguous works, duplicate editions, month-only dates, stale cache, source removal, and changed IDs. Extend `PersonalDiscoveryTest` where its selection behavior changes. Extend `LibraryMigrationTest` and `DiscoveryPersistenceTest` for the new state. An actual in-place disposable-device upgrade retains audio URIs, grants, accounts, bookmarks, follows, finished flags, and positions. No reminder permission or scheduler belongs in this PR.

### PR 2: illustrated agenda and Discover entry

Branch `codex/releases-agenda`, parent PR 1. Own proposed `ui/ReleaseAgendaScreen.kt` and proposed `ui/ReleaseCard.kt`, plus bounded integration in `ui/DiscoveryHome.kt` and `ui/App.kt`. Keep the existing `ui/DiscoverScreen.kt` search behavior intact.

Replace the mixed release shelf with one compact agenda preview and See releases. Add Upcoming and Released selections, date groups, a featured nearest relevant title, and compact later cards. Do not repeat the featured title below. Retain unrelated For you recommendations. Add a month jump and Today shortcut when the agenda length warrants them, including an honest empty-month state.

The final card interaction is explicit:

- The title with its trailing arrow opens existing book details for the selected recording. There is no Details button.
- The metadata row presents the calendar date, then days remaining, then the bell on the same line. Date and countdown have equal optical weight. Reserve the bell's native touch target before wrapping long date text within the row.
- Render the reminder control in this PR, then enable it in PR 4. Keep it visibly unavailable with an honest explanation until reminders ship. Do not expose a dead enabled action.
- Released cards show their date and relative age and omit past-date reminders. Scheduled today, confirmed available today, and passed-but-unconfirmed remain distinct states.

Use title-specific supplied artwork, preserve the complete portrait or square cover, and use an honest placeholder for missing art. Wide key art requires actual title-specific evidence. Sample concept art is not real audiobook cover evidence.

Acceptance: agenda projection tests use an injected date and region, cover grouping/order/precision, and prove that date passage never asserts availability. Extend `PersonalDiscoveryUiTest` for preview navigation and exact scroll restoration. Add agenda UI cases for both tabs, a long title, missing art, empty/stale/offline states, region changes, and selected recording navigation. Inspect complete screens at normal text size in affected light, dark, and OLED themes. Verify full covers, equal date emphasis, title-arrow discoverability, date/countdown/bell alignment, separate 48dp targets, and no Details button. Preserve the old shelf only until its replacement is wired, then delete it in this PR.

## Consolidate series before enabling reminders

### PR 3: one ordered Series detail

Branch `codex/series-detail`, parent PR 2. Own proposed `ui/SeriesDetailScreen.kt` and proposed series projection logic. Integrate entry points in `ui/LibraryScreen.kt`, `ui/DiscoveryHome.kt`, `ui/DiscoverScreen.kt`, `ui/BookDetails.kt`, and `ui/App.kt` through one owner.

Reuse `ui/SeriesEditionList.kt`, `ui/SeriesReadSelectionSheet.kt`, `data/SeriesReadSelection.kt`, and the predecessor's edition grouping. Library, Explore, Following, and the book-details series line open the same destination. Keep ordered main sequence, explicit extras, decimal and conflicting positions, edition choices, and observed coverage. Preserve conservative next-unread selection. Offer one Resume, Play, or Find audio action. Series picks remains its optional ranking destination.

Read selection reviews known works before saving. Library destructive actions operate only on saved members. Undo must not replace later playback progress. Following, opening, and saving never mark read. Remove superseded series-detail variants after migrating every entry point.

Acceptance: extend `SeriesReadSelectionTest` and `LibrarySeriesRecoveryTest` for ambiguous series, numbering gaps, alternate editions, partial coverage, read cancellation, and undo after playback. Extend `SeriesReadJourneyTest` for every entry route, matched local Play versus unknown Find audio, offline reopening, exact Back restoration, and safe saved-member deletion. Compare fresh and populated full screens and preserve Library shelf layouts.

### PR 4: saved reminders and one release-day sheet

Branch `codex/release-reminders`, parent PR 3. Own proposed reminder repository, scheduler, and notification receiver under `data/` and a focused new package, the manifest/dependency changes, and agenda bell wiring. One integration owner adds modal arbitration in `ui/App.kt` and the eligible Discover entry point.

WorkManager is not currently a dependency. Add it explicitly if chosen for durable, inexact daytime work. Ordinary date reminders must not require exact-alarm permission. Request Android notification permission only after the listener chooses a reminder. Store the choice even when permission is denied and explain the in-app-only result. State the delivery hour and avoid a midnight guarantee.

Persist reminder choice, effective date, generation, delivery acknowledgement, and reveal acknowledgement. Use stable work, recording, region, reminder-kind, and effective-date identity. Transactions make refresh/restart/retry idempotent. Date changes update pending work. Removed or approximate dates, source removal, and market changes suspend affected reminders without discarding choices. Reconcile timezone changes and process restarts. A postponed release may alert once on its new date. Do not replay old system notifications after offline recovery.

Enable separate unset/set/edit/remove bell actions with title-specific accessible labels and selected state. A bell tap preserves agenda position. Unknown dates explain why a day reminder is unavailable. The title-arrow action still opens details.

Coalesce new eligible releases into one dismissible Discover sheet and same-day system notification. Only explicit follows or individually awaited titles qualify for the reveal. Baseline existing observations, imports, migrations, and first follows silently. Suppress the sheet during playback, player display, onboarding, acquisition decisions, and other modals. Bound and label any catch-up sheet. Notification taps open the correct recording or the agenda when several releases are grouped.

Acceptance: use a fake clock and scheduler to test denied/granted permission, retry, reboot/restart reconciliation, repeated refresh, duplicate editions, changed dates, removed dates, daylight-saving transitions, timezone travel, source removal, and offline catch-up. Assert persisted delivery and reveal outcomes. Device tests cover bell state persistence, modal suppression, notification deep links from cold/warm launch, and agenda position. Physical-device evidence is required for claims about delayed Android delivery; emulator callbacks do not establish reliability.

## Measure activity before showing totals

### PR 5: local activity ledger and session accounting

Branch `codex/listening-ledger`, parent PR 4. Own proposed `data/ListeningActivityRepository.kt` and new Room entities/migration. One designated owner changes `playback/AudioService.kt`. Audit actual Media3 and Cast state paths before choosing the confirmed-playback signal.

Use monotonic confirmed-playback intervals with stable session IDs and bounded durable checkpoints. Close intervals on pause, buffering, stop, media change, disconnect, and service destruction. Never count preparation, seek jumps, or unconfirmed remote playback. Speed changes do not multiply wall-clock time. Crash recovery retains only the last defensible checkpoint. Store enough wall-clock boundary evidence to split periods without changing accumulated duration after timezone changes.

Record manual marked-read and recording-end completion separately. Count unique confidently matched works per period. Rereads add duration but do not duplicate a work's period completion count. Legacy finished flags are an undated snapshot. `playback/ListeningHistory.kt` is a capped 2,000-event journal and cannot backfill listening time or finish dates.

Before enabling collection, define retention, clear-activity semantics, and the visible tracking-start date. Keep data local. `data/LibraryBackup.kt` currently needs separate review before any activity portability claim. If activity export/restore ships, version the format, preserve stable IDs, test idempotent merge, and update [library care](../development/library-care.md). Otherwise explicitly exclude activity and preserve that limitation.

Acceptance: pure accounting fixtures reconcile known wall time through speed changes, pause/buffer, seek/replay, sleep stop, process death, midnight, timezone changes, and manual versus automatic completion. Real Media3 fixture playback validates state transitions and persisted totals. Add upgrade and deletion tests. No Profile total ships until the measured intervals reconcile.

### PR 6: Profile Listening and session History

Branch `codex/profile-listening`, parent PR 5. Own `ui/ProfileScreen.kt`, `ui/ListeningHistorySheet.kt`, and `ui/ListeningHistoryFormat.kt` as present at inspection. Recheck these files on the final parent before assigning ownership.

Add compact period totals, the period selector, tracking boundary, metric explanation, activity controls, and History navigation. Show Finished in your library as the undated legacy snapshot. Group History by date/book/session while preserving existing seek, chapter, sleep, and return-to-position actions. Removed books retain a title snapshot or honest unavailable label and no broken playback action.

Acceptance: reconcile displayed totals against PR 5 fixtures. Cover fresh, upgraded, imported, restored, and cleared-activity libraries. Verify history navigation from Profile and player, removed-book actions, period boundaries, empty periods, and Back restoration. Capture real full screens with sample metrics labelled. Do not derive hours from book position or imply cross-device totals.

## Keep the cover wall optional

### PR 7: Similar books and tags, only after core acceptance

Branch `codex/similar-cover-wall`, parent PR 6. Own focused detail recommendation components and their integration below acquisition and recording comparison. Reuse actual provider recommendations, explicit tags, and existing Explore topics. Preserve provider order/attribution and local recommendation reasons. Collapse only confident work matches.

Use a two-column mobile cover wall only if it improves the actual full-screen detail layout. Keep titles readable without hover. Open standard details with Play, Find audio, or eligible recording choices. Back restores the exact selected book and scroll. Do not add a new destination or repeat Follow/read/acquisition controls.

Acceptance: fixtures cover no provider, empty tags, unsupported topic, stale cache, missing audiobook match, and ambiguous works. Recommendation failures cannot delay Play or Download. Critique the actual parent screen before adoption. This PR can be dropped without blocking the earlier stack.

## Verify and hand off each slice

Follow the [change-to-check matrix](../development/agent-workflow.md#builds-and-verification). The designated build/device worker compiles each integrated slice and runs its focused checks on an identified artifact. No competing Gradle build or source edit may overlap a release build. Preserve the real library and verify serial, package, and signing identity before every installation.

For UI slices, complete the [design critique and recheck](../development/agent-workflow.md#design-critique-and-visual-verification). Record up to three concrete findings, adopted changes, and their rendered recheck. Deliver contextual screenshots from the actual app, honest fixture labels, source SHA, artifact identity, and separate functional, visual, and request-adherence verdicts. Verify at normal text size only.

Each PR records its exact parent, owned paths, focused results, upgrade evidence where relevant, and remaining live-provider or physical-device limits. Update the single [iOS parity backlog](../development/ios-parity-backlog.md) with the Android commit/range and pending native behavior. Android stays primary. Documentation-only changes require link/diff checks, no APK or version bump. Publish only after explicit deployment authorization and completion of the integrated batch through the existing saved pipeline.
