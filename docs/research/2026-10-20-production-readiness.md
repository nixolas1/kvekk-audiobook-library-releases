# Production readiness and Google Play assessment — 20 October 2026

Reviewed source: `16c4f8b946b8162f10d9e233a3f8cd0f944ef596`, version **0.9.8 (22)**, minSdk 26 / targetSdk 36. Source tree was clean at the start. This is an assessment, not a release approval or a legal opinion. No application behavior was changed or release published.

## Decision

**Do not submit the current app to Play yet.** The listener/player foundation is credible, but the bundled source offering, Audible conversion, privacy/licensing surfaces, recovery, and release verification need work. An “I accept the risks” dialog does not exempt an app from Play policy.

Keep the personal, on-device design. A mandatory My Audiobooks account would add backend, privacy, security and deletion obligations without fixing the main reliability gaps. Prioritize portable backup/restore over cloud accounts.

## Audible, AudiobookBay and the Stremio comparison

Google prohibits apps that encourage copyright infringement, not just apps that host infringing files. Google's network-abuse policy also covers unauthorized service access, use contrary to service terms, and downloaded executable code. A user warning or a different repository does not change those obligations. [Intellectual property](https://support.google.com/googleplay/android-developer/answer/9888072), [device and network abuse](https://support.google.com/googleplay/android-developer/answer/16559646).

Stremio documents a distinction between official addons and independently developed, manually installed community addons. Its addon protocol commonly uses HTTPS endpoints returning JSON, rather than downloaded Android binaries. This is a useful architectural precedent, **not evidence that Google will approve this app or these particular providers**. [Stremio terms](https://addons.stremio.com/tos), [addon protocol](https://github.com/Stremio/stremio-addon-sdk/blob/master/docs/protocol.md).

### What exists here

- `sources/SourceRegistry.kt:26,42`: Audible is constructed natively; the included marketplace packages are automatically installed on first use.
- `marketplace/plugins/audiobookbay.source.json` is shipped in assets and the app-maintained catalog. Calling it community-maintained would not describe the current distribution accurately.
- Declarative JSON/HTML packages already separate discovery/resolution from transfers and playback. They use bounded responses, HTTPS/domain checks and permission previews. This is a good foundation.
- Audible registration, account access, licensing and protected-audio conversion remain in the binary. Existing declarative runtimes cannot simply replace this protocol.

### Recommended distribution boundary

| Area | Play candidate | Separate direct distribution |
| --- | --- | --- |
| Library/player | Local import, DRM-free files, chapters, offline playback, backups | Same common core |
| Bundled sources | Only sources whose distribution and access rights have been checked | Explicit source policy still required |
| AudiobookBay | Remove from bundled packages, first-run installation, app-maintained recommendations and promotional material | Separate distribution does not itself establish lawful use |
| Audible | Authorized integration if obtainable; otherwise external official-app handoff and user-selected files they have rights to use | Existing integration remains a separate terms/DRM/legal question |
| Extensions | Restricted declarative packages or HTTPS resource protocol with meaningful consent and governance | Broader capabilities must still be reviewed for security and legality |

My recommended lower-risk Play launch is a useful standalone player plus vetted lawful catalogs. Generic community extension support is a possible later release, subject to review of actual capabilities, content and presentation. Do not make the Play app an installer or advertisement for a prohibited integration, or hide functionality only during review.

**Audible is the harder boundary.** Its published US terms prohibit circumventing content protection. User ownership and successful official-page login do not establish permission to implement the current licensing/decryption/conversion workflow. Check the relevant market terms and obtain qualified review or written authorization before making approval claims. Moving the same workflow behind a remote service or a checkbox does not resolve this. [Audible terms](https://www.audible.com/legal/conditions-of-use).

Technically, extending the current runtime to support Audible would be substantial work. Avoid designing a generic “decrypt protected audiobook” capability into the Play core merely to call it a plugin. Remote addons also introduce credential exposure and hosting requirements; never send Amazon credentials or license material to arbitrary community servers. This conflicts with the project's on-device preference unless carefully redesigned.

### Community-plugin requirements

1. Keep official and community provenance truthful. Show publisher identity, source URL, version, permissions, destination domains and what leaves the phone before installation.
2. Pin publisher identity and package provenance. Current SHA-256 validation detects a mismatch against a catalog, but a compromised catalog can provide a different package and checksum. Add a trust/update model, permission-change review, rollback and revocation.
3. Prevent a same-ID package from another publisher silently taking over source identity or credentials. `SourceStore.install` currently replaces an installed package by its ID; validate identity continuity as part of update handling.
4. Keep secrets source-scoped; clear/revoke them on removal where appropriate. Redact logs and issue attachments. Review URL redirects, DNS resolution to private networks, image fetches and download URLs, not only initial catalog requests.
5. Offer disable/remove/report actions, broken-plugin isolation and a documented abuse/takedown process. Review applicability of Play user-generated-content rules if hosting a public submission/catalog service.
6. Do not load remote DEX/JAR/native libraries. The interpreted-code exception is not permission to violate other policies. Current declarative manifests are a simpler security boundary.

A useful consent message explains who operates the source, which domains receive searches/authentication, and how to remove it. “Use only content you have rights to access” is appropriate education, not a liability waiver or approval mechanism.

## Product and engineering findings

| Priority | Finding and evidence | Required outcome |
| --- | --- | --- |
| P0 — Play | No app-wide privacy policy surface; Profile has only sources/downloads/playback/appearance/import/link. `ui/ProfileScreen.kt:17` | Public privacy URL, in-app access, accurate Data safety declaration and contact/retention/deletion details |
| P0 — distribution | No root project license or comprehensive dependency-notice inventory found; only the series-picks license is tracked. `app/build.gradle.kts:49` excludes AL2.0/LGPL metadata resources | Choose project license if publishing as open source; generate notices for actual direct/transitive/native components and satisfy their obligations |
| P1 — durable data | `AndroidManifest.xml:10` disables Android backup; no library export/restore UI | Versioned backup of library, progress, follows, feedback and preferences; restore preview and merge rules; folder relinking; exclude credentials and require sign-in again |
| P1 — data race | `data/Library.kt:181`: `acceptDownload` reads a book, measures files, then replaces the entire stale record | Update acquisition/audio columns without overwriting newer progress/completion; reproduce concurrent playback/completion in a regression test |
| P1 — identity | `data/Library.kt:138`: `add` performs check-then-insert without a transaction/unique source identity constraint | Concurrent saves/syncs must not create duplicate source records; add an interleaving test before choosing a fix |
| P1 — scale | `AudioService.kt:45` saves progress each second; `Library.kt:69` observes all books and `ui/App.kt:67` collects them at the root | Separate hot progress state from catalog list, avoid unnecessary full-row decoding/sorting, profile under playback with realistic chapter-heavy libraries |
| P1 — recovery | `Library.kt:225`: folder scan imports incrementally, then throws at depth >10 or 2,000 visited directories | Report partial success, allow resumable/scoped scans and cancellation; avoid rescanning all imported track URIs for every folder |
| P1 — failure handling | Strict track JSON parsing and no explicit database-corruption recovery UX found | Preserve recoverable data, explain recovery options, never silently reset a corrupt database |
| P1 — support | No About/help/issue-report/privacy/licenses hub | Version/build/channel, developer, source link, public issue tracker or support email, known issues, redacted diagnostics with preview |
| P1 — downloads | Existing free-space checks, resumable transfers and foreground timeout handling are useful; no Wi-Fi-only/metered-network preference found | Explicit metered-download policy; verify destination-full, staging-space, revoked folder grants, network switches, retry and process death |
| P2 — listening | No bookmarks/notes feature found | Named bookmarks, reliable sleep/resume behavior, configurable rewind after pause and convenient “locate missing audio” recovery; prioritize with beta users |
| P2 — polish | Many user-facing strings live directly in Kotlin; no app-level localization workflow found | Extract strings, pluralization and locale formatting; verify long titles, large fonts, RTL, landscape and tablets |

The data-race and duplicate findings are **code-level risks**, not observed user-data loss in this audit. SQLite transactions around expensive media probing should not be the default fix: measure first, then perform a short atomic update against current state.

Backup is a production priority even if cloud backup stays disabled. Device-to-device behavior varies by Android/manufacturer; do not promise portability based on the manifest alone. Audio stored outside the app can survive uninstall, while library metadata and private offline packages need separate treatment. Backup import should retain file identity hints and support user-granted relinking rather than assuming old content URIs still work.

The app already has some good foundations: additive Room migrations, isolated source errors, encrypted Keystore-backed credentials, explicit download states, preservation of imported originals, natural chapter ordering, audio focus/noisy-headphone handling, and lifecycle-aware UI collection. Migration tests for **1→3 and 2→3 already exist** in `DiscoveryPersistenceTest`; the separate `LibraryMigrationTest` only covers 1→2. Series picks already renders its Loot Table license in `SeriesPicksScreen.kt:295`; that does not cover the rest of the app's dependencies.

## Accounts, About, support and licenses

An app account is optional. Keep “Connected services” distinct from a My Audiobooks identity. Provide disconnect/sign-out and local-data deletion with clear consequences. If a future sync account is created in the app, implement both in-app and web account deletion. A provider disconnect must not pretend to delete the user's Amazon account. All apps need privacy disclosures; local-first does not mean no network data is transmitted. Map searches, artwork requests, authentication, TorBox magnets, torrent peer IP exposure and any diagnostics before completing Data safety. [User Data policy](https://support.google.com/googleplay/android-developer/answer/10144311).

An About & Help screen should contain version/build/channel, project/developer information, privacy, open-source notices, support, changelog and diagnostics export. GitHub issues are useful only if users can actually access the repository; otherwise use a public support repository or email. Preview/redact diagnostic data, especially signed URLs, cookies, account IDs, file paths and listening history. Do not send reports automatically without a documented choice.

Open source is not a Play requirement. If the project is advertised as open source, publish source under an explicit license. Separately, dependency license obligations apply even to a closed-source app. Inventory Compose, AndroidX, Room, Media3, Kotlin/coroutines/serialization, OkHttp/Okio, Coil, jsoup, FFmpegKit/FFmpeg, libtorrent4j and native/transitive dependencies, plus fonts/artwork/catalog datasets. FFmpeg's obligations depend on the actual build configuration; copying a generic LGPL notice is not enough to verify a binary. [FFmpeg legal guidance](https://ffmpeg.org/legal.html).

## Play release work

- Build a dedicated Play flavor/artifact that excludes disallowed integrations and assets at compile/package time. A hidden menu is not separation. Establish an upgrade policy for users of the current direct APK; preserve data and be honest about features that will not carry over.
- Add signed AAB generation, Play App Signing/upload-key planning, bundletool install testing, native symbols and reproducible artifact identification. Current automation publishes APKs to GitHub. Decide signing continuity before users depend on cross-channel upgrades.
- Target SDK 36 already matches the published 2026 requirement. Keep testing actual API 26 behavior if maintaining that minimum. [Target API policy](https://support.google.com/googleplay/android-developer/answer/11926878).
- Verify 16 KB ELF and APK alignment and test on an actual 16 KB runtime. The current documentation states the update enforcement date is February 1, 2027; the release-time Play Console remains authoritative for the submitted artifact. [Android page-size guidance](https://developer.android.com/guide/practices/page-sizes).
- Complete Data safety, privacy, content rating, audience/ads declarations, app-access instructions and foreground-service declarations/evidence. Use licensed/original store-listing screenshots and artwork.
- Review external audiobook purchase links for the intended markets. Consumption-only apps are allowed, but outbound payment rules and exceptions differ by region/program; a generic “Buy on website” implementation is not automatically compliant. [Payments guidance](https://support.google.com/googleplay/android-developer/answer/10281818).
- If using a personal developer account created after November 13, 2023, the documented production-access gate is at least 12 opted-in testers continuously for 14 days, followed by an application for production access. [Testing requirements](https://support.google.com/googleplay/android-developer/answer/14151465).

## Verification performed

[Machine-readable evidence](2026-10-20-production-readiness-evidence.json) records artifact hashes and measurements. Temporary logs/screenshots are under `/tmp/mybooks-production-audit/`; they are local scratch evidence, not a permanent release archive.

- Debug build: passed. JVM suite was explicitly rerun: **613 passed**, zero failures. Python release-script tests: **15 passed**.
- Debug lint: **0 errors, 59 warnings**. Many are dependency-update/KTX suggestions; the foreground-service API-level warning needs triage, not an assumption that it proves an old-Android crash.
- Isolated device package: `app.mybooks.productionqa`, on `emulator-5554`, API 36 arm64. Verified QA APK application ID and debug certificate before install; the real `app.mybooks` uses a different release certificate and was not replaced or cleared.
- Initial instrumentation: **40 passed, 1 failed, 6 skipped** across 47 cases. The failure was `ListeningJourneyTest.libraryWithBooksOffersSearchAndTucksImportAwayInOptions`, timing out waiting for the import menu to disappear after Back. A clean-QA rerun of all four journey tests passed, and a manual open-menu → Back check on the 5,000-book library also passed. Track this as an intermittent suite/isolation failure, not a proven persistent UI bug.
- Five startup-playback cases skip unless the package equals `app.mybooks.startupqa`; they did not execute in this audit. The sixth initial skip required an empty library; it passed in the isolated journey rerun. Overall **42 distinct cases passed at least once**, with the intermittent failure retained above. Covered real fixture playback/progress, chapter resume, deletion/history preservation, download UI, source provenance, Room migrations/cache persistence and offline streaming fixtures. This does not prove live Audible or ABB service behavior.
- Native binary check: **24 shared libraries checked, zero ELF LOAD segment alignment failures below 16 KB**; APK `zipalign -c -P 16 4` passed. The emulator uses 4 KB pages, so runtime 16 KB compatibility and final AAB packaging remain unverified.
- Visual checks: fresh empty Library, populated 5,000-book Library, and Profile at 200% font scale. Those inspected screens were readable; Profile wrapped its labels. Original font scale was restored. TalkBack, all dialogs, tablets, landscape and dark-mode accessibility were not exhaustively assessed.

Exploratory scale results (debug build, three force-stop/cold activity launches per size):

| Synthetic saved books | Median `am start -W` TotalTime | Observed total PSS |
| --- | --- | --- |
| 0 | 3,061 ms | 140.4 MiB |
| 1,000 | 3,281 ms | 144.8 MiB |
| 5,000 | 3,228 ms | 151.3 MiB |

These are activity-start times, not time-to-fully-drawn content. Synthetic records have no chapter arrays or remote artwork; there was no concurrent playback/conversion. One extra activity-start command occurred during this exploratory run; recorded samples all report cold starts, but these numbers should not be promoted to release benchmarks. The separately observed first fresh-install launch was 1,496 ms, illustrating run-to-run/setup sensitivity. No runaway memory increase was observed in this limited fixture, and no defensible battery/scroll-performance conclusion follows. The full-library invalidation during playback remains a profiling target.

The generated QA APK was approximately 104 MiB (both ABIs, debug). This is not the per-device Play download size. Measure optimized release splits before deciding whether dependencies or assets need trimming. No baseline-profile/macrobenchmark configuration was found in the tracked repository.

Not tested here: Play Console submission/pre-launch report, release AAB, physical-device audio routing/battery/thermal/overnight soak, API 26, runtime 16 KB pages, new account authorization, live commercial-provider downloads, backup restore (not implemented), or a real upgrade of the user's installation. No paid content was downloaded for this audit.

## Release acceptance gates

1. Policy/distribution decision accepted; lawful source permissions established; inspect the final APK/AAB for excluded code/assets.
2. Backup→new install→restore preserves progress, follows and settings; re-grant folders and reconnect services; test corrupted and older backup versions.
3. Playback/download soak on physical low/mid-range devices: screen off, Bluetooth/headset disconnect, calls/audio focus, battery saver/Doze, process death, reboot, full storage, interrupted publication, expired URLs and revoked folder permissions. Verify actual audio and saved position.
4. Performance benchmarks with 0/100/1,000/5,000 books and multi-hundred-track books; measure cold/warm startup, scroll frames, CPU/battery while screen-off playing, memory and download/conversion peak disk usage. Establish budgets on physical devices; debug emulator numbers are diagnostic only.
5. TalkBack and 200% font size; accessible controls, contrast, focus order, no clipped dialogs; fresh install and restored populated library. [Core app quality](https://developer.android.com/docs/quality-guidelines/core-app-quality).
6. Release AAB in internal/closed testing and Play pre-launch report; resolve crash/ANR/accessibility findings; staged rollout and support/rollback plan. Android vitals can provide operational evidence without introducing a mandatory app account.

Sequence: first settle the Play/provider boundary, then backup/data-integrity and policy/support surfaces, then device/performance/accessibility hardening, then closed beta. Cloud sync, social features and more recommendation providers can wait.
