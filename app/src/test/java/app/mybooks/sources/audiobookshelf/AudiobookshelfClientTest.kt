package app.mybooks.sources.audiobookshelf

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

class AudiobookshelfClientTest {
    private fun fixture(block: (MockWebServer, AudiobookshelfUrlPolicy, OkHttpClient) -> Unit) {
        MockWebServer().use { server ->
            server.start()
            val policy = AudiobookshelfUrlPolicy("http://127.0.0.1:${server.port}/audiobookshelf/", true)
            val http = OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).build()
            block(server, policy, http)
        }
    }
    @Test fun uploadOnlyLinksExplicitItemIdentityAndReportsActualBytes() = fixture { server, policy, http -> runBlocking {
        val client = AudiobookshelfClient(policy, http, AudiobookshelfCredentials("key", apiKey = true))
        val files = listOf(AudiobookshelfUpload("book.mp3", "audio/mpeg", 3) { byteArrayOf(1, 2, 3).inputStream() })
        val progress = mutableListOf<Triple<Int, Long, Long>>()
        server.enqueue(MockResponse().setBody("""{"success":true,"id":"upload-batch"}"""))
        assertNull(client.upload("lib", "folder", "Book", files, onProgress = { file, bytes, total -> progress += Triple(file, bytes, total) }))
        assertEquals(Triple(0, 3L, 3L), progress.last())
        server.enqueue(MockResponse().setBody("""{"libraryItem":{"id":"real-item"}}"""))
        assertEquals("real-item", client.upload("lib", "folder", "Book", files))
    } }

    @Test fun cancellingAfterResponseHeadersCancelsTheThrottledBodyRead() = fixture { server, policy, http -> runBlocking {
        val headers = java.util.concurrent.CountDownLatch(1)
        val trackedHttp = http.newBuilder().eventListener(object : okhttp3.EventListener() {
            override fun responseHeadersEnd(call: okhttp3.Call, response: okhttp3.Response) { headers.countDown() }
        }).build()
        // QueueDispatcher.peek() also applies a queued response's throttle while reading the
        // multipart request. Dispatch only after that request is read, so only the response stalls.
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) =
                MockResponse().setBody("""{"libraryItemId":"server-item"}""")
                    .throttleBody(1, 2, java.util.concurrent.TimeUnit.SECONDS)
        }
        val client = AudiobookshelfClient(policy, trackedHttp, AudiobookshelfCredentials("fixture-key", apiKey = true))
        val task = launch(kotlinx.coroutines.Dispatchers.IO) { client.upload("lib", "folder", "Book", listOf(AudiobookshelfUpload("book.mp3", "audio/mpeg", 3) { byteArrayOf(1, 2, 3).inputStream() })) }
        assertTrue(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { headers.await(5, java.util.concurrent.TimeUnit.SECONDS) })
        task.cancel()
        kotlinx.coroutines.withTimeout(2_000) { task.join() }
        assertTrue(task.isCancelled)
        assertEquals(1, server.requestCount)
    } }

    @Test fun uncertainReceiptAndFileSnapshotSurviveSerialization() {
        val receipt = AudiobookshelfUploadReceipt("server", "account", "library", "book", "Book", "uncertain")
        val job = AudiobookshelfUploadJob(connectionId = "server", accountId = "account", libraryId = "library", libraryName = "MyAudiobooks", folderId = "folder",
            book = app.mybooks.data.Book(id = "book", title = "Book", author = "Author", tracks = listOf(app.mybooks.data.AudioTrack("content://audio/book", "book.mp3", sizeBytes = 100))))
        val original = AudiobookshelfState(uploads = listOf(receipt), uploadJobs = listOf(job))
        val persistedJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val encoded = persistedJson.encodeToString(AudiobookshelfState.serializer(), original)
        val restored = persistedJson.decodeFromString(AudiobookshelfState.serializer(), encoded)
        assertEquals("uncertain", restored.uploads.single().status)
        assertNull(restored.uploads.single().itemId)
        assertEquals(job, restored.uploadJobs.single())
    }

    @Test fun coverUsesAuthenticatedPrefixRouteWithoutCredentialQuery() = fixture { server, policy, http -> runBlocking {
        val png = byteArrayOf(-119,80,78,71,13,10,26,10,1)
        server.enqueue(MockResponse().setBody(okio.Buffer().write(png)))
        val c = AudiobookshelfClient(policy, http, AudiobookshelfCredentials("private-key", apiKey = true))
        assertArrayEquals(png, c.cover("item"))
        val request = server.takeRequest()
        assertEquals("/audiobookshelf/api/items/item/cover?width=600&format=jpeg", request.path)
        assertEquals("Bearer private-key", request.getHeader("Authorization"))
        assertFalse(request.path.orEmpty().contains("private-key"))
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://other.example/cover"))
        try { c.cover("item"); fail("Foreign redirect accepted") } catch (e: AudiobookshelfException) { assertFalse(e.message.orEmpty().contains("private-key")) }
        assertEquals(2, server.requestCount)
    } }
    @Test fun absentOrInvalidArtworkDoesNotBecomeImageBytes() = fixture { server, policy, http -> runBlocking {
        val c = AudiobookshelfClient(policy, http, AudiobookshelfCredentials("key", apiKey = true))
        server.enqueue(MockResponse().setResponseCode(404)); assertNull(c.cover("missing"))
        server.enqueue(MockResponse().setBody("<svg><script>bad</script></svg>"))
        try { c.cover("svg"); fail("Nonraster accepted") } catch (_: AudiobookshelfException) { }
        server.enqueue(MockResponse().setBody("image").setHeader("Content-Length", 5 * 1024 * 1024))
        try { c.cover("large"); fail("Oversize accepted") } catch (_: AudiobookshelfException) { }
    } }
    @Test fun scopedPathsAndRedirectBoundaries() {
        val p = AudiobookshelfUrlPolicy("https://books.example/audiobookshelf/")
        assertEquals("https://books.example/audiobookshelf/api/items/id", p.endpoint("api", "items", "id").toString())
        assertEquals("https://books.example/audiobookshelf/api/audio", p.resolve("/api/audio").toString())
        assertEquals("https://books.example/audiobookshelf/api/audio", p.resolve("/audiobookshelf/api/audio").toString())
        listOf("https://other.example/api", "../outside", "api/audio?token=secret", "//other.example/api").forEach { ref ->
            assertThrows(IllegalArgumentException::class.java) { p.resolve(ref) }
        }
        assertThrows(IllegalArgumentException::class.java) { AudiobookshelfUrlPolicy("http://192.168.8.9/") }
        assertThrows(IllegalArgumentException::class.java) { AudiobookshelfUrlPolicy("http://public.example/", true) }
        assertThrows(IllegalArgumentException::class.java) { AudiobookshelfUrlPolicy("https://user:secret@books.example/") }
    }
    @Test fun rotatesTokensAndRetriesOnlyOnceWithoutLeakingBodies() = fixture { server, policy, http -> runBlocking {
        val saved = mutableListOf<AudiobookshelfCredentials>()
        val client = AudiobookshelfClient(policy, http, AudiobookshelfCredentials("old", "refresh", "u"), saved::add)
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setBody("""{"user":{"id":"u","accessToken":"new","refreshToken":"rotated"}}"""))
        server.enqueue(MockResponse().setBody("""{"id":"u","username":"listener","permissions":{"download":true}}"""))
        assertTrue(client.me().canDownload)
        val first = server.takeRequest(); val refresh = server.takeRequest(); val retry = server.takeRequest()
        assertEquals("Bearer old", first.getHeader("Authorization"))
        assertEquals("/audiobookshelf/auth/refresh", refresh.path)
        assertEquals("refresh", refresh.getHeader("x-refresh-token"))
        assertEquals("Bearer new", retry.getHeader("Authorization"))
        assertEquals("rotated", saved.single().refreshToken)
        assertFalse(saved.single().toString().contains("rotated"))
    } }
    @Test fun refusesRedirectOutsideApprovedPrefix() = fixture { server, policy, http -> runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/outside"))
        val c = AudiobookshelfClient(policy, http, AudiobookshelfCredentials("key", apiKey = true))
        try { c.me(); fail("Redirect accepted") } catch (e: AudiobookshelfException) { assertFalse(e.message.orEmpty().contains("key")) }
        assertEquals(1, server.requestCount)
    } }
    @Test fun mapsTracksAndProgressAndStreamsMultipart() = fixture { server, policy, http -> runBlocking {
        val c = AudiobookshelfClient(policy, http, AudiobookshelfCredentials("key", apiKey = true))
        server.enqueue(MockResponse().setBody("""{"id":"book","libraryId":"lib","media":{"metadata":{"title":"Title","authors":[{"name":"Author"}]},"duration":30,"tracks":[{"index":1,"title":"One","contentUrl":"/api/items/book/file/ino","duration":10,"startOffset":0},{"index":2,"title":"Two","duration":20,"startOffset":10}],"chapters":[{"id":1,"title":"Cross-file","start":5,"end":15}]}}"""))
        val book = c.item("book")
        assertEquals("Author", book.author); assertEquals(10.0, book.tracks[1].startOffsetSeconds, 0.0)
        assertEquals(15.0, book.chapters.single().endSeconds, 0.0)
        assertEquals("/audiobookshelf/api/items/book?expanded=1", server.takeRequest().path)
        server.enqueue(MockResponse().setResponseCode(404)); assertNull(c.progress("book")); server.takeRequest()
        server.enqueue(MockResponse().setBody("OK"))
        var opened = 0
        c.upload("lib", "folder", "Title", listOf(AudiobookshelfUpload("chapter.mp3", "audio/mpeg", 3) { opened++; byteArrayOf(1,2,3).inputStream() }))
        val request = server.takeRequest(); val body = request.body.readUtf8()
        assertEquals(1, opened); assertTrue(body.contains("name=\"library\"")); assertTrue(body.contains("filename=\"chapter.mp3\"")); assertEquals("/audiobookshelf/api/upload", request.path)
    } }
    @Test fun cancelMediaCancelsTransportWithoutConcurrentSourceClose() = fixture { server, policy, http -> runBlocking {
        server.enqueue(MockResponse().setBody("abcdef").throttleBody(1, 1, java.util.concurrent.TimeUnit.SECONDS))
        val client = AudiobookshelfClient(policy, http, AudiobookshelfCredentials("key", apiKey = true))
        val response = client.openMedia("api/audio")
        val input = response.body!!.byteStream()
        assertEquals('a'.code, input.read())
        client.cancelMedia(response)
        try { while (input.read() != -1) { }; fail("Cancelled transport kept reading") }
        catch (_: java.io.IOException) { }
        finally { response.close() }
    } }
    @Test fun refusesServerSanitizedUploadCollisionsBeforeRequest() = fixture { server, policy, http -> runBlocking {
        val client = AudiobookshelfClient(policy, http, AudiobookshelfCredentials("key", apiKey = true))
        val files = listOf("chapter?.mp3", "chapter*.mp3").map { name -> AudiobookshelfUpload(name, "audio/mpeg", 1) { byteArrayOf(1).inputStream() } }
        try { client.upload("lib", "folder", "Title", files); fail("Colliding filenames accepted") } catch (_: IllegalArgumentException) { }
        assertEquals(0, server.requestCount)
    } }
    @Test fun localSessionUsesActualStartEventTimeAndStableDevice() = fixture { server, policy, http -> runBlocking {
        server.enqueue(MockResponse().setBody("OK"))
        val client = AudiobookshelfClient(policy, http, AudiobookshelfCredentials("key", apiKey = true))
        client.localSync("123e4567-e89b-42d3-a456-426614174000", "book", 90.0, 5.0, 100.0, 1000, 6000, "install-device", 20.0)
        val payload = kotlinx.serialization.json.Json.parseToJsonElement(server.takeRequest().body.readUtf8()) as kotlinx.serialization.json.JsonObject
        assertEquals(20.0, payload.number("startTime"), 0.0)
        assertEquals(6000L, payload.longValue("updatedAt"))
        assertEquals("install-device", payload.obj("deviceInfo").text("deviceId"))
        assertEquals(5.0, payload.number("timeListening"), 0.0)
    } }
    @Test fun chapterOffsetsCrossPhysicalFilesWithoutGuessing() {
        val item = parseItem(kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"b","media":{"tracks":[{"index":1,"duration":10,"startOffset":0},{"index":2,"duration":20,"startOffset":10}],"chapters":[{"id":1,"title":"Across","start":5,"end":15}]}}""").let { it as kotlinx.serialization.json.JsonObject })
        val chapters = audiobookshelfChapters(item)
        assertEquals(listOf(0, 1), chapters.map { it.trackIndex })
        assertEquals(listOf(5000L, 0L), chapters.map { it.startMs })
        assertEquals(listOf(10000L, 5000L), chapters.map { it.endMs })
    }
    @Test fun upload401DoesNotAutomaticallyReplayBody() = fixture { server, policy, http -> runBlocking {
        val c = AudiobookshelfClient(policy, http, AudiobookshelfCredentials("old", "refresh", "u"))
        server.enqueue(MockResponse().setResponseCode(401))
        try { c.upload("lib", "folder", "Title", listOf(AudiobookshelfUpload("x.mp3", "audio/mpeg", 1) { byteArrayOf(1).inputStream() })); fail() } catch (e: AudiobookshelfException) { assertEquals(401, e.statusCode) }
        assertEquals(1, server.requestCount)
    } }
}
