# Website UI Unslop, 6 November 2026

Local preview only, based on `7e8e185` after the verified Android/website release. No Android source, release version, tag, public asset or hosting configuration changed. The live release stays at its deployed artifact until a separate deployment is requested.

## Direction and audit

Product: a personal Android audiobook library for browsing, downloading and listening.
Character: warm, literary, playful.
World: parchment and walnut bookshelves.
Moments: actual app screenshots and the existing interactive frog pond.
Signature: the angular frog-K.

Light polish was appropriate. The [Unslop signs](../.agents/skills/unslop/references/signs.md) and Impeccable polish guidance were combined into one before/after pass. Observed signs and adopted changes:

- Spacing, unequal control sizing: 47px theme target and content-driven CTA heights beside 44px compact controls. Theme/carousel controls now use 44px; primary/secondary download controls share 48px minimum height and 20px line height.
- Spacing, inconsistent action gaps: mobile used 9px between actions and 7px between icon/text versus desktop 12px/10px. Related actions now use 12px gaps and icons use 8px. Version/link spacing uses 16px.
- Icons, mixed glyph system: Extra WIP used a text arrow. It now uses the existing 18px, 1.8-stroke SVG line treatment.
- Copy, periods on short headings/version label: removed only their terminal punctuation. The first-chapter phrasing, personal voice, factual descriptions and release identity are unchanged.

The centered brand, chosen Fraunces weight, warm colors, original panel geometry, screenshot content/order and pond motion were intentional, so they were preserved. No replacement hero, new imagery, invented claims, font change or broad grid normalization was needed. Color, type, layout and motion passes found no scoped reason to restyle them.

## Helpers and checks

`website/package.json` and `bun.lock` pin `playwright-core` 1.65.0 and `ffmpeg-static` 5.3.0. `scripts/unslop.mjs` runs the unchanged pinned upstream snapshot/story helpers from the website directory, resolving local dependencies. The system ffmpeg existed but failed because an x265 dylib was missing. The wrapper uses the local ffmpeg binary instead; its version check passed with ffmpeg 6.0. No Homebrew libraries were changed and no story was generated.

The actual snapshot command passed against local Kvekk, writing `/tmp/kvekk-web-unslop-20261106/before-snapshot.html` and `before-snapshot.live.png`. Installed Chrome rendered the site. This is helper execution evidence, not a claim that the static clone retains interactive canvas behavior.

Frozen install, helper runtime check, six pond tests, twelve backend tests, Astro build and whitespace checks passed. `scripts/verify-preview.mjs` passed before and after in all four combinations: 1440×1100 desktop / 390×844 mobile, light/dark, normal text. It checked no horizontal page overflow or browser errors; exact download/Obtainium link targets; carousel scrolling; image dialog open/close; theme switching; and a frog interaction. No form was submitted or download started.

## Rendered evidence and verdicts

Evidence is under `/tmp/kvekk-web-unslop-20261106/`. `before/` and `after/` contain matching `desktop-light.png`, `desktop-dark.png`, `mobile-light.png`, `mobile-dark.png` and complete-page `*-full.png` images. `checks.json` records each browser pass. These are real local preview captures using committed app imagery, not design mockups.

Functional: browser interactions and focused tests passed. Visual: inspected complete desktop/mobile pages and both themes; controls align, copy wraps naturally, screenshots/pond remain intact and no clipping was observed. Request adherence: helpers are installed and actually exercised; only observed light-polish issues changed within the existing brand. No deployment or video generation was performed. Stop after this combined critique/correction pass.

## Authorized website deployment

After explicit website-only deployment authorization, pushed the accepted helper/polish commit `15d3298` and generated Markdown sync `4c71ab7`. The previously verified unchanged Astro build was reused; Markdown mirrors and API staging were regenerated before linking. No Android APK, version, release tag or published asset changed. Unrelated ongoing iOS working-tree edits were preserved and excluded from these commits.

Production deployment `dpl_5bQcyFBkbu8Bjh7scoGaSbT7XoEH` is live at [kvekk.no](https://kvekk.no), with deployment URL [kvekk-site-ekf1ypn4q-nico-eltonapps-projects.vercel.app](https://kvekk-site-ekf1ypn4q-nico-eltonapps-projects.vercel.app). The established project/team IDs were checked, generated local environment data was removed/excluded, and no rebuild occurred after linking.

Live HTML SHA-256 `d610ef4fa0ac49f346fb50a4429341def3ae776c01ac55c1f04030a23eb00e8a` exactly matches prepared dist. Home, About, Privacy and index.md returned 200; backend/package/environment paths returned 404. Visible version and JSON-LD still report `2026.11.06`; HEAD `/api/download` redirects to the unchanged canonical public universal APK. The anonymous current update manifest matches the prior verified release hash.

Actual live browser checks confirmed heading/version punctuation, both CTA heights at 48px, compact theme control at 44px and 12px between acquisition actions. Captured and inspected the real 1440×1100 dark homepage with the release version visible using the installed snapshot helper. Evidence: `~/.local/share/kvekk-deploy/2026.11.06-website-unslop/{website-live-verification,live-ui}.json`, deployment logs, `website-production.html` and `website-production.live.png`. No private CI was monitored.

## Local follow-up: landscape and full-width footer

Uncommitted website changes remove the pond fade mask and make the footer border span the viewport while retaining centered footer branding/links. The three pond frogs and separate footer mascot are removed, along with their jump/submerge/hunting/tongue interactions, invisible controls and unused helpers. Trees, landscape, fireflies, angular K logos and the existing visible logo word-shot interaction remain. Obsolete frog-behavior tests were deleted with their code; the existing word-shot test still passes.

Astro build, the focused retained pond test and existing desktop/mobile light/dark browser checks passed. The browser helper now exercises the retained logo interaction. Inspected complete bottom context at 1440×1100 dark and 390×844 light; no nonlogo frogs remain. Browser inspection confirmed exactly one pond target, no footer mascot, footer x=0/width=viewport and mask=none. Captures: `/tmp/kvekk-web-unslop-20261106/no-frogs-desktop-bottom.png` and `no-frogs-mobile-bottom.png`; four-state checks: `no-frogs/checks.json` in the same evidence folder. No commit, push, deployment, Android version or release change was made for this follow-up. Unrelated iOS work is preserved.

## Authorized landscape/footer deployment

On explicit website-only deployment instruction, committed and pushed `4657a9f`. Reused the exact tested final Astro build, regenerated Markdown/API staging, and deployed to the established project/team without rebuilding after linking. Production deployment `dpl_DCP8n3m51sLzpkZLJeDCPm6EfnQp` is live at [kvekk.no](https://kvekk.no), deployment URL `kvekk-site-idmjt2h4o-nico-eltonapps-projects.vercel.app`. Android version 2026.11.06, release tag and public assets are unchanged; the anonymous current update manifest still matches the previously verified hash.

Live HTML SHA-256 `64106d38f11828b5a6928e8ea9889dc41aa8a262d99e7d233ab1b5dac7bd1edb` matches prepared dist. Home/About/Privacy/index.md returned 200, backend/package/environment paths 404, and HEAD download 302 to the unchanged canonical APK. Visible/JSON-LD version remains 2026.11.06.

Actual live desktop inspection confirmed mask=none, one logo-only pond control, no footer mascot and footer x=0/width=1440 for a 1440px viewport. The logo word-shot interaction works with no browser errors. Inspected the live bottom-context screenshot showing landscape/fireflies/K branding and full-width footer border. Evidence: `~/.local/share/kvekk-deploy/2026.11.06-website-landscape/website-bottom-production.png`, `live-landscape.json`, `website-live-verification.json` and deployment logs. Unrelated iOS/backlog/build-tool edits remained untouched. No private CI was monitored.

## Correction: restore the scroll-tongue footer frog

The user clarified that the separate scroll-tongue mascot should remain. Restored `FooterFrog.astro` byte-for-byte from the parent of `4657a9f`, plus its original Page placement and dependent CSS. Its click stretch, repeated bottom-scroll/copyright-eating choreography, focus/visibility/resize protections and reduced-motion behavior are unchanged. The three pond frogs remain removed; landscape, logo interaction, fireflies, full-width footer border and mask removal remain.

Build passed. Local browser verification clicked the tongue control, sent 34 real bottom-wheel events until copyright reached its eaten state, then focused the credit link and confirmed restoration. No browser errors; mask=none, footer width=viewport, one pond logo control. Inspected `/tmp/kvekk-web-unslop-20261106/restored-footer-local.png`; interaction results are in the adjacent JSON. No Android changes.

The corrective website deployment used source `963ba56`, production deployment `dpl_x5SsqXw6Z3oM2HZsbYHMz3ANPBgt`, URL [kvekk.no](https://kvekk.no), with prepared Markdown/API staging and established project/team checks. Live HTML hash `9ca8552d466abab2290e58f11f561dace6f339721d34bb37a247c0221da3c0f1` matches dist. Required pages return 200, protected paths 404, and HEAD download redirects to the unchanged Android 2026.11.06 APK. The current public update manifest remains unchanged.

Live browser checks repeated click extension, real bottom-wheel copyright eating and credit-focus restoration successfully, with no browser errors. Full-width footer and mask removal remain; only the pond logo is interactive in the landscape. Inspected the actual restored bottom-context capture at `~/.local/share/kvekk-deploy/2026.11.06-website-footer-restore/website-footer-production.png`; adjacent JSON and `website-live-verification.json` record results. Source/evidence commits were pushed without including unrelated iOS edits. No private CI monitoring or Android release changes.
