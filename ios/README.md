# Kvekk for iPhone

The iOS 26+ app uses SwiftUI, SwiftData, AVAudioEngine and a Kotlin Multiplatform `SharedCore` framework. See the [current parity and verification limits](../docs/development/ios-parity-backlog.md#current-ios-status) and the [iPhone plan](../docs/future-plans/ios-app.md). Keep additional iOS documentation under `docs/`.

## Build and test

The build helper prepares the pinned minimal FFmpeg static SDK for native protected-audio preparation before Xcode. The first build compiles two arm64 slices and can take several minutes; generated source, libraries and manifests stay under ignored `ios/ThirdParty/`. Subsequent builds verify the pinned commit/options, Xcode/SDK identity and complete framework file hashes before reusing it. A failed preparation blocks Xcode; no global packages are installed. See [protected-audio licensing and rebuild instructions](ThirdPartyNotices/ProtectedAudio.md).

It also builds the pinned libtorrent/OpenSSL static SDK for direct peer downloads. This first build costs several minutes and requires CMake/Ninja; the helper can use an existing Android SDK CMake installation. Sources and intermediate archives stay in `/tmp/myaudiobooks-ios-torrent-build`, and the generated framework is ignored under `ios/NativeTorrent/Frameworks/`. Cache reuse checks native inputs, tools, SDK identity and framework hashes. See [native torrent licenses](ThirdPartyNotices/NativeTorrent.md).

Requires macOS, Xcode with iOS 26+ SDK/runtime, XcodeGen, JDK 17 and the repository's Android SDK configuration for Android regression checks. Kotlin/Native downloads its compiler/platform dependencies on first build. `xcodegen generate --spec ios/project.yml` generates the ignored Xcode project. The app's prebuild phase builds the matching static KMP framework; source truth is `project.yml`.

Choose a simulator explicitly from Argent's `list-devices` result; replace `<UDID>` below. These commands do not uninstall or reset any app:

```sh
python3 scripts/build_ios.py build --destination 'platform=iOS Simulator,id=<UDID>'
python3 scripts/build_ios.py test --destination 'platform=iOS Simulator,id=<UDID>' --result-bundle /tmp/myaudiobooks-ios-tests.xcresult
python3 scripts/build_ios.py device-build
# Optional optimized simulator artifact on a dedicated disposable simulator:
python3 scripts/build_ios.py build --configuration Release --destination 'platform=iOS Simulator,id=<DEDICATED-UDID>'
```

`--configuration Debug|Release` overrides the action default. Simulator `build` and `test` default to Debug; unsigned `device-build` defaults to Release for optimized device artifacts. An explicit Release simulator build is intended for a dedicated simulator: DEBUG-only QA storage and presentation flags are compiled out, so `-qa-library`, `-seed-fixture` and other DEBUG fixture flags do not isolate or seed a Release app. Never rely on those flags to protect personal data in Release.

The test command installs/updates the host through Xcode on the selected simulator and runs unit/UI tests sequentially. UI tests use DEBUG-only `-qa-library <UUID>` to select separate persistent QA storage, then `-seed-fixture` imports a deterministic 90-second WAV through the normal import pipeline. They never clear the default library or uninstall the app. Test fixture data remains on the selected simulator. Do not use a personal simulator/device without first understanding these tests.

Simulator app: `ios/DerivedData/Build/Products/Debug-iphonesimulator/MyAudiobooks.app`. Unsigned device app: `ios/DerivedData/Build/Products/Release-iphoneos/MyAudiobooks.app`. Explicit configuration overrides change the corresponding product directory prefix. Simulator builds use local ad-hoc signing and a simulator-only Keychain entitlement so native credential-storage tests exercise the real Keychain. Generic device builds disable code signing. The unsigned device artifact cannot be installed or launched on a physical phone; select an Apple development team and appropriate provisioning in Xcode for a real iOS 26+ iPhone. No signing identity is committed. No automatic physical installation or deployment is configured.

KMP/Android regression checks:

```sh
./gradlew :shared-core:jvmTest :shared-core:iosSimulatorArm64Test :app:compileDirectDebugKotlin :app:testDirectDebugUnitTest
./gradlew :shared-core:linkDebugFrameworkIosArm64 :shared-core:linkDebugFrameworkIosSimulatorArm64
```

## Library and listening

Use **Library → Library Options → Import or rescan folder** to review a folder in Files. **Profile → Import Audio Files** adds individual files. Kvekk copies audio into its own storage and leaves originals in place. Rescans skip unchanged books and ask before relinking changed chapters. Losing folder access leaves saved records intact. Downloaded audio also lives in the app’s storage. The chosen import folder is not a shared download directory.

Library includes Continue, custom lists, series, saved recordings and previously read books. **Profile → Storage and Display → Library suggestions** enables optional local picks, reading order and keyword lists. Review and rename a draft before saving. Turning suggestions off keeps those lists. Mood matching and summaries require a ready Apple Intelligence model with a supported language.

Now Playing uses embedded chapters when available and falls back to file chapters. It supports speed, pitch, EQ, balance, bookmarks, history returns, adaptive rewind and sleep by duration or chapter. **Companion book** in the player menu can open an EPUB from Files. Searching Library Genesis sends book information only after confirmation. Use material you have permission to download. **Profile** shows measured listening, session history and calendar views. An old entry without an hour cannot supply an exact time of day. **Profile → Customize frog** previews avatar options and shows which listening and library milestones unlock them. **Play the frog game** is next to the pond.

**Remember Sound per Output** saves five-band EQ, pitch and balance separately on this device for each recognized output. Loudness uses one level across supported local outputs, including wired and Bluetooth headphones. AirPlay and unknown routes bypass Loudness without clearing that level.

Shortcuts can **Continue Listening** or **Play a Downloaded Book** by title or author after authentication. These actions use local audio. They ask for a more specific title when several books match.

## Find books and manage sources

Browse **Discover** or use the **Search** tab. Search includes saved aliases and connected Audiobookshelf records. An exact series match offers browsing, following and series order. In details, **Interested** saves a preference. **Finish and rate…** also records completion and offers Undo. Book details compare enabled sources while keeping each recording’s own price, narrator, format and access. Choose a catalog in the source menu, then submit the query or tap **Search Sources**. Switching ordinary catalogs repeats the last submitted query only while its text is unchanged. Drafts, browse topics and peer searches require another submission. **Profile → Manage Sources** and **Search → Source → Manage Sources** open the same settings. With no sources enabled, Search shows **Manage Sources** directly.

Reorder within audiobook and metadata sections, reset the order or add a reviewed source package. Reordering preserves disabled sources. Turning a source off keeps the account, saved records and audio.

| Source | What to expect |
|---|---|
| LibriVox and Internet Archive | Public recordings can offer ordered original audio files. Metadata sources such as Open Library can help identify a book. |
| Goodreads | Choose **Goodreads → Import public shelves** in Manage Sources. Enter a public profile URL or user ID, preview the shelf and select metadata to import. Existing audio and progress stay in place. |
| Audible | Choose a storefront in **Profile → Accounts → Audible**. Sign-in, library and acquisition use that storefront. Supported licenses can supply MP3, AAXC or an eligible alternate AAX download. Widevine and unsupported licenses cannot play in Kvekk. |
| Kobo, Libro.fm and Downpour | Open each source’s **Manage** page. Check the account or official library for the selected edition. Supported owned files use Downloads. When Downpour cannot confirm an eligible full download, use its official page and import compatible files. Purchases open with the provider. |
| Libby | **Manage Libby libraries** chooses catalogs. **Libby accounts and loans** manages paired accounts, cards and loans. Check the library and card before borrowing or placing a hold. New transfers default to Native and original parts. Web preparation and a single chaptered M4B are independent choices that stay with each transfer on retry. |
| Audiobookshelf | Connect to an HTTPS server to browse, stream or download compatible audio. Review progress conflicts and optional uploads in its account screen. |
| Soulseek | Accept the source terms and use an explicit peer search. All Sources and automatic comparisons skip it. The service sends the password without encryption, so use a unique password. Select only files you have permission to download. |

Hoopla is hidden on iOS until Kvekk has an authorized playback path. Existing library records are preserved.

## Transfers and storage

**Profile → Downloads** controls the network policy for file, Audible, TorBox and torrent downloads. Unmetered only waits for a known, unconstrained, non-expensive connection. The separate simultaneous-download limit applies to direct torrents. A completed search or cloud transfer still needs local transfer, validation and attachment before playback.

- **Kobo** uses one download queue. Open **Manage Sources → Kobo → Manage Kobo** and choose **Save a Copy to Files** beside an eligible downloaded book, or use the action on its recording. It requires the matching connected account, an owned edition and the complete unprotected local recording. Files receives a new folder of numbered audio tracks. Credentials, download records and custom artwork stay private. Saving a copy leaves the original in place. Use Import Audio Files separately to add an exported recording.
- **TorBox** is under **Profile → Accounts → TorBox**. Connect with an API key, then choose **TorBox transfers → Add Transfer**. Select audio from the prepared transfer. The key stays in Keychain. Disconnecting leaves remote files in place.
- **Direct torrents** start in **Profile → Downloads → Torrent downloads → Add Torrent** or from a saved book. Request metadata, then select files before downloading. Resume rechecks saved pieces. Storage checks reserve space for staging and attachment. iOS decides whether work can continue in the background. Denial or expiration can pause a transfer.
- **AudiobookBay** requires one-time source terms and explicit enablement. Choose it in Search and open a recording to review torrent files. The first source torrent offers **Download on This Phone** or **Connect TorBox**. Existing transfers retain their choice. For optional sign-in, use **Manage Sources → AudiobookBay → Source account** and **Verify sign-in**. To reinstall a removed package, choose **Add sources → Official · Included Source Catalog** and review the installation. Installing a package does not grant consent.
- **Ogg audio** can be selected as `.opus`, `.ogg` or `.oga`. Kvekk uses native decoding when possible. If native decoding fails and the file contains Ogg Vorbis, it can prepare and validate a local M4B copy. That conversion needs extra storage. An extension alone does not establish compatibility.

In packaged SideStore builds, **Profile → Storage and Display → Show app updates** opts into version checks when opening Profile. **Check for updates** works independently. Both need a published version list. Kvekk leaves installation to you in SideStore.

## Backup and recovery

**Profile → Backup and Restore** saves or restores a point-in-time Android-compatible JSON document with supported settings, lists, bookmarks and playback positions. Audio, account credentials, Files permissions and detailed playback history stay outside this document. Relink audio after restoring. Optional weekly backup updates one selected document and asks before replacing an existing file. iOS may delay background work, and a file provider may need to reconnect. A successful local write does not confirm cloud upload or create version history.

If the SwiftData library cannot open, the recovery screen can save a private database copy with its existing sidecars to a destination you select. It may contain personal reading history. Keep it private. It cannot be imported as portable JSON and does not replace the library.

## Verification limits

The [parity ledger](../docs/development/ios-parity-backlog.md#current-ios-status) records the tested snapshots. Simulator checks cannot establish live provider authorization, loan or server changes, protected playback on a real account, physical audio output, hardware routes, locked-phone behavior or background scheduling. CarPlay also requires Apple’s audio entitlement and matching provisioning. Audible playback during download remains outside this implementation.

For the isolated AudiobookBay and unified-book UI journeys, start the original-tone fixture from the repository root.

```sh
python3 scripts/ios_torrent_fixture.py --root /tmp/myaudiobooks-ios-torrent-fixture --tracker-port 46191 --duration-seconds 12 --block-delay-ms 10
```

Leave tracker port 46190 closed to exercise fallback. Set `MYAUDIOBOOKS_LOCAL_TORRENT_FIXTURE=1` in the UI **test runner** only while this fixture is available. Otherwise those journeys skip. Each launches a Debug app with a fresh `-qa-library <UUID>`, `-source-fixtures`, `-torrent-fixture` and `-extended-tone-fixture`. The fixture generates two original WAV tones and records metadata and payload counters. No public torrent or recording is needed.
