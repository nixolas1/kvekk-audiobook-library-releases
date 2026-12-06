# Library refresh and catalog actions — 6 November 2026

## Scope and identity

Verified Android working tree based on `b7f64298e53c3f066a843678b3199a271b0fc2ef`, recorded in the “Refresh library folders and clarify book detail actions” commit; version remains 2026.11.03/code 80. Verification preceded source commit/push. No release or website deployment. Sources and native iOS remain separate; [parity backlog](ios-parity-backlog.md#android-library-refresh-and-catalog-actions--2026-11-06) records the required native handoff.

Catalog details now put **Add to library** after the promoted owned Audible download group, or standalone before Sources when no such group exists. Saved state reads **In library**. Other source cards retain their acquisitions. Lower thumb controls are outlined when unselected and filled only for the selected verdict, with reversible independent feedback.

Library lists support pull refresh. On device keeps a scan icon beside display controls even when empty, scans/imports the configured folder, and opens the system folder picker when no folder is configured. Folder selection resumes the requested scan; cancellation preserves the library. Empty-state recovery for recently played/source filtering remains available when local audio exists. Folder import reuses the existing preview/atomic duplicate checks; independent connected-provider failures do not prevent useful refresh results.

## Build and environment

One designated owner built the frozen source tree with an isolated `app.mybooks.redesignqa` override, verified debug signing identity before installation, and used only a new disposable `kvekk_verify_20261106` API 28 x86_64 emulator (`emulator-5556`). Native output is 1080×1920, 420 dpi, font scale 1.0, DARK. Rendering is software SwiftShader without KVM. The previous task's temporary AVD disk was absent; no existing user AVD/application data was cleared or replaced.

QA app APK SHA-256: `75a1167e0e14db54899c337a2827c1af7b11b953b8acfc77633ea14aea83e641`. Instrumentation-only selector corrections do not change this app artifact. Final instrumentation identity and screenshot provenance are recorded in the accompanying ignored `dist/library-refresh-review/manifest.json`.

QA app and instrumentation compilation passed. Focused JVM checks passed **10 cases**: 4 LibraryRefreshTest, 4 FolderImportTest, 2 FolderRootImportTest. These cover independent failure/cancellation, eligible-only scan confirmation, unreadable preview safety, duplicate recording exclusion and progress preservation. No unrelated audio runtime checks were repeated.

## Native evidence

Five distinct native cases passed in the combined run: owned Audible catalog detail actions; metadata-only catalog detail actions; DiscoveryHome browse-to-detail without invented audio facts; real folder preview/confirmation preserving duplicate progress; and file/tree URI alias identity protection. The catalog cases assert one Add action before Sources, distinct download choices only for the owned fixture, saved state, reversible liked/disliked/cleared states and Similar callback. Offline provider selection is explicitly empty during detail captures and restored afterward, so Sources finishes deterministically.

The actual listener journey showed empty and populated On device states, opened/cancelled the system folder chooser through the scan icon, and opened it through a real pull-down gesture. The focused actual-app rerun **passed in 93.729 s**: real SAF selection of the staged Downloads folder automatically imported 1 WAV; scanning again completed with 0 new books while preserving its book ID and 2100 ms progress. Thus **6 distinct native cases passed across the scoped runs**. Picker actions used actual accessibility-node bounds with shell taps, because API 28 refused cross-package Instrumentation Back injection and returned false for a folder row accessibility click. Other fixture corrections narrowed an ambiguous vertical-list selector and compared adjacent action geometry only after both controls were visible. No product change was made for these test-harness failures.

Original uncropped native PNGs, capture metadata, artifact identities and checksums are in ignored `dist/library-refresh-review/`. Main review accepted the contextual DiscoveryHome detail, aligned empty/populated toolbar, standalone Add plus lower outline/filled thumbs, and the owned download group followed by Add then Sources. The initial Add screenshot during layout transition was rejected and replaced with settled output; no image was edited.

- `detail-owned-add-before-sources.png`: native detail sheet scrolled to show the owned acquisition group, Add, and Sources.
- `detail-metadata-thumbs-unselected.png` / `detail-metadata-thumbs-liked.png`: standalone metadata detail with header/action/Sources and lower outlined/selected-fill feedback. These are native component fixtures, not full App navigation.
- `library-actions-discovery-detail-add.png`: actual DiscoveryHome browse-to-detail interaction with injected offline catalog results, without the full App parent shell.
- `library-refresh-on-device-empty.png` / `library-refresh-on-device-populated.png`: actual App navigation and toolbar states. `library-refresh-folder-imported.png` additionally records the real SAF import result.

Design review: acquisition remains the primary filled action; the separate outlined Add action is easy to distinguish and Sources follows coherently. Feedback no longer looks selected until its verdict is active. Existing metadata/cover layout and source-specific acquisitions remain intact. Toolbar scan adds a clear refresh action without displacing display controls; empty state explains what scanning does. Only normal text and the scoped dark states were inspected; physical devices, other themes and authenticated provider/network refresh were not exercised. No claims are made about the previous batch’s unresolved reconnect/resume gate; this batch does not change or retest playback.

## Final handoff

Functional, visual and source-adherence checks above passed for the scoped changes; diff whitespace is clean. No full JVM suite, lint, release signing or authenticated-provider integration was run for this bounded UI/library batch. Final focused instrumentation SHA-256: `6f89a171ee5bfe82d0a565c95723f8bcea6d92557a21151a9807c684808fd7da`; accepted detail/discovery screenshots were produced by the earlier passing cases with test SHA-256 `e2e418298567fe6b27277653543fc5f78278b5d50197e3e67d82a00694c1e40e`, using the same QA app APK. Source/test checksums are in `source-sha256.json` beside the capture manifest. Exact fixture rows, preferences and temporary files were restored/removed by test cleanup; after evidence extraction only the task QA packages and staged directory were removed and this task emulator stopped. Existing user applications/data were untouched.

## Narrow correction — remove size retry and label ratings

The subsequent user correction removes **Check sizes again** and adds an inline **Rate:** label before the shared thumb toggles, including the compact finished-book row. No acquisition, transfer recovery or rating-selection behavior changed. The internal callback signature was retained; the removed button cannot invoke it.

QA app/instrumentation compile passed. **3 distinct affected native cases passed across scoped runs**: unknown/unavailable-size controls, owned catalog detail actions, and the actual finished-book journey. Unknown-size assertions confirm the retry is absent, its callback remains uncalled, and M4B/HQ enabled states stay honest. Catalog and finished assertions confirm Rate precedes the toggles on the same centered row. The finished focused rerun passed in 57.724 s after narrowing its status selector to exclude the background filter/card’s Finished text. No product workaround or weakened geometry assertion was used. The earlier 10 JVM and 6 native cases above describe unchanged behavior verified before this correction; they were not rerun or counted as new passes.

Fresh uncropped images and artifact/source checksums are isolated in `dist/library-refresh-review/correction/`, with their own manifest. Main visually accepted the cleaned owned acquisition area, inline label/outlined thumbs, and the complete centered Finished/Rate/thumbs row without clipping. `detail-owned-thumbs-unselected.png` shows both requests in context; `book-actions-finished-detail-top.png` shows the actual App finished row. The catalog image is a native component fixture, while the finished image follows actual listener navigation. No additional themes or audio work were tested.

Correction QA app SHA-256: `09bbc6131db878271f2bf9f67b605503dc6fcdfbbf843f5734c374158777626f`. Unknown-size/catalog instrumentation: `1af8fef068efb3df456de489698190548b95545cc7530e3487ead48bba28b3d3`. Finished rerun instrumentation: `d76911547ef627945c4aed5efe21cd4af0aafc15b38d2f0a2d0d63d73570823b`. Same disposable API 28 emulator, DARK, font scale 1.0; version/code unchanged. QA packages were removed and the task emulator stopped after extraction. Verification preceded source commit/push; no deployment.
