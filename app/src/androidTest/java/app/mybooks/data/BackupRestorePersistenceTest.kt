package app.mybooks.data

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.downloads.DownloadNetworkMode
import app.mybooks.downloads.DownloadNetworkPolicy
import app.mybooks.downloads.LibbyDownloadMethod
import app.mybooks.downloads.NetworkWatcher
import app.mybooks.playback.ResumeRewindPreference
import app.mybooks.playback.ResumeRewindProfile
import app.mybooks.playback.SeekIntervals
import app.mybooks.playback.SeekPreference
import app.mybooks.playback.SoundControls
import app.mybooks.playback.SoundSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class BackupRestorePersistenceTest {
    @Test fun repeatedRestoreRepairsOnlyMissingSeriesAndKeepsCurrentLibraryData(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "app.mybooks.redesignqa")
        val app = context.applicationContext as AudiobookApp
        val id = "series-restore-${UUID.randomUUID()}"
        val originalSettings = app.preferences.state.value
        val audio = File(context.cacheDir, "$id.wav").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val book = Book(id = id, title = "Current title", author = "Current author", finished = true,
            tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), "Original", managed = false)),
            positionMs = 321, lastPlayedAt = 999)
        val mark = Bookmark(id = "mark-$id", bookId = id, title = "Current bookmark", trackIndex = 0, positionMs = 123)
        try {
            app.preferences.update(originalSettings.copy(folder = null))
            app.library.dao.save(book)
            app.library.dao.saveBookmark(mark)
            app.library.dao.persistProgress(PlaybackProgress(id, 0, 777, 1000))
            val before = app.library.dao.book(id)!!
            val backup = LibraryBackup(books = listOf(book.copy(title = "Older title", author = "Older author",
                series = "Known saga #9", finished = false, positionMs = 0, tracks = emptyList())),
                follows = emptyList(), feedback = emptyList())
            val repository = BackupRepository(app)
            val result = repository.restore(backup, false)
            assertEquals(0, result.added)
            assertEquals(1, result.kept)
            assertEquals(before.copy(series = "Known saga #9"), app.library.dao.book(id))
            assertTrue(app.library.dao.allBookmarks().contains(mark))
            assertTrue(audio.exists())
            assertEquals(777L, app.library.dao.savedProgress(id)!!.position)
            repository.restore(backup.copy(books = listOf(backup.books.single().copy(series = "Conflicting saga #1"))), false)
            assertEquals("Known saga #9", app.library.dao.book(id)!!.series)
        } finally {
            app.library.dao.book(id)?.let { app.library.dao.removeBook(it) }
            app.preferences.update(originalSettings)
            audio.delete()
        }
    }

    @Test fun portableRestoreReconnectsScannedFilesPreservingProgressBookmarksAndOriginals(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "app.mybooks.redesignqa")
        val app = context.applicationContext as AudiobookApp
        val root = File(context.cacheDir, "backup-reconnect-${UUID.randomUUID()}").apply { mkdirs() }
        val folder = File(root, "Book").apply { mkdirs() }
        val id = "restore-${UUID.randomUUID()}"
        val originalFolder = app.preferences.state.value
        try {
            for (name in listOf("01.wav", "02.wav")) {
                InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { input ->
                    File(folder, name).outputStream().use(input::copyTo)
                }
            }
            val scanned = app.library.previewFolderRoot(DocumentFile.fromFile(root))
            val book = scanned.books.single().book.copy(id = id, trackIndex = 1, positionMs = 321, finished = true)
            val bookmark = Bookmark(id = "mark-$id", bookId = id, title = "Kept", trackIndex = 1, positionMs = 123)
            val backup = LibraryBackup(books = listOf(BackupCodec.portableBook(book)), bookmarks = listOf(bookmark), follows = emptyList(), feedback = emptyList())
            app.preferences.update(originalFolder.copy(folder = null))
            val repository = BackupRepository(app)
            assertEquals(1, repository.restore(backup, false).added)
            assertTrue(app.library.dao.book(id)!!.tracks.all { it.uri.startsWith("missing://") })
            assertEquals(1, repository.reconnectAudio(scanned.books.map { it.book.tracks }))
            val restored = app.library.dao.book(id)!!
            assertEquals(1, restored.trackIndex)
            assertEquals(321L, restored.positionMs)
            assertTrue(restored.finished)
            assertEquals(book.tracks.map { it.uri }, restored.tracks.map { it.uri })
            assertTrue(restored.tracks.none { it.managed })
            assertTrue(app.library.dao.allBookmarks().contains(bookmark))
            app.library.dao.persistProgress(PlaybackProgress(id, 0, 777, 999))
            assertEquals(1, repository.restore(backup, false).kept)
            assertEquals(777L, app.library.dao.book(id)!!.positionMs)
            app.library.removeAudio(app.library.dao.book(id)!!)
            assertTrue(File(folder, "01.wav").exists())
            assertTrue(File(folder, "02.wav").exists())
        } finally {
            app.library.dao.book(id)?.let { app.library.dao.removeBook(it) }
            app.preferences.update(originalFolder)
            root.deleteRecursively()
        }
    }

    @Test fun settingsSurviveBackupRestoreAndFreshStoreReconstruction(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "app.mybooks.redesignqa")
        val app = context.applicationContext as AudiobookApp
        val originalSettings = app.preferences.state.value
        val originalSound = app.sound.globalSettings()
        val rewindPrefs = app.getSharedPreferences("resume_rewind", Context.MODE_PRIVATE)
        val originalRewind = ResumeRewindPreference.get(app).profile
        val originalRewindHasSeconds = rewindPrefs.contains("seconds")
        val originalRewindSeconds = rewindPrefs.getInt("seconds", 0)
        val originalSeek = SeekPreference.get(app).current
        val originalNetwork = DownloadNetworkPolicy.get(app).exportState()

        val customSettings = originalSettings.copy(
            autoSleep = true,
            sleepHour = 21,
            sleepMinutes = 45,
            shakeSnooze = false,
            sleepSpeed = 0.8f,
            sleepPitch = 0.9f,
            theme = ThemeMode.BLACK,
            librarySort = LibrarySort.TITLE,
            librarySortDescending = true,
            leftTime = PlayerTime.BOOK_ELAPSED,
            middleTime = PlayerTime.CHAPTER_REMAINING,
            rightTime = PlayerTime.BOOK_DURATION,
            remainingAtPlaybackSpeed = true,
            sleepMode = true,
            sleepFadeSeconds = 45,
            playbackSpeed = 1.35f,
            sleepSnoozeSound = false,
            nighttimeBlackTheme = true,
            hideNowPlayingMetadata = true,
            showUpdateNotice = false,
            autoSleepOnlyWhileCharging = true,
            libbySingleM4b = true,
            libbyDownloadMethod = LibbyDownloadMethod.WEB,
            playerArtworkGradient = false,
        )
        val customRewind = ResumeRewindProfile(enabled = true, maxSeconds = 60, maxPauseMinutes = 720)
        val customSeek = SeekIntervals(backSeconds = 15, forwardSeconds = 45)
        val customSound = SoundSettings(
            enabled = true,
            gainsDb = listOf(-3f, 1.5f, 2f, 0.5f, -1f),
            pitchSemitones = 1.5f,
            balance = -0.25f,
            loudnessLevel = 3,
        )
        val localOnlyBeforeRestore = ListeningSettings(
            folder = "content://local/preserved-folder",
            folderName = "Preserved Local Folder",
            useTorBox = true,
            torrentChoiceMade = true,
        )

        try {
            app.preferences.update(customSettings)
            ResumeRewindPreference.get(app).profile = customRewind
            SeekPreference.get(app).update(customSeek)
            app.sound.restore(customSound)
            DownloadNetworkPolicy.get(app).setMode(DownloadNetworkMode.UNMETERED_ONLY)

            val repository = BackupRepository(app)
            val created = repository.create()
            assertEquals(ResumeRewindBackup(true, 60, 720), created.rewindProfile)
            assertEquals(30, created.rewindSeconds)
            assertEquals(SeekIntervalsBackup(15, 45), created.seekIntervals)
            assertTrue(created.unmeteredOnly)
            val roundTripped = BackupCodec.decode(BackupCodec.encode(created))

            // Clobber all five stores before restoring.
            app.preferences.update(localOnlyBeforeRestore)
            ResumeRewindPreference.get(app).profile = ResumeRewindProfile(enabled = false, maxSeconds = 10, maxPauseMinutes = 15)
            SeekPreference.get(app).update(SeekIntervals(backSeconds = 5, forwardSeconds = 10))
            app.sound.restore(SoundSettings())
            DownloadNetworkPolicy.get(app).setMode(DownloadNetworkMode.ANY)

            repository.restore(roundTripped, restoreSettings = true)

            val expectedSettings = customSettings.copy(
                folder = localOnlyBeforeRestore.folder,
                folderName = localOnlyBeforeRestore.folderName,
                useTorBox = localOnlyBeforeRestore.useTorBox,
                torrentChoiceMade = localOnlyBeforeRestore.torrentChoiceMade,
            )
            // Live singletons reflect restored values.
            assertEquals(expectedSettings, app.preferences.state.value)
            assertEquals(customRewind, ResumeRewindPreference.get(app).profile)
            assertEquals(customRewind, ResumeRewindPreference.get(app).profileState.value)
            assertEquals(customSeek, SeekPreference.get(app).current)
            assertEquals(customSeek, SeekPreference.get(app).state.value)
            assertEquals(customSound, app.sound.globalSettings())
            assertEquals(DownloadNetworkMode.UNMETERED_ONLY, DownloadNetworkPolicy.get(app).mode.value)

            // Fresh reconstruction from disk sees identical persisted state.
            assertEquals(expectedSettings, Preferences(context).state.value)
            val freshRewind = ResumeRewindPreference(context)
            assertEquals(customRewind, freshRewind.profile)
            assertEquals(customRewind, freshRewind.profileState.value)
            assertEquals(customSound, SoundControls(context).globalSettings())
            val diskSeekPrefs = context.getSharedPreferences("seek_intervals", Context.MODE_PRIVATE)
            assertEquals(15, diskSeekPrefs.getInt("back", -1))
            assertEquals(45, diskSeekPrefs.getInt("forward", -1))
            val diskNetworkPrefs = context.getSharedPreferences(DownloadNetworkPolicy.PREFS_NAME, Context.MODE_PRIVATE)
            val freshNetworkPolicy = DownloadNetworkPolicy(
                read = { diskNetworkPrefs.getString("mode", null) },
                write = { diskNetworkPrefs.edit().putString("mode", it).apply() },
                network = object : NetworkWatcher {
                    override fun isMetered(): Boolean = false
                    override fun register(onChange: () -> Unit): () -> Unit = {}
                },
            )
            assertEquals(DownloadNetworkMode.UNMETERED_ONLY, freshNetworkPolicy.mode.value)

            // Legacy v1 backup without rewindProfile / seekIntervals restores rewindSeconds cleanly and preserves seekIntervals.
            repository.restore(
                roundTripped.copy(rewindProfile = null, seekIntervals = null, rewindSeconds = 20),
                restoreSettings = true,
            )
            val expectedLegacyRewind = ResumeRewindProfile(enabled = true, maxSeconds = 20, maxPauseMinutes = 60)
            assertEquals(expectedLegacyRewind, ResumeRewindPreference.get(app).profile)
            assertEquals(expectedLegacyRewind, ResumeRewindPreference.get(app).profileState.value)
            assertEquals(expectedLegacyRewind, ResumeRewindPreference(context).profile)
            assertEquals(customSeek, SeekPreference.get(app).current)
        } finally {
            app.preferences.update(originalSettings)
            app.sound.restore(originalSound)
            if (originalRewindHasSeconds) {
                ResumeRewindPreference.get(app).seconds = originalRewindSeconds
            } else {
                rewindPrefs.edit().remove("seconds").apply()
            }
            ResumeRewindPreference.get(app).profile = originalRewind
            SeekPreference.get(app).update(originalSeek)
            DownloadNetworkPolicy.get(app).importState(originalNetwork)
        }
    }
}
