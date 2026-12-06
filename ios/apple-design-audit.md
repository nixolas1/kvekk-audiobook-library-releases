# Apple design implementation and evidence ledger

This is the canonical checklist for the user’s app-wide Apple design goal, begun 2026-10-24. It supersedes the earlier Android visual-matching direction. Current delivery verification uses normal text, following the user’s repeated clarification; larger Dynamic Type remains an accessibility design consideration, not a claimed explicit user request or a reason to display enlarged test screens. Existing books, accounts, folder grants, recording identity, audio originals, download integrity and responsiveness remain invariants.

Historical starting baseline: source `06269320584fcafe463eb1566dc9405580c010d8`, documentation HEAD `923dbaef64cb6e7dd0a2423859c645a55761a98c`; development app 0.3.2 (5). Prior evidence in [native verification](verification-2026-10-24-native.md) remains historical functional evidence.

Last CoreDevice-confirmed installed artifact: source `953f092150bc26e25bd187de51ff2987bf2f9ab7`, pushed to `origin/codex/ios-native-design-0.4.0`; app `app.mybooks.ios` **0.4.0 (6)**. Corrected native regression run executed **260 tests, zero failures**. Signed installation and device inventory succeeded; device launch was denied because the phone was locked, and no unlock was attempted. This establishes artifact installation, not physical interaction, audio output, VoiceOver, or completion of the app-wide design audit. Later source-only repairs are listed separately below.

Latest published delivery: [0.6.3 (26)](https://github.com/nixolas1/kvekk-audiobook-library/releases/tag/ios-v0.6.3-26), exact source `3c6feaa2dea30ca4d4f8afb1feb5f58996423e16`, optimized **Release / -O** signed IPA SHA-256 `dfbc0512a28d0809e0f9a7b8d9ea05d1d9f691981abce4f94ef588a62ba779e2` (17,654,455 bytes). [Expansion geometry evidence](verification-2026-11-11-ios-0.6.3.md) records the reproduced native-cover snapshot jump and its removal using a large native sheet, actual interactive cancellation/minimization/reopen, nested Speed and Reduce Motion checks. The prior [0.6.2 constructor fix](verification-2026-11-10-ios-0.6.2.md) remains in place. No broad prior feature suite or hardware FPS claim accompanies this presentation-only patch.

Remote delivery: the 0.6.3 page/manifest/icon/full matching IPA/range were anonymously verified before the installer link was sent, followed by main and immutable GitHub release publication. [Sanitized transport receipt](verification-assets/2026-11-11/ios-0.6.3/anonymous-install-transport.json) excludes capability URLs. User-reported successful 0.4.2 OTA remains distinct from current 0.6.3 installation confirmation and last CoreDevice-confirmed 0.4.0 inventory. Private authenticated GitHub download alone is not Safari OTA.

## Current player motion

Native matched sheet presentation keeps the presenting Library stationary while the player expands from the tab accessory. Only the large detent is offered. Normal-motion interactive dragging can be cancelled or completed back to mini; artwork/title tap or upward swipe reopens. Reduce Motion uses ordinary system presentation and the explicit native Minimize button. Paused 0:02/1:30 and rate 1× were retained; the original Reduce Motion off setting was restored. Playback engine code is unchanged; physical replay, audio and universal smoothness remain unverified.

## 0.6 feature batch

Native discovery/rating/Following/series/language/topics/releases/activity, reviewed backup reconnect and file deletion, optional Libby/ABS/LT workflows and Cast/AirPlay are implemented with the [recorded boundaries](verification-2026-11-10-ios-0.6.0.md). Live credit routing and retained-agenda scope reconciliation were corrected after actual navigation. Fresh-eye sampled review found no remaining must-fix; source ISO-date/copy density polish is deferred. Local Cast pauses on background, streaming DSP limits are explicit, and physical receiver/audio/account/assistive behavior is not certified. Newer main's IOS-TEST-ROUND-20261110 UI refinements remain pending in the [canonical parity backlog](../docs/development/ios-parity-backlog.md); no blanket current-main 100% claim is made.

## Historical 0.5.0 integration batch

[Integrated release verification](verification-2026-11-10-ios-0.5.0.md) includes main's existing Kvekk branding/onboarding, native playback maintenance, Library/cover and Audible metadata improvements. Xcode 27.2 required bounded fixture-group resource and nullable ISBN-call compatibility corrections. No pending Android-only parity port or new design overhaul was included. The supported Xcode runner executed the completed non-output gate; actual audio output and paused preparation hit Simulator audio-device timeouts and were stopped, not marked passing. DEBUG paused presentation establishes visual layout only.

## Historical 0.4.15 source batch

[Concurrent native downloads](verification-2026-10-25-concurrent-downloads.md) defaults to two payloads with a persisted native 1–3 control. A stopped writer holds its capacity until checkpoint/join; simultaneous final audio attachment waits cancellably for the Library import slot. Actual original-audio transfers demonstrate the queue cap, independent progress and promotion after pause. Final integrated tests cover concurrent completion and cancellation while waiting. HTTP retains a separate queue, and each background transfer still needs its own system admission; multiple physical grants are not implied.

## Historical 0.4.14 source batch

[Slow native progress](verification-2026-10-25-slow-background.md) replaces 8,000-unit payload quantization with a consistent selected-byte work budget, preserving finishing milestones. Useful 16KiB blocks on a large recording now advance system progress, while idle polls do not fabricate work. Injected admitted-task expiration waits for checkpoint completion; actual slow native pause/resume retained saved pieces and matched the original hash. This does not prove physical admission or uninterrupted screen-lock operation; the OS can still expire stalled work and the exact phone failure cause remains unconfirmed.

## Historical 0.4.13 source batch

[Shared player artwork](verification-2026-10-25-player-artwork.md) replaces independent ephemeral player requests with a bounded cached loader shared by Library, player and system metadata. Metadata keys include author/cover changes without restarting audio. Actual normal-text Library/player views match; failed-network cache reuse, changed URLs, stale cancellation and policy are focused injected tests. The actual Faebound URL was unavailable and its exact phone failure was not reproduced; no physical offline/audio claim.

## Historical 0.4.12 source batch

[Completion validation](verification-2026-10-25-completion-validation.md) completes the admitted task synchronously at durable Ready before callbacks or asynchronous cleanup can race with expiration. Hash-proven native audio uses bounded actual decode probes; HTTP retains full decoding with a nonadvancing-read guard. Normal-text runtime checks verify a single native compact-player row, reachable bottom actions and Play without contradictory Finish Download. These scoped results do not establish uninterrupted physical background operation or a reproduced cause for the user's stall.

## Historical 0.4.11 source batch

[Multi-download local completion](verification-2026-10-25-local-queue.md) keeps complete queued work on the offline finishing path, independent of unrelated metadata lookup, waiting network admission or blocked-network policy. Targeted tests distinguish those live queue paths; the actual fresh task-only app fixture proves serial local completion of two valid original-audio recordings without peers. Startup normalization and that screenshot are not proof of a reproduced live user hang. Manual/cancel/incomplete exclusions remain.

## Historical 0.4.10 source batch

[Automatic local completion](verification-2026-10-25-local-finalization.md) introduced foreground/launch finishing of eligible full payloads, fresh offline hashing for legacy counters, actual attachment-gated Play and truthful exact-record transfer state. Its 64-pass/one-simulator-skip gate, actual valid/corrupt payload checks and immutable artifact remain historical evidence. No physical speaker output was inferred from PCM decode or Play visibility.

## Historical 0.4.9 source batch

[Continued background processing](verification-2026-10-24-background-processing.md) corrected processing-mode packaging and iOS 27 off-main submission/error handling, preserved an admitted normal handoff, and verified actual partial-block system progress. Its 70-pass/one-simulator-skip gate remains historical; no physical scheduler-cause or uninterrupted background guarantee was inferred.

## Historical 0.4.8 source batch

[Native background recovery](verification-2026-10-24-background-recovery.md) reserves admission for active payloads, preserves pending user intent through a checkpoint, and prioritizes previously active work when foreground returns after background refusal. Its 62-case passing run and actual Simulator refusal/recovery remain scoped historical evidence. Manual pause/cancel, removal, network restrictions, expiration and cold launch prevent unauthorized recovery.

## Historical 0.4.7 source batch

[Marketplace verification](verification-2026-10-24-marketplace-review.md) closed the sampled Stop Reading timing gap and repaired installation errors dismissing Review Source. Both request-lifecycle tests and exact-source failure→OK→retained-review→Retry checks passed. Exact source `da0a42a` and its artifact remain immutable; this does not certify live third-party package installation or VoiceOver speech.

## Historical 0.4.6 source batch

[Terminal feedback](verification-2026-10-24-terminal-feedback.md) and [download resume](verification-2026-10-24-download-resume.md) remain the current implementation’s prior evidence: 52 affected resume cases passed; the earlier 38-case terminal set overlaps and is not additive. Actual HTTP Range/checkpoint continuity and native retained-piece reuse were verified. HTTP cold-launch current-file recovery and uninterrupted physical background operation remain outside that proof. Exact 0.4.6 artifact source was `530175dab464950b2aad81b389694273fbc93719`; its published IPA/installer remain immutable.

## Historical 0.4.5 source batch

Direct Discover Lists, bounded actual-source filtering, native bulk audio selection, exact existing-acquisition routing, tracker-tier/DHT-state preservation and background-admission recovery remain documented in the [dated Goodreads/download evidence](verification-2026-10-24-goodreads.md#listening-source-and-download-batch--045-11). Its 68-case affected run and original-tone checks are historical evidence; 0.4.6 supersedes the earlier near-completion pause with a true 12.4% partial-transfer check.

## Current AD-01–30 completion reconciliation

This table supersedes historical initial statuses and earlier queues below. “Sampled verified” applies only to the named normal-text states and receipts; it is not an unqualified all-screen/all-trait certification. Evidence resides in `verification-assets/2026-10-24/apple-design-0.4.1/` and `apple-design-0.4.2/`; the detailed dated sections below explain actions and artifact boundaries. No new feature or universal matrix is inferred from a recommendation.

| ID | Current status | Evidence / remaining dependency |
|---|---|---|
| AD-01 | Implemented; broader text-size verification limited | Shared scalable SF/native controls; normal-text current/narrow samples verified. Earlier AX-size finding fixed, but large-text verification was curtailed by current user direction; no all-size pass. |
| AD-02 | Sampled verified |375ptSE3 portrait/landscape and current iPhone, player essentials reachable by scrolling (`traits-narrow-*`). Every long-content/keyboard combination is not asserted. |
| AD-03 | Sampled verified | Native3tabs; query/detail→Library/Profile→Discover retained navigation/results and paused 0:02 (`state-*`). Process-death restoration not covered by this gate. |
| AD-04 | Implemented; sampled verified | Native titles/back/close/toolbars across reviewed source, Libby, settings, player, marketplace and Files routes; no remaining confirmed fake-header defect. |
| AD-05 | Sampled verified | OS light/dark, semantic native surfaces and Increase Contrast (`traits-*`); legacy decoded appearance retained without app override. |
| AD-06 | Sampled verified; not exhaustive | Warm primary foreground ratios reviewed, actual menus light/dark/contrast readable. Not every secondary/error/disabled label numerically measured; no color-only selection in reviewed menus. |
| AD-07 | Sampled verified | Native tab/toolbar/menu/sheet material; actual Reduce Transparency produced opaque readable menu/tab (`transparency-*`). |
| AD-08 | Touch sampled; assistive dependency open | Full-row/off-glyph touch history plus actual native controls. Older QA context returned empty roots; fresh Release QA now returns app12nodes/7 meaningfully labeled buttons and Settings14nodes/10buttons+1textfield. This establishes reader capability, not actual VoiceOver focus/announcements/adjustment. Hosted audit remains infrastructure-blocked: actual Xcode/CoreSimulator version mismatch and isolated idb IDE-session handshake timeout before any test; see hosted-audit-diagnostic.json. |
| AD-09 | Reduced-motion sample and terminal-feedback implementation checked | Actual reduced-motion navigation receipt; 0.4.6 native source/file-picker alerts and scoped terminal summaries have38 affected native cases plus exact component failure/retry and category-empty checks. Actual VoiceOver speech/focus and universal animation timing remain unverified. |
| AD-10 | Implemented; account-only verification limited | Optional ABB account route and clear provider/cookie framing observed. No real credentials/sign-out or paid-account mutation; external provider pages outside full compliance claim. |
| AD-11 | Sampled verified | Native folder import/dedup/rescan/relinkCancel plus backup export/import/previewCancel and same-QA restore kept1/added0; hashes/progress preserved. Broader malformed/provider cases retain unit-test scope. |
| AD-12 | Compiled and sampled system presentation verified | Actual Home icon light/dark; unchanged source SHA, final CFBundleIcons/Assets.car/signature. Dedicated tinted/alternate-layer variants not claimed;0.4.3 phone icon not physically inspected. |
| AD-13 | Regression and bounded runtime verified |260 baseline+33 affected native tests, then346 unique merged cases; actual public-domain completed files/hashes, exact ABB metadata chooser/cancel. Hardware audio and every provider/account remain distinct unverified dependencies. |
| AD-14 | Verified build/availability gate | Local SDK API checks, simulator build and signed optimized physical0.4.3 build succeeded; iPhone-only/iOS26 guards retained. |
| AD-15 | Verified evidence labeling | Paused DEBUG player, standalone native tests, physical install and unavailable-device receipts explicitly separated; no visual-fixture audio claim. |
| AD-16 | Adopted judgment; reviewed | Native SF and restrained adaptive warm accent per latest user direction; book content identity retained. Reviewed normal-size Library/Profile/player/source frames, not pixel-identical Android claim. |
| AD-17 | Bounded source+signed-bundle reconciliation verified | Final optimized0.4.3 monolithic executable, linked dependencies and source-identical manifest reconciled (`goodreads-collections/release-privacy-0.4.3-9.json`); no new uncovered category confirmed. Not universal runtime/network privacy certification. |
| AD-18 | Sampled verified | Native source/account/file/backup/player dismissal; bookmark keyboard dirtyCancel→Discard preserved saved note; no stuck modal found in reviewed flows. |
| AD-19 | Sampled verified; title defect fixed | Library RemoveCancel and folderRelinkCancel preserved identity/progress/audio; single-book confirmation names title in source0609dba/release0.4.2. Not every destructive action executed. |
| AD-20 | Sampled source/torrent and Marketplace recovery verified | Bounded provider status, immediate metadata job with Pause/Cancel and real chooser; current lifecycle tests pass. Controlled exact-source Stop Reading suppressed a late cancellation-ignoring response. Installation failure→OK retained the review and successful retry; live third-party installation remains outside this gate. |
| AD-21 | Implemented; reviewed copy corrections verified | Provider names, truthful source availability, plain continuation message, neutral bookmark failure title and named-book confirmation. No exhaustive editorial certification. |
| AD-22 | Sampled input verified | Native URL and bookmark keyboard, Files pickers, Libby submit/selection; account secure fields source-reviewed, real account validation excluded. |
| AD-23 | Sampled RTL gate verified experimentally | Grounded installed-Xcode two-flag app-only probe produced actual mirrored controls/back/tabs and unflipped art (`rtl-twoflag-*`); normal restored. English-only bundle; no Arabic translation/all-bidi-content claim. |
| AD-24 | Sampled verified | Sort/display/source filter choose/reopen checkmarks, native source More Options→account/back, destructive outsideCancel; evidence `library-*` and source-menu frames. |
| AD-25 | Sampled verified | Native layers light/dark/contrast and actual Reduce Transparency ON/restoreOFF; not all surfaces/traits. |
| AD-26 | Visible controls implemented; content recommendation remains | Visible playback/setting/error information; no provider transcript contract found. Summaries are not transcripts; optional text alternatives remain recommendation, no invented ASR feature. |
| AD-27 | Latest explicit direction implemented/reviewed | Native scalable SF, native controls and restrained adaptive warm accent supersede historical blue-only instruction. |
| AD-28 | Implemented and sampled verified | Available local audio vs capability-only Download Sources vs Without Sources; metadata never labeled verified playback. |
| AD-29 | Actual persistence verified | Audible/ABB OFF→existing detail/search exclusion→relaunchOFF→reenable results restored; persisted-ID receipts. Initial zero-duration driver taps corrected without production repair. |
| AD-30 | Actual reported acquisition path verified | Exact Darth Bane906.6MB ABB record→immediate metadata progress→three M4B file choices→Cancel. No copyrighted payload selected. |

Remaining dependencies are explicit: current physical installation/reachability and hardware listening; assistive technology/hosted-audit execution; broader text-size verification under user policy; real paid/provider-account cases. These limits do not imply unfinished confirmed source defects or require inventing features.

## Interpretation and evidence standard

- **Must**: explicit user acceptance requirement or safety invariant; it does not imply Apple makes every recommendation mandatory.
- **Should**: cited HIG recommendation, retained with its original strength.
- **Judgment**: design implementation choice, not represented as an Apple rule.
- Status: `open-confirmed` means source establishes a gap; `verify` means runtime evidence is missing; `planned` means an agreed change awaits implementation; `not-applicable` requires a stated reason. Only artifact-specific evidence can close a verification item.

Skill: `~/.codex/skills/apple-design-skill/SKILL.md`. Reference citations below resolve under its `references/hig/` directory. Initial bounded review loaded code-audit plus accessibility, layout, typography, color, designing-for-ios, tab-bars, toolbars, liquid-glass and dark-mode. Secondary inventory review adds privacy, managing-accounts and app-icons; further component references must be read before implementation-specific claims. The liquid-glass reference is a curated companion, distinguished from direct Apple HIG pages.

## Requirements and historical initial findings

The findings/status column below records the initial review, rather than current unresolved source defects. The current-state reconciliation follows the evidence log; implementation does not close the per-surface runtime gates. All AD-01–26 requirements and later explicit AD-27–30 acceptance items remain tracked.

| ID | Strength | Applicability / requirement | Evidence and guideline | Status / acceptance |
|---|---|---|---|---|
| AD-01 | Must | Every reachable native surface supports Dynamic Type including AX5 without losing essential actions | `UI/ListenerTheme.swift:29–30` uses custom `fixedSize`; typography.md › Supporting Dynamic Type: “Make sure your app’s layout adapts to all font sizes.” | open-confirmed; replace fixed control/body typography, inspect normal and AX5 empty/populated/error/loading/modal states |
| AD-02 | Should | Adaptive layout on supported iPhone portrait/landscape and narrow widths | `project.yml` supports portrait and both landscapes; layout.md › Adaptability: “Be prepared for text-size changes.” Fixed toolbar/chip heights need per-screen review | verify; test smallest available supported viewport plus selected current iPhone, rotate with keyboard/sheets |
| AD-03 | Must / Should | Native top-level navigation preserving state | `UI/RootView.swift:25–73` custom retained layers and bottom HStack; tab-bars.md › Phone: tab bar “floats above content” and supports accessory; native TabView is agreed architecture | planned; three labeled tabs, back-stack/search state retained, compact player remains reachable |
| AD-04 | Should | System navigation titles/toolbars/back/close and SF Symbols | `UI/ListenerPresentation.swift:29–31` hides navigation bar and inserts custom top bar; toolbars.md › Navigation: “Use the standard Back and Close buttons.” | open-confirmed; replace wrappers and per-screen custom headers; verify close/back/swipe and nested sheet player routing |
| AD-05 | Should | OS-controlled light/dark appearance, semantic surfaces/labels and Increase Contrast | `UI/ProfileView.swift:90–105` custom four-mode selector; `UI/RootView.swift:48` forces appearance; dark-mode.md › Best practices: “Avoid offering an app-specific appearance setting.” | open-confirmed; remove selector/override while retaining decoded legacy preference compatibility; test live OS changes |
| AD-06 | Must | Legible text/icons and no color-only state | `UI/ListenerTheme.swift` custom hex roles; accessibility.md › Vision: contrast guidance 4.5:1 up to17pt and3:1 at18pt/bold; color.md › Best practices requests increased-contrast variants | verify; measure actual rendered foreground/background pairs in light/dark/increased contrast; use text/symbol state descriptions |
| AD-07 | Should | Let standard bars/sheets supply system material; content is not glass | Existing custom opaque bars bypass system material. toolbars.md › Best practices: “Reduce the use of toolbar backgrounds and tinted controls.” liquid-glass.md code-audit companion identifies hand-built bars | planned; no decorative glass cards or opaque material overrides; test Reduce Transparency |
| AD-08 | Must | Reliable touch regions and VoiceOver/adjustable controls | Prior full-row and48pt icon hit fixes are historical; `ListenerTheme.swift:67` has label contentShape; `PlayerControlStyles.swift` custom adjustable slider | verify; retain >=44pt primary targets, test off-glyph and blank-row taps, VoiceOver names/values/order/traits, native Slider adjustable behavior |
| AD-09 | Must | Reduced motion and meaningful focus/state announcements | `PlayerView.swift:13` and CompactPlayer already read reduceMotion; not app-wide proof | verify; inspect all animation/opacity hidden controls, Reduce Motion, loading/error/selection announcements and modal focus return; Assistive Access adaptation/difficult-to-recover action confirmation remains a separate unverified capability |
| AD-10 | Must | Optional accounts, clear secret handling/sign-out and provider identity | TorBox SecureField and Keychain copy; Audible/HTML provider-host-scoped web login. privacy.md › Best practices: “Request access only to data that you actually need.” | verify; preserve browser host/callback checks and ephemeral sessions; no real account mutation in QA; inspect fields, cancellation, disabled/error states |
| AD-11 | Must | Imports/backups clearly explain scope and destructive effects | FolderLibraryView copies originals; BackupSettingsView uses system import/export and confirmation | verify; keep original files, progress, identity and secrets exclusions; adaptive native forms, long filenames, denied/cancel/error and restore confirmation |
| AD-12 | Should | App icon remains identifiable in system presentations and appearance variants | Assets/AppIcon.appiconset/Contents.json declares one universal1024 raster, no appearance variants | verify; inspect pixels/mask/size, read app-icons guideline detail before choosing layered/alternate assets; compile and installed icon evidence required, no unsupported variant claims |
| AD-13 | Must | Preserve real audio/download functionality and crash/performance protections | Historical74 affected tests, public-domain Archive/official LibriVox files and settled related projection in native verification | verify; rerun affected regression subset on integrated artifact; repeated search/open/close/source switch CPU/physical footprint, free selection→Ready attachment, player actual output reported separately |
| AD-14 | Must | SDK/API usage is real and target-compatible | project.yml iOS26 minimum, iPhone only; Xcode27.1 previously compiled. SwiftUI native tabs/toolbars/search available locally | verify; inspect local SDK declaration/availability before adopting accessory/glass APIs; integrated simulator and signed physical compile |
| AD-15 | Must | Test evidence distinguishes real execution from visual fixtures | Simulator AVAudioEngine output has a reproduced environment fault; DEBUG presentation seed intentionally bypasses engine | open; label visual-only player captures; no speaker/physical playback claim from paused fixture, callback or install receipt |
| AD-16 | Judgment / explicit user direction | Quiet book-focused identity within native chrome | Approved brief: standard scalable SF for all interface typography and adaptive native system tint; book-spine artwork retains content identity | planned; critique hierarchy, density, empty-state primary action and cover treatment on rendered artifact |
| AD-17 | Must | Privacy inventory and distribution scope are explicit | No PrivacyInfo.xcprivacy found by initial file inventory; this alone does not prove one is required. Keychain services exist; no App Store submission requested | verify; audit actual required-reason API/data use and dependencies before adding declarations; no invented collection claims or new prompts |

| AD-18 | Must | Modal escape/cancellation and unsaved input | Every source/account/file/backup/player sheet; inspect presentation ownership, keyboard escape and interactive dismissal | verify; one coherent presentation at a time, standard Close/Cancel, no stuck loading or lost draft without appropriate warning |
| AD-19 | Must / Should | Destructive actions explain consequences and allow cancellation; reversible work prefers Undo where appropriate | Library/audio removal, account disconnect, folder relink and restore; preserve existing confirmations and safety transactions | verify; no unlabeled destructive icon or irreversible action without appropriate protection |
| AD-20 | Must | Loading is truthful, bounded and recoverable | Source20s budgets/completed-source status and download progress are existing guarantees | verify; loading→partial/terminal/error, Cancel/Retry, stale results never replace current query, progress determinate only when known |
| AD-21 | Must / Judgment | Clear consistent actionable writing | All titles, errors, empty states and confirmations; retain provider names and distinguish metadata vs audio | verify; concise context-appropriate labels (menu items use HIG title-style capitalization), explain problem and recovery, no raw secrets/URLs/errors, empty primary action |
| AD-22 | Must / Should | Appropriate input keyboard, persistent field labels, validation and secure entry | Accounts, URLs, public shelf IDs, marketplace, folder/import and backup forms; text-fields.md › Best practices: “Use secure text fields to hide private data.” | verify; native controls, URL keyboard where applicable, no API-key autocorrection, field/error accessibility, submit and keyboard dismissal |
| AD-23 | Must / Should | Layout direction and localized-length resilience | Every directional toolbar/row/time control; layout.md › Visual hierarchy recommends standard components for right-to-left reading order | verify; RTL pseudolocalization/layout direction, semantic leading/trailing and nonmirrored book artwork; no provider/filename rewriting |

| AD-24 | Must / Should | Real native menus/context menus and selection behavior | menus.md › Labels: “write a label that clearly and succinctly describes it”; Toggled items recommends checkmarks for current state | verify; open actual sort/source/filter/context/player menus, inspect grouped labels/icons/selected state/disabled items/destructive roles, choose and reopen, dismiss outside without accidental action; avoid redundant submenu depth |
| AD-25 | Must / Should | Runtime Liquid Glass layer and settings behavior | materials.md › Liquid Glass: “Don’t use Liquid Glass in the content layer”; standard components adopt automatically | verify; actual tab/toolbar/menu/sheet layers over scrolled content; no opaque bar paint or stacked imitation; inspect light/dark, Reduce Transparency and Increase Contrast with menu/sheet open, not only base screen |

| AD-26 | Must (control information) / Should (content alternative) | Hearing alternatives and visible audio state | accessibility.md › Hearing describes transcripts as useful for long-form media including audiobooks | open; playback/actions/errors must have visible equivalents. SourceModels carries summary/sourceURL and external handoffs, but no readable full-text/transcript contract was found. Summaries are not transcripts. Provider/user-supplied text alternatives remain a product recommendation; no cloud ASR or transcription engine is introduced in this UI batch; do not claim content-level hearing accessibility or fabricate transcripts |

| AD-27 | Must (explicit user direction) | Default interface typography and tint are native | User rejects brown controls, serif interface and bespoke player capsules | planned; scalable SF and adaptive system tint throughout control UI; distinctive book artwork only; refreshed normal-size captures required |
| AD-28 | Must (explicit user direction) | Search prioritizes actionable audio and separates unconfirmed/no-source metadata | Provider capability is not proof a particular book can play | planned; usable-source results first, separate clearly labeled Without Sources section; no extra provider fanout or invented verified playback |
| AD-29 | Must (explicit user direction) | Obvious persistent per-source disabling, including Audible | Profile direct Manage Sources, native named toggles; applied to search and recording lookups | planned; disable→search/detail excludes source→relaunch stays disabled→reenable restores, no account deletion/signout implied |
| AD-30 | Must (explicit user direction) | ABB result parity investigation uses actual Android/iOS comparison | Preserve source identity and safe external/file selection | planned; bounded diagnostic plus regression/live search evidence, no copyrighted payload download required |

### Per-surface coverage rule

AD-01/02/05/06/08/09/21/23 apply independently to every inventory row. AD-03/04/07 apply to each navigation or chrome-bearing surface. AD-24 applies to every menu/context/selection family and AD-25 to every floating navigation/control/modal layer. AD-18/19 apply to every modal/destructive subflow; AD-20 to every asynchronous subflow; AD-22 to every input form. The final evidence table must name each surface and tested state, not infer a pass from a shared helper change. Third-party sign-in/checkout pages are external-provider content: inspect reachable framing/cancellation/host identity, but report inaccessible account-only content as unverified; do not claim compliance or redesign provider pages we do not control.

## Reachable surface inventory and ownership

All paths below are relative to `MyAudiobooks/UI/`. Shared foundations apply to every listed surface, including loading, empty, error, populated, disabled and modal states. Separate embedded/system web content must be assessed without replacing provider authentication/security behavior.

| Surface family | Files / subflows | Owner and planned native treatment |
|---|---|---|
| Root and common chrome | RootView, ListenerTheme, ListenerMaterialIcon, ListenerPresentation, BookArtwork | library worker: TabView, NavigationStack, toolbars, semantic palette/type; preserve presentation environment contracts |
| Library | LibraryBrowserView, LibraryPresentation, LibraryProjection; filters/sort/grid/list/book actions | library worker: adaptive content and native menus/search; preserve book/recording identity |
| Discovery | DiscoverSourcesViews, DiscoveryBooksView, SeriesPicksView, PersonalDiscoveryStore, DiscoveryProjection | library worker: native navigation and adaptive recommendations; cached off-main projections remain |
| Source search/detail/selection | Sources/SourceViews, SourceOfferResultsView, CatalogBrowseView, CategoryBrowserView, SourcesSettingsView, SourceMarketplaceView, LibbyLibraryView; BookDetailView, BookActionsViews | library worker: native search/toolbar/sheet/form controls; explicit file choice, truthful recording facts and install-preview consent remain |
| Player | PlayerView, CompactPlayerView, PlayerSettingsSheets, PlayerControlStyles, PlayerMaterialIcon | listening worker: native Slider, adaptive AX5 layout, system materials/accessibility; no audio-engine rewrite |
| Listening records | BookmarksView, ListeningHistoryView | listening worker: snapshot bookmark action, scalable rows, linear history projection, native editing/actions |
| Transfers | DownloadsView, DownloadLinkView, TorBox/TorBoxTransfersView, Torrents/NativeTorrentViews | listening worker: native progress/selection/network policy, Ready Play and cancel/retry; confirm secondary transfer ownership with parent before overlap |
| Profile/settings | ProfileView (Profile, ProfileSources, AppearanceStorage, DownloadPreferences, shared ListenerSettingsRow), ProfileMaterialIcon | build worker: native List/Form, SF Symbols, OS appearance; preserve stored preference decoding and central playback routing |
| Account screens | Accounts/AudibleAccountView, AudibleLoginView, HTMLSourceAccountView; TorBox/TorBoxAccountView | build worker: native account forms/status/error/confirmation; retain secure browser and Keychain implementation |
| Imports/storage | FolderLibraryView, Imports/PublicShelfImportView; root system document picker | build worker: native selection/form/progress, adaptive long content; no import-service/data semantics change |
| Backup/help | BackupSettingsView, AboutHelpView, bundled third-party notices | build worker: native grouped forms/navigation/readable legal text; preserve portable preferences and excluded secrets |

## Verification capabilities and constraints

- Sole build/device/git owner: ios_install. No concurrent app build, source mutation during integrated freeze, or premature phone reinstall/publication.
- Existing local Xcode27.1, iOS26 deployment target, SwiftUI, XCTest unit/UI targets, selected persistent simulator `95058AAF-85CE-4227-99C4-5E12238A20C5`; iPhone only (`TARGETED_DEVICE_FAMILY:1`). iPad/macOS/watchOS are not advertised targets; adaptable iPhone widths and orientations remain in scope.
- Existing idb accessibility snapshots, grounded taps/swipes/screenshots and standalone native XCTest runner are available. CoreSimulator/IDE runner version mismatch means UI XCTest execution needs a discriminating readiness check; compilation alone is not an execution pass.
- Local XCTest SDK declares accessibility audit (iOS17+); AppleDesignAuditTests now exercises native Profile/storage at default and AX5 text with performAccessibilityAudit, pending hosted execution. VoiceOver actual listening/order, Switch Control, Full Keyboard Access, Assistive Access and hardware playback require their own evidence; AX-tree labels do not prove them all.
- Isolated `-qa-library <UUID>` namespaces preserve real user library/accounts. Explicit DEBUG presentation fixture supports player visual review without engine startup; it is not audio verification.
- Planned matrix: light/dark at default text; AX5 at minimum narrow and current iPhone widths; landscape, keyboard visible, Reduce Motion, Reduce Transparency, Increase Contrast; populated/empty library, search→detail→source→file selection→Ready, Profile/accounts/import/restore error and confirmation, full/compact player/bookmarks/history/settings.
- Current app has no first-party account creation or in-app payment implementation; Sign in with Apple, Apple Pay marks and app-owned account deletion are not applicable to those absent features. Existing external account websites may expose provider-managed creation/deletion; their authenticated contents remain unverified, not assumed compliant.
- Capture meaningful state after it is visible; include artifact/source identity, accessibility tree, tap coordinates and outcome. Record remaining unsupported/manual gates honestly.
- Final signed upgrade must retain `app.mybooks.ios`, profile and user data. Version chosen once at integrated freeze. Verify actual plist/icon/signature, install receipt and inventory/launch if connectivity permits. No App Store action.

## Implementation progress (not a verification pass)

- Profile is now native List/navigation links/SF Symbols; Storage and display uses native Form and follows OS appearance with no local theme selector. Legacy theme backup decoding remains unchanged for compatibility; Root owner removes effective override.
- Source account wrappers and Audible/HTML/TorBox account screens use native List/Form; secure web authentication and credential services unchanged.
- Folder library and public-shelf import use native List and navigation titles; file/book identity and service behavior unchanged. Backup/help use native Form.
- A required-reason API manifest now declares app-private defaults (CA92.1), app-container and user-picked file metadata (C617.1/3B52.1), elapsed timers (35F9.1), and capacity-before-download checks (E174.1). Reasons were checked against [Apple’s API reason reference](https://developer.apple.com/documentation/bundleresources/app-privacy-configuration/nsprivacyaccessedapitypes/nsprivacyaccessedapitypereasons). This is not an App Store privacy-label or blanket third-party data-collection declaration. Bundle inclusion remains a compile gate.
- Existing icon was visually inspected: centered book/play mark, full-bleed square background, no baked corner mask/text/hardware representation. app-icons.md › Layer design explicitly permits a flattened image; appearance variants may be system-generated. No new layered icon requirement is invented. Small-size/appearance/compiled/installed inspection remains pending.
- Local Xcode SDK confirms SwiftUI tabViewBottomAccessory declarations and XCUIApplication accessibility audit (iOS17+). Execution readiness remains unverified.

## Change log

- 2026-10-24: native secondary-screen source migration and hosted audit fixtures prepared; parse/plist/whitespace checks passed, runtime acceptance remains pending.
- 2026-10-24: initial source inventory and foundation/navigation/privacy/icon audit recorded; all verification gates remain open. Architecture approved by parent: native three-tab navigation, system appearance/colors, scalable system control typography, book-focused content identity.

## Integrated worker audit reconciliation

| Bounded audit | Findings mapped here | Source remediation delivered (runtime still pending) |
|---|---|---|
| Library/source A1–A9 | AD-01–09,13,18–25 | scalable semantic typography (historical SF/NY, superseded by default SF); native tabs/toolbar/search/navigation; adaptive list fallback; pushed book/source/credit browse; scoped file sheet; off-main local-search/saved-match/feed snapshots; real Menu/Picker/context actions |
| Listening L01–L09 | AD-01/02/06/08/09/13/18–25 | native full-player navigation and sliders with spoken units; adaptive compact/player forms; bookmark location captured on Add and dirty-editor confirmation; single-read immutable history rows; native download/transfer forms and cancellable input checks |
| Secondary inventory | AD-01–12,14/17–26 | native Profile/account/import/storage/backup/help surfaces; OS appearance; original secure auth and backup services retained; required-reason manifest |

Listening adds `PlaybackParityHistorySnapshotTests` (two cases); browse worker adds `NativeBrowseProjectionTests`. Run these plus affected source/offer/discovery, download state/direct retry, library/import/backup and playback-presentation suites on the integrated tree. Compile-only is not a test pass. Detailed worker scratch notes remain under `/tmp/audiobooks-iphone-parity/apple-design-{library-audit.md,listening-audit.json}`; this file owns the canonical requirements and final verdict.

Historical brown accent asset had light/dark and increased-contrast variants. Its worker token calculations against pure white/black (light6.13:1, dark11.38:1, light increased8.63:1, dark increased15.36:1) are superseded by native system tint and are not current rendered-contrast evidence. Interface typography is now scalable SF; serif book-artwork lettering is content, not interface typography.

## Secondary-screen verification queue

| Surface | Applicable checks | Implemented source change | Runtime evidence |
|---|---|---|---|
| Profile | AD-01–09,21,23 | native List, system title, labeled SF navigation/actions | pending default/AX5, dark and back-state |
| Sources/accounts wrapper | AD-01–10,18,21–23 | List/NavigationLink, scalable secondary text, no duplicate chevrons | pending account destination/cancel/focus checks |
| Storage/display | AD-01–09,11,18–23 | Form, OS appearance explanation, native Toggle/folder actions | pending picker cancel, disabled import, AX5 long folder |
| Download preferences | AD-01–09,20–23 | Form/Picker preserving policy API | pending selected-value change/persistence and large labels |
| Audible account | AD-01–10,18–23 | Form/search, scalable rows, explicit sign-out confirmation | pending fixture library, error/cancel and provider browser framing; real account mutation excluded |
| HTML account/login | AD-01–10,18–23 | Form + secure existing browser; sign-out confirmation | pending optional public state, modal cancellation, labels; private provider content unverified |
| TorBox account | AD-01–10,18–23 | Form, SecureField, existing disconnect confirmation | pending empty/error/fixture sign-in and cancellation |
| Folder library | AD-01–09,11,18–23 | List and native title, adaptive rescan actions | pending fixture choose/rescan/selection/relink warning/AX5; originals retained |
| Public shelf import | AD-01–09,11,18,20–23 | List and native title, existing accessible selection stack retained | pending fixture preview/select/cancel/import, long titles, RTL |
| Backup/restore | AD-01–09,11,18–23 | native Form; portable decoder unchanged | pending export/import cancel, restore warning, existing-library preservation |
| About/help/notice reader | AD-01–09,17,21,23 | Form, scalable legal reader, source query/privacy explanation | pending long text/links/notices/AX5 and dark |
| Icon/manifest | AD-12,14,17 | existing icon retained after source/visual audit; new local-use reason manifest | pending asset/resource compile and actual system presentation |

## Historical first integrated verification — superseded by corrected artifact

- Simulator build-for-testing succeeded on integrated frozen sources; actual app plist0.4.0/6 and bundled PrivacyInfo.xcprivacy verified. Scratch log `apple-design/build-simulator-initial.log`.
- Selected48 native test classes executed253 cases with zero failures. Includes new browse/history projection fixtures and existing source/deadline/matching/crash, import/backup, transfer/retry and stream decode fixtures. Scratch selection and `native-tests-initial.log` record exact scope. Hosted audio-output class is excluded for the previously reproduced simulator audio environment fault; no actual speaker output claim.
- Actual native Library and Profile captured. Initial blank transitional capture is superseded by `native-library-ready`/`native-profile-default`; app is interactive. Native tabs/search/system grouping render. Runtime caught an empty accessory material when no book is loaded and a prominent-button foreground override; these were corrections to the first artifact, subsequently incorporated into source `953f092`. They were not accepted design passes at that point.
- Narrow task-owned SE3 simulator created/booted: `2DD51B5C-5B8C-4A42-BDA3-91A94FE4B390`; existing simulator/device data preserved. Hosted accessibility readiness attempt is pending, not passed.

### Historical first runtime corrections — incorporated into installed source

User explicitly rejects brown controls and inconsistent interface fonts. This is product direction, not a claim HIG universally prohibits brown or serif. Shared owner switches control tint to adaptive system and interface typography to scalable SF; artwork remains distinctive. Native375pt AX5 Profile exposed avoidable word splitting from enlarged decorative leading icons; Profile now uses title-only native labels at accessibility sizes, without capping type. Navigation/action labels are made consistently title-style, while explanatory prose remains sentence-style. The corrected installed-source player capture and current-state evidence below supersede the earlier player appearance. Broader color/type/layout trait coverage remains open.

## Current artifact-specific evidence — source `953f092`, installed 0.4.0 (6)

Authoritative scratch receipts are under `/tmp/audiobooks-iphone-parity/apple-design/`:

- `artifact-0.4.0-6.json`: source `953f092150bc26e25bd187de51ff2987bf2f9ab7`, branch `codex/ios-native-design-0.4.0`, bundle `app.mybooks.ios`, version 0.4.0/build 6, strict signature verification passed. IPA SHA-256 `84ea0915bd81aeaa039463f87969a03b8c176787ad21c8c91e2e36c75867c426`.
- `install-0.4.0-6.json`: device installation outcome `success`. `apps-after-0.4.0-6.json` independently lists the same bundle/version/build. The locked-phone launch denial does not invalidate installation; it prevents a physical launch/interaction claim.
- `native-tests-corrected.log`: selected native XCTest execution completed **260 tests with 0 failures**, superseding the initial 253-case run. ABBSearchParityTests passed 3/3: actual bundled production manifest parses 9 sanitized generic public results; fresh registry enables ABB and preserves later disabling; an in-flight disabled source cannot republish stale results/groups. Source lifecycle deadline/partial/stale/cancellation regressions also passed. These are functional/source regressions, not a hosted accessibility audit or proof that every UI state was exercised.
- `installed-source-player-pixels.png`: actual rendered simulator player from the installed source, reviewed fresh-eye by coordinator and library worker. Default-size SF interface, compact native secondary actions, navigation-style chapter row and primary play hierarchy were accepted for this captured state. The player is an explicit paused DEBUG presentation fixture; it bypasses audio-engine startup and proves neither successful playback nor sound output. This is not a physical-phone screenshot.
- `installed-source-player-pixels.json`: automation reader returned an empty application accessibility tree. This is insufficient assistive evidence, not a demonstrated failure of native accessibility semantics. VoiceOver and hosted accessibility-audit execution remain unperformed for this state.

### Historical requirement reconciliation at installed0.4.0 checkpoint

Source migration addresses the initial fixed-font/custom-chrome/appearance/slider findings in AD-01/03/04/05/07/08 and explicit native typography/tint direction in AD-27. Native TabView, toolbar/navigation, full-screen player and scoped native settings/forms are implemented. Default player pixels provide bounded visual evidence only; they do not close those requirements across all surfaces or text sizes.

AD-13/14 have signed compilation/install and selected native regression evidence. AD-15 remains an explicit evidence boundary: no physical audio-output or playback claim. AD-28/29 have implemented search availability/source controls and native source-state regressions; complete user-facing search/detail/disable/relaunch/reenable journeys still need artifact-specific runtime checks. AD-30 has identical public Android/iOS search responses plus native 9-result parser/regression evidence; no copyrighted audio/torrent payload was fetched for the comparison. It does not prove every provider query or download succeeds.

The remaining AD-01–26 applicability rules continue unchanged. In particular, per-surface Dynamic Type/landscape, actual contrast/trait changes, VoiceOver/focus/adjustability, hardware and keyboard controls, account/import/destructive/cancel/error flows, RTL, real menu/material behavior, privacy/dependency review and hearing alternatives are not closed by 260 passing native tests or one accepted player image. No 100% or goal-complete verdict is recorded.

### Historical per-surface runtime map at installed0.4.0 checkpoint

| Surface family | Bounded current evidence | Remaining gate |
|---|---|---|
| Library/Profile | Native captures and initial interactive inspection; earlier transition/foreground/accessory defects corrected in source | Refresh full default/AX5/light/dark, actual menus, state retention and assistive interaction on corrected artifact |
| Full player | Accepted `installed-source-player-pixels.png`, normal-size paused DEBUG presentation | AX5/narrow/landscape, dark/contrast/transparency/motion traits, full scroll/action reachability; real audio separately |
| Compact player | Native source declares independent named >=44pt actions and system accessory ownership | Actual populated accessory pixels, hit regions, AX5/landscape, focus and press feedback |
| Speed/sleep/EQ/settings | Native sliders/Picker/Toggle/Form with labels and spoken units in source | Full sheet captures, slider VoiceOver increment/decrement commit, selected-state persistence, keyboard/focus and trait matrix |
| Bookmarks/history | Native snapshot/order tests; action-time bookmark location, dirty editor/discard and delete confirmation in source | Actual add/edit/save/cancel/delete/error, long note/AX5/keyboard, return-position/focus behavior |
| Downloads/direct link | Native progress/selection/retry tests and scoped native forms in source | Actual public-domain selection→Ready→Play, cancellation/retry/error, accessibility status/focus and long files |
| Native torrent/TorBox transfers | Native selection/progress/cancel controls in source; relevant state regressions included | Actual permitted transfer fixture states, selected files, pause/resume, uncertain remote creation recovery and assistive controls |
| Detail/source/search/menus | Bounded source/default-enable/disable/stale regression evidence, including ABB | Actual generic ABB-only search and detail source actions; all availability sections, disabled source discoverability, context/selection/menu states |
| Accounts/import/storage/backup/help | Native source migration and selected service/data regressions | Per-surface runtime queue above remains open, including modal escape, keyboard, errors, confirmations and private-provider boundaries |

### Post-install source-only corrections — not in installed953f092

- `UI/BookmarksView.swift:57`: shared error alert now says “Bookmark Action Couldn’t Finish”, accurately covering save and deletion failures. Exact copy-only repair; Swift frontend parse passed. No new test was needed. **Unbuilt and uninstalled** at this ledger update.
- Library worker reports frozen post-install repairs in `UI/LibraryBrowserView.swift` (Following title target >=44pt and named “Unfollow [name]” action), `UI/Sources/SourceMarketplaceView.swift`, `UI/Sources/LibbyLibraryView.swift` and `UI/Sources/SourceRequestLifecycle.swift` (cancellable/replaced requests, stale-response rejection and preserved import review). `SourceRequestLifecycleTests.swift` adds two regressions for noncooperative stale responses and cancellation preserving current review. Syntax parsing passed according to the worker; **not built, tests not executed and not installed** at this update. These changes are not part of installed source `953f092` or its 260-test run.

## 0.4.1 (7) acquisition and native-control delivery checkpoint

Latest user direction restores a restrained warm adaptive accent using native controls and standard SF interface typography; this supersedes the historical blue-only product direction in AD-27. Native AccentColor has light, dark and increased-contrast variants. No global foreground override is added.

- Focused updated native run: **33 tests, zero failures** (`native-tests-warm-handoff-final.log`), including marketplace/Libby generation cancellation, ABB persistence/stale results, availability classification, torrent admission and early metadata handoff. Earlier 260-case gate remains historical evidence for the unchanged baseline.
- Actual dark live search `Darth Bane` opened the exact reported ABB recording, Drew Karpyshyn, 906.6 MB, with all 9 source checks completed. Choose Files immediately navigated to visible metadata progress with Pause and Cancel Torrent. Public peer metadata completed and displayed the three original M4B file choices; zero files were selected and no audiobook payload was downloaded.
- Native More Options opened and Source Account (Optional) successfully navigated to the ABB account screen; no authentication or account mutation was performed.
- Normal light empty Library and dark Discover/Explore, detail, menu, account and file-list screenshots are in scratch `apple-design/warm-*.png`. These are bounded reviewed states, not a universal accessibility/material certification.
- Transfer continuation copy now says “Keep the app open to continue this transfer.” The condition and scheduler behavior are unchanged.
- Version 0.4.1 (7) is a new signed artifact; installation/upload receipts must be recorded separately from the already installed 0.4.0 (6), source 953f092.

### Release and persisted-source runtime receipt

- GitHub release [ios-v0.4.1-7](https://github.com/nixolas1/myaudiobooks/releases/tag/ios-v0.4.1-7) points exactly to source `b9c4408e3ffe43d5fee1c92426b2e1f60eccf58d`. Signed IPA:15,170,807bytes, SHA-256 `a5b2ebea20aead658f0a01c3f504a3950106a2be78dd9ff7222166eaa3a7ae33`; GitHub’s uploaded asset digest matches. Private authenticated download is available; this is not a verified Safari OTA endpoint. No0.4.1 physical install receipt exists.
- Source disabling was exercised in an isolated QA namespace through native Manage Sources switches. Both Audible and ABB were disabled; persisted IDs excluded both, the already-open detail removed ABB’s acquisition action, and current search exposed only Without Sources. Relaunch preserved both disabled switches. Re-enabling both restored persisted IDs and fresh Darth Bane ABB download-source results.
- An initial driver false start used zero-duration taps that did not actuate native switches. The alleged retained disabled offer was not a product defect: explicit0.3-second taps plus settled screenshots and persisted IDs established the real state. No production change was made for that false observation.
- More Options → Source Account navigated successfully and Back returned to detail. Torrent Cancel produced Cancelled with Resume and Remove Transfer; zero files were selected and originals/library audio were preserved.
- These simulator runtime captures use the same released production source except the final neutral continuation-copy change and version/build values, which were compiled and signature-verified in the released physical artifact. No current phone update is inferred from simulator evidence.
- Committed evidence: `verification-assets/2026-10-24/apple-design-0.4.1/`. Normal text only for this delivery. Remaining per-surface menu/material/assistive requirements stay open where no runtime receipt is recorded.

### AD-19 / AD-24 populated Library native menus

Normal-size dark isolated QA with the previously downloaded public-domain Jabberwocky: selected Title sorting, reopened menu and visually confirmed its checkmark; selected Book List display and reopened its selected state. Excluding LibriVox (official) removed the book from the visible filter, reopening showed it unchecked, and All Sources restored the book.

The correct Jabberwocky row’s native action menu opened Remove from Library confirmation. Its platform popover provided outside-tap dismissal rather than a visible Cancel button. Dismissing preserved book UUID8F047448-8B1B-40D3-9DE1-39F5DF016D3B, position2seconds, track0, unfinished flag, audio-directory identity and original MP3 SHA-25660330cd53ec95cd875f61b5112f53f5e5d6744547e51dcf84d0348009c679f7d. Read-only SQLite and file hashes corroborate this; no actual destructive operation ran.

One copy limitation remains: confirmation says “Remove from library for1books?” without the selected title and with incorrect singular grammar. No source change was made during this audit. Evidence `library-*.png` and `library-cancel-invariants.json` in the0.4.1 evidence folder. Artifact boundary remains the simulator candidate before final continuation-copy/version-only changes; released b9c4408 is unchanged. Device mutations stopped after this bounded flow.

### Post-release confirmation copy / Marketplace / Libby bounded check

The single-book native confirmation now names “Jabberwocky” (and plural selections use a count). Simulator build-for-testing succeeded; the actual title was rendered and dismissal cancelled without deleting the book. This source-only correction is not in immutable released0.4.1.

Marketplace: bundled ABB Preview Update opened a native Review Source sheet with version, website hosts and capabilities. Cancel dismissed it back to Source Marketplace without installation. A public delay URL returned unsupported-source validation before a Stop Reading tap could be observed; runtime Stop Reading remains **inconclusive**, not passed. Existing SourceRequestLifecycle cancellation/generation tests passed in the33-case gate. No repeated delay retries were used to infer success.

Libby: actual Oslo search returned Oslo Public Library. Submitting Bergen replaced results with Bergen-area directory matches. Requests completed too quickly to establish an overlapping live A→B race; injected stale-transport tests cover that specific invariant. Selecting Bergen Community College produced HTTP404 and a recoverable displayed error while Current Library remained Deichman. Selecting BCCLS then resolved and saved successfully. Cancelling native search, navigating Back and reopening Choose a Library retained BCCLS. Only isolated QA preferences were changed, with no library-card authentication or borrowing.

Screenshots are committed beside prior0.4.1 audit evidence. This simulator build includes the unchanged release source plus the title-copy fix, using0.4.1/7 locally; no new binary release or phone installation was performed. Device mutations stopped at the BCCLS reopened state.

### Normal-text native material / contrast / narrow layout sample (0609dba)

No rebuild was needed: the current simulator artifact includes source0609dba’s sole confirmation-title change plus the previously validated release production tree. Representative native Library sort menu was inspected in light, light+Increase Contrast and dark+Increase Contrast. Source detail acquisition/More Options menus were captured in light/dark with Increase Contrast both enabled and disabled. Native menu labels, selected checkmark and acquisition control remained readable in these reviewed frames; no clipping was observed. This bounded visual inspection does not substitute for all labels’ numerical contrast measurements. Prior exact primary fill+black glyph measurement on dark warm source control is10.22:1.

Paused DEBUG player presentation was inspected on the current iPhone in light and dark+Increase Contrast with Jabberwocky, and on the task-owned375ptSE3 in portrait and landscape at normal text. In the shorter landscape viewport and narrow portrait, scrolling reached the native slider, play/skip and Speed/Sleep/Equalizer controls. The landscape raw simulator screenshots retain portrait bitmap dimensions with rotated content; they depict an actual landscape layout, not resized artwork. These are visual fixtures and do not claim speaker output.

Both simulators restored to portrait, light appearance, normalLarge content size and Increase Contrast disabled; settings receipts are committed. No physical-phone setting changed. Reduce Transparency remains unverified in this batch: documented simctl UI options expose appearance, contrast and content size but no transparency setter. This is a tooling limitation for this attempted route, not a claim that system Settings cannot provide another route. No source code changed and no release was replaced.

### AD-25 Reduce Transparency actual Settings follow-up

The previous simctl-only limitation is superseded for this representative gate by actual Simulator Settings UI: Accessibility → Display & Text Size → Reduce Transparency. Screenshot confirmed the original switch OFF, then ON after an explicit native switch tap. Returning to current0609dba’s source detail/native More Options menu showed opaque white menu material and opaque tab/navigation controls with readable labels and source actions at normal text. No clipping or missing action was observed in this sampled light state.

The switch was restored OFF through Settings and visually confirmed before returning to the app. No private defaults, undocumented setter, real-phone change, source edit or rebuild was used. This closes the attempted representative Reduce Transparency material check, not all surfaces/traits or VoiceOver behavior. Reduce Motion remains unverified and unchanged. Evidence: `transparency-before.png`, `transparency-enabled.png`, `transparency-app-menu.png`, `transparency-restored-off.png`.

### AD-22 / AD-24 Backup native picker and restore cancellation

In the isolated public-domain Jabberwocky QA library, Export opened the native destination picker and its Cancel returned to Backup without an error alert. Import opened the native Files picker and its Close/Cancel returned without error. A second export saved a valid2KB QA backup locally to On My iPhone; no iCloud/account destination was used. Selecting that exported file from native Recents opened the explicit Restore This Library Backup? confirmation. Outside-tap dismissal cancelled the native popover without running Restore.

Read-only SQLite rows and audio file hashing before/after these actions matched exactly: bookUUID8F047448-8B1B-40D3-9DE1-39F5DF016D3B, titleJabberwocky, position2seconds, track0, unfinished, audioDirectory49F40B3D-B318-40BC-ABEB-A8BB4D123E67, originalMP3SHA25660330cd53ec95cd875f61b5112f53f5e5d6744547e51dcf84d0348009c679f7d. Export may capture portable preferences as designed; this comparison concerns book/progress/audio preservation. No destructive restore or real-user data operation occurred.

Evidence: native picker/preview/cancel screenshots plus `backup-before-invariants.json` and `backup-after-invariants.json`. Current0609dba simulator artifact; no rebuild, new source change, release replacement or phone mutation. Device actions stopped after preview cancellation.

### AD-11 same-QA backup restore roundtrip

After the cancellation gate, the locally exported2KB backup was selected once more and Restore Library explicitly confirmed in the isolated QA namespace. Restore App Settings stayed ON; the backup was exported from those same QA settings. Actual result alert: “Added0books; kept1existingbooks.” Read-only persisted record fields and original MP3 hash matched the pre-export baseline exactly. No new record, progress loss, audio replacement or real-user/cloud operation occurred. This verifies a same-fixture keep-existing roundtrip; it does not claim every cross-platform/malformed/large-backup case or excluded account credentials were exercised here. Evidence `backup-roundtrip-result.png` and `backup-roundtrip-invariants.json`; no source/build/release change.

### Player sheets and bookmark draft cancellation (paused QA)

On the existing public-domain Jabberwocky paused DEBUG presentation, native Speed changed1x→1.25x, closed and reopened showing1.25x, then restored1x. Sleep Mode toggled ON, closed/reopened ON and was restored OFF; no sleep timer or playback started. Equalizer Enable toggled ON, closed/reopened ON and restored OFF. Decoded persisted playback preferences after the checks equal the complete before snapshot, not only those three fields.

Native Bookmarks → Add opened the editor at File1,0:02. Keyboard input saved “QA saved moment” / “Original QA note”. Editing its note to an unsaved replacement and tapping Cancel showed Discard Changes; confirming discard retained the original saved note. Read-only stored bookmark confirms original note and position2000ms on track0 for the same book UUID. Back returned to the paused player at0:02. No Play or bookmark-seek action was invoked; this tests controls, persistence and draft safety, not audio output. The explicitly named QA bookmark is retained as audit fixture; real-user bookmarks were untouched.

Evidence: `player-*-retained.png`, bookmark keyboard/discard/retained and player-return screenshots, `player-bookmark-invariants.json`. Current0609dba simulator production artifact; no build, source correction or new release. Device mutations stopped after returning to the paused player.

### Reduce Motion actual Settings functional gate

In Simulator Settings → Accessibility → Motion, original Reduce Motion was OFF, explicitly enabled ON and visually confirmed. With it ON, the normal-text paused QA app successfully presented/closed native Playback Speed, minimized full player to its native accessory, switched to Profile, pushed Playback preferences and navigated Back. No action depended on perceiving motion; visible titles, selected tab and controls established the destinations. No playback was started.

A52.67-second15fps/half-resolution idb recording (`motion-native-navigation.mp4`) records this functional sequence; stills separately record switch/destination states. This evidence does not assert a measured animation curve/duration, all transitions’ compliance or user motion comfort. Reduce Motion was restored OFF in Settings and confirmed; other auto-play/cross-fade/cursor preferences were left unchanged. No VoiceOver toggle, private setter, phone setting, source edit, build or release replacement. Current0609dba simulator production artifact; app returned to foreground at normal text.

### Folder import / repeat rescan / relink cancellation

A task-owned local On My iPhone folder contained a byte-identical copy of the already verified public-domain Jabberwocky MP3; no cloud or user folder was accessed. Native Files folder selection worked. In the existing QA library, content-hash matching correctly reported Already Imported with0 selected and retained the preexisting2-second recording. A separate fresh isolated namespace then exercised actual Import Selected: Added1,kept0,failed0. Repeated Rescan kept exactly one book, UUIDEA746B09-1626-4155-9C47-329E8A8E88BA, and showed Already Imported/selected0.

Changing only that task-owned original’s modification time by5seconds (no byte change) exposed Files Changed and Relink This Recording. The native confirmation explained copy/position/download effects; outside-tap Cancel dismissed without relinking. Original timestamp was restored, and Rescan returned Already Imported. Read-only records prove the new book identity/position stayed stable, original and managed MP3 SHA-256 remained60330cd53ec95cd875f61b5112f53f5e5d6744547e51dcf84d0348009c679f7d, and the preexisting QA record/progress/audio remained unchanged. No duplicate managed copy appeared. Evidence includes before/after invariants and native picker/import/relink frames. No source edit or build; device actions stopped after restored rescan.

### AD-17 bounded privacy source review

Read-only review confirmed the app manifest declares the four observed required-reason API categories: private preferencesCA92.1; file timestampsC617.1/3B52.1; elapsed-time35F9.1; capacityE174.1. No missing category was confirmed. SwiftSoup source search found no additional reviewed required-reason API category; native archive stat/fstat/lstat use is covered by the file-timestamp review. Keychain non-synchronizing/device-only storage, HTTPS allowlists/ephemeral requests, backup secret filtering and disabled FFmpeg networking remain source evidence. Final linked-binary/manifest reconciliation is still unverified; absence of a separate dependency manifest was not treated as an automatic defect.

### AD-03 tab state and AD-23 RTL mechanism attempt

Normal-text isolated Jabberwocky QA: Discover searched Jabberwocky and opened the distinct public-domain source result The Jabberwocky of Authors. Switching Library → Profile → Discover retained that exact detail navigation. Back restored the original Jabberwocky query/results; reopening the native mini-player retained current Jabberwocky paused at0:02. Captured destination/query/player states prove this bounded live-session retention, not process-death restoration.

For RTL, Apple’s [archived internationalization testing guide](https://developer.apple.com/library/archive/documentation/MacOSX/Conceptual/BPInternational/TestingYourInternationalApp/TestingYourInternationalApp.html) documents the iOS app launch argument `-AppleTextDirection YES`. An app-only simulator launch used that argument; actual player and native Library/root chrome remained left-to-right. Therefore RTL mirroring **remains unverified**; this attempt did not establish a working RTL test state or a source layout defect. Current [Xcode localization testing help](https://help.apple.com/xcode/mac/current/en.lproj/dev499a9529e.html) describes scheme-level RTL pseudolanguages, but no guessed/private replacement launch switch was applied. No screenshot flipping or global language/defaults mutation occurred.

App was terminated and relaunched normally without the RTL argument, preserving the isolated namespace and paused fixture. Evidence: state-retention screenshots plus `rtl-player.png`, `rtl-root-attempt.png`, `rtl-launch-receipt.json`. Current0609dba simulator production artifact; no source change, build or release replacement.

### AD-08 / AD-23 current capability discriminator

Current idb accessibility-tree capture was compared with native Settings on the same simulator/companion: both returned one Application node with zero frame and no children, while screenshots showed rendered interactive UI. This establishes a reader-wide limitation for this attempt; it does not establish app controls are inaccessible, nor prove VoiceOver works. The previously incompatible hosted audit was not blindly rerun.

Actual built app declares development regionen, no explicit CFBundleLocalizations and no.lproj folders. This audit does not invent an Arabic translation requirement. Local Xcode27.1 framework strings confirm its RTL pseudolanguage selector and related launch-mapping strings exist, but they are insufficient to establish a safe scheme encoding. One native-tool attempt to access Xcode returned: “The Mac is locked and automatic unlock could not unlock it.” No unlock action/request, scheme edit, Mac language change or guessed force-layout flag followed. App foreground was restored.

Next supported RTL route remains actual Edit Scheme → Application Language → Right-to-Left Pseudolanguage when Xcode UI is accessible, preserving/restoring the task scheme. RTL runtime mirroring and assistive reading remain unverified. Machine-readable capability receipt: `ax-rtl-capability.json`. No source edit, build or release change.

### AD-23 successful grounded experimental RTL probe

A second, distinct app-only experiment was grounded in installed Xcode27.1 IDEFoundation’s scheme/launch mapping context: consecutive literal options `-AppleTextDirection YES` and `-NSForceRightToLeftWritingDirection YES` alongside pseudolocalization options. Both were passed once to the isolated QA app. This is an experimentally validated current-runtime probe, not a claim that the archived iOS documentation specifies both options. No scheme encoding, production layout override or global language/default change was invented.

Actual pixels now mirrored: player title/close, chapter row chevron, elapsed/duration slots, skip/secondary-control order; Library title/search leading edge, book cover placement and tab ordering. Cover artwork remained readable and unflipped. Tapping Speed in its mirrored right-side location opened the correct native panel, right-side Close dismissed it, minimizing reached mirrored native tabs, left-side Profile opened correctly, Playback pushed and its right-side Back returned. Normal-text controls stayed legible in these sampled states.

App was terminated and relaunched without either flag; actual screenshot confirms normal left-side player close/title and Speed-left/time-slot ordering restored at paused 0:02. This supersedes the earlier unverified RTL result **for this sampled layout/action gate only**. It does not establish Arabic translation, every bidirectional-content case, assistive focus or all screens. Evidence: local mapping context, `rtl-twoflag-*.png`, and `rtl-twoflag-receipt.json`. No code, build or release change.

### 0.4.2 (8) signed delivery boundary

The sole production-code change after released0.4.1 is the runtime-verified named-book/singular/plural confirmation title. Version/build is now0.4.2/8. Signed physical build succeeded; actual Info.plist bundle/version/build, strict deep signature, registered-device development profile/team/expiry and icon compilation were verified. No repeated backend suite was run for this copy-only change; the previous focused33-case and baseline260-case receipts retain their stated scope.

Actual simulator Home Screen showed the unchanged book/play AppIcon in system light and dark appearance, with normal text. The source icon SHA-256 is c33d2292d7688f4afb50121a8f182168af863765eba4c3427051f08a578346ea; final signed bundle CFBundleIcons names AppIcon and includes compiled Assets.car. These screenshots depict the prior simulator build using identical icon content, not installation of the new physical artifact. Appearance restored light. No dedicated tinted icon variant or currentphoneinstallation is inferred. Signed-bundle receipt and icon frames: `verification-assets/2026-10-24/apple-design-0.4.2/`.

### Final0.4.2 release / signed-bundle privacy receipt

GitHub release [ios-v0.4.2-8](https://github.com/nixolas1/myaudiobooks/releases/tag/ios-v0.4.2-8) targets exactsourcef9a9d7ee95273bef1ad2ebc04b0a6d3de91f1767. SignedIPA15,171,803bytes, SHA-256b46e61accd561f29a89929972276162adb571a78ce0f0c4ab78558d7804780ec; GitHub’s uploaded asset digest and size match. Release0.4.1 remains unchanged. No wireless installation was retried or confirmed; private GitHub release is authenticated download, not verified one-tap OTA.

Read-only final signed-bundle reconciliation found rootPrivacyInfo identical to source (SHA-256a4cee33982aa5f76abc5195f81ad00a35ebe790144362cbede6124de6c81da63). Four observed required-reason categories match the reviewed source inventory. No separately embedded Frameworks folder; implementation resides in signed MyAudiobooks.debug.dylib, containing the known SwiftSoup/SharedCore/FFmpeg/NativeTorrent bridges. Bounded undefined-symbol review found stat/fstat/lstat,clock_gettime,sysctlbyname andNSUserDefaults references; no new uncovered category was confirmed. System Apple/Swift/C++ dependencies do not imply unreviewed third-party embedded frameworks. This closes that bounded signed-bundle/source reconciliation, not universal dynamic collection/network privacy proof or App Store review certification.

Artifact, GitHub asset and privacy receipts are committed under `verification-assets/2026-10-24/apple-design-0.4.2/`. Remaining assistive/hardware/account/provider and broader surface checks retain explicit limitations; no blanket goal-completion claim.

## Post-delivery Release sampling

The unchanged `fbd8098` optimized0.4.3 simulator artifact was sampled at normal text on its task-only SE3 simulator. The fresh AX probe returned12 app nodes including7 labeled book/action buttons, and14 native Settings nodes including10 buttons plus1 text field. This supersedes the older empty-reader finding for this simulator only. Sampled labels combine book, author and Find Listening Sources. It is not VoiceOver traversal, focus/announcement/adjustable-control verification or a hosted accessibility-audit pass. Current idb offers AX inspection/actions, not a VoiceOver/audit command; the SDK audit still requires working hosted runner integration.

Settled Goodreads rows were reviewed dark and in light Increase Contrast. Actual author contrast was5.937:1 dark and5.967:1 with Increase Contrast; default light author3.439:1 is recorded alongside that system contrast fallback. Titles and listening actions also met the sampled minimum in these captures. This covers three row roles, not every AD-06 surface. Original light appearance, disabled Increase Contrast and normal default text were restored. [Trait/AX receipt](verification-assets/2026-10-24/goodreads-collections/release-qa-ax-dark-probe.json) and [pixel measurements](verification-assets/2026-10-24/goodreads-collections/goodreads-secondary-contrast-traits.json) retain exact boundaries.

The final signed Release privacy reconciliation found the monolithic executable and root manifest byte-identical inside the IPA, no debug image or embedded third-party frameworks, and the same reviewed required-reason categories. Manual-stream free-space rejection remains within the existing capacity declaration. [Receipt](verification-assets/2026-10-24/goodreads-collections/release-privacy-0.4.3-9.json). This is not blanket runtime/network privacy certification.

Remaining concrete verification dependencies are actual VoiceOver/focus/adjustable-control behavior, working hosted audit integration, physical audio/route/interruption behavior, and account-required provider journeys. Large-text coverage remains limited by the current normal-text-only verification direction. These are separate from the passing bounded source/list/import/download/menu/trait gates; no universal all-screen matrix or new optional feature is inferred.

## Hosted audit causal diagnostic

A bounded normal-text-only diagnostic established why the SDK audit remains unexecuted. Xcode27.1 cannot select a concrete simulator because its IDE requires CoreSimulator1174.9.2 while the installed service is1171.7. The idb alternative first lacked the matching SDK Swift XCTest support library and separately failed in private filtered-test identifier construction. A scratch one-case bundle, with matching SDK paths and no filter or enlarged-text method, bypassed both issues and loaded successfully. It then timed out45seconds in `XCTestDriver._prepareTestConfigurationAndIDESession`, before any test case or `performAccessibilityAudit` call began. This is a runner/session dependency, not a passing audit or an app accessibility assertion failure.

[Sanitized diagnostic](verification-assets/2026-10-24/goodreads-collections/hosted-audit-diagnostic.json) and [short excerpts](verification-assets/2026-10-24/goodreads-collections/hosted-audit-excerpts.txt) record the boundary. Further hosted attempts stopped. Original normal light/default text and disabled Increase Contrast were restored; released source/binary/tags and the clean app data were preserved. A single read-only CoreDevice check found the phone unavailable. Actual VoiceOver/focus/adjustment and hardware verification remain separate dependencies.

## Bookmark failure recovery correction

A further concrete error-presentation defect was fixed: BookmarkEditor save failures previously inserted inline text without an explicit native announcement path. The editor now uses a native error alert and preserves its draft through OK and retry. The affected app compiled and12 focused native cases passed. An exact-source component fixture with actual keyboard input verified failure→alert→OK→same name/note→successful retry and dismissal, with exactly one successful save. [Dated evidence](verification-2026-10-24-bookmark-error.md). This strengthens the sampled error-recovery gate; actual VoiceOver speech remains unverified. The fixture uses a separate app/data namespace and does not mutate the real library.

The supported non-sudo setup alternative was also tested after confirming the current Xcode license was already accepted. `xcodebuild -runFirstLaunch` exited75 in0.63seconds with “Authorisation is required to install the packages.” This directly establishes the remaining authorization prerequisite, rather than inferring it only from a non-root user ID. Existing Apple-signed27.1 resources include the IDE-required CoreSimulator1174.9.2, but installation did not proceed. [Short setup receipt](verification-assets/2026-10-24/bookmark-error/supported-setup-prerequisite.json). No failed audit was repeated after this setup attempt.

## Terminal-feedback batch — 0.4.6 (12)

Current query/download/import completions now post one foreground-visible terminal summary, suppressing canceled, stale, duplicate, historical and offscreen results. Native source-acquisition alerts rely on platform alert semantics, without a duplicate announcement. File-selection failure keeps the selected subset and book available for retry. Categories distinguish loading from a completed empty result and offer Try Again.

The [dated verification](verification-2026-10-24-terminal-feedback.md) records 38 unique affected native cases and exact-source component checks. The picker’s controlled failure→OK retained 1/2 selected files and retry succeeded for the same recording; an empty category response and retry both terminated without a spinner. These are posting/state/UI evidence, not actual VoiceOver speech or universal accessibility certification.

### 0.4.6 resume follow-up

The [bounded download-resume verification](verification-2026-10-24-download-resume.md) adds 52 passing affected tests, an actual Foundation Range/ETag checkpoint roundtrip, and an actual isolated native torrent pause at 12.4% with retained verified pieces omitted from resumed peer requests. HTTP explicit-pause checkpoint/URL reuse was repaired; native rechecking and persistent byte totals are now stated truthfully. This is not a promise of uninterrupted physical background transfer or HTTP partial-file recovery after app relaunch.

0.4.6 (12) delivery is now published from exact source `530175d`: [release and bounded verification](verification-2026-10-24-download-resume.md). Anonymous HTTPS delivery matched the signed IPA’s full digest; this establishes installer transport, not actual phone installation. Previous releases remain immutable. The audit’s outstanding hardware/assistive-technology limitations are unchanged.

### AD20 Marketplace recovery follow-up

The [bounded marketplace verification](verification-2026-10-24-marketplace-review.md) establishes actual Stop Reading suppression of a delayed, cancellation-ignoring response. It also found and repaired a native-presentation defect: installation failure now alerts within Review Source, preserving the reviewed permissions and retry route. Actual failure→OK→same-preview Retry succeeded; the production app compiled and both lifecycle cases passed. This does not certify live third-party packages or actual VoiceOver speech.


### Post-0.4.7 prerequisite revalidation

A fresh [read-only capability receipt](verification-assets/2026-10-24/marketplace-review/prerequisite-revalidation.json) found the paired phone’s tunnel unavailable and device DDI services unavailable; the host iOS DDI remains usable. Xcode 27.1 is selected, but installed CoreSimulator remains 1171.7 versus the IDE-required 1174.9.2. The first-launch status check returns 69; xcrun’s preflight still reports that package installation requires authorization. No hosted test, hardware audio, setup repair, device launch or new binary was attempted. These unchanged dependencies do not establish an app defect or a universal audit pass. More normal-text samples are attainable, but they do not replace actual assistive-technology or physical listening evidence.

### Native background recovery follow-up

The [bounded recovery verification](verification-2026-10-24-background-recovery.md) records 62 passing affected tests plus actual queued/active, lock/checkpoint, foreground recovery and manual-pause preservation states. Queued native payloads no longer occupy idle background slots; pending and denied active work recover only under validated in-process intent. Actual late OS admission and physical background continuity remain unverified; deterministic callback tests establish those guarded ordering paths.
