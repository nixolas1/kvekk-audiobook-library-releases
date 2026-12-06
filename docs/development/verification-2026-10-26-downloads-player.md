# Downloads and player controls — 26 October 2026

## Scope and identity

Combined Android batch on base `efa0f7a`: complete Audible title/subtitle, saved download title selection, truthful on-device audio size, quieter Downloads rows with explicit red deletion confirmation, running sleep controls and start/update dismissal, muted inactive player tools, and native protected-audio HTTP download headers. Version 0.12.21 / code 52. No shared-core or native iOS sources changed. Final artifact and delivery details follow below.

## Local verification

- Focused JVM `DownloadNamesTest`, `AudibleMetadataTest`, and `NativeAudioHttpTest` passed.
- Isolated `app.mybooks.uibatch.discoveryqa` on API 36 arm64 emulator: `DownloadsDeletionUiTest` and `PlayerSheetsUiTest` passed **11/11**. Actual generated audio and Media3 established playback progress, speed/sleep interactions, timer start/dismiss/reopen, snooze/cancel and expiry pause/history; opening deletion alone does not delete, Keep preserves it, confirmation invokes removal once, imported-only audio is protected.
- Five task-local normal-text rendered fixtures passed: long-title Downloads, deletion dialog and empty light state; dark/light running Sleep and light idle Sleep. Screenshots live under `/tmp/myaudiobooks-20261026-ui-batch/screenshots/`. Settled captures wait for native UI idle because the first captures caught entrance transitions.
- Existing physical Downloads before update contained Syl 5 - Catalysis; no Portal to Nova Roma row was present there. The requested Empire title belongs to ASIN `B0HM22BDVD`; a bounded allowlisted read-only metadata request returned title `Portal to Nova Roma`, subtitle `Empire`, series sequence 5. It performed no license request or audio download. Further account diagnostics stopped when the earlier phone-probing preference was relayed. New catalog parsing preserves subtitle; preexisting generic titles require a normal Audible metadata refresh to obtain it. No automatic saved-title mutation was performed.

## Design review

The primary action remains Play; recording size is available without expanding filenames. Full titles wrap, Delete remains a quiet secondary action and its confirmation uses the theme error color, and the dialog explains that saved book/history/imported originals remain. Running Sleep groups countdown/Snooze/Cancel, while duration and Update timer remain distinct. Inactive bottom tools use muted theme colors, and active speed/EQ/timer get accents. Fresh-eye Impeccable review found no player correction necessary; Downloads density feedback was adopted and rechecked before handoff. The final seven Downloads interaction/render cases passed; the rechecked long-title row combines muted status/size and wraps secondary actions cleanly. All checks use normal text size per repository policy.

## Protected-audio HTTP evidence and limits

The native HTTP downloader now uses Audible-compatible download User-Agent and requests identity encoding for byte/range consistency. Local request-header, range, download and origin-boundary fixtures cover the changed behavior. Upstream reference inspection: [AudibleApi Resources.cs](https://github.com/rmcrackan/AudibleApi/blob/master/AudibleApi/Resources.cs#L10), [Libation AudiobookDownloadBase.cs](https://github.com/rmcrackan/Libation/blob/master/Source/AaxDecrypter/AudiobookDownloadBase.cs), and [NetworkFileStream.cs](https://github.com/rmcrackan/Libation/blob/master/Source/AaxDecrypter/NetworkFileStream.cs). These links were inspected upstream, not pinned to a revision. No live Empire enhanced download or physical audio-quality improvement is established by these local checks.

## Final gate and phone upgrade

`python3 scripts/build_release.py` passed on the final frozen app diff: 903 JVM tests, 0 failures/errors, 2 skipped; release lint 0 errors and 127 warnings. Universal and arm64 APKs passed signature and architecture checks. App diff SHA-256 on base `efa0f7a`: `c090320712c2b0fc0c5ed3ffe6765eb751c06290139c9c4ab0efb07a995a7be4`. Physical installation is an in-place update preserving the real `app.mybooks` package, library, accounts and grants; never an uninstall/data-clear. Installed baseline was 0.12.20/code 51 and the installed certificate matched the established release certificate. Fetched Android remote/tag maximum was 51 before allocating 52.

The Pixel 10 Pro accepted signed `adb install -r` over wireless ADB. Installed version 0.12.21/code 52 was verified, with original first-install time 2026-10-17 12:17:12 retained. No uninstall or data clear was performed. Production playback was not exercised. Task-only diagnostic APK/output and emulator QA packages were removed after evidence capture.

Universal APK SHA-256: `1faa0a1e925219258d0e6dbe3c3b83196fa41bfe10498f2bf86c4a11e6655a8a`. Arm64 APK installed on phone: `2b86c2eeb3247f78ef796eec155c229aab34010f38450c2d1ec8ed509928a45b`. Signed artifacts remain under ignored `dist/`.

Release delivery: tag `v0.12.21`; successful push hands deployment to CI. Hosted result is not checked.
