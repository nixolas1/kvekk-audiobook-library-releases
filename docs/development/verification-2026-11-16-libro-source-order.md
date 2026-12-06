# Libro.fm and source order — 2026-11-16

> The live catalog follow-up below supersedes the initial public-search limitation. The original fixture results remain scoped to their stated APK.

## Artifact and scope

Android source on `codex/libro-source-order`, based on `8081791`, with source-order commit `9c71608` and Libro.fm commits `e756fc1`, `ce6bbf6`, `b829802` and `d0e04fe`, plus registration, source artwork and fixtures in the commit containing this record. No iOS or shared-core source changed. Version remains `2026.11.15` / 93. No release, merge or website deployment was performed.

The tested isolated debug application is `app.mybooks.redesignqa`; the test package is `app.mybooks.redesignqa.test`. APK SHA-256 values:

- App: `eacf69d8174ab610d9963a7bae1df3e703be37b09e9ff8457a2375b7d029d4bc`
- Tests: `c3a4f30e5d659155636a4b2c0c62ed93578894077771d3799d6287798ee53dbb`

Both APKs and the prior installed QA app share certificate SHA-256 `54b177f07f8418ba0b4134f0e02aafb19d8732ba4a40ae53bee102def7d6fbf4`. The exact connected serial was `emulator-5554`, Android API 36, normal font scale 1.0. Matching `adb install -r` updated only the isolated QA packages. Neither `no.nixo.kvekk` nor the former real `app.mybooks` was installed on this QA emulator. No uninstall, data clear or emulator wipe occurred. The QA app remains installed with playback stopped.

[Provider research](../research/2026-11-16-libro-fm.md) owns protocol observations and live-provider limits. The [iOS backlog](ios-parity-backlog.md#ios-libro-source-order-20261116--librofm-and-preferred-source-order) records pending parity.

## Functional results

The final sequential Gradle invocation ran selected JVM tests, assembled the debug app and assembled the selected instrumentation APK. All 34 selected JVM cases passed: LibroSourceTest 6, LibroAccountTest 3, SourceOrderTest 5, BookDetailsTest 13 and BookDetailOfferFactsTest 7.

All seven selected device tests passed in 16.083 seconds:

- Actual Profile → Sources → Libro.fm management and its signed-out email/password form.
- Actual management with a labelled, constructed connected-account sync failure.
- Actual saved details with synthetic exact ownership, explicit availability check and one M4B action; purchase remains in the existing overflow pattern.
- Production catalog details with a labelled synthetic recording, official Buy action and no signed-out download action.
- Actual saved details for a foreign source with a 13-digit recording ID, including overflow: no Libro.fm actions and zero Libro.fm account queries.
- Actual source-order before/after/reset: visible row geometry changes, default restores, a fresh SourceOrderPreferences object reloads the saved preference, discovery switches stay unchanged and complete saved Book records remain equal.
- Synthetic M4B through the real Libro.fm repository, production delivery transport with an in-process HTTP interceptor, durable queue, publication and library attachment. A different ISBN is refused. Fresh ownership/delivery resolution occurs for the queued run. Published bytes match the generated AAC fixture; the target retains title, author, description, source identity and position. Existing audio refuses replacement. Local Media3 reports playing and advances by more than 200 ms.

The audio fixture is a generated five-second tone, not provider audio. Playback verifies local decoding/state/position, not speaker audibility or live Libro.fm delivery. The initial QA library was empty; the UI cases seed an explicitly synthetic finished record with tracks and progress and assert exact preservation. This is an existing-library fixture, not a real-account upgrade claim.

A separate manual restart walk was stopped when Argent's Android element tree stayed on the prior screen while its screenshot showed Source order. Scoped transport refresh did not repair that mismatch. No full process-restart persistence pass is claimed; the passing persistence assertion reloads a fresh preference object from storage.

## Visual review and request adherence

The coordinator inspected final complete normal-text light-theme screens: Sources detail, sign-in form, constructed management error, owned saved-book details, purchase catalog details, and source-order before/after/reset. The settled order image shows distinct source artwork and names without overlap. No dark-theme matrix was run.

One critique/correction pass removed the repeated provider heading and token-storage explanation from management, retaining the password consequence beside sign-in. A scoped 24 dp inset combines with the existing 16 dp parent gap before saved-book acquisition, matching the 40 dp detail spacing rule. Final rendered recheck accepted the simpler login hierarchy, aligned metadata and acquisition separation. Existing app composition, provider-specific facts and saved-detail overflow behavior remain intact. No additional restyle was applied.

Final images and JSON state manifests are under `/tmp/kvekk-libro/final-captures/`:

- `libro-source-context-light.png`
- `libro-management-context-light.png`
- `libro-management-error-context-light.png`
- `libro-owned-detail-context-light.png`
- `libro-purchase-detail-context-light.png`
- `source-order-before-light.png`, `source-order-after-light.png`, `source-order-reset-light.png`

## Reproduction and limits

Logs, selected source copies, QA init script, APK copies and artifact manifest are retained in `/tmp/kvekk-libro`. The final Gradle command used `/tmp/kvekk-libro/qa.init.gradle` to set isolated package IDs and select the two new instrumentation classes, DesignCapture and the Java document providers required by the existing test manifest. Run them with the explicit runner:

```sh
adb -s emulator-5554 shell am instrument -w -r \
  -e class app.mybooks.ui.LibroSourceOrderTest,app.mybooks.sources.libro.LibroOwnedDownloadTest \
  app.mybooks.redesignqa.test/androidx.test.runner.AndroidJUnitRunner
```

Full instrumentation source compilation is blocked by existing unrelated tests using removed Audiobookshelf `account.update` calls and a stale ListeningJourney callback signature. Those suites were not modified. Initial focused-run packaging omitted the manifest's Java provider classes; adding the required helpers resolved it. Another early capture run encountered UiAutomation contention from the device inspection service; stopping only this device's Argent transport before the final runner resolved it. These failed attempts are retained separately from the passing final log.

Public Libro.fm search and product requests returned HTTP 403 during research. Successful live search parsing, account login, owned-library sync, paid full-book download and provider-audio playback remain unverified. Browser search/purchase handoff is implemented, but no purchase control was invoked. No entitlement is inferred from public metadata, previews or a title match.

## Live catalog follow-up after manual testing

The listener reported that A Witch's Guide to Magical Innkeeping appeared on Libro.fm's website but not among Kvekk's source offers, while Downpour displayed Unknown author. The complete query was `a witch's guide to magical innkeeping`. The supplied exact Libro.fm recording is `9780593825969`.

Libro.fm correction `e8ed31a` replaces speculative website parsing with its observed anonymous app catalog API, with exact-ISBN detail enrichment. Downpour corrections `7c7ff39` and `b87210e` read source-authored contributor metadata from the storefront search endpoint, with a bounded unknown-author fallback. No title/author facts are borrowed from another provider. [Research and public fixture provenance](../research/2026-11-16-libro-fm.md) describe the working Libro.fm endpoints; website HTML still returns 403 in the research environment.

The frozen tree through `b87210e` passed 41 focused JVM cases: LibroSourceTest 8, LibroAccountTest 3, DownpourSourceTest 10, BookDetailsTest 13 and BookDetailOfferFactsTest 7. The isolated debug app assembled successfully in the same sequential invocation, in 16 seconds. The new APK SHA-256 is `b57e96ff4f9dada4cbd9364ae7214a83041ab0219d6c5b3f1e5384343a45dc31`. Package/version remain `app.mybooks.redesignqa`, `2026.11.15` / 93; its certificate matches the installed QA app's certificate recorded above. An explicit `adb -s emulator-5554 install -r` succeeded.

This QA installation may now contain listener-entered credentials. No fixture instrumentation, uninstall, data clear, credential inspection, purchase or audio download ran during this follow-up. The app opened in a fresh normal process with production provider wiring. Existing books, account storage and folder grants were retained through the matching in-place update. No count or credential values were extracted to assert a real-account migration.

The persisted discovery selection also excluded `librofm`, so All sources did not include Libro.fm. Only the Libro.fm discovery switch was enabled through the ordinary Sources screen; every previously selected source remained selected. No preference migration or blanket switch reset was introduced.

Actual network-backed app checks on the normal-text light API 36 emulator passed:

- Rerunning the exact query produced one correctly grouped title with Sangu Mandanna and the source labels Audible · Downpour · Libro.fm. The former Downpour Unknown author duplicate disappeared.
- The actual recording-details sheet retained the title, author, narrator and facts above separate provider offers. Downpour showed its own offer and source-reported narrator list. Libro.fm showed a 9 h 53 min / 222 MB offer, Samara MacLaren, July 15, 2025 and a Buy action, plus a separate regional edition with different duration/size.
- The first Libro.fm Buy action dispatched `https://libro.fm/audiobooks/9780593825969`, matching the supplied ISBN. The Android activity intent confirmed that public destination. Chrome's first-run setup intercepted browser rendering, so no completed product-page render, checkout or purchase is claimed. Back returned to the native details sheet.
- The account-aware Libro.fm card displayed its ordinary not-in-library result. The listener may have connected the account manually; this follow-up did not perform login, inspect the account shelf or verify an owned audio transfer.

The coordinator inspected and accepted the complete actual search and details captures. No further visual change was required. Evidence is under `/tmp/kvekk-libro/followup/`: `search-before.png`, `search-after.png`, `detail-top.png`, `detail-sources.png` and `detail-libro.png`, with `build.log` and the matching APK. The emulator remains running with audio enabled, Libro.fm discovery enabled and the real book's native source comparison visible. No release or merge occurred.

## Purchased recording refresh follow-up

After buying the exact recording in Chrome, the listener returned to a card that still said the recording was not in the Libro.fm library. Its ownership check had run only when the card first appeared. Commits `ca96f51` and `377a519` add a shared, account-scoped refresh controller: returning from the background and explicit Check library both invalidate the snapshot, and snapshots expire after two monotonic minutes. Current exact ownership automatically resolves supported M4B availability. The card then shows Download directly; refresh never queues audio. Requests for one refresh share the ownership snapshot, while cancellation and changed account sessions prevent old results from establishing current access.

The frozen tree through `377a519` passed 49 focused JVM cases and assembled the debug app in 11 seconds. The total includes eight new LibroAcquisitionRefreshTest cases covering purchase return, shared snapshot requests, failure retry, exact ISBN separation, account changes, cancellation, account shelf checks and snapshot expiry. The existing owned-detail instrumentation source was updated to remove its obsolete explicit availability-check tap, but no instrumentation ran on the listener's now-used QA installation.

APK SHA-256: `18fa91788a0574244d61c7c3fc2faadf72ba65d1e9e4cd1b11e227f7f5433c47`. Its package, version and certificate match the prior QA build. The explicit matching `adb -s emulator-5554 install -r` succeeded, retaining the listener's account and device data.

Actual production-app verification passed for A Witch's Guide to Magical Innkeeping, exact Libro.fm ISBN `9780593825969`:

- Reopening its real details showed In your Libro.fm library and the filled Download M4B from Libro.fm action for the 9 h 53 min / 222 MB recording, with no extra availability-check action. This establishes a live exact-account ownership and supported-delivery preflight result.
- Sending the app Home and foregrounding it again exercised the stop/resume route; it settled back to the enabled Download action. The brief loading transition was not separately captured, so the screenshots establish the settled result rather than its transient timing.
- The regional 9 h 54 min / 225 MB edition stayed not-in-library. Tapping its Check library settled back to that distinct result while the purchased recording remained downloadable.
- No Download button was pressed, no audiobook payload was fetched and no new purchase was made during this verification. A live full-book download and provider-audio playback remain unverified.

The coordinator accepted the complete normal-text light owned-card screenshot, including the primary action, recording facts and separate purchase link. Evidence is retained under `/tmp/kvekk-libro/purchase-refresh/`: `before.png`, `owned-ready.png`, `after-resume.png`, `other-edition-before-check.png`, `manual-check-other-edition.png` and `download-ready-final.png`, plus `build.log` and the matching APK. The emulator remains running with the purchased Download action ready for the listener. No source switch, account, book, folder grant or original audio was reset. No release or merge occurred.
