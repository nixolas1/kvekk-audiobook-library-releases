# Profile public release, 11 November 2026

Release **2026.11.11.1**, code **88**, package `no.nixo.kvekk`, binary source/tag `e01617f` / `v2026.11.11.1`. Approved PR #15 was merged first, including the exact Medium-label local preview (`636c213`). This release preserves large bold duration/counts, smaller Medium labels, neutral “this”, an accented chevron, and a 2-physical-pixel underline under the period word only. The separate undated library snapshot is removed; History/About has 8 dp extra space above it.

## Native verification

The final preview app built and was inspected through the existing populated Android fixture, saved at `~/Documents/Codex/2026-11-11/outputs/profile-medium-labels/profile-populated-context-dark.png`. Earlier focused checks of the same layout/period semantics passed four cases at `a25944e`, including all four period switches, empty/populated counts, History and Languages; the last Medium/chevron adjustment used only the existing preview capture, with no broad cosmetic rerun. [Preview evidence](verification-2026-11-11-profile-title-typography.md) preserves the preceding states.

The release gate on final committed source passed **1,293 JVM tests, 2 skipped, no failures/errors**, release lint and universal/arm64 package/version/signature/ABI verification. Gradle completed in 1m 50s. No physical phone was connected or modified. Samples are injected emulator activity, not measured playback or physical-output proof.

## Public assets

[Public release 2026.11.11.1](https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/tag/v2026.11.11.1) was published only after all six draft asset names, sizes and GitHub SHA-256 digests matched staging. Anonymous full downloads verified both APK bytes/version/signer, canonical manifest, notices, corresponding-source archive and checksum coverage.

- Universal SHA-256: `241667de600a98005912690fb9539e48f0fa747e8ebab7b479b657a5585c8d3f`.
- Arm64 SHA-256: `3a6bae1a1f9d81aec912caad0f5306f67577bd6e1b55d61259b0108535eb275d`.

Receipts are in `~/.local/share/kvekk-deploy/2026.11.11.1/`: `build.json`, `stage.json`, `draft-inspection.json`, `public-verification.json`. Earlier tags/assets and receipts remain unchanged. The source tag triggered private CI; no private CI monitoring was performed.

## Production website

Website frozen-install, pond/backend tests, Astro build, discovery generation and backend staging passed. After anonymous public-asset verification, the exact prepared `website/dist/` was linked to the saved Kvekk project/team, generated local environment file removed, project identity verified, and deployed without rebuilding.

Production deployment `dpl_BvM1ESbhMZ22qWZU95gcuBjqsyFr` is READY at [kvekk.no](https://kvekk.no). Homepage SHA-256 `09cdc380bc33125ad2c1806d162d5ae0837c1a556e464cd67b6b02d3ef28e8c5` matches the prepared bytes and the visible version/JSON-LD are 2026.11.11.1. Home/About/Privacy/index.md returned 200; backend/package/environment probes returned 404. HEAD /api/download returned 302 to the exact new universal APK, avoiding a counter increment. Both actual APK downloads were already verified above.

Desktop/mobile light/dark browser checks passed overflow, links, gallery/dialog, theme and pond interaction. The actual contextual desktop screenshot was inspected with Version 2026.11.11.1 visible; it is saved as `website-production.png` alongside `website-live-checks.json` and `website-browser/checks.json` in the receipt directory.
