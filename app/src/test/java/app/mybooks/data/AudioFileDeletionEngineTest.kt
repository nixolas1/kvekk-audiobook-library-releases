package app.mybooks.data

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.*
import org.junit.Test

class AudioFileDeletionEngineTest {
    private class Store(var values: List<Book>) : AudioDeletionStore {
        private val mutex = Mutex()
        var reads = 0
        var writes = 0
        override suspend fun books(): List<Book> { reads++; return values }
        override suspend fun updateTracks(id: String, tracks: List<AudioTrack>) { writes++; values = values.map { if (it.id == id) it.copy(tracks = tracks) else it } }
        override suspend fun <T> transaction(block: suspend () -> T): T = mutex.withLock { block() }
    }
    private class Files : AudioDeletionAccess {
        val states = mutableMapOf<String, AudioFileInspection>()
        val deleted = mutableListOf<String>()
        val fail = mutableSetOf<String>()
        var onDelete: suspend (String) -> Unit = {}
        var identityCalls = 0
        override fun identity(uri: String): String { identityCalls++; return uri.removePrefix("alias:") }
        override suspend fun inspect(file: AudioFileDeletionItem) = states[identity(file.uri)] ?: AudioFileInspection(AudioFileDeleteAccess.Missing)
        override suspend fun delete(file: AudioFileDeletionItem): AudioPlatformDeletion {
            val id = identity(file.uri); onDelete(id)
            if (id in fail) return AudioPlatformDeletion(false)
            deleted += id; states.remove(id)
            return AudioPlatformDeletion(true)
        }
        override suspend fun grant(original: String, granted: String) = false
        fun ready(uri: String) { states[uri] = AudioFileInspection(AudioFileDeleteAccess.Ready, "version1") }
    }
    private fun book(id: String, vararg tracks: AudioTrack) = Book(id = id, title = id, tracks = tracks.toList(), trackIndex = 1, positionMs = 123, lastPlayedAt = 456, durationMs = 900, sizeBytes = 800, finished = true)
    private fun track(uri: String, managed: Boolean = false) = AudioTrack(uri, "$uri.m4b", managed = managed)

    @Test fun distinctSelectedOriginalAndDownloadDeleteOnceWithoutChangingMetadataOrProgress() = runBlocking {
        val first = book("a", track("same"), track("download", true))
        val second = book("b", track("alias:same"))
        val store = Store(listOf(first, second)); val files = Files().apply { ready("same"); ready("download") }
        val engine = AudioFileDeletionEngine(store, files)
        val plan = engine.preview(setOf("a", "b"))
        assertEquals(2, plan.files.size)
        val result = engine.delete(plan)
        assertEquals(listOf("same", "download"), files.deleted)
        assertTrue(result.items.all { it.status == AudioFileDeleteStatus.Deleted })
        assertTrue(store.values.flatMap { it.tracks }.all { it.uri.startsWith("missing:") })
        assertEquals(first.copy(tracks = store.values.first().tracks), store.values.first())
        assertEquals(second.copy(tracks = store.values.last().tracks), store.values.last())
    }
    @Test fun unselectedReferencesAndReadOnlyAccessNeverAuthorizeDeletion() = runBlocking {
        val a = book("a", track("shared"), track("readonly"))
        val other = book("other", track("alias:shared"))
        val store = Store(listOf(a, other)); val files = Files().apply { ready("shared"); states["readonly"] = AudioFileInspection(AudioFileDeleteAccess.NeedsWriteAccess) }
        val engine = AudioFileDeletionEngine(store, files)
        val plan = engine.preview(setOf("a"))
        assertEquals(setOf(AudioFileDeleteAccess.Shared, AudioFileDeleteAccess.NeedsWriteAccess), plan.files.map { it.access }.toSet())
        engine.delete(plan)
        assertTrue(files.deleted.isEmpty())
        assertEquals(listOf(a, other), store.values)
        assertFalse(engine.grantRecoveryUri("readonly", "unrelated"))
    }
    @Test fun partialFailureAndRetryReconcileOnlyVerifiedFilesInTheirOriginalSlots() = runBlocking {
        val original = book("a", track("first"), track("second"))
        val store = Store(listOf(original)); val files = Files().apply { ready("first"); ready("second"); fail += "second" }
        val engine = AudioFileDeletionEngine(store, files)
        val result = engine.delete(engine.preview(setOf("a")))
        assertEquals(listOf(AudioFileDeleteStatus.Deleted, AudioFileDeleteStatus.Failed), result.items.map { it.status })
        assertTrue(store.values.single().tracks[0].uri.startsWith("missing:"))
        assertEquals("second", store.values.single().tracks[1].uri)
        files.fail.clear()
        assertEquals(listOf("second"), engine.preview(setOf("a")).files.map { it.uri })
        engine.delete(engine.preview(setOf("a")))
        assertEquals(original.positionMs, store.values.single().positionMs)
        assertEquals(original.trackIndex, store.values.single().trackIndex)
        assertEquals(listOf("first", "second"), files.deleted)
    }
    @Test fun changedFilesNewSharedReferencesAndFabricatedPlansAreRejected() = runBlocking {
        val original = book("a", track("file")); val store = Store(listOf(original)); val files = Files().apply { ready("file") }
        val engine = AudioFileDeletionEngine(store, files)
        val plan = engine.preview(setOf("a"))
        files.states["file"] = AudioFileInspection(AudioFileDeleteAccess.Ready, "version2")
        assertEquals(AudioFileDeleteStatus.Changed, engine.delete(plan).items.single().status)
        files.ready("file")
        store.values += book("outside", track("alias:file"))
        assertEquals(AudioFileDeleteStatus.Shared, engine.delete(plan).items.single().status)
        store.values = listOf(original)
        files.ready("unrelated")
        val forged = plan.copy(files = listOf(plan.files.single().copy(uri = "unrelated")))
        assertEquals(AudioFileDeleteStatus.Changed, engine.delete(forged).items.single().status)
        assertTrue(files.deleted.isEmpty())
    }
    @Test fun cancellationAfterProviderSideEffectStillReconcilesThatFileAndKeepsTheRest() = runBlocking {
        val store = Store(listOf(book("a", track("first"), track("second"))))
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val files = Files().apply { ready("first"); ready("second"); onDelete = { if (it == "first") { entered.complete(Unit); release.await() } } }
        val engine = AudioFileDeletionEngine(store, files); val plan = engine.preview(setOf("a"))
        val job = launch { engine.delete(plan) }
        entered.await(); job.cancel(); release.complete(Unit); job.join()
        assertEquals(listOf("first"), files.deleted)
        assertTrue(store.values.single().tracks.first().uri.startsWith("missing:"))
        assertEquals("second", store.values.single().tracks.last().uri)
    }
    @Test fun authoritativeDocumentDeleteReconcilesRevokedGrantButAccessLossAloneNeverUnlinks() = runBlocking {
        val original = book("a", track("document"))
        val store = Store(listOf(original))
        var revoked = false
        var confirmDelete = true
        var identityRemainsKnown = false
        var deleteCalls = 0
        val access = object : AudioDeletionAccess {
            override fun identity(uri: String) = if (revoked && !identityRemainsKnown) "grant-lost:$uri" else "verified:$uri"
            override suspend fun inspect(file: AudioFileDeletionItem) = if (revoked) AudioFileInspection(AudioFileDeleteAccess.NeedsWriteAccess) else AudioFileInspection(AudioFileDeleteAccess.Ready, "same")
            override suspend fun delete(file: AudioFileDeletionItem): AudioPlatformDeletion { deleteCalls++; revoked = true; return AudioPlatformDeletion(confirmDelete, authoritativeReceipt = confirmDelete) }
            override suspend fun grant(original: String, granted: String) = false
        }
        val engine = AudioFileDeletionEngine(store, access)
        val plan = engine.preview(setOf("a"))
        val result = engine.delete(plan)
        assertEquals(AudioFileDeleteStatus.Deleted, result.items.single().status)
        assertTrue(store.values.single().tracks.single().uri.startsWith("missing:"))
        store.values = listOf(original); revoked = false; confirmDelete = false
        val failedPlan = engine.preview(setOf("a"))
        assertEquals(AudioFileDeleteStatus.Failed, engine.delete(failedPlan).items.single().status)
        assertEquals(original, store.values.single())
        revoked = true
        // Loss of canonical identity invalidates the reviewed plan before permission inspection.
        assertEquals(AudioFileDeleteStatus.Changed, engine.delete(failedPlan).items.single().status)
        assertEquals(original, store.values.single())
        // A stable known identity with a lost write grant reaches the access gate instead.
        identityRemainsKnown = true
        assertEquals(AudioFileDeleteStatus.NeedsAccess, engine.delete(failedPlan).items.single().status)
        assertEquals(original, store.values.single())
        assertEquals(2, deleteCalls)
    }

    @Test fun authoritativeDeleteSurvivesProviderExceptionButUnconfirmedDeletionDoesNot() = runBlocking {
        for (receipt in listOf(true, false)) {
            val original = book("a", track("document"))
            val store = Store(listOf(original))
            var deleted = false
            val access = object : AudioDeletionAccess {
                override fun identity(uri: String) = uri
                override suspend fun inspect(file: AudioFileDeletionItem): AudioFileInspection {
                    if (deleted) throw java.io.FileNotFoundException("Document no longer exists")
                    return AudioFileInspection(AudioFileDeleteAccess.Ready, "same")
                }
                override suspend fun delete(file: AudioFileDeletionItem): AudioPlatformDeletion {
                    deleted = true
                    return AudioPlatformDeletion(true, authoritativeReceipt = receipt)
                }
                override suspend fun grant(original: String, granted: String) = false
            }
            val engine = AudioFileDeletionEngine(store, access)
            val result = engine.delete(engine.preview(setOf("a"))).items.single()
            assertEquals(if (receipt) AudioFileDeleteStatus.Deleted else AudioFileDeleteStatus.Failed, result.status)
            if (receipt) {
                assertTrue(store.values.single().tracks.single().uri.startsWith("missing:"))
                assertEquals(original.copy(tracks = store.values.single().tracks), store.values.single())
            } else assertEquals(original, store.values.single())
        }
    }

    @Test fun authoritativeReceiptDoesNotOverrideProviderReportingAnExistingFile() = runBlocking {
        val original = book("a", track("document"))
        val store = Store(listOf(original))
        val access = object : AudioDeletionAccess {
            override fun identity(uri: String) = uri
            override suspend fun inspect(file: AudioFileDeletionItem) = AudioFileInspection(AudioFileDeleteAccess.Ready, "same")
            override suspend fun delete(file: AudioFileDeletionItem) = AudioPlatformDeletion(true, authoritativeReceipt = true)
            override suspend fun grant(original: String, granted: String) = false
        }
        val engine = AudioFileDeletionEngine(store, access)
        assertEquals(AudioFileDeleteStatus.Failed, engine.delete(engine.preview(setOf("a"))).items.single().status)
        assertEquals(original, store.values.single())
    }

    @Test fun identifiedLiveReadOnlyRowIsNotUnlinkedEvenWithAnAuthoritativeReceipt() = runBlocking {
        val original = book("a", track("document"))
        val store = Store(listOf(original))
        var deleted = false
        val access = object : AudioDeletionAccess {
            override fun identity(uri: String) = uri
            override suspend fun inspect(file: AudioFileDeletionItem) = if (deleted)
                AudioFileInspection(AudioFileDeleteAccess.NeedsWriteAccess, "same", "document.mp3")
                else AudioFileInspection(AudioFileDeleteAccess.Ready, "same", "document.mp3")
            override suspend fun delete(file: AudioFileDeletionItem): AudioPlatformDeletion {
                deleted = true
                return AudioPlatformDeletion(true, authoritativeReceipt = true)
            }
            override suspend fun grant(original: String, granted: String) = false
        }
        val engine = AudioFileDeletionEngine(store, access)
        assertEquals(AudioFileDeleteStatus.Failed, engine.delete(engine.preview(setOf("a"))).items.single().status)
        assertEquals(original, store.values.single())
    }

    @Test fun chapterBatchReadsAndRewritesTheLibraryOncePerBoundedChunk() = runBlocking {
        val tracks = (1..40).map { track("chapter$it") }
        val original = book("a", *tracks.toTypedArray())
        val store = Store(listOf(original))
        val files = Files().apply { tracks.forEach { ready(it.uri) }; fail += "chapter17" }
        val engine = AudioFileDeletionEngine(store, files)
        val plan = engine.preview(setOf("a"))
        store.reads = 0
        val result = engine.delete(plan)
        assertEquals(3, store.reads)
        assertEquals(3, store.writes)
        assertEquals(39, result.items.count { it.status == AudioFileDeleteStatus.Deleted })
        assertEquals(AudioFileDeleteStatus.Failed, result.items[16].status)
        assertEquals("chapter17", store.values.single().tracks[16].uri)
        assertEquals(original.copy(tracks = store.values.single().tracks), store.values.single())
    }

    @Test fun batchIndexesUnselectedAliasesInsteadOfResolvingThemForEveryChapter() = runBlocking {
        val chapters = (1..40).map { track("chapter$it") }
        val unrelated = (1..100).map { track("other$it") }
        val store = Store(listOf(book("a", *chapters.toTypedArray()), book("b", *unrelated.toTypedArray())))
        val files = Files().apply { chapters.forEach { ready(it.uri) } }
        val engine = AudioFileDeletionEngine(store, files)
        val plan = engine.preview(setOf("a"))
        files.identityCalls = 0
        assertTrue(engine.delete(plan).items.all { it.status == AudioFileDeleteStatus.Deleted })
        assertTrue("Provider identity lookups: ${files.identityCalls}", files.identityCalls < 700)
        assertEquals(unrelated, store.values.last().tracks)
    }

    @Test fun laterIdentityLookupFailureCommitsEarlierSuccessfulDeletion() = runBlocking {
        val store = Store(listOf(book("a", track("first"), track("second"))))
        var firstDeleted = false
        val access = object : AudioDeletionAccess {
            override fun identity(uri: String): String {
                if (firstDeleted && uri == "second") throw IllegalStateException("Provider unavailable")
                return uri
            }
            override suspend fun inspect(file: AudioFileDeletionItem) = if (firstDeleted && file.uri == "first")
                AudioFileInspection(AudioFileDeleteAccess.Missing) else AudioFileInspection(AudioFileDeleteAccess.Ready, "same")
            override suspend fun delete(file: AudioFileDeletionItem): AudioPlatformDeletion {
                firstDeleted = true
                return AudioPlatformDeletion(true)
            }
            override suspend fun grant(original: String, granted: String) = false
        }
        val engine = AudioFileDeletionEngine(store, access)
        val result = engine.delete(engine.preview(setOf("a")))
        assertEquals(listOf(AudioFileDeleteStatus.Deleted, AudioFileDeleteStatus.Failed), result.items.map { it.status })
        assertTrue(store.values.single().tracks.first().uri.startsWith("missing:"))
        assertEquals("second", store.values.single().tracks.last().uri)
        assertEquals(1, store.writes)
    }

    @Test fun mediaStoreCollectionsQueriesAndNonAudioPathsCanNeverBecomeDeleteTargets() {
        assertEquals(42L, mediaAudioItemId("content://media/external/audio/media/42"))
        listOf("content://media/external/audio/media", "content://media/external/audio/media/", "content://media/external/audio/media/42/", "content://media/external/audio/media/42?x=y", "content://media/external/audio/media/42#x", "content://media/external/images/media/42", "content://media/external/audio/thumbnails/42", "content://media/external/file/42").forEach { assertNull(it, mediaAudioItemId(it)) }
    }
}
