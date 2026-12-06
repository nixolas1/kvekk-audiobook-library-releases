package app.mybooks.downloads.torbox

import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

private class Secrets : SecretStore {
    val map = HashMap<String, String>()
    var failReads = false
    override fun read(key: String): String? = if (failReads) error("keystore broken") else map[key]
    override fun write(key: String, value: String) { map[key] = value }
    override fun delete(key: String) { map.remove(key) }
}

class TorBoxClientTest {
    private lateinit var server: MockWebServer
    private lateinit var evil: MockWebServer
    private val secrets = Secrets()
    private val key = "11111111-2222-3333-4444-555555555555"
    private val magnet = "magnet:?xt=urn:btih:" + "a".repeat(40) + "&dn=Some+Book"

    @Before fun setUp() {
        server = MockWebServer().also { it.start() }
        evil = MockWebServer().also { it.start() }
    }

    @After fun tearDown() {
        runCatching { server.shutdown() }
        runCatching { evil.shutdown() }
    }

    private fun base(s: MockWebServer): HttpUrl =
        HttpUrl.Builder().scheme("http").host("localhost").port(s.port).build()

    private fun client(http: OkHttpClient = OkHttpClient()) = TorBoxClient(secrets, http, base(server))
    private fun signedIn() = client().also { secrets.map[TorBoxClient.KEY_NAME] = key }
    private fun json(body: String, code: Int = 200) =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private fun take(): RecordedRequest = server.takeRequest(2, TimeUnit.SECONDS)!!

    /** JUnit needs a void test method; this also keeps the suspend bodies Unit-typed. */
    private fun go(block: suspend CoroutineScope.() -> Unit) = runBlocking { block() }

    private suspend inline fun <reified E : TorBoxException> fails(block: () -> Unit): E {
        try {
            block()
        } catch (e: TorBoxException) {
            assertTrue("unexpected ${e::class.simpleName}", e is E)
            return e as E
        }
        throw AssertionError("expected ${E::class.simpleName}")
    }

    // ---- sign in / out --------------------------------------------------------------------------

    @Test fun signInVerifiesUserMeThenStores() = go {
        server.enqueue(json("""{"success":true,"detail":"Fetched user.","error":null,"data":{"id":1,"email":"a@b.c","plan":2}}"""))
        val c = client()
        assertFalse(c.isAuthenticated())
        c.signIn("  $key \n")
        val r = take()
        assertEquals("GET", r.method)
        assertEquals("/v1/api/user/me", r.requestUrl!!.encodedPath)
        assertEquals("Bearer $key", r.getHeader("Authorization"))
        assertNull(r.requestUrl!!.queryParameter("token"))
        assertEquals(key, secrets.map[TorBoxClient.KEY_NAME])
        assertTrue(c.isAuthenticated())
    }

    @Test fun signInRejectedKeyStoresNothingAndDoesNotLeak() = go {
        server.enqueue(json("""{"success":false,"error":"BAD_TOKEN","detail":"bad $key","data":null}""", 403))
        val e = fails<TorBoxException.Auth> { client().signIn(key) }
        assertEquals("BAD_TOKEN", e.code)
        assertFalse(e.message!!.contains(key))
        assertTrue(secrets.map.isEmpty())
    }

    @Test fun signIn401AndSuccessFalseBothAreAuth() = go {
        server.enqueue(json("""{"detail":"nope"}""", 401))
        fails<TorBoxException.Auth> { client().signIn(key) }
        server.enqueue(json("""{"success":false,"error":"NO_AUTH"}"""))
        fails<TorBoxException.Auth> { client().signIn(key) }
        assertTrue(secrets.map.isEmpty())
    }

    @Test fun signInMalformedKeyNeverHitsNetwork() = go {
        for (bad in listOf("", "short", "has space in it 12345", "line\nbreak12345", "x".repeat(300))) {
            fails<TorBoxException.InvalidArgument> { client().signIn(bad) }
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun signInNetworkFailureIsNetworkAndStoresNothing() = go {
        server.shutdown()
        fails<TorBoxException.Network> { client().signIn(key) }
        assertTrue(secrets.map.isEmpty())
    }

    @Test fun signInUnusableBodyStoresNothing() = go {
        server.enqueue(json("""<html>cloudflare</html>"""))
        fails<TorBoxException.InvalidResponse> { client().signIn(key) }
        server.enqueue(json("""{"success":true,"data":null}"""))
        fails<TorBoxException.InvalidResponse> { client().signIn(key) }
        assertTrue(secrets.map.isEmpty())
    }

    @Test fun signOutOnlyRemovesLocalKey() {
        val c = signedIn()
        assertTrue(c.isAuthenticated())
        c.signOut()
        assertFalse(c.isAuthenticated())
        assertEquals(0, server.requestCount)
    }

    @Test fun corruptOrUnreadableStoredKeyDoesNotCrash() = go {
        val c = client()
        for (bad in listOf("", "   ", "abc", "bad\u0000key-12345", "k".repeat(1000))) {
            secrets.map[TorBoxClient.KEY_NAME] = bad
            assertFalse(c.isAuthenticated())
            assertNull("corrupt key is dropped", secrets.map[TorBoxClient.KEY_NAME])
        }
        secrets.failReads = true
        assertFalse(c.isAuthenticated())
        fails<TorBoxException.NotSignedIn> { c.status(1) }
        assertEquals(0, server.requestCount)
    }

    // ---- create ---------------------------------------------------------------------------------

    @Test fun createNewSendsMagnetAndNoSeedOnceAndReturnsId() = go {
        server.enqueue(json("""{"success":true,"error":null,"detail":"Added.","data":{"hash":"${"a".repeat(40)}","torrent_id":4242,"auth_id":"x"}}"""))
        assertEquals(4242L, signedIn().create(magnet))
        val r = take()
        assertEquals("POST", r.method)
        assertEquals("/v1/api/torrents/createtorrent", r.requestUrl!!.encodedPath)
        assertEquals("Bearer $key", r.getHeader("Authorization"))
        assertTrue(r.getHeader("Content-Type")!!.startsWith("multipart/form-data"))
        val body = r.body.readUtf8()
        assertTrue(body.contains("name=\"magnet\"") && body.contains(magnet))
        assertTrue(Regex("name=\"seed\"[\\s\\S]*?\r\n\r\n3\r\n").containsMatchIn(body))
        assertFalse(body.contains(key))
        assertEquals(1, server.requestCount)
    }

    @Test fun createReusesExistingTorrentWithSameId() = go {
        server.enqueue(json("""{"success":true,"error":null,"detail":"Found Cached Torrent. Using Cached.","data":{"hash":"h","torrent_id":77.0,"queued_id":null}}"""))
        assertEquals(77L, signedIn().create(magnet))
    }

    @Test fun createQueuedWithoutTorrentIdIsQueued() = go {
        server.enqueue(json("""{"success":true,"detail":"Queued","data":{"queued_id":9,"active_limit":3,"current_active_downloads":3}}"""))
        fails<TorBoxException.Queued> { signedIn().create(magnet) }
    }

    @Test fun createRejectsBadMagnetsLocally() = go {
        val c = signedIn()
        for (bad in listOf("", "https://example.com/a.torrent", "magnet:?dn=x", "magnet:?xt=urn:btih:zz", "$magnet\nx")) {
            fails<TorBoxException.InvalidArgument> { c.create(bad) }
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun createWithoutKeyIsNotSignedIn() = go {
        fails<TorBoxException.NotSignedIn> { client().create(magnet) }
        assertEquals(0, server.requestCount)
    }

    @Test fun createIsNeverRetriedOnFailure() = go {
        val c = signedIn()
        server.enqueue(json("""{"success":false,"error":"UNKNOWN_ERROR"}""", 500))
        fails<TorBoxException.Server> { c.create(magnet) }
        server.enqueue(json("""{"detail":"slow down"}""", 429).setHeader("Retry-After", "30"))
        val rl = fails<TorBoxException.RateLimited> { c.create(magnet) }
        assertEquals(30, rl.retryAfterSeconds)
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        fails<TorBoxException.Network> { c.create(magnet) }
        assertEquals(3, server.requestCount)
        assertTrue("key kept on non-auth failures", c.isAuthenticated())
    }

    @Test fun createLimitAndPlanErrorsAreClassified() = go {
        val c = signedIn()
        server.enqueue(json("""{"success":false,"error":"ACTIVE_LIMIT","detail":"x"}""", 409))
        assertEquals("ACTIVE_LIMIT", fails<TorBoxException.LimitReached> { c.create(magnet) }.code)
        server.enqueue(json("""{"success":false,"error":"MONTHLY_LIMIT"}""", 403))
        fails<TorBoxException.PlanRestricted> { c.create(magnet) }
        server.enqueue(json("""{"success":false,"error":"PLAN_RESTRICTED_FEATURE"}""", 403))
        fails<TorBoxException.PlanRestricted> { c.create(magnet) }
        assertTrue(c.isAuthenticated())
    }

    // ---- status ---------------------------------------------------------------------------------

    private val pendingList = """{"success":true,"error":null,"detail":"ok","data":[
        {"id":5,"name":"Other","download_finished":true,"files":[]},
        {"id":4242,"name":"Some Book","size":1000,"progress":0.25,"download_state":"downloading","download_finished":false,"download_present":false,"files":[]}
    ]}"""

    @Test fun statusPendingFromListPicksRequestedId() = go {
        server.enqueue(json(pendingList))
        val s = signedIn().status(4242)
        val r = take()
        assertEquals("/v1/api/torrents/mylist", r.requestUrl!!.encodedPath)
        assertEquals("4242", r.requestUrl!!.queryParameter("id"))
        assertEquals("true", r.requestUrl!!.queryParameter("bypass_cache"))
        assertEquals("Bearer $key", r.getHeader("Authorization"))
        assertNull(r.requestUrl!!.queryParameter("token"))
        assertEquals(TorBoxStatus(4242, "Some Book", emptyList(), false, 250, 1000, "downloading"), s)
    }

    @Test fun statusReadyFromSingleObjectWithNestedFiles() = go {
        server.enqueue(json("""{"success":true,"data":{"id":4242,"name":"Some Book","size":3000000,"progress":1,
            "download_state":"cached","download_finished":true,"download_present":true,
            "files":[{"id":0,"name":"Some Book/01.mp3","short_name":"01.mp3","size":1000000,"mimetype":"audio/mpeg","s3_path":"secret/path"},
                     {"id":1,"name":"Some Book/02.mp3","size":2000000},{"name":"no id"},{"id":-3,"name":"neg"}]}}"""))
        val s = signedIn().status(4242)
        assertTrue(s.ready)
        assertEquals(3_000_000L, s.downloadedBytes)
        assertEquals(3_000_000L, s.totalBytes)
        assertEquals(listOf(TorBoxFile(0, "Some Book/01.mp3", 1_000_000), TorBoxFile(1, "Some Book/02.mp3", 2_000_000)), s.files)
        assertEquals("cached", s.detail)
    }

    @Test fun statusFinishedButNotPresentIsNotReady() = go {
        server.enqueue(json("""{"success":true,"data":{"id":3,"size":10,"download_finished":true,"download_present":false,"files":[{"id":0,"name":"a.mp3","size":10}]}}"""))
        assertFalse(signedIn().status(3).ready)
    }

    @Test fun statusMissingItemIsNotFound() = go {
        server.enqueue(json("""{"success":true,"data":[]}"""))
        fails<TorBoxException.NotFound> { signedIn().status(1) }
        server.enqueue(json("""{"success":true,"data":{"id":2,"name":"wrong"}}"""))
        fails<TorBoxException.NotFound> { signedIn().status(1) }
        server.enqueue(json("""{"success":false,"error":"ITEM_NOT_FOUND"}""", 404))
        fails<TorBoxException.NotFound> { signedIn().status(1) }
    }

    @Test fun statusSanitizesDetailAndBoundsValues() = go {
        server.enqueue(json("""{"success":true,"data":{"id":1,"name":"n","size":-5,"progress":7,"download_state":"bad\u0007state ${"x".repeat(200)}"}}"""))
        val s = signedIn().status(1)
        assertEquals(0, s.totalBytes)
        assertEquals(0, s.downloadedBytes)
        assertTrue(s.detail.length <= 64 && s.detail.none { it.isISOControl() })
    }

    @Test fun statusRejectsBadId() = go {
        fails<TorBoxException.InvalidArgument> { signedIn().status(0) }
        assertEquals(0, server.requestCount)
    }

    // ---- download links -------------------------------------------------------------------------

    private fun linkBody(url: String) = json("""{"success":true,"error":null,"detail":"Requested.","data":"$url"}""")

    @Test fun downloadUrlReturnsSignedHttpsLink() = go {
        val link = "https://store-042.weur.tb-cdn.st/torrents/abc/file.mp3?token=signed-123&expires=999"
        server.enqueue(linkBody(link))
        assertEquals(link, signedIn().downloadUrl(4242, 1))
        val r = take()
        assertEquals("/v1/api/torrents/requestdl", r.requestUrl!!.encodedPath)
        assertEquals(key, r.requestUrl!!.queryParameter("token"))
        assertEquals("4242", r.requestUrl!!.queryParameter("torrent_id"))
        assertEquals("1", r.requestUrl!!.queryParameter("file_id"))
        assertNull(r.getHeader("Authorization"))
    }

    @Test fun downloadUrlAcceptsAccountKeyOnlyOnTorBoxDownloadHosts() = go {
        val c = signedIn()
        val links = listOf(
            "https://store-042.weur.tb-cdn.st/$key/abc/1",
            "https://nexus.erth.tb-cdn.earth/$key/abc/1",
            "https://download.torbox.app/file.m4b?token=$key",
        ) + listOf("cx", "io", "pw", "sh", "to").map { "https://store.tb-cdn.$it/$key/abc/1" }
        for (link in links) {
            server.enqueue(linkBody(link))
            assertEquals(link, c.downloadUrl(4242, 1))
            assertTrue(c.isAuthenticated())
        }
    }

    @Test fun downloadUrlRejectsUnsafeLinksWithoutEchoingThem() = go {
        val bad = listOf(
            "http://cdn.example.com/f.mp3?sig=SECRETSIG",
            "https://user:pw@cdn.example.com/f.mp3?sig=SECRETSIG",
            "https://cdn.example.com/f.mp3?sig=SECRETSIG#frag",
            "https://127.0.0.1/f.mp3?sig=SECRETSIG",
            "https://localhost/f.mp3?sig=SECRETSIG",
            "https://cdn.example.com/f.mp3?sig=SECRETSIG&token=$key",
            "https://tb-cdn.st.attacker.example/$key/f.mp3",
            "https://tb-cdn.earth.attacker.example/$key/f.mp3",
            "https://evil-torbox.app/$key/f.mp3",
            "https://download.torbox.app:8443/$key/f.mp3",
            "https://$key.torbox.app/f.mp3",
            "https://cdn.example.com/${key.map { "%%%02X".format(it.code) }.joinToString("")}/f.mp3",
            "ftp://cdn.example.com/f.mp3?sig=SECRETSIG",
            "//cdn.example.com/f.mp3?sig=SECRETSIG",
            "/relative/f.mp3?sig=SECRETSIG",
            "https://cdn.example.com/a b.mp3?sig=SECRETSIG",
            "javascript:alert('SECRETSIG')",
            "https://" + "a".repeat(5000) + ".com/",
        )
        val c = signedIn()
        for (url in bad) {
            server.enqueue(linkBody(url.replace("'", "\\u0027")))
            val e = fails<TorBoxException.UnsafeUrl> { c.downloadUrl(1, 0) }
            assertFalse(e.message!!.contains("SECRETSIG") || e.message!!.contains(key))
            assertNull(e.cause)
        }
    }

    @Test fun downloadUrlRejectsNonStringOrMissingData() = go {
        val c = signedIn()
        server.enqueue(json("""{"success":true,"data":null}"""))
        fails<TorBoxException.InvalidResponse> { c.downloadUrl(1, 0) }
        server.enqueue(json("""{"success":true,"data":{"url":"https://cdn.example.com/x"}}"""))
        fails<TorBoxException.InvalidResponse> { c.downloadUrl(1, 0) }
        fails<TorBoxException.InvalidArgument> { c.downloadUrl(0, 0) }
        fails<TorBoxException.InvalidArgument> { c.downloadUrl(1, -1) }
    }

    // ---- auth failure handling, secrecy, transport hardening ----------------------------------------

    @Test fun verifiableAuthFailureClearsStoredKey() = go {
        val c = signedIn()
        server.enqueue(json("""{"success":false,"error":"BAD_TOKEN","detail":"$key"}""", 403))
        val e = fails<TorBoxException.Auth> { c.status(1) }
        assertTrue(e.keyCleared)
        assertFalse(c.isAuthenticated())
        assertNull(secrets.map[TorBoxClient.KEY_NAME])
    }

    @Test fun plain401AlsoClearsKey() = go {
        val c = signedIn()
        server.enqueue(MockResponse().setResponseCode(401))
        fails<TorBoxException.Auth> { c.create(magnet) }
        assertFalse(c.isAuthenticated())
    }

    @Test fun nonAuthFailuresKeepKey() = go {
        val c = signedIn()
        server.enqueue(json("""{"success":false,"error":"PLAN_RESTRICTED_FEATURE"}""", 403))
        fails<TorBoxException.PlanRestricted> { c.status(1) }
        server.enqueue(MockResponse().setResponseCode(502).setBody("<html>bad gateway</html>"))
        fails<TorBoxException.Server> { c.status(1) }
        server.enqueue(MockResponse().setResponseCode(429))
        fails<TorBoxException.RateLimited> { c.status(1) }
        server.enqueue(MockResponse().setBody("not json"))
        fails<TorBoxException.InvalidResponse> { c.status(1) }
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        fails<TorBoxException.Network> { c.status(1) }
        assertTrue(c.isAuthenticated())
    }

    @Test fun authFailureDoesNotClearAReplacedKey() = go {
        val c = signedIn()
        server.enqueue(json("""{"success":false,"error":"BAD_TOKEN"}""", 403).setBodyDelay(300, TimeUnit.MILLISECONDS))
        val t = Thread { Thread.sleep(100); secrets.map[TorBoxClient.KEY_NAME] = "another-valid-key-999" }
        t.start()
        val e = fails<TorBoxException.Auth> { c.status(1) }
        t.join()
        assertFalse(e.keyCleared)
        assertEquals("another-valid-key-999", secrets.map[TorBoxClient.KEY_NAME])
    }

    @Test fun errorBodiesWithSecretsNeverReachMessages() = go {
        val c = signedIn()
        val statuses = listOf(400, 401, 403, 404, 409, 429, 500, 503)
        for (st in statuses) {
            server.enqueue(json("""{"success":false,"error":"WEIRD_$st","detail":"token=$key https://cdn.example.com/f?sig=SECRETSIG"}""", st))
            val e = runCatching { c.downloadUrl(1, 0) }.exceptionOrNull() as TorBoxException
            for (text in listOf(e.message!!, e.toString(), e.code.orEmpty())) {
                assertFalse("status $st: $text", text.contains(key) || text.contains("SECRETSIG") || text.contains("cdn.example.com"))
            }
            assertNull(e.cause)
            if (!c.isAuthenticated()) secrets.map[TorBoxClient.KEY_NAME] = key
        }
    }

    @Test fun errorCodeWithOddShapeIsDropped() = go {
        server.enqueue(json("""{"success":false,"error":"has $key spaces"}""", 400))
        val e = fails<TorBoxException.Rejected> { signedIn().status(1) }
        assertNull(e.code)
    }

    @Test fun redirectsAreNotFollowedAndTokenNeverGoesElsewhere() = go {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", evil.url("/steal").toString()))
        fails<TorBoxException.InvalidResponse> { signedIn().downloadUrl(1, 0) }
        server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", evil.url("/steal").toString()))
        fails<TorBoxException.InvalidResponse> { signedIn().create(magnet) }
        assertEquals(0, evil.requestCount)
    }

    @Test fun oversizedBodiesAreRefused() = go {
        val big = "x".repeat(3 * 1024 * 1024)
        server.enqueue(MockResponse().setBody("""{"success":true,"data":"$big"}"""))
        fails<TorBoxException.InvalidResponse> { signedIn().status(1) }
        server.enqueue(MockResponse().setChunkedBody("""{"success":true,"data":"$big"}""", 8192))
        fails<TorBoxException.InvalidResponse> { signedIn().status(1) }
    }

    @Test fun callerInterceptorsAndCacheAreNotUsed() = go {
        var intercepted = 0
        val noisy = OkHttpClient.Builder()
            .addInterceptor(Interceptor { intercepted++; it.proceed(it.request()) })
            .addNetworkInterceptor(Interceptor { intercepted++; it.proceed(it.request()) })
            .build()
        val c = TorBoxClient(secrets, noisy, base(server))
        secrets.map[TorBoxClient.KEY_NAME] = key
        server.enqueue(linkBody("https://cdn.example.com/f.mp3?sig=1"))
        c.downloadUrl(1, 0)
        assertEquals(0, intercepted)
    }

    @Test fun cancellationIsCooperative() = go {
        server.enqueue(json("""{"success":true,"data":[]}""").setBodyDelay(10, TimeUnit.SECONDS))
        val c = signedIn()
        val job = launch(Dispatchers.IO) { c.status(1) }
        take()
        job.cancel()
        withTimeout(3_000) { job.join() }
        assertTrue(job.isCancelled)
        assertTrue("cancellation must not clear the key", c.isAuthenticated())
    }

    @Test fun insecureNonLoopbackBaseUrlIsRefused() {
        val e = runCatching { TorBoxClient(secrets, OkHttpClient(), HttpUrl.Builder().scheme("http").host("api.example.com").build()) }
        assertTrue(e.exceptionOrNull() is IllegalArgumentException)
        TorBoxClient(secrets) // default official https host constructs fine
    }
}
