package app.mybooks.sources

import app.mybooks.data.Book
import app.mybooks.downloads.*
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.drm.DrmSessionManager
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class NativeSourceIntegrationTest {
    @Test fun completedQueueIdReachesNativeAttachmentAfterProcessRestart() = runBlocking {
        var completed: String? = null
        val capability = object : NativeDownloadCapability {
            override suspend fun enqueue(book: Book, transfers: DownloadCoordinator): String = error("Unused")
            override suspend fun resolveFiles(payload: String): List<HttpFileInput> = error("Unused")
            override suspend fun attachDownloaded(payload: String, assets: List<DownloadedAudio>) = error("Queue identity required")
            override suspend fun attachDownloaded(payload: String, assets: List<DownloadedAudio>, jobId: String) { completed = jobId }
        }
        val registry = NativeSourceRegistry(listOf(NativeSourceIntegration("fixture-native", downloads = capability)))
        assertTrue(registry.attachDownloaded("fixture-native:opaque-published-request", emptyList(), "durable-job"))
        assertEquals("durable-job", completed)
    }
    private class SecondAdapter : NativeDownloadCapability {
        val resolved = mutableListOf<String>()
        val attached = mutableListOf<Pair<String, List<DownloadedAudio>>>()
        override suspend fun enqueue(book: Book, transfers: DownloadCoordinator): String = error("Not needed by resolver test")
        override suspend fun resolveFiles(payload: String): List<HttpFileInput> {
            require(payload == "recording-2") { "Unknown recording" }
            resolved += payload
            return listOf(HttpFileInput("https://second.example/chapter.mp3", "Chapter", stableIdentity = "second-account:recording-2"))
        }
        override suspend fun attachDownloaded(payload: String, assets: List<DownloadedAudio>) { attached += payload to assets }
    }
    @Test fun secondNativeAdapterActuallyResolvesAndAttachesWithoutProviderBranches() = runBlocking {
        val second = SecondAdapter()
        val registry = NativeSourceRegistry(listOf(NativeSourceIntegration("second-server", downloads = second)))
        val files = registry.resolveFiles("second-server:recording-2") { error("Native references must not fall through") }
        assertEquals("https://second.example/chapter.mp3", files.single().url)
        val assets = listOf(DownloadedAudio("content://fixture/book", "Chapter"))
        assertTrue(registry.attachDownloaded("second-server:recording-2", assets))
        assertEquals(listOf("recording-2"), second.resolved)
        assertEquals(assets, second.attached.single().second)
    }
    @Test fun ordinaryLocatorsRemainUntouchedAndRegisteredInvalidReferencesFailClosed() = runBlocking {
        val registry = NativeSourceRegistry(listOf(NativeSourceIntegration("second-server", downloads = SecondAdapter()), NativeSourceIntegration("catalog-only")))
        val ordinary = listOf("https://public.example/audio?signature=" + "x".repeat(600), "magnet:?xt=urn:btih:" + "a".repeat(600), "plain local reference", "json-plugin:book-3")
        val fallback = mutableListOf<String>()
        ordinary.forEach { value ->
            registry.resolveFiles(value) { fallback += it; emptyList() }
            assertFalse(registry.attachDownloaded(value, emptyList()))
        }
        assertEquals(ordinary, fallback)
        for (invalid in listOf("second-server", "second-server:", "second-server:" + "x".repeat(301), "second-server:unknown", "catalog-only:item")) {
            try { registry.resolveFiles(invalid) { fallback += it; emptyList() }; fail("Expected rejection") }
            catch (_: IllegalArgumentException) { }
            catch (_: IllegalStateException) { }
        }
        assertEquals(ordinary.size, fallback.size)
    }
    @Test fun secondNativePlaybackReceivesPreparedPositionChaptersAndCapturedOutputEvent() = runBlocking {
        val events = mutableListOf<NativePlaybackEvent>()
        val playback = object : NativePlaybackCapability {
            override suspend fun prepare(book: Book) = book.copy(positionMs = 3000)
            override suspend fun chapters(book: Book) = listOf(app.mybooks.playback.AudioChapter("Second chapter", 0, 0, 9000))
            override suspend fun record(event: NativePlaybackEvent) { events += event }
        }
        val registry = NativeSourceRegistry(listOf(NativeSourceIntegration("second-server", playback = playback)))
        val book = Book(title = "Second recording", sourceId = "second-server")
        val capability = registry.playback(book)!!
        assertEquals(3000L, capability.prepare(book).positionMs)
        assertEquals("Second chapter", capability.chapters(book)!!.single().title)
        val event = NativePlaybackEvent(book.id, 0, 5000, listenedMs = 1000, eventAt = 12345, startPosition = 3000)
        capability.record(event); assertEquals(listOf(event), events)
        assertNull(registry.playback(Book(title = "Ordinary local")))
    }
    @Test fun secondCatalogImporterIsInvokedThroughItsOptionalCapability() = runBlocking {
        val selected = CatalogBook("second-server", "account:library:recording", "Recording", "Reader")
        var imported: CatalogBook? = null
        val registry = NativeSourceRegistry(listOf(NativeSourceIntegration("second-server", catalogImport = object : NativeCatalogImport {
            override suspend fun importCatalog(book: CatalogBook): Book {
                imported = book
                return Book(title = book.title, sourceId = book.sourceId, sourceBookId = book.id)
            }
        })))
        val result = registry[selected.sourceId]!!.catalogImport!!.importCatalog(selected)
        assertEquals(selected, imported); assertEquals(selected.id, result.sourceBookId)
        assertNull(registry["ordinary-source"])
    }
    @Test fun catalogRegistrationCannotImpersonateAnotherSource() {
        val catalog = object : CatalogSource {
            override val info = SourceInfo("different", "Fixture", "", true)
            override val permissions = SourcePermissions(emptyList(), emptyList())
            override suspend fun search(query: String) = emptyList<CatalogBook>()
        }
        try { NativeSourceRegistry(listOf(NativeSourceIntegration("second-server", catalog = catalog))); fail("Catalog mismatch") }
        catch (_: IllegalArgumentException) { }
    }
    @Test fun reservedAndDuplicateSchemesCannotOverrideCorePlayback() {
        val factory = DataSource.Factory { error("Must not instantiate") }
        for (scheme in listOf("https", "http", "file", "content", "data", "asset", "android.resource", "audible-offline")) {
            try { NativeSourceRegistry(listOf(NativeSourceIntegration("second-server", playbackDataSources = mapOf(scheme to factory)))); fail(scheme) }
            catch (_: IllegalArgumentException) { }
        }
        try {
            NativeSourceRegistry(listOf(NativeSourceIntegration("first-server", playbackDataSources = mapOf("second" to factory)), NativeSourceIntegration("second-server", playbackDataSources = mapOf("second" to factory))))
            fail("Duplicate scheme")
        } catch (_: IllegalArgumentException) { }
    }
    @Test fun brokenLifecycleDoesNotPreventOtherAdapterStartButCancellationPropagates() {
        var started = false
        val scope = CoroutineScope(SupervisorJob())
        val registry = NativeSourceRegistry(listOf(NativeSourceIntegration("broken", lifecycle = NativeSourceLifecycle { error("fixture") }), NativeSourceIntegration("second-server", lifecycle = NativeSourceLifecycle { started = true })))
        assertEquals(setOf("broken"), registry.start(scope)); assertTrue(started)
        try { NativeSourceRegistry(listOf(NativeSourceIntegration("cancelled", lifecycle = NativeSourceLifecycle { throw CancellationException() }))).start(scope); fail("Cancellation") }
        catch (_: CancellationException) { }
        scope.cancel()
    }

    @Test fun offlineDownloadCapabilityRoutesDownloadAttachRemoveAndFailsClosed() = runBlocking {
        val statuses = mutableListOf<Pair<String, String?>>()
        val progresses = mutableListOf<Pair<Long, Long>>()
        var attached: Triple<String, DownloadedAudio, String>? = null
        val removed = mutableListOf<String>()
        val capability = object : NativeOfflineDownloadCapability {
            override suspend fun enqueue(book: Book, transfers: DownloadCoordinator): String = error("Unused")
            override suspend fun download(
                jobId: String,
                payload: String,
                title: String,
                onStatus: (String, String?) -> Unit,
                onProgress: (Long, Long) -> Unit,
            ): DownloadedAudio {
                onStatus(TransferStates.DOWNLOADING, "Fetching $payload")
                onProgress(50L, 100L)
                return DownloadedAudio("offline-pkg:$payload", title, offlinePackage = true, sizeBytes = 100L)
            }
            override suspend fun attachDownloaded(payload: String, asset: DownloadedAudio, jobId: String) {
                attached = Triple(payload, asset, jobId)
            }
            override suspend fun removeOffline(idOrUri: String) {
                removed += idOrUri
            }
            override fun ownsOfflinePackage(idOrUri: String): Boolean = idOrUri.startsWith("offline-pkg:")
        }
        val registry = NativeSourceRegistry(listOf(
            NativeSourceIntegration("offline-src", offlineDownloads = capability),
            NativeSourceIntegration("catalog-only"),
        ))

        val asset = registry.downloadOffline(
            "job-1",
            "offline-src:item-7",
            "Offline Book",
            { state, detail -> statuses += state to detail },
            { done, total -> progresses += done to total },
        )
        assertEquals("offline-pkg:item-7", asset.uri)
        assertEquals(listOf(TransferStates.DOWNLOADING to "Fetching item-7"), statuses)
        assertEquals(listOf(50L to 100L), progresses)

        assertTrue(registry.attachOffline("offline-src:item-7", asset, "job-1"))
        assertEquals(Triple("item-7", asset, "job-1"), attached)
        assertFalse(registry.attachOffline("unregistered:item-7", asset, "job-1"))

        assertTrue(registry.removeOffline("offline-pkg:item-7"))
        assertEquals(listOf("offline-pkg:item-7"), removed)
        assertFalse(registry.removeOffline("other-pkg:item-7"))

        for (invalid in listOf("offline-src", "offline-src:", "offline-src:" + "x".repeat(301), "offline-src:\n", "unregistered:1", "catalog-only:1")) {
            try {
                registry.downloadOffline("job-x", invalid, "Book", { _, _ -> }, { _, _ -> })
                fail("Expected rejection for $invalid")
            } catch (_: IllegalArgumentException) {
            } catch (_: IllegalStateException) {
            }
        }
        try {
            registry.attachOffline("catalog-only:1", asset, "job-x")
            fail("Expected failure for registered source without offlineDownloads")
        } catch (_: IllegalStateException) {
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    @Test fun drmPlaybackRegistryRoutesOwnershipResolutionDrmManagerAndDataSourceWrapping() {
        val rawFirst = MediaItem.Builder().setMediaId("first-raw").build()
        val resolvedFirst = MediaItem.Builder().setMediaId("first-resolved").build()
        val unhandled = MediaItem.Builder().setMediaId("plain").build()
        val baseFactory = DataSource.Factory { error("base") }
        val wrappedFirst = DataSource.Factory { error("first") }
        val wrappedSecond = DataSource.Factory { error("second") }
        var firstUpstream: DataSource.Factory? = null
        var secondUpstream: DataSource.Factory? = null

        val firstDrm = object : NativeDrmPlayback {
            override fun ownsProtectedUri(uri: String): Boolean = uri.startsWith("first-drm:")
            override fun playbackMediaItem(item: MediaItem): MediaItem? = if (item.mediaId == "first-raw") resolvedFirst else null
            override fun drmSessionManager(item: MediaItem): DrmSessionManager? =
                if (item.mediaId == "first-resolved") DrmSessionManager.DRM_UNSUPPORTED else null
            override fun wrapPlaybackDataSourceFactory(upstream: DataSource.Factory): DataSource.Factory {
                firstUpstream = upstream
                return wrappedFirst
            }
        }
        val secondDrm = object : NativeDrmPlayback {
            override fun ownsProtectedUri(uri: String): Boolean = uri.startsWith("second-drm:")
            override fun playbackMediaItem(item: MediaItem): MediaItem? = null
            override fun drmSessionManager(item: MediaItem): DrmSessionManager? = null
            override fun wrapPlaybackDataSourceFactory(upstream: DataSource.Factory): DataSource.Factory {
                secondUpstream = upstream
                return wrappedSecond
            }
        }
        val registry = NativeSourceRegistry(listOf(
            NativeSourceIntegration("first-src", drmPlayback = firstDrm),
            NativeSourceIntegration("second-src", drmPlayback = secondDrm),
        ))

        assertTrue(registry.ownsProtectedUri("first-drm:42"))
        assertTrue(registry.ownsProtectedUri("second-drm:99"))
        assertFalse(registry.ownsProtectedUri("https://example.com/audio.mp3"))

        assertSame(resolvedFirst, registry.resolvePlaybackMediaItem(rawFirst))
        assertSame(unhandled, registry.resolvePlaybackMediaItem(unhandled))

        assertSame(DrmSessionManager.DRM_UNSUPPORTED, registry.drmSessionManager(resolvedFirst))
        assertNull(registry.drmSessionManager(unhandled))

        assertSame(wrappedSecond, registry.wrapPlaybackDataSourceFactory(baseFactory))
        assertSame(baseFactory, firstUpstream)
        assertSame(wrappedFirst, secondUpstream)
    }
}
