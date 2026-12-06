# Profile title typography preview, 11 November 2026

Source: `ea11046` on `codex/profile-title-typography`, based on released main `d8c3c18`. This is a review preview; no merge, version bump, Android release or website deployment was performed.

The Profile activity summary gives only the duration bold weight. “listened” and the underlined selected period use the same regular title typography on a common baseline. A small chevron and the underlined text identify the period control; its minimum tap height remains 48 dp. The source uses a wrapping FlowRow while preserving the existing finished count, chart, History/About actions and palette.

## Verification

- Isolated debug app/test builds passed on `ea11046`.
- Two focused actual-navigation instrumentation journeys passed in 10.354 seconds: empty Profile/public-import navigation, and populated Profile/period-menu/month-to-week selection/History/Languages.
- Android 16 task-owned emulator `emulator-5554`, normal font scale 1.0. The existing `app.mybooks.dialqa` and test signer were verified before in-place installation. Real apps and data were preserved.
- Complete populated, empty and open-period-menu screenshots were inspected by the build worker and separate reviewers. Duration emphasis, regular supporting text, underline, baseline, adjacent spacing and menu contents fit without clipping. No correction was required after this capture pass.
- `git diff --check` passed.

Functional verdict: the period menu opens and month/week selection, History and Languages remain usable. Visual verdict: the three complete native Profile states above passed the proportional typography review. Request adherence: this remains an unpublished preview of the requested title treatment; stats, existing navigation and release version are preserved.

Evidence is outside Git at `~/Documents/Codex/2026-11-11/outputs/profile-title-typography/`. `artifacts.json` records exact app/test hashes and signer; `manifest.json` records the three reviewed capture hashes and source identity. The main captures are `design-captures/profile-populated-context-dark.png`, `profile-empty-context-dark.png` and `profile-period-menu-context-dark.png`. Activity/books are injected samples, not measured playback. No physical phone, live-provider or physical-output verification was performed. The prior public release remains unchanged.

## Finished-summary follow-up

Source `06c7077` keeps the same title typography and changes the next line to a bold count with regular “book finished” for one, or “books finished” otherwise. Date range and tracked-since lines were removed; the Last 7 days chart remains. Section bottom padding changed from 12 dp to 4 dp, reducing only the History-to-divider gap by 8 dp.

The isolated app/test build passed, followed by four focused instrumentation cases in 15.369 seconds. The actual populated/empty Profile journeys and listening-activity cases verify “1 book finished” and “0 books finished”, while retaining period selection and History/Languages navigation. Full populated, empty and open-menu screenshots were inspected at normal font scale 1.0: count-only emphasis, singular/plural copy, date removal, header baseline and the tighter divider spacing fit without clipping. No correction was needed. Functional, visual and request-adherence verdicts pass for this follow-up; it remains a draft preview without merge, version bump or deployment.

Fresh evidence is in `~/Documents/Codex/2026-11-11/outputs/profile-finished-summary/` with independent `artifacts.json`, `manifest.json` and `instrumentation.log`. The earlier typography preview is retained separately. Primary screenshot: `design-captures/profile-populated-context-dark.png`; empty and open-menu peers have the same names as the earlier capture set. These remain sample-data emulator checks, with no physical output claim.

## Smaller summary labels

Source `e55cf1f` keeps duration and finished count at the existing bold titleLarge size while making “listened”, “book(s) finished” and the underlined period regular bodyLarge size. Baseline alignment, 48 dp period tap target, chevron, singular/plural behavior and all other spacing remain.

The isolated app/test build passed, followed by the same four focused cases in 14.784 seconds. Complete populated, empty and open-menu Profile renders were inspected at normal font scale: numbers remain dominant, the smaller labels align on their baselines, and the underlined period remains clear and usable. Functional and visual verdicts pass; request adherence is limited to the smaller supporting text. No merge or deployment was performed.

Fresh source/artifact/capture receipts and the actual full-screen PNGs are in `~/Documents/Codex/2026-11-11/outputs/profile-summary-label-size/`. Main capture: `design-captures/profile-populated-context-dark.png`. Earlier preview directories remain preserved.

## Continuous period underline

Source `a5878e7` replaces the period text decoration with one 0.5 dp line under the tight text-and-chevron content row. The outer clickable control retains its 48 dp minimum height and baseline propagation. The separate finished-in-library snapshot remains unchanged pending the user's decision.

The isolated app/test build passed; all four focused cases passed in 15.06 seconds. Actual populated Profile and open-menu screenshots were visually inspected: the line spans text and chevron continuously without spanning the whole tap target, and the baseline, smaller labels, counts and menu remain intact. Functional, visual and request-adherence checks pass for this adjustment. Fresh artifact/capture receipts and full-screen PNGs are in `~/Documents/Codex/2026-11-11/outputs/profile-period-underline/`; the main image is `design-captures/profile-populated-context-dark.png`. No merge, version bump or deployment was performed.

## Final period rule and snapshot removal

App source `2da6aae`, with all-retained fixture `e7d7fdc`, makes the underline exactly 2 physical pixels (`strokeWidth = 2f`). Its start follows the measured “this ” prefix for weekly/monthly/yearly labels, so only the period word plus chevron are underlined. All retained has no prefix and keeps the full label/chevron rule. Baselines and the outer 48 dp tap target remain. The separate undated library-finished snapshot row and unused `finishedCount` parameter/call were removed; selected-period book(s) finished remains.

The isolated app/test builds passed, followed by all four focused cases in 15.772 seconds. Updated activity cases confirm the old library row is absent while period completion counts remain. Actual full-screen populated, empty, menu and All retained captures were inspected: “this” is outside the rule, week and chevron share one line, All retained remains fully underlined, and no clipping or layout defect was observed. Functional, visual and request-adherence verdicts pass. Fresh evidence is in `~/Documents/Codex/2026-11-11/outputs/profile-period-final/`; the primary image is `design-captures/profile-populated-context-dark.png`. Prior captures remain historical previews. No merge, version bump or deployment was performed.

## Word-only accent and rule

Source `a25944e` makes “this” neutral like “listened”, confines both accent and the 2-physical-pixel line to the period word Text, and leaves the chevron neutral and unlined. All retained uses the full accented/underlined label with the same neutral chevron. The combined accessible label and 48 dp dropdown target remain. History/About gains 8 dp above its row; its lower margin is unchanged.

The app/test build passed and all four focused cases passed in 16.584 seconds, including actual month, year, All retained and week selection through the preserved combined labels. Full populated/empty/All retained and menu states were inspected at normal font scale. A header detail crop confirmed the underline begins/ends at the word boundaries and excludes both prefix and chevron. The baseline, count, chart and requested spacing remain correct. Functional, visual and request-adherence verdicts pass. Fresh PNGs, detail crop and receipts are in `~/Documents/Codex/2026-11-11/outputs/profile-period-word/`; primary image `design-captures/profile-populated-context-dark.png`. No merge or deployment was performed.
