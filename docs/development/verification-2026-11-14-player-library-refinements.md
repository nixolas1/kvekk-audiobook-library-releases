# Verification — player and library refinements (2026-11-14)

Implementation commit `6974fd3` (on base `7b31b92`); app/test source-set SHA-256 `8a97bedf…` (SHA-256 of the sorted per-file `shasum -a 256` list of the 10 committed files; full value and artifact hashes in `/tmp/kvekk-ui-20261114/manifest.json`). Version files untouched.

## Artifact
- Debug app `app.mybooks.redesignqa` (applicationId overridden by a temporary init script, not committed) and `app.mybooks.redesignqa.test`; both signed with the same debug certificate (SHA-256 `54b177f0…d6fbf4`). App APK SHA-256 `54d87d91…` (built from the committed sources).
- Device: `emulator-5558` (Pixel_6_API_34, API 34, read-only boot, normal font scale). The physical phone and the installed `no.nixo.kvekk` were not touched. No `connectedAndroidTest`, no uninstall. The QA packages remain installed for manual testing.

## Checks
- `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest`: success. JVM: 1381 tests, 0 failures, 2 skipped; `SleepStopMarkTest` 6/6.
- `PlayerLibraryRefinementsCaptureTest` (new, `am instrument`): OK (5 tests). It composes whole native screens with **synthetic state** (sample books, SAMPLE covers, injected sleep state and UriHandler). This is a full-screen fixture, not app navigation, and nothing plays audio.

| Change | Result |
|---|---|
| Sleep stop marker | Pixel probe against a no-timer baseline: 5 min at 1x → dot 49% of chapter 2 (expected 50); 5 min at 2x → 73% (75); chapter end → clamped just inside the right edge; 30 min → fade to edge, no dot; unknown file length → nothing; ended timer → played-segment fade kept, no dot. |
| OLED mini player | Black theme: mini fill rgb(27,21,17) against pure black content/nav (luma ≈ 22/255, contrast ≈ 1.07:1); Dark theme unchanged. Reads as a faint band, visible but subtle. |
| Later cards | Featured 260 dp, Later 120 dp (ratio 0.46), 3-line title 152 dp; 48×48 dp reminder target. |
| Continue listening | Present at top; after scrolling the list, absent from the tree (no pinned header). Empty library shows no shelf. |
| Sources CTA | Touch target 363×48 dp (visual 40 dp). Click calls the UriHandler once with `https://github.com/nixolas1/kvekk-audiobook-library-releases/issues?q=is%3Aissue+label%3Asource-request` (query `is:issue label:source-request`). Privacy sentence removed; copy is "See or add requests on GitHub." Failure path shows the repository URL inline. Nothing was opened or filed. |

## Limits / defects
- The mini lift is deliberately subtle; raise to `#221A15` if it proves too faint on a real OLED.
- Not verified: real playback while a timer runs, on-device Library/Sources navigation, physical OLED, iOS.

## Final correction

While a sleep stop mark is active, `SliderDefaults.Track` is called with `drawStopIndicator = null`, so the only terminal dot is the projected stop dot (none when the stop is past the chapter). Without a timer, and in the ended-session fade, Material's standard end dot is kept. Re-captured sleep-stop-* and sleep-ended-session screenshots confirm one dot at 1x/2x/chapter-end, no dot offscreen, and the standard dot in the ended state. `SleepStopMarkTest` and `PlayerLibraryRefinementsCaptureTest` (5 tests) pass; the public `source-request` label now exists, so that earlier note is removed.

## Follow-up (uncommitted on `3832bb0`): sleep recovery fade, top-right bells, top-card variants

Evidence: `/tmp/kvekk-ui-followup-20261114/` (report.md, screenshots/, logs). Synthetic fixtures on `emulator-5558`; nothing plays audio.

- **Sleep fade after the stop.** With a timer active, opacity is also faded just past the stop dot and returns to normal over the next 60 s of listening (`sleepRecoveryMs(speed)` = 60 s × speed of timeline). Past the visible end it is clipped; no stop dot is drawn when the stop is off-timeline. Ended-session fade is untouched. `SleepStopMarkTest` 8/8, `PlayerTimesTest` 4/4. Pixel probe vs. no-timer baseline: 1x luma delta −23 just after the stop, −14 mid-recovery, 0 after the minute; 2x −22 / −9 / 0 (recovery spans 10% of the chapter).
- **Bells.** Featured and Later upcoming cards put the reminder bell top-right (12 dp from top, 16 dp from right, 48 dp target); the featured arrow and the bell beside the countdown are gone. Overflow stays lower right (aligned under the bell column), and the featured "Following…" line is bottom-aligned with the overflow dots instead of centred.
- **Top-card variants (proposals, none selected).** `ReleaseTopCardVariantsCaptureTest` renders A (production card, corrected), B (compact editorial row) and C (cover-led) in a native shell mirroring ReleaseAgenda. B and C exist only in `androidTest`; the sole production change they need is `ReleaseBackdropBlur` becoming `internal`. Screenshots `releases-top-card-variant-{a,b,c}.png`. Sample titles, dates and artwork.
- Limits: no real playback with a timer; shell mirrors rather than navigates the agenda for B/C (A+Later is also captured through the real Discover entry); normal text size only.

## Selected variant B (uncommitted on `3832bb0`)

Evidence: `/tmp/kvekk-release-b-20261114/` (report.md, screenshots/, logs). Synthetic fixtures (sample titles, dates, artwork) on `emulator-5558`, normal text size.

- The user selected B with revisions; it is now the production `FeaturedUpcomingReleaseCard` in `ReleaseAgenda.kt`. Top row: white countdown left (32 sp number + 18 sp `days`, shared baseline), amber `· Nov 18th` (18 sp) then the 48 dp bell on the right (12 dp top, 16 dp right, 12 dp date-bell gap). Below: 96 dp cover, 20 sp bold title, series and author on separate lines; footer reason bottom-aligned with the overflow. Compact Later cards use `11 days · Nov 25th` and separate series/author lines. Released cards use the same `Nov 11th` date (year only outside the current one). Date follow-up evidence: `/tmp/kvekk-date-right-20261114/report.md`. The earlier A/C previews stay only as historical fixtures in `ReleaseTopCardVariantsCaptureTest` (its production slot now renders B).
- Checks: `ReleaseDateLineTest` (6) and `ReleaseRulesTest` pass; `PlayerLibraryRefinementsCaptureTest` release cases (agenda with exact date lines, bell/title/series/author geometry, featured long title) pass; `ReleaseAgendaJourneyTest` reminder cancel/confirm/remove with open details, long-title controls, unknown-date and Discover entry (4 tests) pass. The "Hide title" menu item is unchanged code and was not exercised by a fixture.
- Layout: featured card 212.6 dp (231 dp with a 3-line title), Later 120 dp (ratio 0.56; the Later/featured assertion was widened to 0.4-0.75 because the featured card grew from 189 dp in the preview to hold the date row).

## Final countdown alignment and release candidate

Final source is recorded by release tag `v2026.11.14.1` (code 91). The final featured header uses white `4 days left` (32 sp number, 18 sp suffix), an amber `Nov 18th` without a leading dot, and a 20 dp gap before the 48 dp bell. A measured Compose Layout aligns countdown/date FirstBaseline while independently centering the date with the bell. Compact Later cards retain their separator.

Evidence: `/tmp/kvekk-days-align-20261114/report.md`, its screenshot manifest and complete-screen regular/long-title captures. Both selected capture cases and debug app/test compilation passed; visual inspection confirmed the baseline, bell/date centering, top margin and no clipping. This supersedes the earlier 12 dp gap and dotted featured date described above. No real timer playback or physical-device interaction is established by synthetic fixtures.

## Public deployment completed

Released Android **2026.11.14.1 / code 91** from immutable tag `v2026.11.14.1`, signed build commit `f818d261ae9de34869166c7c51c3849d05da1713`. PR #19 landed the same source tree on main at `7bbadd9`. Main checkout was fast-forwarded after landing.

- **Functional:** the final signed gate passed 1,390 JVM tests with zero failures/errors and two skipped, release lint, signing-certificate/package/version checks and universal/arm64 ABI checks. Website pond test and 12 backend tests passed; Astro build, Markdown generation and API staging passed.
- **Publication:** [public release](https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/tag/v2026.11.14.1). All six draft asset names, sizes and GitHub SHA-256 digests matched staging before publication. Anonymous full downloads then passed canonical manifest, checksum coverage, APK package/version/signature and matching notices/source checks. Universal SHA-256 `6ccf29452a20957aa0855d3fd2c50a8c8ccc44031bbffebe4303ce84ac3ab2d1`; arm64 `91ff509e95c3b99e00373236fa87bfba23122538587bf8a6e0e51215d2e26427`.
- **Website:** [kvekk.no](https://kvekk.no), deployment `dpl_8fPyXKZdEUgKqxZNVAfZrEMWF7wV`. Exact live homepage hash matches prepared dist; version 2026.11.14.1 is visible and present in JSON-LD. Home/About/Privacy/index.md return 200; backend/package/environment paths return 404. HEAD download returns 302 to this release's universal APK.
- **Visual:** inspected the actual 1440 × 1100 live homepage screenshot with version and surrounding page visible. No layout change was requested for the website; existing brand and page arrangement remain.
- **Request adherence:** one release contains the complete player, Library, Sources and release-agenda batch. No app uninstall, data clearing, phone installation or private CI monitoring. Isolated emulator QA installation remains available.

Receipts, reviewed notes, logs, staged/downloaded artifacts and screenshot: `/tmp/kvekk-release-20261114-1/` (`build.json`, `stage.json`, `draft-inspection.json`, `public-verification.json`, `website-checks.json`, `website-production.png`). These local temporary paths are evidence from this session, not permanent hosted artifacts. Physical playback/routing and new live-provider account flows were not tested by this UI release. Published tag and assets remain immutable.
