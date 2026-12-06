package app.mybooks.sources.hoopla

import android.content.SharedPreferences
import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class HooplaAccountTest {
    private class FakeSecretStore : SecretStore {
        val values = mutableMapOf<String, String>()
        override fun read(key: String): String? = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }

    private class InMemorySharedPreferences : SharedPreferences {
        val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = key in data
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private var clearAll = false
            private val updates = linkedMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()

            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { updates[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply { updates[key] = values }
            override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { updates[key] = value }
            override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { updates[key] = value }
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { updates[key] = value }
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { updates[key] = value }
            override fun remove(key: String): SharedPreferences.Editor = apply { removals += key }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                updates.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
            }
        }
    }

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun signInStoresSessionWithoutPasswordAndSupportsMultiPatronSelection() = runBlocking {
        val secrets = FakeSecretStore()
        val prefs = InMemorySharedPreferences()
        val metadataStore = HooplaMetadataStore(prefs)
        val client = HooplaClient(OkHttpClient(), server.url("/"), allowCustomGatewayForTests = true)
        val account = HooplaAccount(secrets, client, metadataStore)

        server.enqueue(MockResponse().setBody("""{"token":"bearer-secret-token"}"""))
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "id": "user-99",
                  "email": "reader@example.test",
                  "patrons": [
                    { "id": "patron-a", "library": { "id": "10", "name": "Downtown Public Library" } },
                    { "id": "patron-b", "library": { "id": "20", "name": "County Branch" } }
                  ]
                }
                """.trimIndent(),
            ),
        )

        val genBefore = account.sessionGeneration()
        val session = account.signIn("reader@example.test", "never-persisted-password")
        assertTrue(account.isSignedIn())
        assertTrue(account.sessionGeneration() > genBefore)
        assertEquals("bearer-secret-token", session.token)
        assertEquals("user-99", session.userId)
        assertEquals("patron-a", session.activePatronId)
        assertEquals(2, session.patrons.size)

        val storedBlob = secrets.values[HooplaAccount.KEY]
        assertNotNull(storedBlob)
        assertFalse(storedBlob!!.contains("never-persisted-password"))
        assertFalse(session.toString().contains("bearer-secret-token"))
        assertFalse(session.toString().contains("never-persisted-password"))

        // Metadata cache uses SHA-256 fingerprint of token, never storing raw token
        metadataStore.write(
            token = session.token,
            borrowed = listOf(
                HooplaBorrowedBook(
                    id = "123456",
                    title = "Piranesi",
                    artKey = "piranesi_art",
                    authors = listOf("Susanna Clarke"),
                    durationSeconds = 25000,
                    mediaKey = "mk-123",
                    circulation = HooplaCirculation("circ-1", "2026-11-01", "2026-11-22", true, "PPU", "patron-a"),
                    chapters = listOf(HooplaChapter("1", "Part One", 0.0, 1200.0, 1)),
                ),
            ),
            remainingBorrows = HooplaRemainingBorrows(instantBorrowsRemaining = 5),
        )
        assertEquals(1, prefs.data.size)
        val prefKey = prefs.data.keys.single()
        val prefVal = prefs.data.values.single() as String
        assertFalse(prefKey.contains("bearer-secret-token"))
        assertFalse(prefVal.contains("bearer-secret-token"))
        assertEquals("cache_${HooplaMetadataStore.tokenFingerprint("bearer-secret-token")}", prefKey)
        assertEquals(1, metadataStore.read(session.token)?.borrowed?.size)
        assertEquals("Part One", metadataStore.chapters(session.token, "123456")?.single()?.title)

        // Switch patron clears metadata cache and increments generation
        val genBeforeSwitch = account.sessionGeneration()
        val switched = account.selectPatron("patron-b")
        assertEquals("patron-b", switched.activePatronId)
        assertTrue(account.sessionGeneration() > genBeforeSwitch)
        assertTrue(prefs.data.isEmpty())

        try {
            account.selectPatron("unknown-patron")
            fail("Expected unknown patron rejection")
        } catch (_: IllegalArgumentException) {
        }

        // Disconnect clears both secret store and metadata store
        account.disconnect()
        assertFalse(account.isSignedIn())
        assertNull(account.session())
        assertTrue(secrets.values.isEmpty())
        assertTrue(prefs.data.isEmpty())
    }

    @Test
    fun disconnectDuringSignInCannotRestoreTokenViaGenerationFencing() = runBlocking {
        val secrets = FakeSecretStore()
        lateinit var account: HooplaAccount
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                if (req.url.encodedPath == "/core/users") {
                    account.disconnect()
                }
                val body = when (req.url.encodedPath) {
                    "/core/tokens" -> """{"token":"stale-token"}"""
                    else -> """{"id":"u1","patrons":[{"id":"p1","libraryName":"Lib"}]}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val client = HooplaClient(http, "https://patron-api-gateway.hoopladigital.com/".toHttpUrl(), allowCustomGatewayForTests = false)
        account = HooplaAccount(secrets, client)

        try {
            account.signIn("reader@example.test", "pw")
            fail("Expected generation fencing failure")
        } catch (_: IllegalStateException) {
        }
        assertFalse(account.isSignedIn())
        assertTrue(secrets.values.isEmpty())
    }
}
