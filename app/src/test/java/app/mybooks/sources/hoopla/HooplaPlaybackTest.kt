package app.mybooks.sources.hoopla

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DataSource
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.playback.AudioChapter
import app.mybooks.sources.SourceException
import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.nio.file.Files
import java.util.Base64

class HooplaPlaybackTest {
    private class FakeSecretStore : SecretStore {
        val values = mutableMapOf<String, String>()
        override fun read(key: String): String? = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }

    private class FakePlaybackStore : HooplaPlaybackStore {
        var detailByTitleId = mutableMapOf<String, HooplaTitle>()
        var cachedChaptersByTitleId = mutableMapOf<String, List<AudioChapter>>()
        val clearedBookIds = mutableListOf<String>()
        var attachedBook: Book? = null

        override suspend fun titleDetail(titleId: String): HooplaTitle =
            detailByTitleId[titleId] ?: error("Missing fixture detail for $titleId")

        override suspend fun clearStreamTracksForBook(bookId: String) {
            clearedBookIds += bookId
        }

        override suspend fun attachStreamTrackIfMissing(
            bookId: String,
            titleId: String,
            title: String,
            durationMs: Long,
        ): Book {
            val track = AudioTrack(
                uri = HooplaPlayback.streamUri(titleId),
                name = title,
                durationMs = durationMs,
                managed = false,
                offlinePackage = false,
            )
            val updated = Book(
                id = bookId,
                title = title,
                sourceId = HooplaSource.ID,
                sourceBookId = titleId,
                tracks = listOf(track),
                durationMs = durationMs,
            )
            attachedBook = updated
            return updated
        }

        override fun cachedChapters(titleId: String): List<AudioChapter>? = cachedChaptersByTitleId[titleId]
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
    fun ownsProtectedUriBlocksCastOnlyForHooplaProtectedSchemes() {
        val secrets = FakeSecretStore()
        val account = HooplaAccount(secrets, HooplaClient(OkHttpClient(), server.url("/"), allowCustomGatewayForTests = true))
        val playback = HooplaPlayback(account = account, repository = FakePlaybackStore())

        assertTrue(playback.ownsProtectedUri("hoopla-stream:123456"))
        assertTrue(playback.ownsProtectedUri("hoopla-drm:123456"))
        assertTrue(playback.ownsProtectedUri("hoopla-offline:123456"))
        assertTrue(playback.ownsProtectedUri("hoopla-offline-drm:123456"))
        assertFalse(playback.ownsProtectedUri("https://example.com/audio.mp3"))
        assertFalse(playback.ownsProtectedUri("file:///storage/emulated/0/book.m4b"))
        assertFalse(playback.ownsProtectedUri("abs://item-1"))
    }

    @Test
    fun drmTodayCallbackSendsRequiredHeadersAndDecodesJsonOrBinaryLicense() {
        val grant = HooplaPlaybackGrant(
            titleId = "155500",
            mediaKey = "mk-1555",
            circulationId = "circ-987",
            patronId = "patron-321",
            upfrontAuthToken = "upfront-secret-abc",
            licenseUrl = server.url("/license-proxy-widevine/cenc/").toString(),
            expiresAtMs = Long.MAX_VALUE,
        )
        assertFalse(grant.toString().contains("upfront-secret-abc"))

        val callback = HooplaWidevineDrmCallback(
            grant = grant,
            client = OkHttpClient(),
            licenseUrl = server.url("/license-proxy-widevine/cenc/"),
            allowCustomUrlsForTests = true,
        )

        val expectedLicense = byteArrayOf(0x08, 0x01, 0x12, 0x7f, 0x5a, 0x2b)
        val b64License = Base64.getEncoder().encodeToString(expectedLicense)
        server.enqueue(MockResponse().setBody("""{"status":"OK","license":"$b64License"}"""))

        val challenge = byteArrayOf(0x0a, 0x0b, 0x0c)
        val decoded = callback.executeKeyChallenge(challenge)
        assertArrayEquals(expectedLicense, decoded)

        val keyRequest = server.takeRequest()
        assertEquals("POST", keyRequest.method)
        assertEquals("/license-proxy-widevine/cenc/", keyRequest.path)
        assertEquals("upfront-secret-abc", keyRequest.getHeader("x-dt-auth-token"))
        assertNull(keyRequest.getHeader("Authorization"))
        assertNull(keyRequest.getHeader("Cookie"))

        val encodedCustomData = keyRequest.getHeader("x-dt-custom-data")
        assertNotNull(encodedCustomData)
        val customJson = JSONObject(String(Base64.getDecoder().decode(encodedCustomData), Charsets.UTF_8))
        assertEquals("patron-321", customJson.getString("userId"))
        assertEquals("circ-987", customJson.getString("sessionId"))
        assertEquals("hoopla", customJson.getString("merchant"))
        assertArrayEquals(challenge, keyRequest.body.readByteArray())

        // Raw binary license response
        val rawBinary = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        server.enqueue(MockResponse().setBody(Buffer().write(rawBinary)))
        assertArrayEquals(rawBinary, callback.executeKeyChallenge(challenge))
        server.takeRequest()

        // JSON error envelope without "license" fails
        server.enqueue(MockResponse().setBody("""{"status":"ERROR","message":"Denied"}"""))
        try {
            callback.executeKeyChallenge(challenge)
            fail("Expected IOException for JSON response without license")
        } catch (_: IOException) {
        }
        server.takeRequest()

        // Provisioning sends signedRequest query param
        val provisionResponse = byteArrayOf(0x33, 0x44)
        server.enqueue(MockResponse().setBody(Buffer().write(provisionResponse)))
        val provResult = callback.executeProvisionChallenge(
            server.url("/provision?key=test").toString(),
            "signed-payload".toByteArray(Charsets.UTF_8),
        )
        assertArrayEquals(provisionResponse, provResult)
        val provReq = server.takeRequest()
        assertEquals("POST", provReq.method)
        assertEquals("test", provReq.requestUrl?.queryParameter("key"))
        assertEquals("signed-payload", provReq.requestUrl?.queryParameter("signedRequest"))
    }

    @Test
    fun productionDrmPolicyRejectsForeignLicenseAndCleartextProvisionUrls() {
        val grant = HooplaPlaybackGrant(
            titleId = "1",
            mediaKey = "mk",
            circulationId = "c1",
            patronId = "p1",
            upfrontAuthToken = "auth",
            licenseUrl = HooplaPlayback.DEFAULT_LICENSE_URL.toString(),
            expiresAtMs = Long.MAX_VALUE,
        )
        val badCallback = HooplaWidevineDrmCallback(
            grant = grant,
            client = OkHttpClient(),
            licenseUrl = "https://evil.test/license".toHttpUrl(),
            allowCustomUrlsForTests = false,
        )
        try {
            badCallback.executeKeyChallenge(byteArrayOf(1, 2))
            fail("Expected foreign license host rejection")
        } catch (_: IOException) {
        }

        try {
            HooplaWidevineDrmCallback.validateProvisionUrl("http://www.googleapis.com/provision", allowCustomUrlsForTests = false)
            fail("Expected cleartext provisioning rejection")
        } catch (_: IOException) {
        }
        assertTrue(HooplaPlayback.isOfficialLicenseUrl(HooplaPlayback.DEFAULT_LICENSE_URL))
        assertFalse(HooplaPlayback.isOfficialLicenseUrl("http://lic.drmtoday.com/license-proxy-widevine/cenc/".toHttpUrl()))
    }

    @Test
    fun prepareMintsEphemeralGrantResolvesDashManifestAndExpiresOnTtlOrDisconnect() = runBlocking {
        var now = 1_000_000L
        val secrets = FakeSecretStore()
        val session = HooplaAccountSession(
            token = "bearer-tok",
            userId = "user-1",
            email = "listener@example.test",
            patrons = listOf(HooplaPatron("patron-1", "lib-1", "Public Library")),
            activePatronId = "patron-1",
            deviceId = "device-uuid",
        )
        secrets.write(HooplaAccount.KEY, HooplaAccount.encodeSession(session))

        val client = HooplaClient(OkHttpClient(), server.url("/"), allowCustomGatewayForTests = true)
        val account = HooplaAccount(secrets, client)
        val grantStore = HooplaGrantStore { now }
        account.addInvalidationListener { grantStore.clear() }

        val store = FakePlaybackStore()
        store.detailByTitleId["778899"] = HooplaTitle(
            id = "778899",
            title = "The Left Hand of Darkness",
            durationSeconds = 36_000L,
            mediaKey = "mk-778899",
            chapters = listOf(
                HooplaChapter("1", "A Parade in Erhenrang", 0.0, 600.0, 1),
                HooplaChapter("2", "The Place Inside the Blizzard", 600.0, 900.0, 2),
            ),
            circulation = HooplaCirculation("circ-778", "2026-11-20", "2026-12-11", true, "PPU", "patron-1"),
        )

        val playback = HooplaPlayback(
            account = account,
            repository = store,
            client = client,
            grantStore = grantStore,
            licenseUrl = server.url("/license-proxy-widevine/cenc/"),
            allowCustomLicenseUrlForTests = true,
            nowMs = { now },
        )

        server.enqueue(MockResponse().setBody("ephemeral-upfront-auth"))
        val book = Book(
            id = "book-row-1",
            title = "The Left Hand of Darkness",
            sourceId = HooplaSource.ID,
            sourceBookId = "778899",
        )

        val prepared = playback.prepare(book)
        assertEquals(listOf(AudioTrack("hoopla-stream:778899", "The Left Hand of Darkness", 36_000_000L, managed = false, offlinePackage = false)), prepared.tracks)
        // Upfront auth token must NEVER be persisted into SecretStore
        assertFalse(secrets.values[HooplaAccount.KEY]!!.contains("ephemeral-upfront-auth"))

        val resolved = playback.resolvePlaybackMedia("hoopla-stream:778899")
        assertNotNull(resolved)
        assertEquals("https://dash.hoopladigital.com/mk-778899/Manifest.mpd", resolved!!.manifestUrl)
        assertEquals(MimeTypes.APPLICATION_MPD, resolved.mimeType)
        assertEquals("hoopla-drm:778899", resolved.customCacheKey)
        assertEquals(C.WIDEVINE_UUID, resolved.drmUuid)

        val chapters = playback.chapters(prepared)!!
        assertEquals(2, chapters.size)
        assertEquals(0L, chapters[0].startMs)
        assertEquals(600_000L, chapters[0].endMs)
        assertEquals(600_000L, chapters[1].startMs)
        assertEquals(1_500_000L, chapters[1].endMs)

        // TTL expiry invalidates grant
        now += HooplaPlayback.GRANT_TTL_MS + 1L
        try {
            playback.resolvePlaybackMedia("hoopla-stream:778899")
            fail("Expected expired grant failure")
        } catch (_: IllegalStateException) {
        }

        // Re-prepare then disconnect clears grant immediately
        server.enqueue(MockResponse().setBody("ephemeral-upfront-auth-2"))
        playback.prepare(book)
        assertNotNull(playback.resolvePlaybackMedia("hoopla-stream:778899"))
        account.disconnect()
        try {
            playback.resolvePlaybackMedia("hoopla-stream:778899")
            fail("Expected grant cleared after disconnect")
        } catch (_: IllegalStateException) {
        }
    }

    @Test
    fun prepareClearsStreamTracksWhenLoanEndedAndIntegrationHasNoDownloadCapability() = runBlocking {
        val secrets = FakeSecretStore()
        val session = HooplaAccountSession(
            token = "bearer-tok",
            userId = "user-1",
            email = null,
            patrons = listOf(HooplaPatron("patron-1", "lib-1", "Public Library")),
            activePatronId = "patron-1",
            deviceId = "device-uuid",
        )
        secrets.write(HooplaAccount.KEY, HooplaAccount.encodeSession(session))
        val client = HooplaClient(OkHttpClient(), server.url("/"), allowCustomGatewayForTests = true)
        val account = HooplaAccount(secrets, client)
        val store = FakePlaybackStore()
        store.detailByTitleId["999"] = HooplaTitle(
            id = "999",
            title = "Expired Loan",
            circulation = null,
            mediaKey = null,
        )
        val playback = HooplaPlayback(account, store, client)
        val book = Book(
            id = "local-row-99",
            title = "Expired Loan",
            sourceId = HooplaSource.ID,
            sourceBookId = "999",
            tracks = listOf(AudioTrack("hoopla-stream:999", "Expired Loan", managed = false, offlinePackage = false)),
        )

        try {
            playback.prepare(book)
            fail("Expected error when loan ended")
        } catch (_: IllegalStateException) {
        }
        assertEquals(listOf("local-row-99"), store.clearedBookIds)

        val integration = hooplaIntegration(source = HooplaSource(client), repository = null, playback = playback)
        assertNull(integration.downloads)
        assertNotNull(integration.playback)
        assertNotNull(integration.drmPlayback)
        assertEquals(HooplaSource.ID, integration.sourceId)

        // Signed-out prepare requires authentication
        account.disconnect()
        try {
            playback.prepare(book)
            fail("Expected AuthRequired when signed out")
        } catch (_: SourceException.AuthRequired) {
        }
    }

    @Test
    fun offlinePrepareMediaResolutionAndChaptersUseZeroNetworkAndCleanUpExpired() = runBlocking {
        val tempDir = Files.createTempDirectory("hoopla-pb-offline").toFile()
        try {
            val secrets = FakeSecretStore()
            val session = HooplaAccountSession(
                token = "bearer-tok",
                userId = "user-1",
                email = null,
                patrons = listOf(HooplaPatron("patron-1", "lib-1", "Public Library")),
                activePatronId = "patron-1",
                deviceId = "device-uuid",
            )
            secrets.write(HooplaAccount.KEY, HooplaAccount.encodeSession(session))
            val client = HooplaClient(OkHttpClient(), server.url("/"), allowCustomGatewayForTests = true)
            val account = HooplaAccount(secrets, client)
            val playbackStore = FakePlaybackStore()
            val offlineStore = HooplaOfflineStore(tempDir, secrets)

            var durations = 3600L to 3600L
            val wrappedFactory = DataSource.Factory { error("unused") }
            val backend = object : HooplaOfflineDrmBackend {
                override suspend fun prepareDashManifest(manifestUrl: String, titleId: String) =
                    error("unexpected prepareDashManifest")

                override suspend fun acquireOfflineLicense(prepared: HooplaOfflineDrmBackend.PreparedManifest, grant: HooplaPlaybackGrant) =
                    error("unexpected acquireOfflineLicense")

                override suspend fun licenseDurationsRemainingSec(keySetId: ByteArray) = durations
                override suspend fun releaseOfflineLicense(keySetId: ByteArray) = Unit
                override suspend fun downloadSegments(prepared: HooplaOfflineDrmBackend.PreparedManifest, onProgress: (Long, Long) -> Unit) = 0L
                override suspend fun removeSegments(titleId: String, manifestUrl: String) = Unit
                override fun wrapPlaybackDataSourceFactory(upstream: DataSource.Factory) = wrappedFactory
            }

            var now = 1_700_000_000_000L
            val keySet = byteArrayOf(0x41, 0x42, 0x43)
            offlineStore.saveRecord(
                HooplaOfflineRecord(
                    titleId = "555111",
                    jobId = "job-555",
                    mediaKey = "mk-555",
                    circulationId = "circ-555",
                    patronId = "patron-1",
                    accountScope = "user-1:patron-1",
                    manifestUrl = "https://dash.hoopladigital.com/mk-555/Manifest.mpd",
                    dueAtEpochMs = now + 100_000L,
                    durationMs = 20_000_000L,
                    sizeBytes = 5_000_000L,
                    chapters = listOf(HooplaChapter("1", "Offline Intro", 0.0, 250.0, 1)),
                    ready = true,
                ),
                keySet,
            )

            val offlineEngine = HooplaOfflineEngine(
                account = account,
                detailFetcher = { error("detailFetcher must not run offline") },
                store = offlineStore,
                backend = backend,
                nowMs = { now },
            )
            val playback = HooplaPlayback(
                account = account,
                repository = playbackStore,
                client = client,
                offlineEngine = offlineEngine,
                nowMs = { now },
            )

            val offlineBook = Book(
                id = "offline-row-1",
                title = "Offline Book",
                sourceId = HooplaSource.ID,
                sourceBookId = "555111",
                tracks = listOf(AudioTrack("hoopla-offline:555111", "Offline Book", 20_000_000L, managed = true, offlinePackage = true)),
            )

            val requestsBefore = server.requestCount
            val prepared = playback.prepare(offlineBook)
            assertSame(offlineBook, prepared)
            assertEquals(requestsBefore, server.requestCount)

            val resolved = playback.resolvePlaybackMedia("hoopla-offline:555111")
            assertNotNull(resolved)
            assertEquals("https://dash.hoopladigital.com/mk-555/Manifest.mpd", resolved!!.manifestUrl)
            assertEquals(MimeTypes.APPLICATION_MPD, resolved.mimeType)
            assertEquals("hoopla-offline-drm:555111", resolved.customCacheKey)
            assertEquals(C.WIDEVINE_UUID, resolved.drmUuid)
            assertArrayEquals(keySet, resolved.keySetId)
            assertNull(resolved.grant)

            val chapters = playback.chapters(offlineBook)!!
            assertEquals(1, chapters.size)
            assertEquals("Offline Intro", chapters[0].title)
            assertEquals(0L, chapters[0].startMs)
            assertEquals(250_000L, chapters[0].endMs)
            assertEquals(requestsBefore, server.requestCount)

            val upstream = DataSource.Factory { error("unused") }
            assertSame(wrappedFactory, playback.wrapPlaybackDataSourceFactory(upstream))

            // Expired license in prepare() clears offline track and fails
            durations = 0L to 0L
            try {
                playback.prepare(offlineBook)
                fail("Expected expired offline license error")
            } catch (_: IllegalStateException) {
            }
            assertEquals(listOf("offline-row-1"), playbackStore.clearedBookIds)
            assertFalse(offlineEngine.hasReadyRecord("555111"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
