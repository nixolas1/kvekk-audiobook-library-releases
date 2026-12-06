package app.mybooks.sources.audible

import app.mybooks.sources.SourceException
import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CoroutineStart
import okhttp3.OkHttpClient
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.mockwebserver.SocketPolicy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Instant
import java.util.Base64

class AudibleWidevineTest {
    private class Memory : SecretStore {
        val values = mutableMapOf<String, String>()
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }
    private val store = Memory()
    private val now = Instant.parse("2026-10-26T12:00:00Z")
    private val asin = "B012345678"
    private val manifest = "https://cds.audible.com/private/manifest.mpd?token=SIGNED-SECRET"
    private val keys by lazy { KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair() }
    private val pem get() = "-----BEGIN PRIVATE KEY-----\n${Base64.getEncoder().encodeToString(keys.private.encoded)}\n-----END PRIVATE KEY-----"
    private lateinit var server: MockWebServer
    @Before fun setup() { server = MockWebServer().apply { start() }; register() }
    @After fun cleanup() { server.shutdown() }
    private fun register(deviceType: String = AudibleProtocol.ANDROID_DEVICE_TYPE, serial: String = "SERIAL", access: String = "AT", adp: String = "ADP") {
        store.write("audible.registration.v1", JSONObject().put("market", "us").put("adp", adp).put("key", pem)
            .put("access", access).put("refresh", "RT").put("exp", now.epochSecond + 3600)
            .put("serial", serial).put("cid", "CUSTOMER").put("dtype", deviceType).toString())
    }
    private fun source() = AudibleSource(store, OkHttpClient(), { _ -> server.url("/") }, { now })
    private fun offer(asinValue: String = asin, drm: String = "Widevine", codec: String = "mp4a.40.42", url: String = manifest): String {
        val children = JSONArray()
            .put(JSONObject().put("title", "One").put("start_offset_ms", 0).put("length_ms", 2000))
            .put(JSONObject().put("title", "Two").put("start_offset_ms", 2000).put("length_ms", 2000))
        val chapters = JSONArray().put(JSONObject().put("title", "Part").put("chapters", children))
        val reference = JSONObject().put("asin", asinValue).put("codec", codec).put("file_version", "1")
        val metadata = JSONObject()
            .put("content_url", JSONObject().put("offline_url", "https://wrong.example.org/audio"))
            .put("content_reference", reference)
            .put("chapter_info", JSONObject().put("runtime_length_ms", 4000).put("chapters", chapters))
        return JSONObject().put("content_license", JSONObject().put("status_code", "Granted").put("asin", asinValue)
            .put("drm_type", drm).put("acr", "recording-v1").put("license_response", url)
            .put("content_metadata", metadata)).toString()
    }
    private fun resolve(reply: String = offer()): AudibleWidevineDownload? {
        server.enqueue(MockResponse().setBody(reply)); return runBlocking { source().requestWidevineDownload(asin) }
    }

    @Test fun androidNegotiatesNativeWidevineAndUsesManifestFromLicenseResponse() {
        val result = resolve()!!
        assertEquals(manifest, result.manifestUrl); assertEquals("mp4a.40.42", result.codec)
        assertEquals(4000L, result.durationMs)
        assertEquals(listOf(AudibleWidevineChapter("One", 0, 2000), AudibleWidevineChapter("Two", 2000, 4000)), result.chapters)
        assertEquals(source().widevineAccountScope(), result.accountScope)
        val request = server.takeRequest()
        assertEquals("POST", request.method); assertEquals("/1.0/content/$asin/licenserequest", request.path)
        val raw = request.body.readUtf8(); val body = JSONObject(raw)
        assertEquals("High", body.getString("quality")); assertEquals("Download", body.getString("consumption_type"))
        assertFalse(body.getBoolean("spatial"))
        val features = body.getJSONObject("supported_media_features")
        assertEquals(listOf("Widevine", "Mpeg"), List(2) { features.getJSONArray("drm_types").getString(it) })
        assertEquals(listOf("mp4a.40.42", "mp4a.40.2"), List(2) { features.getJSONArray("codecs").getString(it) })
        val signature = request.getHeader("x-adp-signature")!!
        val signedText = "POST\n${request.path}\n${signature.substringAfter(':')}\n$raw\nADP"
        assertTrue(Signature.getInstance("SHA256withRSA").run {
            initVerify(keys.public); update(signedText.toByteArray()); verify(Base64.getDecoder().decode(signature.substringBefore(':')))
        })
        for (sensitive in listOf("SIGNED-SECRET", "SERIAL", "CUSTOMER", result.accountScope)) assertFalse(result.toString().contains(sensitive))
    }

    @Test fun nativeChallengeRoundTripsOpaqueLicenseBytesAndBindsRegistration() {
        val source = source(); val scope = source.widevineAccountScope()!!
        val expected = byteArrayOf(0, 1, 2, -1)
        server.enqueue(MockResponse().setBody(JSONObject().put("license", Base64.getEncoder().encodeToString(expected)).toString()))
        val challenge = byteArrayOf(12, 34, 56)
        assertArrayEquals(expected, runBlocking { source.requestWidevineLicense(asin, challenge, scope) })
        val request = server.takeRequest(); val body = JSONObject(request.body.readUtf8())
        assertEquals("/1.0/content/$asin/drmlicense", request.path)
        assertEquals("Widevine", body.getString("drm_type")); assertEquals("Download", body.getString("consumption_type"))
        assertEquals("Audible", body.getString("tenant_id"))
        assertArrayEquals(challenge, Base64.getDecoder().decode(body.getString("licenseChallenge")))
        assertEquals("ADP", request.getHeader("x-adp-token")); assertNotNull(request.getHeader("x-adp-signature"))
        register(serial = "OTHER-REGISTRATION")
        assertThrows(SourceException.AuthRequired::class.java) { runBlocking { source.requestWidevineLicense(asin, challenge, scope) } }
        assertEquals(1, server.requestCount)
    }

    @Test fun scopeSurvivesBearerRefreshButChangesWithRegistration() {
        val original = source().widevineAccountScope()!!
        assertTrue(original.matches(Regex("[0-9a-f]{64}")))
        register(access = "REFRESHED"); assertEquals(original, source().widevineAccountScope())
        register(adp = "NEW-ADP"); assertEquals(original, source().widevineAccountScope())
        register(serial = "NEW-REGISTRATION"); assertNotEquals(original, source().widevineAccountScope())
        store.delete("audible.registration.v1"); assertNull(source().widevineAccountScope())
    }

    @Test fun legacyRegistrationUnsupportedFormatAnd404AreFallbacksWithoutMutatingSignIn() {
        register(deviceType = AudibleProtocol.DEVICE_TYPE)
        assertNull(runBlocking { source().requestWidevineDownload(asin) }); assertEquals(0, server.requestCount)
        register()
        server.enqueue(MockResponse().setResponseCode(404))
        assertNull(runBlocking { source().requestWidevineDownload(asin) })
        assertNull(resolve(offer(drm = "Mpeg")))
        assertNull(resolve(offer(codec = "ec+3")))
        assertTrue(source().isAuthenticated()); assertEquals(3, server.requestCount)
    }

    @Test fun authRateAndEntitlementDenialsStopInsteadOfPretendingUnsupported() {
        for (code in listOf(401, 403)) {
            server.enqueue(MockResponse().setResponseCode(code))
            val failure = assertThrows(SourceException.AuthRequired::class.java) { runBlocking { source().requestWidevineDownload(asin) } }
            assertEquals(code, failure.httpStatus)
        }
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "17"))
        assertThrows(SourceException.RateLimited::class.java) { runBlocking { source().requestWidevineDownload(asin) } }
        for ((reason, expected) in listOf("NotOwned" to AudibleDownloadException.Reason.LICENSE_DENIED,
            "CustomerThrottled" to AudibleDownloadException.Reason.THROTTLED)) {
            val denied = JSONObject().put("content_license", JSONObject().put("status_code", "Denied")
                .put("license_denial_reasons", JSONArray().put(JSONObject().put("rejectionReason", reason))))
            server.enqueue(MockResponse().setBody(denied.toString()))
            val failure = assertThrows(AudibleDownloadException::class.java) { runBlocking { source().requestWidevineDownload(asin) } }
            assertEquals(expected, failure.reason)
        }
        assertTrue(source().isAuthenticated())
    }

    @Test fun invalidIdentityUrlAndJsonAreSafeFailures() {
        for (reply in listOf(offer(asinValue = "B099999999"), offer(url = "http://evil.example/file"),
            offer(url = "https://user:password@cdn.example/file"), "secret signed response {")) {
            server.enqueue(MockResponse().setBody(reply))
            val error = assertThrows(SourceException.SourceChanged::class.java) { runBlocking { source().requestWidevineDownload(asin) } }
            assertNull(error.cause); assertFalse(error.toString().contains("secret")); assertFalse(error.toString().contains("password"))
        }
    }

    @Test fun responseBoundsAndMalformedNativeLicenseAreRejected() {
        server.enqueue(MockResponse().setBody("x".repeat(AudibleWidevine.MAX_OFFER_BODY.toInt() + 1)))
        assertThrows(SourceException.SourceChanged::class.java) { runBlocking { source().requestWidevineDownload(asin) } }
        for (reply in listOf("{}", """{"license":"not base64!"}""", """{"license":"AA==","message":"PRIVATE ACCOUNT"}""")) {
            server.enqueue(MockResponse().setBody(reply))
            val error = assertThrows(SourceException.SourceChanged::class.java) { runBlocking { source().requestWidevineLicense(asin, byteArrayOf(1)) } }
            assertFalse(error.toString().contains("PRIVATE ACCOUNT")); assertNull(error.cause)
        }
    }

    @Test fun missingStableIdentityIsUnsupportedAndNumericVersionMatchesStringVersion() {
        val scope = source().widevineAccountScope()!!
        val original = AudibleWidevine.parseOffer(offer(), asin, scope)!!
        val changed = JSONObject(offer())
        val reference = changed.getJSONObject("content_license").getJSONObject("content_metadata").getJSONObject("content_reference")
        reference.put("file_version", 1)
        assertEquals(original.representationIdentity, AudibleWidevine.parseOffer(changed.toString(), asin, scope)!!.representationIdentity)
        reference.remove("file_version")
        assertNull(AudibleWidevine.parseOffer(changed.toString(), asin, scope))
        reference.put("version", "recording-version")
        assertNotNull(AudibleWidevine.parseOffer(changed.toString(), asin, scope))
    }

    @Test fun cancellationCancelsTheUnderlyingNativeLicenseHttpCall() = runBlocking {
        val canceled = CountDownLatch(1)
        val client = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun canceled(call: Call) { canceled.countDown() }
        }).build()
        val source = AudibleSource(store, client, { _ -> server.url("/") }, { now })
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val request = async(start = CoroutineStart.UNDISPATCHED) { source.requestWidevineLicense(asin, byteArrayOf(1)) }
        assertNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        request.cancelAndJoin()
        assertTrue(canceled.await(2, TimeUnit.SECONDS))
        assertTrue(request.isCancelled)
    }

    @Test fun challengeBoundsAreValidatedBeforeAnyNetworkRequest() {
        for (challenge in listOf(byteArrayOf(), ByteArray(AudibleWidevine.MAX_CHALLENGE_BYTES + 1))) {
            assertThrows(SourceException.SourceChanged::class.java) { runBlocking { source().requestWidevineLicense(asin, challenge) } }
        }
        assertEquals(0, server.requestCount)
    }
}
