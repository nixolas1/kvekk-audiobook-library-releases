# Public Android updates — 2026-11-01

Candidate: `2026.11.01.2`, code `73`, package `app.mybooks`, source commit `9c83530`, based on `420372b`. Local checks and hosted verification are distinguished below.

- `scripts/build_release.py`: exit 0; signed universal and arm64 APKs, full JVM gate (1,024 tests, zero failures/errors, two skipped), release lint. All eight `AppUpdateTest` cases passed. Build took 1m48s. Signing certificate SHA-256 `0f627b0eaef4877011b1541d58cd0090e150ae9219bf0d83240b405f62038407` matches the prior signed release.
- Python tooling: 61 tests passed, including source-cache corruption/missing-source rejection and native manifest hashing. The FFmpeg source bundle verifies all eleven immutable archive hashes and the cached Maven AAR against the exact upstream free-tier AAR SHA-256. Both FFmpeg backport patches passed `git apply --check`. No clean native FFmpeg rebuild, byte reproducibility or modified-wrapper/native-library device test was performed.
- Disposable `Pixel_6_API_34_B` (`emulator-5556`), initially without `app.mybooks`, font scale 1.0: installed signed code72, completed welcome by skipping, selected dark theme, then installed the exact signed code73 arm64 APK using an in-place update. Code73 launched without welcome and retained dark theme. This proves those preferences survived an actual update; populated-library, account and folder-grant migration were not exercised. The existing emulator5554 and physical phone were untouched.
- About & Help normal-text visual/interaction inspection: version73 and new App updates section are visible without scrolling; text wraps clearly, the button is reachable, and the disabled loading state settles into the accurate absent-public-manifest message. No layout correction was needed after shortening the explanation. No enlarged-text matrix was run.
- Actual network state before publication: manual Check for updates showed “No public Android update information is available yet.” Unit tests cover newer/current versions, malformed/unsafe manifests, errors and cancellation; the newer-version download/install path was not exercised on a device.

Evidence and verbose logs were saved outside Git under `/tmp/kvekk-public-release-2026-11-01/`. Source archive assembly and distribution instructions are in [FFmpeg source bundle](ffmpeg-source-bundle.md); the channel procedure is [public distribution](public-distribution.md).

Universal APK SHA-256: `ec546288ef838e5353559847fc996d241977ac185cd6cceead9bb7e0be7d2367`.

## Public handoff

Private source commit `9c83530` and tag `v2026.11.01.2` were pushed successfully; CI was handed off without monitoring its hosted run. A separate public release with the exact locally verified APK bytes was published at [Kvekk 2026.11.01.2](https://github.com/nixolas1/kvekk/releases/tag/v2026.11.01.2), targeting public repository commit `1dca3d58a431668bbf78c98cad659ca938f16414`. All six uploaded asset digests matched local SHA-256 values. Anonymous requests returned HTTP200 for both APK URLs, and anonymous GET of `releases/latest/download/update.json` returned schema1/package `app.mybooks`/code73 and the exact official public APK URL. Large hosted APKs were not downloaded again; GitHub's recorded asset digests matched the local bytes.

One post-publication manual check in the installed signed code73 app showed “No newer public version is available.” The newer-version/download action remains covered by unit tests, not a device installation of a subsequent release. Evidence screenshot `evidence/updater-public-current.png` is saved under the task scratch directory. The task-owned installation and Argent session on emulator5556 were removed/stopped afterward; existing real app data was untouched.
