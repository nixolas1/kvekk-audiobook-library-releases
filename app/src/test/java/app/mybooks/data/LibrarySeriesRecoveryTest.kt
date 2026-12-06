package app.mybooks.data

import org.junit.Assert.*
import org.junit.Test

class LibrarySeriesRecoveryTest {
    private val known = Book(id = "source", title = "Saga: Volume 9", author = "A Writer", series = "Saga #9")
    private val local = Book(id = "local", title = "Volume 9 Saga", author = "A Writer", positionMs = 456,
        tracks = listOf(AudioTrack("content://original", "Audio")))

    @Test fun explicitPrefixAndSuffixUseExistingNumberedRecordingWithoutChangingOriginals() {
        for (title in listOf("Volume 9 Saga", "Saga: Book 9", "Saga, Volume 9")) {
            val original = local.copy(title = title)
            val recovered = resolveLibrarySeries(listOf(original, known)).first()
            assertEquals(original.copy(series = "Saga #9"), recovered)
            assertNull(original.series)
        }
    }

    @Test fun missingOrConflictingEvidenceNeverInventsSeries() {
        for (other in listOf(known.copy(author = "Other Writer"), known.copy(series = "Saga #8"), known.copy(series = null)))
            assertEquals(local, resolveLibrarySeries(listOf(local, other)).first())
        for (title in listOf("Saga", "Volume 9 Saga: A Novel", "Saga 9")) {
            val original = local.copy(title = title)
            assertEquals(original, resolveLibrarySeries(listOf(original, known)).first())
        }
        val unknown = local.copy(author = "Unknown author")
        assertEquals(unknown, resolveLibrarySeries(listOf(unknown, known.copy(author = "Unknown author"))).first())
        // A numbered-range series is not the same unambiguous membership as an individual volume.
        assertEquals(local, resolveLibrarySeries(listOf(local, known.copy(series = "Saga #9-10"))).first())
        assertEquals(local, resolveLibrarySeries(listOf(local, known, known.copy(series = "Saga #09"))).first())
        val assigned = local.copy(series = "Chosen series #1")
        assertEquals(assigned, resolveLibrarySeries(listOf(assigned, known)).first())
    }

    @Test fun restoreOnlyFillsMissingSeriesOnExactIdentity() {
        assertEquals("Saga #9", backupSeriesRepair(local, local.copy(series = "Saga #9")))
        assertNull(backupSeriesRepair(local, known))
        assertNull(backupSeriesRepair(local.copy(series = "Chosen"), local.copy(series = "Saga #9")))
        val sourceLocal = local.copy(sourceId = "provider", sourceBookId = "recording")
        assertEquals("Saga #9", backupSeriesRepair(sourceLocal, known.copy(sourceId = "provider", sourceBookId = "recording")))
        assertNull(backupSeriesRepair(sourceLocal, known.copy(sourceId = "other", sourceBookId = "recording")))
    }

    @Test fun refreshCannotEraseKnownSeriesWithOmittedOrBlankMetadata() {
        for (series in listOf(null, "", "  "))
            assertEquals(known.series, mergeBookMetadata(known, known.copy(series = series)).series)
        assertEquals("Corrected #9", mergeBookMetadata(known, known.copy(series = "Corrected #9")).series)
    }
}
