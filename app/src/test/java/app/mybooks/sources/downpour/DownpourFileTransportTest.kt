package app.mybooks.sources.downpour

import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

/** Ordinary-file protocol fixtures only. No paid server, entitlement or session is contacted. */
class DownpourFileTransportTest {
    @Test fun validationRejectsOtherOriginsCredentialsPortsAndPreviewPaths() {
        val transport = DownpourFileTransport()
        transport.validate("https://downpour.com/downloads/full-book.mp3?signature=fixture")
        for (url in listOf("http://downpour.com/book.mp3", "https://evil.test/book.mp3",
            "https://downpour.com.evil.test/book.mp3", "https://user:secret@downpour.com/book.mp3",
            "https://downpour.com:444/book.mp3", "https://downpour.com/audio/preview.mp3",
            "https://downpour.com/audio/%70review.mp3", "https://downpour.com/sample/book.m4b")) {
            try { transport.validate(url); fail("Unsafe URL accepted: $url") }
            catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun ordinaryAudioPreservesRangeAndDoesNotExtractBrowserCredentials() = runBlocking {
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(206).message("Partial")
                .header("Content-Type", "audio/mp4; charset=binary").body(byteArrayOf(1, 2, 3).toResponseBody()).build()
        }.build()
        DownpourFileTransport(client).open("https://downpour.com/downloads/book.m4b", mapOf("Range" to "bytes=0-0")).use {
            assertEquals(206, it.response.code)
        }
        assertEquals("bytes=0-0", requests.single().header("Range"))
        assertNull(requests.single().header("Cookie"))
        assertNull(requests.single().header("Authorization"))
    }

    @Test fun htmlArchivesAndOtherMimeTypesNeverBecomeFullBookAudio() = runBlocking {
        for (mime in listOf("text/html", "application/zip", "application/octet-stream", "video/mp4")) {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .header("Content-Type", mime).body("not audio".toResponseBody()).build()
            }.build()
            try { DownpourFileTransport(client).open("https://downpour.com/downloads/book", emptyMap()).close(); fail("Accepted $mime") }
            catch (_: IOException) { }
        }
    }

    @Test fun redirectToAnUnverifiedDeliveryHostStopsBeforeItsRequest() = runBlocking {
        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                .header("Location", "https://unverified-delivery.test/paid-book.mp3").body("".toResponseBody()).build()
        }.build()
        try { DownpourFileTransport(client).open("https://downpour.com/downloads/book.mp3", emptyMap()).close(); fail("External redirect accepted") }
        catch (_: IllegalArgumentException) { }
        assertEquals(1, requests)
    }
}
