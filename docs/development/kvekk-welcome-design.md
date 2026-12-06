# Kvekk welcome and woodland companion

Revision contract, 1 November 2026. Android first. This revision replaces the first visual treatment: its sparse monochrome rows and generic headings did not meet the requested personality. Earlier checks in [the verification record](verification-2026-11-01-kvekk-welcome.md) describe the previous artifact; they do not verify this revision. Preserve the unrelated working-tree changes. No builds/devices/releases until the designated QA owner receives the integrated source freeze.

## Current contract — revision 8, four-page setup and interactive woodland

Recorded before implementation on release base `2e3a7be`. This section supersedes earlier page-count, step-label, folder-import, Profile motion and game-passability instructions below. Preserve accepted parchment/walnut styling, title-only Fraunces, sans supporting text, exact Ready title/subtitle/placement and existing library/account/folder safety. The frontend-design skill remains in use: give navigation a clear small footprint and use illustration/action to communicate, rather than adding explanatory cards.

### Four screens and movement

The setup sequence is **Welcome → Sources → Audio folder → Ready**. Remove **Make it yours** from onboarding navigation without changing Playback settings elsewhere. Current progress is a short rounded **pill**, other pages are small **dots** (for example active 24×6dp, inactive 6×6dp, 6dp spacing), centered in the footer instead of visible Step text. Expose one accessibility description **Page N of 4**; decorative individual dots are not separate focus stops. Preserve a single dominant next/completion button and Back/Skip/Close semantics.

Horizontal swipes navigate next/back; forward movement slides the outgoing page left and incoming page from the right. Buttons use the same transition and navigation function. Choose one native pager/transition mechanism with ordinary vertical scrolling preserved; do not combine independent page-index state and effects that can race. A vertical drag or normal toggle/button tap must not accidentally change pages. Reduced motion uses immediate/very short page replacement while retaining understandable state. Keep browser/system back behavior as currently designed.

Advancing from Sources by either Continue or swipe applies the same selected-source draft exactly once; moving back preserves the draft without applying it, matching Back. Skip preserves already applied choices and does not silently apply a speculative draft. Swiping at Ready’s end does not finish setup or open Discover; only its explicit completion action does. Disable/avoid underlying navigation gestures while source login/server setup, Libby sheet, folder preview/confirmation or other nested dialogs are active. Returning retains page/draft and scroll state as intended. Keep the saveable welcome-session host across temporary routing.

Migrate saved old indexes conservatively: old `0,1,2` map to new `0,1,2`; removed old `3` and old Ready `4` map to new Ready `3`. Persist a welcome-step schema/version so a new Ready index 3 is not remigrated; clamp invalid values. Existing skipped/completed/existing-install dispositions and upgrade bypass remain unchanged. Replay starts at Welcome and never resets library/accounts/settings. Add a meaningful migration fixture that seeds the old stores and verifies the new step/disposition on reload.

### Welcome and Sources

Keep the K and accepted centered welcome lockup. Replace only the abstract second benefit title with **Everything on device**; preserve its truthful local-first supporting sentence and the other two benefits. All benefit/subtitle/provider/group text remains original Material sans.

Shrink source-panel logos/icons modestly (about 28dp instead of 36dp) while retaining source identities, provider order, toggles and contextual actions. Do not change source enablement/network behavior or restore removed footnotes.

Libby is a full native-style provider card after Audiobookshelf: Audible → AudiobookBay → Audiobookshelf → Libby, followed by remaining audio sources and metadata. It shares the 28dp identity icon, switch and panel styling, has the simple title **Libby**, truthful external borrowing/holds description, current-library line and **Change library** action. Remove the former compact Libby row to avoid duplication; preserve draft enablement, the free preset (Libby is not automatically enabled) and swipe/page state. The card explicitly shows the currently configured library, not a generic Deichman assumption. Read `app.sources.libbyLibrary`; current default is Deichman (the directory’s concrete default adds Oslo, Norway when available). Use the simple card display title **Libby**, with **Current library: <name>** beneath it; do not duplicate the library in both title and subtitle or alter global source identity. Keep the plain action **Change library** directly in that entry. Reuse `LibbyLibrarySheet` with existing directory search and `selectLibbyLibrary`; success updates the row immediately, cancellation keeps the current library. Nested-sheet errors stay in the existing component and do not advance setup. No invented library status, automatic card link or implicit sign-in. The welcome page owns only composition/state, not a second directory service.

### Audio folder — airy destination and preview before import

At a standard phone viewport and normal text size, this page should fit without scrolling: illustration about **140dp**, normal 30sp page title, concise body **Choose where downloads are saved. Use an empty folder or one with audiobooks.**, then destination action/selected name. Second concise sentence **Existing audio is added only after you review it. Files stay here.** Optionality can be a short muted **You can choose later.** Keep 12–16dp grouping and breathing room; compact viewports retain a small-scroll fallback rather than clipping or shrinking text.

Always retain a destination button with folder icon and the current folder name (or **Choose folder**), allowing reselect even after choosing. Show the shared review panel only when a destination exists; its action must not replace destination visibility/change. Destination selection persists valid write/read grants as before. Replace immediate import with **Preview books** after choosing a folder. Preview scans supported audio with existing bounded grouping/deduplication semantics but performs **no library mutation**. It shows candidate book titles/count and existing/skipped information when available. User then explicitly confirms **Import N books** (or the existing truthful singular action) in a reusable review component. Cancel/dismiss never imports. Empty/no-new results are valid and explain the result; retry/error leaves destination/library intact. No watcher/automatic-import promise. Preserve original audio, current books/progress and recording identity.

The designated data/QA worker owns the reusable preview/model/review component and its tests; welcome only invokes it and supplies selected URI. Agree the exact component interface before wiring; do not duplicate scanning or preview logic in WelcomeScreen. While a preview/review is open, suppress page swipes. Continuing setup does not trigger import. One selected-folder action plus one explicit preview action should fit the standard page; detailed candidate lists belong in review, not on this onboarding page.

### Ready and shared artwork

Preserve **pond first → All set. → Go find your next listen!**, current 240dp scenic area, three small logo-like frogs, title-only Fraunces and burnt-orange/adaptive title color. Keep Early access note at the content bottom above the separate footer; compact content scrolls without overlap. Copy, nonclickable note, first-run Browse books and replay Back to Help remain exact. Only progress indicator/page-count changes affect this page’s footer.

Art worker may add subtle Ready/Lab motion as requested: tiny gentle reversible movement/bubbles, visible+resumed gated, static reduced-motion equivalent. Stop when offscreen/backgrounded; no new network/sensor/audio dependency. Other illustration changes stay within the assigned art brief.

### Profile — still at rest, direct playful responses

Profile has **no idle animation loop**. Resting woodland remains still even when normal motion is enabled. Interactive visible objects each have meaningful 48dp touch/accessibility targets, with no overlap over settings/actions:

- Frog press: a short hop and small **Kvekk** text response; return to rest, repeated presses do not stack animations.
- Apple press: apple drops visibly; no automatic idle fruit movement.
- Rock press: reveal the original **?** box. Only a subsequent explicit tap on that revealed box opens **https://nixo.no**. The reveal itself must not launch a browser.
- Log press: short roll-away/roll response, with coherent resting/reset state on re-entry.

Touch and accessibility invoke the same actions. Actions are gated while their animation runs. Cancel active motion offscreen/background; restore a deterministic static state. Reduced motion uses short/instant state changes and readable text rather than removing the interaction. The website action is externally opened only on explicit box activation, with truthful accessible label and failure handling. No library/account mutation.

Profile navigation frog crossfades **outline ↔ filled** for unselected/selected state, about 150ms with no layout jump; reduced motion changes instantly. Keep 24dp icon bounds, Profile label and normal selected tint/accessibility. Art worker owns the icon interface; coordinator/assigned App owner integrates it without changing tab navigation.

### Game — every generated obstacle must be passable

Retain arena-only controls, points/Close, explicit lifecycle resume and current woodland art. Correct physics/hazard footprints from measured jump clearance and time-overlap rather than masking collisions. Both short and held jumps must have appropriate reachable opportunities; generated mixed logs/mushrooms must admit a reproducible successful sequence. Preserve collision failure, capped timestep and single fly award tests. Add positive passability tests for the first log and generated mixed hazards while retaining negative collision tests; a single lucky screenshot does not establish fairness. Art/game worker owns the small deterministic physics change and tests; sole QA owner builds/runs them and records actual arena behavior.

### Output picker addition and final ownership

The Now Playing output/casting icon is never slashed, including unavailable states. Keep one stable recognizable icon; availability belongs in picker content. For Bluetooth/phone routing, regular app code cannot reliably direct-connect arbitrary bonded devices. On API 34+ use supported `MediaRouter2.showSystemOutputSwitcher()` so Android owns eligible route selection/reconnection; older or unavailable cases open Bluetooth settings. Do not create a fake paired-device list where every row opens the same settings screen, and do not add permissions for this system-owned flow. Protected books can show the Cast limitation inside the Cast section while Bluetooth routing remains available. Never imply the app changed routes merely because a callback fired. Preserve current receiver/audio compatibility restrictions inside the picker and verify actual selection/route state separately from UI action.

#### Profile scene revision — recorded before source edits

The listener’s primary actions remain the native Profile settings and import links. Below those actions, replace the rejected side-by-side object arrangement with one still, interactive **woodland pond scene**, approximately 220dp tall. A diagonal curved bank flows from upper left to lower right around generous quiet water. Asymmetric trees frame the edges; overlapping roots, near/far vegetation, a midground sage frog, an orange frog on a lily pad, a diagonal foreground log and a partly embedded foreground rock establish depth. The apple hangs from a left branch and falls onto that bank. The log rolls **left out of the scene**. The rock flips into the existing question box; a separate press opens the website.

Keep the existing squat frog silhouettes and theme-aware sage, parchment and muted water colors with ink and restrained brand-orange accents; no repeated translucent forest stamps, new labels or settings. Composition alternative considered: a decorative forest strip behind equal-spaced objects. Rejected because it preserves the catalog-row problem. Use authored banks, connected branches and occlusion instead. Preserve all lifecycle/reduced-motion safeguards, bounded press-only animations and independent nonoverlapping 48dp targets, centered on the actual responsive artwork. The final rendered Profile and all five object actions require the designated QA owner’s visual/tap/video recheck; code review alone does not verify the scene.

Owners: welcome worker owns this spec, WelcomeScreen/WelcomePreferences and focused welcome tests. Data/sole-QA worker owns the reusable folder preview/import data and Panel/Dialog, relevant App/Sources/Storage wiring, sequential builds and all device QA. Agreed invocation: `FolderLibraryImportPanel(app, folderUri, folderName, onChooseFolder, modifier)`; preview details/selection/confirmation belong to its reusable review surface rather than making the normal onboarding page a long list. Art/game worker owns illustration motion, new still-at-rest Profile interactions, nav-icon interface and game passability. Separate output worker owns Player/output-picker files. Coordinator integrates cross-file decisions. **No release authorization exists for this new batch**: prior deploy is complete; do not publish or increment a release as part of this scope without a new instruction.

The approved duplicate policy marks a book candidate containing any known audio as already in library/excluded, matching single-book folder-import safety rather than splitting it into a partial duplicate book. Flat-root independent files remain separate eligible book candidates: one overlap does not exclude the whole folder. Preview shows title/author/track count and already-in-library/skipped counts; scanning never mutates the library.

### Critique and verification

Alternative: retain five pages, show all settings and add gesture handlers to the current Column. Rejected: the redundant settings page slows setup and ad-hoc gesture state risks diverging button/swipe persistence. Prefer four consistent pages, one movement mechanism and explicit detail review for import. Keep the standard folder page short instead of cramming a book list into it.

Before handoff: inspect fresh/replay/existing-install behavior, old-step migration/reload, button/swipe forward/back, source-advance persistence/all-off, no swipes behind nested dialogs, current/change/cancel Libby row, folder picker cancel/preview/cancel/confirmed import preserving originals and progress, final-page edge swipe without completion, and current-pills/dots normal text semantics. Verify normal phone folder fits, compact fallback remains reachable, Ready note/footer stays intact, Profile objects work with no idle movement, revealed-box URL only on second explicit action, icon state transition, game deterministic passability and one actual obstacle-clearance sequence. Selected light/dark/reduced-motion states suffice; no enlarged-text matrix. One bounded visual critique and recheck adopted fixes; name actual artifacts and remaining limits. No release/build/device action by this welcome worker.

---

## Historical design contracts through revision 7

The following sections preserve previous decisions/evidence context. Where they differ, the current revision-8 contract above wins.

## Listener goal and art direction

Help a new listener choose sources and reach a useful library without requiring an account, service or folder. Keep the five optional pages and the proven persistence/safety behavior. Give the welcome an authored **warm storybook woodland** identity: warm substantial serif display lettering, illustrated side-view frogs, layered trees and small flowers. The established parchment/walnut app remains the surrounding world; do not redesign playback/settings or switch the whole product green.

Use existing parchment `#F6EBDD`, ink `#38281F`, action ember `#9A4C1F`, brass `#D6AB69`, walnut `#241C17`, warm night foreground `#F2E4D2`. Illustration adds muted sage `#7D966B`, ochre `#CC9B51`, rust `#B86B46`. These are scene colors, not low-contrast text colors. Night adapts the foliage/ground to warm muted shades without a light rectangular backdrop; OLED surrounding surface remains black. Keep body text at theme foreground/muted values with checked contrast.

Use bundled **Fraunces** at weight 650, optical size 32, softness 30 and no wonky forms, under OFL from the official `google/fonts` repository. Apply the warm substantial serif only to page titles through `WelcomeTitle`. Subtitle, benefit titles, provider names, group labels and note titles use original MaterialTheme sans styles; body sans and app-wide typography stay unchanged. This matches the K logo more closely and supersedes revision 2’s rounded Nunito display treatment. Use the local static font asset and preserve OFL provenance/license. Page titles stay about 30sp with 35sp line height, except Ready at 36sp/42sp; subtitle, benefit/provider/group/note titles use the original MaterialTheme titleMedium sans style. Body uses the established Material sans styles. No tracked uppercase labels, decorative step numbers or font changes across the entire app.

24dp side padding, 12–16dp within related blocks, 24dp between groups, minimum 48dp controls. Center the Welcome logo/title pair and Ready composition; left align source choices, folder instructions and settings controls. Fixed safe-area footer retains progress/Continue; scroll the content independently at compact height. Preserve normal-text-only QA policy.

## Composition decision and critique

Alternative: keep every source as one identical checkbox row, then add a forest header. Rejected: it retains the flat information hierarchy and buries the reason to connect services; decoration alone does not solve the page. Adopt **three distinct reading scales**: primary audio-service tiles with recognizable identities and contextual actions, quieter secondary audio rows, and one consolidated metadata section. Page 1 is a centered brand lockup over three quiet benefit rows; page 5 is a calm centered listening scene and one early-access note, with no marketing link clutter.

Before source edits, check that these choices answer the rejected treatment: title and subtitle must read as one unit; the source screen must visibly rank audio services above metadata; illustrated scenes must have expressive side-view frogs and scenery rather than enlarged flat logos. Spend illustration detail on silhouette, pose and foreground storytelling rather than adding random borders, stickers, shadows or many equal cards.

## Navigation, persistence and invariants

Five pages: Welcome → Sources → Folder → Listening → Ready. Skip/Close setup always remains available. Back returns one step; on Welcome it skips to Library. Save normal wizard step across recreation/process restart; skipped/completed dispositions persist. Existing empty/populated installations bypass automatic wizard. Replay via About & Help retains accounts, folder, source choices, library/progress, settings and original first-run disposition; closing replay returns to Help. Explicit replay may appear while a book is paused/playing and must not stop playback. Automatic wizard must not cover restored/active playback, recovery or install/provider callback handling.

Continue preserves source drafts only when the source page is accepted. Merely opening setup or pressing recommendation never silently changes accounts/packages. `DiscoverySelection` null remains legacy all-installed; explicit none means no discovery providers. Selection filters broad catalog/topic requests, recommendation providers and cached recommendation scope, including direct Audible releases and audiobookdb metadata. It never uninstalls sources, signs out, removes library/downloads or disables explicit existing-book resolution. Sources settings remains the revisitable home for enabled toggles. Known app-owned prefs/database/package-install identity are captured before bootstrap writes for conservative upgrade detection; no Room schema change.

Keep the current K vector exactly (`ic_kvekk.xml`, deliberately copied from the branding worktree). It stays large on Welcome; Profile retains the frog identity. Do not copy or merge the other worktree wholesale.

## Page 1 — Welcome

Center the existing large K (128–152dp). Below it, one tightly grouped column with **Welcome to Kvekk** and capitalized **Audiobook Library**, separated by 2–4dp, centered, with Fraunces for the page title and original Material titleMedium sans for the subtitle. Keep this lockup visibly tighter than the gap before benefits. No unrelated floating subheading.

Three plain benefit groups, existing consistent icons with a soft sage/ochre accent disc permitted, no separate outlined cards:

1. **Find, download, listen.** Supporting copy: **Discover audiobooks across your favorite sources, then download and listen in one place.**
2. **Your library, you’re in control**. Supporting copy: **Keep your books and progress on this phone. Connect services only when you want them.**
3. **Modern and simple player**. Supporting copy: **Make it yours with playback speed, sleep timers and comfortable controls.**

Get started remains the primary button. Benefits should fit a useful glance but may scroll on short phones; footer is never pushed below the viewport. Do not claim universal source downloads, automatic sync or a provider account requirement.

## Page 2 — Sources, full redesign

Title **Choose your sources** in the serif display face. Supporting **Bring your audiobook sources together. You can change these anytime.** Name the main audio group **Audiobooks**, then **Book details & ratings**. State current selected count near the introductory text. Source order is explicit and independent of package/bootstrap alphabetical order:

1. **Audible**
2. **AudiobookBay**
3. **Audiobookshelf**
4. Other installed **audio** sources (LibriVox, Audiobook Guild, Libby and any known community audio services).
5. A grouped **Book details & ratings** metadata section (AudiobookDB, Goodreads, Open Library and classified metadata sources).

The first three are **primary audio providers**, with recognizable source logo/identity, short name, one clear enable switch and a concise supporting explanation. Distinguish providers using their real logos and a restrained theme-tinted service panel, not arbitrary bright backgrounds. Primary tiles are not huge banners: 16dp internal padding, name/toggle top line, purpose text beneath, and contextual small connection/setup action where appropriate. Audible’s CTA stays directly inside its provider tile. Do not imply AudiobookBay sign-in is required for public search; this page does not duplicate the existing downstream torrent consent. Audiobookshelf is the listener’s server, not a generic public download catalog. Unknown community capability stays honestly classified rather than invented.

Exact intent/copy:

- Audible: **Browse book details without signing in. Connect your library to use your account’s region and find your owned books.** Contextual **Connect Audible** / **Audible connected**. Omit the removed small availability note; retain the concise core description and optional connection action. Account login remains optional; source enablement does not authenticate or sync repeatedly on recreation.
- AudiobookBay: **Search community torrent listings.** Omit the removed small network-address note on this welcome tile; existing downstream torrent consent is unchanged. No recommended action may silently choose it. A contextual sign-in action is optional only if the app genuinely supports it and does not imply public search requires it; simple enable plus truthful disclosure is sufficient.
- Audiobookshelf: **Connect your own server and browse its library.** Contextual **Connect server** / **Manage server**, returning to the same setup step afterward; no destructive source/draft reset. If integration requires leaving setup, make that explicit and preserve the saved draft/step. The welcome worker owns minimal App routing integration and presentation; the coordinator reviews the integration.
- LibriVox: **Free public-domain recordings.** Audiobook Guild: **Buy on the publisher’s website.** Libby: **Borrow or place holds in Libby.** Keep these secondary audio choices compact and readable.
- Metadata group introduction: **Add book details, covers and ratings. These sources do not provide audio.** Use compact switches/rows inside one grouped surface, not a new equal card for each metadata site.

Replace ambiguous **Use recommended** with coherent **Start with free sources**: selects LibriVox plus available book-details/rating sources, and excludes torrent/account/server services. Recommendation is explicit draft editing; Continue applies it, Skip preserves the previously applied selection. Existing listener choices remain visible and intact until they deliberately use this action. No automatic opt-in to torrents/network consent. Enable switches have meaningful accessibility labels including provider name; child account CTA is a separate action, not a second toggle. Do not make the whole provider card unexpectedly connect or toggle. No broad More button that hides core requested providers; primary audio choices are always present, with secondary/metadata groups naturally below. Show enough structure to make scrolling apparent; do not hide Audible connection below unrelated rows.

## Page 3 — Folder

New woodland story illustration above the title/content, 150–180dp high: side-view frog tending books by an open satchel/folder, small tree/flower details, no labels baked into drawing. Title **Your audio folder**; body **Choose where downloads are saved. You can use an empty folder or one that already contains audiobooks.**

Always show before selection: **Choosing a folder does not import existing audio. You can import it after choosing the folder.** Action **Choose folder**, then selected folder name/reselect action. Choosing persists valid writable destination grants only. Continue remains optional; **You can choose a folder when you download your first book.**

After selection, offer explicit **Import existing audio now**. Explain **Import supported audio from this folder and its subfolders. Files stay where they are. New files are not imported automatically.** Reuse the existing one-shot `scanFolder` (depth 10 / 2,000 folders) and result/skipped summary; never imply a watcher or unlimited scan. Empty/already imported results are valid. Import operation remains Application-owned across recreation; no duplicate recomposition scan. Picker cancel/read/write failure preserves previous destination. Import failure offers retry and ability to continue; skip remains available. Do not claim real-folder import was verified by picker cancellation.

## Page 4 — Listening

Keep one concise **Make it yours** overview and native settings link, not another wizard. Apply the serif heading and optional small decorative woodland separator while preserving the usable existing structure. **Playback** explains speed/skip/resume rewind; **Sleep** explains timer/fade/snooze. Current speed and automatic-sleep summaries align with text columns. Always report actual preferences; proceeding never enables automatic sleep. **Open playback settings** uses the existing reversible native settings child and returns to this step. No duplicate preference controls or changed defaults.

## Page 5 — Ready

Pond illustration comes first, then exact title **All set.**, centered Fraunces at 36sp/42sp in deep burnt-orange theme primary, and centered Material sans subtitle **Go find your next listen!**. A width-filling tranquil forest pond scene is the hero, about 240dp high: central quiet water, layered woodland and two or three small logo-lineage geometric frogs, reeds and lily pads. Keep the accepted palette and Fraunces page title; avoid a large detailed cartoon frog. The only Ready subtitle is **Go find your next listen!** below its title.

One **nonclickable early-access note**, soft warm/sage surface with no arrow/button/rating prompt:

**Early access**

**Thanks for trying Kvekk. Send feedback or report bugs in About & Help.**

Compose this as one compact horizontal note: an 80–96dp square cropped LAB wizard/flask vignette beside a weighted text column, vertically centered with 16dp gap. Avoid a second full-width scene and tall stacked card. Let text wrap naturally; use the compact vignette at the low end if space is narrow. Main Ready pond artwork remains visually dominant. Anchor this note at the bottom of the content viewport above the independent footer, with flexible space above it on tall screens and whole-content scrolling on short screens.

No direct feedback/issue URL or tap action on this note or final page. Feedback remains in About & Help after setup. Use one dominant primary **Browse books** routing to Discover on first run; replay uses **Back to Help**. Remove the redundant secondary Browse books action. Complete first-run disposition only from completion/skip, never while merely viewing the page.

## Shared illustration API and Profile

Frog worker owns artwork and exposes `WelcomeFrogIllustration(kind, modifier)` with three agreed kinds, FOLDER, READY and LAB. Exact API: `enum class WelcomeIllustrationKind { FOLDER, READY, LAB }` and `WelcomeFrogIllustration(kind: WelcomeIllustrationKind, modifier: Modifier = Modifier)`. FOLDER is 176dp, READY 240dp, LAB 88dp square in the compact note. LAB provides a friendly scientist/wizard frog and flask inside the noninteractive early-access note. Welcome worker uses the API without reproducing scene geometry.

Profile landscape is a fuller illustrated woodland world: multiple detailed **side-view** frogs with eyes/leg/foot silhouette readable at scene scale, trees with layered foliage, flowers, grounded logs and sparse plants. Sage, ochre and rust frog variants create authored depth instead of repeating identical front-facing icons. Retain the squat frog/raised-eye family cues and square-eye motif where legible; scene pose may be expressive and directional. Leave settings/actions dominant and tappable; the scene belongs below existing actions, not behind text. Illustration can use more than the earlier 2–3 colors because the user requested richer variations; avoid unnecessary gradient/gloss/texture effects.

Viewport-based parallax stays small and meaningful, with foreground slightly stronger than distant trees. Sparse blink/hop animation is allowed while visible/resumed; no gyroscope permissions, continuous bouncing or busy motion. Reduced motion draws the same composition statically; background/offscreen stops work. Profile nav icon remains a simplified recognizable frog, not the full illustration. Decorations are excluded from accessibility traversal.

## About runner — revised game composition

Keep version-tap entry from About and the optional local Easter egg, but remove redundant game chrome: **no game title**, **no Pause button**, **no separate Jump button**. Score is simply **0 points**, **1 point**, then N points, legible in one corner. Keep an unobtrusive accessible Close control with 48dp target. Arena is the primary interaction surface, with initial short instruction **Tap to hop. Hold to jump higher.** Start can be a centered invitation within the arena rather than a toolbar. Collision overlay offers **Try again**; lifecycle pause overlay says **Tap to resume**.

Whole arena supports touch/hold: tap short hop, hold variable-height jump, cancellation releases the hold; cap hold acceleration as before. Keyboard Space/Up and accessibility custom actions provide short/high jump equivalents on the arena without visible extra buttons. A screen reader should encounter one clear named arena plus Close/score/state, not hundreds of drawn objects. Do not claim an equivalent screen-reader action game experience.

Replace primitive obstacles with attractive side-view **logs and mushrooms**, varied modestly but with honest collision silhouettes. Frog has visible side-view run/hop poses or squash/stretch/leg motion; flies have small readable wing/body accents. Ground, trees/plants and optional clouds create depth without making hazards hard to distinguish. The game palette shares woodland sage/ochre/rust with the welcome but keeps obstacle contrast. No sound/network/account/library dependency.

Keep deterministic safe physics, one point per collected fly, no repeated collision award, capped elapsed timestep, fair obstacle gaps and reachable fly placement. Score increments actual catches, not distance. Stop simulation on not-resumed/background/obscured state. Return paused and resume only from arena activation; never simulate unseen time or auto-resume into an obstacle. No automatic playback pause/resume. Reduced motion disables decorative parallax/particles/blinks; gameplay motion remains optional and clearly escapable. Tests must be updated to the new arena controls without weakening physics coverage.

## Unchanged player cover scope

Keep **Cover options** on full-player cover long-press, preserving single-tap play/pause/cancel-loading. Rows **Change cover** and actual state **Show/Hide title and author**, explicitly global visibility. Image source is the device. Bounded private image copy plus atomic cover-only DAO update preserves concurrent progress; cancellation/failure leaves old image. Backup JSON does not bundle copied custom cover bytes. This revision does not widen player behavior.

## Ownership and acceptance before handoff

Welcome worker: this contract, `WelcomeScreen.kt`, bundled display font/OFL provenance/license, later evidence/iOS docs. Frog worker: shared illustrations and Profile scene/artwork. Game/QA worker: game state/dialog and affected tests/strings. Welcome worker also owns minimal App callback integration for native server setup; coordinator retains final decisions. Designated QA worker: sequential build, device interaction, publication only if explicitly authorized. No competing builds/source edits during QA freeze.

Before implementation: coordinator acknowledges this complete revision contract; only then workers edit source. Review one composition alternative above, not a new generic mood board.

After implementation, designated QA inspects actual normal-text rendered Welcome/Source/Folder/Listening/Ready in light/dark relevant states, including compact height/scroll/footer and preserved existing library. Must fix: missing exact requested copy/centering, wrong provider order, hidden/no-op contextual setup, misleading metadata/account/torrent copy, final-page link masquerading as nonclickable card, unreadable scene contrast or obstructed controls. Recommendations must identify observed issue → concrete fix → benefit/tradeoff → recheck. One bounded fresh-eye pass; recheck adopted corrections on the rebuilt artifact.

Recheck source selection persistence/all-off/recommendation exclusion of torrent/account services, optional Audible cancel, server setup roundtrip, folder picker cancel/upfront import explanation, existing-install bypass/replay, and global player-cover parity if touched. For game, exercise arena tap/hold/cancel, keyboard/accessibility actions, points/collision/retry/close, background→paused→arena resume and reduced-motion scene. Physics tests prove scoring logic; an actual UI catch is separately identified. Reduced-motion static evidence and cleanup settings must be recorded. Keep focused tests/replays honest; a callback is not playback, a picker cancel is not import or successful cover selection, and a screenshot is not interaction proof.

The [iOS backlog](ios-parity-backlog.md) remains the native handoff home. Update its existing batch rather than creating a duplicate. Verification notes must identify the exact revised artifact and separate retained previous checks from new visual/interaction evidence. No app release/version increment or hosted claim is implied by this design revision.


## Font provenance and native connection implementation

Current welcome bundles static Fraunces instantiated from official Google Fonts `ofl/fraunces/Fraunces[SOFT,WONK,opsz,wght].ttf` (https://github.com/google/fonts/tree/main/ofl/fraunces). OFL text is bundled in `app/src/main/assets/notices/fonts/Fraunces-OFL.txt`; the app has no runtime font download. `app/src/main/res/font/fraunces_semibold.ttf` affects page-title lettering through WelcomeTitle only. Source and conversion inputs live in task scratch, outside Git. The unreferenced revision-2 Nunito asset/license were removed.

Audiobookshelf is source ID `audiobookshelf`, registered as a native catalog even before connection. Its third provider tile opens the existing native management UI as a reversible child within setup, with **Back to sources**, preserving source draft/step. Existing App playback/download callbacks are passed through to real native actions; no no-op connection or download controls. The native screen owns authentication and supported server/library behavior. The setup page itself never starts login/sync on recomposition.


## Typography revision 3 — serif to match the logo

Historical revision 3 selected bundled Fraunces at weight 650, optical size 32, modest softness and no wonky forms to echo the K logo. That revision initially used it across supporting display roles as well as page headings. Revision 5 supersedes that broader scope: only page titles retain Fraunces; all other labels/titles return to original MaterialTheme sans. Art, source hierarchy, navigation and behavior remain unchanged. The font decision was recorded before its source edits; rendered checks are artifact-specific in the verification record.

Revision-3 implementation: `res/font/fraunces_semibold.ttf` is a static instance from official `google/fonts/ofl/fraunces/Fraunces[SOFT,WONK,opsz,wght].ttf` at `wght=650`, `opsz=32`, `SOFT=30`, `WONK=0`. Its matching registered display weight is 650; no synthetic extra-bold is requested. OFL is bundled at `assets/notices/fonts/Fraunces-OFL.txt`. Unreferenced task-added Nunito font/OFL were removed. Existing display sizes/layout were accepted after normal-text Welcome, long source-name and Ready checks in light/dark; no metric correction was needed. See revision 3 in the verification record.


## Copy and Ready revision 4

Recorded before source edits. Remove exactly the two welcome provider footnotes **Supported downloads vary by title, account and device.** and **Torrent downloads share your network address with peers.** Keep core provider descriptions, discovery behavior, optional connection and existing downstream torrent consent unchanged; do not relocate these notes as new warnings. Preserve accepted Fraunces page-title typography and all other pages. Ready now says **All set**, omits the extra waiting sentence, uses **Early access** plus **Thanks for trying Kvekk. Send feedback or report bugs in About & Help.**, and completes with **Browse books** (same Discover action; replay still **Back to Help**). A larger calm single-frog listening scene and compact side-by-side wizard/flask note replace the exuberant scene/second wide illustration. Alternative stacked Lab/card composition is rejected because it repeats the illustration hierarchy and consumes height without helping completion. Keep the note nonclickable. Art worker owns adjusted READY and cropped LAB viewport; welcome worker owns this composition and exact copy. QA rechecked source removal and Ready light/dark metrics after the integrated rebuild, accepted without correction; actual first-run Browse books and replay Back to Help routes remained correct. See revision 4 in the verification record.


## Typography revision 5 — serif page titles only

Recorded before source edits. The listener restricted the new serif to page-title text only. Keep Fraunces exclusively in `WelcomeTitle`; restore the original established MaterialTheme sans styles for the Audiobook Library subtitle, benefit titles, provider names, group labels and Early access note title. Use `titleMedium` for these supporting roles, preserving all latest wording, artwork, spacing, source-note removal and navigation. Do not restore Nunito or revert feature changes. Retain the bundled Fraunces/OFL because page titles still use it. The isolated compile and normal-light Welcome/Source/Ready checks passed at existing styles without clipping; no behavior change or broad retest was made. See revision 5 in the verification record.

## Shared frog anatomy correction — revision 6

Recorded before source edits. The smaller rear eye hump must contain its own cream iris and right-glancing square pupil, with the near eye visibly dominant; mirrored poses mirror both pupils together. Move the headphone cup clear of the far eye. Replace the separate near-foot oval with one filled calf/ankle/foot contour that joins the body in seated and hopping poses, retaining the existing foot bounds and ground contact. Apply this only to the shared story frog so Ready, Folder, Lab, Profile and game stay anatomically consistent; the tiny navigation silhouette, palette, composition, copy, typography and game physics remain unchanged. Verify actual Ready light/dark plus one mirrored Profile/game pose after the isolated rebuild; code inspection alone does not establish the visual fix.


## Ready revision 7 — tranquil pond and bottom-anchored note

Recorded before source edits. Replace only Ready’s main illustration with a restful forest pond, about 240dp high and width-filling: central muted pond, layered woodland, small reeds/lily pads and two or three **small geometric frogs** from the original squat square-eye or angular K-logo family. No large detailed side-view cartoon frog in this scene; the landscape/quiet water is the subject and frogs are tiny inhabitants. Preserve palette, title-only Fraunces, current exact copy, compact Lab note and all behavior. Other page/Profile/game illustrations are unchanged.

Anchor the Early access note at the bottom of the content region, about 16dp above the separate Step5/button footer. Title and pond stay above; tall windows get flexible space between pond and note. Short windows scroll the entire Ready content, including the note, without overlap or footer clipping. Implement a finite min-height content column using the available viewport height rather than weighted children inside an unbounded vertical scroll; distribute surplus room between top scene group and bottom note. Keep note nonclickable and footer independently reachable. Alternative absolute bottom positioning is rejected because it can cover the illustration/copy on short screens. One integrated compile plus normal-text Ready rendering/route checks is proportional; no broad test/release scope.


## Ready revision 7 — final title composition

Recorded before the follow-up source edit. Keep the accepted pond artwork but place it first in the top group, followed by exact **All set.**, centered Fraunces at 36sp/42sp line height in deep burnt orange (theme primary: light `#9A4C1F`, adaptive warm dark-theme primary for contrast). Add centered original Material sans subtitle **Go find your next listen!** below it. Keep the Early access note bottom-anchored above the unchanged footer and retain existing routes/copy elsewhere. No new art change is needed. Final-artifact compact portrait scrolling was verified at normal font scale with geometry-corrected input; the whole note was reachable above the fixed footer without overlap. Light/dark final title/order/subtitle and completion routes passed. Inconclusive earlier rotated-input gestures were tooling uncertainty, not a product defect; device resolution/rotation overrides were restored. See revision 7 in the verification record.


## Final release integration boundary

The final release candidate `v2026.11.01` / code `71` integrates onto current-main base `3288f49221fb27e5dad40a8a25a6233ecc3b38e8`, rather than shipping the original dirty development checkout. Retain upstream Kvekk branding and `UserCover`/root launcher/custom-cover protections; exclude the duplicate development cover store. Final review added saveable welcome-session ownership across temporary routing and cancellation-safe cover attachment. The [verification record](verification-2026-11-01-kvekk-welcome.md#final-integration-and-signed-candidate--20261101--code-71) owns exact integrated/signed artifacts, tests and handoff limits. At verification the tag was prospective, not pushed; no hosted publication is claimed by this design document.


### Libby card preview workflow

Recorded before this small source edit: implement only the requested card composition, then the sole QA owner compiles/captures a minimal preview and asks the listener to verify before extended testing or videos. No broader copy, source-identity, data or release change is authorized by this refinement.

### Game ground continuity preview

Recorded before the render-only correction. The ground's flower/height pattern repeats across three spacings, so wrapping its X offset after one spacing makes visible marks teleport. Wrap the full three-spacing cycle with enough offscreen padding (or stable world indexes), preserving physics, controls and authored artwork. Do not widen this into frame-clock tuning. The sole QA owner should prepare only a minimal 5–8 second video preview, then obtain listener verification before extended checks under the new preview-first workflow.

## Current game progression refinement — preview first

Recorded before implementation. Replace the barely changing speed with continuous smooth acceleration `0.40 + 0.80 * distance / (distance + 12)`, approaching 1.20 arena-widths/second without a sudden speed jump. Each caught fly awards `1/2/3/4` points at speed bands `<0.60 / <0.80 / <1.00 / >=1.00`; award once, store the fly’s displayed reward at spawn, and use score `>=` thresholds so bonus points cannot skip unlocks. Start with logs/mushrooms; progressively add flying creatures at **10 points**, app glyph tiles at **20**, player-control tiles at **35**, actual K-logo tiles at **50**, book obstacles at **65**, illustrated cover tiles at **80**, and bundled source-icon tiles at **90**. Retain earlier types for variety rather than replacing every obstacle at each tier. At **100 or more points**, transform the playable character to the actual bundled `ic_kvekk` asset; preserve its existing collision footprint/controls and make the transformation cosmetic rather than resetting the run.

Use only bundled assets and existing app/player glyphs; no live library covers, account data or network artwork. Resolve painters outside the frame loop. Icon/logo/cover obstacles sit on readable tile bodies whose visible bounds agree with their simulated collision silhouettes. Add airborne `bottom`/`height` bounds to the pure model: bottom at least **0.19**, height about **0.07–0.09**, width no greater than **0.08**; the grounded character stays safely below them with at least **0.04** headroom. No simultaneous ground/air combination may close the safe lane. Separate hazards by at least a full held-hop landing interval plus **0.25 seconds**, retaining at least about **0.6 seconds** visible warning at the fastest pace. Ground hazards remain positively passable with the established jump model; airborne hazards have a guaranteed stay-grounded route, with no fly bait inside their collision box. Ground-encounter flies lead their obstacle by about `0.13` horizontal units, keeping the collectible and hazard on one reachable jump arc rather than demanding a landing and second jump. Air-encounter flies lead by at least `max(0.20, speed * 0.55)` and stay low (~0.045), clear of the overhead collision box on the safe grounded route. Keep capped simulation timestep, pause/hold/accessibility behavior, ground continuity and negative collision tests. Add deterministic positive checks for acceleration, rewards, every threshold, airborne clearance and a mixed-tier passable sequence. Prepare a short representative ready checkpoint before extended tests/videos; exact late-tier fixtures may be labeled synthetic previews. No release is authorized.

## Current Profile edge-to-edge pond refinement — preview first

Recorded before implementation. Retain the cohesive pond/shore composition but let the illustration span the full screen width, outside Profile’s horizontal content padding; settings/import/link content keeps its current padding. This is a full-width scene below content, not a rectangular background covering settings. Keep the current scene height unless needed for its authored silhouette. Remove any card frame and cropped canopy/top rectangle: draw finite rounded crown contours with visible background around their natural top (for example y>=12), and place trunks within those crowns. Do not solve this by hiding the canopy under another rectangular clip.

Keep existing sage/orange frogs and add a **brand-brown/walnut frog** plus a frog drawn from the **actual bundled K-logo painter**, for four staggered shore/pad inhabitants with clear individual hit regions. Proposed normalized placements are existing sage around (111,89), orange (218,116), brown near-bank around (108,161), and K-logo distant right bank around (274,59), adjusted only to avoid overlap/clipping. The actual-logo frog must use `ic_kvekk`, not a newly approximated shape. Every frog has its own >=48dp accessible tap target and runs the same hop/**Kvekk** response, with target coordinates sharing the drawing’s normalized mapping after the full-width change. Retain apple drop, rock→?→explicit nixo.no dispatch and log response. Keep **zero idle animation/parallax**, motion/lifecycle cancellation and reduced-motion state equivalents. `ProfileScreen.kt` should use an unpadded outer scroll column and a nested padded content column, then the full-width scene. Art worker owns `FrogPondScene.kt`/`ProfileScreen.kt`; game worker owns `FrogGameState.kt`/`FrogGameDialog.kt` and focused game tests. Both pause at a minimal compiled preview for listener verification before extended checks.


### Profile navigation outline weight correction — preview first

Recorded before implementation. Match the unselected Profile frog to adjacent Material tab icons with an approximately 2dp outline at its existing 22dp size, using rounded joins/caps and a stroke-aware inset so no outer edge clips. Draw small filled square pupils separately rather than outlining the eye cutouts into blobs. Preserve the selected filled silhouette and all filled landscape frogs. The sole QA owner checks selected/unselected tabs together in a minimal compiled preview before further verification.

### Game fly buzz and capture feedback

Recorded before implementation. Give uncaught flies a small vertical bob and visible fast wing buzz driven by the existing simulation clock; use the same bobbed height for drawing and collection. A caught fly starts one approximately 0.20-second tongue flick from the active character's mouth toward that captured position, retracting without changing jump or scoring rules. Both the woodland frog and actual K-logo character receive this feedback. Store only the latest capture and remaining lifetime in game state; advance it with running simulation steps so pause/lifecycle suspension freezes it and restart clears it. No per-fly coroutines or idle timers. Reduced motion keeps flies steady with fixed wings and uses a brief static tongue connection as clear capture feedback. Preserve progression, continuous ground and arena controls. Static review then one short QA preview; listener verification precedes extended checks.


### Profile pond object responses and game verification policy

Recorded before implementation. The three non-logo frogs dive on an arced, briefly squash/stretch path into separate reachable pond positions; landing leaves only cream eyes with dark pupils and a small ripple. Activated eyes gently bob only while visible/resumed; their second press submerges them with a ring and removes the target. Initial scenery stays still. The actual K-logo keeps its hop/Kvekk response and crisp final-pixel painter. Add pupils to the shore frogs without changing shared navigation art. The apple falls with acceleration and a small landing bounce, then a second press rolls it along the bank into the pond and sinks it. Replace the log’s airborne full rotation with a grounded slide/roll, using restrained fixed tilt and changing end-grain/stripe phase. Resting targets follow object state and remain >=48dp; hidden objects lose their targets. Offscreen/background resets/cancels scene work as before. Reduced motion reaches equivalent final states without continuous bobbing. Keep the full-width composition, natural canopy, rock→?→explicit website action and all unrelated art unchanged.

The user now owns all game testing and verification: agents compile game changes only, unless explicitly asked for game tests, gameplay inspection or verification. This replaces earlier game-test/agent-playback instructions for ongoing work. A focused Profile scene preview remains allowed; the designated QA worker remains the sole build/device owner.

### Game tree parallax

Recorded before the render-only refinement. Move the existing five-tree woodland motif continuously left at 0.06 times world travel, preserving tree artwork, height, opacity and the ground's independent scroll. Repeat the complete motif over a padded 1.6-arena-width cycle so wrapping never replaces visible trees. Reuse game distance, with no extra clock; pause naturally freezes travel and reduced motion keeps trees static. Static review and compile only: the listener owns all gameplay testing and verification, with no agent playthrough, device interaction or recording.

### Game width and cluster progression

Recorded before implementation. Keep beginner encounters single. From 25 points, occasionally widen ground logs/books; from 50 add occasional pairs and from 100 occasional triples, retaining earlier forms. Keep airborne hazards single and never mix ground/air in one encounter. Give clustered ground bodies visible gaps, with total encounter width capped by `speed * 0.46 - 0.09` (the frog body's horizontal width); reduce member count when this cannot fit readable bodies. The tallest ground collision threshold is 0.058 and the existing short hop clears it for about 0.54 seconds, leaving timing margin around the 0.46-second envelope. Add trailing encounter extent to spawn separation so recovery remains available. Spawn one fly per encounter on the existing leading jump arc, without multiplying rewards for extra bodies. Static checks and compile only; the listener verifies gameplay.


### Profile press feedback and left-facing K-logo cannon

Recorded before implementation after inspecting the supplied mouth reference. Disable rectangular ripple/highlight indications on every scene target; retain accessible 48dp buttons and give held presses a small squash of the actual artwork about its contact point, including pond eyes, apple, log, rock/box and logo. Split only the actual bundled K painter along its existing diagonal mouth seam; hinge the upper portion upward to open toward the left without replacing the logo. Fire **Kvekk!** from that left opening: it starts small, expands and follows a randomized leftward/upward ballistic arc under gravity. Choose velocity only at explicit activation, bound the shot lifetime and clip it to the scene. Reset/cancel on lifecycle or visibility loss. Reduced motion gives a brief stationary readable word and preserves other final states. Keep scene composition, non-logo frog/apple/log/rock behavior, game and navigation art unchanged. The sole QA owner prepares the minimal scene preview after source freeze before broader checks.


### Kvekk projectile pace correction

Recorded before this isolated edit. Give the Kvekk shot a brisker leftward launch and stronger gravity, retaining linear horizontal/quadratic vertical travel and velocity randomness chosen once per activation. Expand briefly at the mouth, keep text fully opaque, and end only after its right edge has left the scene; derive the bounded animation duration from that horizontal exit. Preserve jaw timing, press feedback, other object actions, lifecycle cancellation and the reduced-motion stationary word.


### Immediate K shot and rightward rock reveal

Recorded before implementation. Fire the logo once on physical press-down, with no repeat on release and an equivalent accessibility click. Begin the fully opaque randomized ballistic word immediately; open the same left jaw in about 60ms and close promptly after launch. Preserve held-artwork squash. Sample a signed text angular velocity once with each launch; spin about the text center during flight, without spin under reduced motion. Retain the word until it has completely exited scene clipping, including rotation. Roll the original rock clockwise to the right with a grounded settling motion, progressively uncovering the stationary question box beneath. Keep the rolled rock visible at the right edge, replace the scale-X flip, and enable the question/website action only after reveal completes. Keep all other scene actions, game and navigation unchanged. The user tests the simulator; agents provide only the designated owner's minimal compile/simulator update and short scene preview, with no APK links.


The revealed treasure is now a crisp faceted diamond gem within the same ~34dp bounds, using brand/gold/cream colors; it stays stationary beneath the right-rolling rock and retains the explicit second-press website action.

The diamond refinement reduces the gem to about 27×25dp, centered beneath the same rock, with icy-blue/light-blue/deeper-blue facets; its 48dp target and website action remain unchanged.

Each Kvekk shot also chooses one fixed local font (sans, serif, monospace or bundled Fraunces) at activation; measure that font’s word bounds once for its layout and rotation-safe exit duration, without changing fonts during flight or loading remote assets.


Rapid logo presses now emit independent overlapping Kvekk projectiles with their own fixed random font, velocity, spin and measured lifetime; no cooldown/global action lock drops presses. One active-only frame clock advances/prunes shots, each press restarts only the jaw response, other object actions remain independent, and lifecycle/offscreen resets clear shots. Reduced motion keeps brief stationary equivalents.


## Code-72 release status

Deployment of the full current batch is authorized as `2026.11.01.1` / code `72`, source `2e3a7be..v2026.11.01.1`. The final verification record owns the successful JVM/lint/signature gate and artifact hashes. Earlier no-release notes describe their original preview checkpoints; later gameplay testing belongs to the listener. At verification the tag was prospective and no hosted result was checked.
