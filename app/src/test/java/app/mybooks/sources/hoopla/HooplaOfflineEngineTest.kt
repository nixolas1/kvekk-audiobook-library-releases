package app.mybooks.sources.hoopla

import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DataSource
import app.mybooks.downloads.TransferFailure
import app.mybooks.downloads.TransferStates
import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

class HooplaOfflineEngineTest {
    private class FakeSecretStore : SecretStore {
        val values = mutableMapOf<String, String>()
        override fun read(key: String): String? = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }

    private class FakeOfflineBackend : HooplaOfflineDrmBackend {
        var prepared = HooplaOfflineDrmBackend.PreparedManifest(
            downloadRequest = "req-1",
            hasAudioDrm = true,
            drmFormat = "fmt",
            durationMs = 36_000_000L,
        )
        var acquiredKeySetId: ByteArray = byteArrayOf(0x11, 0x22, 0x33, 0x44)
        var licenseDurations: Pair<Long, Long> = 604_800L to 604_800L
        var downloadedBytes: Long = 12_345_678L
        var downloadException: Throwable? = null
        var onDownloadStart: (() -> Unit)? = null

        val releasedKeys = mutableListOf<ByteArray>()
        val removedSegments = mutableListOf<Pair<String, String>>()
        var licenseQueries = 0

        override suspend fun prepareDashManifest(manifestUrl: String, titleId: String) = prepared

        override suspend fun acquireOfflineLicense(
            prepared: HooplaOfflineDrmBackend.PreparedManifest,
            grant: HooplaPlaybackGrant,
        ): ByteArray = acquiredKeySetId

        override suspend fun licenseDurationsRemainingSec(keySetId: ByteArray): Pair<Long, Long> {
            licenseQueries++
            return licenseDurations
        }

        override suspend fun releaseOfflineLicense(keySetId: ByteArray) {
            releasedKeys += keySetId
        }

        override suspend fun downloadSegments(
            prepared: HooplaOfflineDrmBackend.PreparedManifest,
            onProgress: (Long, Long) -> Unit,
        ): Long {
            onDownloadStart?.invoke()
            downloadException?.let { throw it }
            onProgress(downloadedBytes / 2, downloadedBytes)
            onProgress(downloadedBytes, downloadedBytes)
            return downloadedBytes
        }

        override suspend fun removeSegments(titleId: String, manifestUrl: String) {
            removedSegments += titleId to manifestUrl
        }

        override fun wrapPlaybackDataSourceFactory(upstream: DataSource.Factory): DataSource.Factory = upstream
    }

    private lateinit var tempDir: File
    private lateinit var server: MockWebServer
    private lateinit var secrets: FakeSecretStore
    private lateinit var account: HooplaAccount
    private lateinit var store: HooplaOfflineStore
    private lateinit var backend: FakeOfflineBackend

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("hoopla-offline-test").toFile()
        server = MockWebServer()
        server.start()
        secrets = FakeSecretStore()
        val session = HooplaAccountSession(
            token = "bearer-tok-offline",
            userId = "user-1",
            email = "listener@example.test",
            patrons = listOf(HooplaPatron("patron-1", "lib-1", "City Library")),
            activePatronId = "patron-1",
            deviceId = "device-uuid-1",
        )
        secrets.write(HooplaAccount.KEY, HooplaAccount.encodeSession(session))
        account = HooplaAccount(secrets, HooplaClient(OkHttpClient(), server.url("/"), allowCustomGatewayForTests = true))
        store = HooplaOfflineStore(tempDir, secrets)
        backend = FakeOfflineBackend()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun offlineReferenceMatchesUrlRulesSetReferenceAndRejectsInvalidPayloads() {
        val setReferenceRegex = Regex("[a-z0-9._-]{1,64}:[A-Za-z0-9._~=+-]{1,200}")
        val bookId = UUID.randomUUID().toString()
        val payload = HooplaOfflineReference.encode(bookId, "188811")
        val locator = "${HooplaSource.ID}:$payload"
        assertTrue(setReferenceRegex.matches(locator))
        assertEquals(bookId to "188811", HooplaOfflineReference.decode(payload))

        try {
            HooplaOfflineReference.decode("book~188811~not-a-uuid")
            fail()
        } catch (_: IllegalArgumentException) {
        }
        try {
            HooplaOfflineReference.encode("a".repeat(170), "188811")
            fail()
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun downloadJournalsBeforeSegmentsCompletesAndVerifiesOfflineWithZeroNetwork() = runBlocking {
        val detail = HooplaTitle(
            id = "188811",
            title = "Project Hail Mary",
            durationSeconds = 57960L,
            mediaKey = "mk-phm-1",
            chapters = listOf(
                HooplaChapter("1", "Opening", 0.0, 300.0, 1),
                HooplaChapter("2", "Discovery", 300.0, 400.0, 2),
            ),
            circulation = HooplaCirculation(
                id = "circ-77",
                borrowedDate = "2026-11-20T00:00:00Z",
                dueDate = "2099-12-31T23:59:59Z",
                isRenewable = true,
                licenseType = "PPU",
                patronId = "patron-1",
            ),
        )
        var now = 1_700_000_000_000L
        var readyFlagAtSegmentStart: Boolean? = null
        backend.onDownloadStart = {
            readyFlagAtSegmentStart = store.readRecord("188811")?.ready
        }

        val engine = HooplaOfflineEngine(
            account = account,
            detailFetcher = { detail },
            store = store,
            backend = backend,
            licenseUrl = server.url("/license"),
            nowMs = { now },
        )

        server.enqueue(MockResponse().setBody("""{"token":"upfront-secret-drm"}"""))
        val statuses = mutableListOf<String>()
        val progress = mutableListOf<Pair<Long, Long>>()
        val bookId = UUID.randomUUID().toString()
        val payload = HooplaOfflineReference.encode(bookId, "188811")

        val asset = engine.download(
            jobId = "job-1",
            payload = payload,
            title = "Project Hail Mary",
            onStatus = { s, _ -> statuses += s },
            onProgress = { d, t -> progress += d to t },
        )

        // Journaled ready=false BEFORE segments started!
        assertEquals(false, readyFlagAtSegmentStart)
        assertTrue(statuses.contains(TransferStates.RESOLVING))
        assertTrue(statuses.contains(TransferStates.DOWNLOADING))
        assertTrue(progress.isNotEmpty())
        assertEquals("hoopla-offline:188811", asset.uri)
        assertEquals(MimeTypes.APPLICATION_MPD, asset.mimeType)
        assertTrue(asset.offlinePackage)
        assertEquals(57_960_000L, asset.durationMs)
        assertEquals(12_345_678L, asset.sizeBytes)

        val savedRecord = store.readRecord("188811")
        assertNotNull(savedRecord)
        assertTrue(savedRecord!!.ready)
        assertEquals("job-1", savedRecord.jobId)
        assertArrayEquals(backend.acquiredKeySetId, store.readKeySetId("188811"))
        // Upfront DRM token & bearer token must never appear in offline store or record JSON
        val recordFileText = File(tempDir, "records/188811.json").readText()
        assertFalse(recordFileText.contains("upfront-secret-drm"))
        assertFalse(recordFileText.contains("bearer-tok-offline"))
        assertTrue(engine.ownsOfflinePackage("job-1"))
        assertTrue(engine.ownsOfflinePackage("hoopla-offline:188811"))
        assertEquals(2, engine.cachedChapters("188811")?.size)

        // Zero-network verifyOfflineReadable succeeds without hitting server
        val requestCountBefore = server.requestCount
        val verified = engine.verifyOfflineReadable("188811")
        assertEquals("188811", verified.titleId)
        assertEquals(requestCountBefore, server.requestCount)

        // Mismatched account scope fails without deleting
        try {
            engine.verifyOfflineReadable("188811", expectedScope = "user-1:other-patron")
            fail()
        } catch (_: IllegalStateException) {
        }
        assertTrue(engine.hasReadyRecord("188811"))

        // Remove by jobId cleans up license, segments, record, and secret
        assertEquals("188811", engine.removeByIdOrUri("job-1"))
        assertFalse(engine.hasReadyRecord("188811"))
        assertNull(store.readRecord("188811"))
        assertNull(store.readKeySetId("188811"))
        assertEquals(1, backend.releasedKeys.size)
        assertEquals(1, backend.removedSegments.size)
    }

    @Test
    fun refusedOfflineLicenseImmediatelyReleasesKeySetIdAndRejects() = runBlocking {
        val detail = HooplaTitle(
            id = "4455",
            title = "Online Only Title",
            durationSeconds = 1000L,
            mediaKey = "mk-4455",
            circulation = HooplaCirculation("c-1", null, "2099-01-01T00:00:00Z", false, "PPU", "patron-1"),
        )
        backend.licenseDurations = 0L to 0L
        val engine = HooplaOfflineEngine(account, { detail }, store, backend, server.url("/license"))
        server.enqueue(MockResponse().setBody("upfront-1"))

        try {
            engine.download(
                jobId = "job-refused",
                payload = HooplaOfflineReference.encode(UUID.randomUUID().toString(), "4455"),
                title = "Online Only Title",
                onStatus = { _, _ -> },
                onProgress = { _, _ -> },
            )
            fail("Expected TransferFailure when offline license duration <= 0")
        } catch (err: TransferFailure) {
            assertTrue(err.message.orEmpty().contains("stream it while online"))
        }
        assertEquals(1, backend.releasedKeys.size)
        assertNull(store.readRecord("4455"))
        assertNull(store.readKeySetId("4455"))
    }

    @Test
    fun cancellationOrFailureDuringSegmentDownloadCleansUpLicenseAndSegments() = runBlocking {
        val detail = HooplaTitle(
            id = "7788",
            title = "Cancelled Book",
            durationSeconds = 1000L,
            mediaKey = "mk-7788",
            circulation = HooplaCirculation("c-2", null, "2099-01-01T00:00:00Z", false, "PPU", "patron-1"),
        )
        backend.downloadException = CancellationException("User cancelled")
        val engine = HooplaOfflineEngine(account, { detail }, store, backend, server.url("/license"))
        server.enqueue(MockResponse().setBody("upfront-2"))

        try {
            engine.download(
                jobId = "job-cancel",
                payload = HooplaOfflineReference.encode(UUID.randomUUID().toString(), "7788"),
                title = "Cancelled Book",
                onStatus = { _, _ -> },
                onProgress = { _, _ -> },
            )
            fail()
        } catch (_: CancellationException) {
        }
        assertEquals(1, backend.releasedKeys.size)
        assertEquals(1, backend.removedSegments.size)
        assertNull(store.readRecord("7788"))
        assertNull(store.readKeySetId("7788"))
    }

    @Test
    fun expiredDueDateOrRevokedMediaDrmLicenseAutoCleansUpOnVerify() = runBlocking {
        var now = 2_000_000_000_000L
        val record = HooplaOfflineRecord(
            titleId = "9001",
            jobId = "job-9001",
            mediaKey = "mk-9001",
            circulationId = "circ-9001",
            patronId = "patron-1",
            accountScope = "user-1:patron-1",
            manifestUrl = "https://dash.hoopladigital.com/mk-9001/Manifest.mpd",
            dueAtEpochMs = now + 10_000L,
            durationMs = 1000L,
            sizeBytes = 500L,
            ready = true,
        )
        store.saveRecord(record, byteArrayOf(0x01, 0x02))
        val engine = HooplaOfflineEngine(account, { error("no network") }, store, backend, nowMs = { now })

        // Healthy at t=now
        assertEquals("9001", engine.verifyOfflineReadable("9001").titleId)

        // Revoked DRM license at t=now
        backend.licenseDurations = 0L to 100L
        try {
            engine.verifyOfflineReadable("9001")
            fail()
        } catch (_: IllegalStateException) {
        }
        assertNull(store.readRecord("9001"))
        assertNull(store.readKeySetId("9001"))
        assertEquals(1, backend.releasedKeys.size)

        // Expired loan dueDate auto-cleans up without calling DRM
        store.saveRecord(record.copy(dueAtEpochMs = now - 1L), byteArrayOf(0x03, 0x04))
        backend.licenseDurations = 500L to 500L
        try {
            engine.verifyOfflineReadable("9001")
            fail()
        } catch (_: IllegalStateException) {
        }
        assertNull(store.readRecord("9001"))
        assertEquals(2, backend.releasedKeys.size)
        assertEquals(2, backend.removedSegments.size)
    }
}
