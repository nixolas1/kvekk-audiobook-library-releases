# Finished book support verification, 13 November 2026

Tested the integrated source tree committed as `315111b` on `codex/finished-book-sources`. Source-file hashes were checked against the tested artifact before commit. The isolated debug app remains installed as `app.mybooks.redesignqa`; the public app and its data were not replaced. No release or deployment was performed.

## Artifact and checks

- QA APK SHA-256: `02e511128effc1a537d3019262d336b2ccd908d5e5f217f630b6db3f4d65a4df`.
- Instrumentation APK SHA-256: `a0b9676c0c74029b23dff0988a2ecc6c30fee8e0cab6d58254bf120e52e91252`.
- Verified both QA package IDs and their signing certificate against the previously installed isolated QA app before an in-place update.
- `:app:testDebugUnitTest`: 1,297 tests, no failures or errors, two skipped.
- `:app:lintRelease`: passed, no errors, 281 warnings. No signed release was built.
- `:app:assembleDebug :app:assembleDebugAndroidTest`: passed with a task-local init script setting only the isolated QA package IDs.
- Android API 36, `emulator-5554`, normal text size 1.0. Nine selected instrumentation tests passed: four `BookSupportJourneyTest` cases, two `LibraryMigrationTest` cases, two existing `DiscoveryPersistenceTest` migration cases, and `LibraryHardeningTest.version3UpgradeKeepsLibraryAndAddsDurableProgressAndBookmarks`.

The tests cover the completed ABB acquisition predicate, truthful unknown legacy provenance, JSON restart persistence, portable backup clearing, URL encoding and destinations, and progress preservation across the Room 4→5 migration. Actual Library navigation confirms that Like opens the optional prompt for a finished ABB acquisition. An unfinished other-source book and a finished metadata-only match do not open it. Dismissing the prompt keeps the saved finished book.

## Rendered review

Inspected three complete 1080×2400 native dark-theme screens using invented, visibly labelled sample data: detail before Like, the support dialog, and detail with store/library actions after dismissal. The rating row aligns, links stay distinct from the saved status, and the prompt's links and Not now action fit without clipping. The dialog uses scrollable content so its dismissal remains reachable. No further layout correction was needed.

Functional verdict: passed for the local fixture paths and destination dispatch. Visual verdict: passed for those complete native screens at normal text size. Request adherence: existing cover, metadata, saved-book composition and optional rating behavior remain; outbound links state that results and availability can differ.

Logs, a source-file hash manifest, screenshot sidecars and original captures are retained locally under `/tmp/kvekk-finished-book-qa`. Capture names are `finished-abb-detail-before-like-dark.png`, `finished-abb-support-dialog-dark.png`, and `finished-detail-stores-libraries-dark.png` in its `captures` directory. The fixture does not prove live store stock, library borrowing, purchase, or redownload. Redownload fallback was reviewed in source, not exercised against a live provider.

## Kobo app observation

See the [Kobo and WorldCat research](../research/2026-11-13-kobo-worldcat.md) for the ordinary signed Kobo app check on the user's owned Automatic Noodle. No private app files, sessions or network traffic were inspected. Original download, share-link and paused-player screenshots are retained in `/tmp/kvekk-finished-book-qa/kobo`.

## Downpour follow-up

Tested the subsequent Downpour source tree committed as `971235f` in the same branch. QA app APK SHA-256: `adb2005adabd662295bc1a6c62da5700f553e936753dd2d7c43846d50159d9ac`. Both isolated QA packages were verified and updated in place, leaving the Kobo account and downloaded book intact.

Three focused `BookSupportLinksTest` JVM tests passed. All four updated `BookSupportJourneyTest` Android cases passed on the same API 36 emulator at normal text size. The first two runs exposed an ambiguous test selector because both the underlying detail sheet and the foreground support prompt are native dialogs; scoping the row to the dialog containing the support title corrected the test without a product change.

Actual Library navigation verifies Like → Downpour purchase & download options → From Downpour to Kvekk → Import downloaded audio → the existing Import audio sheet. Both Choose book folder and Choose individual files are available, with the existing scan action retained. Cancelling preserves the saved finished book. A focused URI-handler check verifies that Search Downpour opens the generated title/author search URL. A fixture without an import callback omits the Import downloaded audio button.

Inspected complete native dark-theme screens for the four-provider section, support prompt, Downpour handoff and existing import sheet. The handoff's text, search/import actions and Close fit without clipping. The chevron distinguishes the local handoff from external links. The existing cover, rating and saved-book composition remains intact. No layout correction was needed. Updated captures and artifact/source manifest are retained under `/tmp/kvekk-downpour-qa`.

No ordinary full-book Downpour audio was available without another purchase. No purchase was authorized or performed. This verifies the handoff to the existing importer, not a Downpour file download, completed audio import or playback. Store research and the publicly verified title search are recorded in the linked research document.

## Native Downpour and Kobo source follow-up

The later native-provider source tree was verified and committed as `8cb1591`. Final isolated QA APK SHA-256: `9319c2386c1304dcece00f358b441b1831d3c4591e7cd1cab899c48addb47b2a`. Instrumentation APK SHA-256: `9424d2c639066226dd4fd1f345d7af3db65aa0b07926dd276fdf8ac3ccb49bee`. Artifact/source hashes, logs and full-resolution captures are retained in `/tmp/kvekk-native-stores-qa`.

The integrated domain/persistence/catalog tree passed 1,313 JVM tests with no failures or errors and two skipped. The final native-action layout correction was subsequently compiled, passed release lint with no errors and 282 warnings, and passed eight selected Android checks in one clean run. These cover selected native acquisition placement/uniqueness, the non-Audible acquisition slot, ordinary-file resolution and expiry, published-asset attachment after repository restart, stale-request rejection, exact-edition browser dispatch, submitted Kobo query preservation, existing Audible action behavior, and live public Downpour search. Earlier Kobo metadata lookup and support/import regression checks also passed. The test fixtures do not establish a paid provider transfer or playback.

The checks found and corrected two product defects: mixed-case official Kobo country paths were rejected, and the common source card ignored native acquisition actions unless the source was Audible. The corrected native action appears above general store searches and is not duplicated in the comparison card. An Android UiAutomation ownership conflict with the UI inspection helper affected one capture run; stopping that helper before the clean instrumentation run resolved the harness conflict without clearing app data.

### Actual native navigation

- Enabled Downpour and Kobo discovery in the isolated QA app. Existing books, accounts, grants and the installed official Kobo app were preserved.
- Discover search for Automatic Noodle returns the observed Downpour `book-jsm3` edition. Its product-page enrichment was unavailable, so author, narrator, duration and price remain unknown rather than inferred from tags or publisher data.
- Opening that result shows Buy & download options immediately beneath its title. The native dialog exposes Buy this edition on Downpour, Open my Downpour library, the full-audiobook-link field, Choose download folder and local import. No entitlement checkbox is added.
- Choose download folder opens the actual Android document-tree picker. Cancelling returns to the same dialog without granting access or changing the folder.
- Buy this edition on Downpour launches Chrome for the exact product URL. Chrome stops at its first-run agreement. The agreement was left untouched. No rendered checkout, payment, purchase or account sign-in was verified on the emulator.
- Kobo's native Explore request reports Source unavailable. The same screen retains the submitted Automatic Noodle query and provides Search Kobo in browser plus exact-product-link lookup. The browser action launches Chrome directly from Explore; deterministic tests verify its encoded query. Chrome's first-run boundary prevents claiming live browser results on this emulator.

### Visual verdict and limits

Inspected complete 1080×2400 light-theme screens from actual app navigation for Downpour search, corrected details, the native acquisition dialog, the system folder picker and Kobo's Explore fallback. Dark native dialog fixtures supplement these captures. The selected-provider action precedes general searches; the native dialog's actions and dismissal fit without clipping at normal text size. Existing covers, centered detail composition and fixed save/interested actions remain. No further design changes were adopted after the targeted hierarchy correction.

The actual screenshots are in the `actual` directory: `downpour-search-light.png`, `downpour-detail-light.png`, `downpour-options-light.png`, `downpour-folder-picker.png`, `kobo-explore-fallback-light.png` and `browser-first-run.png`. These are real public catalog/error states, not sample book fixtures. The separate constructed catalog and protocol tests are labelled as such.

There is no owned Downpour title or authorized full-book file for a real download→save→play test. The eligible-file pipeline is verified with ordinary-file protocol and library-handoff fixtures only. Unknown delivery hosts, previews, archives and unsupported MIME types are rejected; browser download/local import remains the fallback. Kobo has no supported native account/audio-export capability in this batch. No paid-media session extraction, third-party-device impersonation, unrequested purchase, merge, release, deployment or private CI monitoring was performed.


## Downpour current-session access follow-up

Tested the subsequent source tree based on `da175ed`. Isolated QA APK SHA-256: `cc469867924404cebbbff3f0d58c8ac44c139cf61d1649797be0d9b089ec4391`; final test APK SHA-256: `4d336961638562fd278bf126bdebc5adc920ebf93269315cf5f6cba0ff02781e`. Source hashes and build/device logs are retained in `/tmp/kvekk-downpour-owned-qa`. Both isolated packages were updated in place, preserving the release app, Kobo account, books and folder grants.

The integrated source passed 1,322 JVM tests with no failures or errors and two skipped. The final selected Android run passed all 12 cases in one clean run, including the synthetic queue/playback fixture, inline access states, native source composition, Kobo query fallback and support-prompt regressions. Release lint completed with no errors and 287 warnings. Access tests cover the real public signed-out page structure, exact edition and audio-format matching, foreign origins/editions, conflicting ISBNs, history versus actionable export, disabled/sample controls, app-only editions, session replacement, sign-out revocation, coalescing, expiry and clock rollback. Positive signed-in library/export and primary player examples are explicitly constructed fixtures; no real paid library DOM was available.

A generated ten-second sine-wave fixture exercises the normal core HTTP queue, failed response, fresh-access requirement before retry, publication, byte identity, committed provenance, attachment to the same book and actual local Media3 position advancement followed by pause. The HTTP response and export authority are synthetic; this verifies Kvekk's queue/publication/playback integration, not a paid Downpour transfer. Initial fixed-delay playback sampling raced asynchronous controller/seek updates; the final harness observes bounded actual advancement instead. No provider media is included in the test asset.

### Live rendered observations

The real Discover result for Automatic Noodle opens a complete native sheet with Open edition on Downpour above Stores & libraries. Its automatic check reports Sign in to check your Downpour library without a Download action. Sign in / check opens the canonical official `/pages/my-library` in the app WebView: My Library and You must be signed in to access your library are visibly rendered, rather than a rate-limit page. No sign-in was attempted.

Check this edition loads the real Automatic Noodle product with Annalee Newitz, Em Grosland, an Audiobook selector, 4h 14m, the observed $14.40 sale/$17.99 regular prices, and Add to cart / Buy it now. These are observed page facts for this session, not guaranteed regional pricing. No cart or purchase action was used. Returning from a product with no ownership proof correctly shows ownership not verified and no Download. The external Chrome first-run agreement remains untouched.

Full-screen 1080×2400 originals at normal text size:

- `/tmp/kvekk-downpour-owned-qa/actual/downpour-signed-out-card.png`
- `/tmp/kvekk-downpour-owned-qa/actual/downpour-library-signed-out.png`
- `/tmp/kvekk-downpour-owned-qa/actual/downpour-product-audiobook.png`
- `/tmp/kvekk-downpour-owned-qa/actual/downpour-product-purchase-controls.png`

Functional verdict: automatic signed-out detection and explicit exact-edition navigation worked live; constructed access fixtures verify conditional Download and revocation. Visual verdict: the complete native sheet and library/product WebViews were inspected, with no clipping or overlapping actions at normal text size. Request adherence: current player/library access remains distinct from full-file availability; no pasted URL creates ownership, no absence creates an unowned claim, and no purchase was authorized or made.

Critique: the exact edition action has clear priority and the access row remains above general store searches. A future refinement could stack the state text above Sign in / check at larger font sizes to avoid squeezing long translations; this batch verifies normal font size only. The general Downpour search/handoff row remains for comparisons, although it partly repeats the exact provider destination. No layout change was adopted because the observed controls fit and serve different destinations. Existing metadata remains unknown when native enrichment is unavailable.

No user-owned Downpour title was available. Real signed-in ownership, app-exclusive and downloadable-library branches, live signed-file delivery and paid playback remain unverified. Their fixture coverage must not be read as retailer compatibility proof. No release, deployment or iOS implementation was performed.


## Persistent enjoyed-book insight redesign

This subsequent source tree is based on `fe01104`. Isolated QA APK SHA-256: `9a4c6c9b0bddf320206825c84c957792b98c90619435c0d9c523e3dddc212187`; final instrumentation APK SHA-256: `27f0a3cc3cb7343344ae2fb00db775fe0795867a47cea0b99bcd555712c6593e`. The integrated build passed 1,330 JVM tests with no failures or errors and two skipped. Release lint completed with no errors and 302 warnings. The eight added purchase-resolver cases include the provenance-labelled real public Goodreads merchant fragment, exact native recording filters, dynamic audiobook-edition fixtures, ambiguous work rejection and cached-link recovery. Public retailer links do not establish live inventory or redirect success.

The persistent insight replaces the earlier modal and general store/library list described in the historical sections above. The current behavior is documented in the README and research; those earlier sections remain evidence of their stated artifacts.


The initial integrated Android run passed all 14 selected cases. A final test-only extension passed its focused rerun, checking native Kobo row navigation and removal after unlike or unfinish. Initial assertions selected duplicate controls in the underlying modal sheet; scoping to the foreground dialog containing Close fixed the harness without a production change. The production artifact was unchanged, so the already-passed full batch was not repeated again. Actual saved-detail fixtures verify newly assigned and previously saved Likes, persistent reopening, placement below Listen again, and absence for unfinished books, other acquisition sources and metadata-only matches. Retailer error/retry, four-row expansion/collapse and returned-URL dispatch pass. The existing Downpour access/transfer, native source-card and Kobo query fallback cases also pass on this artifact. The generated-tone HTTP retry/attachment/playback test remains synthetic as described above.

Complete 1080×2400 native screenshots at normal text size are retained in `/tmp/kvekk-enjoyed-insight-qa/captures/enjoyed-new-like-dark.png`, `enjoyed-existing-like-dark.png` and `enjoyed-library-area-dark.png`, plus the native-options dialog in `enjoyed-kobo-options-dark.png`. Sidecars label the saved book, audio and returned offers as sample data. The first two show the actual saved detail, finished/rating row, Listen again and heart insight. The lower-area capture shows the Libby source card followed by external WorldCat lookup, separately from purchase rows.

Visual critique: the insight preserves the existing centered metadata and main playback action, uses a heart interrupted border, and keeps shop names aligned while distinguishing native chevrons from external arrows. The four initial rows fit without clipping. Known audiobook rows and unknown merchant formats have different icons and explanatory labels. No layout correction was indicated by these complete normal-font screens. Long translations and larger accessibility font sizes were not visually verified. Functional verdict: the checked eligibility and retailer recovery paths pass. Visual verdict: the complete dark saved-detail and separate library-source area were inspected. Request adherence: the automatic modal and general shop-search list are removed; existing Likes qualify; library lookup remains outside the optional purchase insight.


## Insight spacing and heading follow-up

The spacing/copy-only tree based on `1c7fe89` was rebuilt and the existing saved-Like journey passed on the same isolated emulator. QA APK SHA-256: `e610a64a34b85cd281d30036888a246cb683df15a8b9ae37af534d91e134bf63`; test APK SHA-256: `4645fc7a6054d074618741b5c3ff251054864057c671a6ea377b999db0655aca`. No broader test suite was repeated for this display-only adjustment.

Measured native semantics bounds place Listen again's bottom at 1475 px and the heart badge's top at 1538 px. The actual emulator density is 420 dpi, or 2.625 px/dp: the 63 px boundary is exactly 24 dp. Separate PNG glyph measurement finds 80 empty pixels between the filled button and the first heart pixels, versus 38 previously; the 42 px increase is 16 dp. The extra visible gap includes the badge's icon inset and glyph geometry and must not be reported as the layout boundary.

The complete updated screen `/tmp/kvekk-insight-spacing-qa/captures/enjoyed-existing-like-dark.png` shows the small muted Enjoyed this book? pretitle above the larger Buy a copy to support the author heading, with all four initial shop rows intact. It was visually inspected at normal text size without clipping. The existing journey also rechecked persistence, native Kobo options, unlike/unfinish removal and the separate WorldCat area. The sample book, generated audio and retailer offers remain explicitly labelled fixtures. Measurement JSON, pixel-comparison script and build/device logs are retained in `/tmp/kvekk-insight-spacing-qa`.

Functional verdict: the scoped journey and exact 24 dp assertion pass. Visual verdict: the complete updated native screen satisfies the approved spacing and text hierarchy. Request adherence: both playback entry paths use one shared boundary token, hidden insights add no spacer, and the established book-detail composition remains. App installation and user data were preserved; no release, merge or deployment occurred.
