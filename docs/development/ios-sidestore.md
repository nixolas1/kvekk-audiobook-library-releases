# Kvekk for SideStore

The [iPhone guide](../../website/src/pages/ios.astro) explains how to use an IPA in Files. Start with the official [SideStore prerequisites](https://docs.sidestore.io/docs/installation/prerequisites) and [installation instructions](https://docs.sidestore.io/docs/installation/install). This workflow never signs an app, accesses an Apple Account, uploads files or installs anything.

## Package an existing build

Have the designated build owner use the project's unsigned Release device build. From the repository root, point APP at the original product inside that build’s DerivedData.

~~~sh
APP=ios/DerivedData/Build/Products/Release-iphoneos/MyAudiobooks.app
OUT="$(mktemp -d)"
python3 scripts/package_ios_sidestore.py package --app "$APP" --output "$OUT"
(cd "$OUT" && shasum -a 256 -c SHA256SUMS)
~~~

The script checks the app against [the XcodeGen spec](../../ios/project.yml), including the original bundle ID, iOS minimum, version and build, and inspects the arm64 executable’s platform and signing state. The ZIP uses sorted paths, fixed timestamps and normalized file modes. Its only extra app resource is the SideStore channel marker. The input bundle stays untouched. Identical input bytes and toolchain give a repeatable archive. Transfer the resulting IPA to Files. Keep the digest and local metadata in SHA256SUMS and ios-app.json.

SideStore re-signs the app and may change its installed ID. The source must retain the **original** bundle ID. Reuse the same Apple Account and app ID for updates and back up the library first. If background scheduling is unavailable, keep Kvekk open for transfers and backups. [CarPlay needs Apple approval and matching provisioning](https://developer.apple.com/documentation/carplay/preparing-your-ios-app-for-carplay-development). An archive check cannot establish physical installation, refresh or playback.

## Optional hosted channel

Keep `website/public/ios/source.json` absent until a separately authorized iOS release has been published and verified. The page then shows local installation guidance only. For future distribution, review licensing and corresponding-source requirements first. The [Android Latest release](public-distribution.md#updates-and-other-channels) must stay unchanged.

1. Use a stable public release tagged `ios-v<marketing-version>` in the public repository named in [deploy defaults](../../scripts/deploy-defaults.json). Keep it out of GitHub Latest. Each update needs a higher numeric three-part marketing version. Include the exact packaged IPA and public plain-text iOS notes of up to 4,096 UTF-8 bytes.
2. Run `python3 scripts/package_ios_sidestore.py verify-hosted --app "$APP" --output "$(mktemp -d)"` against the same unchanged product. It regenerates the IPA and anonymously checks the release, published date, notes, pinned URL, size and SHA-256 against the downloaded bytes. It reports the path to a candidate source only on success.
3. Review that source. Copy only the verified source.json into `website/public/ios/` for an authorized website change. Build and stage using the [website workflow](../../website/README.md#local-development-and-preparation). The hosted page and opt-in native check use the same fixed endpoint, `https://kvekk.no/ios/source.json`. Verify the served bytes, icon and IPA before announcing availability. Removing the source returns the page to pending.
4. Follow [SideStore’s source rules](https://docs.sidestore.io/docs/advanced/app-sources), its [URL schemes](https://docs.sidestore.io/docs/advanced/url-schema) and [AltSource metadata](https://faq.altstore.io/developers/make-a-source). Privacy descriptions come from the built Info.plist. The unsigned target has no extra entitlements. Omit marketplaceID and buildVersion for this channel. The build number stays in the filename and local record.

## Focused checks

Use `python3 -m unittest discover -s scripts -p 'test_package_ios_sidestore.py'` and `(cd website && bun test src/lib/ios-release.test.ts)`. The native targets are `MyAudiobooksTests/SideStoreUpdateTests` and `MyAudiobooksUITests/SideStoreUpdateJourneyTests`. Only DEBUG with an isolated `-qa-library <UUID>` accepts `-qa-sidestore-update newer`, `current` or `unavailable`. These cases use synthetic data and disable external navigation. Regular app builds without the IPA marker hide the controls.
