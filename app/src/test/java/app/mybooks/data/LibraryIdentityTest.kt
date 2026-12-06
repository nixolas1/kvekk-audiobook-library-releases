package app.mybooks.data

import org.junit.Assert.*
import org.junit.Test

class LibraryIdentityTest {
    private val saved = Book(id = "saved", title = "Level One God 2: A LitRPG Adventure", author = "Zscel", sourceId = "audible.owned", sourceBookId = "asin", series = "Level One God #2", finished = true)
    private val abb = Book(id = "abb", title = "Level One God 2", author = "Zscel", sourceId = "audiobookbay", sourceBookId = "release", series = "Level One God #2")

    @Test fun savedSubtitleIsReusedBeforeAudioIsAttached() {
        assertEquals(saved, matchingSavedDownloadBook(listOf(saved), abb))
        assertEquals(saved.copy(series = null), matchingSavedDownloadBook(listOf(saved.copy(series = null)), abb.copy(series = null)))
        assertNull(matchingSavedDownloadBook(listOf(saved.copy(tracks = listOf(AudioTrack("old.m4b", "old")))), abb))
    }

    @Test fun existingDownloadedPairUsesPlayableIdAndRetainsOriginals() {
        val downloaded = abb.copy(tracks = listOf(AudioTrack("file:///book.m4b", "book")), positionMs = 13_000, lastPlayedAt = 100,
            acquisitionId = "job", acquisitionUri = "magnet:release", acquisitionSourceId = "audiobookbay")
        val original = listOf(saved, downloaded)
        val visible = libraryIdentityPresentation(original).single()
        assertEquals(downloaded.id, visible.id)
        assertEquals(downloaded.tracks, visible.tracks)
        assertEquals(downloaded.positionMs, visible.positionMs)
        assertTrue(visible.finished)
        assertEquals(setOf(saved.id, downloaded.id), libraryIdentityMemberIds(original, setOf(visible.id)))
        assertEquals(saved.sourceBookId, original.first().sourceBookId)
    }

    @Test fun queuedReleaseKeepsItsIdAndDistinctRecordingsRemainSeparate() {
        val queued = abb.copy(acquisitionUri = "magnet:release")
        assertEquals(queued.id, libraryIdentityPresentation(listOf(saved, queued)).single().id)
        val audioSaved = saved.copy(tracks = listOf(AudioTrack("audible", "recording")))
        assertEquals(2, libraryIdentityPresentation(listOf(audioSaved, queued)).size)
        assertNull(matchingSavedDownloadBook(listOf(saved, saved.copy(id = "second")), abb))
    }

    @Test fun bundlesAndKnownAbridgementStaySeparate() {
        assertFalse(sameSavedDownloadWork(saved.copy(title = "Collection Omnibus"), abb.copy(title = "Collection Omnibus")))
        assertFalse(sameSavedDownloadWork(saved.copy(title = "Level One God 2 (Abridged)"), abb.copy(title = "Level One God 2 (Unabridged)")))
    }

    @Test fun seriesDecorationsMatchButConflictingVolumesAndNarratorsDoNot() {
        val audible = saved.copy(title = "All These Worlds: Bobiverse, Book 3", author = "Dennis E. Taylor", series = "Bobiverse #3")
        val release = abb.copy(title = "All These Worlds", author = audible.author, series = audible.series)
        assertTrue(sameSavedDownloadWork(audible, release))
        assertTrue(sameSavedDownloadWork(audible.copy(series = null), release.copy(series = null)))
        assertFalse(sameSavedDownloadWork(audible, release.copy(series = "Bobiverse #2")))
        assertFalse(sameSavedDownloadWork(audible.copy(narrator = "Ray Porter"), release.copy(narrator = "Other Voice")))
        assertEquals(3, libraryIdentityPresentation(listOf(audible, release, release.copy(id = "other"))).size)
    }
}
