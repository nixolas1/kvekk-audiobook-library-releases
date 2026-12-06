# Public release 2026.11.09.1

9 November 2026. Android and website source: `838dfc18cffe01ce63a6c36350b277c0ad75b8ba`, tagged `v2026.11.09.1`. Android versionCode 85, package `no.nixo.kvekk`. The tag and public assets remain immutable.

## Android release

[Public release](https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/tag/v2026.11.09.1).

- `python3 scripts/deploy.py --step build --execute` passed the JVM tests, release lint, signed packaging, certificate and ABI checks on the committed final tree. JVM reports contain 1,241 tests, zero failures or errors, and two skipped tests.
- The first build exhausted the default 3GB Java heap. A retry with a 6GB heap and two Gradle workers exposed an API 29 call in audio-deletion access. Commit `838dfc1` guards that call for Android 8–9. The final complete signed gate passed with the same session-only memory settings.
- Staging matched the notices, native libraries, pinned corresponding-source archive and canonical update manifest. The public draft contained exactly six assets. Uploaded names, sizes and server SHA-256 digests matched staging before publication.
- `python3 scripts/deploy.py --step verify --execute` anonymously downloaded all six published assets and verified their complete checksum coverage, manifest, package, version, release signer and ABIs. The release was the latest stable public release. Source tag and `main` were pushed. Private CI was not monitored.

| APK | SHA-256 |
|---|---|
| Universal | `eae2c827b998124ae81aac9fe0ffb98d175b1f989ba81463a0d3a8f646955526` |
| arm64 | `39d585f8e05ba1273397951a6a7c4ab785e050e3c936ec4b0dfb9af875f2e384` |

Version allocation fetched all known refs and found a maximum prior code of 84. Only `emulator-5554` was reachable, with no installed `no.nixo.kvekk`; no physical phone version or upgrade was checked. No user installation or data was changed. Earlier native journey evidence is scoped to its stated snapshots in [listening and recommendations verification](verification-2026-11-09-listening-releases.md).

## Website and analytics

[Production homepage](https://kvekk.no). Vercel production deployment `dpl_76eKET9NJXcjuvFmMy152Bes871k`, status READY, in the saved `kvekk-site` project and team. The prepared website included the requested Vercel Web Analytics integration and privacy wording before the final Android source freeze.

- Frozen dependency installation, one pond test, twelve backend tests, Astro build, Markdown generation and backend staging passed.
- The saved production flow linked the prepared `website/dist` to the exact configured project and deployed once, after public Android verification. No rebuild followed linking.
- The live homepage bytes matched the prepared homepage SHA-256 `ae98409898a362ac287dc20bbbc2cd6eb4158e6f8b11a2106ac204271514d6f5`, including version `2026.11.09.1` and its structured data.
- Home, About, Privacy and `index.md` returned 200. Backend, package and environment paths returned 404. `HEAD /api/download` returned 302 to the exact universal APK for this release.
- A fresh anonymous headed Chrome profile loaded `/_vercel/insights/script.js` with 200 and received 200 for its browser-generated `POST /_vercel/insights/view`. No page JavaScript errors occurred. Initial headless checks generated no page-view event because the analytics script filters automated browsers. Dashboard reporting latency was not checked.

Functional verdict: public artifact and website delivery gates passed, including an accepted analytics page view. Visual verdict: the actual live homepage was inspected at 1440×1100 and as a complete 1440×2367 page, with the correct version, readable download block, intact screenshots and footer, and no horizontal overflow. Request adherence: one Android release and one website deployment included the integrated batch and analytics. No restyle or user-device changes were made.

Receipts and verbose logs remain outside Git at `~/.local/share/kvekk-deploy/2026.11.09.1/`. Durable contextual and full-page images plus verification JSON are in `~/Documents/Codex/2026-11-09/outputs/kvekk-2026.11.09.1/`, named `website-production.png` and `website-production-full.png`. These capture the website's established sample app gallery; they are not new native device evidence.
