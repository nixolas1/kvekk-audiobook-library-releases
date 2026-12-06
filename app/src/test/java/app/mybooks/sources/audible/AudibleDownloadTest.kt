package app.mybooks.sources.audible

import app.mybooks.sources.SourceException
import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class AudibleDownloadTest {
    private class Mem : SecretStore {
        val m = mutableMapOf<String, String>()
        override fun read(key: String) = m[key]
        override fun write(key: String, value: String) { m[key] = value }
        override fun delete(key: String) { m.remove(key) }
    }

    private lateinit var server: MockWebServer
    private val store = Mem()
    private val now = Instant.parse("2025-01-01T00:00:00Z")
    private val asin = "B012345678"
    private val key = "00112233445566778899aabbccddeeff"
    private val iv = "ffeeddccbbaa99887766554433221100"
    private val cdn = "https://cds.audible.com/download/obf/abc?token=SECRET-TOKEN"
    private val pem: String by lazy {
        val pkcs8 = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private.encoded
        "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(pkcs8) + "\n-----END PRIVATE KEY-----"
    }

    @Before fun up() { server = MockWebServer().apply { start() } }
    @After fun down() { server.shutdown() }

    private fun source() = AudibleSource(store, OkHttpClient(), { _ -> server.url("/") }, { now })

    private fun stored(extra: JSONObject.() -> Unit = {}) {
        store.write("audible.registration.v1", JSONObject().put("market", "us").put("adp", "ADP").put("key", pem)
            .put("access", "AT").put("refresh", "RT").put("exp", now.epochSecond + 3600).apply(extra).toString())
    }
    private fun withIds(): JSONObject.() -> Unit = { put("serial", "SERIAL0123").put("cid", "amzn1.account.CUST").put("dtype", "A2CZJZGLK2JJVM") }

    private fun voucher(plain: String = """{"key":"$key","iv":"$iv"}""", cust: String = "amzn1.account.CUST", deviceType: String = AudibleProtocol.DEVICE_TYPE): String {
        val d = MessageDigest.getInstance("SHA-256").digest((deviceType + "SERIAL0123" + cust + asin).toByteArray())
        val padded = plain.toByteArray().let { it + ByteArray((16 - it.size % 16) % 16) }
        val c = Cipher.getInstance("AES/CBC/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(d.copyOfRange(0, 16), "AES"), IvParameterSpec(d.copyOfRange(16, 32)))
        return Base64.getEncoder().encodeToString(c.doFinal(padded))
    }

    private fun license(
        status: String = "Granted", url: String? = cdn, v: String = voucher(), reasons: JSONArray? = null, licAsin: String = asin,
    ) = JSONObject().put("content_license", JSONObject()
        .put("status_code", status).put("asin", licAsin).put("license_response", v)
        .apply { reasons?.let { put("license_denial_reasons", it) } }
        .put("content_metadata", JSONObject()
            .put("content_url", JSONObject().apply { url?.let { put("offline_url", it) } })
            .put("content_reference", JSONObject().put("content_format", "AAX_44_128").put("runtime_length_ms", 3600000)))).toString()

    private fun download(body: String = license()): AudibleDownload {
        server.enqueue(MockResponse().setBody(body)); return runBlocking { source().requestDownload(asin) }
    }
    private fun failsWith(reason: AudibleDownloadException.Reason, run: () -> Unit) =
        assertEquals(reason, assertThrows(AudibleDownloadException::class.java, run).reason)

    @Test fun grantedLicenseYieldsUrlKeyIvAndDuration() {
        stored(withIds())
        val d = download()
        assertEquals(cdn, d.url); assertEquals(key, d.keyHex); assertEquals(iv, d.ivHex)
        assertEquals("$asin.aaxc", d.suggestedFilename); assertEquals(3600000L, d.durationMs)
    }

    @Test fun requestIsSignedPostWithLicenseBodyToMarketHost() {
        stored(withIds()); download()
        val r = server.takeRequest()
        assertEquals("POST", r.method); assertEquals("/1.0/content/$asin/licenserequest", r.path)
        assertEquals("ADP", r.getHeader("x-adp-token")); assertNotNull(r.getHeader("x-adp-signature"))
        assertEquals("Audible/3.56.2 (iPhone; iOS 15.0.0; Scale/3.00)", r.getHeader("User-Agent"))
        assertTrue(r.getHeader("X-Amzn-RequestId")!!.matches(Regex("[0-9A-F]{40}")))
        val b = JSONObject(r.body.readUtf8())
        assertEquals("Download", b.getString("consumption_type")); assertEquals("High", b.getString("quality"))
        assertEquals(listOf("Mpeg", "Adrm"), (0 until 2).map { b.getJSONArray("supported_drm_types").getString(it) })
    }

    @Test fun androidRegistrationUsesLibationRequestAndOwnDeviceVoucher() {
        stored { withIds()(this); put("dtype", AudibleProtocol.ANDROID_DEVICE_TYPE) }
        val result = download(license(v = voucher(deviceType = AudibleProtocol.ANDROID_DEVICE_TYPE)))
        assertEquals(key, result.keyHex)
        val request = server.takeRequest()
        assertNull(request.getHeader("X-Device-Type-Id"))
        assertFalse(request.getHeader("User-Agent").orEmpty().contains("iPhone"))
        val body = JSONObject(request.body.readUtf8())
        assertFalse(body.has("supported_drm_types"))
        assertEquals("Audible", body.getString("tenant_id"))
        assertEquals("mp4a.40.2", body.getJSONObject("supported_media_features").getJSONArray("codecs").getString(0))
        assertTrue(body.getString("response_groups").contains("chapter_info"))
    }

    @Test fun signatureCoversExactBodySent() {
        stored(withIds()); download()
        val r = server.takeRequest()
        val sigDate = r.getHeader("x-adp-signature")!!.substringAfter(':')
        assertTrue(sigDate.startsWith("2025-01-01T00:00:00"))
    }

    @Test fun backwardCompatibleStoredSignInStillWorksButAsksToSignInOnce() {
        stored()
        val s = source()
        assertTrue(s.isAuthenticated())
        failsWith(AudibleDownloadException.Reason.RESIGN_IN_REQUIRED) { runBlocking { s.requestDownload(asin) } }
        assertEquals(0, server.requestCount)
        assertTrue("session must be kept", s.isAuthenticated())
    }

    @Test fun signedOutAndBadAsin() {
        failsWith(AudibleDownloadException.Reason.SIGN_IN_REQUIRED) { runBlocking { source().requestDownload(asin) } }
        stored(withIds())
        failsWith(AudibleDownloadException.Reason.INVALID_ID) { runBlocking { source().requestDownload("../x") } }
        assertEquals(0, server.requestCount)
    }

    @Test fun registrationReplyKeepsSerialAndCustomerAndSurvivesRefresh() {
        val reply = JSONObject("""{"response":{"success":{"tokens":{"mac_dms":{"adp_token":"ADP","device_private_key":"K"},
            "bearer":{"access_token":"A","refresh_token":"R","expires_in":"60"}},
            "extensions":{"device_info":{"device_serial_number":"S9","device_type":"A2CZJZGLK2JJVM"},"customer_info":{"user_id":"amzn1.account.X"}}}}}""").toString()
        val c = AudibleSource.parseRegistration("us", reply, now, "SENT")
        assertEquals("S9", c.deviceSerial); assertEquals("amzn1.account.X", c.customerId)
        val noExt = AudibleSource.parseRegistration("us", reply.replace("extensions", "x"), now, "SENT")
        assertEquals("SENT", noExt.deviceSerial); assertNull(noExt.customerId)
        assertFalse(c.toString().contains("S9")); assertFalse(c.toString().contains("account"))
    }

    @Test fun expiredAccessTokenDoesNotBlockSignedLicenseRequest() {
        stored { put("exp", now.epochSecond - 10); withIds()(this) }
        download(); assertEquals(1, server.requestCount)
    }

    @Test fun deniedWithReasonsAndDeniedWithout() {
        stored(withIds())
        server.enqueue(MockResponse().setBody(license("Denied", reasons = JSONArray().put(JSONObject().put("message", "SECRET")))))
        failsWith(AudibleDownloadException.Reason.LICENSE_DENIED) { runBlocking { source().requestDownload(asin) } }
        server.enqueue(MockResponse().setBody(license("Denied")))
        failsWith(AudibleDownloadException.Reason.NOT_OWNED) { runBlocking { source().requestDownload(asin) } }
    }

    @Test fun throttlingTriesOwnedAaxOnceAndKeepsSignInWithoutRetryingLicense() {
        stored(withIds())
        val reasons = JSONArray()
            .put(JSONObject().put("rejectionReason", "RequesterEligibility").put("validationType", "Membership"))
            .put(JSONObject().put("rejectionReason", "customerthrottled").put("validationType", "Ownership")
                .put("message", "SECRET account and URL"))
        server.enqueue(MockResponse().setBody(license("Denied", reasons = reasons)))
        server.enqueue(MockResponse().setBody("""{"item":{"asin":"$asin","available_codecs":[]}}"""))
        val s = source()
        val e = assertThrows(AudibleDownloadException::class.java) { runBlocking { s.requestDownload(asin) } }
        assertEquals(AudibleDownloadException.Reason.AAX_UNAVAILABLE, e.reason)
        assertFalse(e.message!!.contains("SECRET"))
        assertTrue(s.isAuthenticated())
        assertEquals(2, server.requestCount)
        assertEquals("POST", server.takeRequest().method)
        assertEquals("GET", server.takeRequest().method)
    }

    @Test fun titleWithoutLegacyAudioCanTryStandardOnceDuringCooldown() {
        stored(withIds())
        store.write("audible.aax-cooldown.v1", JSONObject().put("serial", "SERIAL0123").put("until", now.epochSecond + 3600)
            .put("denied", JSONArray(listOf("B000000000"))).toString())
        server.enqueue(MockResponse().setBody("""{"item":{"asin":"$asin","available_codecs":[]}}"""))
        server.enqueue(MockResponse().setBody(license()))
        assertEquals(key, runBlocking { source().requestDownload(asin) }.keyHex)
        assertEquals("GET", server.takeRequest().method)
        assertEquals("POST", server.takeRequest().method)
    }

    @Test fun unavailableLegacyAndThrottledTitleDoNotRepeatEitherRequest() {
        stored(withIds())
        store.write("audible.aax-cooldown.v1", JSONObject().put("serial", "SERIAL0123").put("until", now.epochSecond + 3600)
            .put("denied", JSONArray(listOf("B000000000"))).toString())
        server.enqueue(MockResponse().setBody("""{"item":{"asin":"$asin","available_codecs":[]}}"""))
        server.enqueue(MockResponse().setBody(license("Denied", reasons = JSONArray().put(JSONObject().put("rejectionReason", "CustomerThrottled")))))
        failsWith(AudibleDownloadException.Reason.AAX_UNAVAILABLE) { runBlocking { source().requestDownload(asin) } }
        assertEquals(2, server.requestCount)
        server.enqueue(MockResponse().setBody("""{"item":{"asin":"$asin","available_codecs":[]}}"""))
        failsWith(AudibleDownloadException.Reason.AAX_UNAVAILABLE) { runBlocking { source().requestDownload(asin) } }
        assertEquals(3, server.requestCount)
    }

    @Test fun unreadableCooldownDoesNotBreakAValidRegistration() {
        stored(withIds())
        val brokenOptionalState = object : SecretStore {
            override fun read(key: String): String? = if (key == "audible.aax-cooldown.v1") throw IllegalStateException("unreadable") else store.read(key)
            override fun write(key: String, value: String) = store.write(key, value)
            override fun delete(key: String) = store.delete(key)
        }
        server.enqueue(MockResponse().setBody(license()))
        assertEquals(key, runBlocking { AudibleSource(brokenOptionalState, OkHttpClient(), { server.url("/") }, { now }).requestDownload(asin) }.keyHex)
    }

    @Test fun http403IsNotOwnedAndKeepsSignIn() {
        stored(withIds()); server.enqueue(MockResponse().setResponseCode(403).setBody("SECRET"))
        val s = source()
        failsWith(AudibleDownloadException.Reason.NOT_OWNED) { runBlocking { s.requestDownload(asin) } }
        assertTrue(s.isAuthenticated())
    }

    @Test fun http401RateLimitServerErrorAndNonJson() {
        stored(withIds()); val s = source()
        server.enqueue(MockResponse().setResponseCode(401))
        assertThrows(SourceException.AuthRequired::class.java) { runBlocking { s.requestDownload(asin) } }
        assertTrue(s.isAuthenticated())
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "7"))
        assertEquals(7, assertThrows(SourceException.RateLimited::class.java) { runBlocking { s.requestDownload(asin) } }.retryAfterSeconds)
        server.enqueue(MockResponse().setResponseCode(500))
        assertThrows(SourceException.BadStatus::class.java) { runBlocking { s.requestDownload(asin) } }
        server.enqueue(MockResponse().setBody("<html>"))
        assertThrows(SourceException.SourceChanged::class.java) { runBlocking { s.requestDownload(asin) } }
    }

    @Test fun redirectIsRefused() {
        stored(withIds()); server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://evil.example/x"))
        assertThrows(SourceException.SourceChanged::class.java) { runBlocking { source().requestDownload(asin) } }
    }

    @Test fun wrongCustomerIdGivesBadVoucherWithoutLeaking() {
        stored(withIds()); server.enqueue(MockResponse().setBody(license(v = voucher(cust = "other"))))
        val e = assertThrows(AudibleDownloadException::class.java) { runBlocking { source().requestDownload(asin) } }
        assertEquals(AudibleDownloadException.Reason.BAD_VOUCHER, e.reason)
        listOf(key, iv, "SERIAL0123", "SECRET-TOKEN", "CUST").forEach { assertFalse(e.message!!.contains(it)) }
    }

    @Test fun malformedVouchersRejected() {
        stored(withIds())
        for (v in listOf("", "!!!", Base64.getEncoder().encodeToString(ByteArray(15)), voucher("""{"key":"short","iv":"$iv"}"""), voucher("""{"nokey":1}"""))) {
            server.enqueue(MockResponse().setBody(license(v = v)))
            failsWith(AudibleDownloadException.Reason.BAD_VOUCHER) { runBlocking { source().requestDownload(asin) } }
        }
    }

    @Test fun trailingFieldFallbackParsesLikeReference() {
        stored(withIds())
        val d = download(license(v = voucher("""{"key":"$key","iv":"$iv","rules":[{broken""")))
        assertEquals(key, d.keyHex)
    }

    @Test fun licenseForDifferentAsinRejected() {
        stored(withIds()); server.enqueue(MockResponse().setBody(license(licAsin = "B000000000")))
        failsWith(AudibleDownloadException.Reason.BAD_VOUCHER) { runBlocking { source().requestDownload(asin) } }
    }

    @Test fun contentUrlValidation() {
        stored(withIds())
        failsWith(AudibleDownloadException.Reason.NO_CONTENT_URL) { server.enqueue(MockResponse().setBody(license(url = null))); runBlocking { source().requestDownload(asin) } }
        for (u in listOf(
            "http://cds.audible.com/x", "https://user:pw@cds.audible.com/x", "https://cds.audible.com:8443/x", "https://127.0.0.1/x",
            "https://[::1]/x", "https://localhost/x", "ftp://cds.audible.com/x", "https://cds.audible.com/x#frag", "file:///etc/passwd", "https://intranet/x", "https://a.b.local/x",
        )) {
            server.enqueue(MockResponse().setBody(license(url = u)))
            failsWith(AudibleDownloadException.Reason.BAD_URL) { runBlocking { source().requestDownload(asin) } }
        }
    }

    @Test fun downloadToStringRedactedAndNothingPersisted() {
        stored(withIds()); val before = store.m.toMap()
        val d = download()
        listOf(key, iv, "SECRET-TOKEN", "cds.audible.com").forEach { assertFalse(d.toString().contains(it)) }
        assertEquals(before, store.m)
    }
}
