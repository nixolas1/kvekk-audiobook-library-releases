package app.mybooks

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.downloads.HttpDownloader
import app.mybooks.downloads.HttpSetEngine
import app.mybooks.playback.PlaybackConnection
import app.mybooks.sources.audiobookshelf.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin

/** Explicit opt-in; runtime config is staged privately, never committed or logged. Creates only synthetic audio. */
class AudiobookshelfLiveTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun syntheticRecordingRoundTrip() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveAbs") == "yes")
        val app = compose.activity.application as AudiobookApp
        check(app.packageName == "app.mybooks.redesignqa") { "Live checks require isolated QA" }
        val config = JSONObject(File(app.filesDir, "abs-live-config.json").readText())
        val repository = app.audiobookshelf
        val evidence = JSONObject().put("fixtureTitle", "MyAudiobooks QA synthetic ${System.currentTimeMillis()}")
        val report = File(app.filesDir, "abs-live-report.json")
        fun mark(stage: String) { evidence.put("stage", stage); report.writeText(evidence.toString()) }
        val directory = File(app.cacheDir, "abs-live-synthetic").apply { mkdirs() }
        var connection: PlaybackConnection? = null
        var offline: ExoPlayer? = null
        var imported: Book? = null
        try {
            repository.connect(config.getString("endpoint"), apiKey = config.getString("apiKey"), allowLanHttp = true)
            evidence.put("serverStatus", repository.client().status().toString())
            val target = repository.libraries().single { it.id == config.getString("libraryId") }
            check(target.folders.any { it.id == config.getString("folderId") }) { "Authorized upload folder unavailable" }
            repository.selectLibrary(target)
            val baseline = repository.browse()
            evidence.put("baselineIds", JSONArray(baseline.items.map { it.id }))
            evidence.put("baselineTotal", baseline.total)
            mark("authenticated-baseline")
            val title = evidence.getString("fixtureTitle")
            val originals = (1..2).map { index -> File(directory, "Original synthetic track $index.wav").also { writeTone(it, 12, 220.0 + index * 55) } }
            val originalHashes = originals.map { sha256(it) }
            val local = Book(title = title, author = "My Audiobooks synthetic QA", tracks = originals.map { AudioTrack(it.toURI().toString(), it.name, 12_000, sizeBytes = it.length()) })
            repository.upload(local, target, config.getString("folderId"))
            check(originalHashes == originals.map { sha256(it) }) { "Upload changed original audio" }
            mark("upload-accepted")
            val item = withTimeout(120_000) {
                while (true) {
                    val results = repository.browse().items.filter { it.title == title }
                    if (results.size == 1) return@withTimeout repository.client().item(results.single().id)
                    check(results.size <= 1) { "Synthetic upload produced duplicate recording identities" }
                    delay(1000)
                }
                error("unreachable")
            }
            check(item.id !in baseline.items.map { it.id }) { "Synthetic item preexisted test" }
            evidence.put("createdItemId", item.id).put("createdLibraryId", item.libraryId)
            evidence.put("scannedTracks", item.tracks.size).put("scannedChapters", item.chapters.size)
                .put("scannedDurationSeconds", item.durationSeconds)
            mark("server-scan-complete")
            check(item.tracks.size == 2 && item.durationSeconds in 23.0..25.0) { "Scanned audio does not match two original tracks" }
            imported = repository.importItem(item)
            val book = imported!!
            evidence.put("localBookId", book.id)
            withContext(Dispatchers.Main) { connection = PlaybackConnection(app).also { it.play(book) } }
            withTimeout(25_000) {
                while (repository.state.value.pending.none { it.bookId == book.id && it.listenedMs > 0 }) {
                    check(connection!!.state.value.error == null) { "Live authenticated playback failed" }
                    delay(100)
                }
            }
            withContext(Dispatchers.Main) { connection!!.pause() }
            check(repository.state.value.pending.single { it.bookId == book.id }.listenedMs > 0) { "No actual-output listening captured" }
            mark("direct-output-confirmed")
            val actualListening = repository.state.value.pending.single { it.bookId == book.id }
            repository.syncNow()
            check(repository.state.value.pending.none { it.bookId == book.id }) { "Actual listening sync not confirmed" }
            val serverSessions = repository.client().openMedia("api/me/listening-sessions").use { JSONObject(it.body!!.string()).getJSONArray("sessions") }
            val observed = (0 until serverSessions.length()).map { serverSessions.getJSONObject(it) }
                .single { it.getString("id") == actualListening.sessionId && it.getString("libraryItemId") == item.id }
            check(observed.getLong("startedAt") == actualListening.startedAt && observed.getLong("updatedAt") == actualListening.updatedAt) { "Server session event timestamps differ from recorded output" }
            check(kotlin.math.abs(observed.getDouble("startTime") * 1000 - actualListening.startPositionMs!!) < 2) { "Server session start position was inferred incorrectly" }
            check(observed.getJSONObject("deviceInfo").getString("deviceId") == repository.deviceId) { "Server did not retain stable install device identity" }
            check(kotlin.math.abs(observed.getDouble("timeListening") * 1000 - actualListening.listenedMs) < 2) { "Server listening time differs from actual output interval" }
            evidence.put("sessionTimingAndStableDeviceConfirmed", true).put("ownedSessionId", actualListening.sessionId)
                .put("ownedDeviceRecordId", observed.getJSONObject("deviceInfo").optString("id"))
            check(repository.client().progress(item.id)!!.currentTimeSeconds > 0) { "Server did not receive actual listening" }
            mark("listening-phone-to-server")
            repository.client().updateProgress(item.id, AudiobookshelfProgressUpdate(currentTimeSeconds = 7.0, durationSeconds = item.durationSeconds, isFinished = false))
            val pulled = repository.preparePlayback(app.library.dao.book(book.id)!!)
            check(pulled.trackIndex == 0 && pulled.positionMs in 6900..7100) { "Server progress not applied at idle resume" }
            mark("server-to-phone-resume")
            app.library.dao.progress(book.id, 0, 10_000, System.currentTimeMillis())
            repository.recordProgress(book.id, 0, 10_000, intent = "seek")
            repository.client().updateProgress(item.id, AudiobookshelfProgressUpdate(currentTimeSeconds = 3.0))
            repository.syncNow()
            check(repository.state.value.pending.single { it.bookId == book.id }.conflict != null) { "Competing server progress did not surface conflict" }
            check(app.library.dao.book(book.id)!!.positionMs == 10_000L) { "Conflict overwrote local position" }
            repository.resolveConflict(book.id, usePhone = true)
            repository.syncNow()
            check(repository.state.value.pending.none { it.bookId == book.id }) { "Phone choice remains unsynchronized" }
            check(repository.client().progress(item.id)!!.currentTimeSeconds in 9.9..10.1) { "Phone choice not confirmed by server" }
            mark("explicit-conflict-resolved")
            val staging = File(directory, "download")
            val files = HttpSetEngine(HttpDownloader(allowCleartext = true)).download(resolveAudiobookshelfFiles(repository, book.id), staging, {}, { _, _ -> })
            check(files.size == 2) { "Offline download incomplete" }
            repository.acceptDownloaded(book.id, files.mapIndexed { index, file -> AudioTrack(File(staging, file.path).toURI().toString(), file.name,
                durationMs = (item.tracks.sortedBy { it.index }[index].durationSeconds * 1000).toLong(), managed = true, sizeBytes = file.bytes) })
            val attached = app.library.dao.book(book.id)!!
            check(attached.id == book.id && attached.positionMs == 10_000L) { "Download changed recording identity or progress" }
            check(files.indices.all { sha256(File(staging, files[it].path)) == originalHashes[it] }) { "Downloaded bytes differ from originals" }
            mark("download-same-book-confirmed")
            withContext(Dispatchers.Main) { connection!!.stop(); connection!!.release(); connection = null }
            repository.disconnect()
            withContext(Dispatchers.Main) { offline = ExoPlayer.Builder(app).build().apply { setMediaItems(attached.tracks.map { MediaItem.fromUri(it.uri) }); prepare(); play() } }
            withTimeout(15_000) {
                while (withContext(Dispatchers.Main) { check(offline!!.playerError == null) { "Disconnected local playback failed" }; offline!!.currentPosition < 700 }) delay(100)
            }
            mark("complete-disconnected-offline-playback")
            evidence.put("success", true); report.writeText(evidence.toString())
        } catch (failure: Throwable) {
            evidence.put("success", false).put("failureType", failure.javaClass.simpleName)
            report.writeText(evidence.toString())
            throw failure
        } finally {
            withContext(Dispatchers.Main) { offline?.release(); connection?.stop(); connection?.release() }
            runCatching { repository.disconnect() }
            imported?.let { app.library.dao.clearProgress(it.id); app.library.dao.removeBook(it) }
            directory.deleteRecursively()
            File(app.filesDir, "abs-live-config.json").delete()
        }
    }

    private fun sha256(file: File) = java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    private fun writeTone(file: File, seconds: Int, frequency: Double) {
        val rate = 22050; val count = rate * seconds; val bytes = count * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(bytes + 36); put("WAVEfmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
            putInt(rate); putInt(rate * 2); putShort(2); putShort(16); put("data".toByteArray()); putInt(bytes)
        }.array()
        FileOutputStream(file).use { output ->
            output.write(header)
            val audio = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN)
            for (sample in 0 until count) audio.putShort((sin(sample * 2 * Math.PI * frequency / rate) * 1200).toInt().toShort())
            output.write(audio.array())
        }
    }
}
