# Native iPhone app in progress

Native SwiftUI/SwiftData/AVAudioEngine app for iOS 26+, with a narrow Kotlin Multiplatform `SharedCore` framework. The personal-use app is being developed toward Android parity; the current checkpoint does not complete that goal. See [parity backlog](../docs/development/ios-parity-backlog.md) and [iOS plan](../docs/future-plans/ios-app.md).

The latest [24 October bounded parity batch](verification-2026-10-24-parity.md) adds unified automatic source lookup from saved/catalog/discovery/account books, native public Audible, library filters/series/covers, copied folder import/rescan, discovery/offline Series picks, provider ratings, completion/actions and a common transfer queue with shared network policy and measured current-step ETA. It preserves the existing 312-book Review library. Remaining broad parity and hardware/provider limits stay explicit.

The [follow-up repair](verification-2026-10-24-followup.md) verifies named bookmarks, clock-safe history, independent time labels, seven library sorts, portable settings, About & Help/offline notices, richer discovery/native genre browsing and private manual HTTPS audio URLs. The [finite-stream follow-up](verification-2026-10-24-streams.md) adds bounded manual AAC/fMP4 HLS and DASH offline acquisition; unsupported playlist/container forms remain explicit.

The preceding checkpoint adds public chapter downloads, marketplace package management, sleep/player controls, native Audible account/library sync, protected-audio preparation, Goodreads public-shelf imports, TorBox and direct native torrent queues. Native Audible sign-in, 312-book owned-library sync and one real Lobsters download/playback journey are verified on the persistent simulator. A separate original controlled peer verifies native torrent selection, paused resume, exact file hash and playback. Other torrents/providers, physical iPhone behavior and full parity remain open; see [dated checkpoint evidence](verification-2026-10-23-parity.md).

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
./gradlew :shared-core:jvmTest :shared-core:iosSimulatorArm64Test :app:compileDebugKotlin :app:testDebugUnitTest
./gradlew :shared-core:linkDebugFrameworkIosArm64 :shared-core:linkDebugFrameworkIosSimulatorArm64
```

[Foundation verification](verification-2026-10-23.md) and [source, backup and playback checkpoint](verification-2026-10-23-parity.md) record tested sources, artifacts, simulator evidence and remaining gates.

## Implemented boundary

Local Files import copies audio into app-managed storage and preserves originals. **Library + → Import or rescan folder** (also in Settings) previews bounded scans, remembers selected folder access and skips unchanged imports. Changed chapter sets require explicit relink; lost access never deletes saved books. SwiftData V2 stores recording metadata, progress, follows, bookmarks and listening history, with a tested V1 migration. Portable Android v1 JSON backups transfer metadata, supported settings and listening records; audio must be relinked explicitly. Restored JSON never grants deletion access to external files.

Bundled declarative JSON providers offer real catalog search, recording comparison and file resolution: LibriVox/Internet Archive supplies ordered original MP3 files, Open Library supplies metadata, and Audiobook Guild/Deichman Libby offer explicit external store/borrow actions. Queries can select a source; errors are visible and stale searches cancel. Every book-detail origin automatically compares enabled providers. Provider facts and numeric ratings remain per recording; exact external recording actions stay separate from acquisition. Sources settings control enabled providers. Shared catalog normalization, ranking, series parsing and work identity reuse Android rules through KMP.

The native player supports compatible local audio, actual embedded chapters and file fallback chapters, whole-book seeking/skipping, speed, pitch, five EQ bands with headroom, left/right balance, output-specific EQ preferences, bookmarks/notes and returnable listening history. A paused cold restore does not start playback. Explicit resume can rewind according to elapsed pause. Sleep deadline/fade, temporary sleep pace and bounded motion/automatic/nighttime rules are implemented; real sensor, locked-phone and physical output behavior remain unverified.

Durable public downloads, marketplace installation/updates and protected preparation have bounded verification recorded in the checkpoint evidence. Declarative HTML sources, native public Audible and offline Series picks now have bounded verification in the latest batch. Broader provider/discovery coverage and remaining Android parity stay open. File resolution does not imply a completed download. Codec support depends on native decoding. The accessory uses an availability fallback on iOS 26.0; rendered checks use iOS 26.5.

Simulator progress is not proof of physical audible output, background/locked-phone reliability, Bluetooth routing or provider authorization. Audible playback while downloading remains a separate proposal, not a shipped capability.

## Public shelves and TorBox

Goodreads: Settings→Sources→Goodreads→Import public shelves. Enter a public profile URL or user ID, choose a shelf, load its preview, select books and import. Existing works/audio/progress are kept; this imports metadata rather than audio. Incomplete results remain labeled.

TorBox: Settings→TorBox→Connect with your API key→TorBox transfers→Add download. Enter a book title and magnet, check the saved cloud transfer, select audio files and download. View downloads shows local transfer/validation; cloud completion alone is not playable local audio. Existing Book details can add a TorBox transfer without changing provider identity. The API key stays in Keychain; remote files are not deleted. Real TorBox cloud behavior remains unverified without credentials. Direct native peer downloads use the separate Torrent downloads flow below.

## Direct torrent downloads

Settings→Torrent downloads→Add torrent accepts a title and magnet. Loading the file list requests metadata first; audio starts only after explicit selection. Existing Book details→Download with torrent retains that book's identity. Selected pieces are checked before native audio decoding and attachment. Pause/relaunch preserves resume data; Resume rechecks saved pieces. iOS background continuation is requested explicitly and its actual admission status is shown. Denied transfers pause on background; admitted work can expire and checkpoint safely. Cancellation keeps existing library audio. Completed payload/resume staging is removed after durable attachment, with a retry on next launch if cleanup fails.

The Torrent network picker applies only to direct peer transfers. Unmetered only waits for a known connected, non-expensive path and respects Low Data Mode; improving conditions require explicit Resume. The choice transfers through supported backup settings. Storage is checked before selecting/resuming payload and before the library copy; unknown or insufficient capacity blocks the operation and preserves selection/paused data. A same-volume check conservatively reserves two selected-file copies plus 128 MiB.

Native `.opus` files are supported with full decode validation and compressed originals retained. Generic `.ogg`/`.oga` remain excluded: the original iOS 26.5 probe decoded Opus but rejected Vorbis. No decoder fallback or transcoding is implemented. The controlled Opus peer journey passed real storage checks and native playback; broader codec/container and physical-device compatibility remain unverified.

The original local QA fixture is started with `python3 scripts/ios_torrent_fixture.py --root /tmp/myaudiobooks-ios-torrent-fixture`. It writes a magnet, original WAV hashes and separate metadata/payload counters. Only a DEBUG app launched with both an isolated `-qa-library <UUID>` and `-torrent-fixture` enables this loopback fixture; normal production networking retains its restrictions. No external torrent or recording is used by this fixture.

AudioBookBay is included as a native source. In **Settings → Sources → AudiobookBay**, enable it if your saved source choices leave it off. In **Search**, select **AudiobookBay**, search a title, open a recording and choose **Choose torrent files**. The app resolves that recording, loads torrent metadata, and waits for your explicit audio-file selection before downloading. Saved missing-audio ABB records also offer **Download from AudiobookBay**. If removed, reinstall through **Source marketplace → Included source catalog → AudiobookBay → Preview installation**.

Optional sign-in is under **Settings → Accounts → AudiobookBay** or the source’s **Source account** link. The website opens in an ephemeral browser; complete it yourself and tap **Verify sign-in**. Only an independent, positive protected-page check permits source-scoped cookies to be saved in Keychain. Public search works anonymously. Real account sign-in has not been exercised; the live public search/detail/torrent-resolution and original controlled download/playback checks are recorded in the [dated evidence](verification-2026-10-23-parity.md#native-audiobookbay-source-integration).
