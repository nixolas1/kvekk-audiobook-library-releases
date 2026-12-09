# Install and update Kvekk

Public signed Android releases are available at [Kvekk releases](https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/latest). The public download repository is separate from the private application source and CI repository.

## Install with Obtainium

1. Install [Obtainium](https://github.com/ImranR98/Obtainium/releases/latest).
2. Add the app URL `https://github.com/nixolas1/kvekk-audiobook-library-releases`. Public downloads do not require a GitHub token. Use the repository URL so Obtainium can find later releases.
3. Select the APK matching your device and approve installation when Android asks.

Releases provide two APK choices, both supporting Android 8.0 or later:

- `Kvekk-v<VERSION>-arm64-v8a.apk`: smaller download for arm64 phones, including the Pixel 10.
- `Kvekk-v<VERSION>.apk`: universal APK covering arm64 phones and x86_64 emulators.

From `2026.11.01.5`/code76, the Android application ID is `no.nixo.kvekk`. This is a separate installation from the former `app.mybooks`; existing books, accounts and settings are not automatically migrated. Leave the former installation intact when its data is needed. New releases contain only the two Kvekk-named APKs, with a matching package and primary APK URL in `update.json`. Historic tags and assets remain unchanged.

Choose the arm64 filename for the Pixel, or keep using the universal APK. If configuring a filename filter in an updater, `-arm64-v8a\.apk$` selects the phone build and `^Kvekk-v[0-9.]+\.apk$` selects the universal build. Both use the same package, version code and release certificate. Android may ask you to allow installation from Obtainium and approve updates.

## Update from Kvekk

Profile checks for newer releases by default and shows a compact notice with the version, expandable release notes and an **Update** action. Turn off **Show app updates** during onboarding or under **Profile → Appearance & storage** to hide this notice and stop its automatic checks. **Profile → About & Help → Check for updates** remains available for manual checks.

Tapping **Update** on Profile or About & Help downloads and verifies the APK inside Kvekk, showing its size and progress. When Android's approval is ready, Kvekk opens it automatically only while the screen that started the update is focused. Otherwise, **Continue installation** keeps approval available for later. Android may first ask you to allow Kvekk to install apps. Supported arm64 phones receive the smaller arm64 APK; other supported devices receive universal. Staging stays private to Kvekk rather than public Downloads. No silent installation occurs.

An older installed build still opens the official APK in the browser. Use that existing action, Obtainium, or the public release page once to install the first build containing the in-app downloader. Subsequent updates use the in-app flow when the release includes artifact metadata; legacy manifests without it retain browser downloads. The [public channel and manifest contract](public-distribution.md#updates-and-other-channels) describe publisher requirements.

Cancel abandons the update session. Network interruptions, verification failures and Android installation failures show a retry message. Updates with the same package and signer preserve the library; a newer versionCode is required.

Kvekk does not launch installer approval in the background. Configuration changes keep the
process-owned session and action;
process death intentionally abandons incomplete staging on next startup and shows a retry
message. This avoids silently replaying an installer intent from a previous process.

## Signing and existing installs

The published APK is a non-debuggable release with package ID `no.nixo.kvekk`. Every release must keep the same signing key and increase `versionCode`. Android version names use `yyyy.MM.dd` (for example `2026.10.28`); additional releases that day append `.1`, `.2`, and so on. Historical semantic-version tags remain valid and immutable. Updates within this new package preserve the library, saved sign-ins, preferences and files.

Inspect each device's installed signing identity before updating; some development installs use a debug key. A release APK cannot replace a debug-signed install of the same package. If a phone already has a debug build with data you need, arrange migration before removing it. Do not uninstall an account-bearing emulator to test release builds.

If losing the existing phone settings is acceptable, uninstall the debug build once, then install the signed release through Obtainium. Subsequent signed releases install over it normally. A signed v0.6.1 (versionCode 7) to v0.6.2 (versionCode 8) update was verified on the disposable Android emulator: Android accepted the update and retained the selected dark theme.

The subsequent signed v0.6.2 to v0.6.4 (versionCode 10) update was also accepted without uninstalling. Release verification tests cover both older numbered signers and the newest `V2 Signer:` certificate output, including rejecting unexpected certificates.

The release signing certificate's SHA-256 fingerprint is recorded in [release-signing.sha256](release-signing.sha256). The private key and its password file are stored on the development Mac in `~/.local/share/myaudiobooks/signing/` (directory mode 0700, files 0600), outside Git. Back up this directory privately: losing the signing key prevents compatible updates. Signing values are also configured as GitHub Actions secrets; the repository does not contain them.

## Publish the next update

An authorized Android deployment targets the public releases repository used by Obtainium and the app updater. The private source tag/CI build is an intermediate handoff, not a completed public deployment. Follow [the public handoff procedure](public-distribution.md#manual-public-handoff) using the verified signed bytes; do not publish private source or generated private release notes.

1. Fetch all branch and tag references with `git fetch --all --tags`, then fast-forward the intended branch when appropriate. Inspect Android `app/build.gradle.kts` on remote branch tips and stable `vX.Y.Z` tags; do not merge unrelated iOS branches just to synchronize version values. Read the installed `no.nixo.kvekk` versionCode on any reachable target without changing its data. A versionName alone does not establish Android upgrade order.
2. Increase both `versionCode` and `versionName` in `app/build.gradle.kts`; allocate a code strictly above every known published/branch/target code. `scripts/build_release.py` rejects codes that do not exceed other fetched stable Android release tags before it builds. This guard only knows local refs, so fetching first is required; unavailable devices and unfetched branches remain explicit limits. A repeat build of the exact already-tagged source is allowed, but publishing changed bytes under that tag is not.
3. Run the signed release gate, commit and push the changes.
4. Tag the commit `v<versionName>` and push that tag, for example `v0.6.5`. This triggers the private build only.
5. Complete [public distribution](public-distribution.md#manual-public-handoff): publish the verified APKs, manifest, checksums, notices and corresponding sources to the public repository, then verify anonymous downloads. Retain any existing immutable assets; documentation follow-ups do not move the binary tag.

`.github/workflows/release.yml` runs JVM tests and release lint, builds and verifies both APKs' signatures and native architectures, checks the tag against the APK version, then publishes both APKs and `SHA256SUMS` to the private source repository. Public distribution is a separate handoff using the verified bytes and the procedure in [public distribution](public-distribution.md); Obtainium watches the public repository. Release tags/assets are immutable in practice: fix a bad release with a new version rather than replacing an installed version's binary. The extra arm64 asset added to v0.7.0 has its own `SHA256SUMS-arm64` file so the original APK and checksum remain unchanged.

Release checkout uses full Git history (`fetch-depth: 0`) so annotated tag objects remain intact. The script also repairs a shallow checkout’s synthetic lightweight release tag only after verifying that origin’s peeled commit, the local tag target and HEAD agree; differing targets fail closed. It never pushes or force-fetches tags. See [the annotated-tag regression evidence](verification-2026-10-31-cover-art.md#ci-history-correction--202610313-versioncode-70).

Automatic builds run only when a `v*` release tag is pushed. Pushing `main` does not start a build. A manual run on `main` can still verify a build and warm Gradle’s dependency and task-output caches without publishing. Tags read the default-branch cache rather than saving isolated tag caches that later tags cannot access. Gradle still checks task inputs, and the release script always verifies the resulting APK's certificate and computes its checksum. Signing keys and Gradle's configuration cache are not saved by this setup.

To verify the release build or refresh its cache without creating a release:

```sh
gh workflow run release.yml --ref main
```

Wait for that run to finish before tagging if you want the tag build to use the newly warmed cache. The first run after cache eviction is still a cold build. Compare the build step duration and `FROM-CACHE` tasks in Actions logs; do not assume a fixed speedup for code or dependency changes.

Measured on 2026-10-17: [cold run at 8eb2f85](https://github.com/nixolas1/myaudiobooks/actions/runs/39025512373) took 9m 45s in Gradle; [warm run at d6c812c](https://github.com/nixolas1/myaudiobooks/actions/runs/39025739975) took 3m 42s with 40 of 86 actionable tasks restored from cache (about 62% less build time). The second run included the new ABI packaging and verified both APKs; it was not an identical-source benchmark. Its complete job took 4m 44s including setup and cache saving. Both main runs correctly skipped publication. These measurements demonstrate reuse, not a guaranteed duration for future changes.

For a local release build with JDK 17 and SDK 36 installed:

```sh
python3 scripts/build_release.py
```

The script reads the private local signing configuration or the four `RELEASE_KEYSTORE_PATH`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD` environment variables. An alternate configuration path can be supplied using `MYAUDIOBOOKS_SIGNING_CONFIG`. Output goes to ignored `dist/`. The release build fails when signing credentials are missing; it never falls back to the debug key.

The script passes `-PreleaseApkSplits=true` to Gradle and selects the universal and arm64 outputs from AGP's metadata. AGP also generates an x86_64-only intermediate APK, which is not published. Ordinary debug builds retain their single-APK output. Both published variants keep the same versionCode because distribution is through GitHub/Obtainium, not Google Play's multiple-APK scheme.


## Isolated updater verification

For isolated instrumentation, build two `*qa` debug APKs with the same application ID and
signer and increasing versionCodes. Install the older artifact, seed its library, and push the
newer APK to task-owned storage. An instrumentation fixture may call
`UpdateInstaller.startFixture(context, manifest, file)` using that APK's exact length and
SHA-256 and the QA package name. This DEBUG-only seam injects bytes in place of HTTPS but
retains bounded streaming, digest verification and the real PackageInstaller commit and Android
confirmation. Confirm the newer versionCode and seeded library after accepting the installer;
repeat cancellation, denial, corrupt bytes and wrong-signer scenarios. Production URL validation
is unchanged by the seam. A component callback test does not establish upgrade persistence.


The executable QA entrypoints are `UpdateInstallerQaTest#corruptDigestAbandonsSession`,
`#cancellingDownloadAbandonsSession`, and `#stageUpgradeForAndroidConfirmation`.
Run each explicitly with the instrumentation argument
`-e updateApk /data/user/0/<isolated-qa-id>/files/update.apk` and
`-e class app.mybooks.updates.UpdateInstallerQaTest#<method>`.
The device worker first installs version N plus its matching test APK, seeds a library fixture,
places the same-signer version N+1 at that path using `run-as <isolated-qa-id>` so the
DEBUG app owns the file, and allows install-source permission for
that isolated package. Run the negative checks first. The final stage check leaves a real
session waiting for user action. Supply `-e installerHoldMs 180000` to keep the
instrumentation process alive during device approval (maximum 300000 ms); runner completion
otherwise kills the target process and abandons its pending action on restart. While the test
is waiting, open Profile/About and tap **Continue installation**, then
accept Android's installation prompt. Inspect versionCode N+1 and the pre-existing book,
progress, collection membership, and folder grants after relaunch. APK replacement normally
terminates instrumentation; establish success from installed version and retained data,
not its final runner status. Do not reinstall version N
or use connected-test tasks after N+1 is installed; those can invalidate persistence evidence.
