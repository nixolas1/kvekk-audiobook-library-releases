# Native store acquisition verification, 13 November 2026

## Scope and artifact

The Android batch adds provider-scoped **Find books** to enabled Kobo and Downpour Sources, uses bundled official source marks, and offers provider acquisition from saved-book details. Kobo owned recordings use the durable Downloads queue and attach audio automatically. Downpour preserves the intended saved book through its verified provider-file handoff.

The verified implementation is `13544cf`, including follow-up guards for already-playable targets, idempotent completion replay and the Claude Opus screenshot review corrections. The final targeted rebuild corrected Downpour management’s duplicate Scaffold inset; its actual management screenshot was recaptured after that change. The isolated app and test packages are `app.mybooks.redesignqa` and `app.mybooks.redesignqa.test`. Verification used `emulator-5556`, AVD `Pixel_6_API_34_B`, at normal text size. Installation used matching debug certificates and `adb install -r`; no personal app, account or original audio was cleared.

Build logs, APK identities and screenshots are in `/tmp/kvekk-native-acquisition-20261113`. The [review gallery](../../output/kobo-downpour-review/index.html) distinguishes actual navigation and real-account results from constructed fixtures.

## Real Kobo journey

Both providers' **Find books** rows opened their own search sheet. Kobo search for *Automatic Noodle* returned the account-owned recording and opened normal detail. The original imported book already had audio, so it was preserved. A separate opt-in fixture created the clearly labeled **Automatic Noodle · download check** target with the exact owned recording ID and no audio. This is an extra QA book, not a second purchase or a claim about an unrelated public edition.

From that target's actual Library detail, **Download from Kobo** opened the Android destination picker. A new `Audiobooks/Kobo-Queued-20261113` folder was selected. The ordinary Downloads screen showed the transfer, continued while navigation moved to Sources, and reached **Ready to play · 116 MB on device**. The saved target then played locally. Android MediaSession reported `PLAYING` with the position at 8.6 seconds; the player was paused afterward. The original imported recording and its files remained intact.

The earlier standalone backup check measured the same recording's 25 MP3 chapters at 121,500,712 bytes and 4h 13m 5s. That backup required single-book folder import. The new detail-download route attaches its result automatically and does not use that manual import step.

## Downpour boundaries

Live Downpour Sources search returned *Automatic Noodle* and opened normal detail. The QA browser session was signed out, so the screen showed **Sign in / check** and no Download action. No live Downpour purchase or provider delivery was claimed.

`DownpourOwnedDownloadTest` uses generated sine-wave audio and constructed matching provider export evidence. It drives the real queue, publication and local Media3 playback after a failed transfer and fresh verification. The updated target begins as a saved book from another source; the test verifies its ID, description and listening progress remain while Downpour acquisition provenance and audio attach. It cleans up only its own fixture record and files.

## Checks

- Focused Kotlin/JVM provider tests: 58 passed, covering Kobo account/discovery/manifest/transport and Downpour catalog/access/file/target rules.
- Final selected device cases: 22 passed across the main run and one corrected fixture rerun. These include 14 gallery scenarios, the Downpour generated-audio pipeline, both-provider already-playable catalog behavior, idempotent completion replay, Kobo account/backup UI and browser fallback. The offered-file fixture originally used a URL path containing `sample`, which the real sample-audio guard rejected. Replacing that synthetic path with a full-fixture name fixed the fixture; no product guard was weakened.
- Two Downpour native acquisition context cases also passed in the earlier focused device run. Opt-in live fixture setup and no-audio gallery-target cleanup passed separately.
- Actual rendered checks include Sources Rows, Cards and Groups, expanded source controls, both search results, Kobo management and optional backup controls, Library download availability, normal Downloads progress/ready, and the local player.

The final gallery includes Sources Rows/Cards/Groups, actual Downpour management, both current source-search result sheets, Kobo connected setup and final disconnect footer, optional export/manual inputs, the current Library Download icon and spacing, ready/playable actual states, and constructed active/failed/ready queue rows. The earlier real downloading screenshot is labeled as pre-polish functional evidence; its provider-label design is superseded by the current queue fixture.

The temporary **Automatic Noodle · available check** record existed only to capture the final no-audio download action. Its record was removed after capture because it had no audio. The completed **download check** record, original imported book, authorizations and files remain available on the emulator.

**Functional:** the real Kobo queue and playback journey passed; Downpour queue/attachment/playback passed with generated audio and constructed provider evidence.

**Visual:** actual complete Sources, search, Library, Downloads, setup and player screens were inspected at normal text size. Claude Opus reviewed the supplied native images; the final correction captures verify the adopted action icons, spacing, provider labels, named retry copy and Kobo disconnect placement. Downpour management was rebuilt and recaptured after its duplicate inset was removed.

**Request adherence:** provider search and acquisition remain within the normal listener journey, official provider marks appear in Sources and saved-book contexts, and existing books, progress, accounts and original files remain. The installed QA app is available for manual review.

The fixture gallery includes signed-out, pending, empty, unavailable and provider eligibility states. A fixture activation code is inactive sample data. No live activation code, account identifier, access token or signed delivery URL is included in screenshots or this report.

## Limits

This emulator check establishes local queue and playback behavior for the selected Kobo recording. It does not establish all Kobo formats or physical output routing. The Downpour acquisition pipeline is deterministic fixture evidence; live account ownership and media delivery were not verified in this batch. No iOS or shared-core code changed, and no public Android or website deployment was requested.
