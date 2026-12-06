# Listener follow-ups verification, 2026-11-18

## Source and status

Android implementation is commits `c304370` through `252451d`, based on `5800588`. Recover the batch with `git diff 5800588 252451d -- app/src/main app/src/test app/src/androidTest shared-core`. This record covers Libby offline status, automatic AudiobookBay matching for Chrysalis, series overview placement and follow control, Library **Go to series**, and **Mark as not finished**. Native iOS follow-up is tracked in [the parity backlog](ios-parity-backlog.md#ios-listener-followups-20261118--offline-status-source-matching-and-series-actions).

Latest code is `252451d`. Its shared-core JVM suite passed 46 tests. Its app JVM suite passed 1,501 tests with zero failures or errors and two skips. Four real rendered screenshots from verification commit `7ca2e61` were shown to the user and are embedded below. The targeted Library action test passed on `4af6de2`, with before/after evidence in `0239ac02`. No deployment or native iOS verification is claimed.

## Build and JVM results

Earlier source `2871c73` passed 44 shared-core JVM tests and 1,501 app JVM tests, with zero failures and two app skips. Latest source `252451d` passed 46 shared-core tests with zero failures or skips and 1,501 app tests with zero failures or errors and two skips. Commands:

```sh
source /workspace/.setup-myaudiobooks/env.sh
./gradlew --no-daemon --max-workers=3 :shared-core:jvmTest
./gradlew --no-daemon --max-workers=3 :app:testDebugUnitTest
```

Final logs: `/tmp/listening-device/final-identity-shared.log` (23 seconds) and `/tmp/listening-device/final-identity-app.log` (1 minute 40 seconds). Native iOS targets are disabled on this Linux host. The affected native iOS consumer gate remains unverified. Isolated APK builds use `/tmp/listening-device/qa.init.gradle` with `:app:assembleDebug :app:assembleDebugAndroidTest`.

## Focused checks

Run the focused JVM gate from the repository root:

```sh
./gradlew :app:testDebugUnitTest \
	--tests app.mybooks.sources.DetailOfferMatchingTest \
	--tests app.mybooks.sources.CombinedCatalogTest \
	--tests app.mybooks.ui.SeriesOverviewTest \
	--tests app.mybooks.ui.LibraryProjectionTest \
	--tests app.mybooks.data.SeriesReadSelectionTest \
	--tests app.mybooks.ui.LibbyDownloadRecoveryTest \
	--tests app.mybooks.ui.LibbyLoanAcquisitionTest
```

Shared matching logic also requires `./gradlew :shared-core:jvmTest`. On a Mac with the native toolchain, run `./gradlew :shared-core:iosSimulatorArm64Test` and the affected native iOS checks before claiming both consumers verified. If unavailable, record that missing gate.

The designated build/device owner records the final source identity, exact build command, app and test APK hashes, package, signing identity, device, and exit results. Run instrumentation only with an isolated QA package or disposable device. Preserve the existing installation, accounts, folder grants, and audio. The targeted instrumentation selectors are listed below. They cover fixtures and callbacks, not live-provider delivery or actual playback.

```text
app.mybooks.ChrysalisOfferJourneyTest#audibleDetailsAutomaticallyOfferOnlyMatchingChrysalisRecording
app.mybooks.ui.LibbyManagementScreenTest#persistedDownloadedLoanOffersPlayInProfile
app.mybooks.ui.LibbyManagementScreenTest#inProgressLoanRoutesToDownloadsFromTitleContext
app.mybooks.SeriesReadJourneyTest#seriesBooksPrecedeCoverageAndFollowRemainsReversible
app.mybooks.ui.BookActionsRefinementTest#libraryBookMenuOpensSeriesAndClearsFinishedWithoutLosingProgress
app.mybooks.data.ReadStatusMembershipTest#clearingFinishedPreservesSavedPlaybackAcrossRepositoryReads
```

After installing verified isolated app/test APKs on the designated device, run each selector with:

```sh
adb -s "$QA_SERIAL" shell am instrument -w -r \
	-e class "$TEST_SELECTOR" \
	app.mybooks.redesignqa.test/androidx.test.runner.AndroidJUnitRunner
```

Set `QA_SERIAL` to the verified device serial and `TEST_SELECTOR` to one selector above. Confirm the installed test runner with `adb -s "$QA_SERIAL" shell pm list instrumentation` before this command. Repository-read persistence checks do not establish process-restart persistence.

## Live catalog baseline and captured replay

The [ABB breadth assessment](verification-assets/2026-11-18-listener-followups/abb-litrpg.md) owns per-title findings and rerunnable probes. Fresh hosted evidence `cb2a520` reached both providers: all 31 requests returned HTTP 200. Of 24 planned books across 12 series, 18 Audible seeds across nine series were uniquely selected. Six were skipped by seed alias selection, not shown absent from Audible.

Manual review of 130 headings from 18 ABB pages found baseline counts of nine true positives, one false positive, two false negatives, 112 true negatives, and six unresolved adaptations or episodic listings. Replaying those captured pairs against the corrected matcher accepted all 11 viable individual listings and rejected all 113 inappropriate listings. Six remain unresolved. The replay fixed both He Who Fights with Monsters misses and the unsafe Primal Hunter volume-2 bare-series match. This is saved-metadata evidence, not fresh retrieval or a catalog-wide success rate. No accounts or audio were involved.

The independently constructed stress sample passed 24 positive and 72 negative pairs. Reproduce it with:

```sh
python3 docs/development/verification-assets/2026-11-18-listener-followups/run-abb-litrpg-probe.py
python3 docs/development/verification-assets/2026-11-18-listener-followups/recheck-abb-captured.py
```

Permanent per-row evidence: [manual baseline](verification-assets/2026-11-18-listener-followups/abb-live-baseline-manual-review.json) and [corrected captured replay](verification-assets/2026-11-18-listener-followups/abb-live-captured-recheck.json). Fresh corrected hosted run `bf13704` selected all 24 books across 12 series. All 44 requests returned HTTP 200. Its 31 ABB pages comprised 24 primary queries and seven bounded alternates, producing 219 merged rows. Correct offers were found for 18 of 24 books. All 19 accepted rows were safe. Viable rows existed for 21 books, leaving three complete matching misses: New Era Online books 1 and 2 (Life Reset), and Unbound book 1. Six viable rows were rejected in total, including duplicate offers for The Divine Dungeon books 1 and 2. There were 187 correct rejections and seven unresolved rows. Dungeon Crawler Carl book 1, The Primal Hunter book 1, and Unbound book 2 had no viable row on the bounded captured pages. This does not establish catalog absence. See the [final per-row manual review](verification-assets/2026-11-18-listener-followups/abb-live-final-manual-review.json).

Final `252451d` replay of those same 219 captured pairs increased book coverage from 18/24 to 21/24, with zero changed query strings. It adds Life Reset books 1 and 2 and two Dissonance book-1 forms. Dungeon Crawler Carl book 1, The Primal Hunter book 1, and Unbound book 2 still have no suitable individual offer on the bounded captured pages. This is offline replay, not fresh retrieval. The [per-title summary](verification-assets/2026-11-18-listener-followups/abb-final-252451d-replay-summary.json) and [full decisions](verification-assets/2026-11-18-listener-followups/abb-final-252451d-replay-decisions.json) preserve the comparison.

## Manual acceptance

Use normal text size. Capture each complete affected screen and record the tested artifact.

1. Open a downloaded Libby loan from Sources and from a title context. Confirm **Play** replaces **Download for offline**, even after its completed queue row is dismissed. Restart and confirm that durable audio still produces the same state. Confirm that an active or recoverable job offers **View download** rather than a duplicate download. A matching title on another card or library must not claim this audio. A missing or removed audio file must not claim offline availability. Exercise Play against actual local audio separately from callback assertions.
2. Open Audible **Chrysalis: The Antventure Begins: A LitRPG Adventure**, by **RinoZ**, series book **1**. Without a manual search, confirm that source discovery queries AudiobookBay and offers **Chrysalis Book 1 - The Antventure Begins**. Inspect query diagnostics when available. Reject later volumes, bundles, conflicting authors, and unrelated Chrysalis titles. Confirm that each offer retains its own narrator, size, format, and source identity. Separate deterministic fixture success from a live ABB result.
3. Open the populated series overview. Confirm that ordered books appear higher without a large summary pushing them below the initial viewport. Check the follow icon's accessible action and selected state. Follow, close, reopen, restart, and confirm persistence. Unfollow and repeat. Check that a long series title and loading or empty state leave controls usable.
4. Open a series member's Library context menu and select **Go to series**. Confirm the correct series, author scope, and ordered members. Return to the same Library state. For a book without usable series metadata, confirm that the action is absent. Check a saved imported book as well as a catalog-backed book.
5. For a finished Library book with audio, progress, bookmarks, and a rating, select **Mark as not finished**. Confirm that Finished clears and **Mark as finished** becomes available. Restart and confirm that the change persists while the same Library entry, audio, saved position, bookmarks, and rating remain. Check that navigation does not trigger playback or duplicate the book. Preserve the existing catalog **Mark as unread** language where that separate action remains appropriate.

## Rendered screenshot gallery

These actual Android captures come from verification commit `7ca2e61`. The coordinator showed all four to the user. They are complete-screen fixture captures, not live account or audio-playback evidence.

### Downloaded Libby loan

Persisted loan audio offers Play instead of another offline download. The exact Libby rerun passed all 12 cases, including both added loan-action cases.

![Downloaded Libby loan offers Play](verification-assets/2026-11-18-listener-followups/libby-management-downloaded-play-light.png)

### Automatic Chrysalis ABB match

The real rendered detail fixture displays the matching ABB recording without a manual search.

![Chrysalis details with automatic ABB offer](verification-assets/2026-11-18-listener-followups/chrysalis-abb-automatic-match-light.png)

### Series overview and follow icon

The followed header and ordered books appear before the lower explanatory content.

![Series overview with followed icon and books higher](verification-assets/2026-11-18-listener-followups/series-overview-followed-header-light.png)

### Library book menu

The Library menu exposes Go to series. The earlier broad journey reached that destination before an unrelated Audiobookshelf timeout.

![Library book menu with Go to series](verification-assets/2026-11-18-listener-followups/book-actions-on-device-options.png)

### Finished book before and after

`BookActionsRefinementTest#libraryBookMenuOpensSeriesAndClearsFinishedWithoutLosingProgress` passed (`OK (1 test)`) on source `4af6de2`. Evidence commit `0239ac02` contains the actual before/after captures. The QA app SHA-256 is `36449a0271f0af562586762019883475bfb0211ef424e21d1e78a9465f621f0b`. This APK covers the Library UI implementation; later `252451d` matching changes have separate JVM and captured-metadata checks. The journey opens the correct series, returns to Library, clears Finished, and checks retained progress and audio.

![Finished Library book actions before clearing Finished](verification-assets/2026-11-18-listener-followups/library-finished-book-actions.png)

![Unfinished Library book with progress preserved](verification-assets/2026-11-18-listener-followups/library-book-unfinished-progress-kept.png)
 The user requires real screenshot previews before deployment. No substituted or ANR-obscured image is accepted.

## Device result boundaries

Hosted `d8abfe3` passed two series cases, two repository cases, the Chrysalis offer journey, and Library Go to series. Its broader Library journey then timed out on an unrelated Audiobookshelf connection assertion, leaving downstream unfinished-action evidence incomplete. Earlier logs are retained in `eafab32`. A subsequent exact Libby rerun passed all 12 cases.

The local API 28 emulator had Android SystemUI crashes. Its ANR-obscured image is excluded. The targeted final Library action passed independently. The final `252451d` captured matcher comparison and both JVM suites passed. Deployment preflight also reports missing default signing configuration, invalid GitHub authentication, missing Bun, and absent Vercel authentication. These are environment blockers, not a completed publication. No version or release tag was allocated. After restoring established private signing/configuration and valid GitHub/Vercel credentials, resume the authorized release with `python3 scripts/deploy.py --execute`.

## Review and limits

- Functional: earlier corrected shared-core and app JVM gates passed. Final shared-core matching suite passed 46 tests; final app JVM suite passed 1,501 tests with two skips. All requested new UI paths passed their focused checks. The unrelated broad Audiobookshelf timeout remains separate. Focused navigation and persistence fixtures passed within the boundaries above. Full process-restart persistence and provider audio playback remain unverified.
- Visual: four actual complete-screen captures were inspected and shown to the user. Targeted Library before/after is included from its passing focused journey.
- Request adherence: all five requested paths are implemented and have focused functional or rendered evidence above. Full process-restart and real provider playback acceptance remain outside the fixture claims.

Android checks do not establish native iOS parity. Live Libby preparation, completed offline audio, playback, and live AudiobookBay availability require their own evidence.
