package app.mybooks.sources.libby

import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

class LibbyTransportFixtureTest {
    private class Secrets : SecretStore {
        val values = mutableMapOf<String, String>()
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }

    @Test fun previousConnectionsRequireDevicePairingAcrossRestarts() {
        val url = "https://fixture.test/".toHttpUrl()
        val secrets = Secrets()
        fun client() = LibbyClient(secrets, OkHttpClient(), url, url, url)
        assertFalse(client().needsReconnect)
        for (legacy in listOf("old-token", """{"identity":"old-token","chip":"chip"}""",
            """{"version":2,"accounts":[{"id":"a","identity":"old-token"},{"id":"b","identity":"another-token"}]}""")) {
            secrets.write("libby.identity", legacy)
            repeat(2) {
                val migrated = client()
                assertFalse(migrated.connected)
                assertTrue(migrated.needsReconnect)
                assertTrue(migrated.cards.value.isEmpty())
                assertFalse(secrets.values.values.any { "token" in it })
            }
        }
    }

    @Test fun browserSessionDelegationUsesFreshLoanAndJsonWithoutReplacingIdentity() = runBlocking {
        val requests = browserSessionFixture()
        assertEquals(listOf("/chip/sync", "/chip/clone/code"), requests.map { it.url.encodedPath })
        val post = requests.last()
        assertEquals("POST", post.method)
        assertEquals("Bearer fixture-connected", post.header("Authorization"))
        assertEquals("application/json", post.body!!.contentType()!!.toString().substringBefore(';'))
        val buffer = okio.Buffer(); post.body!!.writeTo(buffer)
        val payload = org.json.JSONObject(buffer.readUtf8())
        assertEquals(setOf("code", "role"), payload.keys().asSequence().toSet())
        assertEquals("12345678", payload.getString("code"))
        assertEquals("primary", payload.getString("role"))
    }

    @Test fun browserSessionDelegationRejectsInvalidCodeBeforeNetwork() = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor { throw AssertionError("Invalid code must not reach network") }.build()
        val client = LibbyClient(Secrets(), http, "https://sentry.libbyapp.com/".toHttpUrl(), "https://sentry.libbyapp.com/".toHttpUrl(), "https://libbyapp.com/".toHttpUrl())
        try {
            client.authorizeBrowserSession(LibbyLoan("42", "card", "Fixture", "", null, libraryKey = "deichman"), "1234") { true }
            fail("Invalid browser code must fail")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun browserSessionDelegationRejectsUncommittedDocumentBeforeNetwork() = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor { throw AssertionError("Untrusted document must not reach network") }.build()
        val client = LibbyClient(Secrets(), http, "https://sentry.libbyapp.com/".toHttpUrl(), "https://sentry.libbyapp.com/".toHttpUrl(), "https://libbyapp.com/".toHttpUrl())
        try {
            client.authorizeBrowserSession(LibbyLoan("42", "card", "Fixture", "", null, libraryKey = "deichman"), "12345678") { false }
            fail("A setup code requires the current committed official document")
        } catch (_: IllegalStateException) { }
    }

    @Test fun browserSessionDelegationRejectsMismatchedFreshLoan() = runBlocking {
        for (mismatch in listOf("card", "title", "library")) {
            val requests = browserSessionFixture(mismatch = mismatch)
            assertEquals(listOf("/chip/sync"), requests.map { it.url.encodedPath })
        }
    }

    @Test fun browserSessionDelegationDoesNotRetryRefusalOrFollowForeignRedirect() = runBlocking {
        for (status in listOf(403, 302)) {
            val requests = browserSessionFixture(status = status)
            assertEquals(2, requests.size)
            assertTrue(requests.all { it.url.host == "sentry.libbyapp.com" })
        }
    }

    private suspend fun browserSessionFixture(mismatch: String? = null, status: Int = 200): List<okhttp3.Request> {
        val secrets = Secrets().apply { write("libby.device-pairing", "fixture-connected") }
        val before = secrets.values.toMap()
        val requests = mutableListOf<okhttp3.Request>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request(); requests += request
            val response = if (request.url.encodedPath == "/chip/sync") {
                val card = if (mismatch == "card") "other" else "card"
                val title = if (mismatch == "title") "43" else "42"
                val library = if (mismatch == "library") "other" else "deichman"
                """{"cards":[{"cardId":"$card","advantageKey":"$library"}],"loans":[{"id":"$title","cardId":"$card","type":"audiobook","title":"Fixture"}]}"""
            } else """{"result":"refused"}"""
            okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(if (request.url.encodedPath == "/chip/sync") 200 else status).message("Fixture")
                .apply { if (status == 302) header("Location", "https://foreign.example/clone") }
                .body(response.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val client = LibbyClient(secrets, http, "https://sentry.libbyapp.com/".toHttpUrl(), "https://sentry.libbyapp.com/".toHttpUrl(), "https://libbyapp.com/".toHttpUrl())
        try {
            client.authorizeBrowserSession(LibbyLoan("42", "card", "Fixture", "", null, libraryKey = "deichman"), "12345678") { true }
            assertTrue("Rejected delegation must fail", mismatch == null && status == 200)
        } catch (error: IOException) {
            assertTrue("Successful delegation must not fail", mismatch != null || status != 200)
            assertFalse(error.message.orEmpty().contains("12345678"))
            if (status != 200 && mismatch == null) assertNotNull(error.cause)
        }
        assertEquals(before, secrets.values)
        return requests
    }

    @Test fun visibleBrowserHandoffDownloadsThroughApprovedAudioCdnWithoutNativePassport() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request(); requests += request
            when (request.url.host) {
                "fixture.listen.libbyapp.com" -> okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(302).message("Found")
                    .header("Location", "https://audioclips.cdn.overdrive.com/one.mp3?signature=fixture").body(ByteArray(0).toResponseBody(null)).build()
                "audioclips.cdn.overdrive.com" -> okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                    .body(byteArrayOf(1, 2, 3).toResponseBody("audio/mpeg".toMediaType())).build()
                else -> throw AssertionError("Unexpected native authorization or foreign-host request")
            }
        }.build()
        val loan = LibbyLoan("42", "card", "Fixture voyage", "Author", null, libraryKey = "deichman", reserveId = "12345678-1234-4abc-8abc-1234567890ab")
        val requestId = LibbyBrowserTransfer.begin(loan, "00000000-0000-0000-0000-000000000001")
        val web = "https://fixture.listen.libbyapp.com/player?d=private-fixture".toHttpUrl()
        val plan = LibbyAudioPlan(listOf(LibbyPart("https://fixture.listen.libbyapp.com/one.mp3?sig=fixture".toHttpUrl(), 3)), listOf(LibbyChapter("One", 0)))
        LibbyBrowserTransfer.stage(requireNotNull(LibbyBrowserTransfer.request(requestId)), web, plan, emptyMap())
        val directory = Files.createTempDirectory("libby-browser-transfer").toFile()
        try {
            val client = LibbyClient(Secrets(), http, "https://api.libbyapp.com/".toHttpUrl(), "https://api.libbyapp.com/".toHttpUrl(), "https://libbyapp.com/".toHttpUrl())
            try {
                client.downloadPrepared(loan, "00000000-0000-0000-0000-000000000002", directory) {}
                fail("A different job cannot consume this prepared loan")
            } catch (_: LibbyDownloadFailure) { }
            assertTrue("A job without an account or preparation must not contact the shelf", requests.isEmpty())
            val audio = client.downloadPrepared(loan, "00000000-0000-0000-0000-000000000001", directory) {}
            assertEquals(1, audio.parts.size)
            assertArrayEquals(byteArrayOf(1, 2, 3), audio.parts.single().readBytes())
            assertEquals(listOf("fixture.listen.libbyapp.com", "audioclips.cdn.overdrive.com"), requests.map { it.url.host })
            assertTrue(requests.all { it.header("Authorization") == null })
            assertTrue(requests.all { it.header("Referer") == "https://fixture.listen.libbyapp.com/" })
            assertEquals(plan.chapters, audio.chapters)
        } finally { LibbyBrowserTransfer.close(requestId); directory.deleteRecursively() }
    }

    @Test fun pairedIdentityDownloadsOrderedSignedPartsWithoutForwardingBearer() = runBlocking {
        fixture(false)
    }

    @Test fun rejectedMediaIsSurfacedAndPartialFilesAreRemoved() = runBlocking {
        fixture(true)
    }

    @Test fun explicitBorrowIsScopedToSelectedCardAndTitle() = runBlocking { fixture(false, true) }

    @Test fun explicitHoldIsScopedToSelectedCardAndTitle() = runBlocking { fixture(false, true, true) }

    /** Runs against the real 20-key /chip/sync card shape; the payload assertions fail on the pre-fix bodies. */
    @Test fun liveCardShapeStaysEligibleAndCirculationSendsWebClientPayloads() = runBlocking {
        val liveShape = javaClass.getResource("/fixtures/libby/sync-card-shape.json")!!.readText()
        val secrets = Secrets().apply { write("libby.device-pairing", "fixture-connected") }
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        var availableCopies = 0
        var providerTitle = "Provider confirmed title"
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val path = request.path.orEmpty().substringBefore('?')
                val body = when (path) {
                    "/" -> "version: '1.2.3'"
                    "/chip/sync" -> liveShape
                    "/libraries/fixturelibrary/media/9000001" -> org.json.JSONObject().put("id", "9000001").put("title", providerTitle).toString()
                    "/libraries/fixturelibrary/media/availability" -> """{"items":[{"id":"9000001","availableCopies":$availableCopies,"ownedCopies":3,"isHoldable":true,"isAvailable":${availableCopies > 0}}]}"""
                    "/card/1234567/loan/9000001/periods" -> """{"options":[[14,"days"],[21,"days"]],"preference":[21,"days"]}"""
                    "/card/1234567/hold/9000001" -> {
                        assertEquals("POST", request.method)
                        assertEquals("Bearer fixture-connected", request.getHeader("Authorization"))
                        assertEquals("application/json", request.getHeader("Accept"))
                        assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("application/json"))
                        assertEquals("""{"days_to_suspend":0}""", request.body.readUtf8())
                        "{}"
                    }
                    "/card/1234567/loan/9000001" -> {
                        assertEquals("POST", request.method)
                        assertEquals("Bearer fixture-connected", request.getHeader("Authorization"))
                        assertEquals("application/json", request.getHeader("Accept"))
                        val payload = org.json.JSONObject(request.body.readUtf8())
                        assertEquals(setOf("period", "units", "lucky_day", "title_format", "reporting_context"), payload.keys().asSequence().toSet())
                        assertEquals(0, payload.getInt("lucky_day"))
                        assertEquals("audiobook", payload.getString("title_format"))
                        val reporting = payload.getJSONObject("reporting_context")
                        assertEquals("Dewey", reporting.getString("clientName")); assertEquals("charlie", reporting.getString("environment"))
                        assertEquals("1.2.3", reporting.getString("clientVersion"))
                        "{}"
                    }
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setBody(body).setHeader("Content-Type", "application/json")
            }
        }
        server.start()
        try {
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val original = chain.request()
                chain.proceed(original.newBuilder().url(server.url(original.url.encodedPath).newBuilder().encodedQuery(original.url.encodedQuery).build()).build())
            }.build()
            val client = LibbyClient(secrets, http, "https://api.libbyapp.com/".toHttpUrl(), "https://api.libbyapp.com/".toHttpUrl(), "https://libbyapp.com/".toHttpUrl(), catalogApi = "https://thunder.api.overdrive.com/".toHttpUrl())

            val snapshot = client.sync()
            assertEquals(listOf("Fixture Hold"), snapshot.holds.map { it.title })
            assertEquals(4, snapshot.holds.single().holdListPosition)
            assertEquals("fixturelib-main", snapshot.holds.single().libraryKey)
            assertFalse(snapshot.cards.single().isVisiting)

            // A normal card carries contentMask -1 and isVisitingCard false; neither is a lending block.
            val hold = client.lendingOptions("fixturelibrary", "9000001").single()
            assertEquals("Provider confirmed title", hold.confirmedTitle)
            assertNotNull(hold.confirmedLibrary)
            assertEquals(LibbyLendingAction.HOLD, hold.action)
            assertNull(hold.denial)
            assertEquals("Fixture Library Card", hold.cardLabel)
            providerTitle = "Different provider title"
            try { client.submitLending(hold); fail("A changed provider title must require new consent") }
            catch (_: IllegalStateException) { }
            assertEquals(0, requests.count { it.path == "/card/1234567/hold/9000001" })
            providerTitle = "Provider confirmed title"
            client.submitLending(hold)
            assertEquals(1, requests.count { it.path == "/card/1234567/hold/9000001" })

            availableCopies = 2
            val borrow = client.lendingOptions("fixturelibrary", "9000001").single()
            assertEquals(LibbyLendingAction.BORROW, borrow.action)
            assertEquals(21, borrow.period)
            client.submitLending(borrow)
            assertEquals(1, requests.count { it.path == "/card/1234567/loan/9000001" })
            assertNull(client.lendingDiagnostic.value)
            providerTitle = ""
            try { client.lendingOptions("fixturelibrary", "9000001"); fail("Unverified title must not offer lending") }
            catch (_: IllegalArgumentException) { }
        } finally { server.shutdown() }
    }

    @Test fun refusedCirculationKeepsSanitizedStatusAndReasonWithoutRetrying() = runBlocking {
        val secrets = Secrets().apply { write("libby.device-pairing", "fixture-connected") }
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return when (request.path.orEmpty().substringBefore('?')) {
                    "/chip/sync" -> MockResponse().setBody("""{"cards":[{"cardId":"1234567","cardName":"Card","advantageKey":"fixturelibrary","canPlaceHolds":true,"limits":{"hold":10},"counts":{"hold":9}}],"loans":[],"holds":[]}""")
                    "/libraries/fixturelibrary/media/9000001" -> MockResponse().setBody("""{"id":"9000001","title":"Provider confirmed title"}""")
                    "/libraries/fixturelibrary/media/availability" -> MockResponse().setBody("""{"items":[{"id":"9000001","availableCopies":0,"isHoldable":true}]}""")
                    "/card/1234567/hold/9000001" -> MockResponse().setResponseCode(400).setBody("""{"result":"PatronHasHoldOnTitle","message":"secret title"}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val original = chain.request()
                chain.proceed(original.newBuilder().url(server.url(original.url.encodedPath).newBuilder().encodedQuery(original.url.encodedQuery).build()).build())
            }.build()
            val client = LibbyClient(secrets, http, "https://api.libbyapp.com/".toHttpUrl(), "https://api.libbyapp.com/".toHttpUrl(), "https://libbyapp.com/".toHttpUrl(), catalogApi = "https://thunder.api.overdrive.com/".toHttpUrl())
            val hold = client.lendingOptions("fixturelibrary", "9000001").single()
            assertEquals("Provider confirmed title", hold.confirmedTitle)
            assertNotNull(hold.confirmedLibrary)
            assertEquals(LibbyLendingAction.HOLD, hold.action)
            try { client.submitLending(hold); fail("A refused hold must fail") }
            catch (error: LibbyLendingRejection) {
                assertEquals(LibbyLendingAction.HOLD, error.action)
                assertEquals(400, error.status)
                assertEquals("PatronHasHoldOnTitle", error.result)
                assertFalse(error.message.orEmpty().contains("secret title"))
            }
            assertEquals(app.mybooks.support.LibbyLendingDiagnostic("hold", 400, "PatronHasHoldOnTitle"), client.lendingDiagnostic.value)
            assertEquals(1, requests.count { it.path == "/card/1234567/hold/9000001" })
            // Options, the fresh pre-submit check and the post-refusal reconciliation each sync once.
            assertEquals(3, requests.count { it.path == "/chip/sync" })
        } finally { server.shutdown() }
    }

    @Test fun pairingForbiddenUsesPlainLanguage() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("version: '1.2.3'"))
        server.enqueue(MockResponse().setResponseCode(403))
        server.start()
        try {
            val client = LibbyClient(Secrets(), OkHttpClient(), server.url("/"), server.url("/"), server.url("/"), pairingPollMs = 10)
            try { client.connectWithLibbyApp { fail("No code is shown before Libby confirms this device") }; fail("Expected authorization failure") }
            catch (error: IOException) {
                assertTrue(error.message.orEmpty().contains("authorize"))
                assertFalse(error.message.orEmpty().contains("403"))
            }
            assertFalse(client.connected)
        } finally { server.shutdown() }
    }

    @Test fun pairingStopsWithoutSavingWhenCancelledBeforeApproval() = runBlocking {
        val secrets = Secrets()
        val server = MockWebServer()
        val polls = java.util.concurrent.atomic.AtomicInteger()
        val paths = CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                paths += path
                return when (path) {
                    "/" -> MockResponse().setBody("version: '1.2.3'")
                    "/chip" -> MockResponse().setBody(if (request.getHeader("Authorization") == null) """{"identity":"initial","chip":"123456789-abc"}""" else """{"identity":"paired","chip":"123456789-abc"}""")
                    "/chip/clone/code" -> MockResponse().setBody(if (request.requestUrl!!.queryParameter("code") == null) """{"result":"regenerated","code":"12345678","expiry":${System.currentTimeMillis() / 1000 + 60}}"""
                        else { polls.incrementAndGet(); """{"result":"retained","code":"12345678","expiry":${System.currentTimeMillis() / 1000 + 60}}""" })
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val client = LibbyClient(secrets, OkHttpClient(), server.url("/"), server.url("/"), server.url("/"), pairingPollMs = 10)
            val shown = mutableListOf<LibbyPairingCode>()
            val job = CoroutineScope(Dispatchers.IO).launch { client.connectWithLibbyApp { shown += it } }
            kotlinx.coroutines.withTimeout(10_000) { while (polls.get() == 0) kotlinx.coroutines.delay(20) }
            job.cancel(); job.join()
            assertEquals("12345678", shown.single().code)
            assertTrue(secrets.values.isEmpty())
            assertFalse(client.connected)
            // The scheduler may allow another read-only poll before cancellation is observed.
            assertTrue(polls.get() >= 1)
            assertEquals(1 + polls.get(), paths.count { it == "/chip/clone/code" })
            assertFalse("/chip/clone" in paths)
        } finally { server.shutdown() }
    }

    @Test fun pairingRetriesTransientPollFailures() = runBlocking {
        val secrets = Secrets()
        val server = MockWebServer()
        val polls = java.util.concurrent.atomic.AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty().substringBefore('?')
                val auth = request.getHeader("Authorization")
                return when (path) {
                    "/" -> MockResponse().setBody("version: '1.2.3'")
                    "/chip" -> MockResponse().setBody(if (auth == null) """{"identity":"initial","chip":"chip-one"}""" else """{"identity":"tok-one","chip":"chip-one"}""")
                    "/chip/clone/code" -> if (request.requestUrl!!.queryParameter("code") == null) {
                        MockResponse().setBody("""{"result":"regenerated","code":"12345678","expiry":${System.currentTimeMillis() / 1000 + 60}}""")
                    } else if (polls.incrementAndGet() == 1) MockResponse().setResponseCode(503)
                    else MockResponse().setBody("""{"result":"fulfilled","code":"12345678","blessing":"blessed"}""")
                    "/chip/clone" -> MockResponse().setBody("""{"result":"cloned"}""")
                    "/chip/sync" -> MockResponse().setBody("""{"cards":[{"cardId":"card-1","cardName":"One","library":{"baseKey":"deichman","name":"Deichman"}}],"loans":[]}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val client = LibbyClient(secrets, OkHttpClient(), server.url("/"), server.url("/"), server.url("/"), pairingPollMs = 10)
            client.connectWithLibbyApp {}
            assertTrue(client.connected)
            assertEquals(listOf("card-1"), client.cards.value.map { it.cardId })
            assertTrue(polls.get() >= 2)
        } finally { server.shutdown() }
    }

    @Test fun pairingChecksExpiredCodeOnceBeforeRenewing() = runBlocking {
        val secrets = Secrets()
        val server = MockWebServer()
        val generated = java.util.concurrent.atomic.AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty().substringBefore('?')
                val auth = request.getHeader("Authorization")
                return when (path) {
                    "/" -> MockResponse().setBody("version: '1.2.3'")
                    "/chip" -> MockResponse().setBody(if (auth == null) """{"identity":"initial","chip":"chip-one"}""" else """{"identity":"tok-one","chip":"chip-one"}""")
                    "/chip/clone/code" -> if (request.requestUrl!!.queryParameter("code") == null) {
                        generated.incrementAndGet()
                        // Already expired, as after a background freeze past the code deadline.
                        MockResponse().setBody("""{"result":"regenerated","code":"12345678","expiry":${System.currentTimeMillis() / 1000 - 1}}""")
                    } else MockResponse().setBody("""{"result":"fulfilled","code":"12345678","blessing":"blessed"}""")
                    "/chip/clone" -> MockResponse().setBody("""{"result":"cloned"}""")
                    "/chip/sync" -> MockResponse().setBody("""{"cards":[{"cardId":"card-1","cardName":"One","library":{"baseKey":"deichman","name":"Deichman"}}],"loans":[]}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val client = LibbyClient(secrets, OkHttpClient(), server.url("/"), server.url("/"), server.url("/"), pairingPollMs = 10)
            client.connectWithLibbyApp {}
            assertTrue(client.connected)
            assertEquals(1, generated.get())
        } finally { server.shutdown() }
    }

    @Test fun pairingRenewsCodeAfterUnusableResponse() = runBlocking {
        val secrets = Secrets()
        val server = MockWebServer()
        val generated = java.util.concurrent.atomic.AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty().substringBefore('?')
                val auth = request.getHeader("Authorization")
                return when (path) {
                    "/" -> MockResponse().setBody("version: '1.2.3'")
                    "/chip" -> MockResponse().setBody(if (auth == null) """{"identity":"initial","chip":"chip-one"}""" else """{"identity":"tok-one","chip":"chip-one"}""")
                    "/chip/clone/code" -> if (request.requestUrl!!.queryParameter("code") == null) {
                        generated.incrementAndGet()
                        MockResponse().setBody("""{"result":"regenerated","code":"12345678","expiry":${System.currentTimeMillis() / 1000 + 60}}""")
                    } else if (generated.get() == 1) MockResponse().setResponseCode(404)
                    else MockResponse().setBody("""{"result":"fulfilled","code":"12345678","blessing":"blessed"}""")
                    "/chip/clone" -> MockResponse().setBody("""{"result":"cloned"}""")
                    "/chip/sync" -> MockResponse().setBody("""{"cards":[{"cardId":"card-1","cardName":"One","library":{"baseKey":"deichman","name":"Deichman"}}],"loans":[]}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val client = LibbyClient(secrets, OkHttpClient(), server.url("/"), server.url("/"), server.url("/"), pairingPollMs = 10)
            client.connectWithLibbyApp {}
            assertTrue(client.connected)
            assertEquals(2, generated.get())
        } finally { server.shutdown() }
    }

    @Test fun borrowUsesResolvedVersionWhenHomepageLaterFails() = runBlocking { fixture(false, true, versionFailure = "cached") }

    @Test fun borrowWithoutResolvableVersionMakesNoCirculationPost() = runBlocking { fixture(false, true, versionFailure = "missing") }

    private suspend fun fixture(reject: Boolean, lending: Boolean = false, hold: Boolean = false, versionFailure: String? = null, legacySession: Boolean = false) {
        val server = MockWebServer()
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val sync = """{"cards":[{"cardId":"card","library":{"preferredKey":"fixture"},"websiteId":"9","canPlaceHolds":true,"lendingPeriods":{"audiobook":{"preference":[21,"days"]}}}],"loans":[{"id":"42","cardId":"card","title":"Fixture","firstCreatorName":"Author","type":{"id":"audiobook"}}]}"""
        val shelf = "https://fixture.listen.libbyshelf.com/"
        var passports = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val path = request.path.orEmpty().substringBefore('?')
                val url = request.requestUrl!!
                var cookie: String? = null
                val body = when (path) {
                    "/" -> if (versionFailure != null && (versionFailure == "missing" || requests.count { it.path == "/" } > 1)) return MockResponse().setResponseCode(503) else "version: '1.2.3'"
                    "/chip" -> if (request.getHeader("Authorization") == null) """{"identity":"initial","chip":"123456789-abc"}""" else """{"identity":"paired","chip":"123456789-abc"}"""
                    "/chip/clone/code" -> {
                        assertEquals("Bearer paired", request.getHeader("Authorization"))
                        assertNull(request.getHeader("Accept-Language"))
                        if (url.queryParameter("code") == null) """{"result":"regenerated","code":"12345678","expiry":${System.currentTimeMillis() / 1000 + 60}}"""
                        else """{"result":"fulfilled","code":"12345678","blessing":"blessed-fixture"}"""
                    }
                    "/chip/clone" -> {
                        assertEquals("POST", request.method)
                        assertEquals("Bearer paired", request.getHeader("Authorization"))
                        assertEquals("""{"blessing":"blessed-fixture"}""", request.body.readUtf8())
                        """{"result":"cloned"}"""
                    }
                    "/chip/sync" -> if (lending) org.json.JSONObject(sync).put("loans", org.json.JSONArray()).toString() else sync
                    "/libraries/fixture/media/42" -> """{"id":"42","title":"Provider confirmed title"}"""
                    "/libraries/fixture/media/availability" -> """{"items":[{"id":"42","availableCopies":${if (hold) 0 else 2},"isHoldable":true}]}"""
                    "/card/card/loan/42/periods" -> """{"preference":[14,"days"]}"""
                    "/card/card/hold/42" -> {
                        assertEquals("POST", request.method)
                        assertEquals("Bearer paired", request.getHeader("Authorization"))
                        assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("application/json"))
                        assertEquals("application/json", request.getHeader("Accept"))
                        val body = org.json.JSONObject(request.body.readUtf8())
                        assertEquals(setOf("days_to_suspend"), body.keys().asSequence().toSet())
                        assertEquals(0, body.getInt("days_to_suspend"))
                        "{}"
                    }
                    "/card/card/loan/42" -> {
                        assertEquals("POST", request.method)
                        assertEquals("Bearer paired", request.getHeader("Authorization"))
                        assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("application/json"))
                        assertEquals("application/json", request.getHeader("Accept"))
                        val body = org.json.JSONObject(request.body.readUtf8())
                        assertEquals(14, body.getInt("period")); assertEquals("days", body.getString("units"))
                        assertEquals("audiobook", body.getString("title_format"))
                        assertEquals(0, body.getInt("lucky_day"))
                        val reporting = body.getJSONObject("reporting_context")
                        assertEquals("Dewey", reporting.getString("clientName")); assertEquals("charlie", reporting.getString("environment"))
                        assertEquals("1.2.3", reporting.getString("clientVersion"))
                        "{}"
                    }
                    "/open/audiobook/card/card/title/42" -> {
                        assertEquals("Bearer paired", request.getHeader("Authorization"))
                        passports++
                        // A session last proven as a web client is only offered the player page.
                        val rosters = if (legacySession && passports == 1) "" else ""","rosters":"${shelf}_d/roster.json""""
                        """{"message":"passport=yes","urls":{"web":"$shelf","openbook":"${shelf}_d/openbook.json"$rosters}}"""
                    }
                    "/_d/roster.json" -> {
                        assertEquals("passport=yes", url.encodedQuery)
                        cookie = "d=fixture; Path=/"
                        """[{"id":"title-map","group":"title-map","entries":[{"url":"https://bflat.listen.libbyshelf.com/theme.js","bytes":526362}]},{"id":"title-content","group":"title-content","entries":[{"url":"${shelf}one.mp3?cmpt=one","bytes":3},{"url":"${shelf}two.mp3?cmpt=two","bytes":3}]}]"""
                    }
                    "/_d/openbook.json" -> """{"spine":[{"path":"one.mp3?cmpt=one","-odread-original-path":"one.mp3","audio-duration":1,"-odread-spine-position":0},{"path":"two.mp3?cmpt=two","-odread-original-path":"two.mp3","audio-duration":1,"-odread-spine-position":1}],"nav":{"toc":[{"title":"One","path":"one.mp3#0"},{"title":"Two","path":"two.mp3#0"}]}}"""
                    "/one.mp3" -> "one"
                    "/two.mp3" -> if (reject) return MockResponse().setResponseCode(403) else "two"
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setBody(body).setHeader("Content-Type", if (path.endsWith(".mp3")) "audio/mpeg" else "application/json").apply { cookie?.let { setHeader("Set-Cookie", it) } }
            }
        }
        server.start()
        val dir = Files.createTempDirectory("libby-transport").toFile()
        try {
            // Public logical URLs still pass provider validation; only fixture transport is rerouted.
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val original = chain.request()
                val local = server.url(original.url.encodedPath).newBuilder().encodedQuery(original.url.encodedQuery).build()
                chain.proceed(original.newBuilder().url(local).build())
            }.build()
            val fixtureSecrets = Secrets().apply { if (versionFailure == "missing") write("libby.device-pairing", "paired") }
            val client = LibbyClient(fixtureSecrets, http, "https://api.libbyapp.com/".toHttpUrl(), "https://api.libbyapp.com/".toHttpUrl(), "https://libbyapp.com/".toHttpUrl(),
                catalogApi = "https://thunder.api.overdrive.com/".toHttpUrl(), pairingPollMs = 10)
            if (versionFailure != "missing") {
                assertFalse(client.connected)
                val shown = mutableListOf<LibbyPairingCode>()
                client.connectWithLibbyApp { shown += it }
                assertEquals(listOf("12345678"), shown.map { it.code })
            }
            assertTrue(client.connected)
            fun assertChipCalls(afterRefresh: Boolean) {
                val chipCalls = requests.filter { it.path.orEmpty().startsWith("/chip?") }
                if (chipCalls.isEmpty()) return
                assertEquals(listOf("d:1.2.3"), chipCalls.map { it.requestUrl!!.queryParameter("c") }.distinct())
                assertEquals(listOf("n-a:9.6.0"), chipCalls.map { it.requestUrl!!.queryParameter("s") }.distinct())
                assertNull(chipCalls.first().getHeader("Authorization"))
                // Only /chip carries the two-character proof, derived from the identity once one exists.
                assertTrue(requests.filter { it.path.orEmpty().startsWith("/chip/") }.all { it.getHeader("Accept-Language") == null })
                val identities = if (versionFailure == "missing") emptyList() else listOf(null, "initial", "paired") + if (afterRefresh) listOf("paired") else emptyList()
                assertEquals(identities.map { libbyChipProof(it, null) }, chipCalls.map { it.getHeader("Accept-Language") })
                assertEquals(identities.map { it?.let { token -> "Bearer $token" } }, chipCalls.map { it.getHeader("Authorization") })
                assertTrue(chipCalls.drop(1).all { it.requestUrl!!.queryParameter("v") == "123456789" })
                if (versionFailure != "missing") {
                    assertEquals(1, requests.count { it.path.orEmpty() == "/chip/clone/code?role=pointer" })
                    assertEquals(1, requests.count { it.path.orEmpty() == "/chip/clone/code?role=pointer&code=12345678" })
                }
            }
            if (versionFailure == "missing") assertChipCalls(afterRefresh = false)
            if (lending) {
                assertTrue(client.lendingOptions("other", "42").isEmpty())
                val option = client.lendingOptions("fixture", "42").single()
                assertEquals(if (hold) LibbyLendingAction.HOLD else LibbyLendingAction.BORROW, option.action)
                if (!hold) assertEquals(14, option.period)
                val actionPath = "/card/card/${if (hold) "hold" else "loan"}/42"
                assertTrue(requests.none { it.path == actionPath })
                if (versionFailure == "missing") {
                    try { client.submitLending(option); fail("Missing client version must stop checkout") }
                    catch (error: java.io.IOException) { assertTrue(error.message.orEmpty().contains("client version")) }
                    assertTrue(requests.none { it.path == actionPath })
                    return
                }
                client.submitLending(option)
                assertEquals(1, requests.count { it.path == actionPath })
                assertTrue(requests.filter { it.path.orEmpty().startsWith("/libraries/") }.all { it.getHeader("Authorization") == null && it.getHeader("x-client-id") == "dewey" && it.getHeader("Accept") == "application/json" })
                assertChipCalls(afterRefresh = false)
                return
            }
            val loan = client.loans().single()
            assertEquals("card", loan.cardId); assertEquals("Fixture", loan.title)
            assertEquals("9", loan.websiteId)
            assertEquals("fixture", loan.libraryKey)
            if (reject) {
                try { client.download(loan, dir) {}; fail("Expected media rejection") }
                catch (error: LibbyDownloadFailure) { assertEquals("saving audio files", error.stage); assertFalse(error.message.orEmpty().contains("403")); assertTrue(error.cause?.message.orEmpty().contains("403")) }
                assertTrue(dir.listFiles().orEmpty().isEmpty())
            } else {
                val audio = client.download(loan, dir) {}
                assertEquals(listOf("one", "two"), audio.parts.map { it.readText() })
                assertEquals(listOf(0L, 1000L), audio.chapters.map { it.startMs })
            }
            val media = requests.filter { it.path.orEmpty().contains(".mp3") }
            if (reject) {
                assertTrue(media.isNotEmpty())
                assertTrue(media.any { it.path == "/two.mp3?cmpt=two" })
                assertTrue(media.all { it.path in setOf("/one.mp3?cmpt=one", "/two.mp3?cmpt=two") })
            } else {
                assertEquals(2, media.size)
                assertEquals(setOf("/one.mp3?cmpt=one", "/two.mp3?cmpt=two"), media.map { it.path }.toSet())
            }
            assertTrue(media.all { it.getHeader("Authorization") == null })
            assertTrue(media.all { it.getHeader("Cookie").orEmpty().contains("d=fixture") })
            val passport = requests.first { it.path.orEmpty().startsWith("/open/audiobook") }
            assertEquals("Bearer paired", passport.getHeader("Authorization"))
            assertEquals("9", passport.requestUrl!!.queryParameter("website_id"))
            assertEquals(if (legacySession) 2 else 1, passports)
            assertChipCalls(afterRefresh = legacySession)
            // Roster sizes replace the spine's missing byte counts so progress can be measured in bytes.
            assertEquals(1, requests.count { it.path.orEmpty().startsWith("/_d/roster.json") })
        } finally { server.shutdown(); dir.deleteRecursively() }
    }

    @Test fun webOnlySessionIsReprovenAsTheShellBeforeDownloading() = runBlocking { fixture(false, legacySession = true) }

    @Test fun multiAccountPairingUpsertsByChipOrCardIdAndPersistsV2() = runBlocking {
        val secrets = Secrets()
        var nextChip = "chip-one"
        var nextToken = "tok-one"
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty().substringBefore('?')
                val auth = request.getHeader("Authorization")
                val body = when (path) {
                    "/" -> "version: '1.2.3'"
                    "/chip" -> if (auth == null) """{"identity":"init-$nextChip","chip":"$nextChip"}""" else """{"identity":"$nextToken","chip":"$nextChip"}"""
                    "/chip/clone/code" -> if (request.requestUrl!!.queryParameter("code") == null) """{"result":"regenerated","code":"11111111","expiry":${System.currentTimeMillis() / 1000 + 60}}"""
                        else """{"result":"fulfilled","code":"11111111","blessing":"blessed"}"""
                    "/chip/clone" -> """{"result":"cloned"}"""
                    "/chip/sync" -> when (auth) {
                        "Bearer tok-one" -> """{"cards":[{"cardId":"card-1","cardName":"One","library":{"baseKey":"deichman","name":"Deichman"}}],"loans":[]}"""
                        "Bearer tok-two" -> """{"cards":[{"cardId":"card-2","cardName":"Two","library":{"preferredKey":"nypl","name":"NYPL"}}],"loans":[]}"""
                        "Bearer tok-one-replaced" -> """{"cards":[{"cardId":"card-1","cardName":"One Re-paired","library":{"baseKey":"deichman","name":"Deichman"}}],"loans":[]}"""
                        else -> return MockResponse().setResponseCode(401)
                    }
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setBody(body)
            }
        }
        server.start()
        try {
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val original = chain.request()
                chain.proceed(original.newBuilder().url(server.url(original.url.encodedPath).newBuilder().encodedQuery(original.url.encodedQuery).build()).build())
            }.build()
            secrets.write("libby.identity", "old-pairing-token")
            val client = LibbyClient(secrets, http, "https://api.libbyapp.com/".toHttpUrl(), "https://api.libbyapp.com/".toHttpUrl(), "https://libbyapp.com/".toHttpUrl(), pairingPollMs = 10)

            client.connectWithLibbyApp {}
            assertEquals(1, client.connectedAccountCount())
            assertEquals(listOf("card-1"), client.cards.value.map { it.cardId })

            assertFalse(client.needsReconnect)
            assertNull(secrets.read("libby.identity"))
            nextChip = "chip-two"; nextToken = "tok-two"
            client.connectWithLibbyApp {}
            assertEquals(2, client.connectedAccountCount())
            assertEquals(setOf("card-1", "card-2"), client.cards.value.map { it.cardId }.toSet())

            // Re-pairing with a new chip that shares card-1 replaces chip-one while keeping chip-two.
            nextChip = "chip-three"; nextToken = "tok-one-replaced"
            client.connectWithLibbyApp {}
            assertEquals(2, client.connectedAccountCount())
            val saved = org.json.JSONObject(secrets.read("libby.device-pairing")!!)
            assertEquals(2, saved.getInt("version"))
            val ids = (0 until saved.getJSONArray("accounts").length()).map { saved.getJSONArray("accounts").getJSONObject(it).getString("id") }
            assertEquals(setOf("chip-three", "chip-two"), ids.toSet())
            assertEquals("One Re-paired", client.cards.value.first { it.cardId == "card-1" }.cardName)
        } finally { server.shutdown() }
    }

    @Test fun syncAggregatesPartialFailuresWithoutPurgingFailedAccountTransfersAndDisconnectAccountIsScoped() = runBlocking {
        val secrets = Secrets().apply {
            write("libby.device-pairing", """{"version":2,"accounts":[{"id":"acct-1","identity":"tok-1","chip":"acct-1"},{"id":"acct-2","identity":"tok-2","chip":"acct-2"}]}""")
        }
        var failSecond = false
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty().substringBefore('?')
                if (path != "/chip/sync") return MockResponse().setResponseCode(404)
                return when (request.getHeader("Authorization")) {
                    "Bearer tok-1" -> MockResponse().setBody("""{"cards":[{"cardId":"c1","cardName":"First","library":{"preferredKey":"deichman","name":"Deichman"}}],"loans":[{"id":"101","cardId":"c1","title":"Book 1","type":"audiobook"}]}""")
                    "Bearer tok-2" -> if (failSecond) MockResponse().setResponseCode(500)
                        else MockResponse().setBody("""{"cards":[{"cardId":"c2","cardName":"Second","library":{"preferredKey":"nypl","name":"NYPL"}}],"loans":[{"id":"202","cardId":"c2","title":"Book 2","type":"audiobook"}]}""")
                    else -> MockResponse().setResponseCode(401)
                }
            }
        }
        server.start()
        val loan1 = LibbyLoan("101", "c1", "Book 1", "", null, libraryKey = "deichman")
        val loan2 = LibbyLoan("202", "c2", "Book 2", "", null, libraryKey = "nypl")
        val req1 = LibbyBrowserTransfer.begin(loan1, "00000000-0000-0000-0000-000000000101")
        val req2 = LibbyBrowserTransfer.begin(loan2, "00000000-0000-0000-0000-000000000202")
        try {
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val original = chain.request()
                chain.proceed(original.newBuilder().url(server.url(original.url.encodedPath)).build())
            }.build()
            val client = LibbyClient(secrets, http, "https://api.libbyapp.com/".toHttpUrl(), "https://api.libbyapp.com/".toHttpUrl(), "https://libbyapp.com/".toHttpUrl())

            val full = client.sync()
            assertEquals(setOf("c1", "c2"), full.cards.map { it.cardId }.toSet())
            assertEquals(setOf("101", "202"), full.loans.map { it.id }.toSet())
            assertEquals(2, full.accounts.size)
            assertTrue(full.failedAccountIds.isEmpty())
            assertNotNull(LibbyBrowserTransfer.request(req1))
            assertNotNull(LibbyBrowserTransfer.request(req2))

            // Transient failure on acct-2 keeps acct-1 synced and does NOT purge req2.
            failSecond = true
            val partial = client.sync()
            assertEquals(listOf("c1"), partial.cards.map { it.cardId })
            assertEquals(setOf("acct-2"), partial.failedAccountIds)
            assertNotNull(LibbyBrowserTransfer.request(req2))

            // Disconnecting acct-2 removes only acct-2 and purges req2 while retaining req1.
            failSecond = false
            client.sync()
            client.disconnectAccount("acct-2")
            assertEquals(1, client.connectedAccountCount())
            assertEquals(listOf("c1"), client.cards.value.map { it.cardId })
            assertNotNull(LibbyBrowserTransfer.request(req1))
            assertNull(LibbyBrowserTransfer.request(req2))

            // Disconnecting last account delegates to full disconnect.
            client.disconnectAccount("acct-1")
            assertFalse(client.connected)
            assertEquals(0, client.connectedAccountCount())
            assertTrue(client.cards.value.isEmpty())
        } finally {
            LibbyBrowserTransfer.close(req1)
            LibbyBrowserTransfer.close(req2)
            server.shutdown()
        }
    }

    @Test fun lendingBaseKeyAndMultiAccountRoutingUseOwningAccountToken() = runBlocking {
        val secrets = Secrets().apply {
            write("libby.device-pairing", """{"version":2,"accounts":[{"id":"acct-1","identity":"tok-1","chip":"acct-1"},{"id":"acct-2","identity":"tok-2","chip":"acct-2"}]}""")
        }
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val path = request.path.orEmpty().substringBefore('?')
                val auth = request.getHeader("Authorization")
                val body = when (path) {
                    "/" -> "version: '1.2.3'"
                    "/chip/sync" -> when (auth) {
                        "Bearer tok-1" -> """{"cards":[{"cardId":"c1","cardName":"First","library":{"preferredKey":"other"}}],"loans":[]}"""
                        "Bearer tok-2" -> """{"cards":[{"cardId":"c2","cardName":"BaseKey Card","library":{"baseKey":"deichman","websiteId":"44"},"canPlaceHolds":true}],"loans":[{"id":"77","cardId":"c2","title":"Owned","type":"audiobook"}]}"""
                        else -> return MockResponse().setResponseCode(401)
                    }
                    "/libraries/deichman/media/55" -> """{"id":"55","title":"Provider confirmed title"}"""
                    "/libraries/deichman/media/availability" -> """{"items":[{"id":"55","availableCopies":2,"isHoldable":true}]}"""
                    "/card/c2/loan/55/periods" -> {
                        assertEquals("Bearer tok-2", auth)
                        """{"preference":[21,"days"]}"""
                    }
                    "/card/c2/loan/55" -> {
                        assertEquals("Bearer tok-2", auth)
                        "{}"
                    }
                    "/chip/clone/code" -> {
                        assertEquals("Bearer tok-2", auth)
                        "{}"
                    }
                    "/open/audiobook/card/c2/title/77" -> {
                        assertEquals("Bearer tok-2", auth)
                        """{"message":"m=1","urls":{"web":"https://fixture.listen.libbyshelf.com/","openbook":"https://fixture.listen.libbyshelf.com/_d/openbook.json","rosters":"https://fixture.listen.libbyshelf.com/_d/roster.json"}}"""
                    }
                    "/_d/roster.json" -> "[]"
                    "/_d/openbook.json" -> """{"spine":[{"path":"part.mp3?sig=1","-odread-original-path":"part.mp3","audio-duration":1,"-odread-spine-position":0,"-odread-file-bytes":3}]}"""
                    "/part.mp3" -> "one"
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setBody(body).setHeader("Content-Type", if (path.endsWith(".mp3")) "audio/mpeg" else "application/json")
            }
        }
        server.start()
        val dir = Files.createTempDirectory("libby-multi-acct").toFile()
        try {
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val original = chain.request()
                chain.proceed(original.newBuilder().url(server.url(original.url.encodedPath).newBuilder().encodedQuery(original.url.encodedQuery).build()).build())
            }.build()
            val client = LibbyClient(secrets, http, "https://api.libbyapp.com/".toHttpUrl(), "https://api.libbyapp.com/".toHttpUrl(), "https://libbyapp.com/".toHttpUrl(), catalogApi = "https://thunder.api.overdrive.com/".toHttpUrl())

            val options = client.lendingOptions("deichman", "55")
            assertEquals(1, options.size)
            assertEquals("c2", options.single().cardId)
            assertEquals(LibbyLendingAction.BORROW, options.single().action)
            assertEquals(21, options.single().period)
            assertEquals(1, requests.count { it.path == "/libraries/deichman/media/availability" })

            client.submitLending(options.single())
            assertEquals(1, requests.count { it.path == "/card/c2/loan/55" })

            val ownedLoan = client.loans().single()
            assertEquals("acct-2", ownedLoan.accountId)
            client.authorizeBrowserSession(ownedLoan, "87654321") { true }
            assertEquals(1, requests.count { it.path == "/chip/clone/code" && it.getHeader("Authorization") == "Bearer tok-2" })

            val audio = client.download(ownedLoan, dir) {}
            assertEquals("one", audio.parts.single().readText())
        } finally {
            server.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test fun syncThrowsWhenDisconnectedOrAllAccountsFail() = runBlocking {
        val secrets = Secrets()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse().setResponseCode(500)
        }
        server.start()
        try {
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val original = chain.request()
                chain.proceed(original.newBuilder().url(server.url(original.url.encodedPath)).build())
            }.build()
            val client = LibbyClient(secrets, http, "https://api.libbyapp.com/".toHttpUrl(), "https://api.libbyapp.com/".toHttpUrl(), "https://libbyapp.com/".toHttpUrl())

            try { client.sync(); fail("Expected IllegalStateException when disconnected") }
            catch (_: IllegalStateException) { }

            secrets.write("libby.device-pairing", """{"version":2,"accounts":[{"id":"a1","identity":"t1","chip":"a1"},{"id":"a2","identity":"t2","chip":"a2"}]}""")
            try { client.sync(); fail("Expected IOException when all accounts fail") }
            catch (_: IOException) { }
        } finally { server.shutdown() }
    }

    private fun fakeMp3(tag: String): ByteArray = ("ID3" + tag.padEnd(24, '_')).toByteArray(Charsets.UTF_8)

    @Test fun concurrentMultiPartDownloadPreservesSpineOrderAndReportsByteAndPartProgress() = runBlocking {
        val partCount = 12
        val payloads = (1..partCount).map { fakeMp3("part-%02d".format(it)) }
        val totalBytes = payloads.sumOf { it.size.toLong() }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val index = request.url.encodedPath.removePrefix("/part-").removeSuffix(".mp3").toInt() - 1
            // Delay earlier parts slightly so wire completion finishes out of spine order.
            if (index % 3 == 0) Thread.sleep(25)
            okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(payloads[index].toResponseBody("audio/mpeg".toMediaType())).build()
        }.build()
        val loan = LibbyLoan("42", "card", "Long Book", "Author", null, libraryKey = "deichman", reserveId = "12345678-1234-4abc-8abc-1234567890ab")
        val jobId = "00000000-0000-0000-0000-000000000012"
        val requestId = LibbyBrowserTransfer.begin(loan, jobId)
        val web = "https://fixture.listen.libbyapp.com/player".toHttpUrl()
        val parts = payloads.mapIndexed { i, bytes ->
            LibbyPart("https://audio-na.cdn.overdrive.com/part-${i + 1}.mp3?sig=$i".toHttpUrl(), bytes.size.toLong(), 900_000L)
        }
        LibbyBrowserTransfer.stage(requireNotNull(LibbyBrowserTransfer.request(requestId)), web, LibbyAudioPlan(parts, emptyList()), emptyMap())
        val dir = Files.createTempDirectory("libby-concurrent-12").toFile()
        try {
            val client = LibbyClient(Secrets(), http, "https://api.libbyapp.com/".toHttpUrl(), "https://api.libbyapp.com/".toHttpUrl(), "https://libbyapp.com/".toHttpUrl())
            val percents = CopyOnWriteArrayList<Int>()
            val transferEvents = CopyOnWriteArrayList<Triple<Long, Long, String?>>()
            val audio = client.downloadPrepared(loan, jobId, dir, { percents += it }, onTransferProgress = { done, total, detail ->
                transferEvents += Triple(done, total, detail)
            }, requireBrowser = true)
            assertEquals(partCount, audio.parts.size)
            assertEquals((1..partCount).map { "Part %03d.mp3".format(it) }, audio.parts.map { it.name })
            audio.parts.forEachIndexed { i, file -> assertArrayEquals(payloads[i], file.readBytes()) }
            assertEquals(0, percents.first())
            assertEquals(100, percents.last())
            assertTrue(transferEvents.isNotEmpty())
            assertTrue(transferEvents.all { it.second == totalBytes })
            assertEquals(totalBytes, transferEvents.last().first)
            assertTrue(transferEvents.any { it.third == "Downloading part 1 of 12" })
            assertEquals("Downloading part 12 of 12", transferEvents.last().third)
        } finally {
            LibbyBrowserTransfer.close(requestId)
            dir.deleteRecursively()
        }
    }

    @Test fun perPartRetryRecoversFromTransient503AndTruncatedBody() = runBlocking {
        val payloads = listOf(fakeMp3("retry-503"), fakeMp3("retry-trunc"), fakeMp3("steady-ok"))
        val totalBytes = payloads.sumOf { it.size.toLong() }
        val attempts = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            val attempt = attempts.computeIfAbsent(path) { java.util.concurrent.atomic.AtomicInteger(0) }.incrementAndGet()
            when (path) {
                "/p1.mp3" -> if (attempt == 1) {
                    okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(503).message("Unavailable")
                        .body(ByteArray(0).toResponseBody(null)).build()
                } else {
                    okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                        .body(payloads[0].toResponseBody("audio/mpeg".toMediaType())).build()
                }
                "/p2.mp3" -> if (attempt == 1) {
                    okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                        .body(object : okhttp3.ResponseBody() {
                            override fun contentType() = "audio/mpeg".toMediaType()
                            override fun contentLength() = payloads[1].size.toLong()
                            override fun source(): okio.BufferedSource = okio.Buffer().write(payloads[1].copyOf(8))
                        }).build()
                } else {
                    okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                        .body(payloads[1].toResponseBody("audio/mpeg".toMediaType())).build()
                }
                "/p3.mp3" -> okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(206).message("Partial Content")
                    .header("Content-Range", "bytes 0-${payloads[2].lastIndex}/${payloads[2].size}")
                    .body(payloads[2].toResponseBody("audio/mpeg".toMediaType())).build()
                else -> throw AssertionError("Unexpected path: $path")
            }
        }.build()
        val loan = LibbyLoan("42", "card", "Retry Book", "Author", null, libraryKey = "deichman", reserveId = "12345678-1234-4abc-8abc-1234567890ab")
        val jobId = "00000000-0000-0000-0000-000000000013"
        val requestId = LibbyBrowserTransfer.begin(loan, jobId)
        val web = "https://fixture.listen.libbyapp.com/player".toHttpUrl()
        val parts = payloads.mapIndexed { i, bytes ->
            // The first roster length is advisory; the HTTP representation is complete at its declared size.
            LibbyPart("https://audioclips.cdn.overdrive.com/p${i + 1}.mp3?sig=$i".toHttpUrl(), bytes.size.toLong() + if (i == 0) 17L else 0L, 60_000L)
        }
        LibbyBrowserTransfer.stage(requireNotNull(LibbyBrowserTransfer.request(requestId)), web, LibbyAudioPlan(parts, emptyList()), emptyMap())
        val dir = Files.createTempDirectory("libby-retry").toFile()
        try {
            val client = LibbyClient(Secrets(), http, "https://api.libbyapp.com/".toHttpUrl(), "https://api.libbyapp.com/".toHttpUrl(), "https://libbyapp.com/".toHttpUrl())
            val finalDone = java.util.concurrent.atomic.AtomicLong(0L)
            val audio = client.downloadPrepared(loan, jobId, dir, {},
                onTransferProgress = { done, _, _ -> finalDone.set(done) }, requireBrowser = true)
            assertEquals(3, audio.parts.size)
            audio.parts.forEachIndexed { i, file -> assertArrayEquals(payloads[i], file.readBytes()) }
            assertEquals(2, attempts["/p1.mp3"]?.get())
            assertEquals(2, attempts["/p2.mp3"]?.get())
            assertEquals(1, attempts["/p3.mp3"]?.get())
            assertEquals(totalBytes, finalDone.get())
        } finally {
            LibbyBrowserTransfer.close(requestId)
            dir.deleteRecursively()
        }
    }

    @Test fun browserVerifiedEtagAllowsMissingOrWeakAndFailsFastOnStrongConflict() = runBlocking {
        val payload = fakeMp3("etag-check")
        val loan = LibbyLoan("42", "card", "ETag Book", "Author", null, libraryKey = "deichman", reserveId = "12345678-1234-4abc-8abc-1234567890ab")
        val web = "https://fixture.listen.libbyapp.com/player".toHttpUrl()
        val url = "https://audioclips.cdn.overdrive.com/part.mp3?sig=1".toHttpUrl()

        suspend fun runCase(jobId: String, responseEtag: String?, expectedSuccess: Boolean): Int {
            val calls = java.util.concurrent.atomic.AtomicInteger(0)
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                calls.incrementAndGet()
                okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                    .apply { if (responseEtag != null) header("ETag", responseEtag) }
                    .body(payload.toResponseBody("audio/mpeg".toMediaType())).build()
            }.build()
            val requestId = LibbyBrowserTransfer.begin(loan, jobId)
            val part = LibbyPart(
                url = url,
                bytes = payload.size.toLong(),
                durationMs = 60_000L,
                etag = "\"etag-1\"",
                browserVerified = true,
                browserSpineIndex = 0,
                browserManifestDurationsMs = listOf(60_000L),
                exactPathMatched = true,
            )
            LibbyBrowserTransfer.stage(requireNotNull(LibbyBrowserTransfer.request(requestId)), web, LibbyAudioPlan(listOf(part), emptyList()), emptyMap())
            val dir = Files.createTempDirectory("libby-etag").toFile()
            try {
                val client = LibbyClient(
                    Secrets(), http,
                    "https://api.libbyapp.com/".toHttpUrl(),
                    "https://api.libbyapp.com/".toHttpUrl(),
                    "https://libbyapp.com/".toHttpUrl(),
                    probeDurationMs = { 60_000L },
                )
                if (expectedSuccess) {
                    val audio = client.downloadPrepared(loan, jobId, dir) {}
                    assertArrayEquals(payload, audio.parts.single().readBytes())
                } else {
                    try {
                        client.downloadPrepared(loan, jobId, dir) {}
                        fail("Conflicting strong ETag must fail")
                    } catch (error: LibbyDownloadFailure) {
                        assertTrue(error.cause?.message.orEmpty().contains("representation changed"))
                    }
                    assertTrue(dir.listFiles().orEmpty().isEmpty())
                }
                return calls.get()
            } finally {
                LibbyBrowserTransfer.close(requestId)
                dir.deleteRecursively()
            }
        }

        // Missing ETag on 200 after 206 probe succeeds.
        assertEquals(1, runCase("00000000-0000-0000-0000-000000000021", null, expectedSuccess = true))
        // Weak W/ prefix matching strong ETag succeeds.
        assertEquals(1, runCase("00000000-0000-0000-0000-000000000022", "W/\"etag-1\"", expectedSuccess = true))
        // Conflicting strong ETag fails fast without retrying.
        assertEquals(1, runCase("00000000-0000-0000-0000-000000000023", "\"etag-other\"", expectedSuccess = false))
    }

    @Test fun verifyBrowserPartRejectsContentRangeMatchingAnotherSpinePart() = runBlocking {
        val sample = fakeMp3("probe-part")
        val player = "https://fixture.listen.libbyapp.com/player".toHttpUrl()
        val cdnUrl = "https://audio-eu.cdn.overdrive.com/opaque-token?sig=1".toHttpUrl()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("bytes=0-1023", request.header("Range"))
            okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(206).message("Partial Content")
                .header("Content-Range", "bytes 0-${sample.size - 1}/2000")
                .header("ETag", "\"probe-etag\"")
                .body(sample.toResponseBody("audio/mpeg".toMediaType())).build()
        }.build()
        val client = LibbyClient(Secrets(), http, "https://api.libbyapp.com/".toHttpUrl(), "https://api.libbyapp.com/".toHttpUrl(), "https://libbyapp.com/".toHttpUrl())
        val manifestBytes = listOf(1000L, 2000L, 3000L)

        // Selected part 0 expects 1000 bytes, but response Content-Range total is 2000 (matches part 1!) -> rejected.
        val prefetchedNeighbor = LibbyPart(cdnUrl, bytes = 1000L, durationMs = 60_000L, exactPathMatched = false)
        assertNull(client.verifyBrowserPart(player, prefetchedNeighbor, "", partIndex = 0, manifestBytes = manifestBytes))

        // Selected part 1 expects 2000 bytes -> accepted and preserves exactPathMatched.
        val expectedPart = LibbyPart(cdnUrl, bytes = 2000L, durationMs = 60_000L, exactPathMatched = true)
        val verified = requireNotNull(client.verifyBrowserPart(player, expectedPart, "", partIndex = 1, manifestBytes = manifestBytes))
        assertEquals(2000L, verified.bytes)
        assertEquals("\"probe-etag\"", verified.etag)
        assertTrue(verified.browserVerified)
        assertTrue(verified.exactPathMatched)
    }

    @Test fun duplicateAudioContentGuardRejectsIdenticalBrowserVerifiedPartsAndCleansUp() = runBlocking {
        val identical = fakeMp3("same-bytes-for-both")
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(identical.toResponseBody("audio/mpeg".toMediaType())).build()
        }.build()
        val loan = LibbyLoan("42", "card", "Dup Book", "Author", null, libraryKey = "deichman", reserveId = "12345678-1234-4abc-8abc-1234567890ab")
        val jobId = "00000000-0000-0000-0000-000000000024"
        val requestId = LibbyBrowserTransfer.begin(loan, jobId)
        val web = "https://fixture.listen.libbyapp.com/player".toHttpUrl()
        val manifestDurations = listOf(900_000L, 900_000L)
        val parts = listOf(
            LibbyPart("https://audioclips.cdn.overdrive.com/a.mp3?sig=1".toHttpUrl(), identical.size.toLong(), 900_000L, browserVerified = true, browserSpineIndex = 0, browserManifestDurationsMs = manifestDurations),
            LibbyPart("https://audioclips.cdn.overdrive.com/b.mp3?sig=2".toHttpUrl(), identical.size.toLong(), 900_000L, browserVerified = true, browserSpineIndex = 1, browserManifestDurationsMs = manifestDurations),
        )
        LibbyBrowserTransfer.stage(requireNotNull(LibbyBrowserTransfer.request(requestId)), web, LibbyAudioPlan(parts, emptyList()), emptyMap())
        val dir = Files.createTempDirectory("libby-dup").toFile()
        try {
            val client = LibbyClient(
                Secrets(), http,
                "https://api.libbyapp.com/".toHttpUrl(),
                "https://api.libbyapp.com/".toHttpUrl(),
                "https://libbyapp.com/".toHttpUrl(),
                probeDurationMs = { 900_000L },
            )
            try {
                client.downloadPrepared(loan, jobId, dir) {}
                fail("Duplicate verified audio parts must be rejected")
            } catch (error: LibbyDownloadFailure) {
                assertTrue(error.cause?.message.orEmpty().contains("duplicate audio files"))
            }
            assertTrue(dir.listFiles().orEmpty().isEmpty())
        } finally {
            LibbyBrowserTransfer.close(requestId)
            dir.deleteRecursively()
        }
    }
}
