# Verification — 7 November 2026: in-app Libby and source redesign

Scope: Libby as a native source (setup-code pairing, loan download, on-device multipart → chaptered conversion, playback), Explore → exact Libby title, redesigned Sources cards/sheet, dedicated Libby page and Welcome copy. Implementation started in a Codex session that stopped at its usage limit during visual review; it was finished and released from the integrated tree below.

## Android checks

- Isolated QA package `app.mybooks.libbydesignqa` on `MyAudiobooks_API36` / `emulator-5554`, normal font scale. The real `app.mybooks` installation was not touched.
- `SourceWelcomeDesignTest` (7 cases, including `exploreExactTitleOpensMatchingLibbyPage`, which failed before integration), `LibbyConversionPlaybackTest` and `NativeSourceUiTest`: 9/9 passed after the final Libby page change.
- Signed gate: 1,085 JVM tests, zero failures/errors, two skipped; release lint passed after migrating `LibbyBrowserActivity` back handling to `OnBackPressedDispatcher` (lint `GestureBackNavigation`). The back-gesture path itself was not exercised on a device.
- iOS: `scripts/build_ios.py build` succeeded for the carried iOS catch-up batch on the `My Audiobooks QA` simulator (compile only; the generic destination fails to link x86_64 because the native offline-audio bridge is arm64-only).

## Design review

Inspected complete-screen captures: Sources list (rounded cards), Libby source sheet (unconnected/connected), Libby page (disconnected, and with an Explore title), Explore results, catalogue book details with **Listen with Libby**, My Library and saved book details, Welcome sources. Adopted: the Explore title on the Libby page is now its own card with the page's Fraunces heading, and **Generate setup code** becomes tonal when a title is in context so **Open title in Libby** is the single primary action. Deferred recommendation: section labels between the setup-help links and library links on the Libby page.

Not verified: borrowing or downloading a real loan with a live library card.

## Authorized public release and production website

Release `2026.11.07`, code 83, is built from `84aedc69cd5309f2c62002d059a704204326469a`; immutable tag `v2026.11.07` points there. A first stage attempt stopped because root `OPEN_SOURCE_NOTICES.txt` lacked the new Libby protocol acknowledgement embedded in the APK; the notices were synced, the tree rebuilt (byte-identical APKs) and staged. The superseded receipt is kept under `superseded-6998617/`.

Published [Kvekk 2026.11.07](https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/tag/v2026.11.07) after checking the draft's six asset names, sizes, SHA-256 digests and public target `2d20853` against staging. `deploy.py --step verify` passed anonymous downloads, manifest, checksum, package/version and signature checks.

- Universal APK SHA-256: `3a7315d711a2633741487e1459fe51df78014119e3384e2d7bdd2ab78fadf595`.
- Arm64 APK SHA-256: `30cfa82994ccf3ac3c0b04a14cefe254ec94e2f6fc01e67e514256b708866558`.
- Evidence: `~/.local/share/kvekk-deploy/2026.11.07/{build,stage,public-verification}.json`. No private CI was monitored. Source main was pushed after public verification.

The website passed frozen install, pond and backend tests, Astro build, Markdown generation and API staging; its source copy now names Libby library loans. Production deployment `dpl_2MAHruQA3mkW1j2Hizjdgb6gHg9v` used the saved `kvekk-site` project/team IDs with no rebuild after linking. Live [kvekk.no](https://kvekk.no) HTML SHA-256 `5589cc4d48e84b80ed91e0e70374d4feab3050480c2a8babf1fe18416886aa5c` matches prepared dist and shows `2026.11.07`; Home, About, Privacy and index.md return 200; backend/package/environment paths return 404; HEAD `/api/download` returns 302 to the new universal APK. Live 1440×1000 Chrome capture: `~/.local/share/kvekk-deploy/2026.11.07/website-production.png`.

No phone installation or physical playback was performed.
