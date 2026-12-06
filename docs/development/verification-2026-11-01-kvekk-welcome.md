# Kvekk welcome and frog companion — 1 November 2026

**Current release candidate: `v2026.11.01.1` / code `72`, source range `2e3a7be..v2026.11.01.1`.** The final code-72 section below owns the authorized release gate and latest preview boundaries. Earlier revision-8 checks retain their original artifact identity. Earlier release-candidate and revision records retain their stated historical artifacts and must not be read as tests of revision 8.

**Historical code-71 release integration: candidate `v2026.11.01` / code `71` at its verification time, based on then-current main `3288f49221fb27e5dad40a8a25a6233ecc3b38e8`.** That earlier integration section owns the code-71 candidate identity and checks. Sections covering the original implementation and revisions 2–7 retain their historical source/artifact boundaries: those development revisions were uncommitted on `f041f70755bba6d470bcb8a4705fd0e1a4752365` and used QA version `2026.10.31` / code `67`. They are not claims that the final release was built from that stale checkout. No tag push or hosted publication had occurred at the time of the release verification recorded here.

The [design contract](kvekk-welcome-design.md) owns the intended flow and final critique decisions. [iOS handoff KVEKK-WELCOME-2026-11-01](ios-parity-backlog.md#kvekk-welcome-2026-11-01--optional-setup-and-frog-companion) remains pending; Android evidence does not establish iOS behavior.

## Scope and safety

Optional five-step welcome, explicit source discovery preferences and existing-audio import, settings overview, feedback entry, Profile frog/scene, About frog game, and player cover options. Android source selection preserves installed packages, credentials, saved books and acquisition; it filters discovery queries, recommendation providers and cache scope. Existing listeners bypass forced setup, including empty upgraded installations.

The designated QA worker owns all builds/device interaction. QA uses the isolated `app.mybooks.redesignqa` / `app.mybooks.redesignqa.test` packages through `/tmp/kvekk-welcome/qa.init.gradle`. No clear/uninstall of the real `app.mybooks` installation is part of this work. Device: `emulator-5554`, `MyAudiobooks_API36`, arm64, Android 16, font scale `1.0`. The final QA APK is `/tmp/kvekk-welcome/kvekk-final-qa.apk`, SHA-256 `108126521bfb6e7d812358868b999d9a750a83f4cc3898fcb4122e665dab86c8`, package `app.mybooks.redesignqa`, version `2026.10.31` / code `67`. Its debug certificate SHA-256 is `54b177f07f8418ba0b4134f0e02aafb19d8732ba4a40ae53bee102def7d6fbf4`. This isolated debug artifact is not a signed release for the real package.

## Checks observed so far

The focused JVM XML results in `app/build/test-results/testDebugUnitTest/` report **16 tests, 0 failures/errors/skips**:

| Class | Tests | Scope |
|---|---:|---|
| `WelcomePolicyTest` | 4 | Fresh/upgrade/existing-state classification and dismissed dispositions |
| `DiscoverySelectionTest` | 3 | Legacy null, explicit none and selected-only source policy |
| `CoverArtworkStoreTest` | 2 | Byte-for-byte bounded stream copy and oversize-stream rejection |
| `FrogGameStateTest` | 7 | Deterministic runner physics/scoring/state boundaries |

`/tmp/kvekk-welcome/build-rerun.log` ends `BUILD SUCCESSFUL`. `/tmp/kvekk-welcome/instrumentation-rerun.log` reports **OK (5 tests)**: welcome/source preference persistence using a private UUID fixture file; current-state cover options/dismissal; long-press global metadata toggle without starting playback; device artwork replacement preserving live progress/rejecting invalid images; and appearance switch inverse-preference behavior. These are focused tests, not a full regression suite or proof of real-provider playback.

An old isolated APK and its data were retained under `/tmp/kvekk-welcome/baseline-app.apk`, `old-install-data.tar` and `old-data/`; post-upgrade data is under `upgraded-data.tar` and `upgraded-data/`. The inspected new welcome preference contains `disposition=existing_install` and `step=0`. The QA worker reports an actual in-place `-r` upgrade from the old 31 October QA APK to the first integrated APK, before the final visual-only corrections; the upgrade preserved the `upgrade-fixture` book’s long title, track index `0`, position `900` and last-played value `99` exactly. Baseline APK SHA-256: `94216015426b6a13248141bfff5aa43879f4a618acc30718fb38456e275bf95f`. `upgrade-old-player.png` and `upgrade-new-player.png` show the old/new player. This is a real isolated-package upgrade fixture; it does not establish physical real-library/provider-account or folder-grant preservation.

## Rendered review and adopted corrections

Normal-text screenshots from the initial QA artifact cover Welcome/Ready in light and dark, Profile light/dark, source/folder/settings steps in dark, player cover options light/dark, game-running states, and old/new upgrade player screens. These describe the first integrated artifact; the corrected final APK was separately inspected below.

One fresh-eye critique and coordinator review selected a single correction batch:

- Folder setup now explains before selection that selecting a folder does not import existing audio, with explicit import available after choosing.
- Audible connection advice/button moved directly below its source row, replacing the detached section below More sources.
- Current speed and automatic-sleep summaries align with the corresponding icon group’s text column.
- Profile scenery uses viewport/scroll-relative placement for subtle parallax, retaining sparse motion and lifecycle/reduced-motion handling.

The changes preserve the fixed setup footer, theme and existing settings. The coordinator accepted final light source-page grouping from `sources-final-light.png`; `game-obstacle-fly-final.png` confirms actual obstacle and fly rendering. The QA worker rechecked the final folder clarification, Audible grouping and settings-summary alignment in `folder-final-light.png`, `sources-final-light.png` and `make-yours-final-light.png`. Before/after Profile screenshots confirm subtle viewport/scroll-related change; exact displacement amplitudes were not measured. With reduced motion active, full Profile PNGs captured 5.6 seconds apart were byte-identical (SHA-256 `d28a627354a040da794cd23061bfa4aa170ac140f056902c803c6c45c74f7cbb`); the temporary animation-scale override was restored to unset. No enlarged-text matrix was run under the project’s normal-text policy.

## Final artifact and interaction evidence

The final corrected APK assembled successfully (`/tmp/kvekk-welcome/final-build.log`, `assembleDebug`). The 16 JVM/5 instrumentation checks above ran before the last cosmetic/layout-only corrections; the final assembly verifies those source edits compile, and their corrected states were rechecked as described above. The combined earlier build assembled the isolated app/test APKs and ran the focused JVM classes (`build-rerun.log`). No parallel Gradle builds were run.

The QA worker observed the cover dialog on a real paused fixture book, persisted the hide-title preference and confirmed playback stayed paused. The Android image-only picker opened and cancellation returned to the same paused book. The recorded and replayed `kvekk-cover-cancel` path passed **6/6** steps. On the final corrected APK, fresh setup **Skip** followed by app restart was recorded/replayed as `kvekk-fresh-skip`, also **6/6**; `fresh-skip-prefs.xml` contains `disposition=skipped`.

On the final APK, the QA worker opened the game, started a run, held Jump for 300ms and observed airborne motion, paused/resumed (Jump disabled while paused), reached collision/Restart, and closed back to About. `game-obstacle-fly-final.png` and `game-collision-final.png` retain those states. Fly collection/scoring success is covered by deterministic JVM tests; no actual collected-fly UI success is claimed.

Selected evidence is retained in `output/kvekk-welcome/`:

| Artifact | Retained screenshots |
|---|---|
| First integrated APK; relevant unchanged visuals | `welcome-light.png`, `welcome-dark.png`, `ready-light.png`, `ready-dark.png`, `profile-light.png`, `profile-dark.png`, `player-cover-options-light.png`, `player-cover-options-dark-settled.png`, `game-running-light-a.png` |
| Final corrected APK | `sources-final-light.png`, `folder-final-light.png`, `make-yours-final-light.png`, `profile-final-before-scroll.png`, `profile-final-after-scroll.png`, `profile-reduced-motion-a.png`, `profile-reduced-motion-b.png`, `game-obstacle-fly-final.png`, `game-collision-final.png` |
| Old/first-integrated in-place-upgrade comparison | `upgrade-old-player.png`, `upgrade-new-player.png` |

The QA worker completed cleanup of only task-owned QA packages/temporary device fixtures; the real app was left untouched. Retained logs/APKs and task evidence remain outside Git. A longer 42-step wizard recording was diagnostic only and is not reported as a replay pass because a stale accessibility tree interrupted reliable replay; the two six-step paths above are the successful replay evidence.

## Limits

No live Audible login/accounts, paid-provider acquisition/network behavior, or successful real-library folder import is claimed by the evidence above. The folder picker was opened/cancelled only. Device cover image selection/cancel was exercised in the UI; successful replacement and rejection were exercised through instrumentation storage/DAO fixtures, not a successful UI image pick. No physical device/keyboard/Bluetooth checks, hosted publication, full regression/lint gate, iOS implementation, automatic folder watcher or cross-device sync is established. Game unit results do not replace rendered hold/release/background checks. Cover picker/copy tests do not establish every document-provider format. Custom cover bytes are stored privately and are not bundled into the existing library backup JSON; keep those images separately for transfer.


## Revision 2 — storybook welcome, source composition and arena game

**Complete: bounded revised Android QA; limits below.** Source remains uncommitted on `f041f70755bba6d470bcb8a4705fd0e1a4752365`, preserving unrelated changes. This revision supersedes the previous art, welcome/source copy, Ready feedback composition and game chrome. Earlier screenshots/checks are not represented as verification of the new design.

### Changes and provenance

Welcome now uses locally bundled Nunito ExtraBold (static weight 800 from the official Google Fonts Nunito source; OFL included at `app/src/main/assets/notices/fonts/Nunito-OFL.txt`). The centered K/title/**Audiobook Library** lockup and exact revised three benefits retain the surrounding parchment/walnut UI. Sources uses audio-first provider panels ordered Audible, AudiobookBay, Audiobookshelf, followed by secondary audio and consolidated metadata; contextual connection actions remain distinct from discovery toggles. The free preset excludes torrent/account/server/store/library sources. Folder/Ready gain woodland illustrations; Ready has a noninteractive **Early access. Big ideas.** Lab note, no direct feedback link, and one primary **Let’s find a book** action. Profile gains richer side-view woodland frogs and scenery. Game changes to a whole-arena tap/hold interface, points and Close, with logs/mushrooms and side-view frog motion; the verified checks are recorded below.

### Checks completed so far

`/tmp/kvekk-welcome/revision-2/build.log` reports `BUILD SUCCESSFUL`: isolated app and test APK compilation/assembly plus **16 focused JVM tests**, with XML results confirming `WelcomePolicyTest` 4, `DiscoverySelectionTest` 3 and revised `FrogGameStateTest` 9, all zero failures/errors. This revision's 16 is a different selection from the original 16; it does not include the earlier cover stream-copy pair. `/tmp/kvekk-welcome/revision-2/instrumentation.log` reports **OK (1 test)** for `WelcomePersistenceTest`; it is not a rerun of the earlier five-test player suite.

The QA worker observed **Start with free sources** change selection from 9 to 4, excluding Audible, AudiobookBay, Audiobookshelf, Audiobook Guild and Libby. Turning those four off and pressing Continue persisted an explicit empty set (`all-off-prefs.xml`); it did not fall back to all providers. Audiobookshelf **Connect server** opened the real native server form, and **Back to sources** preserved the draft/step. Folder picker cancellation retained the folder step. No live provider/server connection or folder import success is inferred.

### Rendered review

Normal-text light screenshots are retained in `output/kvekk-welcome/revision-2/`: `01-welcome-light.png`, `02-sources-light.png`, `03-sources-server-light.png`, `04-server-setup-light.png`, `05-metadata-light.png`, `06-folder-light.png`, `07-make-yours-light.png` and `08-ready-light.png`. The coordinator inspected Welcome, Sources, Folder and Ready; a bounded fresh-eye layout reviewer inspected the named Welcome/Sources/server/Folder/Ready images at full size and found no confirmed must-fix defects or further correction recommendation. The resulting hierarchy, truthful optional setup, coherent illustration family and reachable fixed actions were accepted.

The coordinator identified one game-scene improvement in the actual first revision-2 arena screenshot: repeated stretched oval trees overpowered the play area. Adopt varied tree heights and clustered foliage consistent with the shared Profile woodland, plus a clearer two-line opening hint (**Tap to hop** / **Hold to jump higher**). The correction preserves controls/physics. The coordinator rechecked the corrected light ready state (`15-game-final-ready-light.png`), dark airborne state (`20-game-final-hop-dark.png`) and dark points/end state (`21-game-final-points-dark.png`); no blocking visual issue remained. Headphones are consistent across game frog poses.

Final corrected APK: `/tmp/kvekk-welcome/revision-2/kvekk-final-qa.apk`, SHA-256 `7cb1ad0fe52d30f83746b65c6d94aa22e4af27691b05241e29ceeaefcc07c3d3`; final build log is `/tmp/kvekk-welcome/revision-2/final-build.log`. The QA worker observed actual arena tap/hold airborne movement, collected a fly and saw **1 point**, collision→arena retry, Home→foreground explicit **Tap to resume**→arena resume, and Close back to About. Thus live collected-fly evidence now exists for this revision, unlike the original artifact.

Final dark Profile/game states were inspected. Profile reduced-motion screenshots `17-profile-reduced-a.png` / `18-profile-reduced-b.png`, captured 5.6 seconds apart, were byte-identical (SHA-256 `df9da0e4ad66b3c043eb227c8b11df80b12153cc05a8df94bb3437030a57ac38`); animation scale was restored to its original unset/null state. The coordinator inspected final dark source/folder/Ready states (`22-sources-dark.png`, `23-folder-dark.png`, `24-ready-dark.png`; see actual filenames in the output directory) without clipping/contrast blockers. Dark source setup retained the explicit zero selection; Ready completion entered Discover and replay completion returned to Help. No compact-height matrix is claimed. The designated QA worker performed all source-frozen builds and device checks; this documentation update performed neither builds nor device interaction.


### Revision-2 final identity, retained gallery and limits

Final isolated package: `app.mybooks.redesignqa`, `2026.10.31` / code `67`, debug certificate SHA-256 `54b177f07f8418ba0b4134f0e02aafb19d8732ba4a40ae53bee102def7d6fbf4`. The QA worker records final source-file hashes in `/tmp/kvekk-welcome/revision-2/final-source-sha256.txt`; final APK hash/log above identify the corrected artifact. The final assembly followed cosmetic tree/hint/point-label/headphone corrections; no physics changed after the 16-test gate. Device remained `emulator-5554`, `MyAudiobooks_API36`, Android 16/API 36 arm64, normal font scale `1.0`.

Use revision-2 gallery `01`–`10` for the revised light welcome/setup/Profile, `15`/`19`/`20`/`21` for final corrected game, `16`–`18` for dark/reduced-motion Profile, and `22`–`24` for dark source/folder/Ready. Files `11`–`14` show the preliminary game before the accepted tree/hint correction and should not be presented as final game artwork. All selected screenshots are stable task outputs under `output/kvekk-welcome/revision-2/`.

A nine-step game replay was diagnostic: seven passed, one stale hidden-wait check failed and one step was skipped. No automated full-game replay pass is claimed; actual manual lifecycle resume and collected-fly behavior were observed separately as described above. No live provider/server authentication, real folder import, successful system-cover-picker selection, physical keyboard or screen-reader session was performed for revision 2. Earlier isolated upgrade and cover instrumentation evidence remains specific to the earlier artifact and was not repeated or represented as new revision-2 coverage.

Cleanup completed: only QA app/test packages and task device fixtures were removed; the real `app.mybooks` installation remained untouched. Animation scale returned to original null/unset, font scale stayed `1.0`. No commit, release/version change, physical-device installation or hosted publication occurred.


## Revision 3 — serif display typography

**Complete: cosmetic-only compile and representative rendered checks.** The listener requested a serif font like the logo. The design contract recorded the Fraunces choice before source changes. Existing `WelcomeDisplay` uses now share a static bundled **Fraunces** face (`wght=650`, `opsz=32`, `SOFT=30`, `WONK=0`); body sans, existing sizes/spacing, illustrations, navigation and behavior are unchanged. The unreferenced Nunito font/license were removed, and Fraunces OFL is packaged at `app/src/main/assets/notices/fonts/Fraunces-OFL.txt`. Official source/provenance is recorded in the [design contract](kvekk-welcome-design.md#typography-revision-3--serif-to-match-the-logo).

The designated QA worker reports successful isolated app assembly. The coordinator inspected `output/kvekk-welcome/revision-3/01-welcome-light.png` and accepted the substantial serif at the existing title/subtitle/benefit sizes without clipping. No new unit or instrumentation tests are required or claimed for this cosmetic-only font swap; revision-2 logic evidence remains tied to its stated artifact. The coordinator also accepted the long-source-name image (`03-sources-long-name-light.png`) and dark Ready (`07-ready-dark.png`) at the existing sizes; no metric/clipping issue required correction.

Final artifact `/tmp/kvekk-welcome/revision-3/kvekk-qa.apk`, SHA-256 `ac7252b2dbf339414184f5b66bbfff11f62b8550e26462b7a8840fd30ecaa290`, is isolated `app.mybooks.redesignqa`, `2026.10.31` / code `67`, same verified debug certificate as revision 2. `/tmp/kvekk-welcome/revision-3/build.log` records `:app:assembleDebug` success in 6 seconds; `source-sha256.txt` records WelcomeScreen/font/OFL source identity. No new behavior-test run is implied.

Normal-font `1.0` on `emulator-5554` was inspected in seven retained captures under `output/kvekk-welcome/revision-3/`: `01-welcome-light.png`, `02-sources-light.png`, `03-sources-long-name-light.png`, `04-ready-light.png`, `05-welcome-dark.png`, `06-sources-dark.png`, `07-ready-dark.png`. The QA worker confirmed clear serif headings/benefits/source names, readable Audiobookshelf long label and an unclipped Ready title; body text/art stayed unchanged. App-native theme switching and replay to Ready were exercised; settings/game/provider behavior were not retested for this font-only change.

Cleanup completed: the task QA package was removed, the real app remained untouched, font scale stayed `1.0`, and no system settings were changed. No commit, release or version change occurred.


## Revision 4 — concise Ready and calmer illustrations

**Complete: cosmetic-only compile and rendered/route checks.** The [design contract](kvekk-welcome-design.md#copy-and-ready-revision-4) recorded this scope before source edits. Removed exactly the source-tile footnotes **Supported downloads vary by title, account and device.** and **Torrent downloads share your network address with peers.** Core provider descriptions, optional connections and downstream torrent consent are unchanged; no substitute warning was added elsewhere.

Ready now uses **All set**, no extra waiting sentence, and a single concise nonclickable note: **Early access** / **Thanks for trying Kvekk. Send feedback or report bugs in About & Help.** A 220dp calm single-frog listening scene remains the hero; the smaller 88dp square wizard/flask vignette sits beside the note text rather than forming a second wide scene. First-run **Browse books** retains the same Discover action; replay stays **Back to Help**. Accepted Fraunces, body text, other pages and behavior are unchanged. Final isolated APK `/tmp/kvekk-welcome/revision-4/kvekk-qa.apk`, SHA-256 `c7aa2eabf65d93e759d64929b900c2e587c6533c761110b28348e9a8d54d4ae0`, is `app.mybooks.redesignqa`, version `2026.10.31` / code `67`, with the same verified debug certificate as previous QA artifacts. `/tmp/kvekk-welcome/revision-4/build.log` records app `assembleDebug` success in 4 seconds; `source-sha256.txt` identifies the WelcomeScreen/artwork sources. No new unit/instrumentation run is claimed for the cosmetic scope.

The coordinator inspected/accepted `output/kvekk-welcome/revision-4/01-sources-light.png` and `02-ready-light.png`: both exact notes are absent, core descriptions remain, and the grounded headphone frog/compact square Lab note are readable without a correction. QA inspected `03-ready-dark.png` with clear alignment and no clipping. On normal-font `1.0`, `emulator-5554`, actual first-run **Browse books** entered Discover and dark replay **Back to Help** returned to About & Help. Game/provider/import behavior was not retested.

Cleanup completed: only the task QA package was removed, the real app remained untouched, no system settings changed and font scale stayed `1.0`. No commit, release or version change occurred.


## Revision 5 — serif page titles only

**Complete: cosmetic-only compile and normal-light visual check.** The design contract recorded this clarification before source edits. Fraunces is now applied exclusively inside `WelcomeTitle`. The Audiobook Library subtitle, benefit titles, provider names, group labels and Early access title return to original `MaterialTheme.typography.titleMedium` sans styling; Nunito is not restored. Latest copy, artwork, spacing, source-note removal and completion behavior remain unchanged. The Fraunces font/OFL remain bundled because page titles still use them. Only app compilation and normal-light Welcome/Ready/source typography checks are intended; no behavior-test rerun is claimed.


Revision-5 artifact `/tmp/kvekk-welcome/revision-5/kvekk-qa.apk`, SHA-256 `12214b877f70d0833869768893b01eea9f6828c2932a04a69aaff7bc4b55532f`, is isolated `app.mybooks.redesignqa`, `2026.10.31` / code `67`, with the same verified debug certificate. `build.log` in that scratch directory records successful app `assembleDebug` in 4 seconds; `source-sha256.txt` identifies WelcomeScreen. No tests were rerun for the cosmetic scope.

Normal direct navigation (no seeded fixture) produced `output/kvekk-welcome/revision-5/01-welcome-light.png`, `02-sources-light.png` and `03-ready-light.png` on normal font scale `1.0`. QA confirmed serif page titles and Material sans supporting roles without clipping; the coordinator accepted Welcome/Ready. Latest wording/art/layout remain intact. No dark/game/provider/import retest is claimed. QA-only cleanup completed, real app remained untouched, font scale stayed `1.0`, no system settings changed and no commit/release occurred.

## Revision 6 — shared frog eye and leg anatomy

**Complete: art-only compile and normal-text visual checks.** The [design contract](kvekk-welcome-design.md#shared-frog-anatomy-correction--revision-6) recorded the correction before source edits. The shared story frog now has a smaller visible far iris/pupil looking with the near eye, headphone clearance, and a continuous filled calf/ankle/foot contour in seated/hopping poses. Tiny navigation art, palette, layout, copy, typography and game physics are unchanged.

Isolated APK `/tmp/kvekk-welcome/revision-6/kvekk-qa.apk`, SHA-256 `f341435329cca65a3edf2785245ba414880714c78dd5f697b6bf3a2cc5893d8d`, is `app.mybooks.redesignqa`, `2026.10.31` / code `67`, with the same verified debug certificate as earlier QA artifacts. The designated QA worker ran `./gradlew -I /tmp/kvekk-welcome/revision-2/qa.init.gradle :app:assembleDebug`; `revision-6/build.log` records success in 3 seconds and `source-sha256.txt` identifies FrogArtwork. No new unit, game-flow or physics tests were run for this art-only correction.

Actual normal-navigation captures on `emulator-5554`, font scale `1.0`, are retained in `output/kvekk-welcome/revision-6/`: `01-ready-light.png`, `02-profile-light.png`, `03-game-idle-light.png`, `04-ready-dark.png`. QA confirmed visible eyes, unobscured far eye and connected near foot in both Ready themes, plus readable shared/mirrored Profile and game-idle poses without new clipping. The coordinator independently accepted Ready light and Profile; Ready light was shown inline to the listener. Hopping was checked in code but not rerun on-device for this correction; earlier game evidence remains artifact-specific.

Task QA cleanup completed; the real `app.mybooks` installation remained untouched, font scale stayed `1.0`, and no system settings changed. No commit, release/version change or publication occurred.


## Revision 7 — tranquil Ready pond and adaptive note placement

**Complete: isolated compile, final Ready light/dark and compact scrolling checks.** The [design contract](kvekk-welcome-design.md#ready-revision-7--tranquil-pond-and-bottom-anchored-note) recorded this scope before source edits. Ready’s hero becomes a tranquil forest pond with two or three small original square-eyed/logo-lineage geometric frogs, rather than the large detailed side-view character. Other page/Profile/game artwork remains unchanged. Ready orders the pond first, then centered burnt-orange **All set.** at 36sp/42sp Fraunces and centered Material sans **Go find your next listen!**, retaining the compact nonclickable Early access note and existing completion routes.

Only Ready gets a finite-viewport `BoxWithConstraints`/minimum-height scroll column with space distributed between title/240dp pond and bottom note. The note sits at the bottom of the content region, about 16dp above the independent Step5/button footer. Short-height content can scroll in full; no weighted child is used inside an unbounded vertical scroll. The coordinator accepted final `04-ready-final-light.png` (pond first, larger burnt-orange **All set.**, exact subtitle and bottom note). On a temporary compact portrait viewport of `1080×1500`, with font scale still `1.0`, QA used a geometry-corrected swipe to reveal the entire note above the fixed step/button without overlap; the coordinator accepted `06-ready-final-compact-note.png`, alongside `05-ready-final-compact-top.png`. The earlier inconclusive rotated landscape gestures were an input-coordinate mismatch, not a demonstrated product failure, and no layout workaround was added. Resolution/rotation overrides were restored. Final dark `07-ready-final-dark.png` also showed clear pond/frogs, correct title/subtitle and note above the footer without overlap. QA observed **Browse books** enter Discover and dark replay **Back to Help** return correctly. No broad behavior-test or release scope is claimed.


Revision-7 final isolated APK `/tmp/kvekk-welcome/revision-7/kvekk-final-qa.apk`, SHA-256 `9b21564dcbbc02f67068fee7e68ddb8374d47f4b8afea97252a00751fedf3336`, is `app.mybooks.redesignqa`, `2026.10.31` / code `67`, with the same verified debug certificate as previous task artifacts. `final-build.log` records successful `assembleDebug` in 4 seconds after the final title/order/subtitle change; `final-source-sha256.txt` identifies WelcomeScreen/artwork. No new logic/game/Profile tests were run for this focused composition change.

Use only final gallery `output/kvekk-welcome/revision-7/04-ready-final-light.png`, `05-ready-final-compact-top.png`, `06-ready-final-compact-note.png`, and `07-ready-final-dark.png`. Earlier `01`–`03` are superseded by the final title/order update and are not final landscape-pass evidence. Compact scrolling used corrected logical/physical input coordinates (`1500/2400` Y ratio); the test changed viewport height, not font scale.

QA cleanup completed: only task QA packages were removed; real `app.mybooks` stayed untouched. Physical `1080×2400` resolution/no override, original auto-rotation `1`, user rotation `0` and font scale `1.0` were restored/preserved. No commit, release or version change occurred.


## Final integration and signed candidate — 2026.11.01 / code 71

### Source and review fixes

The release worktree `~/.codex/worktrees/kvekk-welcome-release/myaudiobooks`, branch `codex/kvekk-welcome-release`, integrates this feature onto latest main `3288f49221fb27e5dad40a8a25a6233ecc3b38e8`. At verification it is **uncommitted on that base**, targeting source range `3288f49..v2026.11.01` and candidate Git ref `v2026.11.01`; that tag was absent on a fresh remote check. The original checkout and its unrelated dirty Audible/Cast/privacy/configuration edits were preserved rather than copied wholesale into this release.

Upstream Kvekk branding, `UserCover.kt`, the root `rememberChangeCoverArt` launcher, atomic cover update and custom-cover metadata protection were retained. The development-only duplicate `CoverArtworkStore` and its old DAO/storage instrumentation fixtures were excluded. Historical cover-helper evidence above therefore remains specific to the old development artifact, not the final release implementation.

Bounded final review found and resolved two lifecycle issues:

- A dedicated `WelcomeSessionHost`/saveable-state holder retains the welcome session when temporary routing hides its composition; explicit session completion resets it. This preserves draft/replay-step state through optional provider/native setup.
- `UserCoverStore` checks cancellation before committing, performs DAO attachment plus its local attached flag inside `NonCancellable`, and deletes only unattached new images on failure. Cancellation arriving after an actual database commit can no longer remove the referenced image. Existing image bounds, metadata/backup behavior and progress protection remain intact.

### Focused integrated checks

The designated QA worker reports **5 passing instrumentation cases** across session-host retention/reset, welcome/source preference persistence, cover-options current-state/dismissal, and both `UserCoverStoreTest` cases (existing private-copy/invalid-image behavior plus new cancel-after-commit attachment survival). The cancellation fixture delegates to a real in-memory DAO, commits, cancels the saving job before the dispatched result returns, then asserts the saved image still exists and progress remains intact.

An initial test discovery error exposed the pre-existing cover test's inferred Boolean return. Its signature was corrected to explicit `Unit`, and its isolated package guard now permits `redesignqa`; assertions were not weakened. The cover class reran successfully with **2/2** cases. Logs: `/tmp/kvekk-welcome/release-validation/debug-build.log`, `instrumentation.log`, `cover-instrumentation-rerun.log`, and `test-build-rerun.log`.

The integrated debug QA artifact (code `70`) had SHA-256 `7ca6ff22952f3287b8b47973160a66688ce3c8cfce1630aaf81753a1dc51b0bb`. Actual integrated Welcome/Ready and upstream-root cover callbacks were checked: Hide persisted the global setting, reopening offered Show, and image-picker cancellation returned to the same paused book. Selected screenshots are retained in release-worktree `output/kvekk-welcome/release/`. These checks are distinguished from the signed code-71 gate below.

### Single signed release gate

After integration/source freeze and allocation of the next version, the QA owner ran `python3 scripts/build_release.py` once. It exited **0** after **2m20s**: **1,002 JVM tests reported, 2 skipped, 0 failures/errors**; release lint **0 errors / 172 warnings**. The script verified the established release certificate and expected universal arm64/x86_64 and phone arm64 ABIs, and checked version history against 59 stable tags. Log: `/tmp/kvekk-welcome/release-validation/signed-release.log`.

| Signed artifact | SHA-256 |
|---|---|
| `dist/MyAudiobooks-v2026.11.01.apk` | `7d9940c8e1f22fa124e8a33e662634338b92c7d3e5a8a5067a66f125edc283d8` |
| `dist/MyAudiobooks-v2026.11.01-arm64-v8a.apk` | `0e8b50217edd710046dfe08ea1d478266c00c954b7cd6c7e2d49adb11640236c` |

`dist/SHA256SUMS` records both hashes. APK filenames retain the existing distribution convention; app branding is Kvekk. Documentation was finalized after the gate without further source changes. At this record's completion, the source remained ready for the authorized commit/tag push; CI/hosted results were **not checked**.

### Limits and cleanup

The final signed APK was not installed on a physical phone; only the emulator was reachable. No new live account/server authentication, real folder import, physical keyboard/screen-reader or protected-audio claim is made. Earlier revision-specific playback/game/visual checks retain their stated boundaries rather than being relabeled as signed-candidate device coverage. Native iOS remains pending in the existing handoff entry.

Only task QA packages/fixtures were removed. The real installed `app.mybooks` package (version `0.9.4` / code `18`) remained untouched; no clear/uninstall/install of that app occurred. Publication is the authorized next action, not an already verified hosted result.


## Revision 8 — four-page setup, reviewed imports and interactive woodland

**Complete: bounded revision-8 QA, visual review and cleanup; uncommitted and not released.** This batch is uncommitted on `2e3a7be097a35129afe2c00f56be0b136cc6629c`; the prior `v2026.11.01` deployment is a separate completed handoff. **No release is authorized for revision 8**, and no signed/hosted result is claimed. The [revision-8 design contract](kvekk-welcome-design.md#current-contract--revision-8-four-page-setup-and-interactive-woodland) preceded implementation; ownership ledger is `/tmp/kvekk-welcome/revision8/ledger.md`.

### Code and checks

Four native-pager pages replace five, with pill/dot progress, shared button/swipe transitions, settled-forward source apply and schema-2 migration of old steps 3/4 to Ready 3. Ready’s accepted art/title/subtitle/footer remain. Current second benefit is exact **Everything on device**; the Libby row title is simply **Libby**, with current library beneath and Change library. Final `17-welcome-final.png` and `18-libby-final.png` were accepted after the last combined build.

The integrated compile passed in **15 seconds**; **28 focused JVM cases passed** (game 11, Bluetooth chooser 3, folder helpers 4/root plan 2, welcome policy 5, discovery selection 3). **Eight unique focused instrumentation cases passed**: two folder preview/normalized-alias persistence cases, two welcome preference/migration cases and four Cast action/callback cases. The two affected folder cases passed again after the root-author inference correction; these are reruns, not additional unique cases. Final combined assembly passed in **7 seconds**. No broad suite, signed gate or hardware-routing result is inferred.

Root review adopted three concrete corrections: retain a visible/changeable download-folder destination button independently of the review action; give review checkboxes an 8dp text gap; and stop inferring a direct-child book’s author from the arbitrary root-folder name (depth 1), preserving standalone-folder inference. These preserve originals/progress and were incorporated before the final build. Existing partial-overlap whole-book exclusion and transaction-time normalized deduplication remain.

### Actual interaction evidence

Selected captures are under `output/kvekk-welcome/revision8/`:

- Welcome→Sources swipe, free preset, four-page Folder→Ready navigation, and live Libby directory search/select were exercised. The selected display label updated; selecting Deichman may retain the same library key, so this is not evidence of changing to a different borrowing institution.
- Real SAF review of a three-book QA folder showed candidates before any add. Horizontal gestures did not navigate the welcome behind its native review dialog. Cancel retained the destination; explicit Add imported three; reopening from Sources showed **0 new / 3 existing**. See `05-folder.png`, `06-folder-review.png`, `11-sources-duplicates.png`.
- Profile idle images `08-profile-idle.png` / `09-profile-idle-later.png` were identical over more than ten seconds. Rock revealed the question box; its later activation dispatched to Chrome onboarding, **not a verified loaded website**. Apple landing/log response are captured in `12-profile-apple-log.png`. `24-profile-kvekk.png` confirms the actual airborne frog and **Kvekk** response.
- The protected-book UI fixture’s output icon remained unslashed; its sheet kept the Cast restriction separate from Bluetooth/phone routing (`13-player-output-icon.png`, `14-output-protected.png`). Activating the API-36 system route action opened Android’s native chooser (`15-system-output-chooser.png`). Physical Bluetooth/receiver route success was not tested. Older/unavailable Android uses settings fallback, not a fake paired-device reconnect list.
- An actual held arena jump cleared the first log and caught one fly (`16-game-first-log.png`), complementing deterministic generated-hazard passability tests.

A bounded fresh-eye visual review passed with no must-fix finding. Recheck accepted final `17-welcome-final.png`, `18-libby-final.png`, and `19-review-final.png`, including exact copy, nonduplicated Libby naming, checkbox/text spacing and author inference. A tiny ordinary Profile scroll-edge remnant was deferred rather than changing global scroll behavior.

Motion evidence: Profile idle pair differed by **0% pixels** over more than ten seconds. Ready `20-ready-motion-a.png` / `21-ready-motion-b.png` differed by **0.11%**, localized to pond frogs/ripples and Lab bubbles while text stayed stable. With animator scale 0, dark Ready `22-ready-dark-static-a.png` / `23-ready-dark-static-b.png` differed by **0%**. Final QA APK `/tmp/kvekk-welcome/revision8/kvekk-qa-final.apk` has SHA-256 `d23298441a8f9300c9b4b73f9e7c149b8e47d337646d6a5e752821d717c14605`; app-source aggregate SHA-256 is `1d4778ef59a7e1a63a2fc53e0fa078cbf6673180462d42b5e8de01950f50c8da`. It is isolated `app.mybooks.redesignqa`, unchanged code `71`, with the same verified debug certificate as earlier QA packages. Logs are `/tmp/kvekk-welcome/revision8/build.log`, `instrumentation.log`, `final-build.log`, `final-folder-instrumentation.log` (affected folder rerun: 2 passed in 0.475 seconds). QA cleanup completed: only the isolated QA app/test, task Documents fixture and temporary device data were removed; scoped services stopped after durable screenshot retention. The real `app.mybooks` installation stayed at `0.9.4` / code `18`, untouched. Font scale `1.0`, native `1080×2400`, original animator scale null/unset and night mode `no` were restored/preserved. Final handoff is `/tmp/kvekk-welcome/revision8/final-evidence.txt`; no commit, version bump or release occurred. Background/new icon crossfade behavior is not established by those image differences; earlier artifacts retain their stated scope. No physical Bluetooth/Cast receiver, protected paid playback, physical keyboard/screen-reader session, live provider authentication or iOS behavior is claimed. Storage/Profile import entry wiring was statically reviewed; those routes were not all rerun.


## Final code-72 gate — 2026.11.01.1

Deployment was authorized for the whole batch after the later previews. Final source is based on `2e3a7be`, referenced as `2e3a7be..v2026.11.01.1` to avoid a circular commit hash. At this verification the tag had not yet been pushed; hosted/CI results were not checked.

Earlier 28-JVM/eight-device-case revision-8 evidence above belongs to its stated debug artifact. Subsequent Libby-card, edge-to-edge pond, progression and Profile refinements followed the listener’s minimal-compile/preview-first workflow rather than repeating that full interaction suite. Latest accepted Profile preview: `output/kvekk-welcome/revision8/35-profile-rapid-fire.png` (independent randomized-font Kvekk shots and blue gem). The listener accepted the game; after the explicit user-owned gameplay policy, agents performed **no additional gameplay testing**. Required pure JVM release checks are separate from manual gameplay verification.

The sole release owner ran `scripts/build_release.py` on the frozen final tree: **1,016 JVM tests, 0 failures/errors, 2 skipped**; release lint **0 errors / 175 warnings**; final Gradle gate **1m41s**. An initial gate stopped on a legacy auto-hop fixture that jumped into the new airborne hazard; the ground-aware correction retained 65 seconds, three seeds/two frame rates and over 20 variants including airborne passes. Its focused **17 cases passed**, then the full final gate passed. No new device/gameplay run was added to the release lane. Log: `/tmp/kvekk-welcome/revision8/release-72-final.log`.

The production/test/version snapshot remained unchanged across the successful gate: SHA-256 `af4d5344e4be6da373d7e6f606f2dce3a28718411575a2a89cf76193fb393ed9`. Packaging verified `app.mybooks`, `2026.11.01.1` / code `72`, non-debug established release certificate SHA-256 `0f627b0eaef4877011b1541d58cd0090e150ae9219bf0d83240b405f62038407`, universal arm64/x86_64 and arm64-only ABIs.

| Signed artifact | SHA-256 |
|---|---|
| `dist/MyAudiobooks-v2026.11.01.1.apk` | `9cbf028a6ae76450a5d879e8b729cfe75db30de8cfad8855584f5a29b78a9325` |
| `dist/MyAudiobooks-v2026.11.01.1-arm64-v8a.apk` | `35dcc33d36c65667651c4a6cedc57eb823317155ca31052fc9c5d81739d3f30e` |

`dist/SHA256SUMS` records both artifacts. No physical-phone install, hardware Bluetooth/Cast route, live paid-provider/protected playback or loaded website claim is added. The simulator remains available to the listener as requested; no release-lane device cleanup or further interaction was performed. The authorized next step is commit/tag handoff to CI, followed by stopping without deployment monitoring.
