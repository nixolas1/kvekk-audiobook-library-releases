package app.mybooks.sources.libby

import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class LibbyChipRecoveryTest {
    private class Secrets(var saved: String) : SecretStore {
        override fun read(key: String) = saved
        override fun write(key: String, value: String) { saved = value }
        override fun delete(key: String) { saved = "" }
    }
    @Test fun missingChipRefreshesSameDeviceAndRetriesPassportOnce() = runBlocking { fixture("success") }
    @Test fun changedChipNeverReplacesConnectedIdentity() = runBlocking { fixture("mismatch") }
    @Test fun repeatedMissingChipStopsAfterOneRefresh() = runBlocking { fixture("repeated") }
    @Test fun legacyIdentityMigratesOnlyAfterSameLoanIsConfirmed() = runBlocking { fixture("legacy") }
    @Test fun legacyIdentityDoesNotMigrateToAnUnrelatedLoan() = runBlocking { fixture("wrong-loan") }

    private suspend fun fixture(mode: String) {
        val initial = if (mode in setOf("legacy", "wrong-loan")) "old" else """{"identity":"old","chip":"device-original"}"""
        val secrets = Secrets(initial)
        var opens = 0; var refreshes = 0; var syncs = 0
        val server = MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                val body = when (path) {
                    "/" -> "version: '1.2.3'"
                    "/chip/sync" -> {
                        syncs++
                        val id = if (mode == "wrong-loan" && syncs > 1) "99" else "42"
                        """{"cards":[{"cardId":"card"}],"loans":[{"id":"$id","cardId":"card","title":"Fixture","type":"audiobook"}]}"""
                    }
                    "/chip" -> {
                        refreshes++
                        assertEquals("POST", request.method)
                        assertEquals("Bearer old", request.getHeader("Authorization"))
                        if (mode !in setOf("legacy", "wrong-loan")) assertEquals("device", request.requestUrl!!.queryParameter("v"))
                        """{"identity":"renewed","chip":"${if (mode == "mismatch") "other-device" else "device-original"}"}"""
                    }
                    "/open/audiobook/card/card/title/42" -> {
                        opens++
                        if (opens == 1 || mode == "repeated") return MockResponse().setResponseCode(403).setBody("""{"result":"missing_chip"}""")
                        assertEquals("Bearer renewed", request.getHeader("Authorization"))
                        """{"message":"session=fixture","urls":{"web":"https://fixture.listen.libbyshelf.com/","openbook":"https://fixture.listen.libbyshelf.com/_d/openbook.json","rosters":"https://fixture.listen.libbyshelf.com/_d/roster.json"}}"""
                    }
                    "/_d/roster.json" -> return MockResponse().setHeader("Set-Cookie", "d=fixture; Path=/").setBody("""[{"id":"title-content","group":"title-content","entries":[{"url":"https://fixture.listen.libbyshelf.com/one.mp3?sig=fixture","bytes":3}]}]""")
                    "/_d/openbook.json" -> """{"spine":[{"path":"one.mp3?sig=fixture","-odread-original-path":"one.mp3","audio-duration":1,"-odread-spine-position":0,"-odread-file-bytes":3}]}"""
                    "/one.mp3" -> "one"
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setBody(body)
            }
        }
        server.start()
        val dir = Files.createTempDirectory("libby-chip").toFile()
        try {
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath).newBuilder().encodedQuery(request.url.encodedQuery).build()).build())
            }.build()
            val base = "https://sentry.libbyapp.com/".toHttpUrl()
            val client = LibbyClient(secrets, http, base, base, "https://libbyapp.com/".toHttpUrl())
            val loan = client.loans().single()
            if (mode in setOf("success", "legacy")) {
                assertEquals("one", client.download(loan, dir) {}.parts.single().readText())
                assertTrue(secrets.saved.contains("renewed"))
                assertTrue(secrets.saved.contains("device-original"))
            } else {
                try { client.download(loan, dir) {}; fail("Expected bounded recovery failure") }
                catch (error: LibbyDownloadFailure) { assertEquals("loan authorization", error.stage) }
                assertEquals(if (mode == "repeated") true else false, secrets.saved.contains("renewed"))
                assertTrue(dir.listFiles().orEmpty().isEmpty())
            }
            assertEquals(1, refreshes)
            assertEquals(if (mode in setOf("mismatch", "wrong-loan")) 1 else 2, opens)
        } finally { server.shutdown(); dir.deleteRecursively() }
    }

    @Test fun multiAccountMissingChipRefreshesOnlyOwningAccount() = runBlocking {
        val secrets = Secrets("""{"version":2,"accounts":[{"id":"chip1-orig","identity":"tok-1","chip":"chip1-orig"},{"id":"chip2-orig","identity":"tok-2","chip":"chip2-orig"}]}""")
        var opens = 0
        var refreshes = 0
        val server = MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                val auth = request.getHeader("Authorization")
                val body = when (path) {
                    "/" -> "version: '1.2.3'"
                    "/chip/sync" -> when (auth) {
                        "Bearer tok-1" -> """{"cards":[{"cardId":"card-1"}],"loans":[{"id":"11","cardId":"card-1","title":"One","type":"audiobook"}]}"""
                        "Bearer tok-2", "Bearer renewed-2" -> """{"cards":[{"cardId":"card-2"}],"loans":[{"id":"22","cardId":"card-2","title":"Two","type":"audiobook"}]}"""
                        else -> return MockResponse().setResponseCode(401)
                    }
                    "/chip" -> {
                        refreshes++
                        assertEquals("Bearer tok-2", auth)
                        assertEquals("chip2", request.requestUrl!!.queryParameter("v"))
                        """{"identity":"renewed-2","chip":"chip2-orig"}"""
                    }
                    "/open/audiobook/card/card-2/title/22" -> {
                        opens++
                        if (opens == 1) {
                            assertEquals("Bearer tok-2", auth)
                            return MockResponse().setResponseCode(403).setBody("""{"result":"missing_chip"}""")
                        }
                        assertEquals("Bearer renewed-2", auth)
                        """{"message":"session=fixture","urls":{"web":"https://fixture.listen.libbyshelf.com/","openbook":"https://fixture.listen.libbyshelf.com/_d/openbook.json","rosters":"https://fixture.listen.libbyshelf.com/_d/roster.json"}}"""
                    }
                    "/_d/roster.json" -> return MockResponse().setHeader("Set-Cookie", "d=fixture; Path=/").setBody("""[{"id":"title-content","group":"title-content","entries":[{"url":"https://fixture.listen.libbyshelf.com/one.mp3?sig=fixture","bytes":3}]}]""")
                    "/_d/openbook.json" -> """{"spine":[{"path":"one.mp3?sig=fixture","-odread-original-path":"one.mp3","audio-duration":1,"-odread-spine-position":0,"-odread-file-bytes":3}]}"""
                    "/one.mp3" -> "one"
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setBody(body)
            }
        }
        server.start()
        val dir = Files.createTempDirectory("libby-chip-multi").toFile()
        try {
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath).newBuilder().encodedQuery(request.url.encodedQuery).build()).build())
            }.build()
            val base = "https://sentry.libbyapp.com/".toHttpUrl()
            val client = LibbyClient(secrets, http, base, base, "https://libbyapp.com/".toHttpUrl())
            val loan2 = client.loans().first { it.cardId == "card-2" }
            assertEquals("one", client.download(loan2, dir) {}.parts.single().readText())
            assertEquals(1, refreshes)
            assertEquals(2, opens)

            val stored = org.json.JSONObject(secrets.saved)
            assertEquals(2, stored.getInt("version"))
            val accounts = stored.getJSONArray("accounts")
            assertEquals(2, accounts.length())
            val byId = (0 until accounts.length()).associate {
                val obj = accounts.getJSONObject(it)
                obj.getString("id") to obj.getString("identity")
            }
            assertEquals("tok-1", byId["chip1-orig"])
            assertEquals("renewed-2", byId["chip2-orig"])
        } finally {
            server.shutdown()
            dir.deleteRecursively()
        }
    }
}
