# Review round 2026-11-08: design and implementation plan

Status: **implemented, with chapter-stop and assisted local-playback checks passed; ordinary Libby download/local playback passed; final release gate forthcoming.** See the [8–9 November verification record](verification-2026-11-09-listener-review.md) for artifact-scoped results and the assisted Libby investigation. The developer reviewed 28 device screenshots (19 marks) on 8 Nov 2026. This plan answers that review and includes two Fable review passes (see [review log](#review-log)). Base commit: `e9ba421`.
Scope: Android first. The shared-core change (C1/C3 logic) also gets an [iOS parity backlog](ios-parity-backlog.md) entry. All of it ships as one batch; there is no release without authorization.
Paths are relative to `app/src/main/java/app/mybooks/` unless they start with `shared-core/` or `docs/`.

Initial findings at the base commit (historical, before implementation):

- **AudiobookBay searches the subtitle.** `detailSearchTitle()` (`shared-core/.../DetailOfferMatching.kt`) strips the series name and the volume. "1% Lifesteal, Volume 4: A LitRPG Adventure" therefore becomes "A LitRPG Adventure".
- **Shelf gap (U2).** Square covers sit at the top of a fixed 176dp box (`ui/LibraryScreen.kt`, shelf cell). The fixed height is intentional: it stops the lazy row from remeasuring as covers scroll into view.
- **Libby "Generate a new code first" (Gro4): still a hypothesis.** `LibbyClient` is an app singleton and the code on screen is plain `remember` state. Process death would therefore clear both. The paths that clear `pendingPairing` while the code stays visible are:
  - `completePairing`'s expiry/mismatch branch. Its `status.optString("code", …) != pending.code` check can fire on a harmless response shape.
  - Disconnect.

  The 403 (Gro3) needs a live trace.
- **Sleep-timer pauses are already in history.** `AudioService` records "Stopped by sleep timer". The sheet slider uses `SleepDurationChoices`, not a preset list.
- **Audiobookshelf re-sends are blocked.** `AudiobookshelfRepository.upload` refuses another upload once the book has an accepted or uncertain receipt. The client also discards the upload response.
- **WorkManager isn't a dependency.** `downloads/TransferService` is the existing foreground transfer service, driven by `TransferKind`.
- **Loudness applies to the phone speaker only** (`SoundSettings.forOutput`).

---

## Part 1 · Design plan

Keep the incumbent look ([DESIGN.md](../../DESIGN.md)): parchment, walnut and OLED themes, burnt-orange actions, serif titles. Use Material roles and 48dp targets. Verify at normal text size only.

The following apply to every item:

- Check muted text and faint marks for contrast in dark and OLED.
- Show each status once per screen.
- Never claim a state the app hasn't confirmed.

### A. Player

- **A1 Audio output sheet (G1, G2).** The original system-picker-only proposal was revised after source comparison and developer feedback. The implemented sheet lists available local media ports, requests the selected port and confirms the active route from the actual AudioTrack. Keep the system picker/settings fallback, Cast receivers and blocked-Cast messages. The original tonal-row sketch below records the earlier design:
  1. A status row: "Playing on · Nicolas's Buds FE ✓", with an icon for the output type.
  2. "Change output": opens the system output switcher, or Bluetooth settings.
  3. Cast receivers, each one tappable. The connected receiver gets a volume row.

  Leave out the audio-pipeline row; the developer excluded only that. On the player, replace the Cast icon with a speaker or headphones glyph for the active output type. Don't put a label under that one icon, because it breaks the toolbar's rhythm; the device name goes in A2's line. Keep the blocked-cast messages.
  ```
  Audio output
  [🎧] Playing on Nicolas's Buds FE      ✓
  [⇄ ] Change output                     ›
  Cast
  [⌁ ] Living room speaker
  ```
- **A2 "Playing from" (U5).** One muted, single-line text with an ellipsis, under the drag handle. Include the device name when the output isn't the phone ("… · on Buds FE").
  - "Downloaded · on this phone"
  - "Audible download · protected"
  - "Streaming · MyAudiobooks"
  - "Libby loan · Deichman · due in 4 days". Libby loans are downloaded, not streamed, and the due date is what matters (U10).
- **A3 End-of-chapter sleep (U9).** Preserve the incumbent slider and controls. Add one simple “End of chapter” text action below the duration labels and before Start timer, with a selected check. No Custom chip or added helper copy. The minutes are the chapter's remaining time divided by speed. Hide the chip for books without chapters. The player's sleep chip keeps its countdown: "End of chapter · 16 min".
- **A4 Where the sleep timer last ran (U14).** Fade the played scrubber stroke progressively across the saved timer interval, with no blur, glow, effect outside that interval or extra chip under it; the player is already dense. Put the action "Back to where the timer started" in the Sleep sheet and on the matching history entry, which already logs "Stopped by sleep timer". The scrubber shows the current chapter, so a band that crosses into another chapter is clipped to the visible chapter. Only confirmed timer pauses create the saved interval. Add 6 physical pixels below the scrubber in every state. It clears after a seek past it, at the end of the chapter, or after 36 h.
  ```
  chapter scrubber:  ━━━━━━━━▓▓▓▓▓▓▓▌────
                             └ timer ran ┘
  Sleep sheet:  [↺ Back to where the timer started · 10:03]
  ```
- **A5 Remember options per output (U11).** Output memory also covers pitch. The label becomes "Remember EQ, balance and pitch per output". Loudness stays out of it, because it applies to the phone speaker only. The help text lists exactly what is remembered.

### B. Library

- **B1 Continue listening (U10).** Show a compact strip pinned to the top of Library › Books. Its header is "Continue listening"; it holds 4–5 covers of the *other* books in progress, each with a progress bar, and "See all →", which switches to the Recently played sort. The mini player already shows the current book, so the strip leaves it out.
  - The strip is hidden while sorting by Recently played, during a library search, and when no other book is in progress.
  - With only one other book in progress, it shows a single cover with no scroll affordance.
  ```
  Continue listening                 See all →
  [c▂][c▂][c▂][c▂][c▂]
  ```
- **B2 Remaining time and status (U8).** Each cover carries the full-book progress bar from the player. A finished book shows a full bar and a check badge, with no extra "Finished" text. A book in progress shows a partial bar, and the author line becomes "Author · 6 h left". An unstarted book gets nothing extra. Series shelf cells, which show no author (U8), put "6 h left" in that line instead. There is no third text line.
- **B3 Shelf spacing (U2).** Keep the fixed outer cell height, which prevents remeasuring. Inside it, place the cover at its natural size with the title 6dp below and the author directly under the title, and let any spare height fall below the text. Series stacks are unchanged.
- **B4 Compact list rows (U15).** Order: cover · text · ▶ · ⋮. Compact without dropping information, using three text lines in about 88dp: title (1–2 lines, serif), author, then "6 h left · 820 MB", or "Finished", "Saved for later" or "Audio missing". Keep these status words, because they are the only warning about missing audio. Use a 64dp cover with the B2 bar, and test long titles. Build this as a new library-only row; the shared `BookRow` in `App.kt` stays as it is.
- **B5 Sorting (U16).** Move sorting into a sheet instead of a 12-row dropdown. The sheet has one row per criterion: Recently played, Newest added, Release date, Length, Title, Author, Narrator, Size. The selected row has a ↑↓ direction toggle with a plain label, such as "New → old" or "A–Z". Keep the name "Recently played": only playback counts, so "Recent activity" would claim more than it measures.
- **B6 Lists (U17).** Backlog only: add an entry in [future plans](../future-plans/README.md).

### C. Discover and sources

- **C1 Source search string (AudiobookBay).** Change the query only when the remaining core is a generic subtitle, such as "A LitRPG Adventure" or "A Shapeshifter LitRPG". In that case, search the title before the colon ("1% Lifesteal, Volume 4"). Existing behaviour stays: "Murderbot Diaries Book 6: Fugitive Telemetry" still searches "Fugitive Telemetry". Change `detailSearchTitle` only. `decode` and `sameDetailWork` are unchanged.
- **C2 Search mode (U18).** Once a query is submitted, the Discover header collapses into a top bar: ← back, the query, ✕.
  - Hidden: the title, the For you / Following / Explore tabs, "Browse topics and series", and "Results for …".
  - The source chips stay, and sort is a pinned trailing chip that never scrolls away.
  - Back, system Back and tab reselect all leave search mode and restore the earlier Explore state.
  - Source failures ("Audiobookshelf: Source unavailable") show as one muted line under the chips.
  - Define the loading and zero-result states.
  - Check landscape.

  When the best hit is a series, a series card comes first: cover strip, "Faceless Hunter · 3 books", and Follow as its only button. Tapping the card opens the series. The card replaces the small "Browse … series" chip.
  ```
  ← faceless hunter                       ✕
  [All sources][Audible][ABB]…    [Best match ▾]
  ┌ [c][c][c]  Faceless Hunter · 3 books  [Follow] ┐
  results…
  ```
- **C3 Series variants (U13).** Group editions by series position and keep position order. Each group shows its best edition: a real cover first, then full metadata, then the newest release. A "2 editions" link with a 48dp target expands the others. Foreign-language editions stay in their position with a language chip ("Deutsch"), so #1 doesn't drop out of order. Recording facts stay with their own edition.
- **C4 Sources screen buttons (U12).** Answer to the question: a card gets one inline primary action only when its source is switched on but can't work yet. Libby is the only such source today, which is why only it has a button.
  - **Goodreads** gets "Sign in", and its subtitle states the capability ("Syncs ratings and shelves") so the button isn't repeated in text.
  - **Signed-out Audible** gets "Sign in".
  - **AudiobookBay** gets nothing, because its sign-in is optional; connected sources get nothing either.
  - **Libby** loses its button once connected.

  Subtitles follow DESIGN.md: they state the source's capability or its connected state.
- **C5 Audible card (U1).** When the main action is "Open on Audible", remove the trailing external-link icon and let the button fill the width. Keep the refresh action.

### D. Audiobookshelf upload

Copy rule: say "Sent", not "On", until an Audiobookshelf item id confirms the book exists on the server.

- **D1 Downloads row after an upload (U6).** Show one status line per state:
  - **accepted:** "✓ Sent to MyAudiobooks · Open library ↗". Once the item is known, it becomes "On MyAudiobooks · Open ↗".
  - **uncertain:** "⚠ MyAudiobooks didn't confirm the upload · Check server ↗".
  - **not sent:** no inline UI; "Send to Audiobookshelf" sits in ⋮.

  There is no "Send again" or "Retry" while a receipt exists, because Kvekk blocks re-sends to avoid replacing files. ⋮ offers "Open on server" instead.
  ```
  The Gift of Loot                        ( ▶ ) ⋮
  Ready to play · 820 MB on device
  ✓ Sent to MyAudiobooks · Open library ↗
  ```
- **D2 Book menu (Gr1).** Remove the "Keep your library and audio files separate." header and the inline status card. "Send to Audiobookshelf" becomes a normal row with an icon and subtitle, like Change cover art. When a receipt exists, it reads "Sent to MyAudiobooks · Open".
- **D3 Upload screen with background upload (Gr2).** A full screen titled "Send to Audiobookshelf", with back navigation. It contains:
  - the destination library picker;
  - the file list with sizes and the total;
  - Kvekk's real rule: "Kvekk won't send a book again once the server has it; same-name files in the destination folder are replaced";
  - the primary action, "Upload 1 file · 820 MB".

  "Keep this screen open" goes. States:
  - **Uploading:** per-file and total progress, plus "You can leave this screen". A notification shows progress and offers Cancel.
  - **Done:** "Sent. Audiobookshelf adds it after its next scan." plus "Open library ↗".
  - **Failed:** the reason and Retry. A blocked duplicate shows "Open on server" rather than Retry.
- **D4 Book details (U7).** Remove the loose "Audiobookshelf" button. Nothing goes between the facts and the acquisition area, so the metadata rule's 40dp separation and centered rows are preserved; see the [book-detail surface brief](../../.impeccable/surfaces/app-src-main-java-app-mybooks-ui-bookdetails-kt.md). Upload status is an Audiobookshelf row in the Sources section, styled like the U1 card: "Sent to MyAudiobooks · Open library ↗". Sending lives in the ⋮ menu beside "Added to library" and opens D3. The status appears once on this screen.

### E. Libby

- **E1 Library card (Gro1 ①).** One compact row: 40dp logo, library name, and "Change library" trailing. Padding is 12dp.
- **E2 Spacing (Gro1 ②).** The website, setup-guide and Browse rows share a 56dp minimum height, the same dividers and a consistent subtitle rule. Remove the empty band under "Where to enter the code" and use the 16dp section gap between sections.
- **E3 Copy code (Gro2), initial design superseded.** The original code-box/copy proposal applied to codes generated by Kvekk. After the live `POST chip/clone` 403, the implemented reverse flow instead accepts the eight-digit code shown in Libby. There is no Kvekk-generated code box or copy action.
- **E4 Connection (Gro3, Gro4), initial reset design superseded.** The original “Generate setup code” reset proposal belonged to the outgoing-code flow. The implemented screen accepts Libby's code and submits `POST chip/clone/code`, with plain-language errors and no persisted pairing code. Live connection and sync through that reverse flow succeeded. Direct loan authorization still returned `403 missing_chip`; download verification has its own assisted-versus-normal scope in I1 and the verification record.

### F. About & Help (U3)

Same content, regrouped:

- a header with the frog, the app name and the version;
- the one-sentence description under the header;
- icon rows:
  - Check for updates, with the subtitle "From GitHub; Android asks before installing";
  - Run welcome setup;
  - App license ›, with the license text behind it;
  - Third-party notices ›.

The loose orange text buttons become rows.

```
[frog]  Kvekk Audiobook Library
        Version 2026.11.04 (81)
Browse, compare, download and play audiobooks. Your library and
listening progress live on this phone.
───────────────
[⟳] Check for updates   From GitHub; Android asks before installing
[✦] Run welcome setup
[§] App license          PolyForm Noncommercial 1.0.0          ›
[⧉] Third-party notices                                       ›
```

### Render before implementing

These three are unclear enough to need rendered mocks, and the developer's choice, before their workers start:

- **A4:** the band and the placement of the action on the dense player.
- **B1:** what the strip shows once the mini player and Recently played are accounted for.
- **C2:** the search bar, the reach of the chips and sort, and the series card.

---

## Part 2 · Implementation plan

### Investigations first

- **I1 Libby pairing and loan download.** The outgoing-code design was superseded. The developer confirmed the official Copy To Another Device → Connect Sonos setup; Kvekk accepts that code with visible numeric entry. Connection and sync succeeded, while direct loan opening returned `403 missing_chip`. Same-chip recovery and explicit official-browser preparation were implemented. The assisted result reached Ready and played locally. The ordinary browser path passed all-part validation on `fd49119`; it reached Ready and passed newest-file local playback in the [verification record](verification-2026-11-09-listener-review.md#libby-verified-steps-and-assisted-transfer). Pairing codes remain transient and are never persisted.
- **I2 Audiobookshelf item link.** Capture the upload response, which the client currently discards, and check for an item id. Without one, the link opens the library and the copy says "Sent".

### Contracts the coordinator settles before workers start

1. **Sort model (B5).** Each sort has a criterion and a direction. The persisted preference maps the old enum names to their old meaning through a name map, not extra enum entries: `LibraryScreen` iterates `entries`, and the preference falls back to ADDED. An upgrade keeps the chosen sort.
2. **Sleep (A3, A4).**
   - The target is either `Minutes(n)` or `ChapterEnd(positionMs)`. Chapter end is position-based: `AudioService` owns the chapters and arms the controller.
   - Chapter end must still set `pauseReason.expiring`, so history and A4 register a timer pause.
   - Snooze extends to the next chapter end.
   - `LastSleepSession(bookId, startMs, endMs, endedAt)` is persisted. After a snooze chain, `startMs` is the first start.
   - The `SleepSheet` signature keeps defaults, so `Player.kt` compiles before W7 starts.
3. **Upload job (D).** Add `TransferKind.UPLOAD` to the existing `TransferService`/`DownloadCoordinator` foreground pipeline, with no WorkManager dependency. The job is a durable record of book, library, files, state, bytes, and item id or library URL. Receipt states are `accepted`, `uncertain`, `failed` and `blocked-duplicate`.
4. **Playback origin (A2).** A pure function over `Book.sourceId`, `acquisitionKind`, `tracks` and the Libby loan due date. No offer exists at playback time.
5. **Output (A1, A2).** Read the active route from `SoundSettingsStore.output`; don't widen `CastUiState`. The Cast list keeps its current state source.
6. **Shared components (phase 1, coordinator).** Extract `BookProgressBar`, currently private in `ui/Player.kt`, into a shared file, so W5 can use it before W7 starts.

### Workers

Workers split by the files they own. The coordinator owns `ui/App.kt` (navigation, the `bookActions` slot, the D2 menu wiring) and the extractions in contract 6.

| Worker | Items | Owns | Depends on |
|---|---|---|---|
| W0 build/device owner (sole) | before/after captures, live Libby trace with the developer, all Gradle, emulator and instrumented tests | none (`scripts/ui_design_check.py`, Argent) | W1 instrumentation for the trace |
| W1 Libby | I1, E1–E4 | `sources/libby/LibbyClient.kt`, `ui/LibbyAccountSheet.kt`, `LibbyTransportFixtureTest.kt` | trace |
| W2 Search logic | C1, C3 grouping | `shared-core/.../DetailOfferMatching.kt` (plus grouping), its tests, the iOS parity entry | none |
| W3 Discover and sources UI | C2, C3 UI, C4, C5 | `ui/DiscoverScreen.kt`, `ui/ExploreSearchSession.kt`, series sheet (`ui/SeriesPicksScreen.kt` / `ui/RelatedBooksSheet.kt`), `ui/SourcesScreen.kt`, `ui/BookDetailSourceCard.kt` | W2, C2 mock |
| W4 Audiobookshelf upload | D1–D4, I2 | `ui/AudiobookshelfUploadAction.kt`, new upload screen, `ui/DownloadsScreen.kt`, `downloads/TransferModels.kt` / `TransferService.kt` / `DownloadCoordinator.kt` (UPLOAD kind only), `sources/audiobookshelf/AudiobookshelfRepository.kt` / `AudiobookshelfClient.kt` (response capture, states), and the D4 lines in `ui/BookDetails.kt` | contract 3 |
| W5 Library | B1–B5, D2 menu body | `ui/LibraryScreen.kt`, `ui/LibraryShelves.kt`, `ui/LibraryHeader.kt`, `ui/LibraryProjection.kt`, `data/LibraryOrdering.kt`, the new library row, and their tests | contracts 1 and 6, B1 mock |
| W6 Playback logic | A3, A4 data, A5 | `playback/SleepController.kt`, `playback/AudioService.kt` (sleep arming only), `playback/SoundSettings.kt`, `playback/EqualizerOutput.kt`, `ui/PlayerSettingsSheets.kt`, `ui/SoundControls.kt`, JVM tests | contract 2 |
| W7 Player surface | A1, A2, A4 UI | `ui/Player.kt`, `ui/CastControl.kt`, `ui/PlayerTimes.kt` / `ui/ChapterProgress.kt`, `ui/ListeningHistorySheet.kt` (A4 action) | W6, contracts 4–5, A4 mock |
| W8 About and backlog | F, B6 | `ui/AboutHelpScreen.kt`, `docs/future-plans/README.md` | none |
| W9 Design critique (read-only) | one fresh-eye critique of the after captures | none | W0 captures |

Phases:

1. **Phase 0.** Settle the contracts and extract shared components. Render the A4, B1 and C2 mocks under `.washi/mocks/` for the developer. W0 takes before captures.
2. **Phase 1.** W1 (instrumentation first), W2, W4, W5, W6 and W8 work in parallel. The live Libby trace runs when the developer is available.
3. **Phase 2.** W3 and W7, plus the W1 fix.
4. **Phase 3.**
   - The coordinator integrates `App.kt`.
   - W0 runs one build, the unit tests, `connectedDebugAndroidTest` for the touched instrumented suites (isolated QA package), and lint, then takes after captures.
   - W9 critiques, followed by at most one correction round and a recheck.
   - Run `/code-review`, then land.

### Skills

- **Coordinator:** `washi:washi-way`, `impeccable` context once per session, and `code-review` at the end.
- **UI workers:** `impeccable`:
  - `layout` for B3, B4, E1, E2 and F;
  - `clarify` for A2, C4, D1–D3 and E4 copy;
  - `shape` or `critique` for A1, B1, C2 and D3.

  Use the repository `unslop` skill (light polish) for D1, D2 and F.
- **W0:** `argent-android-emulator-setup`, `argent-device-interact`, `argent-screenshot-diff`, and `argent-screen-recording` for the A4 and D3 proofs.
- **W9:** `impeccable` `critique`, on the supplied screenshots only.
- **Not needed:** React Native and Metro skills, dataviz, Figma.

### Checks

These follow the [change-to-check matrix](agent-workflow.md#builds-and-verification).

- **C1, C3.** `DetailOfferMatchingTest` keeps the Murderbot "Fugitive Telemetry" expectation. Add cases:
  - "<Series>, Volume N: <generic subtitle>";
  - duplicate editions;
  - a foreign-language edition at its position.

  Also run the shared-core gate on the iOS consumer, or report it as missing.
- **B5.** Ordering tests, plus an upgrade case: every old saved name gives the same sort.
- **B1–B4.** `ListenerRedesignTest` and `LibraryHeaderTest` are instrumented (`app/src/androidTest`), so W0 runs them on the isolated QA package. Cover an empty library, one other book in progress, finished books, missing audio, and long titles.
- **A3–A5.** JVM tests:
  - chapter end at 1× and 1.5×;
  - a book with no chapters;
  - a timer pause writes the session and history; a manual pause does neither;
  - a snooze chain;
  - expiry;
  - per-output pitch restore, with loudness unaffected off the speaker.

  Then real Media3 playback on the emulator.
- **D.** Unit tests for the UPLOAD transfer kind and receipt states, including a persisted `uncertain` receipt after a restart. On device: start an upload, leave the screen, and see the notification progress and complete.
- **Libby.** `LibbyTransportFixtureTest` for the tightened mismatch check, the reset path and the error mapping. One live pairing with the developer, reported separately.
- **Visual.** Full-screen after captures in light, dark and OLED for every changed screen, shown inline at handoff. Include long titles where the item mentions them. Give separate functional, visual and request-adherence verdicts.

### Settled decisions and verification limits

1. **Worker model.** GPT-6.1 Sol workers, as required by `AGENTS.md`.
2. **Libby pairing direction.** Live connection and loan sync succeeded using the user-confirmed Connect Sonos code route. Direct loan authorization remains rejected; assisted acquisition does not establish the normal browser path. See the dated evidence.
3. **Speed per output.** The plan keeps speed global.
4. **Continue listening scope.** The plan shows it on the Books tab only.

## Review log

Two Fable review passes on 2026-11-08: a technical pass (coverage, root causes, feasibility, ownership, checks) and a UI/design pass. Both are folded into this document.

- **Technical pass.** Changed:
  - the Gro4 explanation and the I1 order;
  - the C1 trigger;
  - file ownership: `App.kt` rows, `BookProgressBar`, `CastSupport`, `sources/audiobookshelf`;
  - uploads now use the existing `TransferService`;
  - the sort aliases and A5's scope;
  - instrumented-test ownership.
- **Design pass.** Changed:
  - A1–A4: honest output rows, accurate "Playing from" copy, a chip above the slider, the action moved off the player;
  - B1–B5: no triple display of the current book, one status per cover, information kept in rows, a sort sheet;
  - C2–C4: pinned sort, one action on the series card, language chips, capability subtitles;
  - D1–D4: "Sent" before "On", no Retry against the re-send block, status in the Sources section;
  - E2–E3 and F details;
  - the three mocks to render first.

## Implementation and handoff status

The review implementation landed in `d1cf3e1`, followed by timing, refusal handling, browser preparation and developer-feedback changes through `469dd59`. The readiness correction passed two real chapter-stop runs. Normal browser publication reached Ready. Newest-file playback passed. The final release gate is forthcoming. B6 is backlog only. The developer approved the Continue listening direction, chose a played-stroke opacity fade without blur, requested a simple End of chapter action, and later clarified that each theme does not need a screenshot. The revised six UI notes and artifact-scoped outcomes have one home in the [verification record](verification-2026-11-09-listener-review.md). No release or production website deployment is recorded for this batch.
