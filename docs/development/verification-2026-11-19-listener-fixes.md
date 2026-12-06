# Listener fixes — 19 November 2026

Final production source: `c07232ed07b49e44a8c360d5d7760f6ce00b678b`, building on PRs #40/#41. This record covers Android checks and rendered fixtures, not public publication or iOS parity.

## Scope and results

- **Listening:** the rolling period reads **Last 7 days**, covering today and six preceding dates. Empty/populated Profile and period controls were exercised.
- **Completion:** actual local WAV playback reached the final file, persisted completion, opened details once and left the mini-player idle. Its terminal caption reads **Finished**. The caption uses Media3's ended state; a manual finished flag at midposition or active replay retains time text.
- **Sources:** one Libro.fm card retains alternate-edition selection and recording-specific facts. Generic availability filler is omitted. Audible and applicable Libro.fm access states retain refresh controls. Matching borrowed Libby cards offer Manage loan(s); multiple matching loans use one management action, while downloaded audio keeps Play.
- **Summary:** newly parsed HTML preserves paragraphs; long older flattened descriptions gain display-only sentence-based spacing. Saved prose remains unchanged.
- **Library identity:** an empty Audible save is reused for an unambiguous ABB download. Older pairs render one library item while retaining both stored IDs and their source references. Focused data-flow checks cover progress, bookmarks and finished/unread changes. Ambiguous offers, bundles, conflicting known volume/narrator/abridgement and two acquired recordings remain separate.

## Verification boundary

Environment: `emulator-5556`, `MyAudiobooks_API36`, API 36; isolated `app.mybooks.dialqa`, font scale 1.0. The real installation and other emulator data were preserved.

The initial integrated tree ran 1,514 JVM cases with zero failures/errors and two skips, and 119 Python cases with zero failures and one skip. Of 28 selected instrumentation cases, 26 passed initially; two obsolete fixture selectors were corrected and those two cases passed on rerun. These checks preceded the final terminal-caption and single-Libby-management-action polish. Final changed-surface results and artifact hashes are recorded below after the recheck.

Final changed-surface checks passed: all three `BookDetailSourceJourneyTest` cases plus `borrowedTitleShowsManagementForEachMatchingCard` (four cases), `ListenerRedesignTest#realPlaybackLogsActionsAndFinalCompletionOpensFinishedDetailsOnce` (one case), and `MiniPlayerCaptionTest` (two JVM cases). The final mini-player assertion needed an unmerged-semantics finder correction; its corrected run passed. In total, 29 distinct instrumentation cases passed across the scoped runs. The full JVM suite was not repeated after this small final polish.

Final QA APK SHA-256: `ea0c4ac10f8ab0834c5ccb84f1f3e2d4e3686d18feb086d7646420fdc83a2a25`. Test APK: `476322d5861ca2612e7cfd961e175c94853eabbef3e2dd7dcf9c35794cfc1c44`. The test artifact includes the test-only finder correction after the production commit above. These are isolated debug QA artifacts, not signed public release binaries.

The selected cases cover real fixture audio playback and persistence, contextual source-card interactions, matching Libby loan routes, profile periods and old-library identity. Catalog/account data is synthetic; these results do not establish live paid-provider downloads, actual loan renewal/return, a physical output route, an in-place real-library upgrade, iOS parity or a hosted release.

## Rendered review

Functional: the selected checks above establish the exercised transitions, not provider entitlement. Visual: five complete-screen captures below show normal-size text in actual library/details flows with synthetic data. Request adherence: the incumbent layout, audio files, stored identity references and unrelated source flows were retained.

Two concrete review findings were adopted: replace the terminal “under 1 min left” caption with Finished only at actual completion, and collapse duplicate matching-Libby-loan management actions into one. The final changed screens were rechecked. No wider redesign was introduced.

![Completed mini-player after dismissing finished details](verification-assets/2026-11-19-listener-fixes/mini-player-finished-black.png)

![One Libro.fm source card with alternate edition selected](verification-assets/2026-11-19-listener-fixes/libro-edition-light.png)

![Borrowed Libby card with one management action](verification-assets/2026-11-19-listener-fixes/libby-borrowed-light.png)

![Older flattened summary displayed as paragraphs](verification-assets/2026-11-19-listener-fixes/summary-paragraphs-black.png)

![One library item backed by retained Audible and ABB records](verification-assets/2026-11-19-listener-fixes/library-one-item-black.png)

The unchanged summary/library captures originate from the initial integrated artifact; the final player/source captures originate from the final recheck. The [capture manifest](verification-assets/2026-11-19-listener-fixes/manifest.json) identifies each source, artifact and state. A title's presence in both Continue listening and its shelf does not represent a second library record.

Behavior homes: [library and playback](library-care.md), [detail comparison and summaries](listener-redesign.md#book-details). Native follow-up: [IOS-20261118-LISTENER-IDENTITY](ios-parity-backlog.md#ios-20261118-listener-identity--listener-completion-comparison-and-saved-recordings).
