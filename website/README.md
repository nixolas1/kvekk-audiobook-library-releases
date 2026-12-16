# Kvekk website

Astro frontend with two dependency-free Vercel Functions. Optional iOS interest and aggregate download-link uses live in private Upstash Redis; registration does not send email. [Backend procedures](backend/README.md) own storage, privacy and endpoint behavior.

Production is [kvekk.no](https://kvekk.no), served by the existing `kvekk-site` project. Canonical project/team IDs and the public Android channel live in [saved deployment defaults](../scripts/deploy-defaults.json). [Public distribution](../docs/development/public-distribution.md#saved-deployment-pipeline) owns the complete authorized Android → anonymous verification → website flow.

The [iPhone guide](src/pages/ios.astro) and home page use the verified SideStore feed when present. Without it, the guide explains local IPA installation and the interest form offers an optional launch email. Once the IPA is available, the form keeps anonymous interest and removal of previously registered addresses. [SideStore packaging and verification](../docs/development/ios-sidestore.md) owns the opt-in feed shared by the guide and the iPhone app.

## Local development and preparation

```sh
bun install --frozen-lockfile
bun run dev
```

From the repository root, `python3 scripts/deploy.py` prints the offline deployment plan. After allocating the Android version, `python3 scripts/deploy.py --step sync --execute` synchronizes `src/config.ts` and `api/download.js` from Gradle. Then run these commands in `website/`, **before the final source commit/Android release build**:

```sh
bun test src/lib/pond-life.test.ts
node --test backend/backend.test.mjs
bun run build
node backend/stage.mjs
```

The build regenerates Markdown mirrors from rendered HTML, including the homepage feature and FAQ sections and `llms-full.txt`. Staging prepares only reviewed API files and protection routes. A build clears linking metadata, so finish all builds before linking. `bun run dev` previews the frontend without serving the Vercel API routes.

## Production deployment

Only proceed after the matching public release assets and canonical update manifest pass anonymous verification. Use the plan's explicit Vercel argv and `website.cwd` (`website/dist/`), never the private Android repository:

1. Link explicitly to `kvekk-site` in scope `nico-eltonapps-projects` using the saved plan.
2. Remove a generated `dist/.env.local` without printing it. Keep `.env*` exclusions. Verify `dist/.vercel/project.json` exactly matches the saved `projectId`, `orgId` and project name. Keep credentials in existing private production settings.
3. Run the plan's production deploy command from the same prepared `dist/`. **Do not rebuild after linking.** No DNS, Git integration or unrelated project changes are needed.
4. Verify the live homepage matches the prepared `dist/index.html` hash and displays the Gradle version (including JSON-LD). Home, About, Privacy and `index.md` must return 200; backend/package/environment paths must return 404. `HEAD /api/download` must return 302 to the exact public universal APK; HEAD avoids incrementing its counter.
5. Run the read-only verifier below. It captures the actual live homepage at a normal desktop viewport with the release version visible. Save the deployment ID alongside its checks and screenshot in dated evidence.

From the repository root, check the installed Node, website `playwright-core` dependency and Chrome before publishing:

```sh
python3 scripts/verify_website_release.py --preflight
```

After deploying the prepared directory, pass the version allocated in Gradle and a task-owned evidence directory:

```sh
python3 scripts/verify_website_release.py --dist website/dist --version <versionName> --output /tmp/kvekk-release-evidence
```

The verifier reads the canonical HTTPS origin and public repository from `scripts/deploy-defaults.json`, rejects a different dist directory, and writes `website-verification.json` plus `website-production.png`. It requires an exact homepage byte hash, visible release version, JSON-LD version, the required route statuses and the exact immutable APK redirect. It uses only `HEAD /api/download`, blocks that endpoint in the screenshot browser, and never follows the APK redirect. Chrome launches with an isolated temporary profile; set `CHROME_PATH` for a nonstandard installation. Missing runtime/browser dependencies fail preflight without installing anything. Requests and browser execution have time limits; mismatches fail immediately. If deployment propagation caused a mismatch, rerun this read-only check after confirming the deployed target.

`src/config.ts` owns release, feedback, community and source links; the immutable API target in `api/download.js` must agree. Do not describe link-use counts as completed downloads/installs, publish private source or environment files, or advertise an unpublished APK.

## Visual assets and historical evidence

[Root DESIGN.md](../DESIGN.md) owns design direction. [Screenshot provenance](screenshot-provenance.md) owns gallery origins; preserve original app pixels, self-hosted font licences and existing theme/pond behavior. Browser screenshots illustrate their tested artifact, not every device or physical touch behavior.

Current deployed Android/website identity and checks belong to the [13 November store and author-support release evidence](../docs/development/verification-2026-11-13-public-release.md). Earlier deployment/DNS snapshots are [dated evidence](../docs/development/verification-2026-11-02-restore-snooze-sources.md), not current configuration. Do not copy historical version numbers, deployment IDs or old DNS claims into the live workflow.

## UI Unslop web helpers

The repository's [UI Unslop skill](../.agents/skills/unslop/SKILL.md) is by Damir Sokolovsky ([@heydamir](https://x.com/heydamir)), CC BY 4.0. Its pinned upstream scripts stay unchanged. Website-local wrappers resolve the exact `playwright-core` and `ffmpeg-static` development dependencies recorded in `package.json` and `bun.lock`; they are not shipped in the static site or API staging.

Run from `website/`:

```sh
bun install --frozen-lockfile
bun run unslop:check
bun run dev
bun run unslop:snapshot http://127.0.0.1:4321 /tmp/kvekk-unslop/original.html Before --dark
bun run check:ui http://127.0.0.1:4321 /tmp/kvekk-preview
```

Snapshot uses installed Chrome/Chromium. Set `CHROME_PATH` if it is outside the helper's standard locations. It writes a self-contained static HTML copy and a `.live.png` of the actual page. Scripts and canvas animation do not survive in the HTML copy; use the live screenshot and browser checks for the pond. `check:ui` captures desktop/mobile light/dark states and checks overflow, download links, screenshot carousel/dialog, theme switching and a pond interaction. It does not submit interest forms or follow download links.

For an explicitly requested story, supply a task-owned HTML file using the upstream story format, then run `bun run unslop:story /tmp/kvekk-story/story.html /tmp/kvekk-story/story.mp4`. The wrapper puts the pinned local ffmpeg on PATH. This avoids depending on system codec libraries. Story rendering is optional and is not run by install, build or snapshot. Keep generated HTML, frames and videos outside the repository.

[6 November local polish evidence](verification-2026-11-06-unslop.md) records the helper smoke test and bounded design pass. Its deployment section records the authorized production delivery.

## Homepage content and discovery

`src/lib/home-content.ts` owns the grouped Android catalog and FAQ answers. The static homepage renders every disclosure body without JavaScript. The same FAQ records supply `FAQPage` Question/Answer data; feature text supplies the Android `SoftwareApplication.featureList`. Provider support remains conditional on account and title access. Structured data describes visible content and does not promise search rich results.

The normal build runs `backend/generate-discovery.py` after Astro. It writes page mirrors, `features.md` and `faq.md` section mirrors, and combined `llms-full.txt` to both `public/` and `dist/`. Keep these generated files in the same commit as content changes. The HTML advertises Markdown alternates and `/llms.txt`; its clean-text index links canonical pages and mirrors. Markdown routes remain `noindex, follow`; the sitemap lists canonical HTML pages only. The [llms.txt proposal](https://llmstxt.org/) is a reading aid, not an indexing guarantee. [SoftwareApplication](https://schema.org/SoftwareApplication) and [FAQPage](https://schema.org/FAQPage) define the semantic types used.
