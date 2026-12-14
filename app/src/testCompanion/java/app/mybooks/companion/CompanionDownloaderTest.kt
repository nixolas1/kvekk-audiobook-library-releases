package app.mybooks.companion

import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class CompanionDownloaderTest {
    @Test fun refusesDeclaredChunkedAndGzippedOversizeWithoutRetry() = runBlocking {
        val oversized = "PK" + "a".repeat(1000)
        val compressed = java.io.ByteArrayOutputStream().also { bytes ->
            java.util.zip.GZIPOutputStream(bytes).use { it.write(oversized.toByteArray()) }
        }.toByteArray()
        val responses = listOf(
            MockResponse().setBody(oversized),
            MockResponse().setChunkedBody(oversized, 8),
            MockResponse().setHeader("Content-Encoding", "gzip").setBody(Buffer().write(compressed)),
        )
        MockWebServer().use { server ->
            val dir = Files.createTempDirectory("companion-limit").toFile()
            try {
                responses.forEachIndexed { index, response ->
                    server.enqueue(response)
                    val progress = mutableListOf<Long>()
                    try {
                        CompanionDownloader(OkHttpClient(), maxBytes = 64).download(server.url("/"), null, File(dir, "book.epub")) { n, _ -> progress += n }
                        fail()
                    } catch (_: CompanionDownloadException) { }
                    if (index == 0) assertTrue(progress.isEmpty())
                    assertTrue(progress.all { it <= 64 })
                    assertEquals(index + 1, server.requestCount)
                    assertTrue(dir.list().orEmpty().isEmpty())
                }
            } finally { dir.deleteRecursively() }
        }
    }

    @Test fun refusesOversizedResumeTotalAndDoesNotRetryLocalWriteFailure() = runBlocking {
        val dir = Files.createTempDirectory("companion-write").toFile()
        try {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("PK" + "a".repeat(30)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
                server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 16-17/65").setBody("aa"))
                try {
                    CompanionDownloader(OkHttpClient(), maxBytes = 64).download(server.url("/"), null, File(dir, "book.epub")) { _, _ -> }
                    fail()
                } catch (e: CompanionDownloadException) { assertTrue(e.message.orEmpty().contains("too large")) }
                assertEquals(2, server.requestCount)
                assertTrue(dir.list().orEmpty().isEmpty())
                val blockedParent = File(dir, "not-a-directory").apply { writeText("keep") }
                server.enqueue(MockResponse().setBody("PKabc"))
                try {
                    CompanionDownloader(OkHttpClient()).download(server.url("/"), null, File(blockedParent, "book.epub")) { _, _ -> }
                    fail()
                } catch (e: CompanionDownloadException) { assertTrue(e.cause is java.io.IOException) }
                assertEquals(3, server.requestCount)
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun overallDeadlineStopsTricklingBody() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("PK" + "a".repeat(100)).throttleBody(2, 100, TimeUnit.MILLISECONDS))
            val dir = Files.createTempDirectory("companion-deadline").toFile()
            try {
                try {
                    CompanionDownloader(OkHttpClient(), timeoutMillis = 500).download(server.url("/"), null, File(dir, "book.epub")) { _, _ -> }
                    fail()
                } catch (e: CompanionDownloadException) { assertTrue(e.message.orEmpty().contains("timed out")) }
                assertTrue(dir.list().orEmpty().isEmpty())
                assertEquals(1, server.requestCount)
            } finally { dir.deleteRecursively() }
        }
    }

    @Test fun streamsZipAndRenamesPart() = runBlocking {
        MockWebServer().use { server ->
            val bytes = epubBytes()
            server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
            val dir = Files.createTempDirectory("companion-download").toFile()
            try {
                val output = File(dir, "book.epub")
                val progress = mutableListOf<Long>()
                CompanionDownloader(OkHttpClient()).download(server.url("/get.php"), server.url("/ads.php"), output) { count, total ->
                    progress += count; assertEquals(bytes.size.toLong(), total)
                }
                assertArrayEquals(bytes, output.readBytes())
                assertEquals(bytes.size.toLong(), progress.last())
                assertFalse(File(dir, "book.epub.part").exists())
                assertTrue(server.takeRequest().getHeader("Referer")!!.endsWith("/ads.php"))
            } finally { dir.deleteRecursively() }
        }
    }
    @Test fun htmlAnd404AreRejected() = runBlocking {
        MockWebServer().use { server ->
            val dir = Files.createTempDirectory("companion-download").toFile()
            try {
                for (response in listOf(MockResponse().setBody("<html>decoy</html>"), MockResponse().setResponseCode(404))) {
                    server.enqueue(response)
                    try { CompanionDownloader(OkHttpClient()).download(server.url("/"), null, File(dir, "book.epub")) { _, _ -> }; fail() }
                    catch (_: CompanionDownloadException) { }
                    assertFalse(File(dir, "book.epub").exists())
                    assertFalse(File(dir, "book.epub.part").exists())
                }
            } finally { dir.deleteRecursively() }
        }
    }
    @Test fun cancellationRemovesPartialFile() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(Buffer().write(epubBytes())).throttleBody(2, 1, TimeUnit.SECONDS))
            val dir = Files.createTempDirectory("companion-cancel").toFile()
            try {
                val received = CompletableDeferred<Unit>()
                val task = launch(Dispatchers.IO) {
                    CompanionDownloader(OkHttpClient()).download(server.url("/"), null, File(dir, "book.epub")) { _, _ -> received.complete(Unit) }
                }
                withTimeout(5_000) { received.await(); task.cancelAndJoin() }
                assertFalse(File(dir, "book.epub").exists())
                assertFalse(File(dir, "book.epub.part").exists())
            } finally { dir.deleteRecursively() }
        }
    }
    @Test fun refusesUnsafeDownloadRedirect() = runBlocking {
        MockWebServer().use { server ->
            val dir = Files.createTempDirectory("companion-redirect").toFile()
            try {
                listOf("http://cdn3.booksdl.lc/get.php?md5=x", "https://127.0.0.1/get.php", "https://libgen.local/get.php").forEachIndexed { index, location ->
                    server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", location))
                    try { CompanionDownloader(OkHttpClient()).download(server.url("/get.php"), server.url("/ads.php"), File(dir, "book.epub")) { _, _ -> }; fail(location) }
                    catch (_: CompanionDownloadException) { }
                    assertEquals("only the mirror was contacted", index + 1, server.requestCount)
                    server.takeRequest()
                }
            } finally { dir.deleteRecursively() }
        }
    }
    @Test fun resumesAfterTheConnectionDrops() = runBlocking {
        val bytes = epubBytes()
        MockWebServer().use { server ->
            var first = true
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (first) {
                        first = false
                        return MockResponse().setBody(Buffer().write(bytes)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                    }
                    val from = request.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
                        ?: return MockResponse().setResponseCode(500)
                    return MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes $from-${bytes.size - 1}/${bytes.size}")
                        .setBody(Buffer().write(bytes, from, bytes.size - from))
                }
            }
            val dir = Files.createTempDirectory("companion-resume").toFile()
            try {
                val output = File(dir, "book.epub")
                CompanionDownloader(OkHttpClient()).download(server.url("/get.php"), server.url("/ads.php"), output) { _, _ -> }
                assertArrayEquals(bytes, output.readBytes())
                assertTrue(server.requestCount >= 2)
                assertFalse(File(dir, "book.epub.part").exists())
            } finally { dir.deleteRecursively() }
        }
    }
    @Test fun refusesWrongResumeOffsetAndUnproven416() = runBlocking {
        for (code in listOf(206, 416)) MockWebServer().use { server ->
            val bytes = epubBytes()
            server.enqueue(MockResponse().setBody(Buffer().write(bytes)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
            server.enqueue(MockResponse().setResponseCode(code).setHeader("Content-Range", if (code == 206) "bytes 0-1/${bytes.size}" else "bytes */${bytes.size + 1}").setBody("PK"))
            val dir = Files.createTempDirectory("companion-bad-resume").toFile()
            try {
                val output = File(dir, "book.epub")
                try { CompanionDownloader(OkHttpClient()).download(server.url("/"), null, output) { _, _ -> }; fail("range $code") }
                catch (_: CompanionDownloadException) { }
                assertFalse(output.exists())
                assertFalse(File(dir, "book.epub.part").exists())
            } finally { dir.deleteRecursively() }
        }
    }
    @Test fun publicHttpsCdnRedirectsAreAllowed() {
        assertNull(companionRedirectProblem("https://cdn3.booksdl.lc/get.php?md5=x&key=y".toHttpUrl()))
        assertNotNull(companionRedirectProblem("http://cdn3.booksdl.lc/get.php".toHttpUrl()))
        assertNotNull(companionRedirectProblem("https://127.0.0.1/get.php".toHttpUrl()))
        assertNotNull(companionRedirectProblem("https://libgen.local/get.php".toHttpUrl()))
        assertNotNull(companionRedirectProblem("https://cdn3.booksdl.lc:8443/get.php".toHttpUrl()))
        assertNotNull(companionRedirectProblem("https://user:pw@cdn3.booksdl.lc/get.php".toHttpUrl()))
    }
}
