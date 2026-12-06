> Libby multi-card & Hoopla Digital addition (2026-12-01): JVM suites (`1,622` total tests across `230` suites, `0` failures, `2` pre-existing skipped), JS recovery lifecycle checks (`6/6`), isolated `LibbyLibrarySheetTest` (`1/1`) and `LibbyManagementScreenTest` (`13/13`) fixtures, plus live emulator checks for Sources, Hoopla Management, Libby Management, Manage libraries sheet, and anonymous Explore `"Dune"` search are recorded in [verification-2026-12-01-libby-multicard-hoopla.md](verification-2026-12-01-libby-multicard-hoopla.md) and [Hoopla research](../research/2026-12-01-hoopla.md). Live multi-card Libby pairing/downloads and live Hoopla sign-in, borrow/renew/return, Castlabs DRMtoday licensing, and protected DASH playback remain unverified without real credentials.

> Libro.fm addition (2026-11-16): native implementation, focused checks and the subsequent live anonymous catalog correction are recorded in the [Libro.fm/source-order verification](verification-2026-11-16-libro-source-order.md). [Provider research](../research/2026-11-16-libro-fm.md) distinguishes the working anonymous catalog API, blocked website requests and unofficial account-protocol observations. The follow-up also verifies exact owned-recording M4B preflight and return/manual refresh. No live Libro.fm full-book download or playback is established.

> Current Audible status (2026-10-17): The Dispatcher downloads, converts and plays through AAX. A fresh Android recovery sign-in also enabled the previously failing If This Isn't Nice, What Is? to download, convert and play, with 14 embedded chapters. The older denial-only notes below are historical. See [LibriSync investigation and live evidence](../research/2026-10-17-audible-librisync.md).

# Account sources — 2026-10-16 (version 0.4.0, versionCode 4; earlier results below are historical)

## Implemented

- Audible public catalog search, US/UK/German marketplace selection, official Amazon sign-in page, PKCE device registration, signed library requests, token refresh for operations needing an access token, and sign-out.
- Audible library sync keeps existing audio, record IDs, and listening history. Saving a catalog entry after syncing the same Audible ID does not duplicate the book.
- AudiobookBay search and member-form login at audiobookbay.lu, verified-session persistence and logout, release-page parsing, and magnet resolution using the page's published info hash and trackers.
- Account sessions encrypted using Android Keystore AES-GCM in the app's no-backup directory. Native Audible remains protected from plugin replacement. ABB now uses the installable HTML runtime with domain-bound sessions; see [plugin verification](plugin-marketplace-handoff.md). No passwords are saved by the source implementations.
- Audible download pipeline: licence request, encrypted ephemeral key cache, HTTPS transfer, on-device FFmpeg conversion to a validated normal M4B, published to the chosen folder.
- Account controls under Sources, AudiobookBay release selection under Discover, and source resolution before the normal core download dialog.

## Important boundary

Audible AAXC download and on-device conversion are implemented but **not verified with a real account download**. The 2026-10-15 live licence request returned Denied with CustomerThrottled, RequesterEligibility/Membership and Ownership. That does not show ownership was lost. No real Audible book has been downloaded or played, and further live retries are paused because of the Audible restriction. Public catalog titles can open their Audible product page.

AudiobookBay torrents use the existing core engine and folder publishing. Release discovery/resolution requires no login when the site publicly exposes its info hash; signed-in cookies are used when available. Advertisement-style “Direct Download” links are ignored.

## Checks

Historical (version 0.2.0, versionCode 2): 170 JVM tests, ten instrumentation tests on each of Android 14 and Android 16, and Android lint with zero errors. Current version 0.4.0: 298 JVM tests pass; debug and test APKs build; lint reports zero errors (49 warnings). The earlier full Android 16 disposable-emulator suite passed 16 tests with the manual network probe skipped (instrumentation reports 17 total). The probe was also run separately and fetched torrent metadata successfully. Real account audio is not covered by those tests.

The suite includes four synthetic converter tests on Android 16: correct conversion with Media3 playback, bad key, malformed key, and cancellation.

**Caution:** instrumentation tests can wipe app data. Run `connectedDebugAndroidTest` only on a disposable emulator or test device, never the one holding your real sign-ins.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:connectedDebugAndroidTest
```

Tests use local fixtures, mock servers, Android Keystore, and emulators. Those automated tests used no real accounts and downloaded no paid audio.

Manually verified:
- The public Audible US catalog returned Dungeon Crawler Carl and Carl’s Doomsday Scenario.
- Sources exposes both providers and their sign-in controls.
- Selecting the US Audible market opened the live official Amazon/Audible email/mobile login page inside the app.
- Public AudiobookBay pages and its login form were inspected to implement the parsers; the authenticated header fixture is synthetic.

## Still unverified

Live Audible and AudiobookBay sign-ins were verified by the user and through the emulator UI, and Audible synced 312 books that persist after restart. Still unverified: a full real-account Audible download and playback (licence Denied on 2026-10-15; retries paused), account expiry, and MFA/captcha across all markets. The AudiobookBay source still rejects an unverified login rather than claiming success. Other product work remains; see [implementation status](implementation-status.md). Do not put account passwords in repository files.

Audible’s API and AudiobookBay’s HTML are unofficial integration surfaces and may change. Only the three listed Audible marketplaces and audiobookbay.lu are currently supported. AudiobookBay search currently reads its first results page.

## Reference project

[audiobook-dl](https://github.com/jo1gi/audiobook-dl) was reviewed. It currently has neither an Audible nor an AudiobookBay source. Its supported providers include Storytel, Nextory, OverDrive, Chirp, and others, making it useful for subsequent integrations. The current integrations are native Kotlin and require no Python runtime or personal backend.

See [Audible protocol notes](audible-source.md) and [AudiobookBay parser/auth notes](audiobookbay-source.md).

## Version 0.4 live follow-up

- All 314 saved book records survived the latest in-place update. Both sign-ins were verified earlier; credential storage was preserved. The library includes the 312 synced Audible titles and two saved ABB releases.
- Audible runtime, release date and narrator metadata populated through a successful library sync. Duration sorting and persistent dark mode were checked on the account emulator.
- ABB capitalized searches could incorrectly return the homepage with HTTP 200. Queries now use lowercase form encoding; “All systems red” was verified against live results.
- Direct ABB magnets for The Dispatcher and All Systems Red timed out on the account emulator. A disposable-emulator probe retrieved the latter's metadata using two public trackers in about five seconds. The account emulator also bootstrapped DHT (79 nodes) but had not obtained metadata at the time of this check. This does not establish a general UDP block or prove torrent payload downloading works.
- TorBox can now be connected privately in Settings. API key validation, persistence rules, request/error handling, selected-file transfers, resume and publication have mock-server/unit coverage. Real-account TorBox authentication and transfer were subsequently verified; see the follow-up below.

## Successful live ABB transfer

The earlier torrent failures were followed by a successful normal source download after the core peer-handoff and tracker-tier fixes. ABB All Systems Red (`/abss/allw-systems-red-martha-wells/`, info-hash `d71636306a815cdccf6c70afe607557f395f3c72`) reached Ready and published the selected 94,254,441-byte M4B to shared storage. Size matches its torrent file entry. The actual audiobook played in the dark player; seeking, speed and sleep-mode controls worked, and the book remained playable after restart. The full goal is still incomplete because Audible continues to require an external throttle reset; TorBox was subsequently verified as described below.


## Successful live TorBox transfer — 2026-10-16

The user connected TorBox privately in Settings. The saved ABB release of The Dispatcher was submitted through the normal download dialog with TORBOX selected. TorBox returned its file list, and the selected M4B reached Ready and was published as `Audiobooks/The Dispatcher/The Dispatcher.m4b`. The file is 65,953,220 bytes (62.9 MiB), with a measured duration of 2:18:23. The library retained 314 records and the release's author/source identity. The player advanced normally and the 30-second seek worked. The download and listening position survived an in-place APK update.

This live check exposed an overly strict URL check: TorBox includes the account key in its CDN link. Key-bearing links now require HTTPS on port 443 and a domain from TorBox's [documented allowlist](https://support.torbox.app/en/articles/12667085-torbox-is-being-blocked-by-my-anti-virus-software). Similar-looking domains, embedded credentials, local hosts, fragments and encoded keys on unrelated hosts are rejected. Links remain transient and are neither logged nor stored in queue records. Tests cover all documented CDN suffixes. Screenshot: [TorBox book in the player](screenshots/live-torbox-player-dark.png).

The initial playback checks measured Media3 state and position; the emulator had been launched with `-no-audio`, so they did not establish audible speaker output. The account emulator was restarted with audio enabled, and the downloaded book resumed at its retained position. Emulator media volume was 9/15 and unmuted; macOS output was 44% and unmuted. The book was left playing for the user to confirm sound. Real-account Audible download remains unverified because the prior licence request was throttled.

## Audible fresh-registration follow-up — 2026-10-16

The official app downloaded If This Isn't Nice, What Is? on the user's phone. Our app still received CustomerThrottled for that title after the user completed a fresh device registration and the request user-agent/request-ID changes were installed. AAXC download and playback are still not verified with real Audible audio. See [upstream comparison and live result](../research/2026-10-16-audible-download-denial.md).

## Simplified flow verification — 2026-10-16

298 JVM tests pass, debug and test APKs build, and lint reports zero errors. Eight AppSmokeTest checks pass on the disposable Android 16 emulator, including starting a saved-book download without another name/folder confirmation, automatic advance to the next chapter file, and resuming its saved chapter/position. The latest APK is installed on the account emulator, with all 314 library records retained and Newest added selected. Source-based single-file torrent/TorBox selection, natural full-path chapter ordering, and newest-first job presentation have regression coverage.

## Native Libby downloads

Libby has a dedicated management page with native account setup, library selection
and an audiobook loan list. Opening a catalog title preserves its library and title
identity. Eligible connected cards offer explicit native Borrow or Place hold actions;
unknown lending terms or unsupported availability use that exact title on the
official website inside Kvekk. The Open Libby app action targets the official app
and falls back to the same scoped website when the app is unavailable. Returning
from borrowing refreshes connected loans. Native circulation has fixture coverage,
not a verified live-account borrow or hold.
Libby loans use the durable download queue. A job stores only the card and loan IDs;
resume refreshes the loan and download links instead of reusing expiring URLs. If the
loan has disappeared, the job asks the listener to renew it before resuming. Card
identities keep the same title borrowed on different cards separate.

Audio parts remain in private staging until the ordered parts have been converted
to a chaptered AAC M4B, decoded end to end, and copied through the normal verified
folder publisher. Cancellation stops the native conversion before deleting its
partial output. Pausing or a process interruption leaves a resumable queue entry;
conversion restarts on resume. A finished file follows the existing library handoff.
These implementation checks do not establish live-account download or playback
success; those require an active supported loan and on-device verification.

Current investigation, 8–9 Nov 2026: live connection through Libby’s Copy To Another Device → Connect Sonos setup and loan sync succeeded. Direct native loan authorization returned `403 missing_chip`. Failed jobs retain Retry and exact-title official-browser recovery when verified library/title scope is available. Choose Download with Libby web player, open the borrowed title in the official reader, then explicitly prepare it for Kvekk. Open in Libby remains a secondary action. The assisted result reached Ready and passed local Media3 playback. The ordinary browser path now passed all-part acquisition validation; it reached Ready and its newest saved file passed local Media3 playback. This establishes the tested active loan, not every account or edition. See the [dated verification record](verification-2026-11-09-listener-review.md#libby-verified-steps-and-assisted-transfer) for current artifact identity, results and limits.

Protocol reference: [JavaGT/libby-archiver](https://github.com/JavaGT/libby-archiver)
(MIT, Copyright 2026 JavaGT). The Kotlin implementation is original; the upstream
license is retained in the bundled third-party notices.
