# Listener discovery and settings verification, 11 November 2026

## Artifact and scope

Tested Android app/test source at `d567848` on `codex/listener-discovery-settings`. The production version remains 2026.11.10.1, code 86. This branch was not released or merged.

Used Android 16 emulator `emulator-5554`, AVD `Kvekk_Listening_Releases_20261109_qa`, with normal text at font scale 1.0. The isolated task packages are `app.mybooks.dialqa` and `app.mybooks.dialqa.test`. Package IDs and matching debug signer were checked before installation. Existing `app.mybooks.redesignqa`, its test package, real Kvekk installations, accounts and libraries were preserved. No physical phone was used. The task QA app remains installed for manual inspection; fixture books/activity were cleaned up and playback stopped.

Artifacts and review gallery are saved outside Git at `~/Documents/Codex/2026-11-11/outputs/listener-discovery-settings/`. `artifacts.json` records source identity, APK SHA-256 values and signing identity. `manifest.json` records every PNG's state, scope, sample-data label and hash. `index.html` opens the full-resolution gallery. All illustrated catalogs/activity are synthetic fixtures, not live-account or measured-playback evidence.

- App APK SHA-256: `46c8232bb17c682ae2714111966ba1321d46291542f45dfe8571af5be0d5aee5`.
- Test APK SHA-256: `1404d289a834f5050e72a7a974995e27adca23b7a838d0e4c5c65fe9650d0a06`.

## Checks

- Isolated `assembleDebug` and `assembleDebugAndroidTest` passed.
- Full JVM suite: passed 1292 tests, 2 skipped, no failures or errors.
- `lintDebug` passed with 280 warnings and no errors. This records the current warning count, not a claim that every warning was introduced or resolved here.
- Native instrumentation passed all 14 selected tests in 38.886 seconds. The retained `instrumentation.log` lists exact methods. This includes `GoodreadsSourceActionTest`, `ListenerSettingsJourneyTest`, `DiscoveryRecommendationsJourneyTest`, `ListeningActivityUiTest`, focused `PlayerPreferencesLayoutTest`, unowned Audible `BookDetailsRefinementTest`, and the Fresh start `PickBooksJourneyTest` method.
- `git diff --check` passed.

The first JVM run exposed an ownership test that changed an author but retained the authoritative recording ID. Its corrected fixture uses a different ID. Disjoint-lane classification also made the previous scale fixture entirely Close, since it followed every candidate author. The revised scale fixture adds unfamiliar writers with connected themes and separate rating evidence; all distance cases retain the existing 1,500 ms budget. These were fixture corrections rather than relaxed acceptance limits.

The first device run exposed a fixture waiting for an offscreen lazy row before scrolling. The corrected actual Sources journey scrolls to Goodreads first. The visual review also caught injected chart days before the fixture's tracking-start date. The fixture now seeds a consistent tracking boundary, and the corrected capture was rechecked. No product geometry change was needed.

## Functional verdict

Goodreads opens public shelf import directly, including when stale unsigned account state exists. The actual import form requires a profile URL/user ID and enables Load shelf after input; it does not collect a password. Live RSS availability and real Goodreads account access were not tested. The source remains public metadata/shelf import, not authenticated synchronization.

Recommendation Archive writes no rating. Recommendation thumbs-down writes `not-for-me` without finishing a book. Cover long press opens separate actions. Read confirmation remains visible before three seconds and dismisses afterward. Private rating changes leave persistent books/feedback unchanged, survive recommendations/back within the session, and disappear when the session ends. A second Fresh start is independent. Populated private recommendations expose no read action; explicit Add persists a book and removes that card immediately.

Ownership and lane JVM checks cover unread/newly saved works, provider-owned offers, Roman/repeated volume titles, distinct volumes and authors, pairwise-disjoint distances, follows without library seeds, and retained-pick reclassification. These are synthetic catalog checks, not a live verification of every offer for the user's Player Reached the Top book.

Actual paused player navigation reached Display, Time display, Skip buttons and the rewind choice dialog. Independent forward/rewind values persist and every existing choice remains reachable. The sample WAV establishes navigation and paused presentation, not listening/output fidelity. Existing activity/history navigation remains available.

## Visual verdict

Inspected complete native Profile empty/populated states, activity history, Languages, actual Sources/public import, paused player settings/time/skip dialogs, and full-destination recommendation/rating fixtures. Representative files in `design-captures/`:

- `profile-empty-context-dark.png`, `profile-populated-context-dark.png`, `profile-history-context-dark.png`, `languages-context-dark.png`.
- `goodreads-sources-context-dark.png`, `goodreads-import-context-dark.png`.
- `player-settings-context-dark.png`, `player-skip-choices-context-dark.png`, `player-time-display-context-dark.png`.
- `fresh-start-rating-context-dark.png`, `private-recommendations-context-dark.png`, `recommendations-action-menu-dark.png`, `discovery-long-press-actions-dark.png`.

Profile/settings received a fresh-eye review and one correction/recheck of fixture date consistency. Grouping, metadata spacing, native dialog bounds and normal-text actions were accepted without product changes. Recommendations retain distinct archive/thumbs-down labels and an explicit persistent Add action in private mode. The populated private capture replaced an empty-state capture so the absent read action is checked with real fixture picks present.

One optional improvement was deferred: expose daily chart duration on bar selection as well as in its accessibility description. It adds an interaction beyond this batch. No clipping, overlapping controls or inaccessible required actions remained in inspected states.

## Request adherence

The batch covers the Audible external-open glyph, transient read notice, separate recommendation dismissal/preferences, Goodreads import route, compact Languages subtitle, Profile stats/chart, owned-work exclusion, distinct discovery distances/long press, isolated Fresh start sessions and grouped player settings. Existing palette, native navigation, rating provenance, library progress/audio and independent seek values remain intact. Native iOS parity is recorded as pending in the [parity backlog](ios-parity-backlog.md#ios-listener-discovery-settings-20261111--discovery-and-listening-controls). No iOS/shared-core changes, live provider/account checks, physical output checks, release or production deployment were performed.

## Final Profile refinement and recheck

After rebasing onto merged ABB fix PR #13, app source `bed7dfb` simplifies the Profile activity header to the listened duration followed immediately by the period dropdown. History's leading icon and About activity's trailing icon align with the section edges. The finished count, chart and local-history behavior remain.

The isolated app and test APK build passed, followed by all 14 selected instrumentation tests in 35.98 seconds. Fresh complete empty/populated Profile captures at normal text size were inspected by the release worker and a separate reviewer; the adjacent summary fits and no clipping or overlap was observed. The six-line follow-up fixture captures the actual period menu and selects This month, then restores This week before exercising History and Languages. Its separate recheck and final release identity are recorded in the public release evidence. The earlier hashes above describe the pre-refinement artifact, while the external `artifacts.json` records the final QA source/artifact identity.

Functional: existing focused journeys pass. Visual: complete empty/populated Profile states accepted; History/About edges and adjacent duration/period rechecked. Request adherence: the redundant Listening heading is removed, with established palette, stats and navigation preserved. No physical phone, output, or live-account claims are made.
