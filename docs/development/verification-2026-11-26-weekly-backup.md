# Weekly backup verification, 26 November 2026

Source: `38123bb`, including the cloud-library filter and finished-audio archive stack through `bbf59f80`. The signed public release, anonymous asset checks and matching live website are recorded in the [public release receipt](verification-2026-11-26-public-release.md).

## Focused Android checks

The isolated `app.mybooks.coverqa` app and `app.mybooks.coverqa.test` instrumentation ran on `emulator-5554`, AVD `Kvekk_Nov20_Lists_qa`, Android 16/API 36, at normal text size. Existing `app.mybooks.redesignqa` packages remained installed. No real app data was cleared or replaced.

`WeeklyBackupTest` and `ListenerRedesignTest#backupKeepsActionsVisibleAndSecondaryCopyDisclosed` passed together, 2 tests in 8.165 seconds. The QA build and instrumentation build passed with JDK 17. The final app SHA-256 is `9b1894f412352439acb48d97729d10a9dfc1aff894768e73b7d066a26d641464`; the final test APK SHA-256 is `882fe6aba9cff62a6dcc662ffa7f270b5384b12f25c8e4d2de53de8eded48f19`.

The test walked the actual Profile → Backup & restore screen. Only the system existing-document picker result was substituted. A separate test-APK provider granted Android persistable read/write access to one disposable document.

Verified behavior:

- The first snapshot saves to the chosen document. After removing the fixture book, a second shorter snapshot decodes successfully, without stale trailing bytes, and retains the exact URI/document identity.
- The existing-file confirmation can be cancelled without enabling backup, then confirmed to enable it. The UI shows its document name, last-save time, Back up now, and Change file.
- Android holds one persisted periodic job with a seven-day interval. Reopening manager state retains enabled status. A forced-due scheduled run succeeds while the periodic job remains registered.
- An unavailable provider leaves the previous bytes and last-success timestamp unchanged, exposes recovery guidance, and clears its error after a successful retry.
- Turning the UI switch off cancels the job, persists disabled status, and prevents another manual manager run from writing.
- Manual save/restore remain visible. The existing collapsed-copy budget and restore-help disclosure check pass.

## Rendered review

Complete screens were captured in the dark theme with weekly backup off, enabled, replacement confirmation, and provider failure, plus the existing compact OLED fixture. The initial off state included a saved fixture book; enabled/failure captures used an empty library after the shorter-snapshot check.

Functional: the tested document, scheduling, error, retry, and disable paths pass. Visual: manual actions remain first; the weekly switch and explanation form one section; file name, last-save time, and actions remain grouped and readable without clipping. Request adherence: the feature is optional, updates one selected file, and retains the existing manual save/restore flow. No layout correction was required after rendered review.

Task evidence, including PNG/JSON captures, logs, and APK identities, is retained at `/private/tmp/kvekk-weekly-backup-qa/`. The capture filenames alone are not release-artifact proof.

## Limits

The provider fixture proves Android URI grants, exact-document writes, truncation, and the tested failure response. It does not verify a signed-in Google Drive account, a provider's remote file ID implementation, reboot execution, elapsed seven-day timing, or failure partway through a provider write. Android can defer scheduled work. Backups contain portable library data and settings, not audiobook audio or account credentials. The signed release gate and public asset checks are separate from this isolated debug-artifact evidence.
