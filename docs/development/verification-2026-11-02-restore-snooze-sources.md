# 2 November: restore, snooze confirmation and Sources

Source: `adc035f..v2026.11.02` (Android 2026.11.02/code78). Android-only application work; no shared-core or native iOS source changed. The batch includes website copy, footer effort and night tongue contrast. Release was explicitly authorized. Local evidence: `/tmp/kvekk-20261102-verify/`.

## Changes

Portable restore checks the current audio folder, reconnecting complete exact filename/size matches only when unambiguous. An explicit post-restore folder grant can reconnect missing files without granting deletion authority. Progress, completion, bookmarks, original imported audio and connected accounts are retained. Protected/private Audible backups retain a protected missing marker and preserve any existing protected library record; after reinstalling or changing phones, sign in and download again. The screen explains omitted sign-ins/add-ons and provides Open Sources.

Manual snooze previously omitted the cue; motion snooze mixed a low-gain cue into full-volume resumed media. Both now share optional confirmation, wait briefly for initial loading, mix on the media route at .55 gain, lower the book to .12 for350ms and restore the current timer-derived volume. Cancel/start/detach clear pending callbacks. This is a snooze confirmation, not a wake-up alarm.

Sources release default is compact Rows with discovery switches and detail sheets. Debug builds retain Cards and Groups previews for comparison. Adopted visual critique: replace ambiguous Installed heading with Search & discovery, remove Cards' duplicate header chevron, and retain its Details action. Native account flows dismiss the sheet before navigating.

## Local gates and artifacts

- Integrated isolated QA build + Android test compilation passed. Focused JVM Sleep suites17 cases and Backup suites12 cases passed. See `qa-build.log`.
- Explicit isolated instrumentation runner passed `SleepSnoozeSoundTest` and `BackupRestorePersistenceTest` (2 tests). The test/target packages were verified as `app.mybooks.redesignqa.test` / `app.mybooks.redesignqa`; debug signer SHA256 `54b177f07f8418ba0b4134f0e02aafb19d8732ba4a40ae53bee102def7d6fbf4`.
- Final revised Sources compiled and rendered with the same isolated ID and `debuggable=false`, making `BuildConfig.DEBUG=false` and exercising the release default branch without the design selector. QA APK SHA256 `f253533a4bea63f4d66eb2574b9dee44115446d69709a8b1356127af5bc104a1`, code77/version2026.11.01.6 before the final version-only bump. This is a QA render artifact, not the signed release APK.
- Final `python3 scripts/build_release.py` passed in1m50s: full JVM suites, release lint, signed universal/arm64 packaging, expected certificate and native-architecture verification. Source inputs stayed unchanged through the gate (SHA256 `f0a52bf6da445b0f605b0a5f50dba5b5dc9f63d4d26d1ea056d582276e025d80`). JVM report: 1040 tests, 0 failures, 0 errors, 2 skipped. Final APK hashes appear below.

## Actual emulator recovery and sound

Argent booted `MyAudiobooks_API36`, `emulator-5554`, with sound enabled. Font scale remained1.0. The historical real `app.mybooks`0.9.4 installation was preserved; no phone was reachable or changed.

1. Restored a portable JSON fixture (one book, one bookmark) into QA, producing missing audio. Through Android DocumentsUI, chose its existing WAV folder using the new post-restore action: Reconnected1.
2. Selected that same folder in Appearance & storage to keep the real local download-folder grant. Saved a backup through DocumentsUI. Its JSON contained portable missing audio, exact441044-byte WAV identity,2300ms position and1000ms bookmark.
3. Removed library records through the QA screen only, preserving audio/settings/grant. Restored the saved JSON through DocumentsUI: Added1, Reconnected1 automatically. Read-only QA database evidence confirmed position2300ms, bookmark1000ms, actual SAF content URI and `managed=false`.
4. Tapped Play; rendered Now playing resumed at0:02, emitted actual220Hz fixture output and completed normally. Emulator mixed PCM capture contained4.74s of audio with219.55Hz dominant frequency. Original WAV remained in place. Repeated restore kept the existing book; Open Sources from the reminder navigated successfully.

The real SoundPool instrumentation covered immediate/manual snooze before load completion, actual accepted cue streams, tick during the duck, motion entry after timer expiration, preference-off and cancel restoration. Separate emulator gRPC mixed-output capture yielded4.16s stereo PCM with three440Hz cue bursts over the220Hz book, matching three enabled snoozes. Cue/book band-energy ratios during the bursts were6.0,19.45 and3.53. This is actual output evidence beyond callbacks. It does not establish physical audibility or Bluetooth routing.

## Visual critique and verification

Fresh normal-text renders: `sources-rows.png`, `sources-cards.png`, `sources-groups.png`; Rows detail `sources-rows-detail.png`, expanded Groups `sources-groups-expanded.png`. A bounded fresh-eye worker inspected actual images: no clipping or must-fix. Rows exposes more sources at once; Cards is a useful expanded comparison, Groups emphasizes source roles. Rows remained the default while awaiting the user's preference.

Adopted the concrete switch-purpose heading and duplicate Cards disclosure recommendations. Rebuilt and inspected final default Rows with the existing restored QA library in light and dark: `sources-default-populated.png`, `sources-default-dark.png`. Five complete source rows fit without the debug selector; no clipping, redundant account action or misleading switch state. The existing-library fixture and folder survived the in-place QA APK update. Audible details → Sign in closed the sheet and opened the store chooser. Restored-book sign-in/add-on guidance remained readable by scrolling; Open Sources was reachable and worked. No live account sign-in was performed.

Argent's Android tree occasionally lagged its current screenshot; session services were refreshed only for this device before using new coordinates. The exploratory recorder produced stale semantic warnings and is not a claimed reusable passing e2e test; verified behavior comes from actual screens/interactions and the focused tests.

## Website

The design worker checked actual local desktop/mobile390 interactions: ordinary scroll/tap does not trigger footer meal, sustained overscroll around3.4s does; night tongue contrast used a frozen-tip visual fixture and preserved contact timing. The website caption says torrents. Six pond tests, twelve backend tests and final Astro build passed. Markdown mirrors were regenerated from rendered HTML; only staged `website/dist/` was deployed.

Production deployment `dpl_G11XsCK43fhBqo2ZNwWYwtVW7H8C` is ready at `https://kvekk.no`. Public home matched built HTML exactly (SHA256 `ea9108c3c4e1fe2ce9edf63a115012157b2125d748e12e142c0992de572e80d5`); home/About/Privacy/Markdown returned200, backend helper/package/environment paths404. HEAD download returned302 to the existing verified2026.11.01.6 APK without counting a download. The website retains that valid existing release CTA; it does not anticipate an unpublished Android release.

## Limits and handoff

No physical phone/headset/output check, paid-provider download, live authentication, native iOS check or full arbitrary-library restore was performed. Exact matching intentionally leaves ambiguous/partial/unknown-size recordings for manual relink. Normal text only, per repository policy. Signed local validation and a successful tag push establish the Android CI handoff, not hosted publication; stop after tag push without monitoring CI.

### Signed artifact receipt

```text
ecb8de80202544e6d7b62ce888c0f421282189475b7bd38156cdf96e09161411  Kvekk-v2026.11.02.apk
0d9171c3485861a5bf7653cdfb2da0016e45049891942fba9eb81d44ef4fc4f9  Kvekk-v2026.11.02-arm64-v8a.apk
271d1c8c08cdd19609d2626cd7364184fa8ba7e8ff693a5cf5a96e641051f214  update.json
```

Task-owned QA packages/shared-storage fixtures were removed after saving evidence. Original `app.mybooks` remains installed, no app playback session remained, normal font scale1.0 was unchanged, and the emulator remains running.


## Public release follow-up

The user explicitly requested deployment to the public releases repository after the private-tag handoff above. [Kvekk 2026.11.02](https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/tag/v2026.11.02) is now published as latest, version code 78. No rebuild, new binary version, device work or private-CI monitoring was performed. The retained local signed artifacts from `c085e10` were used; their APK and update-manifest hashes match the signed receipt above. The existing private tag and its assets were not moved or edited.

Preflight found public latest 2026.11.01.6 and no conflicting 2026.11.02 release. Created a complete six-asset public draft, checked uploaded names/sizes/GitHub SHA256 digests against staging, then published. The new public tag targets public-repository commit `2d20853f79ef3179214e108aa69d67263de980e2`; no private source history, URLs or signing credentials were copied. Notes are reviewed public feature/validation text, with direct notices/source links.

The release includes both APKs, canonical `update.json`, public `SHA256SUMS`, `OPEN_SOURCE_NOTICES.txt` and `FFmpegKit-6.0.4-corresponding-source.tar.gz`. The public checksum file covers all five other assets and is separate from the private release's existing checksum file.

The corresponding-source archive is byte-identical to public `v2026.11.01.2`, SHA256 `5616c78342c74d3435ede360b29fb4a84342b0f1db94ba2bb816685d1ed5d044`. All 24 packaged native libraries in code 78 match prior public code 77 byte for byte. The archive manifest matches 18 FFmpeg libraries in universal and nine in arm64. Packaged `libc++_shared.so` differs from the FFmpeg AAR's runtime manifest as part of the previously recorded merged-runtime provenance limitation; those packaged bytes are unchanged from code 77. No clean native rebuild/relinking claim is added.

After publication, anonymous HTTPS downloads retrieved all six files. Each downloaded SHA256 exactly matched staging; the checksum file covered every other asset. Both downloaded APKs passed `apksigner` with the established certificate `0f627b0eaef4877011b1541d58cd0090e150ae9219bf0d83240b405f62038407`, package `no.nixo.kvekk`, version `2026.11.02` and code 78. The anonymous latest manifest exactly matched the versioned manifest and points to the canonical public universal APK.

Additional public hashes: notices `1a7638c6d2033edf757932cc8d5ca069178a885a4cddca5ba187d1a260eca95a`; expanded public checksum file `cf78dae2649277f231d2d64ad75132f9f1194841e3106f6ba5b65ef5e390a6ff`. Full download receipt: `/tmp/kvekk-20261102-verify/public-download/verification.json`.

Project procedures now make the public repository the default destination of authorized Android deployment. Private tag/CI handoff alone is explicitly incomplete for that request, while CI-only requests retain the stop-after-tag rule and private-CI monitoring remains opt-in. This follow-up is documentation only and does not retag the released binary.
