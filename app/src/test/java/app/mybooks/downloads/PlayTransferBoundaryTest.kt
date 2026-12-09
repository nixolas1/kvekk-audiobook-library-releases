package app.mybooks.downloads

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PlayTransferBoundaryTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun coordinator(root: File, complete: suspend (TransferJob, List<DownloadedAudio>) -> Unit = { _, _ -> },
        resolver: (suspend (String) -> List<HttpFileInput>)? = null) = DownloadCoordinator(
        destination = { "out" }, onComplete = complete, root = root, publisher = DirPublisher(tmp.newFolder()),
        http = HttpDownloader(), validate = UrlRules::problem, startService = {},
        torrentFactory = { error("Must never initialize torrent engine in Play") },
        streamFactory = { error("No stream fixture") }, httpFilesResolver = resolver, isPlayDistribution = true,
        isSourceAvailable = { it == "librivox" },
    )

    @Test fun enqueueRejectsExcludedOrUnavailableSourcesBeforeCreatingJobs() {
        val c = coordinator(tmp.newFolder())
        try {
            assertThrows(TransferFailure::class.java) { c.enqueue("Book", "soulseek:abc", TransferKind.SOULSEEK) }
            assertThrows(TransferFailure::class.java) { c.enqueue("Book", "custom:42", TransferKind.HTTP_SET) }
            assertThrows(TransferFailure::class.java) { c.enqueue("Book", "magnet:?xt=urn:btih:" + "a".repeat(40), TransferKind.HTTP_SET) }
            assertThrows(TransferFailure::class.java) { c.enqueue("Book", "https://books.example/book.mp3", TransferKind.HTTP, "custom") }
            assertTrue(c.jobs.value.isEmpty())
        } finally { c.shutdown() }
    }

    @Test fun ordinaryMalformedFileSetReferencesRetainFailedJobSemanticsInPlay() {
        val c = coordinator(tmp.newFolder())
        try {
            for (bad in listOf("https://books.example/book.mp3", "librivox:book/with/slash", "nocolon", "librivox:", "UP:case")) {
                val id = c.enqueue("Book", bad, TransferKind.HTTP_SET)
                val job = c.jobs.value.single { it.id == id }
                assertEquals(bad, TransferStates.FAILED, job.state)
                assertEquals("This audiobook has no valid source reference.", job.error)
            }
        } finally { c.shutdown() }
    }

    @Test fun restoreAndRetryRejectIncompleteJobsButPreserveReadyAudioAndLocalLibraryHandoff() = runBlocking {
        val root = tmp.newFolder()
        val blocked = JobRecord("blocked", "Book", "magnet:?xt=urn:btih:abc", TransferKind.TORRENT, 1)
        val ready = JobRecord("ready", "Book", "soulseek:abc", TransferKind.SOULSEEK, 2).apply { state = TransferStates.READY }
        val local = JobRecord("local", "Book", "soulseek:abc", TransferKind.SOULSEEK, 3).apply {
            phase = JobRecord.PHASE_LIBRARY
            state = TransferStates.PAUSED
            published = listOf(DownloadedAudio("content://existing/book", "book.mp3"))
        }
        JobStore(File(root, "jobs-v${JobStore.SCHEMA}.json")).save(listOf(blocked, ready, local))
        var linked: List<DownloadedAudio>? = null
        val c = coordinator(root, complete = { _, assets -> linked = assets })
        try {
            assertEquals(TransferStates.FAILED, c.jobs.value.first { it.id == "blocked" }.state)
            assertEquals(TransferStates.READY, c.jobs.value.first { it.id == "ready" }.state)
            c.resume("blocked")
            assertEquals(TransferStates.FAILED, c.jobs.value.first { it.id == "blocked" }.state)
            c.resume("local")
            repeat(200) { if (linked == null) delay(10) }
            assertEquals("content://existing/book", linked?.single()?.uri)
        } finally { c.shutdown() }
    }

    @Test fun freshlyResolvedFileSetCannotSmuggleTorrentUrl() = runBlocking {
        val c = coordinator(tmp.newFolder(), resolver = {
            listOf(HttpFileInput("https://books.example/book.torrent", "book.mp3"))
        })
        try {
            val id = c.enqueue("Book", "librivox:42", TransferKind.HTTP_SET)
            repeat(200) { if (c.jobs.value.first { it.id == id }.state != TransferStates.FAILED) delay(10) }
            assertEquals(TransferStates.FAILED, c.jobs.value.first { it.id == id }.state)
            assertTrue(c.jobs.value.first { it.id == id }.error.orEmpty().contains("Google Play"))
        } finally { c.shutdown() }
    }
}
