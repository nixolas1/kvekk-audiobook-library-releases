package app.mybooks.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class JobStoreTest {
    @Test fun sourceProvenanceSurvivesRestartWithoutGuessingLegacyOrigins() {
        val record = JobRecord("abb", "Fixture", "magnet:?xt=fixture", TransferKind.TORRENT, 1).apply {
            originSourceId = "audiobookbay"
        }
        val restored = JobRecord.fromJson(record.toJson())
        assertEquals("audiobookbay", restored.originSourceId)
        assertEquals("audiobookbay", restored.toJob().originSourceId)
        val legacy = record.toJson().apply { remove("originSourceId") }
        assertNull(JobRecord.fromJson(legacy).originSourceId)
    }
    @get:Rule val tmp = TemporaryFolder()

    @Test fun roundTripKeepsEverythingNeededToResume() {
        val f = File(tmp.root, "jobs.json")
        val r = JobRecord("id-1", "Title", "magnet:?xt=urn:btih:" + "a".repeat(40), TransferKind.TORRENT, 42)
        r.state = TransferStates.SELECTING_FILES
        r.files = listOf(TorrentFileChoice(3, "a/b.mp3", 100), TorrentFileChoice(5, "c.m4b", 200))
        r.selected = setOf(5); r.phase = JobRecord.PHASE_PUBLISH
        r.staged = listOf(StagedFile("data/c.m4b", "c.m4b", "audio/mp4", 200))
        r.published = listOf(DownloadedAudio("content://x/1", "c.m4b", "audio/mp4"))
        r.pendingDoc = "content://x/2"; r.destUri = "content://tree"; r.bookDir = "Title"; r.fraction = 0.5f
        JobStore(f).save(listOf(r))
        val back = JobStore(f).load().single()
        assertEquals(r.toJson().toString(), back.toJson().toString())
        assertEquals(setOf(5), back.selected)
        assertEquals(setOf(5), back.toJob().selectedFiles)
        assertEquals(TransferKind.TORRENT, back.kind)
    }

    @Test fun nativeLibraryHandoffPreservesOpaquePackageMetadataAcrossRestart() {
        val f = File(tmp.root, "native.json")
        val record = JobRecord("native", "Title", "audible:B000000ABC", TransferKind.AAXC, 1)
        record.phase = JobRecord.PHASE_LIBRARY
        record.published = listOf(DownloadedAudio("audible-offline://native", "Title", "audio/mp4", offlinePackage = true, durationMs = 5000, sizeBytes = 7890))
        JobStore(f).save(listOf(record))
        val loaded = JobStore(f).load().single()
        assertEquals(record.published, loaded.published)
        assertTrue(loaded.toJob().offlinePackage)
        assertEquals(JobRecord.PHASE_LIBRARY, loaded.phase)
    }

    @Test fun nullSelectionStaysNull() {
        val f = File(tmp.root, "jobs.json")
        JobStore(f).save(listOf(JobRecord("a", "t", "https://e.org/a.mp3", TransferKind.HTTP, 1)))
        assertNull(JobStore(f).load().single().selected)
    }

    @Test fun corruptFileIsSetAsideNotOverwritten() {
        val f = File(tmp.root, "jobs.json").also { it.writeText("{not json") }
        assertTrue(JobStore(f).load().isEmpty())
        assertFalse(f.exists()); assertTrue(File(tmp.root, "jobs.json.corrupt").exists())
    }

    @Test fun newerSchemaIsSetAside() {
        val f = File(tmp.root, "jobs.json").also { it.writeText("""{"schema":99,"jobs":[]}""") }
        assertTrue(JobStore(f).load().isEmpty())
        assertTrue(File(tmp.root, "jobs.json.schema99").exists())
    }

    @Test fun oneBadRecordDoesNotLoseTheRest() {
        val f = File(tmp.root, "jobs.json")
        val good = JobRecord("g", "t", "https://e.org/a.mp3", TransferKind.HTTP, 1).toJson()
        f.writeText("""{"schema":1,"jobs":[{"id":"x"},$good]}""")
        assertEquals(listOf("g"), JobStore(f).load().map { it.id })
    }
}
