package app.mybooks.downloads

import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HttpDownloaderTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private lateinit var part: File
    private val dl = HttpDownloader(allowCleartext = true, maxAttempts = 3, backoffMs = { 0 }, spaceReserve = 0)

    @Before fun setUp() { server.start(); part = File(tmp.root, "x.part") }
    @After fun tearDown() { server.shutdown() }

    private fun get(path: String = "/book.mp3") = runBlocking {
        dl.download(server.url(path).toString(), part, "Fallback", { _, _ -> })
    }

    @Test fun fullDownloadWritesExactBytesAndNamesFromUrl() {
        val data = audioBytes(100_000)
        server.dispatcher = RangeDispatcher(data)
        val res = get()
        assertArrayEquals(data, res.file.readBytes())
        assertEquals("book.mp3", res.name); assertEquals("audio/mpeg", res.mimeType)
    }

    @Test fun interruptedTransferResumesWithRangeAndIfRange() {
        val data = audioBytes(200_000)
        val etag = "\"abc\""
        val inner = RangeDispatcher(data, etag)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            private var first = true
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                if (first) {
                    first = false
                    inner.requests += request
                    return MockResponse().setHeader("ETag", etag).setHeader("Content-Type", "audio/mpeg")
                        .setBody(Buffer().write(data)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                }
                return inner.dispatch(request)
            }
        }
        val res = get()
        assertArrayEquals(data, res.file.readBytes())
        val second = inner.requests.last()
        assertTrue(second.getHeader("Range")!!.startsWith("bytes="))
        assertEquals(etag, second.getHeader("If-Range"))
        assertEquals("identity", second.getHeader("Accept-Encoding"))
    }

    @Test fun pausedPartialSurvivesAndContinuesAcrossCalls() {
        val data = audioBytes(150_000)
        part.writeBytes(data.copyOfRange(0, 60_000))
        File(part.path + ".meta").writeText("""{"etag":"\"v1\"","lm":"","total":150000}""")
        val d = RangeDispatcher(data, "\"v1\"").also { server.dispatcher = it }
        val res = get()
        assertArrayEquals(data, res.file.readBytes())
        assertEquals("bytes=60000-", d.requests.single().getHeader("Range"))
    }

    @Test fun serverIgnoringRangeReplacesFileWithoutAppending() {
        val data = audioBytes(80_000, seed = 7)
        part.writeBytes(audioBytes(30_000, seed = 1))
        File(part.path + ".meta").writeText("""{"etag":"\"old\"","lm":"","total":80000}""")
        server.dispatcher = RangeDispatcher(data, "\"new\"", ignoreRange = true)
        val res = get()
        assertArrayEquals(data, res.file.readBytes())
    }

    @Test fun changedEtagOn206RestartsFromZero() {
        val data = audioBytes(80_000, seed = 9)
        part.writeBytes(audioBytes(30_000, seed = 1))
        File(part.path + ".meta").writeText("""{"etag":"\"old\"","lm":"","total":80000}""")
        // Server wrongly answers 206 with a different validator: must not append.
        val inner = RangeDispatcher(data, "\"new\"")
        val seen = mutableListOf<String?>()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                seen += request.getHeader("Range")
                return if (request.getHeader("Range") != null) {
                    MockResponse().setResponseCode(206).setHeader("ETag", "\"new\"")
                        .setHeader("Content-Range", "bytes 30000-79999/80000").setBody(Buffer().write(data.copyOfRange(30_000, 80_000)))
                } else inner.dispatch(request)
            }
        }
        val res = get()
        assertArrayEquals(data, res.file.readBytes())
        assertEquals(listOf("bytes=30000-", null), seen)
    }

    @Test fun rangeNotSatisfiableDoesNotTrustAnOldFileOfMatchingLength() {
        val data = audioBytes(50_000, seed = 9)
        part.writeBytes(audioBytes(50_000, seed = 1))
        File(part.path + ".meta").writeText("""{"etag":"\"old\"","lm":"","total":50000}""")
        server.enqueue(MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */50000"))
        server.enqueue(MockResponse().setHeader("Content-Type", "audio/mpeg").setBody(Buffer().write(data)))
        assertArrayEquals(data, get().file.readBytes())
        assertEquals("bytes=50000-", server.takeRequest().getHeader("Range"))
        assertNull(server.takeRequest().getHeader("Range"))
    }

    @Test fun partialWithoutValidatorIsNotContinued() {
        val data = audioBytes(50_000)
        part.writeBytes(data.copyOfRange(0, 10_000))
        val d = RangeDispatcher(data, etag = null).also { server.dispatcher = it }
        val res = get()
        assertArrayEquals(data, res.file.readBytes())
        assertNull(d.requests.single().getHeader("Range"))
    }

    @Test fun htmlResponseIsRejected() {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("<html>login</html>"))
        val e = runCatching { get() }.exceptionOrNull() as TransferFailure
        assertTrue(e.message!!.contains("web page"))
    }

    @Test fun nonAudioBytesAreRejectedEvenWithAudioContentType() {
        server.enqueue(MockResponse().setHeader("Content-Type", "audio/mpeg").setBody("PK\u0003\u0004" + "z".repeat(100)))
        val e = runCatching { get() }.exceptionOrNull() as TransferFailure
        assertTrue(e.message!!.contains("not a recognised audio"))
    }

    @Test fun truncatedWithoutRetriesLeftFailsAndKeepsPartial() {
        val data = audioBytes(100_000)
        repeat(3) {
            server.enqueue(
                MockResponse().setHeader("ETag", "\"e\"").setBody(Buffer().write(data))
                    .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
            )
        }
        try { get(); fail() } catch (e: TransferFailure) { assertFalse(e.message!!.contains(server.hostName)) }
        assertTrue(part.length() > 0)
    }

    @Test fun errorStatusesGiveFriendlyNonRetriedMessages() {
        server.enqueue(MockResponse().setResponseCode(404))
        assertTrue((runCatching { get() }.exceptionOrNull() as TransferFailure).message!!.contains("no longer available"))
        assertEquals(1, server.requestCount)
        server.enqueue(MockResponse().setResponseCode(403))
        assertTrue((runCatching { get() }.exceptionOrNull() as TransferFailure).message!!.contains("expired"))
    }

    @Test fun redirectToSameSchemeIsFollowedAndFileNameComesFromContentDisposition() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/real.bin"))
        server.enqueue(
            MockResponse().setHeader("Content-Disposition", "attachment; filename=\"../../My Book.m4b\"")
                .setBody(Buffer().write(ByteArray(40).also {
                    "\u0000\u0000\u0000 ftypM4B ".forEachIndexed { i, c -> it[i] = c.code.toByte() }
                })),
        )
        val res = get("/start")
        assertEquals("My Book.m4b", res.name)
        assertEquals("audio/mp4", res.mimeType)
        assertEquals(40, res.bytes.toInt())
    }

    @Test fun redirectToCleartextIsRefusedWhenCleartextNotAllowed() {
        val strict = HttpDownloader(allowCleartext = false, maxAttempts = 1, backoffMs = { 0 })
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/x").toString()))
        val e = runCatching { runBlocking { strict.download(server.url("/a").toString(), part, "f", { _, _ -> }) } }.exceptionOrNull()
        assertTrue(e is TransferFailure && e.message!!.contains("insecure"))
    }

    @Test fun redirectsToPrivateOrCredentialedAddressesAreRejectedBeforeAnotherRequest() {
        for (target in listOf("https://127.0.0.1/audio.mp3", "https://device.local/audio.mp3", "https://router/audio.mp3", "https://user:password@cdn.example.org/audio.mp3")) {
            var requests = 0
            val client = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
                requests++
                okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(302).message("Redirect").header("Location", target)
                    .body(okhttp3.ResponseBody.create(null, ByteArray(0))).build()
            }.build()
            val downloader = HttpDownloader(client = client, maxAttempts = 1)
            val error = runCatching { runBlocking { downloader.download("https://cdn.example.org/start", part, "audio", { _, _ -> }) } }.exceptionOrNull()
            assertTrue(error is TransferFailure)
            assertEquals(1, requests)
        }
    }

    @Test fun cancellationLeavesPartialAndThrowsCancellation() {
        val data = audioBytes(400_000)
        server.dispatcher = RangeDispatcher(data, "\"v\"", throttleBytes = 20_000, throttleMs = 100)
        runBlocking {
            val job = launch(kotlinx.coroutines.Dispatchers.Default) {
                dl.download(server.url("/book.mp3").toString(), part, "f", { _, _ -> })
            }
            val t0 = System.currentTimeMillis()
            while (part.length() == 0L && System.currentTimeMillis() - t0 < 5000) kotlinx.coroutines.delay(20)
            job.cancel(); job.join()
            assertTrue(job.isCancelled)
        }
        assertTrue(part.length() in 1 until data.size.toLong())
    }
}
