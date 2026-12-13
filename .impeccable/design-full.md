---
name: Kvekk native interface
description: A personal listening room and working bookshelf.
colors:
  light-primary: "#9A4C1F"
  light-on-primary: "#FFF8EF"
  light-background: "#F6EBDD"
  light-surface: "#FFF8EF"
  light-ink: "#38281F"
  light-muted: "#715B4C"
  light-outline: "#8C7461"
  dark-primary: "#F1B278"
  dark-on-primary: "#40220F"
  dark-background: "#241C17"
  dark-surface: "#241C17"
  dark-ink: "#F2E4D2"
  dark-muted: "#C8AF98"
  dark-outline: "#9C8170"
  oled-background: "#000000"
spacing:
  metadata-label-value: "4dp"
  related-control: "8dp"
  row-gap: "12dp"
  section-gap: "16dp"
  page-inset: "24dp"
  metadata-download-separation: "40dp"
  detail-cover-title: "24dp"
  detail-title-contributors: "24dp"
  detail-contributors-facts: "24dp"
  detail-download-button-height: "48dp"
  detail-save-separation: "8dp"
  download-choice-separation: "8dp"
  playback-insight-separation: "24dp"
---

## Overview

**Creative North Star: "A personal listening room and working bookshelf"**

Preserve the native Android interface: warm parchment by day, walnut at night, pure black for OLED, with burnt-orange actions. This records the incumbent interface, not a redesign brief. The Impeccable sidecar records extracted color roles; its component preview list is empty because native Compose has no truthful HTML/CSS preview. Render native examples through the repository harness. Android Compose `Theme.kt` remains the executable token authority; use Material color roles in components. Native iOS follows its own platform conventions and the parity backlog.

**Key Characteristics:**
- Comfortable reading, compact controls and truthful recording comparisons.
- Cover artwork and listening controls provide character; utility screens stay practical.
- Refinement changes the requested detail while preserving established composition.

## Product philosophy

Keep Kvekk simple and native. Providers share the listener's existing flows instead of introducing separate ways to find, save or play books.

- **Library and Explore find books.** Recording details show the available action for that edition and account. Confirmed access can offer Download; unknown access stays a check or sign-in action. A product page alone does not establish ownership.
- **Sources manages connections and existing account books.** Keep sign-in, sync, disconnect and an account's existing shelf here. Do not add a second search/browse destination, export setup or manual delivery-link form.
- **One download workflow.** Use the normal Downloads queue, the shared audiobook destination and its per-book folders. Attach completed audio to the intended saved record and show Play when ready. Keep progress, cancellation and retry in Downloads; do not require a later folder import for a provider download.
- **Reuse native controls.** Kobo connection setup follows the Libby pattern and shares `SourceConnectionComponents.kt` rows and steps. Use chevrons for navigation and accordion disclosure, and action icons for Download and Play. Preserve familiar spacing and avoid extra provider-specific settings.
- **Stable source order.** Default to Audible, AudiobookBay, Audiobookshelf, Libby, Hoopla, Downpour, Kobo, Libro.fm and LibriVox, in that order. Other sources follow. A saved source-order preference applies across Sources presentation variants, Explore filters and recording offers; reset restores the default without changing discovery switches or accounts.

## Colors

The frontmatter extracts primary, background, foreground and outline roles from `app/src/main/java/app/mybooks/ui/Theme.kt`. Use its complete Material schemes for containers, secondary/tertiary roles, errors and inverse surfaces. OLED uses dark-theme foreground/action colors with black surfaces and transparent surface tint. Do not approximate dark mode by inverting light colors.

## Typography

Use the existing Material 3 type roles and system sans serif for controls, metadata and body text. Book titles use the platform serif with the existing headline role; onboarding has its own established display treatment. Keep title prominence distinct from compact metadata and action labels. Do not turn a download size into another headline.

## Layout

Page content commonly uses the page inset token. Group related controls tightly and separate sections intentionally. Read long copy from the leading edge; alignment is scoped to the component, never a global command to left-align every surface.

**The Book Metadata Rule.** Book details retain centered cover/title, two equal contributor cells (By / Narrated by when present), then three equal fact cells (Length / Released / Audible rating when available). Labels share their row's top baseline; values stay centered beneath their own labels with the metadata label/value gap. Unknown cells are omitted rather than fabricated. Preserve independent contributor browse actions and natural wrapping for long names. The metadata-to-download section separation is the larger spacing token; it must not be achieved by bloating label/value gaps. Cover-to-title, title-to-contributors and contributor-to-facts use their scoped detail spacing tokens.

See the [book-detail surface brief](.impeccable/surfaces/app-src-main-java-app-mybooks-ui-bookdetails-kt.md) and [reference provenance](docs/design/reference/README.md) for scoped evidence. Screenshots illustrate agreed layout, not blanket approval of every pixel.

## Elevation & Depth

Use Material sheets, dialogs and tonal containers. OLED surfaces remain black. Dividers and outlines distinguish utility rows without turning every item into a dashboard card. Retain native system bars, Back behavior and sheet dismissal.

## Shapes

Use existing Material buttons, chips, switches and sheet shapes. Cover art preserves its natural square/portrait proportions and established clipping. Do not introduce a new corner vocabulary during a narrow refinement.

## Components

- **Book-detail dismissal:** retain the native drag handle, swipe dismissal and system Back; there is no visible Book details header or X control.
- **Download choices:** show HQ and M4B once in the book's primary acquisition area; sizes belong in their respective action labels. Give each acquisition group one provider-specific heading. Use a filled primary and borderless secondary format action, both full width with the same 48dp minimum height as Add to library. Keep 8dp between choices. Show one question-circle “About file types and DRM” disclosure below the choices, with format consequences inside rather than inline helpers or a Preferred label. Separate the save action by 8dp. Unsaved catalog details use filled Add to library; both saved catalog and Library details use a readable tonal Added to library status with bookmark/check icon. Keep it non-mutating, with the existing book-actions menu beside it in Library details. The saved row uses the trailing 24dp page inset for half of the 48dp overflow touch target, aligns its dots with the content edge, and gives the remaining width to the saved status without overlapping targets. Center the complete personal rating row; its feedback affects local discovery. The lower source section compares recordings and links outward without repeating the same primary action pair.
- **Metadata:** centered rows above apply specifically to book details; list rows and recovery explanations retain their native leading alignment.
- **Backup and recovery:** save/restore are primary. Put uncommon recovery rules behind a named disclosure; explain folder reconnection when relevant.
- **Sources:** concise capability or connected-state subtitles; a discovery switch does not remove accounts, books or downloads.
- **Enjoyed-book insight:** place the support section beneath Listen again. `BookDetailSpacing.playbackToEnjoyedInsight` sets 24dp from the button's bottom to the heart badge's top layout edge. The 26dp badge includes its 4dp icon inset. The outline starts 13dp below the badge's top. Group playback and insight without a parent arrangement gap. Apply the boundary gap once, only when the insight is eligible. Hidden insights emit no padding or spacer. Use the small muted pretitle “Enjoyed this book?” above the larger “Buy a copy to support the author” heading. The existing [book-detail surface brief](.impeccable/surfaces/app-src-main-java-app-mybooks-ui-bookdetails-kt.md) remains the broader composition reference.
- **Related controls and separate sections:** use the compact related-control gap within a task; use a semantic section gap between distinct purposes. Do not stack a parent's arrangement gap with a child's section margin. Measure from actual component bounds, keeping decorative icon insets and border offsets separate from the section gap.
- **Touch and spacing:** preserve native target sizes and system insets. Visible glyph bounds are not the same as touch-target bounds. Verify alignment and independent actions together.

## Do's and Don'ts

- Do inspect the complete destination screen as well as isolated component states.
- Do preserve explicit user layout decisions during spacing and copy refinements.
- Do keep recording facts source-specific and unknown values honest.
- Don't duplicate nearby size, quality, status or warning text.
- Don't treat a component screenshot as approval of its parent screen.
- Don't change centered metadata to a different grid when asked to align its headers.
