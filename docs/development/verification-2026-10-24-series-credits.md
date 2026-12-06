# Series credits and contributor typography — 24 October 2026

## Source and environment

Initial Android QA baseline `a1c51b2`; those early checks used uncommitted changes at v0.12.11 / 42 while deployment was held. Final integrated release source is `e971722` / v0.12.13 (44), based on remote `b68b632`; see the final integration gate below. The changes are Android-only: no shared-core contract or native iOS source changed.

Normal-text (`font_scale=1.0`) rendered checks ran on MyAudiobooks_API36, `emulator-5554`, using the isolated `app.mybooks.redesignqa` / `.test` packages. The installed real `app.mybooks` had release certificate SHA-256 `0f627b0eaef4877011b1541d58cd0090e150ae9219bf0d83240b405f62038407`; QA used the distinct debug certificate `54b177f07f8418ba0b4134f0e02aafb19d8732ba4a40ae53bee102def7d6fbf4`. The real app was not replaced, cleared or uninstalled.

## Checks and observed behavior

- Focused JVM gate: 14 tests passed across `LibraryShelvesTest` (11) and `LibraryProjectionTest` (3), including contributor roles, complete coauthor sets, unknown-author isolation, reading order and action membership.
- Isolated compile: `assembleDebug` and `assembleDebugAndroidTest` passed with a temporary application-ID override outside Git.
- Two series UI regressions passed: 11 mixed Audible/ABB records with five contributor-credit forms share one shelf and the action dialog reports exactly 11 books; an unrelated author's identically named series remains separate. Mark finished updates all intended records without altering authors, source identities, progress, tracks, imported audio or listening history. Existing destructive-action coverage verifies managed-file deletion, imported-original retention and library/history removal.
- The final typography rebuild passed the existing contributor/detail navigation case, extended to exercise both author and narrator browsing and return. Swipe dismissal still returns to the selected Library tab. Actual rendered author and narrator names match in size and weight.

The series UI APK SHA-256 was `2ade8b4ae016431faf5168df1220ada7b52c7468c1b85cb2717ad2dabaa76c2a`; the final contributor UI APK was `6d2821631dd730e20d00626e51584efbd7e671e1a60b5d52d8adb08be27827a8`. Both use version 0.12.11 / 42 and contain the locally accepted changes. The typography-only change does not alter the series logic tested by the first artifact.

## Proportional rendered critique

Goal: browse a complete series in reading order and apply series actions to the intended books. Retaining the existing shelf and action dialog is sufficient; extra grouping controls would add a decision without helping this credit-normalization defect. The long title wraps cleanly, options remain reachable and the dialog clearly communicates 11-book scope. No layout correction was needed. A future author subtitle could distinguish intentionally separate, identically named series; deferred as a broader presentation improvement.

Author/narrator links now share the requested compact style. Their labels remain readable, neither name clips, and both browsing/return actions passed. Existing slightly different vertical placement of the two contributor blocks was retained because this request concerns font size/weight. No new design cycle is needed.

Screenshots and logs are outside Git under `/tmp/myaudiobooks-series-fix/`: `screenshots/mixed-source-series-{shelf,actions,finished}.png`, `screenshots/contributor-header.png`, `focused-jvm.log`, `instrumentation.log`, and `contributor-ui.log`. These establish emulator rendering and tested interactions; physical-phone/live-account behavior is not claimed.

## Earlier temporary local signed gate

The single integrated `python3 scripts/build_release.py` gate had already started when the user requested no deployment. It completed locally: JVM tests, release lint, signed universal/arm64 packaging, certificate and native-architecture verification passed in 1 min 14 s. It used a temporary version bump to 0.12.12 / 43, which was then reverted in source to 0.12.11 / 42. The ignored `dist/MyAudiobooks-v0.12.12{,-arm64-v8a}.apk` artifacts are unreleased local builds; their version differs from the final working tree. No extra build was needed for the version-only reversal. No commit, push, tag or deployment dispatch was performed.

The JVM report contains 811 tests, zero failures/errors and two skipped. Unreleased local SHA-256 identities: universal `76ff712cc5ee0b38765bbb5b2c3ff49b92034637a16af0ef7fb26764da087758`; arm64 `2261898c68eab79405cdc18a6e426c514062b1b551d99728970f1611fd66faf5`. Log: `/tmp/myaudiobooks-series-fix/release.log`.

## Local book-details layout addendum

At this local checkpoint, the later Android-only layout batch was uncommitted on `a1c51b2`, version 0.12.11 / 42. It follows the signed local gate above; that gate does **not** cover these later layout changes. No new signed gate, version bump, commit, push, tag or deployment was requested or performed at that checkpoint.

The final production QA APK SHA-256 is `e6b211011afc082785714b023281ebcdc429519f8d2b80b19d56cc30338834da`, package `app.mybooks.redesignqa`, using the same isolated debug certificate. Debug app/test compilation passed. Normal-text checks reuse MyAudiobooks_API36 / `emulator-5554` at font scale 1.0; real `app.mybooks` remains separate.

Focused cases cover saved completion/unread and persisted like/dislike toggles, catalog Save/feedback/Similar callbacks and toggle state, the shared compact row, Sources collapse/reopen with separate refresh, next-series heading → real series sheet → follow/unfollow → return → next-book card, and author/series sheet follow/unfollow callbacks. Similar books remains available without series metadata; the series screenshot checks its lower placement after the next-book card. Existing duplicate book-level follow/View series actions are absent. A fixture-only correction targets the topmost Close book details control when a next-book opens nested sheets; no product behavior was weakened.

All five focused cases passed: catalog and both follow-sheet cases passed in the first batch; the saved-detail and next-series cases passed the affected rerun (27.173 s). The initial next-series failure was an ambiguous fixture assertion after opening nested sheets, corrected to target the topmost Close control. The final instrumentation APK SHA-256 is `42c1d6e249684921e425c12c2a86d214b52370af78334120ac178ce96e2a0bb2`; production APK remained unchanged across the rerun.

Screenshots live in `/tmp/myaudiobooks-series-fix/layout-screenshots/`: `details-compact-actions.png`, `details-finished-disliked-actions.png`, `details-next-series-and-similar.png`, `catalog-compact-actions.png`, and `related-{author,series}{,-following}.png`. Final series framing has Sources collapsed so the compact actions, next-series heading, next-book card and lower Similar action are visible together. Logs are `details-layout-build.log`, `details-layout-ui.log`, and `details-layout-rerun.log` in the same task directory. No physical-phone or live-provider behavior is claimed.

The independent fresh-eye visual review passed, including the selected rating/completion state, author/series follow icons, catalog actions and final series ordering; the coordinator also inspected and accepted the final series frame. No must-fix layout issue or adopted product correction remained, so no further build was needed. Task-owned QA packages were removed after saving evidence, Argent cleanup was scoped to `emulator-5554`, and the real `app.mybooks` package remains installed. No settings were changed; version and deployment hold remained unchanged at that checkpoint.

## Final v0.12.13 integration gate

The user subsequently authorized deployment. Remote preflight found an existing v0.12.12 tag at `b68b632`, so that immutable release was preserved and the batch advanced to v0.12.13 / 44. Main fast-forwarded to `b68b632`; a bounded three-way `BookDetails.kt` merge retained its extracted source cards/recording facts, compact comma-separated author links and future-release collapsed default alongside this batch's compact actions, whole-Sources toggle, next-series navigation and Similar placement. The earlier temporary local v0.12.12 artifacts above were never pushed or published by this task; they are superseded by the final integrated build.

Final source/test/version commit: `e971722`. The eight bounded post-merge UI cases passed in 57.236 s: five `BookDetailsRefinementTest` cases plus saved compact actions, next-series navigation and contributor browsing/return. A fixture selector was adapted from the former icon content description to the accepted clickable Sources heading. The isolated v0.12.13 QA APK SHA-256 is `4b2540f21be5cb908ba38011efd1c8f24ab9a13424b0423733258963429ff8d0`. The coordinator inspected the integrated Sources/compact row/next-card/Similar frame and accepted it without correction. Integrated screenshots and logs are under `/tmp/myaudiobooks-series-fix/integrated-screenshots/`, `integrated-qa-build.log`, and `integrated-ui.log`.

On source commit `e971722`, the single final `python3 scripts/build_release.py` gate passed in 1 min 43 s: 818 JVM tests reported, zero failures/errors and two skipped; release lint; signed universal/arm64 packaging; certificate and native-architecture verification. Log: `/tmp/myaudiobooks-series-fix/release-final.log`.

- `dist/MyAudiobooks-v0.12.13.apk`, versionCode 44, SHA-256 `0b52ec22c26237004e47c79c39489e245f31d66c5fed4126b886474afc6d696c`.
- `dist/MyAudiobooks-v0.12.13-arm64-v8a.apk`, versionCode 44, SHA-256 `e0eb4f926ec178b65f5c7c45d177cb51bc7a4c0648fb179ad9204b2bc2b19627`.

The final documentation commit changes only this evidence and the iOS backlog source pointer; the built source remains `e971722`. No user installation is part of this release handoff. The authorized `v0.12.13` tag push hands publication to existing CI; hosted publication is not checked or established by these local results.
