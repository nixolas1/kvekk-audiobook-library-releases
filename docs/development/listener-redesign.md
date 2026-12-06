# Listener redesign

## Design specification

The listening journey stays browse → compare recordings → download → play. Keep the current parchment/walnut identity, serif book titles and sans-serif controls. Covers provide the visual focus; secondary actions use labelled icons rather than unexplained symbols.

Palette: parchment #F6EBDD, walnut #241C17, ink #38281F, ember #9A4C1F, night accent #F1B278, OLED black #000000. The new Black appearance uses true black page, sheet and surface backgrounds with outlines for separation. Respect system insets, 48 dp touch targets, large font sizes, and existing light/dark modes.

### Book details

Use a full-height detail sheet with safe top inset, an explicit close control, and scroll gestures that cannot dismiss it. Give the header breathing room and a larger cover (roughly 120–144 dp). Title wraps naturally; author, narrator and series are direct browse links. Order: cover/title → local playback or finished state → compact source comparison → personal actions → automatically loaded next in series → description and library management.

Source rows show the source and known recording facts only. Omit unknown size, quality, price and narrator rather than creating empty facts. Additional facts can expand. Audible not owned: “Not in your Audible library” with a refresh icon, plus a store link; no “Paid title” sentence. Signed-out state remains truthful and offers sign-in. Every entry path searches installed sources automatically and merges matching recordings without copying recording-specific facts. Show loading, retry/partial failure and empty results honestly.

Libro.fm offers share one source card with an editions chooser when multiple recordings match. Selecting an edition changes the displayed recording facts and acquisition target; narrator, duration, size and price stay attached to that edition. Omit generic availability filler from comparison facts. Audible library checks use a refresh icon with an accessible name, while consequential ownership, release and error states remain explicit. Libro.fm also offers **Refresh Libro.fm library** when a recording is not owned, its access check fails, or its download needs the Libro.fm Files route. Refresh retries access without changing the selected edition or treating a store listing as ownership.

A matching borrowed Libby offer exposes **Manage loan** or **Manage loans** directly on its source card, including when audio is already downloaded. It opens the existing loan-management flow; a selected matching loan uses its normal card/library context. Downloaded audio retains its primary Play action. This control does not claim renewal or return succeeded before the provider responds.

Descriptions preserve publisher paragraph breaks from newly fetched HTML. The display also restores readable sentence-based paragraph spacing for long older flattened descriptions without rewriting their stored text or inventing missing content. Short summaries and existing paragraph structure remain intact.

Save, author/series follow, like, not-for-me, similar and series actions receive icons. Replace “More by this author” with the author link; narrator links browse that narrator. Load the next numbered series book automatically, avoiding finished library books. A known series with no result has a clear empty state. Existing library details omit the intrusive audio-file instructions; relinking is a contextual missing-audio action.

```
[Close]                 Book details
[ large cover ]  Title
                 Author link
                 Narrator link / Series link
[ Play / Continue ] or [Finished]
Sources       [searching…]
 Source   known facts       [action]
[Save] [Follow] [Like] [Not for me]
Next up in series   [cover + title + open]
Description / file and library management
```

### Series library

The Library header follows the supplied music-library reference: a left-aligned bold sans-serif title with Search and Library options on the right; one horizontally scrolling row of Books, Downloads, On device, Finished and Saved chips; then a quiet sort-label/dropdown on the left and the current shelf/list display icon on the right. Keep the app's parchment (#F6EBDD), walnut (#241C17), ink (#38281F), ember (#9A4C1F) and OLED black (#000000) palette. Book and series titles retain their serif typography. Chips use softly squared corners and filled surfaces, with a clear selected state and 48 dp touch targets. Search expands only when requested. Keep book counts subordinate to the sort control, without a second “Sorted by” sentence. Search, filter and display choices survive switching to Downloads and back.

Implementation: hoist search/filter state into the Library host, extract the top bar/chip/search UI into `LibraryHeader.kt`, and simplify the existing collection toolbar. Verify empty and seeded libraries, filters/search, downloads round trips, sort/display changes and enlarged text on the isolated QA package. Preserve the existing library actions and playback paths.

Keep series shelves compact: omit shelf counts and series subtitles, retain author text only for standalone books, and overlay saved/finished/missing-audio badges and Play on the cover. Keep cover dimensions and accessible touch targets while tightening heading/card spacing. A persistent display option switches List / Series. Series groups become labelled horizontal rows ordered by known series position; standalone books remain discoverable. Filters/search still work. Hold a book for finished/unread, delete downloaded files (keep entry/history and imported originals), and remove book. A series menu marks all finished/unread, deletes its downloaded files, or removes the whole series with a confirmation explaining that audio originals stay. Resolve mutations against current records and settle active downloads before removal.

### Now playing

A History button opens the current book's persistent timeline, newest first with an explicit Latest marker and a vertical rail. Each event uses an action title with muted local clock time and a trailing clock icon. Today needs no date; earlier dates appear once per day section. Omit the book title, explanatory header and remaining time. Show chapter numbers only when the chapter changes, with before → after; otherwise the contextual return button identifies the chapter. Position changes show before → signed amount → after, with the amount omitted if crossed file lengths are unknown. Buttons size to their content and retain 48 dp touch targets. Distinguish Skip back/forward, Chapter selected, Restored from history, generic Seek and automatic Chapter changed events. An explicit Return to button restores the captured pre-action file and position while preserving playing/paused state; older entries clearly offer their recorded position because no pre-action snapshot exists. Returning closes the history sheet, and its seek is itself recorded so it can be undone. Record meaningful events (play/resume, pause, seek, chapter change, finish); do not flood the log with position ticks. Retain history when audio is deleted.

Manual rewind defaults to 20 seconds; rewind and forward intervals are separately configurable. Resume rewind is based on pause duration, with editable thresholds/amounts and Off support. Initial enabled schedule: 10 s after 1 hour, 15 s after 4 hours, 20 s after 12 hours, 30 s after 24 hours. A short pause does not rewind. Explicit seeking/new selection clears stale pause state. Settings apply to on-screen and supported media-session skip controls.

At natural end of the final track, persist Finished and open book details once, with rating, delete downloaded files and next-in-series actions. Do not treat intermediate chapter ends, a manual pause, or restoring an old finished book as a new completion.

## Implementation plan and ownership

1. ChatGPT detail worker: shared detail presentation, source lookup/next-series loading, discovery actions, focused matching tests. Own DiscoverScreen/DiscoveryHome detail actions plus new focused detail files. Coordinator integrates library detail entry in App.kt.
2. ChatGPT playback worker: service event history, dynamic rewind and configurable seek preferences/UI, completion signal and tests. Own playback files, Player files, ResumeRewindSettings and new history/settings files. Coordinate any Room changes; do not edit App.kt or Preferences.kt.
3. Claude Code Sonnet: bounded OLED theme addition in Theme.kt and ThemeMode enum only. No other preference changes.
4. Coordinator: series library display/actions, App.kt integration, completion routing, shared data decisions, review, checks and release. No concurrent Gradle/device/release work by workers.
5. Integrate and inspect fresh/seeded QA installations under an isolated package. Run relevant JVM/instrumentation/lint/script checks, verify actual playback and safe upgrade, then bump version, build signed universal/arm64 artifacts, commit, push and publish a new immutable release through the existing tag workflow.

Acceptance follows the requirements above. Verification records must state exact artifacts and limitations; provider account access and real-phone gestures are not implied by deterministic tests.
