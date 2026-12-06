---
version: 1
slug: "app-src-main-java-app-mybooks-ui-bookdetails-kt"
primary_target: "app/src/main/java/app/mybooks/ui/BookDetails.kt"
related_targets: ["app/src/main/java/app/mybooks/ui/AudibleBookDownloadAction.kt","app/src/main/java/app/mybooks/ui/App.kt","app/src/main/java/app/mybooks/ui/GoodreadsRating.kt"]
---

# Book details — Operate

Scope: Android native Compose book details; mode: Operate. Preserve the incumbent screen, refine the requested spacing/copy/action only. Native sources and actual rendered screenshots establish visual implementation even when Impeccable reports hasVisualImplementation=false.

Audience / task: listeners compare a recording, identify its contributors and choose audio. Primary action: choose HQ or M4B, then follow download progress. Proof/content: source-specific duration, date, rating and reported/unknown format sizes. Never imply early playback.

Preserve: centered cover/title; two contributor cells and three available fact cells; independent contributor actions; current parchment/walnut/OLED roles. Root DESIGN.md owns measurements and tokens.
Current layout: no visible Book details header/X; retain native drag handle and swipe/system Back. Cover→title 24dp, title→contributors 24dp, contributors→facts 24dp, metadata→downloads 40dp. Download choices use equal full-width 48dp minimum-height buttons with 8dp between them. One question-circle format/DRM disclosure follows; there is no Preferred label or inline format helper. Add to library follows with 8dp separation. Once saved, catalog and Library details share a tonal, non-mutating Added to library status; Library details place the existing overflow menu beside it, using the trailing page inset for half its 48dp target so the saved status is wider and the dots align with the content edge. The complete personal thumbs rating row is centered and retains its local discovery feedback. Label/value gap remains 4dp.

Change boundary: preserve these explicit layout decisions during later refinements; do not replace centered rows, alter contributor grouping or add another primary download block. The lower source section remains comparison/navigation.

Reference: docs/design/reference/README.md. These synthetic examples record agreed composition, not pixel approval. Inspect actual detail top and Sources section together. Components establish state behavior only.

Verification: normal font size only per repository policy; actual navigation plus action uniqueness and metadata geometry. Report functional result, visual result and adherence to requested scope separately. A clean detector result does not establish geometry or final pixels. Pending: no outstanding direction choice; native iOS parity is tracked separately.
