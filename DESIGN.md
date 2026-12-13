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

# Design

<!-- impeccable:design-map -->
Name: Kvekk native interface
Colors: primary: light-primary #9A4C1F; neutral: light-background #F6EBDD; primary: dark-primary #F1B278; neutral: dark-background #241C17; neutral: oled-background #000000
Spacing: metadata-label-value 4dp, related-control 8dp, row-gap 12dp, section-gap 16dp, page-inset 24dp, metadata-download-separation 40dp, detail-cover-title 24dp, detail-title-contributors 24dp (+5 more in the frontmatter)
North Star: "A personal listening room and working bookshelf"
Rules:
- The Book Metadata Rule. Book details retain centered cover/title, two equal contributor cells (By / Narrated by when present), then three equal fact cells (Length / Released / Audible rating when available).
Don't:
- Don't duplicate nearby size, quality, status or warning text.
- Don't treat a component screenshot as approval of its parent screen.
- Don't change centered metadata to a different grid when asked to align its headers.
Do:
- Do inspect the complete destination screen as well as isolated component states.
- Do preserve explicit user layout decisions during spacing and copy refinements.
- Do keep recording facts source-specific and unknown values honest.
Components (7): Book-detail dismissal, Download choices, Metadata, Backup and recovery, Sources, Enjoyed-book insight, Touch and spacing
Map: app/src/main/java/app/mybooks/ui/Theme.kt
Map: .impeccable/surfaces/app-src-main-java-app-mybooks-ui-bookdetails-kt.md
Map: docs/design/reference/README.md
Full: .impeccable/design-full.md (read a section when you need its detail)
