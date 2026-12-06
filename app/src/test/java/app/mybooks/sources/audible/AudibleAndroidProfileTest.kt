package app.mybooks.sources.audible

import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.KeyPairGenerator
import java.time.Instant
import java.util.Base64
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

private class ProfileStore : SecretStore {
    val m = mutableMapOf<String, String>()
    override fun read(key: String) = m[key]
    override fun write(key: String, value: String) { m[key] = value }
    override fun delete(key: String) { m.remove(key) }
}

class AudibleAndroidProfileTest {
    private lateinit var server: MockWebServer
    private val store = ProfileStore()
    private var now = Instant.parse("2025-01-01T00:00:00Z")
    private val us = AudibleMarkets.US
    private val env = AudibleProtocol.FrcEnvironment("01:00", "203.0.113.7")
    private val pem: String by lazy {
        val pkcs8 = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private.encoded
        "-----BEGIN PRIVATE KEY-----\n${Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(pkcs8)}\n-----END PRIVATE KEY-----"
    }

    @Before fun up() { server = MockWebServer().apply { start() } }
    @After fun down() { server.shutdown() }

    private fun source() = AudibleSource(store, OkHttpClient(), { _ -> server.url("/") }, { now }, AudibleDeviceMetadata.UPSTREAM_EMULATOR) { env }

    private fun reply(access: String = "AT1", refresh: String = "RT1", deviceType: String? = null, expires: Int = 3600): String {
        val ext = deviceType?.let { ""","extensions":{"device_info":{"device_type":"$it"}}""" } ?: ""
        return """{"response":{"success":{"tokens":{
            "mac_dms":{"adp_token":"ADP-$access","device_private_key":${JSONObject.quote(pem)}},
            "bearer":{"access_token":"$access","refresh_token":"$refresh","expires_in":$expires}}$ext}}}"""
    }

    private fun callback(host: String, code: String = "CODE123") =
        "https://$host/ap/maplanding?openid.oa2.authorization_code=$code&openid.mode=id_res"

    private fun signIn(s: AudibleSource, profile: AudibleProfile, response: MockResponse, vararg afterwards: MockResponse) = runBlocking {
        val req = s.beginLogin("us", profile)
        server.enqueue(response)
        afterwards.forEach(server::enqueue)
        s.completeLogin(callback(req.callbackHost))
    }

    private fun storedDeviceType() = JSONObject(store.read("audible.registration.v1")!!).optString("dtype")
    private fun storedAccess() = JSONObject(store.read("audible.registration.v1")!!).getString("access")

    // ---- profile selection ----
    @Test fun newSignInsUseAndroidByDefault() {
        val request = source().beginLogin("us")
        val url = request.url.toHttpUrl()
        assertEquals("www.audible.com", request.callbackHost)
        assertEquals(setOf("www.amazon.com", "www.audible.com"), request.allowedLoginHosts)
        assertEquals("https://www.audible.com/ap/maplanding", url.queryParameter("openid.return_to"))
    }

    @Test fun alternateIphoneProfileKeepsAmazonCallback() {
        val req = source().beginLogin("us", AudibleProfile.IPHONE)
        val url = req.url.toHttpUrl()
        assertEquals(setOf("www.amazon.com"), req.allowedLoginHosts)
        assertEquals("www.amazon.com", req.callbackHost)
        assertEquals("https://www.amazon.com/ap/maplanding", url.queryParameter("openid.return_to"))
        assertEquals("amzn_audible_ios_us", url.queryParameter("openid.assoc_handle"))
        assertEquals("amzn_audible_ios", url.queryParameter("pageId"))
        assertEquals("true", url.queryParameter("forceMobileLayout"))
        assertNull(url.queryParameter("disableLoginPrepopulate"))
    }

    @Test fun legacyRegistrationIdentityIsPreserved() {
        assertEquals(AudibleProfile.IPHONE, AudibleProfile.entries.first())
        assertEquals(AudibleProfile.ANDROID, AudibleProfile.byId("android"))
        assertEquals(AudibleProfile.IPHONE, AudibleProfile.forDeviceType(null))
        assertEquals(AudibleProfile.IPHONE, AudibleProfile.forDeviceType("unknown"))
        assertEquals(AudibleProfile.ANDROID, AudibleProfile.forDeviceType("A10KISP2GWF0E4"))
    }

    // ---- serial and client id ----
    @Test fun serialFormatsDifferPerProfile() {
        repeat(20) {
            assertTrue(AudibleProtocol.newSerial(AudibleProfile.ANDROID).matches(Regex("[0-9a-f]{20}")))
            assertTrue(AudibleProtocol.newSerial(AudibleProfile.IPHONE).matches(Regex("[0-9A-F]{32}")))
        }
    }

    @Test fun clientIdUsesTheProfileDeviceType() {
        val hex = { s: String -> s.toByteArray().joinToString("") { "%02x".format(it) } }
        assertEquals(hex("abc#A10KISP2GWF0E4"), AudibleProtocol.clientId("abc", AudibleProfile.ANDROID))
        assertEquals(hex("abc#A2CZJZGLK2JJVM"), AudibleProtocol.clientId("abc"))
    }

    // ---- login URL and hosts ----
    @Test fun androidLoginUrlMatchesUpstream() {
        val req = source().beginLogin("de", AudibleProfile.ANDROID)
        val url = req.url.toHttpUrl()
        assertEquals("www.amazon.de", url.host)
        assertEquals("/ap/signin", url.encodedPath)
        assertEquals("https://www.audible.de/ap/maplanding", url.queryParameter("openid.return_to"))
        assertEquals("amzn_audible_android_aui_de", url.queryParameter("openid.assoc_handle"))
        assertEquals("amzn_audible_android_aui_v2_dark_de", url.queryParameter("pageId"))
        assertEquals("1", url.queryParameter("disableLoginPrepopulate"))
        assertNull(url.queryParameter("forceMobileLayout"))
        assertEquals("AN7V1F1VY261K", url.queryParameter("marketPlaceId"))
        assertEquals("device_auth_access", url.queryParameter("openid.oa2.scope"))
        assertEquals("S256", url.queryParameter("openid.oa2.code_challenge_method"))
        assertEquals("0", url.queryParameter("openid.pape.max_auth_age"))
        val clientId = url.queryParameter("openid.oa2.client_id")!!.removePrefix("device:")
        val decoded = String(clientId.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        assertTrue(decoded.matches(Regex("[0-9a-f]{20}#A10KISP2GWF0E4")))
        assertEquals(linkedSetOf("www.amazon.de", "www.audible.de"), req.allowedLoginHosts)
        assertEquals("www.audible.de", req.callbackHost)
    }

    // ---- callback validation per profile ----
    private fun rejects(profile: AudibleProfile, cb: String, reason: AudibleLoginException.Reason) {
        val s = source(); s.beginLogin("us", profile)
        val e = assertThrows(AudibleLoginException::class.java) { runBlocking { s.completeLogin(cb) } }
        assertEquals(reason, e.reason)
        assertEquals(0, server.requestCount)
        assertFalse(s.isAuthenticated())
    }

    @Test fun androidAcceptsOnlyAudibleCallbackHost() {
        assertEquals("C", AudibleProtocol.extractCode(us, callback("www.audible.com", "C"), AudibleProfile.ANDROID))
        rejects(AudibleProfile.ANDROID, callback("www.amazon.com"), AudibleLoginException.Reason.INVALID_CALLBACK)
        rejects(AudibleProfile.ANDROID, callback("www.audible.co.uk"), AudibleLoginException.Reason.INVALID_CALLBACK)
        rejects(AudibleProfile.ANDROID, callback("www.audible.com.evil.example"), AudibleLoginException.Reason.INVALID_CALLBACK)
        rejects(AudibleProfile.ANDROID, callback("audible.com"), AudibleLoginException.Reason.INVALID_CALLBACK)
        rejects(AudibleProfile.ANDROID, "https://www.audible.com@evil.example/ap/maplanding?openid.oa2.authorization_code=x", AudibleLoginException.Reason.INVALID_CALLBACK)
        rejects(AudibleProfile.ANDROID, callback("www.audible.com").replace("https", "http"), AudibleLoginException.Reason.INVALID_CALLBACK)
        rejects(AudibleProfile.ANDROID, callback("www.audible.com").replace("maplanding", "signin"), AudibleLoginException.Reason.INVALID_CALLBACK)
        rejects(AudibleProfile.ANDROID, callback("www.audible.com") + "&openid.oa2.authorization_code=Z", AudibleLoginException.Reason.MISSING_CODE)
    }

    @Test fun iphoneStillRejectsTheAudibleCallbackHost() =
        rejects(AudibleProfile.IPHONE, callback("www.audible.com"), AudibleLoginException.Reason.INVALID_CALLBACK)

    // ---- registration bodies ----
    private fun androidBody(serial: String = "0123456789abcdef0123"): JSONObject =
        AudibleProtocol.registrationBody(AudibleProfile.ANDROID, us, serial, "VERIFIER", "CODE", AudibleDeviceMetadata.UPSTREAM_EMULATOR, env)

    @Test fun androidRegistrationBodyMatchesUpstream() {
        val serial = "0123456789abcdef0123"
        val b = androidBody(serial)
        assertEquals(setOf("requested_token_type", "cookies", "user_context_map", "registration_data", "auth_data", "requested_extensions", "device_metadata"), b.keys().asSequence().toSet())
        assertEquals("www.amazon.com", b.getJSONObject("cookies").getString("domain"))
        assertEquals(0, b.getJSONObject("cookies").getJSONArray("website_cookies").length())
        val reg = b.getJSONObject("registration_data")
        assertEquals("DeviceLegacy", reg.getString("domain"))
        assertEquals("A10KISP2GWF0E4", reg.getString("device_type"))
        assertEquals(serial, reg.getString("device_serial"))
        assertEquals("com.audible.application", reg.getString("app_name"))
        assertEquals("2090263407", reg.getString("app_version"))
        assertEquals("sdk_gphone64_x86_64", reg.getString("device_model"))
        assertEquals("""google\/raven\/raven:14\/UPB5.230623.003\/10615560:user\/release-keys""", reg.getString("os_version"))
        assertEquals("130050002", reg.getString("software_version"))
        assertEquals("%FIRST_NAME%%FIRST_NAME_POSSESSIVE_STRING%%DUPE_STRATEGY_1ST%Audible for Android", reg.getString("device_name"))
        val auth = b.getJSONObject("auth_data")
        assertEquals("true", auth.getString("use_global_authentication"))
        assertEquals("DeviceLegacy", auth.getString("client_domain"))
        assertEquals("SHA-256", auth.getString("code_algorithm"))
        assertEquals(AudibleProtocol.clientId(serial, AudibleProfile.ANDROID), auth.getString("client_id"))
        val meta = b.getJSONObject("device_metadata")
        assertEquals("android", meta.getString("device_os_family"))
        assertEquals("A10KISP2GWF0E4", meta.getString("device_type"))
        assertEquals(serial, meta.getString("device_serial"))
        assertEquals("Google", meta.getString("manufacturer"))
        assertEquals("sdk_gphone64_x86_64", meta.getString("model"))
        assertEquals("34", meta.getString("os_version"))
        assertEquals("sdk_gphone64_x86_64", meta.getString("product"))
    }

    @Test fun iphoneRegistrationBodyIsUnchanged() {
        val b = AudibleProtocol.registrationBody(AudibleProfile.IPHONE, us, "ABCDEF", "V", "C", AudibleDeviceMetadata.UPSTREAM_EMULATOR, env)
        assertEquals(setOf("requested_token_type", "cookies", "registration_data", "auth_data", "requested_extensions"), b.keys().asSequence().toSet())
        assertEquals(".amazon.com", b.getJSONObject("cookies").getString("domain"))
        val reg = b.getJSONObject("registration_data")
        assertEquals("Device", reg.getString("domain"))
        assertEquals("A2CZJZGLK2JJVM", reg.getString("device_type"))
        assertEquals("iPhone", reg.getString("device_model"))
        assertFalse(b.getJSONObject("auth_data").has("use_global_authentication"))
    }

    // ---- frc ----
    private fun key(serial: String, salt: String) = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
        .generateSecret(PBEKeySpec(serial.toCharArray(), salt.toByteArray(), 1000, 128)).encoded

    /** Mirrors AudibleApi `FrcEncoder.Decode`, including its signature check. */
    private fun decodeFrc(serial: String, encoded: String): String {
        val bytes = Base64.getDecoder().decode(encoded)
        assertEquals(0, bytes[0].toInt())
        val sig = bytes.copyOfRange(1, 9); val iv = bytes.copyOfRange(9, 25); val data = bytes.copyOfRange(25, bytes.size)
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key(serial, "HmacSHA256"), "HmacSHA256")) }.doFinal(iv + data).copyOf(8)
        assertArrayEquals(mac, sig)
        val gz = Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key(serial, "AES/CBC/PKCS7Padding"), "AES"), IvParameterSpec(iv))
        }.doFinal(data)
        return GZIPInputStream(ByteArrayInputStream(gz)).readBytes().toString(Charsets.UTF_8)
    }

    @Test fun frcDecodesToUpstreamDeviceInfoUnderTheSerialKey() {
        val serial = "0123456789abcdef0123"
        val frc = androidBody(serial).getJSONObject("user_context_map").getString("frc")
        val json = decodeFrc(serial, frc)
        val parsed = JSONObject(json)
        assertEquals(
            listOf("ApplicationName", "ApplicationVersion", "DeviceOSVersion", "DeviceName", "ScreenWidthPixels", "ThirdPartyDeviceId",
                "FirstPartyDeviceId", "ScreenHeightPixels", "DeviceLanguage", "TimeZone", "Carrier", "IpAddress"),
            Regex("\"([A-Za-z]+)\":").findAll(json).map { it.groupValues[1] }.toList(),
        )
        assertEquals("com.audible.application", parsed.getString("ApplicationName"))
        assertEquals("2090263407", parsed.getString("ApplicationVersion"))
        assertEquals("""google\/raven\/raven:14\/UPB5.230623.003\/10615560:user\/release-keys""", parsed.getString("DeviceOSVersion"))
        assertEquals("""ranchu\/Google\/sdk_gphone64_x86_64""", parsed.getString("DeviceName"))
        assertEquals("1080", parsed.getString("ScreenWidthPixels")); assertEquals("2400", parsed.getString("ScreenHeightPixels"))
        assertEquals(serial, parsed.getString("ThirdPartyDeviceId")); assertEquals(serial, parsed.getString("FirstPartyDeviceId"))
        assertEquals("en-US", parsed.getString("DeviceLanguage")); assertEquals("01:00", parsed.getString("TimeZone"))
        assertEquals("T-Mobile", parsed.getString("Carrier")); assertEquals("203.0.113.7", parsed.getString("IpAddress"))
        assertThrows(AssertionError::class.java) { decodeFrc("ffffffffffffffffffff", frc) }
    }

    @Test fun frcIsFreshPerBodyAndNotTheIphoneRandomBlob() {
        val a = androidBody().getJSONObject("user_context_map").getString("frc")
        val b = androidBody().getJSONObject("user_context_map").getString("frc")
        assertNotEquals(a, b)
        assertTrue(a.endsWith("=") || a.length % 4 == 0)
    }

    @Test fun formatOffsetFollowsUpstream() {
        assertEquals("00:00", AudibleProtocol.formatOffset(0))
        assertEquals("01:00", AudibleProtocol.formatOffset(3600))
        assertEquals("-05:00", AudibleProtocol.formatOffset(-5 * 3600))
        assertEquals("05:30", AudibleProtocol.formatOffset(19800))
    }

    @Test fun marketLanguagesMatchUpstreamLocales() {
        assertEquals(
            listOf("en-US", "en-GB", "de-DE", "en-CA", "pt-BR", "fr-FR", "it-IT", "es-ES", "en-AU", "en-IN", "ja-JP"),
            AudibleMarkets.all.map { it.language },
        )
    }

    // ---- real android.os.Build supplied from outside the protocol ----
    @Test fun buildValuesAreMappedWithUpstreamEscaping() {
        val m = AudibleDeviceMetadata.fromBuild("google/husky/husky:14/AP1A/123:user/release-keys", 34, "Pixel 8 Pro", "Google", "husky", "husky")
        assertEquals("""google\/husky\/husky:14\/AP1A\/123:user\/release-keys""", m.fingerprint)
        assertEquals("34", m.sdkLevel)
        assertEquals("""husky\/Google\/Pixel 8 Pro""", m.frcDeviceName)
        val b = AudibleProtocol.registrationBody(AudibleProfile.ANDROID, us, "0123456789abcdef0123", "V", "C", m, env)
        assertEquals("Pixel 8 Pro", b.getJSONObject("registration_data").getString("device_model"))
        assertEquals("husky", b.getJSONObject("device_metadata").getString("product"))
    }

    // ---- login flow ----
    @Test fun androidLoginSendsAndroidBodyAndPersistsReturnedDeviceType() {
        val s = source()
        signIn(s, AudibleProfile.ANDROID, MockResponse().setBody(reply(deviceType = "A10KISP2GWF0E4")))
        val rec = server.takeRequest()
        assertEquals("/auth/register", rec.path)
        val body = JSONObject(rec.body.readUtf8())
        assertEquals("A10KISP2GWF0E4", body.getJSONObject("registration_data").getString("device_type"))
        assertTrue(body.getJSONObject("registration_data").getString("device_serial").matches(Regex("[0-9a-f]{20}")))
        assertTrue(body.getJSONObject("user_context_map").getString("frc").isNotEmpty())
        assertEquals("A10KISP2GWF0E4", storedDeviceType())
        assertTrue(s.isAuthenticated())
    }

    @Test fun returnedDeviceTypeWinsAndSentTypeIsTheFallback() {
        assertEquals("A10KISP2GWF0E4", AudibleSource.parseRegistration("us", reply(deviceType = "A10KISP2GWF0E4"), now, "s", "A2CZJZGLK2JJVM").deviceType)
        assertEquals("A10KISP2GWF0E4", AudibleSource.parseRegistration("us", reply(), now, "s", "A10KISP2GWF0E4").deviceType)
        assertNull(AudibleSource.parseRegistration("us", reply(), now, "s").deviceType)
    }

    @Test fun failedLoginKeepsOldCredentialsAndDeregistersNothing() {
        val s = source()
        signIn(s, AudibleProfile.IPHONE, MockResponse().setBody(reply("OLD", "ROLD")))
        server.takeRequest()
        val old = store.read("audible.registration.v1")
        assertThrows(AudibleLoginException::class.java) { signIn(s, AudibleProfile.ANDROID, MockResponse().setResponseCode(400)) }
        assertEquals(old, store.read("audible.registration.v1"))
        assertEquals("/auth/register", server.takeRequest().path)
        assertEquals(2, server.requestCount)
    }

    @Test fun successfulLoginDeregistersOnlyTheSupersededDeviceWithoutDeregisteringAll() {
        val s = source()
        signIn(s, AudibleProfile.IPHONE, MockResponse().setBody(reply("OLD", "ROLD")))
        server.takeRequest()
        signIn(s, AudibleProfile.ANDROID, MockResponse().setBody(reply("NEW", "RNEW", "A10KISP2GWF0E4")), MockResponse().setBody("{}"))
        assertEquals("/auth/register", server.takeRequest().path)
        val dereg = server.takeRequest()
        assertEquals("/auth/deregister", dereg.path)
        assertEquals("OLD", dereg.getHeader("x-amz-access-token"))
        assertFalse(JSONObject(dereg.body.readUtf8()).getBoolean("deregister_all_existing_accounts"))
        assertEquals("NEW", storedAccess())
        assertEquals("A10KISP2GWF0E4", storedDeviceType())
    }

    @Test fun expiredSupersededSessionRefreshesWithoutTouchingTheNewOne() {
        val s = source()
        signIn(s, AudibleProfile.IPHONE, MockResponse().setBody(reply("OLD", "ROLD", expires = 10)))
        server.takeRequest()
        signIn(s, AudibleProfile.ANDROID, MockResponse().setBody(reply("NEW", "RNEW", "A10KISP2GWF0E4")),
            MockResponse().setBody("""{"access_token":"OLD2","expires_in":"3600"}"""), MockResponse().setBody("{}"))
        server.takeRequest()
        val token = server.takeRequest()
        assertEquals("/auth/token", token.path)
        assertTrue(token.body.readUtf8().contains("source_token=ROLD"))
        assertEquals("OLD2", server.takeRequest().getHeader("x-amz-access-token"))
        assertEquals("NEW", storedAccess())
        assertEquals("RNEW", JSONObject(store.read("audible.registration.v1")!!).getString("refresh"))
    }

    @Test fun deregisterFailureNeverUndoesTheNewSignIn() {
        val s = source()
        signIn(s, AudibleProfile.IPHONE, MockResponse().setBody(reply("OLD", "ROLD")))
        server.takeRequest()
        signIn(s, AudibleProfile.ANDROID, MockResponse().setBody(reply("NEW", "RNEW", "A10KISP2GWF0E4")), MockResponse().setResponseCode(500))
        assertEquals("NEW", storedAccess())
        assertTrue(s.isAuthenticated())
    }

    @Test fun firstSignInDeregistersNothing() {
        signIn(source(), AudibleProfile.ANDROID, MockResponse().setBody(reply(deviceType = "A10KISP2GWF0E4")))
        assertEquals(1, server.requestCount)
    }

    @Test fun androidRefreshReportsTheAndroidApp() {
        val s = source()
        signIn(s, AudibleProfile.ANDROID, MockResponse().setBody(reply(expires = 10, deviceType = "A10KISP2GWF0E4")))
        server.takeRequest()
        server.enqueue(MockResponse().setBody("""{"access_token":"AT2","expires_in":"3600"}"""))
        server.enqueue(MockResponse().setBody("{}"))
        runBlocking { s.logout() }
        val form = server.takeRequest().body.readUtf8()
        assertTrue(form, form.contains("app_name=com.audible.application") && form.contains("app_version=2090263407"))
    }

    @Test fun credentialsStayRedacted() {
        val c = AudibleSource.parseRegistration("us", reply(), now, "serial", "A10KISP2GWF0E4")
        assertFalse(c.toString().contains("A10KISP2GWF0E4")); assertFalse(c.toString().contains("serial"))
    }
}
