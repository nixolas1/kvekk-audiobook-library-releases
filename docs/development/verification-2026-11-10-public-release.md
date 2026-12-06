# Public release 2026.11.10.1

10 November 2026. Android and website source: `004465917941b0ff9d0145dab8887771b571989b` on `washi/test-round-nov10-fixes`, tagged `v2026.11.10.1`. Android versionCode 86, package `no.nixo.kvekk`. The tag and public assets remain immutable.

## Android release

[Public release](https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/tag/v2026.11.10.1).

- The batch is the 10 November test round: book-detail sources and upcoming release dates, source search suggestions, Standalones and shorter series card titles, and Explore at about 500 library and 3,000 catalog books. Scope and the iOS checklist are in [IOS-TEST-ROUND-20261110](ios-parity-backlog.md).
- `python3 scripts/deploy.py --step build --execute` passed the JVM tests, release lint, signed packaging, certificate and ABI checks on the committed final tree. JVM reports contain 1,280 tests, zero failures or errors, and two skipped tests.
- The first build attempt failed in `:app:packageRelease` after tests and lint had passed, with no cause in the log; an idle Gradle daemon from the same worktree was running alongside the script's `--no-daemon` build. A standalone `packageRelease --stacktrace` then succeeded, and after `./gradlew --stop` the official build step passed and wrote the receipt. The failed log is kept as `build-attempt1-failed.log`.
- Staging matched the notices, native libraries, pinned corresponding-source archive and canonical update manifest. The public draft contained exactly six assets. Uploaded names, sizes and server SHA-256 digests matched staging before publication.
- `python3 scripts/deploy.py --step verify --execute` anonymously downloaded all published assets and recorded `verified: true` in `public-verification.json`. The source tag and branch were pushed after verification. Private CI was not monitored.

| APK | SHA-256 |
|---|---|
| Universal | `48853a3eb7faf9f5f93845dfd7839fc682ab6aa944adcb5e969ad3e1be52402c` |
| arm64 | `75c2cdd3540d5cfb3e3cc33faa0b975f9f9a250b9013156f15989ef781af39e4` |

Version allocation fetched all refs and tags and found a maximum prior code of 85. Only `emulator-5554` was reachable, with a debug `no.nixo.kvekk` test install at code 85; no physical phone version or upgrade was checked. No user installation or data was changed.

## Device checks before the release

On `emulator-5554`, a debug build showed the changed book-detail, source search, Library and Explore screens, including Mark as read and Undo in Your recommendations. The on-device `SourceResultsSheetTest` passed. `ExploreScaleTest` (500 saved, 3,000 catalog books) was run against this batch and its parent commit on the same emulator after a reboot. The emulator was much slower than earlier the same day for both builds, so the 15-second first-pick budget failed for both and the distance-switch timings could not be measured:

| | Parent | This release |
|---|---|---|
| Explore first pick | 18.9–19.0 s | 16.5 s (one run over 15 s) |
| Explore first frame | 2.7–3.7 s | 1.9–2.1 s |
| Your recommendations placeholder | 0.85–0.95 s | 0.48–0.60 s |
| Your recommendations first result | 16.8–17.1 s | 14.6–14.7 s |

## Website

[Production homepage](https://kvekk.no). Vercel production deployment `dpl_4A58SsjynoAdtuAoW7ngdcGW6cRo` in the saved `kvekk-site` project and team.

- Frozen dependency installation, the pond test, backend tests, Astro build, Markdown generation and backend staging passed.
- The prepared `website/dist` was linked to the exact configured project, its generated `.env.local` removed, and deployed once after public Android verification. No rebuild followed linking.
- The live homepage bytes matched the prepared `index.html` SHA-256, including version `2026.11.10.1` and its structured data (`softwareVersion`).
- Home, About, Privacy and `index.md` returned 200. Backend, package and environment paths returned 404. `HEAD /api/download` returned 302 to the exact universal APK for this release.
- A fresh headless Chrome profile captured the live homepage at 1440×1100 with the version and download block visible. Analytics page views were not rechecked in this release.

Functional verdict: public artifact and website delivery gates passed. Visual verdict: the live homepage at 1440×1100 shows the correct version and download block; the full page was not inspected. Request adherence: one Android release and one website deployment for the integrated batch.

Receipts, logs, `public-notes.md` and `website-production.png` remain outside Git at `~/.local/share/kvekk-deploy/2026.11.10.1/`.
