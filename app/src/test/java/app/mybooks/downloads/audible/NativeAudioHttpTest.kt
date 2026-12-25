package app.mybooks.downloads.audible

import app.mybooks.downloads.TransferFailure
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NativeAudioHttpTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var server: MockWebServer
    private val url = "https://cdn.example.org/audio.mp4?signature=PRIVATE-FIXTURE"
    private val payload = byteArrayOf(2, 3, 5, 7, 11)
    @Before fun setup() { server = MockWebServer().apply { start() } }
    @After fun cleanup() { server.shutdown() }
    private fun client(listener: EventListener = EventListener.NONE) = OkHttpClient.Builder().eventListener(listener)
        .addInterceptor { chain ->
            val original = chain.request()
            val target = server.url(original.url.encodedPath + (original.url.encodedQuery?.let { "?$it" } ?: ""))
            chain.proceed(original.newBuilder().url(target).build()).newBuilder().request(original).build()
        }.build()
    private fun file(name: String = "audio.mp4") = File(temporary.root, name)
    private fun body(bytes: ByteArray) = MockResponse().setBody(Buffer().write(bytes))

    @Test fun completeResponseOmitsRangeAndExactResumeWritesTheWholeFile() {
        val transport = NativeAudioHttp(client()); val complete = file()
        server.enqueue(body(payload))
        assertEquals(5L, runBlocking { transport.download(url, complete) { _, _ -> } })
        assertArrayEquals(payload, complete.readBytes())
        assertNull(server.takeRequest().getHeader("Range"))
        complete.writeBytes(payload.copyOf(2))
        server.enqueue(body(payload.copyOfRange(2, 5)).setResponseCode(206).setHeader("Content-Range", "bytes 2-4/5"))
        assertEquals(5L, runBlocking { transport.download(url, complete) { _, _ -> } })
        assertEquals("bytes=2-", server.takeRequest().getHeader("Range"))
        assertArrayEquals(payload, complete.readBytes())
    }

    @Test fun ignoredRangeRestartsInsteadOfAppendingDuplicateBytes() {
        val target = file().apply { writeBytes(payload.copyOf(2)) }
        server.enqueue(body(payload))
        assertEquals(5L, runBlocking { NativeAudioHttp(client()).download(url, target) { _, _ -> } })
        assertArrayEquals(payload, target.readBytes())
        assertEquals("bytes=2-", server.takeRequest().getHeader("Range"))
    }

    @Test fun malformedRangesAreRejectedBeforeExistingPartialDataIsMutated() {
        for ((index, range) in listOf("bytes 1-4/5", "bytes 2-1/5", "bytes 2-4/*", "bytes 2-4/4",
            "bytes 2-3/5", "bytes 2-9223372036854775807/5", "not a range").withIndex()) {
            val target = file("range-$index.mp4").apply { writeBytes(payload.copyOf(2)) }
            server.enqueue(body(payload.copyOfRange(2, 5)).setResponseCode(206).setHeader("Content-Range", range))
            assertThrows(IOException::class.java) { runBlocking { NativeAudioHttp(client()).download(url, target) { _, _ -> } } }
            assertNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertArrayEquals(payload.copyOf(2), target.readBytes())
        }
    }

    @Test fun prematureChunkedRangeCannotBePublishedCompleteAndKeepsResumablePrefix() {
        val target = file().apply { writeBytes(payload.copyOf(2)) }
        server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 2-4/5")
            .setChunkedBody(Buffer().write(payload.copyOfRange(2, 4)), 1))
        assertThrows(IOException::class.java) { runBlocking { NativeAudioHttp(client()).download(url, target) { _, _ -> } } }
        val saved = target.readBytes()
        assertTrue(saved.size in 2..4)
        assertArrayEquals(payload.copyOf(saved.size), saved)
    }

    @Test fun unknownChunkedWholeFileLengthIsBoundedAndAccepted() {
        val target = file()
        server.enqueue(MockResponse().setChunkedBody(Buffer().write(payload), 1))
        assertEquals(payload.size.toLong(), runBlocking { NativeAudioHttp(client()).download(url, target) { _, _ -> } })
        assertArrayEquals(payload, target.readBytes())
        assertNull(server.takeRequest().getHeader("Range"))
    }

    @Test fun capped206ResponsesAreRequestedUntilTheWholeFileIsAssembled() {
        val target = file()
        server.enqueue(body(payload.copyOfRange(0, 2)).setResponseCode(206).setHeader("Content-Range", "bytes 0-1/5"))
        server.enqueue(body(payload.copyOfRange(2, 4)).setResponseCode(206).setHeader("Content-Range", "bytes 2-3/5"))
        server.enqueue(body(payload.copyOfRange(4, 5)).setResponseCode(206).setHeader("Content-Range", "bytes 4-4/5"))
        assertEquals(5L, runBlocking { NativeAudioHttp(client()).download(url, target) { _, _ -> } })
        assertArrayEquals(payload, target.readBytes())
        assertNull(server.takeRequest().getHeader("Range"))
        assertEquals("bytes=2-", server.takeRequest().getHeader("Range"))
        assertEquals("bytes=4-", server.takeRequest().getHeader("Range"))
    }

    @Test fun badAndZeroProgressRangesFailFastWithoutChangingPartialFile() {
        val target = file().apply { writeBytes(payload.copyOf(2)) }
        server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 2-1/5").setBody(""))
        assertThrows(TransferFailure::class.java) { runBlocking { NativeAudioHttp(client()).download(url, target) { _, _ -> } } }
        assertEquals(1, server.requestCount)
        assertArrayEquals(payload.copyOf(2), target.readBytes())
    }

    @Test fun transientDisconnectResumesFromThePersistedFileLength() {
        val target = file()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                if (range == null) return MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-4/5")
                    .setChunkedBody(Buffer().write(payload.copyOf(2)), 1)
                    .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                return body(payload) // Retry server ignores Range; transport must truncate then restart.
            }
        }
        val progress = mutableListOf<Long>()
        assertEquals(5L, runBlocking { NativeAudioHttp(client()).download(url, target) { done, _ -> progress += done } })
        assertArrayEquals(payload, target.readBytes())
        assertNull(server.takeRequest().getHeader("Range"))
        assertEquals("bytes=1-", server.takeRequest().getHeader("Range"))
        assertTrue(progress.zipWithNext().all { (before, after) -> after >= before })
    }

    @Test fun unsatisfiedRangeOnlyAcceptsTheExactAlreadyCompleteLength() {
        val target = file().apply { writeBytes(payload) }
        server.enqueue(MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */5"))
        assertEquals(5L, runBlocking { NativeAudioHttp(client()).download(url, target) { _, _ -> } })
        assertArrayEquals(payload, target.readBytes())
        server.enqueue(MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */6"))
        assertThrows(IOException::class.java) { runBlocking { NativeAudioHttp(client()).download(url, target) { _, _ -> } } }
        assertArrayEquals(payload, target.readBytes())
    }

    @Test fun authorizationAndMissingMediaResponsesAreNotRetried() {
        for (status in listOf(401, 403, 404)) {
            val requestsBefore = server.requestCount
            server.enqueue(MockResponse().setResponseCode(status))
            val target = file("status-$status.mp4")
            val failure = assertThrows(TransferFailure::class.java) { runBlocking {
                NativeAudioHttp(client()).download(url, target) { _, _ -> }
            } }
            assertEquals(status, failure.httpStatus)
            assertFalse(failure.retryable)
            assertEquals(requestsBefore + 1, server.requestCount)
        }
    }

    @Test fun redirectsCarryNoAccountHeadersAndPrivateTargetsAreRejected() {
        val transport = NativeAudioHttp(client())
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://other.example.org/manifest.mpd"))
        server.enqueue(MockResponse().setBody("<MPD/>"))
        val result = runBlocking { transport.manifest("https://cdn.example.org/manifest.mpd") }
        assertEquals("https://other.example.org/manifest.mpd", result.first)
        repeat(2) {
            val request = server.takeRequest()
            for (header in listOf("Authorization", "Cookie", "x-adp-token", "x-adp-signature")) assertNull(request.getHeader(header))
        }
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://127.0.0.1/private"))
        assertThrows(NativeAudioUnsupported::class.java) { runBlocking { transport.manifest("https://cdn.example.org/manifest.mpd") } }
        assertEquals(3, server.requestCount)
    }

    @Test fun authorizationAndRateFailuresAreFatalAndDoNotEchoResponseSecrets() {
        for (status in listOf(401, 403, 429)) {
            server.enqueue(MockResponse().setResponseCode(status).setBody("PRIVATE ACCOUNT OR LICENSE"))
            val error = assertThrows(TransferFailure::class.java) { runBlocking {
                NativeAudioHttp(client()).manifest("https://cdn.example.org/manifest.mpd")
            } }
            assertEquals(status, error.httpStatus)
            assertFalse(error.retryable); assertFalse(error.toString().contains("PRIVATE"))
            assertFalse(error.message.orEmpty().contains("Reconnect"))
        }
    }

    @Test fun mediaCdnRequestProfileWorksForFreshAndResumedDownloads() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.getHeader("User-Agent") != "com.audible.playersdk.player/3.96.1 (Linux;Android 14) AndroidXMedia3/1.3.0" ||
                    request.getHeader("Accept-Encoding") != "identity")
                    return MockResponse().setResponseCode(403)
                return when (request.getHeader("Range")) {
                    null -> body(payload)
                    "bytes=2-" -> body(payload.copyOfRange(2, 5)).setResponseCode(206).setHeader("Content-Range", "bytes 2-4/5")
                    else -> MockResponse().setResponseCode(400)
                }
            }
        }
        // Reproduce the old request shape's denial without any real provider/account traffic.
        client().newCall(okhttp3.Request.Builder().url(url).build()).execute().use { assertEquals(403, it.code) }
        val target = file()
        val transport = NativeAudioHttp(client())
        assertEquals(5L, runBlocking { transport.download(url, target) { _, _ -> } })
        assertArrayEquals(payload, target.readBytes())
        target.writeBytes(payload.copyOf(2))
        assertEquals(5L, runBlocking { transport.download(url, target) { _, _ -> } })
        assertArrayEquals(payload, target.readBytes())
    }

    @Test fun mediaRedirectsKeepPublicHeadersAndTheExactSignedQuery() {
        val transport = NativeAudioHttp(client())
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location",
            "https://other.example.org/media.mp4?Policy=a%2Bb%2Fc%3D&Signature=one+two&Key-Pair-Id=fixture"))
        server.enqueue(body(payload)) // A CDN may ignore the initial range and return the full 200.
        assertEquals(5L, runBlocking { transport.download(url, file()) { _, _ -> } })
        val first = server.takeRequest()
        assertEquals("/audio.mp4?signature=PRIVATE-FIXTURE", first.path)
        val redirected = server.takeRequest()
        assertEquals("/media.mp4?Policy=a%2Bb%2Fc%3D&Signature=one+two&Key-Pair-Id=fixture", redirected.path)
        for (request in listOf(first, redirected)) {
            if (request === first) assertNull(request.getHeader("Range"))
            assertEquals("identity", request.getHeader("Accept-Encoding"))
            assertEquals("com.audible.playersdk.player/3.96.1 (Linux;Android 14) AndroidXMedia3/1.3.0", request.getHeader("User-Agent"))
            for (header in listOf("Authorization", "Cookie", "x-adp-token", "x-adp-signature"))
                assertNull(request.getHeader(header))
        }
    }

    @Test fun provisioningPostsEscapedJsonToTheUnchangedEndpoint() {
        val challenge = "signed+request/with=padding\"\\\nø"
        val response = byteArrayOf(1, 2, 3)
        server.enqueue(body(response))
        val result = runBlocking { NativeAudioHttp(client()).provision(
            "https://provision.example.org/certificate?key=fixture%2Bkey", challenge.toByteArray(Charsets.UTF_8)) }
        assertArrayEquals(response, result)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/certificate?key=fixture%2Bkey", request.path)
        assertEquals("application/json; charset=utf-8", request.getHeader("Content-Type"))
        val json = JSONObject(request.body.readUtf8())
        assertEquals(1, json.length())
        assertEquals(challenge, json.getString("signedRequest"))
        for (header in listOf("Authorization", "Cookie", "x-adp-token", "x-adp-signature"))
            assertNull(request.getHeader(header))
    }

    @Test fun rejectsCrossSliceCompleteSizeChangeAndKeepsPreviousBytes() {
        val target = file()
        server.enqueue(body(byteArrayOf(1, 2)).setResponseCode(206).setHeader("Content-Range", "bytes 0-1/5"))
        server.enqueue(body(byteArrayOf(3, 4)).setResponseCode(206).setHeader("Content-Range", "bytes 2-3/6"))
        val error = try {
            runBlocking { NativeAudioHttp(client()).download(url, target) { _, _ -> } }
            null
        } catch (failure: TransferFailure) { failure }
        assertNotNull(error)
        assertFalse(error!!.retryable)
        assertArrayEquals(byteArrayOf(1, 2), target.readBytes())
        assertEquals(2, server.requestCount)
    }

    @Test fun cancelStopsHttpAndKeepsThePartialCiphertext() = runBlocking {
        val canceled = CountDownLatch(1); val firstBytes = CountDownLatch(1)
        val transport = NativeAudioHttp(client(object : EventListener() {
            override fun canceled(call: Call) { canceled.countDown() }
        }))
        val bytes = ByteArray(128 * 1024) { (it % 127).toByte() }
        server.enqueue(body(bytes).throttleBody(1024, 100, TimeUnit.MILLISECONDS))
        val target = file()
        val transfer = async(start = CoroutineStart.UNDISPATCHED) {
            transport.download(url, target) { downloaded, _ -> if (downloaded > 0) firstBytes.countDown() }
        }
        assertTrue(firstBytes.await(3, TimeUnit.SECONDS))
        transfer.cancelAndJoin()
        assertTrue(canceled.await(2, TimeUnit.SECONDS)); assertTrue(transfer.isCancelled)
        val saved = target.readBytes()
        assertTrue(saved.isNotEmpty() && saved.size < bytes.size)
        assertArrayEquals(bytes.copyOf(saved.size), saved)
    }
}
