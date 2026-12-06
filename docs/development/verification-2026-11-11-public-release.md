# Public Android and website release, 11 November 2026

Release source: `4fe40f4`, Android **2026.11.11**, version code **87**, package `no.nixo.kvekk`. PR #13 (ABB long-table torrent resolution) and PR #14 (listener discovery/settings) were merged before allocating this version. Native iOS changes already on main are included as source history, not an Android release verification claim.

## Listener checks before release

The isolated Android QA app at `bed7dfb` and final journey fixture `bad1d72` passed all 14 selected instrumentation tests (35.98 seconds), plus the final populated Profile period-menu/history/language journey (1 test, 6.079 seconds). The ABB-focused HTML JVM suite also passed after its rebase. Complete normal-text empty/populated Profile and period-menu captures were inspected; the listened-duration/period header is adjacent and the History/About outer icons align with the section content edges. The menu exposes all four periods and month/week selection works. Existing settings, recommendation and source journeys remain covered by the focused batch.

QA evidence: `~/Documents/Codex/2026-11-11/outputs/listener-discovery-settings/`, including `final-profile-manifest.json`. Sample books/activity are injected fixtures, not measured playback. Real app libraries, accounts and folder grants were preserved. No physical phone update, physical audio output or live-provider/account breadth was tested.

## Signed artifact and public delivery

The saved pipeline signed gate passed on the committed release source: 1,293 JVM tests, 2 skipped, no failures/errors; release lint; universal and arm64 package/version/signature/architecture verification. The build completed in 2m 24s. Both APKs use the established production signing certificate.

- Universal APK SHA-256: `13ce4652414e61e38e7032109313cf0a2971f90dfb7b76c935df0fe9a44cd473`.
- Arm64 APK SHA-256: `7d755efde9ea5073eb3623efd4cd498787666f8bc55fbf81630bc0728f205d3d`.

The complete draft's six uploaded asset names, sizes and GitHub digests matched `stage.json` before publication. [Public release 2026.11.11](https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/tag/v2026.11.11) is latest. Anonymous full downloads passed APK metadata/signing, exact byte hashes, canonical manifest, source archive/notices hashes and checksum coverage. Receipts are `build.json`, `stage.json`, `draft-inspection.json` and `public-verification.json` under `~/.local/share/kvekk-deploy/2026.11.11/`. The immutable private source tag is `v2026.11.11`; private CI was triggered by tag push and was not monitored.

## Production website

Prepared website checks passed: frozen dependency install, pond tests, backend tests, Astro build, discovery Markdown and backend staging. After anonymous Android verification, the same prepared `website/dist/` was linked to the saved project/team and deployed without rebuilding. Production deployment `dpl_JAGVXkk7BEH67ULRcZnfUMDqpoL7` is READY at [kvekk.no](https://kvekk.no).

Live homepage SHA-256 `59f65ce94432cabdfb98784d852bf4d4e2d30c1659ce5c95a5affa2b75811641` matches the prepared `dist/index.html`. The page and JSON-LD carry 2026.11.11. Home, About, Privacy and index.md returned 200; backend/package/environment probes returned 404. HEAD /api/download returned 302 to the exact universal 2026.11.11 APK without incrementing its link-use counter. Public artifact verification above downloaded the actual universal and arm64 bytes.

Actual desktop/mobile light/dark browser checks passed overflow, download links, screenshot carousel/dialog, theme switching and pond interaction. The contextual desktop homepage screenshot shows Version 2026.11.11. Live checks, browser checks and screenshots are retained in the deployment evidence directory; `website-production.png` is the normal desktop dark capture. No physical touch, installation or device output is implied.
