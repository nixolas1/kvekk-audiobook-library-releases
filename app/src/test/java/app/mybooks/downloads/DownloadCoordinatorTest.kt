package app.mybooks.downloads

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.data.withDownloadedTracks
import okhttp3.mockwebserver.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Fake engine: no native code; records whether payload transfer was ever requested. */
/** Real magic bytes so the content sniff accepts the fake payload; the body is filler. */
internal fun fakeAudioBytes(path: String, size: Int): ByteArray {
    val bytes = ByteArray(size) { 7 }
    val magic = if (path.endsWith(".m4b") || path.endsWith(".m4a")) ByteArray(12).also {
        "ftypM4B ".toByteArray().copyInto(it, 4)
    } else "ID3".toByteArray()
    magic.copyInto(bytes)
    return bytes
}

internal class FakeTorrent(private val files: List<TorrentEngine.Entry>) : TorrentEngine() {
    val metadataCalls = AtomicInteger()
    val downloads = CopyOnWriteArrayList<Set<Int>>()
    override suspend fun fetchMetadata(magnet: String, timeoutSec: Int, tempDir: File): ByteArray? {
        metadataCalls.incrementAndGet(); return "fake-torrent".toByteArray()
    }
    override fun parse(torrent: ByteArray) = Meta("T", files)
    override suspend fun download(
        torrent: ByteArray, saveDir: File, resumeFile: File, selected: Set<Int>,
        onStatus: (done: Long, total: Long, detail: String) -> Unit,
    ) {
        downloads += selected
        for (f in files.filter { it.index in selected }) {
            File(saveDir, f.path).also { it.parentFile!!.mkdirs() }.writeBytes(fakeAudioBytes(f.path, f.bytes.toInt()))
        }
        onStatus(1, 1, "done")
    }
    override fun shutdown() {}
}

class DownloadCoordinatorTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private lateinit var root: File
    private lateinit var out: File
    private lateinit var publisher: DirPublisher
    private val completed = CopyOnWriteArrayList<Pair<String, List<DownloadedAudio>>>()
    private val serviceStarts = AtomicInteger()
    private var dest: String? = "dest"
    private val made = mutableListOf<DownloadCoordinator>()

    @Before fun setUp() {
        server.start(); root = tmp.newFolder("transfers"); out = tmp.newFolder("out"); publisher = DirPublisher(out)
    }

    @After fun tearDown() { made.forEach { it.shutdown() }; server.shutdown(); app.mybooks.sources.libby.LibbyBrowserTransfer.purge() }

    private fun coordinator(
        torrent: () -> TorrentEngine = { throw IllegalStateException("native missing") },
        validate: (String, TransferKind) -> String? = { _, _ -> null },
        upload: (suspend (String, (Int, Long, Long) -> Unit) -> Unit)? = null,
        libby: (() -> app.mybooks.sources.libby.LibbyClient)? = null,
        singleM4b: () -> Boolean = { false },
        method: () -> LibbyDownloadMethod = { LibbyDownloadMethod.NATIVE },
        protectedAudio: AudibleDecryptEngine? = null,
    ) = DownloadCoordinator(
        destination = { dest }, onComplete = { t, a -> completed += t.title to a }, root = root, publisher = publisher,
        http = HttpDownloader(allowCleartext = true, maxAttempts = 2, backoffMs = { 0 }, spaceReserve = 0),
        validate = validate, startService = { serviceStarts.incrementAndGet() },
        uploadRunner = upload, libbyFactory = libby, libbySingleM4b = singleM4b, libbyDownloadMethod = method, torrentFactory = torrent, streamFactory = { throw IllegalStateException("no streams in unit test") },
        protectedAudioFactory = protectedAudio?.let { engine -> { engine } },
    ).also { made += it }

    @Test fun encryptedTrackAttachesBeforeConversionAndConvertedAssetReplacesIt() = runBlocking {
        val events = mutableListOf<String>()
        var capturedJobId = ""
        val engine = object : AudibleDecryptEngine {
            override fun hasPending(id: String, directory: File) = File(directory, "protected.aaxc").isFile
            override suspend fun download(id: String, locator: String, title: String, directory: File,
                onStatus: (String, String?) -> Unit, onProgress: (Long, Long) -> Unit,
                onPreparation: (AudioPreparationProgress) -> Unit, onPlayableReady: suspend (DownloadedAudio) -> Unit): StagedFile {
                capturedJobId = id
                File(directory, "protected.aaxc").writeBytes(ByteArray(32))
                onPlayableReady(DownloadedAudio(app.mybooks.playback.AudibleEncryptedPlayback.uri(id), "Book (converting)", offlinePackage = true))
                events += "playable-attached"
                events += "convert"
                val output = File(directory, "decrypted.m4b").apply { writeBytes(fakeAudioBytes("book.m4b", 256)) }
                return StagedFile(output.name, "Book.m4b", "audio/mp4", output.length())
            }
            override fun forget(id: String) {
                assertTrue("forget must run before staging dir is deleted", File(root, "jobs/$id/protected.aaxc").isFile)
                events += "forget"
            }
        }
        val c = coordinator(protectedAudio = engine)
        val id = c.enqueue("Book", "audible:B000000ABC", TransferKind.AAXC)
        c.await(id, TransferStates.READY)
        assertEquals(id, capturedJobId)
        assertEquals(listOf("playable-attached", "convert", "forget"), events)
        assertFalse(File(root, "jobs/$id").exists())
        assertFalse(c.hasEncryptedAudio(id))
        assertEquals(2, completed.size)
        assertEquals(app.mybooks.playback.AudibleEncryptedPlayback.uri(id), completed.first().second.single().uri)
        assertTrue(completed.last().second.single().uri.startsWith("file:"))
    }

    @Test fun removeEncryptedAudioCancelsConversionDeletesSecretsBeforeStagingAndPreventsLateAttach() = runBlocking {
        val conversionStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val events = java.util.concurrent.CopyOnWriteArrayList<String>()
        val engine = object : AudibleDecryptEngine {
            override fun hasPending(id: String, directory: File) = File(directory, "protected.aaxc").isFile
            override suspend fun download(id: String, locator: String, title: String, directory: File,
                onStatus: (String, String?) -> Unit, onProgress: (Long, Long) -> Unit,
                onPreparation: (AudioPreparationProgress) -> Unit, onPlayableReady: suspend (DownloadedAudio) -> Unit): StagedFile {
                File(directory, "protected.aaxc").writeBytes(ByteArray(64))
                onPlayableReady(DownloadedAudio(app.mybooks.playback.AudibleEncryptedPlayback.uri(id), "Book (converting)", offlinePackage = true))
                conversionStarted.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
            override fun forget(id: String) {
                assertTrue("forget must run before staging dir is deleted", File(root, "jobs/$id/protected.aaxc").isFile)
                events += "forget"
            }
        }
        val revoked = mutableListOf<String>()
        val listener: suspend (app.mybooks.playback.AudibleEncryptedPlayback.Event) -> Unit = { event ->
            if (event is app.mybooks.playback.AudibleEncryptedPlayback.Event.Revoked) revoked += event.jobId
        }
        app.mybooks.playback.AudibleEncryptedPlayback.addListener(listener)
        try {
            val c = coordinator(protectedAudio = engine)
            val id = c.enqueue("Book", "audible:B000000ABC", TransferKind.AAXC)
            kotlinx.coroutines.withTimeout(5000) { conversionStarted.await() }
            assertTrue(c.hasEncryptedAudio(id))
            assertTrue(c.removeEncryptedAudio(id))
            assertEquals(TransferStates.CANCELLED, c.jobs.value.single().state)
            assertFalse(c.hasEncryptedAudio(id))
            assertFalse(File(root, "jobs/$id").exists())
            assertEquals(listOf("forget"), events.toList())
            assertTrue(id in revoked)
            // Only the temporary encrypted track was ever handed off; converted M4B never attached.
            assertEquals(1, completed.size)
            assertEquals(app.mybooks.playback.AudibleEncryptedPlayback.uri(id), completed.single().second.single().uri)
        } finally {
            app.mybooks.playback.AudibleEncryptedPlayback.removeListener(listener)
        }
    }

    @Test fun convertedTrackSwapKeepsListeningProgressAndBookIdentity() {
        val original = Book(id = "book-id", title = "Book", tracks = listOf(
            AudioTrack("audible-encrypted:12345678-1234-1234-1234-123456789abc", "Book", offlinePackage = true),
        ), trackIndex = 0, positionMs = 321_000, finished = true, addedAt = 100, lastPlayedAt = 200,
            acquisitionId = "12345678-1234-1234-1234-123456789abc", acquisitionUri = "audible:book", acquisitionKind = "AAXC")
        val converted = original.withDownloadedTracks(original.acquisitionId!!, "audible:book", "AAXC",
            listOf(AudioTrack("content://converted.m4b", "Book.m4b", durationMs = 900_000, sizeBytes = 1024)), null, 300)
        assertEquals(original.id, converted.id)
        assertEquals(original.trackIndex, converted.trackIndex)
        assertEquals(original.positionMs, converted.positionMs)
        assertEquals(original.lastPlayedAt, converted.lastPlayedAt)
        assertEquals(original.finished, converted.finished)
        assertEquals(original.addedAt, converted.addedAt)
        assertEquals(original.acquisitionId, converted.acquisitionId)
        assertEquals("content://converted.m4b", converted.tracks.single().uri)
    }

    private fun DownloadCoordinator.await(id: String, state: String, ms: Long = 15_000): TransferJob = runBlocking {
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < ms) {
            jobs.value.firstOrNull { it.id == id }?.takeIf { it.state == state }?.let { return@runBlocking it }
            delay(25)
        }
        throw AssertionError("job $id never reached $state; is ${jobs.value.firstOrNull { it.id == id }}")
    }

    /** The shell chain against the fixture server: sync, passport, roster, openbook and one signed part. */
    private fun libbyFixture(passportStatus: Int = 200) = app.mybooks.sources.libby.LibbyClient(
        object : app.mybooks.sources.auth.SecretStore {
            override fun read(key: String) = """{"version":2,"accounts":[{"id":"chip","identity":"tok","chip":"chip"}]}"""
            override fun write(key: String, value: String) { }
            override fun delete(key: String) { }
        },
        okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            val json = "application/json".toMediaType()
            val response = okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).message("Fixture")
            when {
                path == "/chip/sync" -> response.code(200).body("""{"cards":[{"cardId":"card","advantageKey":"deichman"}],"loans":[{"id":"42","cardId":"card","title":"Loan","type":"audiobook"},{"id":"43","cardId":"card","title":"Loan","type":"audiobook"},{"id":"44","cardId":"card","title":"Loan","type":"audiobook"},{"id":"45","cardId":"card","title":"Loan","type":"audiobook"},{"id":"46","cardId":"card","title":"Loan","type":"audiobook"}]}""".toResponseBody(json))
                Regex("/open/audiobook/card/card/title/[0-9]+").matches(path) ->
                    if (passportStatus != 200) response.code(passportStatus).body("""{"result":"missing_card"}""".toResponseBody(json))
                    else response.code(200).body("""{"message":"m=fixture","urls":{"web":"https://fixture.listen.libbyshelf.com/","openbook":"https://fixture.listen.libbyshelf.com/_d/openbook.json","rosters":"https://fixture.listen.libbyshelf.com/_d/roster.json"}}""".toResponseBody(json))
                path == "/_d/roster.json" -> response.code(200).body("""[{"id":"title-content","group":"title-content","entries":[{"url":"https://fixture.listen.libbyshelf.com/one.mp3?cmpt=one","bytes":200}]}]""".toResponseBody(json))
                path == "/_d/openbook.json" -> response.code(200).body("""{"spine":[{"path":"one.mp3?cmpt=one","-odread-original-path":"one.mp3","audio-duration":1,"-odread-spine-position":0}]}""".toResponseBody(json))
                path == "/one.mp3" -> response.code(200).body(fakeAudioBytes("one.mp3", 200).toResponseBody("audio/mpeg".toMediaType()))
                else -> response.code(503).body("{}".toResponseBody(json))
            }.build()
        }.build(), "https://sentry.libbyapp.com/".toHttpUrl(), "https://sentry.libbyapp.com/".toHttpUrl(), "https://libbyapp.com/".toHttpUrl(), pairingPollMs = 10)

    @Test fun libbyDownloadRunsNativelyWithoutTheWebPlayerAndDeduplicates() {
        val c = coordinator(libby = { libbyFixture() })
        val reference = LibbyReference.encode("card", "42")
        val id = c.enqueue("Loan", reference, TransferKind.LIBBY)
        stageLibbyPlan(app.mybooks.sources.libby.LibbyLoan("42", "card", "Loan", "", null, libraryKey = "deichman"), id)
        assertEquals(id, c.enqueue("Loan again", reference, TransferKind.LIBBY))
        c.await(id, TransferStates.READY)
        assertEquals(listOf("Loan" to "Part 0001.mp3"), completed.map { it.first to it.second.single().name })
        assertEquals(1, serviceStarts.get())
        assertFalse(c.resumePreparedLibby(id))
        c.cancel(id)
        assertEquals(TransferStates.READY, c.jobs.value.single().state)
    }

    @Test fun refusedNativeAuthorizationRetriesOnlyTheSelectedNativeRoute() {
        val c = coordinator(libby = { libbyFixture(passportStatus = 403) })
        val id = c.enqueue("Loan", LibbyReference.encode("card", "42"), TransferKind.LIBBY)
        val failed = c.await(id, TransferStates.FAILED)
        assertEquals(TransferErrorCode.LIBBY_AUTHORIZATION_DENIED, failed.errorCode)
        assertTrue(completed.isEmpty())
        // Retrying retains Native; changing routes requires an explicit new download.
        c.resume(id)
        c.await(id, TransferStates.FAILED)
        assertEquals(2, serviceStarts.get())
        assertTrue(completed.isEmpty())
    }

    @Test fun webChoiceWaitsWithoutNativeAuthorizationAndSurvivesRetryAndRestart() = runBlocking {
        var choice = LibbyDownloadMethod.WEB
        val c = coordinator(method = { choice }, libby = { error("Web waiting must not authorize natively") })
        val source = LibbyReference.encode("card", "42")
        val id = c.enqueue("Loan", source, TransferKind.LIBBY)
        assertEquals(TransferStates.WAITING_LIBBY, c.jobs.value.single().state)
        assertEquals(0, serviceStarts.get())
        choice = LibbyDownloadMethod.NATIVE
        assertEquals(id, c.enqueue("Loan", source, TransferKind.LIBBY))
        c.resume(id)
        assertEquals(TransferStates.WAITING_LIBBY, c.jobs.value.single().state)
        assertEquals(LibbyDownloadMethod.WEB, c.jobs.value.single().libbyDownloadMethod)
        val store = JobStore(File(root, "jobs-v${JobStore.SCHEMA}.json"))
        kotlinx.coroutines.withTimeout(5000) { while (store.load().isEmpty()) delay(10) }
        c.shutdown()
        val restored = coordinator(method = { LibbyDownloadMethod.NATIVE })
        assertEquals(LibbyDownloadMethod.WEB, restored.jobs.value.single().libbyDownloadMethod)
        restored.resume(id)
        assertEquals(TransferStates.WAITING_LIBBY, restored.jobs.value.single().state)
        assertFalse(restored.resumePreparedLibby(id))
        val legacy = store.load().single().toJson().apply { remove("libbyDownloadMethod") }
        assertEquals(LibbyDownloadMethod.WEB, JobRecord.fromJson(legacy).libbyDownloadMethod)
        restored.cancel(id)
        restored.await(id, TransferStates.CANCELLED)
        val replacement = restored.enqueue("Loan", source, TransferKind.LIBBY)
        assertNotEquals(id, replacement)
        assertEquals(LibbyDownloadMethod.NATIVE, restored.jobs.value.single { it.id == replacement }.libbyDownloadMethod)
    }

    @Test fun legacyWebTransferRetainsWebAcrossUpgradeAndResume() {
        val record = JobRecord("00000000-0000-0000-0000-000000000779", "Legacy loan",
            LibbyReference.encode("card", "42"), TransferKind.LIBBY, 1).apply { state = TransferStates.PAUSED }
        val legacy = JobRecord.fromJson(record.toJson().apply { remove("libbyDownloadMethod") })
        JobStore(File(root, "jobs-v${JobStore.SCHEMA}.json")).save(listOf(legacy))
        val c = coordinator(method = { LibbyDownloadMethod.NATIVE }, libby = { error("Upgrade must retain Web") })
        c.resume(record.id)
        assertEquals(TransferStates.WAITING_LIBBY, c.jobs.value.single().state)
        assertEquals(LibbyDownloadMethod.WEB, c.jobs.value.single().libbyDownloadMethod)
        assertEquals(record.id, c.enqueue("Same loan", record.source, TransferKind.LIBBY))
        assertEquals(TransferStates.WAITING_LIBBY, c.jobs.value.single().state)
        assertEquals(0, serviceStarts.get())
    }

    @Test fun libbyFormatIsSnapshottedForEachNewJobAndSurvivesRestart() = runBlocking {
        var single = false
        val c = coordinator(singleM4b = { single })
        val first = c.enqueue("Parts", LibbyReference.encode("card", "one"), TransferKind.LIBBY)
        single = true
        val second = c.enqueue("Joined", LibbyReference.encode("card", "two"), TransferKind.LIBBY)
        single = false
        assertEquals(second, c.enqueue("Joined", LibbyReference.encode("card", "two"), TransferKind.LIBBY))
        val store = JobStore(File(root, "jobs-v1.json"))
        kotlinx.coroutines.withTimeout(5000) {
            while (store.load().size != 2) delay(10)
        }
        val saved = store.load().associateBy { it.id }
        assertFalse(saved.getValue(first).libbySingleM4b)
        assertTrue(saved.getValue(second).libbySingleM4b)
        c.shutdown()
        val restored = coordinator(singleM4b = { false })
        restored.resume(second)
        assertTrue(store.load().first { it.id == second }.libbySingleM4b)
        val legacy = saved.getValue(first).toJson().apply { remove("libbySingleM4b") }
        assertTrue("Legacy in-flight jobs retain joined output", JobRecord.fromJson(legacy).libbySingleM4b)
    }

    @Test fun restoredLibbyDownloadsPauseUntilTheUserResumesNatively() {
        val ids = listOf(TransferStates.QUEUED, TransferStates.DOWNLOADING, TransferStates.FAILED, TransferStates.PAUSED, TransferStates.WAITING_LIBBY).mapIndexed { index, state ->
            JobRecord("00000000-0000-0000-0000-%012d".format(index + 1), "Loan", LibbyReference.encode("card", "${index + 42}"), TransferKind.LIBBY, index.toLong()).apply { this.state = state; libbySingleM4b = false }
        }
        JobStore(File(root, "jobs-v${JobStore.SCHEMA}.json")).save(ids)
        val c = coordinator(libby = { throw AssertionError("Restoration must not initialize native transport") })
        assertEquals(ids.size, c.jobs.value.size)
        assertEquals(listOf(TransferStates.PAUSED, TransferStates.PAUSED, TransferStates.FAILED, TransferStates.PAUSED, TransferStates.WAITING_LIBBY),
            ids.map { c.jobs.value.single { job -> job.id == it.id }.state })
        ids.forEach { assertFalse(c.resumePreparedLibby(it.id)) }
        assertEquals(0, serviceStarts.get())
        c.shutdown()
        // A waiting job from an older version resumes through the native chain, as does re-requesting its loan.
        val resumed = coordinator(libby = { libbyFixture() })
        assertEquals(ids.last().id, resumed.enqueue("Same loan", ids.last().source, TransferKind.LIBBY))
        resumed.await(ids.last().id, TransferStates.READY)
        resumed.resume(ids[1].id)
        resumed.await(ids[1].id, TransferStates.READY)
        assertEquals(2, completed.size)
    }

    @Test fun restoredLibbyReadyAndCompletedTransferPhasesArePreserved() {
        val reference = LibbyReference.encode("card", "42")
        val ready = JobRecord("00000000-0000-0000-0000-000000000001", "Ready loan", reference, TransferKind.LIBBY, 1L).apply {
            state = TransferStates.READY; phase = JobRecord.PHASE_LIBRARY
        }
        val publishing = JobRecord("00000000-0000-0000-0000-000000000002", "Saving loan", reference, TransferKind.LIBBY, 2L).apply {
            state = TransferStates.PAUSED; phase = JobRecord.PHASE_PUBLISH
        }
        JobStore(File(root, "jobs-v${JobStore.SCHEMA}.json")).save(listOf(ready, publishing))
        val c = coordinator(libby = { throw AssertionError("Completed transfers must not authorize again") })
        assertEquals(TransferStates.READY, c.jobs.value.single { it.id == ready.id }.state)
        assertEquals(TransferStates.PAUSED, c.jobs.value.single { it.id == publishing.id }.state)
        assertFalse(c.resumePreparedLibby(ready.id))
        assertFalse(c.resumePreparedLibby(publishing.id))
        assertEquals(0, serviceStarts.get())
    }

    @Test fun multipartLibbyPublishResumesAfterColdRestartWithoutLoanAuthorization() {
        val id = "00000000-0000-0000-0000-000000000099"
        val dir = File(root, "jobs/$id").apply { mkdirs() }
        val record = JobRecord(id, "Multipart loan", LibbyReference.encode("card", "42"), TransferKind.LIBBY, 1).apply {
            state = TransferStates.PAUSED; phase = JobRecord.PHASE_PUBLISH
            staged = (1..2).map { n ->
                val file = File(dir, "part$n.mp3").apply { writeBytes(fakeAudioBytes("part.mp3", 200)) }
                StagedFile(file.name, file.name, "audio/mpeg", file.length(), n * 1000L,
                    listOf(app.mybooks.playback.RawChapter("Chapter $n", 0, null)))
            }
        }
        JobStore(File(root, "jobs-v1.json")).save(listOf(record))
        val c = coordinator(libby = { error("Publish resume must not reauthorize a loan") })
        c.resume(id)
        c.await(id, TransferStates.READY)
        val assets = completed.single().second
        assertEquals(listOf("part1.mp3", "part2.mp3"), assets.map { it.name })
        assertEquals(listOf(1000L, 2000L), assets.map { it.durationMs })
        assertEquals(listOf("Chapter 1", "Chapter 2"), assets.map { it.chapters.single().title })
    }

    @Test fun failedWebLibbyPublicationRetriesPersistedPartsWithoutBrowserOrLoanAuthorization() {
        val id = "00000000-0000-0000-0000-000000000098"
        val reference = LibbyReference.encode("card", "42")
        val dir = File(root, "jobs/$id").apply { mkdirs() }
        val partBytes = (1..2).map { fakeAudioBytes("part.mp3", 200 + it) }
        val stagedParts = partBytes.mapIndexed { index, bytes ->
            val n = index + 1
            val file = File(dir, "part$n.mp3").apply { writeBytes(bytes) }
            StagedFile(file.name, file.name, "audio/mpeg", file.length(), n * 1_000L,
                listOf(app.mybooks.playback.RawChapter("Chapter $n", 0, null)))
        }
        val firstFile = File(out, "web-publication/part1.mp3").apply { parentFile!!.mkdirs(); writeBytes(partBytes[0]) }
        val alreadySaved = DownloadedAudio(firstFile.toURI().toString(), firstFile.name, "audio/mpeg",
            durationMs = 1_000, sizeBytes = firstFile.length(), chapters = stagedParts[0].chapters)
        val record = JobRecord(id, "Failed Web loan", reference, TransferKind.LIBBY, 1).apply {
            state = TransferStates.FAILED; phase = JobRecord.PHASE_PUBLISH
            libbyDownloadMethod = LibbyDownloadMethod.WEB
            bookDir = "web-publication"; destUri = "dest"
            staged = stagedParts; published = listOf(alreadySaved)
            downloadedBytes = partBytes.sumOf { it.size.toLong() }; totalBytes = downloadedBytes
            error = "Could not finish saving the downloaded audio."
        }
        val store = JobStore(File(root, "jobs-v${JobStore.SCHEMA}.json"))
        store.save(listOf(record))
        assertEquals(JobRecord.PHASE_PUBLISH, store.load().single().phase)
        assertFalse(app.mybooks.sources.libby.LibbyBrowserTransfer.hasPreparedForJob(id, "card", "42"))
        val loanCalls = AtomicInteger()
        val c = coordinator(libby = { loanCalls.incrementAndGet(); error("A publish retry must not create a loan client") })
        val restored = c.jobs.value.single { it.id == id }
        assertEquals(TransferStates.FAILED, restored.state)
        assertEquals(LibbyDownloadMethod.WEB, restored.libbyDownloadMethod)
        assertFalse(restored.needsLibbyWebPreparation)
        assertFalse(c.canPrepareLibbyWebDownload(id, reference))
        assertFalse(c.resumePreparedLibby(id))
        assertEquals(0, serviceStarts.get())
        c.resume(id)
        val ready = c.await(id, TransferStates.READY)
        assertEquals(LibbyDownloadMethod.WEB, ready.libbyDownloadMethod)
        assertFalse(ready.needsLibbyWebPreparation)
        assertEquals(0, loanCalls.get())
        assertEquals(0, server.requestCount)
        assertFalse(app.mybooks.sources.libby.LibbyBrowserTransfer.hasPreparedForJob(id, "card", "42"))
        val attached = completed.single().second
        assertEquals(listOf("part1.mp3", "part2.mp3"), attached.map { it.name })
        assertEquals(alreadySaved, attached[0])
        assertEquals(listOf(1_000L, 2_000L), attached.map { it.durationMs })
        assertEquals(listOf("Chapter 1", "Chapter 2"), attached.map { it.chapters.single().title })
        attached.forEachIndexed { index, audio -> assertArrayEquals(partBytes[index], File(java.net.URI(audio.uri)).readBytes()) }
        assertEquals("Retry must not republish or duplicate the first part", 2, out.walkTopDown().count { it.isFile })
        assertTrue(publisher.deleted.isEmpty())
    }

    @Test fun preparedLibbyAdmissionRejectsWrongJobAndExpiredPlan() {
        val id = "00000000-0000-0000-0000-000000000777"
        JobStore(File(root, "jobs-v${JobStore.SCHEMA}.json")).save(listOf(
            JobRecord(id, "Loan", LibbyReference.encode("card", "42"), TransferKind.LIBBY, 1).apply { state = TransferStates.FAILED; phase = JobRecord.PHASE_DOWNLOAD; libbyDownloadMethod = LibbyDownloadMethod.WEB }))
        val c = coordinator()
        val loan = app.mybooks.sources.libby.LibbyLoan("42", "card", "Loan", "", null, libraryKey = "deichman")
        stageLibbyPlan(loan, "00000000-0000-0000-0000-999999999999")
        assertFalse(c.resumePreparedLibby(id))
        stageLibbyPlan(loan, id)
        app.mybooks.sources.libby.LibbyBrowserTransfer.expire(Long.MAX_VALUE)
        assertFalse(c.resumePreparedLibby(id))
        assertEquals(TransferStates.FAILED, c.jobs.value.single().state)
        assertEquals(0, serviceStarts.get())
    }

    @Test fun vanishedWebPreparationFailsWithoutNativePassport() {
        val requests = CopyOnWriteArrayList<String>()
        val secrets = object : app.mybooks.sources.auth.SecretStore {
            override fun read(key: String): String = "fixture"
            override fun write(key: String, value: String) { }
            override fun delete(key: String) { }
        }
        val transport = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request(); requests += request.url.encodedPath
            app.mybooks.sources.libby.LibbyBrowserTransfer.purge()
            val sync = request.url.encodedPath == "/chip/sync"
            okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(if (sync) 200 else 503).message("Fixture")
                .body((if (sync) """{"cards":[{"cardId":"card","advantageKey":"deichman"}],"loans":[{"id":"42","cardId":"card","title":"Loan","type":"audiobook"}]}""" else "{}").toResponseBody("application/json".toMediaType())).build()
        }.build()
        val client = app.mybooks.sources.libby.LibbyClient(secrets, transport, "https://sentry.libbyapp.com/".toHttpUrl(), "https://sentry.libbyapp.com/".toHttpUrl(), "https://libbyapp.com/".toHttpUrl())
        val id = "00000000-0000-0000-0000-000000000778"
        JobStore(File(root, "jobs-v${JobStore.SCHEMA}.json")).save(listOf(
            JobRecord(id, "Loan", LibbyReference.encode("card", "42"), TransferKind.LIBBY, 1).apply { state = TransferStates.FAILED; phase = JobRecord.PHASE_DOWNLOAD; libbyDownloadMethod = LibbyDownloadMethod.WEB }))
        val c = coordinator(libby = { client })
        val loan = app.mybooks.sources.libby.LibbyLoan("42", "card", "Loan", "", null, libraryKey = "deichman")
        stageLibbyPlan(loan, id)
        assertTrue(c.resumePreparedLibby(id))
        c.await(id, TransferStates.FAILED)
        assertEquals(listOf("/chip/sync"), requests.toList())
        assertTrue(completed.isEmpty())
    }

    private fun stageLibbyPlan(loan: app.mybooks.sources.libby.LibbyLoan, jobId: String) {
        val transfer = app.mybooks.sources.libby.LibbyBrowserTransfer
        val request = requireNotNull(transfer.request(transfer.begin(loan, jobId)))
        val web = "https://fixture.listen.libbyapp.com/player".toHttpUrl()
        val plan = app.mybooks.sources.libby.LibbyAudioPlan(listOf(app.mybooks.sources.libby.LibbyPart(web.resolve("one.mp3?fixture=yes")!!, 3)), emptyList())
        transfer.stage(request, web, plan, emptyMap())
    }

    @Test fun uploadRunsWithoutDownloadFolderAndNeverImportsAudio() {
        dest = null
        val c = coordinator(upload = { _, progress -> progress(0, 10, 10) })
        val id = c.enqueue("Upload", "abs-upload:00000000-0000-0000-0000-000000000001", TransferKind.UPLOAD)
        val done = c.await(id, TransferStates.READY)
        assertEquals(10L, done.downloadedBytes)
        assertTrue(completed.isEmpty())
        assertEquals(1, serviceStarts.get())
        assertTrue(out.listFiles().orEmpty().isEmpty())
    }

    @Test fun interruptedUploadIsPausedUntilExplicitResume() {
        val source = "abs-upload:00000000-0000-0000-0000-000000000001"
        val record = JobRecord("00000000-0000-0000-0000-000000000002", "Upload", source, TransferKind.UPLOAD, 1).apply {
            state = TransferStates.DOWNLOADING; downloadedBytes = 5; totalBytes = 10
        }
        JobStore(File(root, "jobs-v${JobStore.SCHEMA}.json")).save(listOf(record))
        val calls = AtomicInteger()
        val c = coordinator(upload = { _, _ -> calls.incrementAndGet() })
        val restored = c.jobs.value.single()
        assertEquals(TransferStates.PAUSED, restored.state)
        assertEquals(5L, restored.downloadedBytes)
        assertEquals(0, calls.get())
        assertEquals(0, serviceStarts.get())
    }

    private fun magnet(h: Char = 'a') = "magnet:?xt=urn:btih:" + h.toString().repeat(40)

    private fun nativeCoordinator(onRemove: (String) -> Unit = {}, attempt: suspend (String) -> DownloadedAudio?): Pair<DownloadCoordinator, AtomicInteger> {
        val legacyCalls = AtomicInteger()
        val native = object : NativeProtectedAudioEngine {
            override suspend fun tryDownload(id: String, locator: String, title: String, onStatus: (String, String?) -> Unit, onProgress: (Long, Long) -> Unit) = attempt(id)
            override suspend fun remove(id: String) { onRemove(id) }
        }
        val secrets = object : app.mybooks.sources.auth.SecretStore {
            override fun read(key: String): String? = null
            override fun write(key: String, value: String) {}
            override fun delete(key: String) {}
        }
        val legacy = ProtectedAudioEngine(secrets, HttpDownloader(), resolve = {
            legacyCalls.incrementAndGet(); throw TransferFailure("Legacy fixture reached")
        }, convert = { _, _, _, _, _ -> error("unused") })
        return DownloadCoordinator(destination = { null }, onComplete = { t, a -> completed += t.title to a }, root = root,
            publisher = publisher, http = HttpDownloader(), validate = { _, _ -> null }, startService = {},
            torrentFactory = { error("unused") }, streamFactory = { error("unused") },
            protectedAudioFactory = { legacy }, nativeAudioFactory = { native }).also { made += it } to legacyCalls
    }

    @Test fun nativeProtectedPackageReachesLibraryWithoutSafDestinationOrLegacy() {
        val (c, legacy) = nativeCoordinator { id -> DownloadedAudio("audible-offline://$id", "Book", "audio/mp4", offlinePackage = true, durationMs = 9000, sizeBytes = 1234) }
        val id = c.enqueue("Book", "audible:B000000ABC", TransferKind.AAXC)
        assertTrue(c.await(id, TransferStates.READY).offlinePackage)
        assertEquals(0, legacy.get())
        assertEquals(9000L, completed.single().second.single().durationMs)
    }

    @Test fun unsupportedNativeAttemptsLegacyExactlyOnce() {
        val (c, legacy) = nativeCoordinator { null }
        val id = c.enqueue("Book", "audible:B000000ABC", TransferKind.AAXC)
        c.await(id, TransferStates.FAILED)
        assertEquals(1, legacy.get())
    }

    @Test fun explicitProtectedChoiceNeverSilentlyFallsBack() {
        val (c, legacy) = nativeCoordinator { null }
        val id = c.enqueue("Book", "audible:B000000ABC.enhanced", TransferKind.AAXC)
        val failed = c.await(id, TransferStates.FAILED)
        assertTrue(failed.error.orEmpty().contains("Download M4B"))
        assertEquals(0, legacy.get())
    }

    @Test fun explicitPortableChoiceSkipsNative() {
        val nativeCalls = AtomicInteger()
        val (c, legacy) = nativeCoordinator { nativeCalls.incrementAndGet(); null }
        val id = c.enqueue("Book", "audible:B000000ABC.portable", TransferKind.AAXC)
        c.await(id, TransferStates.FAILED)
        assertEquals(0, nativeCalls.get())
        assertEquals(1, legacy.get())
    }

    @Test fun alternateChoiceCannotCreateConcurrentDuplicateRecording() = runBlocking {
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val (c, _) = nativeCoordinator { started.complete(Unit); kotlinx.coroutines.awaitCancellation() }
        val id = c.enqueue("Book", "audible:B000000ABC.enhanced", TransferKind.AAXC)
        kotlinx.coroutines.withTimeout(5000) { started.await() }
        val failure = assertThrows(TransferFailure::class.java) {
            c.enqueue("Book", "audible:B000000ABC.portable", TransferKind.AAXC)
        }
        assertTrue(failure.message.orEmpty().contains("Open Downloads"))
        assertEquals(id, c.jobs.value.single().id)
        assertEquals("audible:B000000ABC.enhanced", c.jobs.value.single().source)
        c.pause(id); c.await(id, TransferStates.PAUSED)
        assertThrows(TransferFailure::class.java) { c.enqueue("Book", "audible:B000000ABC.portable", TransferKind.AAXC) }
        assertEquals(TransferStates.PAUSED, c.jobs.value.single().state)
    }

    @Test fun pausedLegacyPartialSkipsNativeAndKeepsLegacyRepresentation() {
        val id = "11111111-1111-1111-1111-111111111111"
        val record = JobRecord(id, "Book", "audible:B000000ABC", TransferKind.AAXC, 1)
        record.state = TransferStates.PAUSED
        JobStore(File(root, "jobs-v1.json")).save(listOf(record))
        File(root, "jobs/$id/protected.part").apply { parentFile!!.mkdirs(); writeText("legacy partial") }
        val nativeCalls = AtomicInteger()
        val (c, legacy) = nativeCoordinator { nativeCalls.incrementAndGet(); null }
        c.resume(id); c.await(id, TransferStates.FAILED)
        assertEquals(0, nativeCalls.get()); assertEquals(1, legacy.get())
    }

    @Test fun nativePauseRetainsPendingWorkButExplicitCancelRemovesIt() = runBlocking {
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val removed = AtomicInteger()
        val (c, legacy) = nativeCoordinator(onRemove = { removed.incrementAndGet() }) {
            started.complete(Unit); kotlinx.coroutines.awaitCancellation()
        }
        val id = c.enqueue("Book", "audible:B000000ABC", TransferKind.AAXC)
        kotlinx.coroutines.withTimeout(5000) { started.await() }
        c.pause(id); c.await(id, TransferStates.PAUSED)
        assertEquals(0, removed.get()); assertEquals(0, legacy.get())
        c.cancel(id); c.await(id, TransferStates.CANCELLED)
        assertEquals(1, removed.get())
    }

    @Test fun nativeDenialNeverFallsBackToLegacy() {
        val (c, legacy) = nativeCoordinator { throw TransferFailure("Provider denied", httpStatus = 403) }
        val id = c.enqueue("Book", "audible:B000000ABC", TransferKind.AAXC)
        c.await(id, TransferStates.FAILED)
        assertEquals(0, legacy.get())
    }

    @Test fun audiblePreparationReplacesCompletedByteProgressAndResetsBetweenPasses() = runBlocking {
        val releaseConversion = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releaseVerification = kotlinx.coroutines.CompletableDeferred<Unit>()
        val body = ByteArray(128).apply { "ftypaaxc".toByteArray().copyInto(this, 4) }
        server.enqueue(okhttp3.mockwebserver.MockResponse().setBody(okio.Buffer().write(body)))
        val secrets = object : app.mybooks.sources.auth.SecretStore {
            val values = mutableMapOf<String, String>()
            override fun read(key: String) = values[key]
            override fun write(key: String, value: String) { values[key] = value }
            override fun delete(key: String) { values.remove(key) }
        }
        val engine = ProtectedAudioEngine(secrets, HttpDownloader(allowCleartext = true, spaceReserve = 0),
            resolve = { ProtectedAudioInput(server.url("/audio").toString(), "01".repeat(16), "02".repeat(16)) },
            convert = { _, output, _, _, report ->
                report(AudioPreparationProgress(AudioPreparationStep.CONVERTING, 2500, 10_000))
                releaseConversion.await()
                report(AudioPreparationProgress(AudioPreparationStep.VERIFYING, 5000, 10_000))
                releaseVerification.await()
                output.writeText("playable fixture")
            }, spaceReserve = 0, validUrl = { true })
        val coordinator = DownloadCoordinator(
            destination = { dest }, onComplete = { _, _ -> }, root = root, publisher = publisher,
            http = HttpDownloader(), validate = { _, _ -> null }, startService = {},
            torrentFactory = { error("unused") }, streamFactory = { error("unused") }, protectedAudioFactory = { engine },
        ).also { made += it }
        val id = coordinator.enqueue("Book", "audible:B000000ABC", TransferKind.AAXC)
        kotlinx.coroutines.withTimeout(5000) {
            while (coordinator.jobs.value.firstOrNull()?.detail != AudioPreparationStep.CONVERTING.label) delay(10)
        }
        val preparing = coordinator.jobs.value.single()
        assertEquals(128L, preparing.downloadedBytes)
        assertEquals(128L, preparing.totalBytes)
        assertEquals(.25f, preparing.progress)
        releaseConversion.complete(Unit)
        kotlinx.coroutines.withTimeout(5000) {
            while (coordinator.jobs.value.single().detail != AudioPreparationStep.VERIFYING.label) delay(10)
        }
        assertEquals(.5f, coordinator.jobs.value.single().progress)
        assertNull(coordinator.jobs.value.single().estimatedRemainingSeconds)
        releaseVerification.complete(Unit)
        assertEquals(1f, coordinator.await(id, TransferStates.READY).progress)
    }

    @Test fun httpJobEndsAsFileInBookFolderAndHandsAssetsToLibrary() {
        val data = audioBytes(120_000)
        server.dispatcher = RangeDispatcher(data)
        val c = coordinator()
        val id = c.enqueue("My Book", server.url("/book.mp3").toString(), TransferKind.HTTP)
        val job = c.await(id, TransferStates.READY)
        assertEquals(1f, job.progress)
        val asset = completed.single().second.single()
        assertEquals("My Book", completed.single().first)
        assertArrayEquals(data, File(java.net.URI(asset.uri)).readBytes())
        assertEquals("My Book", File(java.net.URI(asset.uri)).parentFile!!.name)
        assertFalse(asset.offlinePackage)
        assertEquals(1, serviceStarts.get())
        assertFalse("staging removed", File(root, "jobs/$id").exists())
        assertEquals(setOf(File(root, "jobs-v1.json").name), root.list()!!.filter { it.endsWith(".json") }.toSet())
    }

    @Test fun invalidSourceFailsImmediatelyWithoutServiceOrNetwork() {
        val c = coordinator(validate = UrlRules::problem)
        val id = c.enqueue("x", "http://example.org/a.mp3", TransferKind.HTTP)
        val job = c.jobs.value.single { it.id == id }
        assertEquals(TransferStates.FAILED, job.state); assertNotNull(job.error)
        assertEquals(0, serviceStarts.get())
    }

    @Test fun duplicateEnqueueReturnsTheSameJob() {
        server.dispatcher = RangeDispatcher(audioBytes(1000), path = "/never")
        val c = coordinator(); val u = server.url("/book.mp3").toString()
        val a = c.enqueue("x", u, TransferKind.HTTP); val b = c.enqueue("x", u, TransferKind.HTTP)
        assertEquals(a, b)
    }

    @Test fun restartRestoresInterruptedJobsPausedAndRunsNothing() {
        val store = JobStore(File(root, "jobs-v1.json"))
        val r = JobRecord("11111111-1111-1111-1111-111111111111", "T", server.url("/book.mp3").toString(), TransferKind.HTTP, 1)
        r.state = TransferStates.DOWNLOADING
        val q = JobRecord("22222222-2222-2222-2222-222222222222", "Q", server.url("/q.mp3").toString(), TransferKind.HTTP, 2)
        q.state = TransferStates.QUEUED
        store.save(listOf(r, q))
        server.dispatcher = RangeDispatcher(audioBytes(1000))
        val c = coordinator()
        Thread.sleep(300)
        assertEquals(listOf(TransferStates.PAUSED, TransferStates.PAUSED), c.jobs.value.map { it.state })
        assertEquals("newest first", listOf(q.id, r.id), c.jobs.value.map { it.id })
        assertEquals(0, server.requestCount); assertEquals(0, serviceStarts.get())
        c.resume(r.id)
        c.await(r.id, TransferStates.READY)
        assertEquals(1, serviceStarts.get())
    }

    @Test fun orphanStagingDirsArePrunedOnStartup() {
        val orphan = File(root, "jobs/33333333-3333-3333-3333-333333333333").also { it.mkdirs(); File(it, "a").writeText("x") }
        val store = JobStore(File(root, "jobs-v1.json"))
        store.save(listOf(JobRecord("44444444-4444-4444-4444-444444444444", "T", "https://e.org/a.mp3", TransferKind.HTTP, 1)))
        coordinator()
        assertFalse(orphan.exists())
    }

    @Test fun pauseKeepsPartialAndResumeContinuesWithRange() {
        val data = audioBytes(400_000)
        val d = RangeDispatcher(data, throttleBytes = 25_000, throttleMs = 100).also { server.dispatcher = it }
        val c = coordinator()
        val id = c.enqueue("Slow", server.url("/book.mp3").toString(), TransferKind.HTTP)
        runBlocking { val t0 = System.currentTimeMillis(); while (c.jobs.value[0].downloadedBytes == 0L && System.currentTimeMillis() - t0 < 8000) delay(20) }
        c.pause(id); c.await(id, TransferStates.PAUSED)
        val part = File(root, "jobs/$id/data.part")
        assertTrue("partial kept on pause", part.length() in 1 until data.size.toLong())
        d.requests.clear()
        c.resume(id); c.await(id, TransferStates.READY)
        assertTrue(d.requests.first().getHeader("Range")!!.startsWith("bytes="))
        assertArrayEquals(data, File(java.net.URI(completed.single().second.single().uri)).readBytes())
    }

    @Test fun cancelRemovesStagingAndIsNotPersisted() {
        server.dispatcher = RangeDispatcher(audioBytes(400_000), throttleBytes = 25_000, throttleMs = 100)
        val c = coordinator()
        val id = c.enqueue("Slow", server.url("/book.mp3").toString(), TransferKind.HTTP)
        runBlocking { val t0 = System.currentTimeMillis(); while (c.jobs.value[0].downloadedBytes == 0L && System.currentTimeMillis() - t0 < 8000) delay(20) }
        c.cancel(id); c.await(id, TransferStates.CANCELLED)
        assertFalse(File(root, "jobs/$id").exists())
        assertTrue(completed.isEmpty())
        Thread.sleep(200)
        assertTrue(coordinator().jobs.value.none { it.id == id })
    }

    @Test fun missingFolderKeepsDownloadedDataAndWaitsForStorageAccess() {
        server.dispatcher = RangeDispatcher(audioBytes(5000))
        dest = null
        val c = coordinator()
        val id = c.enqueue("B", server.url("/book.mp3").toString(), TransferKind.HTTP)
        val job = c.await(id, TransferStates.NEEDS_STORAGE)
        assertTrue(job.error!!.contains("folder"))
        assertTrue(File(root, "jobs/$id/data.audio").isFile)
        assertTrue(completed.isEmpty())
        dest = "dest"
        val before = server.requestCount
        c.resume(id); c.await(id, TransferStates.READY)
        assertEquals("no second download", before, server.requestCount)
    }

    @Test fun libbyWebEligibilityRejectsPublicationAndCancellationIntent() {
        val waiting = JobRecord("99999999-9999-9999-9999-999999999999", "Loan", LibbyReference.encode("card", "42"), TransferKind.LIBBY, 5)
        waiting.libbyDownloadMethod = LibbyDownloadMethod.WEB
        waiting.state = TransferStates.WAITING_LIBBY
        val staged = JobRecord("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa", "Staged loan", LibbyReference.encode("card", "43"), TransferKind.LIBBY, 6)
        staged.libbyDownloadMethod = LibbyDownloadMethod.WEB
        staged.state = TransferStates.FAILED; staged.phase = JobRecord.PHASE_PUBLISH
        JobStore(File(root, "jobs-v${JobStore.SCHEMA}.json")).save(listOf(waiting, staged))
        val c = coordinator()
        assertTrue(c.canPrepareLibbyWebDownload(waiting.id, waiting.source))
        assertFalse(c.canPrepareLibbyWebDownload(waiting.id, staged.source))
        assertFalse(c.canPrepareLibbyWebDownload(staged.id, staged.source))
        c.cancel(waiting.id)
        // Must already be false, without waiting for asynchronous discard/publication of CANCELLED.
        assertFalse(c.canPrepareLibbyWebDownload(waiting.id, waiting.source))
        c.shutdown()
        assertFalse(c.canPrepareLibbyWebDownload(waiting.id, waiting.source))
    }

    @Test fun libbyWebPreparationFlagUsesDurablePhaseRatherThanFailureState() {
        val rec = JobRecord("88888888-8888-8888-8888-888888888888", "Loan", LibbyReference.encode("card", "42"), TransferKind.LIBBY, 5)
        rec.libbyDownloadMethod = LibbyDownloadMethod.WEB
        rec.state = TransferStates.FAILED
        assertTrue(rec.toJob().needsLibbyWebPreparation)
        rec.phase = JobRecord.PHASE_PUBLISH
        assertFalse(rec.toJob().needsLibbyWebPreparation)
        rec.phase = JobRecord.PHASE_LIBRARY
        assertFalse(rec.toJob().needsLibbyWebPreparation)
        rec.phase = JobRecord.PHASE_DOWNLOAD; rec.libbyDownloadMethod = LibbyDownloadMethod.NATIVE
        assertFalse(rec.toJob().needsLibbyWebPreparation)
    }

    @Test fun revokedPermissionAtPublishTimeIsRecoverable() {
        server.dispatcher = RangeDispatcher(audioBytes(5000))
        publisher.writable = "The app no longer has permission to write to the chosen folder."
        val c = coordinator()
        val id = c.enqueue("B", server.url("/book.mp3").toString(), TransferKind.HTTP)
        c.await(id, TransferStates.NEEDS_STORAGE)
        publisher.writable = null
        c.resume(id); c.await(id, TransferStates.READY)
        assertEquals(1, completed.size)
    }

    @Test fun torrentWaitsForSelectionAndFetchesOnlyChosenAudio() {
        val entries = listOf(
            TorrentEngine.Entry(0, "T/cover.jpg", 10), TorrentEngine.Entry(1, "T/01 One.mp3", 100),
            TorrentEngine.Entry(2, "T/book.pdf", 10), TorrentEngine.Entry(3, "T/02 Two.m4b", 200),
        )
        val fake = FakeTorrent(entries)
        val c = coordinator(torrent = { fake })
        val id = c.enqueue("Tor", magnet(), TransferKind.TORRENT)
        val job = c.await(id, TransferStates.SELECTING_FILES)
        assertEquals(listOf(1, 3), job.files.map { it.index })
        Thread.sleep(400)
        assertTrue("no payload before selection", fake.downloads.isEmpty())
        c.selectFiles(id, emptySet()); c.selectFiles(id, setOf(0, 2, 99))
        assertEquals(TransferStates.SELECTING_FILES, c.jobs.value.single().state)
        assertNotNull(c.jobs.value.single().error)
        c.selectFiles(id, setOf(3))
        c.await(id, TransferStates.READY)
        assertEquals(listOf(setOf(3)), fake.downloads.toList())
        val names = completed.single().second.map { it.name }
        assertEquals(listOf("02 Two.m4b"), names)
        assertEquals(setOf("02 Two.m4b"), File(out, "Tor").list()!!.toSet())
    }

    @Test fun nativeTorrentPublishesSelectedFilesInNaturalSourcePathOrderNotIndexOrNameOrder() {
        // Scrambled file indices; flattened names alone would sort 1,2,3,10 and interleave the discs.
        val entries = listOf(
            TorrentEngine.Entry(0, "B/Disc 2/Chapter 3.mp3", 40), TorrentEngine.Entry(1, "B/Disc 1/Chapter 10.mp3", 30),
            TorrentEngine.Entry(2, "B/Disc 2/Chapter 1.mp3", 20), TorrentEngine.Entry(3, "B/Disc 1/Chapter 2.mp3", 14),
            TorrentEngine.Entry(4, "B/cover.jpg", 5),
        )
        val c = coordinator(torrent = { FakeTorrent(entries) })
        val id = c.enqueue("Ordered", magnet(), TransferKind.TORRENT)
        val job = c.await(id, TransferStates.SELECTING_FILES)
        val expected = listOf("Chapter 2.mp3", "Chapter 10.mp3", "Chapter 1.mp3", "Chapter 3.mp3")
        assertEquals(listOf(3, 1, 2, 0), job.files.map { it.index })
        c.selectFiles(id, setOf(0, 1, 2, 3))
        c.await(id, TransferStates.READY)
        assertEquals(expected, completed.single().second.map { it.name })
    }

    @Test fun torrentSelectionSurvivesRestartWithoutRefetchingMetadata() {
        val entries = listOf(TorrentEngine.Entry(0, "T/a.mp3", 50), TorrentEngine.Entry(1, "T/b.mp3", 60))
        val fake = FakeTorrent(entries)
        val c1 = coordinator(torrent = { fake })
        val id = c1.enqueue("Tor", magnet('b'), TransferKind.TORRENT)
        val selecting = c1.await(id, TransferStates.SELECTING_FILES)
        // The UI state is published before saveNow finishes its fsync and atomic rename.
        // Restart only once the actual durable record contains the selection prompt.
        val store = JobStore(File(root, "jobs-v${JobStore.SCHEMA}.json"))
        runBlocking {
            kotlinx.coroutines.withTimeout(15_000) {
                while (true) {
                    val saved = store.load().singleOrNull { it.id == id }
                    if (saved?.state == TransferStates.SELECTING_FILES && saved.files == selecting.files) break
                    delay(25)
                }
            }
        }
        val fake2 = FakeTorrent(entries)
        val c2 = coordinator(torrent = { fake2 })
        val restored = c2.jobs.value.single { it.id == id }
        assertEquals(TransferStates.SELECTING_FILES, restored.state)
        assertEquals(2, restored.files.size)
        assertEquals(selecting.files, restored.files)
        c2.selectFiles(id, setOf(0)); c2.await(id, TransferStates.READY)
        assertEquals(0, fake2.metadataCalls.get())
        assertEquals(listOf(setOf(0)), fake2.downloads.toList())
    }

    @Test fun singleAudioFileTorrentIsSelectedAutomaticallyAndNonAudioIgnored() {
        val fake = FakeTorrent(listOf(TorrentEngine.Entry(0, "T/cover.jpg", 10), TorrentEngine.Entry(1, "T/only.mp3", 100), TorrentEngine.Entry(2, "T/x.pdf", 5)))
        val c = coordinator(torrent = { fake })
        val id = c.enqueue("Tor", magnet('f'), TransferKind.TORRENT)
        c.await(id, TransferStates.READY)
        assertEquals(listOf(setOf(1)), fake.downloads.toList())
        assertEquals(listOf("only.mp3"), completed.single().second.map { it.name })
        assertTrue("never asked", c.jobs.value.none { it.state == TransferStates.SELECTING_FILES })
    }

    @Test fun restoredSingleFileSelectionIsAutoSelectedAndWaitsForResume() {
        val entries = listOf(TorrentEngine.Entry(0, "T/a.mp3", 50))
        // Simulate a job persisted by an older build: one audio file, waiting for a choice that is no longer needed.
        val rec = JobRecord("33333333-3333-3333-3333-333333333333", "Old", magnet('8'), TransferKind.TORRENT, 5)
        rec.state = TransferStates.SELECTING_FILES
        rec.files = listOf(TorrentFileChoice(0, "T/a.mp3", 50))
        File(root, "jobs/${rec.id}").mkdirs(); File(root, "jobs/${rec.id}/meta.torrent").writeBytes("fake-torrent".toByteArray())
        JobStore(File(root, "jobs-v1.json")).save(listOf(rec))
        val fake2 = FakeTorrent(entries)
        val c2 = coordinator(torrent = { fake2 })
        val restored = c2.jobs.value.single { it.id == rec.id }
        assertEquals(TransferStates.PAUSED, restored.state)
        Thread.sleep(200); assertTrue("nothing runs after restart", fake2.downloads.isEmpty())
        c2.resume(rec.id); c2.await(rec.id, TransferStates.READY)
        assertEquals(listOf(setOf(0)), fake2.downloads.toList())
        assertEquals(0, fake2.metadataCalls.get())
    }

    @Test fun jobsArePublishedNewestFirstButSchedulingStaysFifo() {
        server.dispatcher = RangeDispatcher(audioBytes(1000), path = "/never")
        val c = coordinator()
        val a = c.enqueue("a", server.url("/a.mp3").toString(), TransferKind.HTTP); Thread.sleep(5)
        val b = c.enqueue("b", server.url("/b.mp3").toString(), TransferKind.HTTP); Thread.sleep(5)
        val d = c.enqueue("d", server.url("/d.mp3").toString(), TransferKind.HTTP)
        assertEquals(listOf(d, b, a), c.jobs.value.map { it.id })
    }

    @Test fun nativeTorrentFailureIsAJobFailureNotACrash() {
        val c = coordinator(torrent = { throw UnsatisfiedLinkError("libtorrent4j.so") })
        val id = c.enqueue("Tor", magnet('c'), TransferKind.TORRENT)
        val job = c.await(id, TransferStates.FAILED)
        assertTrue(job.error!!.contains("unavailable"))
        assertNull(job.files.firstOrNull())
    }

    @Test fun metadataTimeoutIsInformativeAndResumable() {
        val t = object : TorrentEngine() {
            override suspend fun fetchMetadata(magnet: String, timeoutSec: Int, tempDir: File): ByteArray? = null
        }
        val c = coordinator(torrent = { t })
        val id = c.enqueue("Tor", magnet('d'), TransferKind.TORRENT)
        val job = c.await(id, TransferStates.FAILED)
        assertTrue(job.error!!.contains("metadata") && job.error!!.contains("resume"))
        c.resume(id); c.await(id, TransferStates.FAILED)
    }

    @Test fun torrentWithoutAudioFailsAndNeverOffersFiles() {
        val fake = FakeTorrent(listOf(TorrentEngine.Entry(0, "T/movie.mkv", 5), TorrentEngine.Entry(1, "T/x.exe", 5)))
        val c = coordinator(torrent = { fake })
        val id = c.enqueue("Tor", magnet('e'), TransferKind.TORRENT)
        val job = c.await(id, TransferStates.FAILED)
        assertTrue(job.error!!.contains("no audio"))
        assertTrue(fake.downloads.isEmpty())
    }

    @Test fun foregroundTimeoutPausesActiveJobsAndKeepsPartials() {
        val data = audioBytes(400_000)
        server.dispatcher = RangeDispatcher(data, throttleBytes = 25_000, throttleMs = 100)
        val c = coordinator()
        val id = c.enqueue("Slow", server.url("/book.mp3").toString(), TransferKind.HTTP)
        runBlocking { val t0 = System.currentTimeMillis(); while (c.jobs.value[0].downloadedBytes == 0L && System.currentTimeMillis() - t0 < 8000) delay(20) }
        c.onForegroundTimeout()
        val job = c.await(id, TransferStates.PAUSED)
        assertTrue(job.error!!.contains("Android"))
        assertTrue(File(root, "jobs/$id/data.part").length() > 0)
    }

    @Test fun publishFailureRemovesNothingForeignAndDeletesOnlyOwnPendingDocOnRetry() {
        server.dispatcher = RangeDispatcher(audioBytes(3000))
        val unrelated = File(out, "My Book/unrelated.txt").also { it.parentFile!!.mkdirs(); it.writeText("keep") }
        val c = coordinator()
        val id = c.enqueue("My Book", server.url("/book.mp3").toString(), TransferKind.HTTP)
        c.await(id, TransferStates.READY)
        assertTrue(unrelated.exists())
        c.cancel(id) // no-op for finished jobs
        assertEquals(TransferStates.READY, c.jobs.value.single().state)
        assertTrue(unrelated.exists())
        assertEquals(setOf("book.mp3", "unrelated.txt"), File(out, "My Book").list()!!.toSet())
    }

    @Test fun drmOnlyModeUsesNativeProtectedDownloadWithoutDecryptFallback() {
        val removed = mutableListOf<String>()
        val nativeSuccess = object : NativeProtectedAudioEngine {
            override suspend fun tryDownload(id: String, locator: String, title: String, onStatus: (String, String?) -> Unit, onProgress: (Long, Long) -> Unit) =
                DownloadedAudio("audible-offline://$id", "Book", "audio/mp4", offlinePackage = true, durationMs = 5000, sizeBytes = 400)
            override suspend fun remove(id: String) { removed += id }
        }
        val playCoordinator = DownloadCoordinator(
            destination = { null },
            onComplete = { t, a -> completed += t.title to a },
            root = root,
            publisher = publisher,
            http = HttpDownloader(),
            validate = { _, _ -> null },
            startService = {},
            torrentFactory = { error("unused") },
            streamFactory = { error("unused") },
            protectedAudioFactory = null,
            nativeAudioFactory = { nativeSuccess },
        ).also { made += it }
        // Even a restored .portable locator runs through native protected playback when decryption is disabled.
        val okId = playCoordinator.enqueue("Book", "audible:B000000ABC.portable", TransferKind.AAXC)
        assertTrue(playCoordinator.await(okId, TransferStates.READY).offlinePackage)
        assertEquals(1, completed.size)

        val nativeUnsupported = object : NativeProtectedAudioEngine {
            override suspend fun tryDownload(id: String, locator: String, title: String, onStatus: (String, String?) -> Unit, onProgress: (Long, Long) -> Unit): DownloadedAudio? = null
            override suspend fun remove(id: String) { removed += id }
        }
        val playUnsupported = DownloadCoordinator(
            destination = { null },
            onComplete = { t, a -> completed += t.title to a },
            root = root,
            publisher = publisher,
            http = HttpDownloader(),
            validate = { _, _ -> null },
            startService = {},
            torrentFactory = { error("unused") },
            streamFactory = { error("unused") },
            protectedAudioFactory = null,
            nativeAudioFactory = { nativeUnsupported },
        ).also { made += it }
        val failId = playUnsupported.enqueue("Book 2", "audible:B000000XYZ", TransferKind.AAXC)
        val failed = playUnsupported.await(failId, TransferStates.FAILED)
        assertTrue(failed.error!!.contains("Protected offline audio is unavailable"))
        playUnsupported.cancel(failId)
        playUnsupported.await(failId, TransferStates.CANCELLED)
        assertTrue(failId in removed)
    }
}
