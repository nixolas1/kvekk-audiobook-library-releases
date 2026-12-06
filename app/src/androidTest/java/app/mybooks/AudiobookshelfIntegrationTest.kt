package app.mybooks

import app.mybooks.downloads.TransferStates

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.ui.AudiobookshelfUploadAction
import app.mybooks.ui.AudiobookshelfConnectionScreen
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.sources.audiobookshelf.AudiobookshelfRepository
import app.mybooks.sources.audiobookshelf.AudiobookshelfStore
import app.mybooks.sources.audiobookshelf.AudiobookshelfState
import app.mybooks.sources.audiobookshelf.AudiobookshelfUploadReceipt
import org.json.JSONObject
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.datasource.DefaultDataSource
import app.mybooks.playback.NativeDataSourceFactory
import app.mybooks.playback.AudiobookshelfDataSource
import app.mybooks.playback.PlaybackConnection
import app.mybooks.downloads.HttpDownloader
import app.mybooks.downloads.HttpSetEngine
import app.mybooks.sources.audiobookshelf.resolveAudiobookshelfFiles
import okio.Buffer
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.net.InetAddress
import java.io.File

/** Deterministic fixture: only isolated QA state; never connects to a user's server. */
@RunWith(AndroidJUnit4::class)
class AudiobookshelfIntegrationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun emptyLibraryConnectsAndDisconnectRetainsLocalBooks() = withFixture(empty = true) { app, repository, requests ->
        repository.connect("http://10.0.2.2:39451/abs/", apiKey = "fixture-key", allowLanHttp = true)
        assertEquals("fixture-user", repository.state.value.connection!!.accountId)
        val library = repository.libraries().single()
        repository.selectLibrary(library)
        assertTrue(repository.browse().items.isEmpty())
        val local = Book(title = "Unrelated local fixture")
        app.library.dao.save(local)
        try {
            repository.disconnect()
            assertFalse(repository.state.value.connection!!.connected)
            assertEquals(local, app.library.dao.book(local.id))
            assertTrue(requests.any { it.path == "/abs/api/me" })
            assertTrue(requests.filter { it.path.orEmpty().startsWith("/abs/api/") }.all { it.getHeader("Authorization") == "Bearer fixture-key" })
        } finally { app.library.dao.removeBook(local) }
    }

    @Test fun repeatedImportPreservesIdentityProgressAndExistingAudio() = withFixture(empty = false) { app, repository, _ ->
        repository.connect("http://10.0.2.2:39451/abs/", apiKey = "fixture-key", allowLanHttp = true)
        repository.selectLibrary(repository.libraries().single())
        val item = repository.browse().items.single()
        val sameTitle = Book(title = item.title, author = item.author)
        app.library.dao.save(sameTitle)
        var imported: Book? = null
        try {
            imported = repository.importItem(item)
            assertNotEquals(sameTitle.id, imported.id)
            val tracks = listOf(AudioTrack("file:///fixture-retained.m4a", "Existing local audio", durationMs = 60_000))
            app.library.dao.updateTracks(imported.id, tracks)
            app.library.dao.progress(imported.id, 0, 12_345, 123456789)
            app.library.dao.finish(imported.id, true)
            val again = repository.importItem(item)
            assertEquals(imported.id, again.id)
            assertEquals(12_345L, again.positionMs)
            assertTrue(again.finished)
            assertEquals(tracks, again.tracks)
            assertEquals(1, app.library.dao.allBooks().count { it.sourceBookId == again.sourceBookId })
            repository.disconnect()
            val retained = app.library.dao.book(again.id)!!
            assertEquals(12_345L, retained.positionMs)
            assertEquals(tracks, retained.tracks)
        } finally {
            imported?.let { app.library.dao.clearProgress(it.id); app.library.dao.removeBook(it) }
            app.library.dao.removeBook(sameTitle)
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun authenticatedServerAudioPlaysThroughStableLocalReference() = withFixture(empty = false) { app, repository, requests ->
        repository.connect("http://10.0.2.2:39451/abs/", apiKey = "fixture-key", allowLanHttp = true)
        repository.selectLibrary(repository.libraries().single())
        val imported = repository.importItem(repository.browse().items.single())
        var player: ExoPlayer? = null
        try {
            withContext(Dispatchers.Main) {
                player = ExoPlayer.Builder(app).setMediaSourceFactory(DefaultMediaSourceFactory(
                    NativeDataSourceFactory(mapOf("abs" to androidx.media3.datasource.DataSource.Factory { AudiobookshelfDataSource(repository) }), DefaultDataSource.Factory(app)))).build().apply {
                    setMediaItem(MediaItem.fromUri("abs://${imported.id}/0"))
                    prepare(); play()
                }
            }
            withTimeout(15_000) {
                while (withContext(Dispatchers.Main) {
                    assertNull(player!!.playerError)
                    player!!.currentPosition < 500
                }) delay(50)
            }
            val media = requests.filter { it.path.orEmpty().startsWith("/abs/audio/") }
            assertTrue("Real Media3 playback must request fixture audio", media.isNotEmpty())
            assertTrue(media.all { it.getHeader("Authorization") == "Bearer fixture-key" })
            assertFalse(imported.tracks.any { it.uri.contains("fixture-key") })
        } finally {
            withContext(Dispatchers.Main) { player?.release() }
            app.library.dao.removeBook(imported)
        }
    }

    @Test fun serviceQueuesListeningOnlyAfterActualOutputReadiness() = withFixture(empty = false, useAppRepository = true) { app, repository, requests ->
        repository.connect("http://10.0.2.2:39451/abs/", apiKey = "fixture-key", allowLanHttp = true)
        repository.selectLibrary(repository.libraries().single())
        val imported = repository.importItem(repository.browse().items.single())
        var connection: PlaybackConnection? = null
        try {
            withContext(Dispatchers.Main) { connection = PlaybackConnection(app).also { it.play(imported) } }
            withTimeout(10_000) { while (requests.none { it.path.orEmpty().startsWith("/abs/audio/") }) delay(20) }
            assertTrue("Media request alone must not queue listening", repository.state.value.pending.isEmpty())
            withTimeout(15_000) {
                while (repository.state.value.pending.none { it.bookId == imported.id && it.listenedMs > 0 }) {
                    assertNull(connection!!.state.value.error)
                    delay(50)
                }
            }
            val pending = repository.state.value.pending.single { it.bookId == imported.id }
            assertTrue(pending.position.positionMs > 0)
            assertTrue(pending.listenedMs in 1..5_000)
            withContext(Dispatchers.Main) { connection!!.pause() }
        } finally {
            withContext(Dispatchers.Main) { connection?.stop(); connection?.release() }
            app.library.dao.clearProgress(imported.id)
            app.library.dao.removeBook(imported)
        }
    }

    @Test fun remoteAdvanceCreatesDurableConflictAndPhoneChoiceHandlesMissingRemote() = withFixture(empty = false) { app, repository, requests ->
        repository.connect("http://10.0.2.2:39451/abs/", apiKey = "fixture-key", allowLanHttp = true)
        repository.selectLibrary(repository.libraries().single())
        val imported = repository.importItem(repository.browse().items.single())
        try {
            remoteSeconds = 5.0
            repository.preparePlayback(imported) // Establish the baseline through the explicit idle-resume API.
            app.library.dao.progress(imported.id, 0, 12_000, 123456789)
            repository.recordProgress(imported.id, 0, 12_000, intent = "seek")
            remoteSeconds = 20.0
            repository.syncNow()
            val pending = repository.state.value.pending.single()
            assertEquals(12_000L, pending.position.positionMs)
            assertEquals(20_000L, pending.conflict!!.positionMs)
            assertEquals(12_000L, app.library.dao.book(imported.id)!!.positionMs)
            assertFalse(requests.any { it.method == "PATCH" })
            val restarted = AudiobookshelfRepository(app, app.library)
            assertEquals(pending, restarted.state.value.pending.single())
            remoteSeconds = null // Server deleted its progress record while the conflict was reviewed.
            restarted.resolveConflict(imported.id, usePhone = true)
            restarted.syncNow()
            assertTrue(restarted.state.value.pending.isEmpty())
            assertEquals(12.0, remoteSeconds!!, 0.001)
            assertEquals(12_000L, app.library.dao.book(imported.id)!!.positionMs)
        } finally { app.library.dao.clearProgress(imported.id); app.library.dao.removeBook(imported) }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun scopedDownloadAttachesSameBookAndPlaysWithoutServer() = withFixture(empty = false) { app, repository, requests ->
        repository.connect("http://10.0.2.2:39451/abs/", apiKey = "fixture-key", allowLanHttp = true)
        repository.selectLibrary(repository.libraries().single())
        val imported = repository.importItem(repository.browse().items.single())
        val directory = File(app.cacheDir, "abs-offline-${imported.id}")
        var player: ExoPlayer? = null
        try {
            app.library.dao.progress(imported.id, 0, 1_234, 123456789)
            val inputs = resolveAudiobookshelfFiles(repository, imported.id)
            val files = HttpSetEngine(HttpDownloader(allowCleartext = true)).download(inputs, directory, {}, { _, _ -> })
            repository.acceptDownloaded(imported.id, files.map { file ->
                AudioTrack(File(directory, file.path).toURI().toString(), file.name, durationMs = 60_000, managed = true, sizeBytes = file.bytes)
            })
            val attached = app.library.dao.book(imported.id)!!
            assertEquals(imported.id, attached.id)
            assertEquals(1_234L, attached.positionMs)
            assertTrue(attached.tracks.all { it.managed && it.uri.startsWith("file:") })
            assertTrue(requests.filter { it.path.orEmpty().startsWith("/abs/audio/") }.all { it.getHeader("Authorization") == "Bearer fixture-key" })
            server.shutdown()
            withContext(Dispatchers.Main) {
                player = ExoPlayer.Builder(app).build().apply {
                    setMediaItem(MediaItem.fromUri(attached.tracks.single().uri)); prepare(); play()
                }
            }
            withTimeout(10_000) {
                while (withContext(Dispatchers.Main) { assertNull(player!!.playerError); player!!.currentPosition < 500 }) delay(50)
            }
        } finally {
            withContext(Dispatchers.Main) { player?.release() }
            app.library.dao.clearProgress(imported.id)
            app.library.dao.removeBook(imported)
            directory.deleteRecursively()
        }
    }

    @Test fun switchingAccountsAndDisconnectedListeningRetainOriginalDirtyIdentity() = withFixture(empty = false) { app, repository, requests ->
        val endpoint = "http://10.0.2.2:39451/abs/"
        repository.connect(endpoint, apiKey = "fixture-key", allowLanHttp = true)
        val originalConnection = repository.state.value.connection!!.id
        repository.selectLibrary(repository.libraries().single())
        val imported = repository.importItem(repository.browse().items.single())
        try {
            remoteSeconds = 5.0
            repository.preparePlayback(imported)
            repository.disconnect()
            app.library.dao.progress(imported.id, 0, 18_000, 123456789)
            repository.recordProgress(imported.id, 0, 18_000, listenedMs = 1000)
            val dirty = repository.state.value.pending.single()
            repository.connect(endpoint, apiKey = "fixture-key-b", allowLanHttp = true)
            assertNotEquals(originalConnection, repository.state.value.connection!!.id)
            assertTrue(runCatching { repository.mapping(imported.id) }.isFailure)
            repository.recordProgress(imported.id, 0, 45_000, listenedMs = 1000)
            assertEquals(dirty, repository.state.value.pending.single()) // B must not mutate A's hidden outbox.
            repository.disconnect()
            repository.recordProgress(imported.id, 0, 50_000, listenedMs = 1000)
            assertEquals(dirty, repository.state.value.pending.single()) // Disconnected B still cannot record for A.
            repository.connect(endpoint, apiKey = "fixture-key-b", allowLanHttp = true)
            repository.syncNow()
            assertFalse(requests.any { it.method == "PATCH" || it.path == "/abs/api/session/local" })
            repository.connect(endpoint, apiKey = "fixture-key", allowLanHttp = true)
            assertEquals(originalConnection, repository.state.value.connection!!.id)
            assertEquals("fixture-library", repository.state.value.connection!!.libraryId)
            assertEquals(dirty, repository.state.value.pending.single())
            val resumed = repository.preparePlayback(imported)
            assertEquals(imported.id, resumed.id)
            assertEquals(18_000L, resumed.positionMs)
        } finally { app.library.dao.clearProgress(imported.id); app.library.dao.removeBook(imported) }
    }

    @Test fun queuedUploadCompletesAfterLeavingScreenAndPublishesNotification() = withFixture(empty = true, useAppRepository = true) { app, repository, requests ->
        repository.connect("http://10.0.2.2:39451/abs/", apiKey = "fixture-key", allowLanHttp = true)
        val target = repository.libraries().single()
        val original = File(app.cacheDir, "background-upload-fixture.m4a")
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open("fidelity/aac-lc-44100.m4a").use { it.readBytes() }
        original.writeBytes(bytes)
        val local = Book(title = "Background upload fixture", tracks = listOf(AudioTrack(original.toURI().toString(), original.name, sizeBytes = bytes.size.toLong())))
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        uploadBarrier = entered to release
        var jobId: String? = null
        try {
            jobId = repository.enqueueUpload(local, target, "fixture-folder", app.transfers)
            assertTrue(withContext(Dispatchers.IO) { entered.await(15, TimeUnit.SECONDS) })
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_HOME)
            withTimeout(10_000) {
                while (app.getSystemService(android.app.NotificationManager::class.java).activeNotifications.none {
                    it.notification.extras.getString(android.app.Notification.EXTRA_TITLE).orEmpty().contains("upload", ignoreCase = true) ||
                    it.notification.extras.getString(android.app.Notification.EXTRA_TEXT).orEmpty().contains("upload", ignoreCase = true)
                }) delay(100)
            }
            release.countDown()
            withTimeout(15_000) { while (app.transfers.jobs.value.first { it.id == jobId }.state !in TransferStates.terminal) delay(100) }
            assertEquals(TransferStates.READY, app.transfers.jobs.value.first { it.id == jobId }.state)
            assertEquals("accepted", repository.uploadReceipt(local.id)?.status)
            assertEquals("accepted", AudiobookshelfRepository(app, app.library).uploadReceipt(local.id)?.status)
            assertEquals(1, requests.count { it.path == "/abs/api/upload" && it.method == "POST" })
            assertArrayEquals(bytes, original.readBytes())
            assertTrue(runCatching { repository.enqueueUpload(local, target, "fixture-folder", app.transfers) }.isFailure)
        } finally { release.countDown(); uploadBarrier = null; jobId?.let(app.transfers::cancel); original.delete() }
    }

    @Test fun notificationCancelStopsThrottledUploadResponseAndKeepsUncertainReceiptAfterRecreation() = withFixture(empty = true, useAppRepository = true) { app, repository, requests ->
        repository.connect("http://10.0.2.2:39451/abs/", apiKey = "fixture-key", allowLanHttp = true)
        val target = repository.libraries().single()
        val original = File(app.cacheDir, "notification-cancel-upload-fixture.m4a")
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open("fidelity/aac-lc-44100.m4a").use { it.readBytes() }
        original.writeBytes(bytes)
        val local = Book(title = "Notification cancel upload fixture", tracks = listOf(AudioTrack(original.toURI().toString(), original.name, sizeBytes = bytes.size.toLong())))
        throttleUploadResponse = true
        var jobId: String? = null
        try {
            jobId = repository.enqueueUpload(local, target, "fixture-folder", app.transfers)
            withTimeout(15_000) { while (requests.none { it.path == "/abs/api/upload" && it.method == "POST" }) delay(50) }
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_HOME)
            var cancel: android.app.PendingIntent? = null
            withTimeout(10_000) {
                while (cancel == null) {
                    cancel = app.getSystemService(android.app.NotificationManager::class.java).activeNotifications
                        .firstOrNull { it.notification.extras.getString(android.app.Notification.EXTRA_TITLE) == local.title }
                        ?.notification?.actions?.firstOrNull { it.title.toString() == "Cancel" }?.actionIntent
                    if (cancel == null) delay(50)
                }
            }
            requireNotNull(cancel).send() // Exercise the notification's real service PendingIntent.
            withTimeout(3_000) { while (app.transfers.jobs.value.first { it.id == jobId }.state != TransferStates.CANCELLED) delay(50) }
            assertEquals("uncertain", repository.uploadReceipt(local.id)?.status)
            assertArrayEquals(bytes, original.readBytes())
            val launch = requireNotNull(app.packageManager.getLaunchIntentForPackage(app.packageName)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            app.startActivity(launch)
            compose.activityRule.scenario.recreate()
            val recreated = AudiobookshelfRepository(app, app.library)
            assertEquals("uncertain", recreated.uploadReceipt(local.id)?.status)
            assertTrue(runCatching { recreated.enqueueUpload(local, target, "fixture-folder", app.transfers) }.isFailure)
            assertEquals(1, requests.count { it.path == "/abs/api/upload" && it.method == "POST" })
        } finally { throttleUploadResponse = false; jobId?.let(app.transfers::cancel); original.delete() }
    }

    @Test fun acceptedUploadReceiptBlocksDuplicatePostAndPreservesOriginal() = withFixture(empty = true) { app, repository, requests ->
        repository.connect("http://10.0.2.2:39451/abs/", apiKey = "fixture-key", allowLanHttp = true)
        val target = repository.libraries().single()
        val original = File(app.cacheDir, "abs-upload-fixture.m4a")
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open("fidelity/aac-lc-44100.m4a").use { it.readBytes() }
        original.writeBytes(bytes)
        val local = Book(title = "Unique fixture upload", tracks = listOf(AudioTrack(original.toURI().toString(), original.name, sizeBytes = bytes.size.toLong())))
        try {
            repository.upload(local, target, "fixture-folder")
            assertEquals("accepted", repository.state.value.uploads.single().status)
            assertTrue(runCatching { repository.upload(local, target, "fixture-folder") }.isFailure)
            assertEquals(1, requests.count { it.path == "/abs/api/upload" && it.method == "POST" })
            assertArrayEquals(bytes, original.readBytes())
            assertTrue(AudiobookshelfRepository(app, app.library).state.value.uploads.any { it.bookId == local.id && it.status == "accepted" })
            secondLibrary = true
            val other = repository.libraries().single { it.id == "second-library" }
            assertTrue(runCatching { repository.upload(local, other, "second-folder") }.isFailure)
            assertEquals(setOf("fixture-library"), repository.state.value.uploads.map { it.libraryId }.toSet())
            assertTrue(runCatching { repository.upload(local, target, "fixture-folder") }.isFailure)
            assertEquals(1, requests.count { it.path == "/abs/api/upload" && it.method == "POST" })
            val activity = compose.activity
            InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.setContent { AudiobookshelfConnectionScreen(repository, onPlay = {}, onDownload = {}) } }
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(4)
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Unique fixture upload: files accepted; waiting for server scanning").fetchSemanticsNodes().size == 1 }
        } finally { original.delete() }
    }

    @Test fun lostWriteResponseRemainsDurableAndNeverBlindlyRetries() = withFixture(empty = false) { app, repository, requests ->
        repository.connect("http://10.0.2.2:39451/abs/", apiKey = "fixture-key", allowLanHttp = true)
        repository.selectLibrary(repository.libraries().single())
        val imported = repository.importItem(repository.browse().items.single())
        try {
            remoteSeconds = 5.0
            repository.preparePlayback(imported)
            repository.recordProgress(imported.id, 0, 12_000, intent = "seek")
            loseWriteResponse = true
            assertTrue(runCatching { repository.syncNow() }.isFailure)
            assertTrue(repository.state.value.pending.single().uncertain)
            val restarted = AudiobookshelfRepository(app, app.library)
            assertTrue(restarted.state.value.pending.single().uncertain)
            restarted.syncNow()
            assertNotNull(restarted.state.value.pending.single().conflict)
            assertEquals(1, requests.count { it.method == "PATCH" })
        } finally { app.library.dao.removeBook(imported) }
    }

    @Volatile private var loseWriteResponse = false
    @Volatile private var remoteSeconds: Double? = null
    @Test fun switchingAccountDuringTrackMetadataNeverOpensMediaWithReplacementAccount() = withFixture(empty = false) { app, repository, requests ->
        repository.connect("http://10.0.2.2:39451/abs/", apiKey = "fixture-key", allowLanHttp = true)
        repository.selectLibrary(repository.libraries().single())
        val book = repository.importItem(repository.browse().items.single())
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        itemBarrier = entered to release
        try {
            val opened = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.currentCoroutineContext()).async(Dispatchers.IO) { runCatching { repository.openTrack(book.id, 0, null).use { } } }
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
            repository.connect("http://10.0.2.2:39451/abs/", apiKey = "fixture-key-b", allowLanHttp = true)
            release.countDown()
            assertTrue(withTimeout(5_000) { opened.await() }.isFailure)
            assertFalse(requests.any { it.path.orEmpty().startsWith("/abs/audio/") })
        } finally { release.countDown(); itemBarrier = null; app.library.dao.removeBook(book) }
    }

    @Test fun switchingAccountDuringTrackOpenRejectsOldResponseWithoutUsingNewCredentials() = withFixture(empty = false) { app, repository, requests ->
        repository.connect("http://10.0.2.2:39451/abs/", apiKey = "fixture-key", allowLanHttp = true)
        repository.selectLibrary(repository.libraries().single())
        val book = repository.importItem(repository.browse().items.single())
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        audioBarrier = entered to release
        try {
            val opened = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.currentCoroutineContext()).async(Dispatchers.IO) { runCatching { repository.openTrack(book.id, 0, null).use { } } }
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
            repository.connect("http://10.0.2.2:39451/abs/", apiKey = "fixture-key-b", allowLanHttp = true)
            release.countDown()
            assertTrue(withTimeout(5_000) { opened.await() }.isFailure)
            assertTrue(requests.filter { it.path.orEmpty().startsWith("/abs/audio/") }.all { it.getHeader("Authorization") == "Bearer fixture-key" })
        } finally { release.countDown(); audioBarrier = null; app.library.dao.removeBook(book) }
    }

    @Test fun httpConsentRequiresNewConfirmationAfterEditingEndpoint() = withFixture(empty = true) { _, repository, _ ->
        val activity = compose.activity
        InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.setContent { AudiobookshelfConnectionScreen(repository, onPlay = {}, onDownload = {}) } }
        compose.onNodeWithText("Server URL").performTextReplacement("http://10.0.2.2:39451/abs/")
        compose.onNode(isToggleable()).performClick().assertIsOn()
        compose.onNodeWithText("Server URL").performTextReplacement("http://10.0.2.3:39451/abs/")
        compose.onNode(isToggleable()).assertIsOff()
    }

    @Test fun persistedUploadReceiptOffersServerInsteadOfRetryAndAccountSwitchResetsAction() = withFixture(empty = true) { app, repository, _ ->
        repository.connect("http://10.0.2.2:39451/abs/", apiKey = "fixture-key", allowLanHttp = true)
        repository.selectLibrary(repository.libraries().single())
        val connection = repository.state.value.connection!!
        val book = Book(title = "Receipt UI fixture", tracks = listOf(AudioTrack("content://fixture/audio", "Audio.mp3")))
        AudiobookshelfStore(app).let { store -> store.write(store.read().copy(uploads = listOf(AudiobookshelfUploadReceipt(
            connection.id, connection.accountId, "fixture-library", book.id, book.title, "uncertain")))) }
        val restarted = AudiobookshelfRepository(app, app.library)
        val activity = compose.activity
        InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.setContent { AudiobookshelfUploadAction(restarted, book) } }
        compose.onNodeWithText("Check upload · Open on server").assertIsDisplayed()
        compose.onNodeWithText("Send to Audiobookshelf").assertDoesNotExist()
        compose.onNodeWithText("Retry").assertDoesNotExist()
        assertTrue(runCatching { restarted.enqueueUpload(book, repository.libraries().single(), "fixture-folder", app.transfers) }.isFailure)
        restarted.connect("http://10.0.2.2:39451/abs/", apiKey = "fixture-key-b", allowLanHttp = true)
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Send to Audiobookshelf").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Send to Audiobookshelf").assertIsDisplayed()
    }

    @Test fun switchingAccountDuringArtworkMetadataDoesNotFetchUsingReplacementCredentials() = withFixture(empty = false) { _, repository, requests ->
        repository.connect("http://10.0.2.2:39451/abs/", apiKey = "fixture-key", allowLanHttp = true)
        val connection = repository.state.value.connection!!
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        itemBarrier = entered to release
        try {
            val reference = "abs-cover://${connection.id}/${connection.accountId}/fixture-library/cover-item"
            val fetched = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.currentCoroutineContext()).async(Dispatchers.IO) { runCatching { repository.resolveCoverReference(reference) } }
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
            repository.connect("http://10.0.2.2:39451/abs/", apiKey = "fixture-key-b", allowLanHttp = true)
            release.countDown()
            withTimeout(5_000) { fetched.await() }
            assertFalse(requests.any { it.path.orEmpty().substringBefore('?').endsWith("/cover") })
            assertTrue(requests.filter { it.path.orEmpty().substringBefore('?') == "/abs/api/items/cover-item" }
                .all { it.getHeader("Authorization") == "Bearer fixture-key" })
        } finally { release.countDown(); itemBarrier = null }
    }

    @Volatile private var throttleUploadResponse = false
    @Volatile private var uploadBarrier: Pair<CountDownLatch, CountDownLatch>? = null
    @Volatile private var secondLibrary = false
    @Volatile private var itemBarrier: Pair<CountDownLatch, CountDownLatch>? = null
    @Volatile private var audioBarrier: Pair<CountDownLatch, CountDownLatch>? = null
    private lateinit var server: MockWebServer
    private fun withFixture(empty: Boolean, useAppRepository: Boolean = false, body: suspend (AudiobookApp, AudiobookshelfRepository, List<RecordedRequest>) -> Unit) = runBlocking {
        val app = compose.activity.application as AudiobookApp
        check(app.packageName == "app.mybooks.redesignqa") { "Only the isolated QA package may run this fixture" }
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        remoteSeconds = null
        loseWriteResponse = false
        itemBarrier = null; audioBarrier = null; secondLibrary = false; throttleUploadResponse = false
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val path = request.path.orEmpty().substringBefore('?')
                if (path in setOf("/abs/api/items/fixture-item", "/abs/api/items/cover-item")) itemBarrier?.let { (entered, release) -> entered.countDown(); release.await(5, TimeUnit.SECONDS) }
                if (path == "/abs/audio/fixture.m4a") {
                    audioBarrier?.let { (entered, release) -> entered.countDown(); release.await(5, TimeUnit.SECONDS) }
                    val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open("fidelity/aac-lc-44100.m4a").use { it.readBytes() }
                    val start = request.getHeader("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                    if (start >= bytes.size) return MockResponse().setResponseCode(416)
                    return MockResponse().setResponseCode(if (start > 0) 206 else 200)
                        .setHeader("Content-Type", "audio/mp4")
                        .setHeader("Content-Range", "bytes $start-${bytes.lastIndex}/${bytes.size}")
                        .setBody(Buffer().write(bytes, start, bytes.size - start)).setBodyDelay(1, java.util.concurrent.TimeUnit.SECONDS)
                }
                if (path == "/abs/api/me/progress/fixture-item") {
                    if (request.method == "PATCH") {
                        remoteSeconds = JSONObject(request.body.readUtf8()).getDouble("currentTime")
                        if (loseWriteResponse) { loseWriteResponse = false; return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
                        return MockResponse().setResponseCode(200).setBody("{}")
                    }
                    val seconds = remoteSeconds ?: return MockResponse().setResponseCode(404)
                    return MockResponse().setHeader("Content-Type", "application/json")
                        .setBody("""{"libraryItemId":"fixture-item","currentTime":$seconds,"duration":60,"isFinished":false,"lastUpdate":${(seconds * 1000).toLong()}}""")
                }
                if (path == "/abs/api/upload" && throttleUploadResponse) {
                    return MockResponse().setHeader("Content-Type", "application/json")
                        .setBody("""{"libraryItemId":"fixture-upload-item"}""")
                        .throttleBody(1, 2, TimeUnit.SECONDS)
                }
                val payload = when (path) {
                    "/abs/status" -> """{"isInit":true,"language":"en-us"}"""
                    "/abs/api/me" -> """{"id":"${if (request.getHeader("Authorization") == "Bearer fixture-key-b") "fixture-user-b" else "fixture-user"}","username":"Fixture listener","type":"user","permissions":{"download":true,"upload":true}}"""
                    "/abs/api/libraries" -> """{"libraries":[{"id":"fixture-library","name":"Fixture shelf","mediaType":"book","folders":[{"id":"fixture-folder","fullPath":"/fixture"}]}${if (secondLibrary) "," + SECOND_LIBRARY else ""}]}"""
                    "/abs/api/libraries/fixture-library/items" -> """{"results":[${if (empty) "" else ITEM}],"total":${if (empty) 0 else 1},"page":0,"limit":40}"""
                    "/abs/api/items/fixture-item" -> ITEM
                    "/abs/api/items/cover-item" -> ITEM.replace("fixture-item", "cover-item")
                    "/abs/api/libraries/second-library/items" -> """{"results":[],"total":0,"page":0,"limit":40}"""
                    "/abs/api/libraries/second-library/search" -> """{"book":[]}"""
                    "/abs/api/libraries/fixture-library/search" -> """{"book":[]}"""
                    "/abs/api/upload" -> { uploadBarrier?.let { (entered, release) -> entered.countDown(); release.await(20, TimeUnit.SECONDS) }; "{}" }
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setHeader("Content-Type", "application/json").setBody(payload)
            }
        }
        // Host adb forward tcp:39451 tcp:39451 routes the gateway back to this fixture.
        server.start(InetAddress.getByName("0.0.0.0"), 39451)
        val store = AudiobookshelfStore(app)
        val previous = store.read()
        store.write(AudiobookshelfState())
        val repository = if (useAppRepository) app.audiobookshelf else AudiobookshelfRepository(app, app.library)
        try { body(app, repository, requests) }
        finally {
            repository.disconnect()
            store.write(previous)
            runCatching { server.shutdown() }
        }
    }

    companion object {
        private const val SECOND_LIBRARY = """{"id":"second-library","name":"Second shelf","mediaType":"book","folders":[{"id":"second-folder","fullPath":"/second"}]}"""
        private const val ITEM = """{"id":"fixture-item","libraryId":"fixture-library","media":{"metadata":{"title":"Fixture voyage","authorName":"Fixture author","narratorName":"Fixture narrator","description":"Deterministic local audiobook"},"duration":60,"size":2048,"tracks":[{"index":1,"ino":"fixture-track","title":"Chapter one","contentUrl":"/abs/audio/fixture.m4a","duration":60,"startOffset":0,"mimeType":"audio/mp4"}],"chapters":[{"id":1,"title":"Chapter one","start":0,"end":60}]}}"""
    }
}
