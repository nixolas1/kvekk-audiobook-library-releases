package app.mybooks.sources.kobo

import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import org.junit.Assert.*
import org.junit.Test

class KoboMetadataStoreTest {
    @Test fun legacyDownloadedTracksReceiveReadableTitlesWithoutChangingAudioOrOrder() {
        val tracks = listOf(AudioTrack("content://fixture/one", "001-00001.mp3", 1000, true, sizeBytes = 500),
            AudioTrack("content://fixture/two", "002-00002.mp3", 2000, true, sizeBytes = 800))
        val named = repairKoboTrackNames(tracks, listOf("Opening", "The café"))
        assertEquals(listOf("Opening", "The café"), named.map { it.name })
        assertEquals(tracks, named.mapIndexed { index, track -> track.copy(name = tracks[index].name) })
        assertEquals(listOf("Chapter 1", "Chapter 2"), repairKoboTrackNames(tracks, null).map { it.name })
    }

    @Test fun actualSpacedQueueNamesAndNewNamedFilesRepairWithoutNetwork() {
        val names = listOf("001 - 00001.mp3", "002 - 00002", "003 - Chapter3.mp3", "004 - Opening scene.mp3")
        val tracks = names.mapIndexed { index, name -> AudioTrack("content://fixture/$index", name) }
        assertEquals(listOf("Chapter 1", "Chapter 2", "Chapter 3", "Opening scene"), repairKoboTrackNames(tracks, null).map { it.name })
        assertEquals("Chapter 1", repairKoboTrackNames(listOf(AudioTrack("content://fixture/one", "00001.mp3")), null).single().name)
    }

    @Test fun fallbackDoesNotOverwriteUserTitlesAndNeverMapsMismatchedManifest() {
        val tracks = listOf(AudioTrack("file:///one", "My introduction"), AudioTrack("file:///two", "002-00002.mp3"))
        assertEquals(listOf("My introduction", "Chapter 2"), repairKoboTrackNames(tracks, listOf("Only one")).map { it.name })
        assertEquals("My introduction", repairKoboTrackNames(tracks, listOf("Provider first", "Provider second")).first().name)
    }

    @Test fun providerCoverNeverReplacesChosenOrImportedLocalCover() {
        assertFalse(mayUseKoboCover("file:///covers/user-cover-fixture.image", "https://cdn.kobo.com/image"))
        assertFalse(mayUseKoboCover("content://fixture/chosen-cover", "https://cdn.kobo.com/image"))
        assertTrue(mayUseKoboCover(null, "https://cdn.kobo.com/image"))
        assertTrue(mayUseKoboCover("file:///covers/provider-kobo-fixture.image", "https://cdn.kobo.com/image"))
    }

    @Test fun repairRequiresKoboRecordingProvenance() {
        assertNull(koboMetadataRevision(Book(title = "Same title", sourceId = "org.openlibrary.metadata", sourceBookId = "other")))
        assertEquals("owned-revision", koboMetadataRevision(Book(title = "Same title", sourceId = "kobo", sourceBookId = "owned-revision")))
    }
}
