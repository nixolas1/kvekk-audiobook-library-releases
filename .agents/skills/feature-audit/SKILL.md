---
name: feature-audit
description: Post-implementation UI and logic audit for user-facing features before finalizing a PR or release. Catches wrong primary tap destinations, dead or no-op controls across modes, silent state mutations, missing obvious CTAs, cross-surface logic/copy mismatches, backwards sort or group headers, generic notifications, and layout issues at normal text size.
---

# Feature Audit (UI & Logic Verification Pass)

Run this audit on changed user-facing flows **after implementation and unit tests**, before finalizing a feature batch, marking a PR ready to merge, or cutting a release. Focus on real user-journey mistakes that compile cleanly and pass narrow unit tests yet feel broken or surprising on a phone.

## Scope

Inspect the actual changed files (`git diff origin/main..HEAD` plus any directly connected callers, screens, and shared helpers). Trace each tap, toggle, menu item, card, and notification end to end into the lambda wired by its parent screen — never assume a callback does the right thing from its parameter name.

## Seven-pass checklist

1. **Primary action & destination**
   - Every book, release, series, or item card opens **that item** (details or explicit target), never a generic tab/home page that discards the tapped item.
   - Secondary navigation (e.g., **See agenda**, **See all**) lives on a clearly labeled header action rather than hijacking the item tap or labeling a book row `"Explore"`.
   - When a card has both a primary action and a quick-play icon (e.g., Continue listening, Next up), tapping the card body opens details while the trailing Play button plays directly (and hero/summary cards are tappable, not dead containers around a tiny button).
   - Check that every entry point (Library, Home, Discover, Agenda, Series, Downloads, notification deep link) lands on the expected screen and preserves Back navigation.

2. **Dead, shadowed, or misleading controls across modes**
   - Check every toolbar button, sort/display menu item, chip, and checkmark across **every mode** (e.g., `HOME`, `SERIES`, `LIST`, `BOOKSHELF`, empty vs populated).
   - Verify no menu option silently updates a flag hidden behind another active mode, and no checkmark claims an option is active when another view overrides it.
   - Confirm long-press/overflow menus match adjacent screens and offer an obvious recovery path when state changes.

3. **Create, mutate, and toggle feedback loops + CTA discoverability**
   - Creating an item **inside** a selection modal (e.g., **+ New list** inside **Add to list**) auto-selects the newly created item when it appears.
   - Toggling subscriptions, alerts, reminders, or follow bells gives immediate visible confirmation (toast or inline feedback) and unmistakable active/inactive state (`primary` tint vs muted) — including when permissions are denied or auto-follow side effects occur.
   - If backend capability unlocks a user action (e.g., play-while-converting, retry, resume, open external fallback), expose a clear primary CTA right where the listener is already looking rather than hiding it behind another tab or menu.

4. **Cross-surface logic & copy consistency**
   - Reuse the same pure predicate across surfaces that share a concept (e.g., `isRecentRelease`, `hasAudio`, `isMetadataCatalogSource`, `libraryHeaderCountLabel`) so one screen never calls an unconfirmed release `"Released today"` while another keeps it under **Upcoming** as `"Scheduled for today"`.
   - Check counts, labels, badges, and empty states agree between headers, cards, sheets, and filters.

5. **Sorting, grouping, temporal direction, and push copy**
   - Verify dropdowns, month/date filters, and section headers match the tab's sort direction (e.g., no `"Later · <Month>"` leftover on a newest-first past-releases tab; past tabs sort months descending, upcoming ascending).
   - Verify push/local notification titles and bodies carry real context (book title, author/date for 1 item; preview titles + remaining count for multiple) rather than generic singular boilerplate.
   - Check deep links for both single-item and multi-item notifications.

6. **Visual, layout, and theme sanity (normal text size)**
   - Inspect rendered states at normal text size (`font_scale=1.0`, matching repo policy — never invent font-scale matrices) on the affected screens across relevant light/dark themes.
   - Check alignment, touch targets (≥48dp), wrapping/orphan dates, truncation, contrast for active vs inactive icons/pills, and that new CTAs fit cleanly without clipping or crowding.

7. **Report format (concrete, zero filler)**
   Return findings grouped under three headings:
   - **High-impact (broken or surprising behavior):** wrong destinations, dead controls, missing obvious CTAs, lost user selections, cross-surface truth mismatches.
   - **Medium / polish:** backwards sorts/headers, silent toggles, low-contrast active icons, generic push copy, non-tappable hero cards.
   - **Checked and clean:** short bullet list naming flows actually traced and verified clean.

   For each finding, cite exact `file:line`, explain what the listener experiences, and propose the smallest concrete fix. Do not invent hypothetical nits just to fill a quota. When authorized to fix findings, pair each behavior fix with a focused unit or Compose test covering the failure mode.
