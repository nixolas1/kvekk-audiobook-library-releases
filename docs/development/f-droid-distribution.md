# F-Droid Distribution

F-Droid submission is on hold. The draft merge request, changelog, and pinned recipe are archived locally under `~/.local/share/kvekk/fdroid-archive/2026-12-15/`. Direct remains the default build and distribution channel.

## Flavor architecture

The three `distribution` flavors in [`app/build.gradle.kts`](../../app/build.gradle.kts) share code through orthogonal source sets with zero duplicated files:

| Feature / Dependency | `direct` | `play` | `fdroid` | Source set / configuration |
|---|---|---|---|---|
| Google Cast & MediaRouter (`media3-cast`, `play-services-cast-framework`, `mediarouter`) | Yes | Yes | Excluded (no-op) | `src/cast/java` vs `src/fdroid/java` |
| In-app APK self-updater (`REQUEST_INSTALL_PACKAGES`, `UpdateInstaller`) | Yes | Excluded | Excluded | `src/direct/java/app/mybooks/updates/` vs `src/noUpdates/java` |
| Full `marketplace/` catalog + AudiobookBay logo | Yes | Excluded | Yes | `src/fullSources/res` + `marketplace/` |
| Companion EPUB reader & tests | Yes | Excluded | Yes | `src/companion/java` + `src/testCompanion/` |
| Audible audio conversion | Yes | Excluded | Yes | `DistributionChannel.allowsAudibleDecrypt` |
| FFmpegKit native dependency | Local `app/libs/ffmpeg-audio-6.0.4.aar` | Local `app/libs/ffmpeg-audio-6.0.4.aar` | Maven Central `dev.ffmpegkit-maintained:ffmpeg:6.0.4` | `fdroidImplementation` |

`dependenciesInfo { includeInApk = false; includeInBundle = false }` is enabled in [`app/build.gradle.kts`](../../app/build.gradle.kts) so AGP omits Google Play's encrypted dependency metadata block for reproducible builds. Release `signingConfig` is only attached when `RELEASE_KEYSTORE_PATH` is set, allowing unsigned F-Droid server builds to complete without local signing credentials.

## Local build & verification

Build an unsigned `fdroid` release APK (ensure `RELEASE_KEYSTORE_*` are unset, just like an F-Droid buildserver):

```sh
env -u RELEASE_KEYSTORE_PATH -u RELEASE_KEYSTORE_PASSWORD -u RELEASE_KEY_ALIAS -u RELEASE_KEY_PASSWORD \
  ./gradlew -PenableFdroid=true :app:assembleFdroidRelease
```

Verify the resulting APK and R8 mapping against F-Droid invariants (package ID, no `REQUEST_INSTALL_PACKAGES`, no `CastOptionsProvider` or `gms`/`media3-cast` DEX references, no `DEPENDENCY_INFO_BLOCK`, 16 KB ELF alignment, and expected marketplace/notices assets):

```sh
python3 scripts/verify_fdroid_apk.py \
  --apk app/build/outputs/apk/fdroid/release/app-fdroid-release-unsigned.apk \
  --mapping app/build/outputs/mapping/fdroidRelease/mapping.txt
```

To simulate F-Droid's `rm: - app/libs/ffmpeg-audio-6.0.4.aar` pre-build step locally, export the candidate commit to a temporary directory outside the repository, delete `app/libs/ffmpeg-audio-6.0.4.aar`, and repeat the build and verification commands above.

## Resuming submission to official F-Droid (`fdroid/fdroiddata`)

When submission resumes, refresh the archived draft and revalidate the new public tag and its commit. The archived recipe and evidence describe the December 2026 candidate.

1. **Merge & tag a release:** Merge the F-Droid preparation changes into `main`. Before cutting the release tag, add a release changelog file at `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt` (500 characters max), bump `versionName`/`versionCode` in [`app/build.gradle.kts`](../../app/build.gradle.kts), and publish the next tagged release (e.g. `v2026.12.xx`).
2. **Prepare the metadata recipe:** Copy [`docs/development/f-droid/no.nixo.kvekk.yml`](f-droid/no.nixo.kvekk.yml) to `metadata/no.nixo.kvekk.yml` in a fork of [`fdroid/fdroiddata`](https://gitlab.com/fdroid/fdroiddata) on GitLab. Fill in the new release's exact version name and code and pin the build commit to the SHA resolved from the public tag. The recipe's `gradleprops` passes `-PenableFdroid=true` to Gradle. Repeat the unsigned build and APK verification from that exact commit and refresh the draft's evidence before opening the MR. See the [F-Droid Build Metadata Reference](https://f-droid.org/docs/Build_Metadata_Reference/#gradleprops).
3. **Open the Merge Request:** Submit an MR on GitLab from your `fdroiddata` fork targeting `fdroid/fdroiddata:master`. Once merged, F-Droid polls `^v[0-9]+\.[0-9]+\.[0-9]+(\.[0-9]+)?$` tags automatically via `UpdateCheckMode`.

## Reviewer notes

- **FFmpegKit binary vs source build:** The `fdroid` flavor drops the checked-in `app/libs/ffmpeg-audio-6.0.4.aar` (removed before build via `rm:`) and resolves LGPL-3.0-licensed `dev.ffmpegkit-maintained:ffmpeg:6.0.4` from Maven Central (`com.arthenica:smart-exception-java:0.2.1` transitively). If an F-Droid reviewer asks to compile FFmpeg natively from source instead of using the Maven Central artifact, [`scripts/build_ffmpeg_audio_candidate.py`](../../scripts/build_ffmpeg_audio_candidate.py) and [`scripts/ffmpeg-source-lock.json`](../../scripts/ffmpeg-source-lock.json) already pin the exact upstream source tarballs and NDK build recipe.
- **Anti-Features (`NonFreeNet`):** Kvekk works fully offline with local audiobook folders and bundled public-domain catalogs (LibriVox, Internet Archive, Open Library), while optionally supporting user-configured commercial or third-party services (Audible, Libby, Kobo, Libro.fm, Downpour, Hoopla, Goodreads, TorBox, AudiobookBay). If F-Droid reviewers request `AntiFeatures: NonFreeNet`, add it to `metadata/no.nixo.kvekk.yml` with a brief explanation.
- **6-month public history rule:** F-Droid's inclusion policy allows an exception to the 6-month public development history requirement when an app already has active users; link the public release repository and [https://kvekk.no](https://kvekk.no) in the MR description if requested.
- **Per-release Fastlane changelogs:** Keep adding `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt` when bumping `versionCode` for releases so F-Droid displays "What's New" notes cleanly.
