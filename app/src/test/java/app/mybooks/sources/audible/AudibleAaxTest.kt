package app.mybooks.sources.audible

import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.time.Instant
import java.util.Base64

class AudibleAaxTest {
    private val asin = "B0TEST1234"
    private val now = Instant.parse("2026-10-17T00:00:00Z")
    private val key by lazy {
        val bytes = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private.encoded
        "-----BEGIN PRIVATE KEY-----\n${Base64.getEncoder().encodeToString(bytes)}\n-----END PRIVATE KEY-----"
    }
    private fun credentials() = AudibleCredentials("us", "SECRET-ADP", key, "ACCESS", "REFRESH", now.epochSecond + 3600, "SERIAL", "CUSTOMER", AudibleProtocol.DEVICE_TYPE)
    private val metadata get() = """{"item":{"asin":"$asin","available_codecs":[{"enhanced_codec":"LC_32_22050_stereo"},{"enhanced_codec":"LC_64_44100_stereo"}]}}"""
    private val audio get() = byteArrayOf(0,0,0,24) + "ftypaax ".toByteArray() + ByteArray(64)
    private val activation get() = byteArrayOf(1,2,3) + byteArrayOf(0x78,0x56,0x34,0x12) + ByteArray(0x238 - 4)
    private fun client(server: MockWebServer) = OkHttpClient.Builder().addInterceptor { chain ->
        val r = chain.request()
        val mapped = if (r.url.host == "cds.audible.com" || r.url.host == "cdn.example.com") r.newBuilder().url(server.url(r.url.encodedPath)).build() else r
        chain.proceed(mapped)
    }.build()

    private fun enqueueSuccess(server: MockWebServer) {
        server.enqueue(MockResponse().setBody(metadata))
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://cds.audible.com/download?secret=SIGNED"))
        server.enqueue(MockResponse().setHeader("Content-Type", "audio/vnd.audible.aax").setBody(Buffer().write(audio)))
        server.enqueue(MockResponse().setHeader("Content-Type", "application/audible-activation").setBody(Buffer().write(activation)))
    }

    @Test fun signedOwnedLookupThenUnsignedAudioAndSignedActivation() = runBlocking {
        MockWebServer().use { server ->
            server.start(); enqueueSuccess(server)
            val result = AudibleAax(client(server), { server.url("/") }, { now }).download(asin, credentials())
            assertEquals("12345678", result.activationBytes)
            assertEquals("", result.keyHex); assertEquals("", result.ivHex)
            assertEquals("$asin.aax", result.suggestedFilename)
            assertFalse(result.toString().contains("SIGNED")); assertFalse(result.toString().contains("12345678"))
            val library = server.takeRequest()
            assertEquals("/1.0/library/$asin", library.requestUrl!!.encodedPath)
            assertEquals("SECRET-ADP", library.getHeader("x-adp-token"))
            val cde = server.takeRequest()
            assertEquals("LC_64_44100_stereo", cde.requestUrl!!.queryParameter("codec"))
            assertNotNull(cde.getHeader("x-adp-signature"))
            val download = server.takeRequest()
            assertNull(download.getHeader("x-adp-token")); assertNull(download.getHeader("x-adp-signature"))
            assertNull(download.getHeader("Authorization")); assertNull(download.getHeader("Range"))
            val token = server.takeRequest()
            assertEquals("Audible,Android", token.requestUrl!!.queryParameter("player_manuf"))
            assertNotNull(token.getHeader("x-adp-signature"))
        }
    }

    @Test fun throttledFallbackIsRememberedWithoutRepeatingLicensePost() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val values = mutableMapOf("audible.registration.v1" to JSONObject().put("market", "us").put("adp", "SECRET-ADP").put("key", key)
                .put("access", "ACCESS").put("refresh", "REFRESH").put("exp", now.epochSecond + 3600).put("serial", "SERIAL").put("cid", "CUSTOMER").put("dtype", AudibleProtocol.DEVICE_TYPE).toString())
            val store = object : SecretStore {
                override fun read(key: String) = values[key]
                override fun write(key: String, value: String) { values[key] = value }
                override fun delete(key: String) { values.remove(key) }
            }
            val source = AudibleSource(store, client(server), { server.url("/") }, { now })
            server.enqueue(MockResponse().setBody("""{"content_license":{"status_code":"Denied","license_denial_reasons":[{"rejectionReason":"CustomerThrottled"}]}}"""))
            enqueueSuccess(server)
            assertEquals("12345678", source.requestDownload(asin).activationBytes)
            assertEquals("POST", server.takeRequest().method)
            repeat(4) { assertEquals("GET", server.takeRequest().method) }
            enqueueSuccess(server)
            assertEquals("12345678", source.requestDownload(asin).activationBytes)
            repeat(4) { assertEquals("GET", server.takeRequest().method) }
            assertTrue(source.isAuthenticated())
        }
    }

    @Test fun htmlOrFakeAudioNeverBecomesADecryptionKey() {
        for (type in listOf("text/html", "audio/vnd.audible.aax")) MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody(metadata))
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://cds.audible.com/download"))
            server.enqueue(MockResponse().setHeader("Content-Type", type).setBody("File Assembly error: Invalid Audio Format."))
            val e = assertThrows(AudibleDownloadException::class.java) { runBlocking {
                AudibleAax(client(server), { server.url("/") }, { now }).download(asin, credentials())
            } }
            assertEquals(AudibleDownloadException.Reason.AAX_UNAVAILABLE, e.reason)
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun mismatchedLibraryTitleAndUnsafeRedirectAreRejected() {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse().setBody(metadata.replace(asin, "B000000000")))
            assertThrows(AudibleDownloadException::class.java) { runBlocking {
                AudibleAax(client(server), { server.url("/") }, { now }).download(asin, credentials())
            } }
            assertEquals(1, server.requestCount)
        }
        for (url in listOf("http://cds.audible.com/download", "https://cds.audible.com.evil.org/x", "https://u:p@cds.audible.com/x", "https://127.0.0.1/x")) {
            assertThrows(AudibleDownloadException::class.java) { AudibleAax.localizedUrl(url, AudibleMarkets.US) }
        }
    }

    @Test fun redirectNeverForwardsAccountHeaders() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody(metadata))
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://cds.audible.com/download"))
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://cdn.example.com/audio"))
            server.enqueue(MockResponse().setHeader("Content-Type", "audio/mp4").setBody(Buffer().write(audio)))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/audible-activation").setBody(Buffer().write(activation)))
            AudibleAax(client(server), { server.url("/") }, { now }).download(asin, credentials())
            repeat(2) { server.takeRequest() }
            repeat(2) { assertNull(server.takeRequest().getHeader("x-adp-token")) }
        }
    }

    @Test fun activationIsLittleEndianFromEndAndRejectsShortBlobs() {
        assertEquals("12345678", AudibleAax.parseActivation(activation))
        assertEquals("ffffffff", AudibleAax.parseActivation(ByteArray(0x238) { 0xff.toByte() }))
        assertThrows(AudibleDownloadException::class.java) { AudibleAax.parseActivation(ByteArray(0x237)) }
        assertEquals("https://cds.audible.co.uk/d?x=cds.audible.com", AudibleAax.localizedUrl("https://cds.audible.com/d?x=cds.audible.com", AudibleMarkets.UK).toString())
    }
}
