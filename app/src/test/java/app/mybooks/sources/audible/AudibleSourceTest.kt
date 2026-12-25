package app.mybooks.sources.audible

import app.mybooks.sources.AcquisitionPlan
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.SourceException
import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Instant
import java.util.Base64

private class MemStore : SecretStore {
    val m = mutableMapOf<String, String>()
    override fun read(key: String) = m[key]
    override fun write(key: String, value: String) { m[key] = value }
    override fun delete(key: String) { m.remove(key) }
}

class AudibleSourceTest {
    private lateinit var server: MockWebServer
    private val store = MemStore()
    private var now = Instant.parse("2025-01-01T00:00:00Z")
    private val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private fun pkcs1Pem(): String {
        val pkcs8 = keyPair.private.encoded
        val b64 = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(pkcs8.copyOfRange(26, pkcs8.size))
        return "-----BEGIN RSA PRIVATE KEY-----\n$b64\n-----END RSA PRIVATE KEY-----"
    }

    @Before fun up() { server = MockWebServer().apply { start() } }
    @After fun down() { server.shutdown() }

    private fun source() = AudibleSource(store, OkHttpClient(), { _ -> server.url("/") }, { now })

    private fun registrationReply(expires: Any = 3600) = JSONObject("""{"response":{"success":{"tokens":{
        "mac_dms":{"adp_token":"ADP","device_private_key":${JSONObject.quote(pkcs1Pem())}},
        "bearer":{"access_token":"AT1","refresh_token":"RT1","expires_in":$expires}}}}}""").toString()

    private fun callback(code: String = "CODE123", host: String = "www.amazon.com") =
        "https://$host/ap/maplanding?openid.oa2.authorization_code=$code&openid.mode=id_res"

    private fun login(s: AudibleSource, market: String = "us") = runBlocking {
        s.beginLogin(market, AudibleProfile.IPHONE)
        server.enqueue(MockResponse().setBody(registrationReply()))
        s.completeLogin(callback(host = AudibleMarkets.byId(market)!!.loginHost))
    }

    @Test fun sizePreflightOnlyReadsSignedMetadataWithoutLicence() = runBlocking {
        val s = source(); login(s); server.takeRequest()
        server.enqueue(MockResponse().setBody("""{"content_metadata":{"content_reference":{"asin":"B000000001","codec":"mp4a.40.42","content_size_in_bytes":987654321}}}"""))
        assertEquals(987654321L, s.downloadInfo("B000000001", true).estimatedBytes)
        assertEquals(2, server.requestCount)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/1.0/content/B000000001/metadata", request.requestUrl!!.encodedPath)
        assertEquals("High", request.requestUrl!!.queryParameter("quality"))
        assertEquals("Widevine", request.requestUrl!!.queryParameter("drm_type"))
        assertEquals("content_reference", request.requestUrl!!.queryParameter("response_groups"))
        assertNull(request.getHeader("Authorization"))
        assertNotNull(request.getHeader("x-adp-token"))
        assertNotNull(request.getHeader("x-adp-signature"))
    }

    @Test fun portableSizeUsesItsOwnAdrmMetadataRequest() = runBlocking {
        val s = source(); login(s); server.takeRequest()
        server.enqueue(MockResponse().setBody("""{"content_metadata":{"content_reference":{"asin":"B000000001","codec":"AAX_44_128","content_size_in_bytes":654321000}}}"""))
        assertEquals(654321000L, s.downloadInfo("B000000001", false).estimatedBytes)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("High", request.requestUrl!!.queryParameter("quality"))
        assertEquals("Adrm", request.requestUrl!!.queryParameter("drm_type"))
        assertEquals("content_reference", request.requestUrl!!.queryParameter("response_groups"))
        assertEquals(2, server.requestCount) // registration and metadata; no licence or audio request
    }

    // ---- login URL / PKCE ----
    @Test fun loginUrlCarriesS256ChallengeAndExactHost() {
        val req = source().beginLogin("de", AudibleProfile.IPHONE)
        val url = req.url.toHttpUrl()
        assertEquals("www.amazon.de", url.host)
        assertEquals("/ap/signin", url.encodedPath)
        assertEquals(setOf("www.amazon.de"), req.allowedLoginHosts)
        assertEquals("code", url.queryParameter("openid.oa2.response_type"))
        assertEquals("S256", url.queryParameter("openid.oa2.code_challenge_method"))
        assertEquals("AN7V1F1VY261K", url.queryParameter("marketPlaceId"))
        assertEquals("https://www.amazon.de/ap/maplanding", url.queryParameter("openid.return_to"))
        assertTrue(url.queryParameter("openid.oa2.client_id")!!.startsWith("device:"))
    }

    @Test fun challengeMatchesRfc7636Vector() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", AudibleProtocol.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test fun clientIdIsHexOfSerialAndDeviceType() {
        assertEquals("A1#A2CZJZGLK2JJVM".toByteArray().joinToString("") { "%02x".format(it) }, AudibleProtocol.clientId("A"+"1"))
    }

    @Test(expected = SourceException.Unsupported::class)
    fun unknownMarketRejected() { source().beginLogin("unsupported", AudibleProfile.IPHONE) }

    // ---- callback validation ----
    private fun rejects(cb: String, reason: AudibleLoginException.Reason) {
        val s = source(); s.beginLogin("us", AudibleProfile.IPHONE)
        val e = assertThrows(AudibleLoginException::class.java) { runBlocking { s.completeLogin(cb) } }
        assertEquals(reason, e.reason)
        assertEquals(0, server.requestCount)
        assertFalse(s.isAuthenticated())
    }

    @Test fun callbackWrongHostRejected() = rejects(callback(host = "www.amazon.co.uk"), AudibleLoginException.Reason.INVALID_CALLBACK)
    @Test fun callbackLookalikeHostRejected() = rejects(callback(host = "www.amazon.com.evil.example"), AudibleLoginException.Reason.INVALID_CALLBACK)
    @Test fun callbackUserinfoRejected() = rejects("https://www.amazon.com@evil.example/ap/maplanding?openid.oa2.authorization_code=x", AudibleLoginException.Reason.INVALID_CALLBACK)
    @Test fun callbackHttpRejected() = rejects(callback().replace("https", "http"), AudibleLoginException.Reason.INVALID_CALLBACK)
    @Test fun callbackWrongPathRejected() = rejects(callback().replace("maplanding", "signin"), AudibleLoginException.Reason.INVALID_CALLBACK)
    @Test fun callbackNoCodeRejected() = rejects("https://www.amazon.com/ap/maplanding?x=1", AudibleLoginException.Reason.MISSING_CODE)
    @Test fun callbackDuplicateCodeRejected() = rejects(callback() + "&openid.oa2.authorization_code=Z", AudibleLoginException.Reason.MISSING_CODE)
    @Test fun callbackGarbageRejected() = rejects("not a url", AudibleLoginException.Reason.INVALID_CALLBACK)

    @Test fun completeWithoutSessionFails() {
        val e = assertThrows(AudibleLoginException::class.java) { runBlocking { source().completeLogin(callback()) } }
        assertEquals(AudibleLoginException.Reason.NO_SESSION, e.reason)
    }

    @Test fun sessionIsSingleUseEvenAfterFailure() {
        val s = source(); s.beginLogin("us", AudibleProfile.IPHONE)
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"secret":"body"}"""))
        val e1 = assertThrows(AudibleLoginException::class.java) { runBlocking { s.completeLogin(callback()) } }
        assertEquals(AudibleLoginException.Reason.REJECTED, e1.reason)
        assertFalse(e1.message!!.contains("secret"))
        val e2 = assertThrows(AudibleLoginException::class.java) { runBlocking { s.completeLogin(callback()) } }
        assertEquals(AudibleLoginException.Reason.NO_SESSION, e2.reason)
    }

    // ---- registration ----
    @Test fun registrationSendsVerifierAndStoresCredentials() {
        val s = source()
        val req = s.beginLogin("us", AudibleProfile.IPHONE)
        val challenge = req.url.toHttpUrl().queryParameter("openid.oa2.code_challenge")!!
        server.enqueue(MockResponse().setBody(registrationReply()))
        runBlocking { s.completeLogin(callback()) }
        val rec = server.takeRequest()
        assertEquals("/auth/register", rec.path)
        val body = JSONObject(rec.body.readUtf8())
        val auth = body.getJSONObject("auth_data")
        assertEquals("CODE123", auth.getString("authorization_code"))
        assertEquals(challenge, AudibleProtocol.challenge(auth.getString("code_verifier")))
        assertEquals(AudibleProtocol.clientId(body.getJSONObject("registration_data").getString("device_serial")), auth.getString("client_id"))
        assertTrue(s.isAuthenticated())
        assertEquals("us", s.signedInMarket()!!.id)
    }

    @Test fun registrationAcceptsNumericAndStringExpiry() {
        for (e in listOf<Any>(3600, "\"3600\"")) {
            val c = AudibleSource.parseRegistration("us", registrationReply(e), now)
            assertEquals(now.epochSecond + 3600, c.expiresAtEpochSec)
        }
    }

    @Test fun reconnectCreatesNewDeviceAndKeepsOldSessionUntilSuccess() = runBlocking {
        val s = source()
        login(s)
        val firstSerial = JSONObject(server.takeRequest().body.readUtf8())
            .getJSONObject("registration_data").getString("device_serial")
        val oldSession = store.read("audible.registration.v1")
        s.beginLogin("us", AudibleProfile.IPHONE)
        assertEquals(oldSession, store.read("audible.registration.v1"))
        server.enqueue(MockResponse().setResponseCode(401))
        assertThrows(AudibleLoginException::class.java) { runBlocking { s.completeLogin(callback()) } }
        server.takeRequest()
        assertEquals(oldSession, store.read("audible.registration.v1"))
        s.beginLogin("us", AudibleProfile.IPHONE)
        server.enqueue(MockResponse().setBody(registrationReply()))
        server.enqueue(MockResponse().setBody("{}")) // deregistration of the superseded device, after the new one is saved
        s.completeLogin(callback())
        val newSerial = JSONObject(server.takeRequest().body.readUtf8())
            .getJSONObject("registration_data").getString("device_serial")
        assertEquals("/auth/deregister", server.takeRequest().path)
        assertNotEquals(firstSerial, newSerial)
        assertTrue(s.isAuthenticated())
        assertNotEquals(oldSession, store.read("audible.registration.v1"))
    }

    @Test fun closingDuringRegistrationStillSavesTheRegisteredDevice() = runBlocking {
        val s = source()
        s.beginLogin("us", AudibleProfile.IPHONE)
        server.enqueue(MockResponse().setBody(registrationReply()).setBodyDelay(200, java.util.concurrent.TimeUnit.MILLISECONDS))
        val registration = launch { s.completeLogin(callback()) }
        withContext(Dispatchers.IO) { server.takeRequest() }
        registration.cancelAndJoin()
        assertTrue(s.isAuthenticated())
    }

    @Test fun unreadableStoredSignInDoesNotBreakAnonymousCatalogSearch() {
        val unreadable = object : SecretStore {
            override fun read(key: String): String? = throw IllegalStateException("unreadable")
            override fun write(key: String, value: String) = Unit
            override fun delete(key: String) = Unit
        }
        val s = AudibleSource(unreadable, OkHttpClient(), { server.url("/") }, { now })
        assertFalse(s.isAuthenticated())
        server.enqueue(MockResponse().setBody("""{"products":[{"asin":"B002V02KPU","title":"Dune"}]}"""))
        assertEquals("Dune", runBlocking { s.search("Dune") }.single().title)
    }

    @Test fun malformedRegistrationIsSafeError() {
        val e = assertThrows(AudibleLoginException::class.java) { AudibleSource.parseRegistration("us", """{"response":{}}""", now) }
        assertEquals(AudibleLoginException.Reason.BAD_RESPONSE, e.reason)
    }

    @Test fun credentialsToStringRedacted() {
        val c = AudibleSource.parseRegistration("us", registrationReply(), now)
        assertFalse(c.toString().contains("RT1")); assertFalse(c.toString().contains("ADP"))
    }

    // ---- signing ----
    @Test fun signatureVerifiesWithPublicKeyAndCoversRequestText() {
        val c = AudibleSource.parseRegistration("us", registrationReply(), now)
        val h = AudibleProtocol.signedHeaders("GET", "/1.0/library?num_results=5", "", c, Instant.parse("2025-01-01T00:00:00.123456Z"))
        assertEquals("ADP", h["x-adp-token"]); assertEquals("SHA256withRSA:1.0", h["x-adp-alg"])
        val (sig, date) = h["x-adp-signature"]!!.split(":", limit = 2)
        assertEquals("2025-01-01T00:00:00.123456Z", date)
        val v = Signature.getInstance("SHA256withRSA").apply {
            initVerify(keyPair.public); update("GET\n/1.0/library?num_results=5\n$date\n\nADP".toByteArray())
        }
        assertTrue(v.verify(Base64.getDecoder().decode(sig)))
    }

    // ---- library ----
    private val libraryJson = """{"items":[
      {"asin":"B002V02KPU","title":"Dune","authors":[{"name":"Frank Herbert"}],"series":[{"title":"Dune","sequence":"1"}],
       "product_images":{"500":"https://m.media-amazon.com/images/I/x.jpg"},"publisher_summary":"<p>Spice &amp; sand</p>",
       "purchase_date":"2024-03-09T14:36:31.318+00:00"},
      {"asin":"bad","title":"Skipped"},{"asin":"B0000000AB","title":""}]}"""

    @Test fun libraryParsesAndSendsSignedRequestForMarketHost() {
        val s = source(); login(s); server.takeRequest()
        server.enqueue(MockResponse().setBody(libraryJson))
        val books = runBlocking { s.library() }
        assertEquals(1, books.size)
        val b = books[0]
        assertEquals("audible.owned", b.sourceId); assertEquals("B002V02KPU", b.id)
        assertEquals("Frank Herbert", b.author); assertEquals("Dune #1", b.series)
        assertEquals("Spice & sand", b.description); assertTrue(b.coverUrl!!.startsWith("https://"))
        assertEquals(java.time.Instant.parse("2024-03-09T14:36:31.318Z").toEpochMilli(), b.purchasedAt)
        val rec = server.takeRequest()
        assertTrue(rec.path!!.startsWith("/1.0/library?"))
        assertEquals("ADP", rec.getHeader("x-adp-token")); assertNotNull(rec.getHeader("x-adp-signature"))
        assertNull(rec.getHeader("Authorization"))
    }

    @Test fun libraryPaginatesUntilShortPage() {
        val s = source(); login(s); server.takeRequest()
        fun page(n: Int, offset: Int) = """{"items":[${(0 until n).joinToString(",") { """{"asin":"B${"%09d".format(offset + it)}","title":"T$it"}""" }}]}"""
        server.enqueue(MockResponse().setBody(page(200, 0)))
        server.enqueue(MockResponse().setBody(page(3, 1000)))
        assertEquals(203, runBlocking { s.library() }.size)
        assertEquals(2, server.requestCount - 1)
    }

    @Test fun completeLibraryConfirmsAbsenceButFailureClearsIt() {
        val s = source(); login(s); server.takeRequest()
        assertFalse(s.libraryAbsenceConfirmed("B000000001"))
        server.enqueue(MockResponse().setBody("""{"items":[{"asin":"B002V02KPU","title":"Dune"}],"total_results":1}"""))
        runBlocking { s.library() }
        assertTrue(s.libraryAbsenceConfirmed("B000000001"))
        assertFalse(s.libraryAbsenceConfirmed("B002V02KPU"))
        server.enqueue(MockResponse().setResponseCode(500))
        runCatching { runBlocking { s.library() } }
        assertFalse(s.libraryAbsenceConfirmed("B000000001"))
    }

    @Test fun entitlementNeedsCurrentLibraryNotOwnedSourceLabelAndMatchesMarket() = runBlocking {
        val s = source(); login(s); server.takeRequest()
        val saved = CatalogBook("audible.owned", "B002V02KPU", "Dune", "Frank Herbert")
        assertFalse(s.libraryOwnershipConfirmed(saved))
        server.enqueue(MockResponse().setBody("""{"items":[{"asin":"B002V02KPU","title":"Dune"}],"total_results":1}"""))
        s.ensureLibraryConfirmation()
        assertTrue(s.libraryOwnershipConfirmed(saved))
        assertTrue(s.libraryOwnershipConfirmed(saved.copy(sourceId = "audible", audibleUrl = "https://www.audible.com/pd/B002V02KPU")))
        assertFalse(s.libraryOwnershipConfirmed(saved.copy(audibleUrl = "https://www.audible.co.uk/pd/B002V02KPU")))
        assertFalse(s.libraryOwnershipConfirmed(saved.copy(id = "B000000001")))
        // An app restart reconstructs authority from the signed-in library, never a persisted saved row.
        val restarted = source()
        assertFalse(restarted.libraryOwnershipConfirmed(saved))
        assertFalse(restarted.libraryAbsenceConfirmed("B000000001"))
        server.enqueue(MockResponse().setBody("""{"items":[],"total_results":0}"""))
        restarted.ensureLibraryConfirmation()
        assertTrue(restarted.libraryAbsenceConfirmed(saved.id))
        assertFalse(restarted.libraryOwnershipConfirmed(saved))
    }

    @Test fun skippedRowsOrIncompleteTotalNeverConfirmAbsence() {
        val s = source(); login(s); server.takeRequest()
        server.enqueue(MockResponse().setBody(libraryJson))
        runBlocking { s.library() }
        assertFalse(s.libraryAbsenceConfirmed("B000000001"))
        server.enqueue(MockResponse().setBody("""{"items":[],"total_results":10}"""))
        runBlocking { s.library() }
        assertFalse(s.libraryAbsenceConfirmed("B000000001"))
    }

    @Test fun partialLibraryConfirmsReturnedTitlesButNeverAbsence() = runBlocking {
        val s = source(); login(s); server.takeRequest()
        server.enqueue(MockResponse().setBody("""{"items":[{"asin":"B002V02KPU","title":"Dune","release_date":"2026-11-17"}],"total_results":10}"""))
        s.ensureLibraryConfirmation()
        assertTrue(s.libraryOwnershipConfirmed(CatalogBook("audible", "B002V02KPU", "Dune", "Frank Herbert")))
        assertFalse(s.libraryAbsenceConfirmed("B000000001"))
        assertEquals("2026-11-17", s.confirmedReleaseDate("B002V02KPU"))
    }

    @Test fun replacingRegistrationInvalidatesLibraryConfirmation() {
        val s = source(); login(s); server.takeRequest()
        server.enqueue(MockResponse().setBody("""{"items":[]}"""))
        runBlocking { s.library() }
        assertTrue(s.libraryAbsenceConfirmed("B000000001"))
        s.beginLogin("uk", AudibleProfile.IPHONE)
        server.enqueue(MockResponse().setBody(registrationReply()))
        server.enqueue(MockResponse().setBody("{}"))
        runBlocking { s.completeLogin(callback(host = AudibleMarkets.byId("uk")!!.loginHost)) }
        assertFalse(s.libraryAbsenceConfirmed("B000000001"))
    }

    @Test fun libraryRequiresAuth() {
        assertThrows(SourceException.AuthRequired::class.java) { runBlocking { source().library() } }
    }

    @Test fun libraryAuthRejectionDoesNotLeakBody() {
        val s = source(); login(s); server.takeRequest()
        server.enqueue(MockResponse().setResponseCode(401).setBody("token=SECRET"))
        val e = assertThrows(SourceException.AuthRequired::class.java) { runBlocking { s.library() } }
        assertFalse(e.message!!.contains("SECRET"))
        assertFalse(s.isAuthenticated())
    }

    @Test fun nonJsonLibraryIsSourceChanged() {
        val s = source(); login(s); server.takeRequest()
        server.enqueue(MockResponse().setBody("<html>"))
        assertThrows(SourceException.SourceChanged::class.java) { runBlocking { s.library() } }
    }

    // ---- catalog ----
    @Test fun searchIsUnsignedAndTaggedAudible() {
        server.enqueue(MockResponse().setBody(libraryJson.replace("items", "products")))
        val books = runBlocking { source().search("dune") }
        assertEquals("audible", books.single().sourceId)
        val rec = server.takeRequest()
        assertEquals("dune", server.url(rec.path!!).queryParameter("keywords"))
        assertNull(rec.getHeader("x-adp-signature"))
    }

    @Test fun detailRequestsProductDescAndReturnsTheExactRecordingFullPublisherSummary() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"products":[
            {"asin":"B002V02KPU","title":"Dune","authors":[{"name":"Frank Herbert"}],"publisher_summary":"<p>Spice &amp; sand.</p><p>Full second paragraph.</p>"},
            {"asin":"B000000002","title":"Other","authors":[{"name":"Someone"}],"publisher_summary":"<p>Other recording</p>"}]}"""))
        val stored = CatalogBook("audible.owned", "B002V02KPU", "Dune", "Frank Herbert", description = "Spice & sand…")
        val out = source().detail(stored)
        assertEquals("Spice & sand.\n\nFull second paragraph.", out.description)
        assertEquals(stored.copy(description = out.description), out)
        val rec = server.takeRequest()
        assertEquals("B002V02KPU", server.url(rec.path!!).queryParameter("asins"))
        assertTrue(server.url(rec.path!!).queryParameter("response_groups")!!.split(',').containsAll(listOf("product_desc", "price", "sample")))
        assertNull(rec.getHeader("x-adp-signature"))
    }

    @Test fun detailKeepsTheStoredSummaryWhenTheCatalogOnlyHasATruncatedSnippetOrNone() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"products":[{"asin":"B002V02KPU","title":"Dune","authors":[{"name":"Frank Herbert"}],"merchandising_summary":"<p>Cut short...</p>"}]}"""))
        val stored = CatalogBook("audible", "B002V02KPU", "Dune", "Frank Herbert", description = "The complete publisher summary kept on the device.")
        assertEquals(stored, source().detail(stored))
        assertNotNull(server.takeRequest())
        server.enqueue(MockResponse().setBody("""{"products":[{"asin":"B000000009","title":"Dune","authors":[{"name":"Frank Herbert"}],"publisher_summary":"<p>Another recording</p>"}]}"""))
        assertEquals(stored, source().detail(stored))
        assertNotNull(server.takeRequest())
    }

    // ---- browse / series recall ----
    private fun product(asin: String, title: String, author: String, series: String? = null, seq: String = "1") =
        """{"asin":"$asin","title":"$title","authors":[{"name":"$author"}]""" +
            (series?.let { ""","series":[{"title":"$it","sequence":"$seq"}]""" } ?: "") + "}"
    private fun products(vararg items: String) = MockResponse().setBody("""{"products":[${items.joinToString(",")}]}""")
    private val categoryTree = MockResponse().setBody("""{"categories":[
        {"id":"R1","name":"Romance","children":[{"id":"R2","name":"Fantasy"}]},
        {"id":"SF","name":"Science Fiction & Fantasy","children":[{"id":"F1","name":"Fantasy"},{"id":"S1","name":"Science Fiction"}]},
        {"id":"H1","name":"History"}]}""")

    @Test fun browseResolvesGenreFromCategoryTreeAndUsesCategoryIdWithoutKeywords() {
        server.enqueue(categoryTree)
        server.enqueue(products(product("B000000001", "Epic One", "A"), product("B000000002", "Epic Two", "B")))
        val books = runBlocking { source().browse("Fantasy") }
        assertEquals(listOf("Epic One", "Epic Two"), books.map { it.title })
        assertEquals("/1.0/catalog/categories", server.takeRequest().requestUrl!!.encodedPath)
        val url = server.takeRequest().requestUrl!!
        assertEquals("F1", url.queryParameter("category_id"))
        assertNull(url.queryParameter("keywords"))
        assertEquals("50", url.queryParameter("num_results"))
        assertEquals(2, server.requestCount)
    }

    @Test fun categoryTreeIsCachedPerMarket() {
        val s = source()
        server.enqueue(categoryTree); server.enqueue(products(product("B000000001", "One", "A")))
        server.enqueue(products(product("B000000002", "Two", "A")))
        runBlocking { s.browse("Fantasy"); s.browse("History") }
        assertEquals(3, server.requestCount)
        server.takeRequest(); server.takeRequest()
        assertEquals("H1", server.takeRequest().requestUrl!!.queryParameter("category_id"))
    }

    @Test fun browseRejectsMissingCategoryOrFailedTreeWithoutKeywordSearch() {
        server.enqueue(categoryTree)
        assertThrows(SourceException.Unsupported::class.java) { runBlocking { source().browse("Cooking") } }
        assertEquals("/1.0/catalog/categories", server.takeRequest().requestUrl!!.encodedPath)
        assertEquals(1, server.requestCount)

        server.enqueue(MockResponse().setResponseCode(500))
        assertThrows(SourceException.Unsupported::class.java) { runBlocking { source().browse("Fantasy") } }
        assertEquals("/1.0/catalog/categories", server.takeRequest().requestUrl!!.encodedPath)
        assertEquals(2, server.requestCount)
    }

    @Test fun marketWithoutMatchingNamesRejectsTopicAndUsesMarketHostTree() {
        val hosts = mutableListOf<String>()
        val s = AudibleSource(store, OkHttpClient(), { host -> hosts += host; server.url("/") }, { now })
        login(s, "de"); server.takeRequest()
        hosts.clear()
        server.enqueue(MockResponse().setBody("""{"categories":[{"id":"X","name":"Geschichte"}]}"""))
        assertThrows(SourceException.Unsupported::class.java) { runBlocking { s.browse("Fantasy") } }
        assertEquals("/1.0/catalog/categories", server.takeRequest().requestUrl!!.encodedPath)
        assertEquals(listOf("api.audible.de"), hosts)
        assertEquals(2, server.requestCount) // Registration plus category lookup; no keyword request.
    }

    @Test fun seriesNameQueryAddsOneAuthorQueryAndKeepsOnlySameSeries() {
        server.enqueue(products(product("B000000001", "Excession", "Iain M. Banks", "Culture", "5"), product("B000000002", "Business", "Other")))
        server.enqueue(products(
            product("B000000003", "Consider Phlebas", "Iain M. Banks", "The Culture", "1"),
            product("B000000001", "Excession", "Iain M. Banks", "Culture", "5"),
            product("B000000004", "Dead Water", "Iain M. Banks", "Other Series", "1"),
            product("B000000005", "Standalone", "Iain M. Banks")))
        val books = runBlocking { source().search("the culture") }
        assertEquals(setOf("Excession", "Consider Phlebas", "Business"), books.map { it.title }.toSet())
        assertEquals(3, books.size)
        assertEquals(2, server.requestCount)
        assertEquals("the culture", server.takeRequest().requestUrl!!.queryParameter("keywords"))
        val second = server.takeRequest().requestUrl!!
        assertEquals("Iain M. Banks", second.queryParameter("keywords")); assertEquals("50", second.queryParameter("num_results"))
    }

    @Test fun noSeriesMatchMeansSingleRequestAndSecondaryFailureKeepsPrimary() {
        server.enqueue(products(product("B000000001", "Culture Code", "Someone", "Other", "1")))
        assertEquals(1, runBlocking { source().search("culture") }.size); assertEquals(1, server.requestCount)
        server.enqueue(products(product("B000000002", "Excession", "Iain M. Banks", "Culture", "5")))
        server.enqueue(MockResponse().setResponseCode(500))
        assertEquals(listOf("Excession"), runBlocking { source().search("culture") }.map { it.title })
        assertEquals(3, server.requestCount)
    }

    // ---- refresh / logout ----
    @Test fun refreshOnlyWhenExpiringAndPersistsNewToken() {
        val s = source(); login(s); server.takeRequest()
        // fresh token: deregister uses AT1 without refresh
        server.enqueue(MockResponse().setBody("{}"))
        runBlocking { s.logout() }
        assertEquals("AT1", server.takeRequest().getHeader("x-amz-access-token"))
        assertFalse(s.isAuthenticated())

        login(s); server.takeRequest()
        now = now.plusSeconds(3590) // within 60s of expiry
        server.enqueue(MockResponse().setBody("""{"access_token":"AT2","expires_in":3600}"""))
        server.enqueue(MockResponse().setBody("{}"))
        runBlocking { s.logout() }
        val refresh = server.takeRequest()
        assertEquals("/auth/token", refresh.path)
        val form = refresh.body.readUtf8()
        assertTrue(form.contains("source_token=RT1")); assertTrue(form.contains("source_token_type=refresh_token"))
        assertEquals("AT2", server.takeRequest().getHeader("x-amz-access-token"))
    }

    @Test fun logoutClearsCredentialsEvenWhenServerFails() {
        val s = source(); login(s); server.takeRequest()
        server.enqueue(MockResponse().setResponseCode(500))
        runBlocking { s.logout() }
        assertFalse(s.isAuthenticated()); assertTrue(store.m.isEmpty())
    }

    // ---- plans ----
    private fun b(src: String, id: String = "B002V02KPU") = CatalogBook(src, id, "t", "a")

    @Test fun ownedBookResolvesToOpaqueProtectedTransfer() {
        val s = source(); login(s)
        val p = runBlocking { s.resolve(b("audible.owned")) }
        assertTrue(p is AcquisitionPlan.Ready)
        assertEquals(listOf(app.mybooks.sources.TransferItem.ProtectedAudio("audible.owned", "audible:B002V02KPU")), (p as AcquisitionPlan.Ready).items)
    }

    @Test fun ownedBookSignedOutIsRetryableUnavailable() {
        val p = runBlocking { source().resolve(b("audible.owned")) } as AcquisitionPlan.Unavailable
        assertTrue(p.retryable)
    }

    @Test fun catalogBookPointsToExactStoreHost() {
        val p = runBlocking { source().resolve(b("audible")) } as AcquisitionPlan.ExternalAction
        assertEquals("https://www.audible.com/pd/B002V02KPU", p.url)
    }

    @Test fun invalidAsinUnavailable() {
        assertTrue(runBlocking { source().resolve(b("audible", "../x")) } is AcquisitionPlan.Unavailable)
    }

    @Test fun marketsListed() {
        assertEquals(listOf("us", "uk", "de", "ca", "br", "fr", "it", "es", "au", "in", "jp"), source().markets.map { it.id })
    }
}

class AudibleKeyParsingTest {
    @Test fun pkcs1AndPkcs8BothParse() {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val p8 = kp.private.encoded
        fun pem(label: String, der: ByteArray) = "-----BEGIN $label-----\n${Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der)}\n-----END $label-----"
        assertEquals(kp.private, AudibleProtocol.parsePrivateKey(pem("PRIVATE KEY", p8)))
        assertEquals(kp.private, AudibleProtocol.parsePrivateKey(pem("RSA PRIVATE KEY", p8.copyOfRange(26, p8.size))))
    }
}
