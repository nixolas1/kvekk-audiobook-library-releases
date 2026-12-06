# Native parity follow-up checkpoint — 24 October 2026

Base: `e5e7342`. Checkpoint `8328043` pushed completed source and focused tests at the user’s request **before the integrated native gate**. The verified repair recorded below subsequently completed the affected checks. Neither checkpoint is a claim of complete parity. The [preceding batch](verification-2026-10-24-parity.md) retains its own tested sources, results and artifact hashes; they do not establish verification of these changes.

## Implemented follow-up scope

- Named bookmark creation/editing preserves captured book/file/position and existing notes. Bookmark deletion asks for confirmation.
- Internal history uses an append journal with bounded oldest-entry removal, independent of wall-clock corrections. A versioned migration reverses only the legacy internal newest-first array once, preserving its prior displayed order; earlier clock order cannot be reconstructed. Portable backups do not import history. Snooze has an explicit history label.
- Independent left/middle/right player times use Android-compatible portable values; hidden/unknown labels and listening-speed remaining time remain explicit. Existing scrub chapter/file/book selection is retained. Book duration is unknown when any file duration is unknown.
- Backup settings capture/apply metadata visibility, time-label choices and canonical library sorts. Release date, duration and size sorts join the native library, with unknown values last and deterministic ties.
- About & Help offers actual project links, bundled offline app/dependency licenses and preview-only app/build/iOS/runtime diagnostics. No account, library, path, device identifier or log data enters that preview, and nothing is sent automatically.
- Discovery now adds description/tag similarity, explicit feedback/follow affinity, diverse results and interleaved query pools. Explore topics use native Audible taxonomy/category IDs where available; unsupported providers use explicit keyword fallback. Manual HTTPS audio entry supports a new or explicit existing book, private Keychain locators and cold retry through the common queue, preserving the target’s original recording identity.

## Original checkpoint gate status (historical)

At source checkpoint `8328043`, one sequential build/device owner still needed to run affected player-care, backup/history/library, discovery/category and manual-acquisition tests on the isolated QA simulator. Rendered checks will cover the adopted changes and actual interactions; provider/network payload evidence remains separate from synthetic fixtures. Preserve-safe Review upgrade and the final unsigned generic iPhone artifact remain pending for this follow-up. No Android version/tag/release or hosted iOS publication is implied.

Scratch: `/tmp/myaudiobooks-ios-parity-20261024/remaining-parity/`. Prior batch evidence is left unchanged. Apps, books, accounts, originals and playback state remain preserved.


## Verified repair

The containing repair commit follows `8328043`; its source manifest is based on `e5e7342` and covers the complete follow-up delta. All builds and device operations were sequential. QA: `EBBB9165-34C6-4E50-B2C3-DBCD857A6B2C`, iOS 26.5, independent UUID namespaces; no default-library reset or uninstall.

| Check | Actual result |
|---|---|
| Affected native tests | **112 distinct methods passed** across the integrated and narrow repair gates: Backup9, Chapter/history9, Discovery projection4/ranking6, category4, DownloadStore18, LibraryStore17, ManualAudio5, PlaybackService21, PlayerCare7, SourceRuntime11, anonymous production category1. |
| Native UI journeys | **2 passed**: Topic browse → unified detail → ordered audio selection (22s); named bookmark → note → rename → confirmed deletion → three-clock settings/player (42s). |
| Public category evidence | Anonymous production taxonomy parsed264 nodes; Fantasy ID18580607011 returned50 raw and50 mapped recordings, fetched the same recording detail and exact external URL. No keyword fallback, account ownership or payload request. Explicit live opt-in removed afterward. |
| Manual form | Normal native form observed. Pasted `http://example.com/book.mp3` was rejected before any request/job/book; Library remained0. A guarded/fake transport separately verifies private-locator cold retry. No live user-entered external audio payload was downloaded. |
| About/help | Normal native privacy/help, minimal diagnostics and eight bundled notice entries observed; app license text opened locally. Notice-loading tests passed. No external support link was sent or opened automatically. |
| Generic iPhone artifact | `python3 scripts/build_ios.py device-build` passed; unsigned and not installed on hardware. |
| Preservation-safe Review update | Matching bundle `app.mybooks.ios` and ad-hoc identity checked before in-place Xcode host update. Pure CatalogRules test1 passed. Actual312 books/covers, Dark theme, signed-in US account, enabled ABB/Goodreads/OpenLibrary/Audible and Lobsters paused0:57 retained. New three-clock row observed. No account refresh/license/payload requested in this follow-up. |

Result bundles/logs in task scratch: `checkpoint-compiled` (109 passing methods and Topic journey; manual cold retry and player harness failures retained), `checkpoint-narrow` (24/24 methods including the corrected manual retry and live category check), `player-care` (passing UI), `device-build.log`, and `review-upgrade` (pure1). Earlier compile failures corrected an unsupported NavigationLink initializer, a test-helper argument and a Swift tuple expression. One genuine persistence defect was fixed: ledger restoration treated every acquisition provider as TorBox; explicit strict manual-provider validation now accepts its opaque UUID and rejects malformed/unknown providers. Player UI harness failures used a playing fixture during XCTest idle waits and an ambiguous mini/full Pause label; pausing through the existing full-player identifier fixes the harness without changing product playback.

### Tested identities and rendered review

Product/test source manifest SHA-256: `eb0602a0ef0a1599e50f1ed4c4e4db82197270e7b1d8d18a496248110ce9ba62`. Complete app-bundle manifest SHA-256 (including debug dylib): simulator `dab6ad197f9bc487b0bfc8185f945cdd8d7ec62ee72ed9ab88da4e8f17e9c7b9`; unsigned iPhone `32cb3b565e3723a6af7ed47055204f546f50edeff280875ef3e5a3185bd21115`. Artifact paths remain `ios/DerivedData/Build/Products/Debug-{iphonesimulator,iphoneos}/MyAudiobooks.app`. JSON manifests are under the follow-up scratch directory; documentation-only edits are excluded from the source manifest.

Actual normal-size frames: `player-captures/{named-bookmark,bookmark-delete-confirmation,three-time-label-settings,three-time-label-player}.png`, `manual-audio-form.png`, `manual-http-rejected.png`, `discover-explore.png`, `topic-results-fixtures.png`, `about-help.png`, `offline-licenses-diagnostics.png`, `offline-app-license.png`, and `review-paused57-three-clocks.png`. Root inspected bookmark/time layouts and the topic acquisition destination without clipping/action blockers. Genre results shown in fixture screens are synthetic; production taxonomy behavior is independently established by the anonymous native check. A minor secondary bookmark-text contrast recommendation is retained for the next source window rather than silently expanding this tested artifact.

Argent HID punctuation followed the simulator’s Norwegian keyboard layout incorrectly during the manual URL check. The field was cleared and the URL pasted, as users commonly do with links; this does not prove Mac keyboard correctness. Wanted captures were saved before stopping services for only the two simulators used. Apps/data stayed installed and playback paused.

### Remaining boundary

This repair closes the named player/settings/manual-file/category slices. HLS/DASH offline acquisition, generic Vorbis, external download destinations, continuous folder watching, complete motion/performance parity and physical/provider breadth remain open. A separate scratch-only original AAC fMP4 feasibility probe fully decoded assembled HLS/DASH samples on macOS; that is not shipped app streaming support or iPhone playback evidence. Further implementation uses a new source window and separate checks. Prior verification records and their artifact claims remain unchanged.
