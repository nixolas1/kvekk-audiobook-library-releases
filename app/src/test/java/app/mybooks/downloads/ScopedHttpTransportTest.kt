package app.mybooks.downloads

import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ScopedHttpTransportTest {
    @get:Rule val temp = TemporaryFolder()
    private fun transport(server: MockWebServer, cancellations: AtomicInteger = AtomicInteger()): ScopedHttpTransport {
        val origin = server.url("/")
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false).build()
        return object : ScopedHttpTransport {
            override fun validate(url: String) { val parsed = url.toHttpUrl(); require(parsed.host == origin.host && parsed.port == origin.port && parsed.scheme == origin.scheme) }
            override suspend fun open(url: String, headers: Map<String, String>): ScopedHttpResponse = withContext(Dispatchers.IO) {
                validate(url)
                val request = Request.Builder().url(url).header("Authorization", "Bearer synthetic-second-source").apply { headers.forEach { (name, value) -> header(name, value) } }.build()
                val call = client.newCall(request)
                ScopedHttpResponse(call.execute()) { cancellations.incrementAndGet(); call.cancel() }
            }
        }
    }
    @Test fun nativeCredentialsStayInTheirScopedTransportAndOrdinaryDownloadsAreUnauthenticated() = runBlocking {
        val native = MockWebServer(); val ordinary = MockWebServer(); native.start(); ordinary.start()
        try {
            val data = audioBytes(12_000)
            native.enqueue(MockResponse().setHeader("Content-Type", "audio/mpeg").setBody(Buffer().write(data)))
            ordinary.enqueue(MockResponse().setHeader("Content-Type", "audio/mpeg").setBody(Buffer().write(data)))
            val downloader = HttpDownloader(allowCleartext = true, maxAttempts = 1, spaceReserve = 0)
            val scoped = transport(native)
            downloader.download(native.url("/book.mp3").toString(), File(temp.root, "native.part"), "Book", { _, _ -> }, transport = scoped)
            downloader.download(ordinary.url("/public.mp3").toString(), File(temp.root, "public.part"), "Book", { _, _ -> })
            assertEquals("Bearer synthetic-second-source", native.takeRequest().getHeader("Authorization"))
            assertNull(ordinary.takeRequest().getHeader("Authorization"))
            try { scoped.validate(ordinary.url("/foreign.mp3").toString()); fail("Foreign origin") } catch (_: IllegalArgumentException) { }
            assertEquals(1, ordinary.requestCount)
        } finally { native.shutdown(); ordinary.shutdown() }
    }
    @Test fun cancellationCancelsScopedCallAndPreservesPartialWithoutConcurrentClose() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setHeader("Content-Type", "audio/mpeg").setHeader("ETag", "\"v1\"")
                .setBody(Buffer().write(audioBytes(300_000))).throttleBody(1024, 100, TimeUnit.MILLISECONDS))
            val cancellations = AtomicInteger(); val part = File(temp.root, "cancel.part")
            val firstBytes = CompletableDeferred<Unit>()
            val job = launch(Dispatchers.IO) { HttpDownloader(allowCleartext = true, maxAttempts = 1, spaceReserve = 0).download(server.url("/book.mp3").toString(), part, "Book", { bytes, _ -> if (bytes > 0) firstBytes.complete(Unit) }, transport = transport(server, cancellations)) }
            withTimeout(5_000) { firstBytes.await() }
            withTimeout(5_000) { job.cancelAndJoin() }
            assertTrue(cancellations.get() > 0); assertTrue(part.length() in 1 until 300_000)
        } finally { server.shutdown() }
    }
}
