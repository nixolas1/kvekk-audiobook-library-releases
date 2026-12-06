# Book details — 6 November 2026

## Tested source and artifact

Uncommitted detail refinement on `523339ecd96cc7d0837426b5842c119df309b118`. The contextual manifest records source-tree SHA-256 `3325602111154af63b5ef93c97c6a02c8d1adf572bd5f5ef53ef2d50edc22874` and isolated QA app SHA-256 `01e68bd92c5b8cdc6c5310b3753db0150336c2c1cc13578b0c90c08a7226c4ec` (`app.mybooks.redesignqa`). This includes the pre-existing local Gradle/PCM changes; those were preserved, not implemented by this batch. No commit or release was made.

Environment: `MyAudiobooks_API36`, discovered serial `emulator-5554`, Android 16/API 36, normal font scale 1.0. Harness verified app/test package IDs and matching debug certificates before installing, refused pre-existing QA packages, and removed only its installed QA packages. Real installations and their data were preserved.

## Changes and rationale

- Removed Preferred and the two inline format helpers. A single question-circle **About file types and DRM** action below the choices opens the protected HQ versus exportable M4B explanation. Protection, cast/export limits, conversion and redownload requirements remain truthful.
- Download choices use the same full width and 48dp minimum height as Add to library. The choices retain their preference order, enabled/disabled logic, recording-specific sizes and callbacks. There is 24dp before the catalog save action.
- Retained and centered the entire personal rating row. This is functional: `BookTasteActions` toggles `liked`/`disliked`/null, `DiscoveryRepository.rate` persists `discovery_feedback`, and `PersonalDiscovery.rank` excludes non-liked works and supplies liked/disliked feedback to the local recommender's author/series/tag affinities. No remote rating submission was added.

## Verification

`python3 scripts/ui_design_check.py --case book-details --serial emulator-5554 --output /tmp/kvekk-details-20261106/verified` compiled app/test APKs and passed the actual-navigation contextual test (1/1). MockWebServer supplies synthetic Audible registration/metadata; no real account or provider download was used. The fixture opens help, checks its content, dismisses it, and reaches Sources and rating. An initial run exposed a stale fixture expecting inline Remove from library; current main puts this behind the options menu, so the fixture now scrolls to the rating target instead.

Evidence folder: `/tmp/kvekk-details-20261106/verified/`; `manifest.json` records artifact/source/device/state identity, and `index.html` shows original full-screen PNGs:

- `audible-centered-detail-top-dark.png`: actual Library → book details; synthetic saved Audible recording.
- `audible-centered-detail-sources-dark.png`: same destination, Sources and entire centered rating row.
- `audible-format-help-dark.png`: format explanation open, including usable dismiss action.

The same hash-verified APK then passed 7/7 existing UI tests: all four `AudibleDownloadActionTest` methods, both `CatalogDetailActionsTest` methods, and `BookDetailsRefinementTest#metadataRowsCenterItemsWithAlignedHeadersAndLongNames`. These exercise explicit format callbacks, size/loading/unavailable/preparing/progress/failure states, disclosure content/dismissal, Add to library, like/dislike/clear, and long contributor geometry. No new cosmetic mirror test was added.

Additional captures and identity are in `/tmp/kvekk-details-20261106/components/` and `/tmp/kvekk-details-20261106/extra-manifest.json`. Inspected `detail-owned-add-before-sources.png`: full-screen native catalog-detail fixture showing both download choices, help, Add to library and Sources together. Buttons have matching width/height and the save gap is visible. This fixture mounts the actual `DiscoverDetail` sheet with synthetic metadata, without parent navigation or an account. Inspected light-theme `audible-download-equal-sizes.png` and dark unknown/failed download component states. Component screenshots supplement actual-navigation evidence.

Impeccable layout detector before/after: no findings; `git diff --check` passed. Mechanical output does not establish native geometry.

## Critique and verdicts

Adopted recommendations: replace repeated format explanations with one named disclosure so recording choices lead; separate Add to library from download help so the optional save action has its own rhythm; center Rate and both thumbs as a single group while retaining useful discovery feedback. No broader composition changes were needed.

**Functional:** contextual navigation and disclosure pass; primary acquisition choices remain unique. The 7/7 additional action/state fixtures also pass.

**Visual:** inspected complete dark top, Sources/rating and open-help PNGs. Metadata baselines and grouping remain intact; both choices align; question-circle and text form one visible control; no clipping in inspected states. The catalog save-action capture and light/dark component states were also inspected.

**Request adherence:** Preferred and inline helpers removed, one help action placed below choices, catalog save gap increased, download dimensions matched, functional rating retained/centered. Source facts, contributor actions, download selection/progress behavior, native dismissal and existing visual composition preserved.

Limits: fixture data is synthetic, seeded-library checks are not migration/upgrade evidence, and component fixtures do not establish real parent navigation. No live Audible download, actual playback, physical device, OLED-specific capture, iOS parity, release or enlarged-text verification was performed. Native iOS follow-up is tracked in [the parity backlog](ios-parity-backlog.md#ios-detail-20261106--compact-download-choices-and-format-help).

## Follow-up: smaller format help

The help label now uses Material `bodySmall` typography, preserving its TextButton touch target and question-circle icon. The contextual compile/capture check passed again, 1/1, with help open/close and Sources/rating intact. Inspected the complete dark Sources capture in `/tmp/kvekk-details-20261106/smaller-help/audible-centered-detail-sources-dark.png`; the smaller label stays readable and subordinate to download choices. This folder's manifest identifies the final artifact; the seven component tests above belong to the preceding artifact before this typography-only change.

The isolated three-dot control is the saved-book **More book actions** menu. It offers finished/unread status, unlinking imported files when relevant, and library removal. Its row reserves leading space for source-specific compact actions and optional Delete files. A saved Audible record with no linked audio has neither, leaving only the right-aligned overflow. The menu and its placement were preserved in this follow-up.

Final QA app SHA-256 `0e30ace305ce2fdd37009adfb149b7d5d0af8df0395ce3f02670b436d1973d9a`; source-tree SHA-256 `3e4b06786772ac452af24dc98ee3b0eec6f34392ffe1b53a95fc86b795b0d57a`. No release or commit.

## Follow-up: consistent saved state and grouped book actions

Catalog details now change outlined **Add to library** to tonal **Added to library** after saving. Library details show the same saved status, with the existing book-actions menu beside it. The status uses BookmarkAdded, remains at least 48dp high, and is disabled and non-mutating with an accessible state description. Explicit disabled colors retain the selected tonal appearance instead of making it look unavailable. Source-specific compact actions and Delete files remain together above it; an empty utility row adds no separate spacing.

The previous Save for later implementation in `523339e^:ui/DiscoverScreen.kt` used disabled outlined Saved with BookmarkAdded. The new shared `DetailLibraryButton` uses the requested distinct tonal saved style in both entry points.

The final contextual check compiled and passed 1/1, including the saved-state assertion and opening/dismissing the menu with its finished/remove items. Inspected `/tmp/kvekk-details-20261106/library-state-final/audible-centered-detail-sources-dark.png`: Added to library and overflow share a baseline, save spacing is clear, and Sources plus the centered rating remain visible. Earlier saved-state screenshots above describe their earlier artifacts.

Latest QA app SHA-256 `7cda8bc9a867719557498224c08c096b65b7467a01788387f87611ab9d6de735`; source-tree SHA-256 `c49dd173f24497254874691076c39c1fdfeb7c4606c70536b8db23f986b66040`. Manifest and all three contextual PNGs: `/tmp/kvekk-details-20261106/library-state-final/`.

The same final APK passed 8/8 additional existing tests. Both catalog cases assert the save callback and transition to disabled Added to library; download states and long metadata geometry still pass. The managed-audio action test also passes upload-connect navigation, overflow opening, delete confirmation cancellation and original-byte preservation. Inspected its complete local-detail and open-menu captures in `/tmp/kvekk-details-20261106/library-state-components/`; the source/upload and Delete files controls remain together, with Added to library and overflow below. Results: `/tmp/kvekk-details-20261106/library-state-extra-instrumentation.log`; identity: `library-state-extra-manifest.json`.

## Follow-up: compact action spacing, deployment paused

Uncommitted spacing edits on `6f6fe86` reduce download-choice gaps from 24dp to 8dp and the acquisition/help-to-save gap to 8dp, matching the supplied compact-stack reference. A grouped acquisition column avoids adding parent and child gaps together. Metadata-to-download spacing, Sources separation, wording, small help text, button styles, 48dp minimum heights and native touch targets remain unchanged.

The contextual compile/capture check passed 1/1 at normal text size. Inspected the latest full-screen saved detail in `/tmp/kvekk-details-20261106/compact-spacing/audible-centered-detail-sources-dark.png`; compact choices, saved status/menu and Sources/rating all fit without clipping. This is the current UI evidence; preceding screenshots retain their earlier stated spacing.

Deployment was paused before any push, tag, public staging/publication or Vercel action. The local signed gate for committed `6f6fe86` passed JVM tests, release lint and signed universal/arm64 verification, but its artifacts are stale after these spacing edits. Prepared files and receipts remain in `~/.local/share/kvekk-deploy/2026.11.06/`; nothing was deployed. Resume requires renewed authorization and a newly committed build, not publication of the preserved stale APKs.

Three focused existing checks passed on the same compact-spacing QA APK: both catalog Add/rating cases and managed local-book actions. Inspected the complete unsaved catalog sheet in `/tmp/kvekk-details-20261106/compact-components/detail-owned-add-before-sources.png`; downloads, help and Add to library show the tighter stack together. The local utility/menu and safe-delete test still passes. Results and capture identity are in `compact-extra-instrumentation.log` and `compact-extra-manifest.json` under the same task evidence folder. No broad suite was repeated for this spacing-only edit.

## Follow-up: wider saved status and trailing overflow alignment

The saved-library action row now measures 24dp into the existing trailing page inset. Removing its former 8dp horizontal gap gives the saved status 32dp more width. The overflow remains a separate 48dp target, half inside content and half inside the inset; its dots align with the content's trailing boundary. Targets do not overlap, placement follows layout direction, and the unsaved full-width Add action is unchanged.

Compile and the existing contextual/menu test passed 1/1. Inspected `/tmp/kvekk-details-20261106/wide-saved-action/audible-centered-detail-sources-dark.png`; saved status is wider, overflow aligns at the content edge, compact vertical spacing remains intact, and Sources/rating are unchanged. Menu opening/dismissal and expected menu items passed through the existing contextual fixture. No broad suite was repeated. This is the latest screenshot artifact; deployment remains paused and prepared release binaries remain stale.

QA app SHA-256 `4efac30759e884a43ec408a062a643c690e2a7eeaff6757637548d2ab6c38033`; manifest: `/tmp/kvekk-details-20261106/wide-saved-action/manifest.json`.

## Authorized public release and production website

Deployment resumed on explicit user instruction after the final spacing and saved-action alignment checks. Release `2026.11.06`, code 82, is built from `2e86bb8895b927f9f783d1e1a8d0e1989bde8969`; immutable tag `v2026.11.06` points there. The final signed gate passed in 1m 23s: 1,068 JVM tests, zero failures/errors, two skipped; release lint passed. Signed universal and arm64 APKs were verified for package `no.nixo.kvekk`, version/code and established release certificate. This rebuild supersedes the preserved pre-spacing local artifacts.

Published [Kvekk 2026.11.06](https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/tag/v2026.11.06) after checking the draft's exact six asset names, sizes, SHA-256 digests and public-repository target against staging. Anonymous full downloads passed canonical manifest, checksum coverage, artifact hashes, package/version and signing checks. Notices and the unchanged native-compatible FFmpeg corresponding-source archive also matched their expected hashes.

- Universal APK SHA-256: `24605084daa5e82b4491f81b9d7babd9e856cedb6072d599b63107066c39c529`.
- Arm64 APK SHA-256: `8855a45ed8db23e81233424f87b68ecd5c09042b1a8fa4f0ea36f98539a91f4a`.
- Evidence: `~/.local/share/kvekk-deploy/2026.11.06-final/{build,stage,public-verification}.json`, signed gate and publication logs. No private CI was monitored. Source main was pushed only after anonymous public verification.

The matching prepared website passed frozen dependency install, six pond tests, twelve backend tests, Astro build, Markdown generation and reviewed API staging. Production deployment `dpl_4otrs1mb2X55JuV9M4tSM2umgbWc` used the saved `kvekk-site` project/team IDs, with generated local environment data removed/excluded and no rebuild after linking.

Verified [the live homepage](https://kvekk.no): HTML SHA-256 `f6ac34100223b78d0f8df37af0aeb0aa62a61a02a9158e2c05e5e48c7343bf24` matches prepared dist; visible version and JSON-LD report `2026.11.06`; Home, About, Privacy and index.md return 200; backend/package/environment paths return 404. HEAD `/api/download` returns 302 to the exact new public universal APK. Actual live 1440×1100 Chrome capture inspected with the version visible: `~/.local/share/kvekk-deploy/2026.11.06-final/website-production.png`. `website-live-verification.json` records checks.

No phone installation, physical playback or iOS parity verification was performed during deployment. The included neutral PCM path has tests and prior bounded evidence; no overall CPU-saving claim is made.
