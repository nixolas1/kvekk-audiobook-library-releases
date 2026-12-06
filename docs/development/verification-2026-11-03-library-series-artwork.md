# Library stability, series preservation and dark illustrations — 3 November 2026

Development QA below used changes **uncommitted on `6ef4116c6ffb7ceb4a084d6ce3fe1decbfc192f8`**. Those checks did not publish or change the release version. The subsequent authorized release is recorded at the end; unrelated deployment work was preserved.

## Result and boundaries

- **Functional:** mixed square/portrait shelves retain their height during horizontal scrolling; narrow artwork is centered without stretching or cropping. Two title lines and one author line are reserved. Existing series artwork and book controls remain. Eight unique instrumentation cases passed: the four `LibraryShelfLayoutTest` cases, two `BackupRestorePersistenceTest` cases, and `LibraryHeaderTest`'s fresh-empty and seeded-filter/navigation cases. The four layout cases passed again after adding bottom-scroll Profile evidence.
- **Visual:** actual complete app screens inspected at normal text size on API 36, 1080×2400, emulator `emulator-5554`: mixed and scrolled Library shelves, Profile top and complete pond with import/link actions, and welcome folder/ready scenes in light, dark and OLED; empty post-onboarding Library/Profile in dark. Generated jackets are explicitly labelled sample data. These are idle fixtures without a mini-player, not an installed-library upgrade or physical-phone check. Dark artwork remains colored with muted foliage/water; OLED background stays black. Daytime composition and native controls remain.
- **Request adherence:** fixed the visible shelf geometry, retained natural standalone cover ratios, added the scoped Profile spacing, and adjusted illustration theme roles. Renamed unknown-series fallback to **Other books** because missing metadata does not establish a standalone work. No original user backup was edited and the real app was neither updated nor cleared.

## Series safety

Backup inspection found 90 of 382 records lacked series metadata. A separate Volume 9 local record can be matched conservatively to an existing numbered recording by explicit title/volume, complete author identity and unambiguous series evidence. Display recovery uses the complete library before filtering and does not persist inferred metadata. Unknown cases remain Other books. This does not recover every missing series or prove how each original record lost metadata.

Restore now fills a missing series only for matching saved-record identity using a field-only update; known series survives omitted source-refresh metadata. Instrumentation verified current title/author, tracks, finished status, hot progress, bookmarks and original audio survive repeated restore, including a conflicting later series. Existing scanned-file reconnection protection also passed. No live-provider refresh, physical playback or iOS validation was performed.

## Checks and artifact

The initial integrated JVM run executed 1,049 tests: one new ambiguity-fixture expectation failed and two tests were skipped. After correcting that expectation and two new instrumentation-test compilation mistakes, all four `LibrarySeriesRecoveryTest` cases passed. Thus 1,047 executed JVM cases passed across the initial run and focused retry, with two skipped; the whole suite was not redundantly rerun. App and instrumentation APK compilation passed. `git diff --check` passed; the scoped Impeccable layout scan returned no findings, with native screenshots used as visual authority.

Isolated QA package: `app.mybooks.redesignqa`, debug version `2026.11.02.1` / 79. App APK SHA-256:

`83ac95898e7044cfcaea3bd71622e7ab6805ec55b713829e3f91d2ebb3b46ac8`

Evidence directory: `/tmp/kvekk-2026-11-03-library-ui/`. `manifest.json` records source hashes, both APK hashes, device, theme/state labels and individual screenshot hashes. `build.log`, `rebuild.log`, `capture-rebuild.log`, `ui-first.log`, `ui-batch.log` and `ui-capture-final.log` retain commands' output. `design-captures/` contains original PNGs and capture sidecars. Both APKs are retained there.

Safety check before installation: the real installed `app.mybooks` v0.9.4/code18 had signing SHA-256 `0f627b0eaef4877011b1541d58cd0090e150ae9219bf0d83240b405f62038407`. QA app/test IDs were verified separately with matching debug signer `54b177f07f8418ba0b4134f0e02aafb19d8732ba4a40ae53bee102def7d6fbf4`. Only task-owned QA packages were installed. Static captures disabled animations temporarily; original system setting was restored after capture and task-owned packages removed.

## Critique and adopted recommendations

1. **Must fix:** viewport-dependent shelf measurement shifted subsequent headings → reserve the existing maximum cover stage and title/author lines → stable browsing at the cost of deliberate space below square jackets. Mixed-ratio geometry and horizontal scroll assertions passed in all three themes.
2. **Scoped improvement:** portrait jackets hugged the slot's leading edge → center the actual artwork within its slot while keeping overlays on that artwork → balanced covers without stretching. Center coordinates were asserted and full screens reviewed.
3. **Evidence improvement:** Profile top captures hid the lower pond → capture the bottom scroll with both import/link actions and the full scene → verifies the spacing in its actual surrounding screen. Dark/OLED/light captures were inspected; no product layout expansion was needed.

## Follow-up: quiet night fireflies

The same uncommitted batch now adds six decorative warm fireflies to the **Profile pond only in dark/OLED**. Frogs never target or eat them. The layer uses 18 bounded circle fills without blur, an explicit graphics layer and a throttled clock; state is read during drawing rather than composition. The source gates the clock on visible + resumed + motion allowed, and removing animations leaves stationary, steady lights. Lifecycle/offscreen cancellation was source-reviewed, not runtime profiled; no measured CPU, battery or frame-rate claim is made.

The final app/test compile passed. Four new isolated instrumentation cases passed: full-pond light/dark/OLED reduced-motion captures and a dark moving-frame pair. Full screens were inspected at normal text size with both import/link actions and the complete pond. Light has no fireflies; dark/OLED have quiet amber cores and soft halos. The two motion frames explicitly advance the Compose animation clock 1.5 seconds (a wall-clock sleep alone freezes that test clock); visual comparison confirms a few pixels of drift and brightness change, without changing pond/frog drawing. Static capture settling also passed with animations disabled. No unrelated library/restore suite was rerun.

Final app SHA-256: `8489a71e262b5bb7273adc9f3bbb78024db10d60d4347747e8b1c3dce310966e`. Follow-up evidence, APKs, logs, five full-screen images and source/artifact/screenshot manifest are under `/tmp/kvekk-2026-11-03-fireflies/`; earlier shelf/restore evidence remains tied to the earlier artifact above. Both isolated APK IDs and matching signer were verified before installation. The original unset animation setting was restored and only the task-owned QA packages removed; the real app and backup remain unchanged. No release, version bump or commit.

### Follow-up size and brightness adjustment

At the user's request, firefly radii increased about 30% and their cores/halos became lighter cream with slightly stronger glow. Count, drawing layer, timing and interaction boundaries are unchanged. App/test compile and the single full-screen dark Profile capture passed; inspected at normal text size with both actions and the complete pond. No unrelated or motion test was repeated for this draw-value-only change. Final app SHA-256: `ea7cabd4f40cdd9d6fb3f552863eb94199c2e77771fac0211b1ba137a3cd0966`. Original screenshot, APKs, logs and manifest: `/tmp/kvekk-2026-11-03-fireflies-brighter/`. Task-owned QA packages were removed and the original animation setting restored; real app/data remained untouched.

## Authorized release preparation

The complete batch is allocated Android `2026.11.03` / code 80 after fetching branch/tag refs (highest known code 79); the reachable emulator has no installed `no.nixo.kvekk` package. Website version/download/source links were synchronized from Gradle, and its frozen install, pond checks, backend checks, Astro build, discovery mirrors and backend staging passed before source freeze. Signed release and public/website handoff results will be recorded after verification.

## Authorized public release and production website

Published [Kvekk 2026.11.03](https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/tag/v2026.11.03), code **80**, from source commit **`176f033f33530218cf1f970be60b1bc9b68888b6`**, immutable annotated tag `v2026.11.03`. This includes the brighter/larger firefly refinement. The saved deployment pipeline's signed gate passed on the clean committed tree: 1,049 JVM cases, zero failures/errors, two skipped; release lint passed; package `no.nixo.kvekk`, version/code, established signer and universal/arm64 architectures were verified. No physical installation or private CI monitoring was performed.

All six public draft asset names, sizes and GitHub SHA-256 digests matched staging before publication. Anonymous full downloads then passed artifact hashes, canonical `update.json`, package/version/signature and checksum/notices/corresponding-source checks. Universal APK SHA-256: `8ac6992dcd32e5d2707a29bcd950e03f65043bfb7d48edc1b494bb3e60734996`; arm64 APK: `8f92ac790fb3a93d96e4f1260266caf596b7b68ad3d76e6501e9c5d2bd51ec8d`. Source main was pushed only after that public verification.

[Production website](https://kvekk.no) was deployed from the already prepared website output after Android verification, without rebuilding after explicit linking. Correct project `kvekk-site` and team IDs were checked; generated `.env.local` was removed without reading. Deployment **`dpl_3gwXyzoyeNPSsgxGPhwUr7rmDztN`** is READY and aliased to kvekk.no. The live homepage exactly matches the prepared HTML hash and shows version 2026.11.03, including JSON-LD. Home, About, Privacy and index.md returned 200; backend/package/environment paths returned 404; HEAD `/api/download` returned 302 to the exact public universal APK without incrementing the link-use counter.

Actual live desktop screenshot (1440×1100): `~/.local/share/kvekk-deploy/2026.11.03/website-production.png`. It was inspected in context with version and download controls visible; the coordinator accepted the layout. The same evidence directory retains signed build/stage/anonymous-verification receipts, public notes, Vercel deployment/live-check records, screenshot hash and logs. Source/website metadata and these evidence updates are pushed; the binary tag remains on the release source commit. Real app, emulator data and original backup were untouched.
