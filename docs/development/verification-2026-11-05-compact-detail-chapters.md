# 5 November: compact book detail and chapter numbering

Source: uncommitted on `2e77d62`, following the earlier [listener-polish verification](verification-2026-11-05-listener-polish.md). This is a new user-directed refinement; earlier detail screenshots describe the superseded action arrangement. No deployment is authorized or performed.

## Acceptance and scope

The finished-book detail should replace the crowded action stack with a compact primary group and a More menu, while keeping ratings, replay and safe local-file actions accessible. Chapter numbering is an explicit per-book display preference:0 introductions preserves the original titles; N>0 displays Intro1…N followed by Chapter1…. Its counter lives inside a dropdown without a redundant enable toggle. Chapter timing and seek targets must remain unchanged. No Audible chapter-metadata acquisition or duration-based introduction inference is part of this request.

The verifier alone owns Gradle and the task-owned Android28 x86_64 software emulator `kvekk_verify_20261105` / `emulator-5556`. The previous evidence remains intact. Existing user AVDs, real app installations and data are preserved. Normal text1.0 only; physical-device evidence is unavailable. The earlier sleep fix is retained without repeating unchanged sleep runtime checks.

## Artifact and checks

The integrated isolated QA app/test build passed in32s. **37focused Chapter JVM checks passed**:3numbering,12repository,14builder and8progress. App SHA-256 `bb82c69fbeb364f62163a9c0e58886a00cf7e9664b68f82bff76e0dafb75d552`, package `app.mybooks.redesignqa`, version2026.11.03/code80. APK identities and matching local debug signer `ca89828aa73c79c13e35a7f5cfed3d420bf24d7adbb8f86222509e551b19b61d` were checked before installation. No release/version bump or publication was performed.

Three distinct native UI cases passed: the compact finished-book journey and two chapter numbering cases. The chapter fixture verifies original titles at0, the expanded counter, Intro1/Intro2/Chapter1, selection of original index2/track0/start20000ms/duration60000ms, new-store persistence, per-book isolation and reset to original labels. The late-chapter fixture opens at26of30 and verifies the fixed numbering disclosure and enabled counter remain visible.

The finished-book journey uses actual app navigation with synthetic local audio, opens Audiobookshelf's connection prompt, checks one primary Listen again action and aligned upload/delete utilities, opens More and the deletion confirmation, and cancels deletion. Fixture bytes, finished state and tracks remain unchanged. No live-server upload was exercised.

## Rendered review and provenance

Main accepted actual compact detail and More-menu originals: a coherent Finished/thumbs group, one primary Listen again action and one utility row for Audiobookshelf/Delete files/More. Mark unread and Remove from library remain reachable in More. Cover and metadata are preserved. The local-actions and More images are slightly scrolled views.

Chapter captures are explicitly standalone native ChapterSheet component windows with synthetic chapter data, not parent player navigation. Main accepted the readable counter, original/generated names, intro gutters and fixed disclosure. The fixture uses DARK DesignComponent and settled-frame capture at normal text. Its dialog still displays dark system-bar icons against the dark/dim backdrop despite a dark parent-window configuration; that bar limitation is retained honestly, and no unrelated product UI patch was made.

Unedited originals and per-image artifact/test identities are saved in ignored `dist/compact-detail-chapters-review/manifest.json`. Key files are `book-actions-finished-detail-local.png`, `book-actions-finished-detail-more.png`, `chapter-numbering-two-intros.png` and `chapter-numbering-original.png`; expanded and later-chapter images supplement them. This folder is distinct from the earlier, superseded crowded-layout review. Compact screenshots use test APK `aa9b53c8cf271b7c2cbf4a0d7d2a9e9e4de0fbfe247fefa4406abebe74acdd6c`; final chapter screenshots use `7b1429e715f5d32f780abc623a4e8506fb04878e2ade8f0203d9a20e539d7a80`. Production app sources stayed fixed throughout these test-only corrections.

## Actual-media gate: new assertions pass, final resume unresolved

The existing generated-M4B/Media3 cross-file test was extended with real numbering integration. It successfully paused and sought across files, applied1intro without changing position/index/paused state, recreated PlaybackConnection and recovered the stored book-specific preference, and selected generated Chapter1 at original index1/file0/about3000ms. These new assertions passed in all diagnostic runs.

The combined test **did not pass its final resume expectation**. After next-chapter selection completed paused at file1/index2/position0, a bounded isolated diagnostic explicitly waited for loading=false before toggling play. That readiness wait passed. Five seconds after toggle, state remained file1/index2/position0, playing=false, loading=true, error=null. Therefore actual resumed output was not established within the bound on this Android28 software emulator. This is an unresolved existing resume/readiness gate in the extended flow; it is not proven to be a regression caused by numbering, nor proven to be a preexisting product defect without a baseline comparison. No production playback fix or weakened assertion was introduced, and no further blind repeats were made.

Final diagnostic test APK SHA-256 `d59a6d201a026c6eb3d21baaaf2f73602f54b77809a6dfa1df15e129096bff5d`. Logs: `instrumentation-corrected.log` (two chapter UI passes), `instrumentation-final.log` (compact UI pass and final-media failure) and `media-diagnostic.log` (isolated loading observation). Initial fixture corrections addressed an ambiguous Finished readiness selector, stale generated-book startup restoration, and missing cleanup of exact test-owned Book/history/preference records. These are test fixes, not product changes. Detailed logs, tested patch and source/artifact manifests remain under `/tmp/kvekk-2026-11-05-compact-chapters/`.

## Handoff

- Functional:37JVM and3UI cases pass; new actual-media numbering/persistence/seek assertions pass, but the combined final resume gate remains unresolved as recorded above.
- Visual: main accepted the actual compact-detail/More screens and labelled chapter component content; native dark bar limitation remains explicit.
- Request adherence: compact details and manual per-book numbering are implemented; no Audible metadata acquisition, chapter-boundary edits or duration heuristics were added. No deployment occurred. Physical Android, native iOS and live Audiobookshelf upload were not verified.

After evidence retention, both task-owned QA packages were uninstalled successfully and the task emulator was stopped. Existing user AVDs, real app installations, books, accounts and folder grants were not changed. Whole-tree whitespace check passed. Final source-manifest SHA-256: `411432744009fbc281731a215a81f1561b04fe0689f680b4946d8ad0548e8f48`.
