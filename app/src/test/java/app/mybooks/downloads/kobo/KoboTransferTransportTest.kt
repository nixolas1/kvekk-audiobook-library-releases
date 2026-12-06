package app.mybooks.downloads.kobo

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class KoboTransferTransportTest {
    @Test fun redirectsPreserveRangeButNeverForwardBearerToDeliveryHost() = runBlocking {
        val seen = mutableListOf<okhttp3.Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request(); seen.add(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (request.url.host == "storedownloads.kobo.com") 302 else 206).message("fixture")
                .apply { if (request.url.host == "storedownloads.kobo.com") header("Location", "https://audio.kobo.com/chapter?X-Amz-Signature=fixture") }
                .header("Content-Type", "audio/mpeg").body(byteArrayOf(1,2).toResponseBody()).build()
        }.build()
        val transport = KoboTransferTransport("fixture-token", { error("No refresh needed") }, client = client)
        transport.open("https://storedownloads.kobo.com/download", mapOf("Range" to "bytes=100-", "Cookie" to "never-forward")).use {
            assertEquals(206, it.response.code)
        }
        assertEquals(2, seen.size)
        assertEquals("Bearer fixture-token", seen[0].header("Authorization"))
        assertNull(seen[1].header("Authorization"))
        assertTrue(seen.all { it.header("Range") == "bytes=100-" && it.header("Cookie") == null })
    }

    @Test fun rejectsForeignRedirectBeforeRequestingIt() = runBlocking {
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(302).message("fixture")
                .header("Location", "https://kobo.com.evil.test/audio?Signature=fixture").body(byteArrayOf().toResponseBody()).build()
        }.build()
        try {
            KoboTransferTransport("fixture-token", { "unused" }, client = client).open("https://storedownloads.kobo.com/download", emptyMap())
            fail("Foreign redirect must be rejected")
        } catch (_: IllegalArgumentException) { }
        assertEquals(1, calls.get())
    }

    @Test fun existingTokenIsUsedUntilOneKobo401ThenRefreshed() = runBlocking {
        val refreshes = AtomicInteger()
        val seen = mutableListOf<String?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            seen.add(chain.request().header("Authorization"))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (seen.size == 1) 401 else 200).message("fixture")
                .header("Content-Type", "audio/mpeg").body(byteArrayOf(1).toResponseBody()).build()
        }.build()
        val transport = KoboTransferTransport("old", { refreshes.incrementAndGet(); "fresh" }, client = client)
        transport.open("https://storedownloads.kobo.com/download", emptyMap()).close()
        assertEquals(listOf("Bearer old", "Bearer fresh"), seen)
        assertEquals(1, refreshes.get())
    }
}
