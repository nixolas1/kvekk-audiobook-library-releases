# Listener fixes — 31 October 2026

## Source and scope

Android release source **`v2026.10.31` / versionCode 67**, based on `f500f54` after fast-forwarding the merged Audiobookshelf/native-source work. Initial focused QA below tested the task tree on `5ed28485d5dc78980fe7b8f8c325a8fcdd47cac5`; integration verification is recorded separately below. This batch covers library search-to-Explore handoff, Saved ordering and Not started filtering; speed presets and chapter-sheet navigation; output-specific balance and sound-control order; Audible null-title cleanup and Finished detail alignment. Source patch, hashes, build/device logs and captures are retained locally under `/tmp/myaudiobooks-20261031-fixes/`. Unrelated existing documentation/privacy changes are excluded from these verification claims.

Downloads remains the transfer queue and managed downloaded audio. On device includes all attached audio, including imports. The user subsequently authorized deployment. The release keeps the established `app.mybooks` package and certificate; no installation of the real package was performed.

## Checks

- Focused JVM checks: **55 passed**, as reported by the verification owner; no full-suite or lint claim.
- QA app and instrumentation compiled successfully (`build.log`, exit 0), with isolated package configuration in `qa.init.gradle`.
- **9 unique instrumentation checks passed** on `emulator-5554`, `sdk_gphone64_arm64` / `MyAudiobooks_API36`, API 36, font scale 1.0: player 4, library 2, sound 1 and output-profile 2. Final logs: `instrumentation.log` and `player-final.log`. Earlier player fixture selectors were corrected to distinguish merged header semantics and the detail Finished label from underlying library controls; no production changes followed those failures.
- Checks exercised speed presets, a near-end current chapter, list touch scrolling versus header drag dismissal, Close, query handoff, library filter/navigation state, sound ordering and output-profile behavior. The real Media3 speaker-output fixture passed; physical Bluetooth behavior remains unverified.
- QA APK SHA-256: `f1be2af4602ffa27f85feb80cfa7645d659749d227c3a79335d480c694b0f8c4`; final test APK: `25d2af47eb4b80f950851357ef6a1be9db4da03d0243326315e847aab8df3533`. `source-sha256.json` records the exact changed-source manifest, including `AudibleTitles.kt` and `PlayerSheetRegressionTest.kt`; `source.patch` records the tracked diff.
- Task-owned QA packages were removed after evidence capture. The real app and its data were preserved, with font scale 1.0 retained. This initial QA pass did not publish a release.

## Integrated release gate

Before release, fetched all origin branches/tags and fast-forwarded `main` from `5ed2848` to `f500f54` (the merged Audiobookshelf/native-source work). Task changes reapplied without source conflicts; the task diff in `App.kt` retains the remote integration and adds only query handoff and compact Finished placement. Existing unrelated local documentation/configuration changes remain outside this release commit. The original local Audiobookshelf plan was preserved unstaged, with a stash backup.

The highest Android versionCode across fetched branch/tag source was 66; the reachable emulator's real `app.mybooks` was code 18. Allocated **2026.10.31 / code 67**. Other unavailable devices were not inspected.

- Integrated QA app/instrumentation compilation passed (`integrated-qa-build.log`, exit 0), followed by **all 9 focused instrumentation checks passing together** (`integrated-instrumentation.log`, exit 0). New normal-text captures are under `integrated-screenshots/`. QA app SHA-256: `32927cf650087eebbcaf3361668c4f327053cfaaa57d6885d10ba90fb779a362`; test APK: `d9f682b7632de0c8bd9a70a482a2ae8c68b8487e5c44567ea2128ea2048b8510`.
- `python3 scripts/build_release.py` passed on this integrated tree (`release.log`, exit 0): **983 JVM tests total, 2 skipped, 0 failures/errors**; release lint **0 errors, 160 warnings**; established release certificate and expected native ABIs verified for both artifacts. This gate does not establish physical Bluetooth behavior.
- Signed universal APK: `dist/MyAudiobooks-v2026.10.31.apk`, SHA-256 `50bb18ae1785e1b59deb88d4da74a126f5387cad3de2aff7e7d33ce0a8b04c3e`.
- Signed arm64 APK: `dist/MyAudiobooks-v2026.10.31-arm64-v8a.apk`, SHA-256 `a9ebcd34f1be01323a3f0414b087330d69beb5959edb9f4c41ede006151bf49d`.
- Both task-owned QA packages were removed again after capture; the real package/data were not replaced or cleared. No real-device installation was performed.

Deployment handoff uses the existing release workflow triggered by immutable tag `v2026.10.31`; the hosted result is not checked in this session.

## Design review

A bounded reviewer inspected actual normal-text screenshots: empty-library search and forwarded Explore loading query; populated three-book library; speed presets; long chapter names near the end of a 180-chapter list; walnut collapsed/expanded EQ, Loudness, and per-output EQ/balance. The supplied images preserve the established theme, legible labels, visible control grouping and primary actions. Saved follows Downloads; speed preset labels are centered; the active near-end chapter is highlighted below a fixed title/Close header. Sound order is Pitch → Balance → Loudness, with a concise output-profile hint.

No blocking visual defect was observed in those captures. One optional copy refinement was deferred: shorten the library empty-search helper to avoid a final line containing only “search.” Existing dense EQ step markers remain outside scope. No source correction was adopted after this review, so the inspected layout remains the tested layout. The final `finished-details-legacy-title.png` was also inspected: the cleaned title has no trailing null artifact and Finished is compact and centered beneath the author. Images establish rendered layout; gesture/navigation assertions are supplied by the instrumentation results above.

## Limits and handoff

The fixtures are bounded Android QA checks, not proof of physical Bluetooth routing, audible sound effects, paid-provider acquisition, real-device playback or full fresh-install/on-device-upgrade behavior. Normal text only was inspected. Native iOS implementation and verification remain pending in [IOS-LISTENER-20261031](ios-parity-backlog.md#ios-listener-20261031--library-search-and-listener-controls); no shared-core contract changed.
