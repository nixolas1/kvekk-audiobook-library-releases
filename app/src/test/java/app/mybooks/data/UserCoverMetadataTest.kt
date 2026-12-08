package app.mybooks.data

import org.junit.Assert.*
import org.junit.Test

class UserCoverMetadataTest {
    @Test fun refreshKeepsUserCoverAndListeningIdentityWhileUpdatingMetadata() {
        val local = Book(id = "local", title = "Old", coverUrl = "file:///private/covers/user-cover-123.image", positionMs = 4200,
            tracks = listOf(AudioTrack("content://audio", "Chapter")))
        val merged = mergeBookMetadata(local, Book(title = "Refreshed", coverUrl = "https://source/cover"))
        assertEquals(local.coverUrl, merged.coverUrl)
        assertEquals("Refreshed", merged.title)
        assertEquals(local.id, merged.id)
        assertEquals(local.tracks, merged.tracks)
        assertEquals(local.positionMs, merged.positionMs)
    }
    @Test fun sourceCoverStillRefreshesNormally() {
        assertEquals("https://new", mergeBookMetadata(Book(title = "Local", coverUrl = "https://old"), Book(title = "Remote", coverUrl = "https://new")).coverUrl)
    }
    @Test fun portableBackupOmitsDeviceCoversButKeepsPublicArtwork() {
        for (url in listOf("file:///private/covers/user-cover-123.image", "content://picker/image", "https://public/cover")) {
            val book = Book(title = "Private", coverUrl = url, positionMs = 4200)
            assertNull(BackupCodec.portableBook(book).coverUrl)
            assertEquals(4200L, BackupCodec.portableBook(book).positionMs)
        }
        assertEquals("https://covers.example.org/cover.jpg", BackupCodec.portableBook(Book(title = "Public", coverUrl = "https://covers.example.org/cover.jpg")).coverUrl)
    }
}
