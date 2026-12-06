package app.mybooks.sources.libro

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.Book
import app.mybooks.downloads.*
import app.mybooks.playback.AudioService
import app.mybooks.playback.PlaybackConnection
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Synthetic exact ownership and AAC audio, actual native queue and local Media3 playback. */
class LibroOwnedDownloadTest {
    @Test fun ownedM4bQueuesAttachesPreservesTargetAndPlaysLocally() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as AudiobookApp
        check(app.packageName == "app.mybooks.redesignqa")
        val root = File(app.cacheDir, "libro-owned-${UUID.randomUUID()}").apply { mkdirs() }
        val out = File(root, "published").apply { mkdirs() }
        val bytes = instrumentation.context.assets.open("libro/generated-tone.m4b").use { it.readBytes() }
        var libraryRequests = 0
        var deliveryRequests = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val accountRequest = request.url.host == "libro.fm"
            val body = when {
                request.url.encodedPath == "/api/v10/library" -> {
                    libraryRequests++
                    """{"audiobooks":[{"isbn":"9781501977824","title":"Sample recording","authors":["Sample Author"],"audiobook_info":{"duration":5}}],"next_page":null}""".toByteArray()
                }
                accountRequest -> {
                    deliveryRequests++
                    """{"m4b_url":"https://cdn.libro.fm/synthetic.m4b?signature=fixture-$deliveryRequests"}""".toByteArray()
                }
                else -> { assertNull(request.header("Authorization")); bytes }
            }
            if (accountRequest) assertEquals("Bearer synthetic-token", request.header("Authorization"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .header("Content-Type", if (accountRequest) "application/json" else "audio/mp4")
                .header("Content-Length", body.size.toString()).body(body.toResponseBody()).build()
        }.build()
        val secrets = object : SecretStore {
            override fun read(key: String) = "synthetic-token"
            override fun write(key: String, value: String) = Unit
            override fun delete(key: String) = Unit
        }
        val account = LibroAccount(secrets, client)
        val original = Book(id = "libro-pipeline-${UUID.randomUUID()}", title = "Sample · Existing saved title", author = "Existing author",
            description = "Preserved metadata", sourceId = "org.openlibrary.metadata", sourceBookId = "OL-synthetic", positionMs = 250)
        app.library.dao.save(original)
        lateinit var repository: LibroLibraryRepository
        lateinit var transfers: DownloadCoordinator
        val publisher = object : AssetPublisher {
            override fun checkWritable(destination: String): String? = null
            override fun publish(destination: String, bookDir: String, src: File, name: String, mime: String,
                onCreated: (String) -> Unit, onProgress: (Long) -> Unit, checkActive: () -> Unit): DownloadedAudio {
                checkActive()
                val file = File(out, name)
                onCreated(Uri.fromFile(file).toString())
                src.copyTo(file, overwrite = false); onProgress(file.length())
                return DownloadedAudio(Uri.fromFile(file).toString(), name, mime, sizeBytes = file.length())
            }
            override fun deleteCreated(uri: String) { File(Uri.parse(uri).path!!).takeIf { it.parentFile == out }?.delete() }
        }
        repository = LibroLibraryRepository(app, app.library, account, app.preferences) { transfers }
        transfers = DownloadCoordinator(destination = { out.absolutePath },
            onComplete = { job, assets -> repository.attachDownloaded(job.source.substringAfter(':'), assets, job.id) },
            root = File(root, "queue"), publisher = publisher,
            http = HttpDownloader(client, maxAttempts = 1, backoffMs = { 0 }, spaceReserve = 0),
            validate = UrlRules::problem, startService = {}, torrentFactory = { error("No torrents") }, streamFactory = { error("No streams") },
            httpFilesResolver = { locator -> repository.resolveFiles(locator.substringAfter(':')).map { HttpFileInput(it.url, it.name, it.expectedBytes, it.sha256, it.sequence, LibroTransferTransport(client), it.stableIdentity) } })
        var connection: PlaybackConnection? = null
        var controller: MediaController? = null
        try {
            val offer = CatalogBook("librofm", "9781501977824", "Provider title", "Provider Author")
            try { repository.acquire(offer.copy(id = "9781501977825"), original); fail("A different ISBN must not grant access") }
            catch (_: IllegalStateException) { }
            assertEquals(original, app.library.dao.book(original.id))
            val job = repository.acquire(offer, original)
            withTimeout(20_000) { while (transfers.jobs.value.none { it.id == job && it.state in setOf(TransferStates.READY, TransferStates.FAILED) }) delay(25) }
            val completed = transfers.jobs.value.single { it.id == job }
            assertEquals(completed.error, TransferStates.READY, completed.state)
            assertTrue("Preflight and queue run recheck exact account ownership", libraryRequests >= 2)
            assertTrue("Queue resolves a fresh delivery link", deliveryRequests >= 2)
            val saved = requireNotNull(app.library.dao.book(original.id))
            assertEquals(original.title, saved.title); assertEquals(original.author, saved.author)
            assertEquals(original.description, saved.description); assertEquals(original.positionMs, saved.positionMs)
            assertEquals(original.sourceId, saved.sourceId); assertEquals(original.sourceBookId, saved.sourceBookId)
            assertEquals("librofm", saved.acquisitionSourceId); assertEquals(job, saved.acquisitionId)
            assertEquals(1, saved.tracks.size)
            assertArrayEquals(bytes, File(Uri.parse(saved.tracks.single().uri).path!!).readBytes())
            try { repository.acquire(offer, saved); fail("Existing audio must not be replaced") } catch (_: IllegalStateException) { }
            assertEquals(saved, app.library.dao.book(saved.id))
            val future = withContext(Dispatchers.Main) { MediaController.Builder(app, SessionToken(app, ComponentName(app, AudioService::class.java))).buildAsync() }
            controller = withContext(Dispatchers.IO) { future.get(15, TimeUnit.SECONDS) }
            withContext(Dispatchers.Main) { connection = PlaybackConnection(app).also { it.play(saved) } }
            withTimeout(15_000) { while (!withContext(Dispatchers.Main) { controller!!.mediaItemCount > 0 && controller!!.duration > 0 }) delay(25) }
            withContext(Dispatchers.Main) { controller!!.setPlaybackSpeed(1f); controller!!.seekTo(0); controller!!.play() }
            withTimeout(10_000) { while (!withContext(Dispatchers.Main) { controller!!.isPlaying && controller!!.currentPosition in 100..1000 }) delay(10) }
            val first = withContext(Dispatchers.Main) { controller!!.currentPosition }
            withTimeout(10_000) { while (withContext(Dispatchers.Main) { controller!!.currentPosition } <= first + 200) delay(25) }
            withContext(Dispatchers.Main) { assertTrue(controller!!.isPlaying); controller!!.pause() }
        } finally {
            transfers.shutdown()
            withContext(Dispatchers.Main) { connection?.stop(); connection?.release(); controller?.release() }
            app.stopService(Intent(app, AudioService::class.java))
            app.library.dao.book(original.id)?.let { app.library.dao.removeBook(it) }
            root.deleteRecursively()
        }
    }
}
