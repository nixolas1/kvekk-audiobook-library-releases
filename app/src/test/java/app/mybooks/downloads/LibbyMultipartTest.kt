package app.mybooks.downloads

import app.mybooks.sources.libby.LibbyAudio
import app.mybooks.sources.libby.LibbyChapter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.Rule

class LibbyMultipartTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun repeatedMultibyteChaptersShareOneBudgetAcrossAllParts() {
        val title = "開".repeat(1000)
        val chapters = List(25) { app.mybooks.playback.RawChapter(title, it.toLong(), null) }
        val tracks = List(160) { app.mybooks.data.AudioTrack("content://audio/$it", "Part", chapters = chapters) }
        val converter = app.mybooks.data.TrackConverter()
        val json = converter.encode(tracks)
        val restored = converter.decode(json)
        assertEquals(tracks.size, restored.size)
        assertEquals("開".repeat(200), restored.first().chapters.first().title)
        assertTrue(restored.last().chapters.isEmpty())
        val base = converter.encode(tracks.map { it.copy(chapters = emptyList()) })
        assertTrue(json.toByteArray().size - base.toByteArray().size <= ChapterMetadata.MAX_BOOK_BYTES)
        val job = JobRecord("id", "Title", "libby:card:loan", TransferKind.LIBBY, 0).apply {
            staged = tracks.map { StagedFile(it.uri, it.name, "audio/mpeg", 1, chapters = chapters) }
            published = tracks.map { DownloadedAudio(it.uri, it.name, chapters = chapters) }
        }
        val saved = job.toJson()
        assertTrue(saved.toString().toByteArray().size < 600 * 1024)
        val resumed = JobRecord.fromJson(saved)
        assertEquals(restored.map { it.chapters }, resumed.staged.map { it.chapters })
        assertEquals(restored.map { it.chapters }, resumed.published.map { it.chapters })
    }

    @Test fun libraryTrackMetadataRoundTripsAndLegacyTracksRemainReadable() {
        val converter = app.mybooks.data.TrackConverter()
        val chapter = app.mybooks.playback.RawChapter("Original title", 123, null)
        val track = app.mybooks.data.AudioTrack("content://audio", "Part", 1000, chapters = listOf(chapter))
        assertEquals(listOf(track), converter.decode(converter.encode(listOf(track))))
        assertTrue(converter.decode("""[{"uri":"content://old","name":"Book.m4b"}]""").single().chapters.isEmpty())
    }

    @Test fun missingPartsFailBeforePublishing() = runBlocking {
        val file = temp.newFile("empty.mp3")
        try {
            LibbyMultipart.stage(LibbyAudio(listOf(file), emptyList()), temp.newFolder()) { 1000 }
            fail("Empty file must fail")
        } catch (_: TransferFailure) { }
    }

    @Test fun originalsKeepOrderAndChaptersSurviveDurableRestart() = runBlocking {
        val parts = (1..2).map { n -> temp.newFile("source$n.mp3").apply {
            writeBytes(byteArrayOf(0x49, 0x44, 0x33) + ByteArray(200) { n.toByte() })
        } }
        val audio = LibbyAudio(parts, listOf(LibbyChapter("Opening", 0), LibbyChapter("Chapter two", 1500)), listOf(1000, 2000))
        val staged = LibbyMultipart.stage(audio, temp.newFolder("job")) { error("Known duration must not be probed") }
        assertEquals(listOf(1000L, 2000L), staged.map { it.durationMs })
        assertEquals(listOf(0L, 500L), staged[1].chapters.map { it.startMs })
        assertEquals(listOf("Opening", "Chapter two"), staged[1].chapters.map { it.title })
        staged.zip(parts).forEach { (track, original) ->
            assertArrayEquals(original.readBytes(), java.io.File(temp.root, "job/${track.path}").readBytes())
        }
        val record = JobRecord("id", "Title", "libby:card:loan", TransferKind.LIBBY, 0).apply { this.staged = staged; phase = JobRecord.PHASE_PUBLISH }
        val restored = JobRecord.fromJson(record.toJson())
        assertEquals(staged, restored.staged)
        val published = DownloadedAudio("content://part", "Part", durationMs = 2000, chapters = staged[1].chapters)
        record.published = listOf(published)
        assertEquals(listOf(published), JobRecord.fromJson(record.toJson()).published)
    }
}
