# Homepage feature catalog and FAQ verification

Local website work on `codex/website-features-faq`, based on `8081791c30e68112278a1c392d58fb2bf3f50212`. The reviewed artifact is `website/dist/index.html`, SHA256 `818f0b7e21ee75d9a6184b9852d25a2748b2c4e46934d44d1be7770592046105`. This batch was not deployed and changes no Android source or release identity.

The homepage now places nine grouped feature disclosures and eight FAQ disclosures between the native screenshot gallery and pond. Library, series and discovery lead, following the current gallery order. Claims were checked against the root README, screenshot provenance and library-care guide. Provider and protected-audio limitations remain explicit. Original screenshot files, hero, download controls and pond are unchanged.

## Checks

All commands completed with exit code 0 from `website/` unless noted:

- `bun install --frozen-lockfile`
- `bun run build`: static Astro build plus generated Markdown page/section mirrors and combined text.
- `node --test backend/backend.test.mjs`: 12 passed.
- `bun test src/lib/pond-life.test.ts`: one passed, nine assertions.
- `node backend/stage.mjs`: reviewed routes and Markdown/text response headers staged locally.
- `bun run check:ui http://127.0.0.1:4327 /tmp/kvekk-website-features-faq/existing`: desktop 1440×1100 and mobile 390×844, each light and dark. Overflow, APK/Obtainium links, screenshot carousel/dialog, theme switch and pond interaction passed. No browser page errors.
- `node /tmp/kvekk-website-features-faq/verify.mjs`: all eight visible FAQ questions/answers match their JSON-LD values; SoftwareApplication has Android scope and 33 feature strings. All five Markdown mirrors match `public/` and `dist/` and respond locally. Native disclosures open with Enter, close with Space and expose answers with JavaScript disabled. Four themed layouts have no horizontal overflow.
- `git diff --check` from the repository root passed.

The focused check and verbose logs are under `/tmp/kvekk-website-features-faq/`. Section viewport captures are `{desktop,mobile}-{light,dark}-{features,faq}.png`, with a feature group and provider FAQ expanded. Existing check captures, including complete page context, are in `existing/`.

## Design review

The design retains the site's parchment/walnut tokens, Fraunces headings and quiet dividers. Desktop introduction and disclosure columns stack on mobile. Normal text size was used throughout. Review adopted clearer feature/FAQ headings and separated summary hints in Markdown with third-level disclosure headings. Corrected outputs were rebuilt and inspected. Open content, alignment, chevrons, wrapping and adjacent sections were rechecked in both themes. Independent fresh-eye review of desktop/mobile light/dark captures found no required corrections. Optional shorter library bullets were deferred because the full catalog is intentionally disclosed. No extra decoration or screenshot retouching was introduced.

This establishes local website layout, static content, semantic data agreement and browser interactions. It does not retest provider accounts, app playback, Android notifications or a production deployment. FAQ structured data and llms discovery files describe visible content; neither guarantees search features or indexing.
