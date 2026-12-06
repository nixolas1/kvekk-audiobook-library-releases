package app.mybooks.sources.kobo

import app.mybooks.sources.auth.SecretStore
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class KoboAccountTest {
    private class Secrets : SecretStore {
        val values = mutableMapOf<String, String>()
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }
    private class ProtocolFixture : Interceptor {
        val requests = mutableListOf<Request>()
        var foreignPoll = false
        var foreignSync = false
        var complete = false
        var authFailures = 0
        var onRefresh: (() -> Unit)? = null
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            requests.add(request)
            val path = request.url.encodedPath
            var code = 200
            if (path == "/v1/auth/refresh") onRefresh?.invoke()
            val body = when (path) {
                "/ActivateOnWeb" -> """<div data-poll-endpoint="${if (foreignPoll) "https://evil.test/no/nb/activateonweb/poll" else "/no/nb/activateonweb/poll"}"></div><img src="qrcodegenerator/generate?x=%26code%3D123456">"""
                "/no/nb/activateonweb/poll" -> if (!complete) """{"Status":"Pending"}""" else """{"Status":"Complete","RedirectUrl":"kobo://UserAuthenticated?userKey=fixture-user-key&userId=user"}"""
                "/v1/auth/device", "/v1/auth/refresh" -> """{"TokenType":"Bearer","AccessToken":"fixture-access","RefreshToken":"fixture-refresh"}"""
                "/v1/initialization" -> if (authFailures++ == 0) { code = 401; "{}" } else """{"Resources":{"library_sync":"${if (foreignSync) "https://evil.test/v1/library/sync" else "https://storeapi.kobo.com/v1/library/sync"}"}}"""
                "/v1/library/sync" -> """[{"NewEntitlement":{"AudiobookEntitlement":{"Accessibility":"Full"},"AudiobookMetadata":{"RevisionId":"owned","Title":"Fixture owned audiobook","DownloadUrls":[{"DRMType":"None","Url":"https://storedownloads.kobo.com/download"}]}}}]"""
                else -> throw AssertionError("Unexpected protocol request")
            }
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }
    }
    @Test fun userApprovesActivationThenRefreshesAndSyncsLibrary() = runBlocking {
        val secrets = Secrets()
        val fixture = ProtocolFixture()
        val account = KoboAccount(secrets, OkHttpClient.Builder().addInterceptor(fixture).build())
        val activation = account.beginActivation()
        assertEquals("123456", activation.code)
        assertEquals("https://www.kobo.com/activate", activation.verificationUrl)
        assertFalse(account.pollActivation())
        assertFalse(account.isSignedIn())
        fixture.complete = true
        assertTrue(account.pollActivation())
        assertTrue(account.isSignedIn())
        assertEquals("Fixture owned audiobook", account.library().single().title)
        val refreshCount = fixture.requests.count { it.url.encodedPath == "/v1/auth/refresh" }
        assertEquals("fixture-access", account.accessToken())
        assertEquals(refreshCount, fixture.requests.count { it.url.encodedPath == "/v1/auth/refresh" })
        assertTrue(fixture.requests.any { it.url.encodedPath == "/v1/auth/refresh" })
        fixture.requests.filter { it.url.host == "auth.kobobooks.com" }.forEach { assertNull(it.header("Authorization")) }
        assertTrue(fixture.requests.all { it.header("User-Agent")?.startsWith("Kvekk/") == true })
        val device = fixture.requests.first { it.url.encodedPath == "/v1/auth/device" }
        val buffer = okio.Buffer(); device.body!!.writeTo(buffer)
        val posted = JSONObject(buffer.readUtf8())
        assertEquals(64, posted.getString("DeviceId").length)
        assertEquals("fixture-user-key", posted.getString("UserKey"))
        assertFalse(secrets.values.values.single().contains("fixture-user-key"))
        account.disconnect()
        assertFalse(account.isSignedIn())
    }
    @Test fun disconnectDuringRefreshCannotRestoreAccount() = runBlocking {
        val fixture = ProtocolFixture()
        val account = KoboAccount(Secrets(), OkHttpClient.Builder().addInterceptor(fixture).build())
        account.beginActivation(); fixture.complete = true; account.pollActivation()
        fixture.onRefresh = account::disconnect
        try { account.refreshAccessToken(); fail("Expected cancelled sign-in") } catch (_: IllegalStateException) { }
        assertFalse(account.isSignedIn())
    }

    @Test fun completionCallbackIsParsedLocallyWithStrictQueryValidation() {
        val account = KoboAccount(Secrets(), OkHttpClient())
        assertEquals("fixture key", account.activationUserKey("kobo://UserAuthenticated?userKey=fixture%20key"))
        assertEquals("fixture", account.activationUserKey("/callback?userKey=fixture"))
        assertEquals("fixture", account.activationUserKey("https://any-origin.invalid/callback?userKey=fixture"))
        listOf(
            "kobo://UserAuthenticated?userKey=one&userKey=two",
            "/callback?userKey=one&%75serKey=two",
            "/callback?other=one", "/callback?userKey=", "/callback?userKey=%0A",
            "/callback?userKey=%ZZ", "not a URI?userKey=fixture",
        ).forEach { value ->
            try { account.activationUserKey(value); fail("Expected malformed completion rejection") }
            catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun foreignPollAndLibraryResourcesNeverReceiveRequests() = runBlocking {
        val fixture = ProtocolFixture().apply { foreignPoll = true }
        val account = KoboAccount(Secrets(), OkHttpClient.Builder().addInterceptor(fixture).build())
        try { account.beginActivation(); fail("Expected rejected poll") } catch (_: IllegalArgumentException) { }
        assertEquals(1, fixture.requests.size)
        fixture.foreignPoll = false
        account.beginActivation(); fixture.complete = true; account.pollActivation()
        fixture.foreignSync = true
        try { account.library(); fail("Expected rejected resource") } catch (_: IllegalArgumentException) { }
        assertTrue(fixture.requests.none { it.url.host == "evil.test" })
    }
}
