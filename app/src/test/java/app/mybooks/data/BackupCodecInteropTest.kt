package app.mybooks.data

import app.mybooks.playback.SoundSettings
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Deterministic fixture producer; the optional reverse check never requires an iOS runtime. */
class BackupCodecInteropTest {
    private fun fixture(): LibraryBackup = LibraryBackup(
        createdAt = 1_792_699_200_000,
        books = listOf(BackupCodec.portableBook(Book(
            id = "android-golden-book", title = "Android Golden Book", author = "Fixture Author",
            description = "Portable metadata from the production Android codec.", coverUrl = "https://example.org/cover.jpg",
            sourceId = "librivox", sourceBookId = "recording-42", series = "Fixture Series",
            tracks = listOf(AudioTrack("content://original/one", "01.wav", 120_000, true, false, 1_024),
                AudioTrack("content://original/two", "02.wav", 180_000, true, false, 2_048)),
            trackIndex = 1, positionMs = 47_000, finished = false, addedAt = 1_790_000_000_000,
            lastPlayedAt = 1_792_000_000_000, acquisitionId = "private-job", acquisitionUri = "https://private/?token=secret",
            acquisitionKind = "HTTP", durationMs = 300_000, sizeBytes = 3_072,
            releaseDate = "2026-09-01", narrator = "Fixture Narrator"
        ))),
        follows = listOf(Follow("author", "Fixture Author"), Follow("series", "Fixture Series")),
        feedback = listOf(DiscoveryFeedback("fixture-work", """{"title":"Other Book","author":"Other Author"}""", "dismissed", 1_792_000_000_000)),
        bookmarks = listOf(Bookmark("android-mark", "android-golden-book", "A remembered moment", "Keep this note", 1, 45_000, 1_792_000_000_000)),
        settings = ListeningSettings(playbackSpeed = 1.25f, sleepMinutes = 45, hideNowPlayingMetadata = true),
        sound = SoundSettings(enabled = true, gainsDb = listOf(-2f, 1f, 3f, 0f, -1f), pitchSemitones = 1f, balance = -.25f),
        rewindSeconds = 10, unmeteredOnly = true,
    )

    @Test fun producePortableAndroidV1Fixture() {
        val backup = fixture()
        val encoded = BackupCodec.encode(backup)
        assertEquals(backup, BackupCodec.decode(encoded))
        assertFalse(encoded.contains("private-job"))
        assertFalse(encoded.contains("content://original"))
        val output = File(System.getenv("MYAUDIOBOOKS_ANDROID_BACKUP_FIXTURE")
            ?: "/tmp/myaudiobooks-ios-batch1/android-backup-v1.json")
        output.parentFile.mkdirs()
        output.writeText(encoded)
    }

    @Test fun artworkGradientPreferenceRestoresAndOlderBackupsKeepDefault() {
        val backup = fixture()
        val encoded = BackupCodec.encode(backup.copy(settings = backup.settings.copy(playerArtworkGradient = false)))
        assertFalse(BackupCodec.decode(encoded).settings.playerArtworkGradient)
        val oldBackup = encoded.replace(",\"playerArtworkGradient\":false", "")
            .replace("\"playerArtworkGradient\":false,", "")
        assertFalse(oldBackup.contains("playerArtworkGradient"))
        assertTrue(BackupCodec.decode(oldBackup).settings.playerArtworkGradient)
    }

    @Test fun decodeSwiftExportWhenExplicitlyRequested() {
        val path = System.getProperty("myaudiobooks.swiftBackup") ?: System.getenv("MYAUDIOBOOKS_SWIFT_BACKUP_FIXTURE") ?: return
        val restored = BackupCodec.decode(File(path).readText())
        val book = restored.books.single { it.id == "android-golden-book" }
        val expected = fixture().books.single()
        assertEquals(expected, book)
        assertEquals(fixture().follows.toSet(), restored.follows.toSet())
        assertEquals(fixture().bookmarks, restored.bookmarks)
        assertEquals(fixture().feedback, restored.feedback)
        assertEquals(1.25f, restored.settings.playbackSpeed)
        assertEquals(fixture().sound, restored.sound)
        assertTrue(restored.unmeteredOnly)
    }
}
