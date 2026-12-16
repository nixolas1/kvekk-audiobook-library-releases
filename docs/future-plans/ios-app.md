# Native iPhone app plan

See the [current iOS status](../development/ios-parity-backlog.md#current-ios-status) for implemented features, outstanding checks and native differences. This plan describes the approved architecture and scope.

<a id="current-foundation-gate"></a>

## Original foundation checks

Source at Android baseline `e585285` plus the uncommitted changes at that time included an initial SwiftUI vertical slice covering Files import into managed audio, a versioned SwiftData library, local title/author search through SharedCore, book/file details, native player controls and paused restoration of the last unfinished book. Startup failures show an error without deleting or replacing the database. Import copying/probing runs on a separate worker actor; deleting managed audio retains library metadata and progress, and removing a library record keeps audio files. The initial slice passed local simulator checks. See the [dated foundation verification](https://github.com/nixolas1/kvekk-audiobook-library-releases/blob/6d339154a93e158e5faaedae97b492cbe2bbebb6/ios/verification-2026-10-23.md) for tested source identity, commands, artifacts, actual results and limitations. This does not establish broad parity or physical-device behavior.

The initial `shared-core` module extracts catalog models, normalization, ranking and work identity for Android and the iOS `SharedCore` framework. The extracted rules and Android/iOS consumers passed the bounded checks recorded in the dated verification. Native data, playback and UI tests passed on that identified working tree. Later edits need their own proportionate checks; these results do not complete the remaining parity groups.

At this checkpoint, backup, remote catalogs, account downloads and recommendations were outside the initial slice. Sound checks covered basic controls. See [current sound and format support](../development/ios-parity-backlog.md#sound-and-file-formats) for later work. A simulator build does not verify personal iPhone signing, installation, background sound, interruptions or Bluetooth behavior.

## Scope and product direction

Build a native SwiftUI app for iPhone, with iOS 26 as the minimum target, for personal use through local Xcode builds and deployment to the owner's iPhone. Keep Android as the primary development platform. Preserve the browse → compare → download → play journey and broad Android feature intent, adapting interactions and system integration to iOS. Do not copy Android screen structure where native navigation, sheets or accessibility work better.

No App Store, TestFlight, alternative marketplace, hosted iOS CI or remote signing pipeline is part of this scope. Use local checks and local build/deploy tooling; signing identities and device details stay outside Git. Personal deployment does not establish third-party service permission. Local deployment still needs an available Xcode toolchain, suitable provisioning/signing and a trusted device; do not claim a phone installation from a simulator build.

Use portable backup/restore for intentional data movement. There is no cross-device sync, account backend, automatic progress reconciliation or cloud conflict resolution in this plan. Backup compatibility must be versioned and tested in both directions before claiming portability; never include account secrets or access grants as portable data.

## Architecture decision

Use SwiftUI for views, Swift platform adapters for playback, storage, networking, credentials and background work, and a narrow Kotlin Multiplatform module for deterministic business rules. Initial candidates are recording matching, normalization, catalog validation and grouping. Keep Media3, Android services, Compose, Android file grants and provider credentials outside shared code. Model source-specific narrator, price, encoding and size on the recording that supplied them.

Use the established Kotlin/Native framework route through Objective-C interoperability with a small Swift-facing facade. For local development, direct Xcode integration can build/embed/sign that framework; a versioned XCFramework via SwiftPM is an option if binary separation becomes useful. Do not add remote artifact publishing solely for this personal app. Account for Gradle/JDK plus Xcode toolchains, Kotlin/Native cold builds, cache storage and release linking costs. Measure clean and warm builds before widening shared scope. [Integration methods](https://kotlinlang.org/docs/multiplatform/multiplatform-ios-integration-overview.html) · [Compilation costs](https://kotlinlang.org/docs/native-improving-compilation-time.html).

Keep shared APIs simple and explicit about failures and cancellation. Objective-C bridging has type/name constraints; `@Throws` controls propagated Kotlin errors and unhandled boundary exceptions can terminate the app. Suspend-to-Swift async import has documented experimental limitations. Swift export now offers better async/Flow ergonomics, but remains Alpha with expected breaking changes; it is not the initial dependency. [Objective-C/Swift interop](https://kotlinlang.org/docs/native-objc-interop.html) · [Swift export](https://kotlinlang.org/docs/native-swift-export.html).

Share versioned JSON contracts and behavioral fixtures as well as code. Pure Swift plus those fixtures remains the fallback if a rule's KMP bridge costs more than maintaining two implementations. Compose Multiplatform is stable on iOS and can embed within SwiftUI, but shared UI is outside this native SwiftUI direction. [KMP FAQ](https://kotlinlang.org/docs/multiplatform-mobile-faq.html) · [SwiftUI interoperability](https://kotlinlang.org/docs/multiplatform/compose-swiftui-integration.html).

## Parity and platform fallbacks

Broad parity is the objective, not a promise that every Android mechanism ports directly. The backlog must track library/search/discovery, recording comparison, sources/accounts, downloads, playback/chapters, sleep/audio controls, history/bookmarks, backup, themes, support and privacy separately.

Use AVFoundation and system media controls for native playback; verify lock-screen controls, interruptions, route changes and background audio on the actual phone. Use iOS document access and durable references instead of Android folder grants. Use background URL transfers where supported, and disclose preparation/resume limitations instead of promising uninterrupted background conversion. Treat native torrents, protected-provider licensing/conversion, streaming packages, per-output EQ, pitch/balance and sensor snooze as explicit feasibility items. A supported external provider page or a clearly unavailable action is an acceptable documented fallback; a preview must never masquerade as full audio. Do not silently drop a feature or mark an external fallback as native implementation.

## Local delivery stages

1. Foundation: establish the iPhone target, native shell, local build checks and narrow shared rules boundary. Record actual commands/toolchain requirements when they exist.
2. Local listener journey: import, persistent library, real playback, progress, chapters, background/lock-screen controls and safe removal; inspect fresh and populated states.
3. Browse and acquisition: discovery, matching, declarative catalogs, provider adapters and truthful download stages. Validate each provider independently.
4. Remaining parity: complete or explicitly document platform fallbacks in the backlog; exercise backup compatibility, upgrade preservation and accessibility.
5. Personal phone handoff: verify bundle/signing/device identity, preserve existing data, install an upgrade and record the tested commit/artifact and observed behavior. Build, simulator and phone evidence are separate.

## Local tooling and verification

The working tree includes `ios/project.yml` and `scripts/build_ios.py`. The helper requires Xcode, XcodeGen, the configured JDK/Gradle and an explicit simulator destination for `build`/`test`; its Xcode build phase produces the SharedCore framework. The following command shapes are supported; actual tested invocations and results live in the dated verification:

```sh
python3 scripts/build_ios.py build --destination 'platform=iOS Simulator,id=<verified-UDID>'
python3 scripts/build_ios.py test --destination 'platform=iOS Simulator,id=<verified-UDID>' --result-bundle /absolute/task-path/ios-tests.xcresult
python3 scripts/build_ios.py device-build
```

`device-build` creates an unsigned generic iPhone artifact; it neither provisions nor installs it. Signed phone deployment remains a separate, local Xcode action using the owner's signing identity and verified device. Never claim it occurred from this command. The helper does not uninstall or clear app data. DEBUG UI fixtures use `-qa-library <UUID>` to select an isolated persistent database/audio directory; reuse that identifier for relaunch preservation checks and use a new identifier for a fresh-state check, without deleting the listener's library.

Use focused common/JVM tests and Android consumer checks for extracted rules, iOS XCTest for the bridge/data/player boundary, then rendered/interaction checks for fresh and populated states. The initial critique corrected a missing rewind symbol and empty player accessory, with final rendered and rewind-interaction rechecks; the dated verification records the inspected states. Record actual failures and corrections as well as passes. One designated worker owns sequential builds/devices; follow the [agent workflow](../development/agent-workflow.md#android-first-and-ios-parity).

## Distribution research boundary

If public distribution is requested later, reassess current Apple rules before designing commerce or source distribution. Reader apps can access previously purchased books/audio, but external purchase/account links depend on storefront and entitlement rules; the reader account entitlement is not permission for arbitrary provider checkout links. Declarative catalogs are not an automatic exemption from downloaded-functionality or plug-in rules. Third-party service access and downloading need source authorization; owning a purchased title alone does not establish that authorization. These are review risks, not predictions of guaranteed rejection or legal conclusions. [App Review Guidelines §§2.5.2, 3.1.3, 3.2.2, 4.7, 5.2](https://developer.apple.com/app-store/review/guidelines/) · [Reader app requirements](https://developer.apple.com/support/reader-apps/).

TestFlight builds expire after 90 days and external testing involves review; it is not permanent personal distribution. Alternative distribution requires regional eligibility and notarization; Apple's current supported regions list does not include Norway. Neither route removes content-rights obligations. [TestFlight](https://developer.apple.com/help/app-store-connect/test-a-beta-version/testflight-overview/) · [Alternative distribution](https://support.apple.com/en-gb/118110).
