# Android listener review

This Android batch sits on `7d638988`. It combines a Sleep sheet refinement, three behavior fixes inside the existing Library, history and Downloads layouts, and background-work reductions. The single Library row, list/search/overflow controls, download cards, folder selection and shared download default remain unchanged.

## 1. Preserve the selected Library list during loading

An initial empty placeholder could clear a restored custom-list selection before Room delivered the saved lists. [App](../../app/src/main/java/app/mybooks/ui/App.kt) now separates loading from a loaded empty result before validating the selection. A surviving custom list stays selected through startup, and a removed list falls back to All lists.

The single Books/Downloads/Saved/On device/In cloud row stays in [LibraryHeader](../../app/src/main/java/app/mybooks/ui/LibraryHeader.kt). Query, filter, sort, direction, Back and bottom-navigation rules remain intact.

## 2. Use live position in active-book history

[Profile](../../app/src/main/java/app/mybooks/ui/ProfileScreen.kt) previously passed the stable playback projection with a zeroed position. History could show the wrong Rewind, Forward or Here label and still seek to the stored destination.

[Profile](../../app/src/main/java/app/mybooks/ui/ProfileScreen.kt) now reads the live position supplier only while the active book's history sheet is open. [ListeningHistorySheet](../../app/src/main/java/app/mybooks/ui/ListeningHistorySheet.kt) applies the first fresh playing position after returning to the foreground, keeps a 10-second refresh during playback, and updates immediately at rest. Recorded destinations, journal entries and playback controls remain intact.

## 3. Retry staged Libby audio without Web preparation

A Web-method job can fail after its audio is already staged. Browser preparation belongs to the download phase, so publication retries continue saving existing audio.

[JobStore](../../app/src/main/java/app/mybooks/downloads/JobStore.kt) derives `needsLibbyWebPreparation` from the durable phase. [DownloadCoordinator](../../app/src/main/java/app/mybooks/downloads/DownloadCoordinator.kt) also checks identity, state and cancellation intent. [LibbyDownloadRecovery](../../app/src/main/java/app/mybooks/ui/LibbyDownloadRecovery.kt) rechecks the live job before and after fetching loans and opens only the matching usable loan. Missing loans keep refresh feedback, network errors keep retry feedback, and Native/Web choices remain unchanged.

## Sleep is the visual refinement

[PlayerSettingsSheets](../../app/src/main/java/app/mybooks/ui/PlayerSettingsSheets.kt) separates Duration and End of chapter. Duration shows the 5-minute to 3-hour choices with an explicit timer action. Chapter mode shows a centered estimate with Stop at end of chapter. Running-timer actions stay separate from unconfirmed choices. Missing chapter data keeps the selected mode with a usable next step. Rejected chapter targets keep the sheet open and preserve the visible rejection message across chapter changes.

The native drag handle, close control, Sleep mode EQ and existing themes remain intact. Chapter mode keeps one selection and one confirmation, and switching to Duration requires an explicit choice without silent fallback.

## Performance and verification boundaries

Kept idle-path performance changes are limited to two areas: one lifecycle-gated optional clock in [NighttimeAppearance](../../app/src/main/java/app/mybooks/ui/NighttimeAppearance.kt) and [MainActivity](../../app/src/main/java/app/mybooks/MainActivity.kt) / [App](../../app/src/main/java/app/mybooks/ui/App.kt) serving launch, loading, recovery and main screens, and idle Audiobookshelf dirty-write and sync retry pumps in [AudiobookshelfRepository](../../app/src/main/java/app/mybooks/sources/audiobookshelf/AudiobookshelfRepository.kt), [AudiobookshelfWriteCoalescer](../../app/src/main/java/app/mybooks/sources/audiobookshelf/AudiobookshelfWriteCoalescer.kt) and [AudiobookshelfBackgroundWork](../../app/src/main/java/app/mybooks/sources/audiobookshelf/AudiobookshelfBackgroundWork.kt) with durable checkpoints and backoff bound to one connection. The [iOS parity entry](../development/ios-parity-backlog.md#ios-performance-20261213--lifecycle-aware-background-work) tracks the native follow-up.

Playback-path performance experiments from earlier iterations were selectively reverted back to `7d638988`, restoring [AudioReadiness](../../app/src/main/java/app/mybooks/playback/AudioReadiness.kt), [AudioService](../../app/src/main/java/app/mybooks/playback/AudioService.kt) (removing `SessionMetadataProjection` and `playbackBookState`), [Library](../../app/src/main/java/app/mybooks/data/Library.kt), [PlaybackConnection](../../app/src/main/java/app/mybooks/playback/PlaybackConnection.kt) (removing `PlaybackPolling` and output-handoff clock-agreement changes), and the UI Audiobookshelf flow projections in [Player](../../app/src/main/java/app/mybooks/ui/Player.kt) and [App](../../app/src/main/java/app/mybooks/ui/App.kt).

### Historical pre-revert evidence (not valid for the post-revert tree)

The measurements and test runs below were collected before the playback-path revert and are retained strictly as historical records; post-revert verification must be rerun separately.

Emulator timing measurements on the pre-revert tree established no reliable CPU or battery improvement. In four 20-second ABBA passes, foreground CPU varied across runs (baseline 3.124 s and 2.808 s, modified 2.523 s and 3.501 s) and background CPU increased (baseline 0.758 s and 0.816 s, modified 0.962 s and 1.905 s). Audio timing ran slowly even on bare Media3, advancing 6.415–9.656 s per 20-second window (0.394–0.426 s CPU). In a later warm 3×15-second background pair, interior CPU summed to 2.219 s on the original build (0.748 s, 0.783 s, 0.688 s) and 1.994 s on pre-review `a2e8e99c` (0.623 s, 0.753 s, 0.618 s) across consecutive windows. A final pre-revert warm sample used 1.595 seconds of process CPU in 45 seconds, while audio advanced just 16.020 seconds compared with 27.014 seconds on the original build; because the runs covered different amounts of playback, that lower CPU total did not establish better efficiency.

Pre-revert build and test runs:
- Pre-review build and isolated debug APK `a2e8e99c`: Direct and Play debug compiled and 843 JVM tests passed. On Android 16 at normal text size, APK `a2e8e99c` passed 19/19 screen cases and initially 35/36 behavior cases; the remaining 1.5× case hit a test setup race, was updated to await service pause with strict bounds unchanged, and passed alone and in the focused 5/5 suite using test APK `0ffe581d` (55 distinct Android 16 cases across runs).
- Revised pre-revert Android 16 QA build `e84737f6` with test APK `08dff1af`: passed 59/59 device cases (including three nighttime clock checks and a delayed History update after foreground return); Direct and Play debug compiled and Direct debug passed 1,930 JVM tests (with two opt-in live Goodreads checks skipped).

Retained contract fixtures include [LibraryHeaderTest](../../app/src/androidTest/java/app/mybooks/LibraryHeaderTest.kt), [CompactHistoryTest](../../app/src/androidTest/java/app/mybooks/ui/CompactHistoryTest.kt), [NighttimeAppearanceLifecycleTest](../../app/src/androidTest/java/app/mybooks/ui/NighttimeAppearanceLifecycleTest.kt), [AudiobookshelfBackgroundWorkTest](../../app/src/test/java/app/mybooks/sources/audiobookshelf/AudiobookshelfBackgroundWorkTest.kt), [LibbyDownloadRecoveryTest](../../app/src/test/java/app/mybooks/ui/LibbyDownloadRecoveryTest.kt) and [DownloadCoordinatorTest](../../app/src/test/java/app/mybooks/downloads/DownloadCoordinatorTest.kt). Live loans, live provider downloads and physical-device results remain outside this evidence. The [design contract](../../DESIGN.md) and [Android guidance](https://developer.android.com/design) remain the references.
