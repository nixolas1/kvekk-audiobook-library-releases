package app.mybooks.sources.downpour

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.Book
import app.mybooks.data.hasAudio
import app.mybooks.downloads.*
import app.mybooks.playback.AudioService
import app.mybooks.playback.PlaybackConnection
import app.mybooks.sources.CatalogBook
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Full core queue/publication/playback with generated sine-wave audio and constructed export authority. No provider media/account. */
class DownpourOwnedDownloadTest {
    @Test fun failedFixtureTransferRequiresFreshCheckThenDownloadsAttachesAndPlaysLocally() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val root = File(app.cacheDir, "downpour-owned-${UUID.randomUUID()}").apply { mkdirs() }
        val out = File(root, "published").apply { mkdirs() }
        val bytes = instrumentation.context.assets.open("downpour/generated-tone.mp3").use { it.readBytes() }
        var now = 1000L
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val fail = request.header("Range") != "bytes=0-0" && request.url.queryParameter("attempt") == "1"
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (fail) 503 else 200).message(if (fail) "Unavailable" else "OK")
                .header("Content-Type", if (fail) "text/plain" else "audio/mpeg").header("Content-Length", if (fail) "0" else bytes.size.toString())
                .body((if (fail) byteArrayOf() else bytes).toResponseBody()).build()
        }.build()
        val repository = DownpourDownloads(app.library, { now }, client)
        val edition = CatalogBook("downpour", "book-qa-owned-pipeline", "Sample · Owned download pipeline", "Sample Author")
        val original = Book(title = edition.title, author = edition.author, description = "Existing listener metadata",
            sourceId = "org.openlibrary.metadata", sourceBookId = "OL-fixture-owned-pipeline", positionMs = 250)
        val targetId = app.library.add(original)
        val book = requireNotNull(app.library.dao.book(targetId))
        val publisher = object : AssetPublisher {
            override fun checkWritable(destination: String): String? = null
            override fun publish(destination: String, bookDir: String, src: File, name: String, mime: String,
                onCreated: (String) -> Unit, onProgress: (Long) -> Unit, checkActive: () -> Unit): DownloadedAudio {
                checkActive()
                val file = File(out, name)
                onCreated(Uri.fromFile(file).toString())
                src.copyTo(file, overwrite = false)
                onProgress(file.length())
                return DownloadedAudio(Uri.fromFile(file).toString(), name, mime, sizeBytes = file.length())
            }
            override fun deleteCreated(uri: String) { File(Uri.parse(uri).path!!).takeIf { it.parentFile == out }?.delete() }
        }
        val transfers = DownloadCoordinator(destination = { out.absolutePath },
            onComplete = { job, assets -> repository.attachDownloaded(job.source.substringAfter(':'), assets, job.id) },
            root = File(root, "queue"), publisher = publisher,
            http = HttpDownloader(client, maxAttempts = 1, backoffMs = { 0 }, spaceReserve = 0),
            validate = UrlRules::problem, startService = {}, torrentFactory = { error("No torrents") }, streamFactory = { error("No streams") },
            httpFilesResolver = { repository.resolveFiles(it.substringAfter(':')) })
        var connection: PlaybackConnection? = null
        var controller: MediaController? = null
        fun verifyExport() {
            val session = repository.access.beginSession()
            repository.access.observe(session, edition, DownpourAccessStore.LIBRARY_URL,
                "<section class='shopify-section--my-library'><div class='bookshelf-data-container'><product-item><a href='/products/${edition.id}'>Sample edition</a><span data-format='audiobook'>Audiobook</span><button>Download</button></product-item></div></section>")
        }
        suspend fun await(id: String, state: String) = withTimeout(15_000) {
            while (transfers.jobs.value.none { it.id == id && it.state == state }) delay(25)
        }
        try {
            verifyExport()
            val failed = repository.acquirePurchasedFile(edition, book, "https://downpour.com/downloads/full-fixture.mp3?attempt=1", transfers)
            await(failed, TransferStates.FAILED)
            assertFalse(app.library.dao.book(book.id)!!.hasAudio)
            now += DownpourAccessStore.MAX_AGE_MS + 1
            try { repository.providePurchasedFile(book.id, "https://downpour.com/downloads/full-fixture.mp3?attempt=2", edition); fail("Expired check authorized retry") }
            catch (_: IllegalStateException) { }
            verifyExport()
            val completed = repository.acquirePurchasedFile(edition, book, "https://downpour.com/downloads/full-fixture.mp3?attempt=2", transfers)
            await(completed, TransferStates.READY)
            val saved = app.library.dao.book(book.id)!!
            assertEquals(book.id, saved.id)
            assertEquals(completed, saved.acquisitionId)
            assertEquals(original.sourceId, saved.sourceId)
            assertEquals(original.sourceBookId, saved.sourceBookId)
            assertEquals(original.description, saved.description)
            assertEquals(original.positionMs, saved.positionMs)
            assertEquals("downpour", saved.acquisitionSourceId)
            assertEquals(1, saved.tracks.size)
            assertArrayEquals(bytes, File(Uri.parse(saved.tracks.single().uri).path!!).readBytes())
            val future = withContext(Dispatchers.Main) { MediaController.Builder(app, SessionToken(app, ComponentName(app, AudioService::class.java))).buildAsync() }
            controller = withContext(Dispatchers.IO) { future.get(15, TimeUnit.SECONDS) }
            withContext(Dispatchers.Main) { connection = PlaybackConnection(app).also { it.play(saved) } }
            withTimeout(15_000) { while (!withContext(Dispatchers.Main) { controller!!.mediaItemCount > 0 && controller!!.duration > 0 }) delay(25) }
            withContext(Dispatchers.Main) { controller!!.setPlaybackSpeed(1f); controller!!.seekTo(0); controller!!.play() }
            withTimeout(10_000) { while (!withContext(Dispatchers.Main) { controller!!.isPlaying && controller!!.currentPosition in 100..800 }) delay(10) }
            val first = withContext(Dispatchers.Main) { controller!!.currentPosition }
            val last = withTimeout(10_000) {
                var position = first
                while (position <= first + 100) { delay(25); position = withContext(Dispatchers.Main) { controller!!.currentPosition } }
                withContext(Dispatchers.Main) { controller!!.pause() }
                position
            }
            assertTrue("Actual local Media3 position advances: $first -> $last", last > first + 100)
        } finally {
            transfers.shutdown()
            withContext(Dispatchers.Main) { connection?.stop(); connection?.release(); controller?.release() }
            app.stopService(Intent(app, AudioService::class.java))
            app.library.dao.book(book.id)?.let { app.library.dao.removeBook(it) }
            root.deleteRecursively()
        }
    }
}
