# Store catalogs and author support public release, 13 November 2026

Release **2026.11.13**, code **89**, package `no.nixo.kvekk`, binary source **`e189e620257a5a24ccc58bb577d691bd7fca4cf6`**, immutable source tag **`v2026.11.13`**.

## Integration and native checks

The only open Kvekk pull request was [PR #16](https://github.com/nixolas1/kvekk-audiobook-library/pull/16). It was marked ready and merged by rebase; the primary main checkout fast-forwarded to `ba54569`. Its content matched the tested branch tree. The release version was allocated above all fetched branch/tag codes and the latest public release, which were code 88. The only reachable Android target was the preserved emulator; it had no installed `no.nixo.kvekk` package. No physical phone or release-app upgrade was performed.

The signed gate on final committed release source passed **1,330 JVM tests, zero failures/errors and two skipped**, release lint with **zero errors and 302 warnings**, and both APK package/version/release-certificate/ABI checks. Earlier integrated emulator checks passed all 14 selected cases, followed by the strengthened native-option/unlike/unfinish case and the scoped spacing/copy journey. See [native evidence and limitations](verification-2026-11-13-finished-book-support.md) for actual full-screen screenshots, the exact 24 dp badge boundary, fixture provenance and paid-provider limits. The isolated QA app remains installed; existing app data, accounts, audio and folder grants were preserved.

## Public Android artifacts

[Public release 2026.11.13](https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/tag/v2026.11.13) was published as latest after all six uploaded draft names, sizes and GitHub SHA-256 digests matched staging. The public tag targets the public repository's own default-branch commit `2d20853f79ef3179214e108aa69d67263de980e2`; no private application source history was pushed there.

Anonymous full downloads verified both APK hashes, package/version/signature, the canonical update manifest, notices, corresponding-source archive and checksum coverage. Anonymous latest-manifest lookup also returned version 2026.11.13/code 89 with the exact universal APK URL.

| Artifact | SHA-256 |
| --- | --- |
| [Universal APK](https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/download/v2026.11.13/Kvekk-v2026.11.13.apk) | `31c4e80d52197159ba61f0dcc92ce59e0b9dbb7ddf9185070b5a9849604f0781` |
| [Arm64 APK](https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/download/v2026.11.13/Kvekk-v2026.11.13-arm64-v8a.apk) | `0c7e5c01db692e03a13856dee7f99adb5f507b001c0ea89f129e3b91326ce925` |
| update.json | `085d5e553daeb127235ac5f77b9c810e47f495562ee8948f7e560270b6ba05fe` |
| OPEN_SOURCE_NOTICES.txt | `31e1f4111a3aae0a9b273688e6cc41af630589449b9bb86228be8e7c8cafee2d` |
| FFmpegKit-6.0.4-corresponding-source.tar.gz | `5616c78342c74d3435ede360b29fb4a84342b0f1db94ba2bb816685d1ed5d044` |
| SHA256SUMS | `1f062f0d4ccbe9878ad6f82d23a069be7377bc10481ccfb6475b5843c7e708b1` |

Receipts and anonymous downloaded bytes are retained in `~/.local/share/kvekk-deploy/2026.11.13/`, including `build.json`, `stage.json`, `public-draft-inspection.json` and `public-verification.json`. Existing tags/assets and earlier receipts were preserved. Source tag push triggered the existing private workflow; no private CI monitoring occurred. The version-bearing source branch was pushed only after anonymous public verification.

## Production website

Frozen dependency installation, the pond test, all 12 backend tests, Astro build, Markdown generation and backend staging passed before committing the release tree. The exact prepared dist was linked to the saved Kvekk project/team only after public Android verification. The generated dist environment file was deleted without reading it, `.env*` exclusions and project identity were verified, and no rebuild occurred after linking.

Deployment **`dpl_6beCKsTgHL52WVKbdbuWZzz5qL7P`** is READY and aliased to [kvekk.no](https://kvekk.no); immutable deployment URL: [kvekk-site-aryry7woc-nico-eltonapps-projects.vercel.app](https://kvekk-site-aryry7woc-nico-eltonapps-projects.vercel.app).

The live homepage SHA-256 **`96a276d6d57b5611c9b7deb5dadc2bea9c6b1407df0924dcff34ae2c0769e69e`** matches prepared `dist/index.html`. The visible version and JSON-LD are 2026.11.13. Home, About, Privacy and index.md returned 200. Backend, package, environment and Vercel project-file probes returned 404. HEAD `/api/download` returned 302 to the exact new universal APK, avoiding a counter increment. No interest form was submitted.

An actual isolated Chrome viewport at 1440×1100 was inspected with Version 2026.11.13 visible beside the download actions. The contextual screenshot is `~/.local/share/kvekk-deploy/2026.11.13/website-production.png`; its viewport/version bounds and live results are in `website-screenshot.json` and `website-live-verification.json`. This website follow-up changes only release links/version; no broader browser UI suite was repeated.
