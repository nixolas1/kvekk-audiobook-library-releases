package app.mybooks.sources.libro

import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class LibroAccountTest {
    private class Secrets : SecretStore {
        val values = mutableMapOf<String, String>()
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }
    /** Upstream-derived synthetic protocol, not a live-account verification. */
    @Test fun storesOnlyTokenAndDoesNotSendItOutsideOfficialApi() = runBlocking {
        val secrets = Secrets()
        val requests = mutableListOf<Request>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request(); requests += req
            val response = when (req.url.encodedPath) {
                "/oauth/token" -> """{"access_token":"fixture-token","token_type":"Bearer"}"""
                "/api/v10/library" -> if (req.url.queryParameter("page") == null) """{"audiobooks":[{"isbn":"9781501977824","title":"Fixture owned book","authors":["Fixture author"]}],"next_page":"/api/v10/library?page=2"}""" else """{"audiobooks":[],"next_page":null}"""
                else -> """{"m4b_url":"https://cdn.libro.fm/fixture.m4b?signature=fixture"}"""
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("fixture").body(response.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val account = LibroAccount(secrets, http)
        account.signIn("fixture@example.test", "not-saved")
        assertEquals(listOf("fixture-token"), secrets.values.values.toList())
        assertEquals(1, account.library().size)
        assertNotNull(account.m4bUrl("9781501977824"))
        assertNull(requests.first().header("Authorization"))
        assertTrue(requests.drop(1).all { it.header("Authorization") == "Bearer fixture-token" && it.url.host == "libro.fm" })
        account.disconnect()
        assertFalse(account.isSignedIn())
    }
    @Test fun rejectsForeignPaginationBeforeSendingAccountToken() = runBlocking {
        val secrets = Secrets()
        var calls = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            val req = chain.request()
            val body = if (req.url.encodedPath == "/oauth/token") """{"access_token":"fixture-token","token_type":"bearer"}""" else """{"audiobooks":[],"next_page":"https://evil.test/api/v10/library"}"""
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("fixture").body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val account = LibroAccount(secrets, http)
        account.signIn("fixture@example.test", "not-saved")
        try { account.library(); fail() } catch (_: IllegalArgumentException) { }
        assertEquals(2, calls)
    }
    @Test fun disconnectDuringSignInCannotRestoreToken() = runBlocking {
        val secrets = Secrets()
        lateinit var account: LibroAccount
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            account.disconnect()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body("""{"access_token":"fixture-token","token_type":"bearer"}""".toResponseBody("application/json".toMediaType())).build()
        }.build()
        account = LibroAccount(secrets, http)
        try { account.signIn("fixture@example.test", "not-saved"); fail() } catch (_: IllegalStateException) { }
        assertTrue(secrets.values.isEmpty())
    }
}
