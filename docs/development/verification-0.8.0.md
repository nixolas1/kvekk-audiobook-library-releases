# v0.8.0 release verification — 2026-10-17

Source: release tag `v0.8.0`, versionCode 12. Built with the repository release script, JDK 17 and Android SDK 36. The tag workflow rebuilds and verifies the same source before publishing.

## Automated checks

- 559 JVM tests passed, no failures or skips.
- 15 release-packaging script tests passed.
- Release lint: zero errors/fatal findings, 58 warnings.
- Universal and arm64 APKs passed package/version, native architecture and established signing-certificate verification.
- The focused Sonnet CLI audit found a silent timeout in deletion. The final build reports that a download is still finishing instead of silently cancelling the action.

The preceding [development verification](verification-2026-10-17-discovery-downloads.md) records native conversion/playback, percentages/ETA, real managed-file deletion, migration/cache/feedback, discovery UI and scrolling tests. Those fixture tests used an isolated QA package; ordinary instrumentation was not run against the account-bearing app.

## In-place emulator upgrade

Device: `emulator-5554`, MyAudiobooks_API36, API 36, arm64. Verified that installed `app.mybooks` v0.7.0 and the new release shared certificate SHA-256 `0f627b0eaef4877011b1541d58cd0090e150ae9219bf0d83240b405f62038407`, then installed the arm64 APK with replacement enabled. No uninstall or data clear was used.

- Library retained 316 books, existing downloaded files, dark appearance and Audible's signed-in state.
- Downloads displayed the new Delete download action. Opening confirmation and choosing Keep download retained the existing audio. Destructive deletion itself was verified with task-owned fixture files in QA, not the listener's books.
- An existing Audible M4B played with advancing position; forward seek worked and the media session ended paused at 62,372 ms without an error.
- Personal discovery loaded real catalog results and next-in-series shelves, then upcoming/recent audio. Partial provider failures displayed a warning with available results retained. Following's empty state and Explore navigation worked; repeated scrolling traversed the live catalog.

Local APK SHA-256 values:

| Artifact | SHA-256 |
|---|---|
| Universal | `d73cede5eae2217bc677482f8cd53b8cd02803bc74691844549d9aad8f8d75bd` |
| arm64 | `826752bc3a5ba02854fd99526156fa0ec507fa78735f653a45c58985fc0ab982` |

GitHub builds may have different binary hashes; the published `SHA256SUMS` is authoritative for release assets. Local logs, APK baseline and media-session evidence are in `/tmp/myaudiobooks-release-0.8.0`.

No new live 1 GB Audible download or processing-speed benchmark was run. Full validation still decodes the entire book. Discovery coverage is bounded and can include translations/reissues; no paid recommendation inference or background release notifications are included.
