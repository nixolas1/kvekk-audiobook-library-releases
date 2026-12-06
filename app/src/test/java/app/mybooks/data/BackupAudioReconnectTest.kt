package app.mybooks.data

import org.junit.Assert.*
import org.junit.Test

class BackupAudioReconnectTest {
    private fun track(name: String, size: Long = 100, uri: String = "content://audio/$name") =
        AudioTrack(uri, name, durationMs = 9000, sizeBytes = size)
    private fun missing(id: String = "book", tracks: List<AudioTrack> = listOf(track("Book.m4b"))) =
        BackupCodec.portableBook(Book(id = id, title = "Example", tracks = tracks, positionMs = 3210, finished = true))

    @Test fun reconnectsExactGroupInOriginalChapterOrderWithoutDeletionAuthority() {
        val book = missing(tracks = listOf(track("2.mp3"), track("1.mp3")))
        val candidates = listOf(track("1.mp3").copy(managed = true), track("2.mp3"))
        val plan = planBackupAudioReconnect(listOf(book), listOf(candidates))
        assertEquals(listOf("2.mp3", "1.mp3"), plan.getValue(book.id).map { it.name })
        assertTrue(plan.getValue(book.id).none { it.managed || it.offlinePackage })
        assertEquals(3210L, book.positionMs)
        assertTrue(book.finished)
    }

    @Test fun ambiguousRecordingsAndSharedCandidatesStayMissing() {
        val first = track("Book.m4b")
        val other = first.copy(uri = "content://other/Book.m4b")
        assertTrue(planBackupAudioReconnect(listOf(missing()), listOf(listOf(first), listOf(other))).isEmpty())
        assertTrue(planBackupAudioReconnect(listOf(missing("a"), missing("b")), listOf(listOf(first))).isEmpty())
    }

    @Test fun neverCombinesChaptersFromDifferentFoldersOrAcceptsPartialGroups() {
        val book = missing(tracks = listOf(track("1.mp3"), track("2.mp3")))
        assertTrue(planBackupAudioReconnect(listOf(book), listOf(listOf(track("1.mp3")), listOf(track("2.mp3")))).isEmpty())
        assertTrue(planBackupAudioReconnect(listOf(book), listOf(listOf(track("1.mp3"), track("2.mp3"), track("3.mp3")))).isEmpty())
    }

    @Test fun unknownSizesDifferentBytesAndConflictingDurationsNeedExplicitRelinking() {
        val candidate = track("Book.m4b")
        for (original in listOf(candidate.copy(sizeBytes = 0), candidate.copy(sizeBytes = 101), candidate.copy(durationMs = 8000))) {
            assertTrue(planBackupAudioReconnect(listOf(missing(tracks = listOf(original))), listOf(listOf(candidate))).isEmpty())
        }
    }

    @Test fun protectedPackagesNeverReconnectToOrdinaryFolderAudio() {
        val protected = missing(tracks = listOf(track("Book.m4b").copy(uri = "audible-offline://private-job", offlinePackage = true)))
        assertEquals("missing://protected-audio/0", protected.tracks.single().uri)
        val portableAgain = BackupCodec.portableBook(protected)
        assertEquals(protected.tracks, portableAgain.tracks)
        assertTrue(planBackupAudioReconnect(listOf(portableAgain), listOf(listOf(track("Book.m4b")))).isEmpty())
    }

    @Test fun existingPlayableAndMixedTracksStayUnchanged() {
        val live = Book(id = "live", title = "Example", tracks = listOf(track("Book.m4b")))
        val mixed = live.copy(id = "mixed", tracks = listOf(track("Book.m4b"), track("Other.m4b", uri = "missing://audio/1")))
        assertTrue(planBackupAudioReconnect(listOf(live, mixed), listOf(live.tracks, mixed.tracks)).isEmpty())
    }
}
