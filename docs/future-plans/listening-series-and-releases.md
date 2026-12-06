# Series, releases, and listening activity

Proposal, 8 November 2026. This document describes future Android work, not shipped behavior or implementation authorization. Android remains primary. Any iOS work follows the [iPhone plan](ios-app.md) and [parity backlog](../development/ios-parity-backlog.md).

The [implementation plan](listening-series-and-releases-implementation.md) sequences the proposed work and its checks.

The goal is a shorter journey from a series or release to a recording the listener can play. Keep Library, Discover, and Profile. Reuse book details, source comparison, playback, and existing read actions instead of adding parallel controls.

## Existing behavior and boundaries

[Personal discovery](../development/personal-discovery.md) owns current follows, next-unread logic, catalog bounds, topic browsing, and Goodreads recommendations. [Series picks](../development/series-picks.md) owns the separate local S–F ranking feature. [Library care](../development/library-care.md) owns preservation, backup, and existing listening-history behavior. This proposal changes none of those contracts until implemented and verified.

Known catalog entries are incomplete evidence. A saved book is not necessarily listened to. Work-level status can span confidently matched editions, but narrator, duration, price, encoding, availability, and audio release date belong to the exact recording and region. Missing facts stay unknown.

## Reference evidence

The [Almaniac homepage](https://almaniac.app/) advertises series follows feeding Upcoming and a one-title-at-a-time reveal on the next open when a waiting release arrives. Its [reader section](https://almaniac.app/#readers) shows an audiobook shelf with countdown, progress, finished, and want-to-listen states. The supplied Alma PDF, “The Almanac of Everything You Love”, repeats the audiobook countdown and series-follow presentation in its reader demo. Its “Coming next” roadmap labels subscribed iPhone/Google release calendars and lock-screen release-day notifications “SOON”. These are marketing demonstrations and announced plans, not evidence of delivered calendar integration or notification behavior.

The inspected [Series image](https://almaniac.app/img/lit/series.webp) uses Worth the Candle, a five-cover fan, author/narrator credits, a progress line, and a highlighted Continue #4. Its summary has 5 books, 101 hours, 3 of 5 finished, and 45 hours to go. Numbered rows distinguish heard books, current percentage/time left, and an absent fifth recording. Borrow its ordered sequence and clear continuation. Kvekk must not reproduce complete-series counts or summed recording hours without complete, compatible evidence.

The [statistics image](https://almaniac.app/img/stats.webp) demonstrates cross-media totals, completion counts, a time filter, and a stacked annual graph. The [Upcoming image](https://almaniac.app/img/upcoming2.webp) demonstrates artwork and countdown cards for films/games. Neither image proves an audiobook calendar, reminder delivery, or how listening time is measured. Kvekk's agenda and grouped release sheet below are design recommendations.

The user-supplied “You may be interested in” screenshot is a dense five-column cover wall with a hover tooltip and repeated Bobiverse works/art. It shows neither tags nor a recommendation algorithm. Its useful idea is cover-led browsing; mobile layout, deduplication, and explanation need separate design.

[The standalone Releases concept](../design/reference/2026-11-08-series-releases/releases.png) develops the artwork-rich release-card direction. [Static screen concepts](../design/reference/2026-11-08-series-releases/concepts.png) illustrate the proposed screens with sample data. They are wireframes, not rendered Kvekk screens or proof of implemented behavior.

## One Series destination

Library shelf headings, Explore series results, Following, and book details open the same Series detail. Entry context determines Back navigation, not a different series model or layout. Preserve the referring search, filters, and scroll position.

```text
Library series heading ─┐
Explore series result ──┼→ Series → Book details → Compare recordings → Download → Play
Following / View series ┘    └→ Read selection → Save → Same series position

Series name                          Follow
Author · Known books · Checked date
Next listen: Book 3 · In progress · Audio ready Resume
Or: next unread Book 4 · Recording unknown      Find audio
Main sequence
1  Title                              Finished
2  Title                              Finished
3  Title                              In progress
4  Title                              Not started
Extras and unnumbered                 Expand
                                      Mark books read…
```

Use a compact ordered list, with covers as anchors and the reading state in text. A row opens existing book details. Show at most one contextual primary action for the next listen: Resume or Play when local audio is usable, otherwise Find audio. Acquisition continues through existing recording choices. Follow stays a quiet series-level action. Put read selection and less common actions in the series menu. Keep destructive Library series actions scoped to saved library members, even when the shared catalog includes other books. A series detail does not grant deletion authority over catalog entries or imported originals.

Preserve the current series-and-author identity, conservative continuity checks, and separate recording choices. The shared view must not flatten source-specific duration or dates.

“Known books” means observed entries, never the total series length. Merge library and catalog evidence using stable identities. Keep decimal positions, alternate reading orders, duplicate numbers, and extras explicit. Do not renumber them. Separate main sequence and extras, and retain source order when a confident numeric order is unavailable. An ambiguous name match does not combine two series.

Preserve the existing conservative next-unread rules. Prefer a started unfinished book; otherwise use the first confident unread continuation after finished numbered works. A missing predecessor or conflicting numbering shows “Choose your next book” rather than asserting a next listen. “All known books finished” does not mean the series is complete. Authoritative series-completion evidence needs its own provenance.

Reuse the current checked-book read sheet. Show all known works and allow review before saving. Explain incomplete catalog coverage there. Marking read preserves recordings, audio, bookmarks, and listening positions. Undo restores the changed status without overwriting subsequent playback. Saving or following never marks a book read.

## One release agenda

A Releases entry in Discover opens one date-grouped agenda. Replace the existing mixed “Upcoming and new audio” shelf with a compact agenda preview and “See releases”; keep unrelated For you recommendations. Avoid a new bottom tab or another independent release carousel.

```text
Discover → Releases
Upcoming   Released
Featured near release
  Artwork  Book title › · Series 5
           Author · Audio · Provider/region
           12 November 2026     In 4 days [Bell]
Later releases
  Artwork  Another title › · Series 2
           20 November 2026     In 12 days [Bell]
Date to be announced
  Artwork  Book title · Reported by provider

Title + trailing arrow → Existing book details → Known eligible audio: Download
                             → Unknown audio: Find audio
Bell → Date reminder choice → Bell checked, reminder set
Checked bell → Edit or remove reminder
New release-day results → One dismissible sheet → Release agenda / Book details
```

### Artwork, dates, and card hierarchy

Use the supplied Almaniac Upcoming screenshot as the visual direction for recognisable artwork and release cards worth browsing. Upcoming and Released controls, equal emphasis for exact dates and countdowns, and a title with a trailing navigation arrow and a separate reminder bell immediately to the right of the countdown on the date row are user requirements; the screenshot does not establish those controls. Keep the agenda's date grouping, but replace bare text rows with illustrated cards. Feature the nearest relevant title near the top, with room for its artwork, title, series, author, date, and reminder action. Below it, use compact illustrated cards for later titles so the listener can compare several releases without paging through full-screen posters. A single featured title must not hide the remaining agenda or repeat as another later card. Keep the same card language in Released.

Display the exact calendar date and relative time together on every dated card. Give “12 November 2026” and “In 4 days” equal optical weight through comparable type size, weight, contrast, and spacing. A large countdown with a small or faint date fails this requirement. Date-group headings do not replace each card's date. Localise the date and plural forms; show the year when needed to avoid ambiguity. If space is tight, stack the two values with equal emphasis rather than shrinking or dropping the date. Relative days follow the recording's release-region calendar boundary, not an elapsed-hours timer.

Use “Scheduled for today” on the scheduled day until availability is confirmed. Use “Available today” only when that recording is confirmed available in the selected market. Released cards keep the actual release date and a similarly prominent relative label such as “Released 3 days ago”; scheduled dates that have passed without confirmation retain an explicit “Availability unconfirmed” state. Do not silently turn a countdown into a Play, Download, or availability claim. Unknown or month-only dates show their known precision and no invented countdown.

Use recording artwork when available, or confidently matched work artwork clearly treated as work art. Genuinely supplied, title-specific wide artwork or key art may run edge-to-edge without a duplicate cover over it. Preserve portrait book covers and square audiobook covers at their natural aspect ratios as fallbacks inside a consistent artwork area. Fit the full cover against a quiet background; do not crop printed title text, stretch a cover, or invent a landscape crop. Decorative background treatment derived from a portrait or square cover must retain the complete readable cover. Use an honest neutral placeholder when art is missing. Never generate fake cover art for a real work. Label sample titles, dates, and artwork in concepts or fixtures. The concept uses illustrative public-domain artwork from Hokusai's Great Wave and Van Gogh's Almond Blossom. These images illustrate layout, not the covers of real audiobooks.

On both featured and later Upcoming cards, make the title and its trailing navigation arrow open existing book details. There is no separate Details button. Put the independent reminder bell immediately to the right of the countdown on the date row, ordered exact date, countdown, bell. The bell changes only that title's reminder and preserves agenda position. Keep at least 8dp between the countdown and bell target, with no overlap between independent actions. Give the title navigation target a minimum 48dp height and the bell at least 48 × 48dp, with a legible 24dp glyph. The bell must remain visible without a long press, overflow menu, or card tap. An outlined bell means no reminder; a filled or checked bell means a reminder is set, using shape as well as color. Tapping the set bell opens edit/remove choices. Give the unset control the accessible label “Remind me about [title]” and the set control “Reminder set for [title]. Edit or remove reminder”, with the selected state exposed to accessibility. The concept's featured card shows unset and its later card shows set, both as illustrative fixtures. For unknown dates, explain that a day reminder needs a confirmed date and expose a disabled bell with that reason. Released cards retain title-and-arrow navigation and omit the past-date reminder.

Allow long titles and translated dates to wrap before metadata or actions collide. At large text sizes, let cards grow and move the countdown and its trailing bell together below the exact date if necessary, preserving equal date emphasis. Keep native touch targets. TalkBack announces title, series position when known, recording/region, exact date, relative time, availability, and reminder state in a useful order. Cover art that repeats the title is decorative. Expose one title navigation action, labelled “Open details for [title]”, and the separately labelled bell action. Treat the trailing arrow as decorative without duplicate focus stops or a countdown announcement every minute. Large-text support is a layout requirement; verification follows the repository's normal-text-only policy unless explicitly changed.

For long agendas, add a discreet month jump and a Today shortcut when away from the current date. Jumping to an empty month shows “No known releases this month” and offers the next populated month; do not require scrolling through dozens of books or imply the catalog is exhaustive.

Default coverage is followed authors and series, plus confidently matched series already listened to. State why each title appears. Let the listener hide a title or stop following its author/series. Do not silently enroll all saved unread authors. The Released view retains recent releases without mixing their dates into upcoming groups.

Only exact audiobook release dates from the relevant recording and selected region enter calendar-day groups. Print dates, Goodreads work publication dates, another language's release, and another marketplace's date cannot fill the gap. Show the source, region, language when known, and last successful check in details. Approximate dates occupy “Month announced” or “Date to be announced” groups, without invented day numbers.

A work may have several recordings or regional dates. Group confidently matched recordings under one work row, show the selected region's relevant date, and expose alternatives in book details. If recordings have different dates, retain those dates under their own recording choices. Ambiguous matches remain separate. A scheduled date is not proof of purchase, borrowing eligibility, or availability; release-day copy says “Scheduled for today” until the provider confirms it is available.

### Reminders and release-day presentation

Reminders are opt-in per title and tied to the chosen recording, region, and date. Following alone does not enable notifications. Offer “On release day” first, at a stated local daytime hour; any advance reminder is an explicit choice. Request Android notification permission only when enabling a reminder, with a useful in-app saved state if permission is denied. Ordinary date reminders do not need exact-alarm permission or a promise of midnight delivery.

The “Released today” sheet includes explicitly followed series/authors and individually awaited titles. Listened-author discovery alone may populate the agenda, but cannot trigger a surprise reveal. Establish a silent baseline on first setup, first follow import, and existing-library migration; only later newly eligible releases enter the sheet. Coalesce new relevant releases into one discreet sheet when the listener next opens Discover. Never interrupt playback, the player, a download decision, onboarding, or another modal. Show a short list, dismiss once, and leave all entries in the agenda. With permission and explicit reminder selection, coalesce same-day system notifications too. No full-screen alert, automatic download, or repeated popup for each edition.

Persist reminder identity and delivery acknowledgement locally. Deduplicate by work, selected recording, region, reminder kind, and effective date; do not rely on title strings. A refresh, app restart, source reinstall, or midnight boundary cannot produce the same alert twice. Reconcile changed provider IDs only with confident identity evidence.

If a date moves, update the agenda and pending reminder together. Show “Date changed” with the previous and new date in details. A date removed or reduced to a month suspends day reminders. A postponed title can alert once on its new confirmed release day; unchanged same-day editions cannot generate another alert. Do not replay old notifications after an offline period. Show newly discovered past releases in the agenda, and coalesce only a bounded, labelled catch-up sheet on the next eligible open.

Offline mode retains cached releases and saved reminders with the last checked time. A cached expected date never becomes verified availability merely because time passed. Source removal or market change suspends affected reminders and explains how to resolve them. Preserve the listener's choices so reconnecting does not silently subscribe them again. Handle local-time and timezone changes without duplicate delivery; dates remain the provider region's calendar dates.

## Profile listening activity

An existing library immediately gets “Finished in your library”, an undated snapshot of current finished flags, with manual and playback completion explained. It makes no claim about when books were finished. Profile gets a compact Listening section with “This week”, a period selector, and a link to History. Avoid a dashboard of streaks, badges, and estimates. The current history is a local journal capped at 2,000 events; it is not an accumulated listening-time ledger. Existing books have a finished flag without a completion timestamp or recorded listening total. Do not backfill either metric from that journal. History becomes the home for book sessions and existing seek, rewind, chapter, and sleep events; retain the player's direct history entry and return-to-position actions. Events for removed books may remain descriptive, but must not offer a broken playback or return action. Use a retained title snapshot or an honest unavailable-book label.

```text
Profile → Listening
This week       4 h 20 min listened
                1 book finished
                Since activity tracking began [date]
History → Date → Book / session → Events → Existing return-to-position action
```

Example numbers are layout fixtures, not measured user activity. “Listened” means wall-clock time during confirmed playback, including replay, excluding pause, buffering, seek jumps, and download/preparation time. Audio position advanced is a different quantity, especially at changed speed. Do not derive listening hours from current position or divide a whole session by its final speed. Track speed changes and monotonic intervals, persist bounded checkpoints, and stop at the last defensible observation after a crash. Sleep playback counts as playback time; the app cannot know whether the listener was awake.

“Books finished” counts unique confidently matched works completed during the selected period. Distinguish a manual “Marked read” event from reaching the recording end. A reread adds listening time and a history entry, not another unique work. Do not invent finish dates for imported or restored statuses. Uncertain legacy events remain useful in History but do not establish historical listening hours.

Use a visible tracking start date. Empty and older libraries say that prior listening time is unavailable. Period totals use defined local date boundaries and display the selected period. Changing timezone must not change total duration or duplicate sessions. Include a short metric explanation, clear activity-data controls, and a retention policy before shipping. Listening data stays local unless the listener explicitly exports it. Current portable backups exclude the action log; adding activity backup requires a versioned schema, stable session IDs, idempotent restore, and revised [library care](../development/library-care.md), not an implied promise of cross-device totals.

## Optional Similar books and tag exploration

Book details retains its cover, title, contributors, recording facts, and primary acquisition controls under DESIGN.md. A tappable series line opens the shared Series detail. Put Similar books and explicit tags below Play/Download and the recording comparison, without repeating Follow, read status, or acquisition controls nearby.

Keep these secondary to next listen, recording comparison, and release actions. Reuse Similar books in book details and Explore topics rather than add an independent discovery destination. Provider recommendations retain attribution and provider order; local recommendations retain a visible reason. A book recommendation does not claim an audiobook exists.

A compact “Explore these tags” row can open real provider topics. Use explicit observed tags, not descriptions presented as tags. Preserve the existing Your tags, Related tags, and Browse more distinctions, with source-specific counts and unsupported-topic states. For the screenshot-inspired view, use a mobile two-column cover wall with readable titles rather than hover-only information. Collapse confidently matched work duplicates before rendering. Each item exposes a real recommendation reason or explicit tag when available, without inventing a reason to fill space. Tapping opens normal book details: Play for usable saved audio, Find audio for unknown recordings, and the existing download choice for a known eligible offer. Back restores the exact selected book and scroll position. Review this optional wall against actual Kvekk full-screen layouts before adoption.

## Consolidation and design critique

| Observed risk | Proposed change | Benefit and verification |
|---|---|---|
| Different series entry points can hide reading order or state | One ordered Series detail and one read-selection sheet | Compare Library and Explore entry paths, then verify identical rows/status and correct Back restoration |
| Upcoming shelves and release popups can repeat editions | One agenda, one compact preview, and one coalesced sheet | Seed duplicate regions/recordings and confirm truthful dates with one eligible alert |
| Position and event logs can look like measured listening time | Profile metrics start only with confirmed session accounting | Run speed, seek, buffering, crash, and manual-read fixtures and reconcile the displayed totals |

Retain Series picks as an optional ranking tool, existing Library layouts, recording-specific facts, and player history controls. Remove duplicate series-detail variants, the old mixed release shelf after its agenda preview replaces it, and separate notification settings that disagree with a title's reminder state. No new social feed, gamified streak, generic calendar grid, or list-management feature is needed for this scope.

Follow [DESIGN.md](../../DESIGN.md). Use native typography, themes, touch targets, sheets, and safe insets. Keep one clear next action above the fold. Use text as well as color for Finished, In progress, and changed dates. Reminder bells use distinct shape and accessible state as specified above. TalkBack reads number, title, state, and action in a meaningful order. Long titles, translated dates, large fonts, RTL, switch access, reduced motion, and dark/OLED themes must remain usable. Announce asynchronous updates without moving focus. Sheet dismissal and system Back restore focus and scroll.

## Staged acceptance and verification

1. Establish identity and date contracts with trimmed fixtures. Cover mixed work/recording IDs, multiple authors, same names, duplicate numbering, missing sequence positions, extras, regional audio dates, print-only dates, and stale provider data. No UI stage proceeds with guessed identity or dates.
2. Ship the shared Series destination first. Exercise Library, Explore, Following, and book-details entry; Play/Find audio; read selection, cancellation, undo, and offline reopening. A fresh library has an honest empty state. An existing library preserves audio, positions, bookmarks, follows, and status across migration and read edits.
3. Add the agenda without reminders. Verify Upcoming/Released selection and ordering, unknown-date groups, region changes, offline/stale states, source removal, and back navigation into the exact recording. Bounded catalog coverage is visible and never labelled exhaustive. Inspect the featured near title and compact later cards together in complete-screen captures. Verify full portrait and square covers, missing artwork, long titles, translated dates, and equal optical weight for the exact date and relative time. A countdown alone, a faint date, or cropped cover lettering fails visual acceptance. Check scheduled-today, confirmed-available, and past-unconfirmed fixtures so date passage cannot invent availability.
4. Add opt-in reminders and the coalesced sheet. Verify that each eligible featured and later Upcoming card has title-and-arrow navigation and a separate bell immediately after the countdown on the date row, with no Details button. Verify title taps open the correct recording, bell taps preserve agenda position, and unset/set/edit/remove states match persisted choices. Inspect the 24dp glyph, 48dp targets, 8dp gap, and absence of overlap. Check title-specific TalkBack labels, selected state, separate actions, and meaningful reading order. Test denied/granted permission, app restart, repeated refresh, duplicate editions, postponement, removed dates, daylight-saving changes, timezone travel, offline catch-up, and playback/modal suppression. Assert persisted delivery outcomes, not just callback invocation. Physical-device checks cover delayed Android scheduling and notification taps.
5. Add Profile statistics only after session accounting is proved. Reconcile known wall time against speed changes, pause/buffering, seek/replay, sleep stop, crash recovery, midnight, manual completion, and restore. Verify fresh, upgraded, and imported libraries show the right tracking boundary. Define and test deletion and retention before enabling collection.
6. Reuse Similar books/tags only after the core paths pass. Verify provider absence, stale cache, no audiobook match, ambiguous identity, empty tags, and real topic links. Recommendation failures cannot block Play or Download.

For each stage, record the tested commit/artifact, focused domain checks, disposable-device interaction evidence, and complete-screen screenshots for fresh and populated libraries at normal text size under the repository verification policy. Specify resilient large-text layout, but do not run or capture enlarged-text states unless the user changes that policy. Include light, dark, and OLED states where affected, TalkBack focus/actions, and a critique/recheck under the [agent workflow](../development/agent-workflow.md#design-critique-and-visual-verification). Report functional, visual, and request-adherence verdicts separately. Fixture dates and sample metrics need visible labels. A proposal or wireflow is not rendered UI verification, and an emulator notification does not prove physical scheduling reliability.
