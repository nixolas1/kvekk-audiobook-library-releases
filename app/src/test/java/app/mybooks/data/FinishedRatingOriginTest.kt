package app.mybooks.data

import app.mybooks.sources.CatalogBook
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class FinishedRatingOriginTest {
    private val candidate = CatalogBook("audible", "a", "Title", "Author")
    private val added = Book(id = "rating-only", title = "Title", author = "Author", finished = true)
    private val feedback = DiscoveryFeedback("work", Json.encodeToString(candidate), "liked", 1)

    @Test fun provenanceRoundTripsWithMinimalFieldsAndSharedCatalogDecoder() {
        val original = added.copy(tracks = listOf(AudioTrack("content://private-folder/audio", "Audio")), acquisitionUri = "private-source-token")
        val origin = RatingOrigin(listOf(ratingRecordOrigin(original.copy(finished = false), original)))
        val stored = withRatingOrigin(feedback, origin)
        assertEquals(candidate, ratingCatalog(stored))
        assertEquals(origin, ratingOrigin(stored))
        assertFalse(stored.bookJson.contains("private-folder"))
        assertFalse(stored.bookJson.contains("private-source-token"))
        assertNull(ratingOrigin(withoutRatingOrigin(stored)))
        assertEquals(candidate, ratingCatalog(withoutRatingOrigin(stored)))
        val portable = portableRatingFeedback(newRatingEvent(stored))
        assertFalse(portable.bookJson.contains("_kvekk"))
        assertEquals(candidate, ratingCatalog(portable))
    }
    @Test fun onlyPristineUnretainedRatingAdditionsCanBeRemoved() {
        val origin = ratingRecordOrigin(null, added)
        assertTrue(ratingAdditionIsPristine(origin, added))
        assertFalse(ratingAdditionIsPristine(origin.copy(retainMembership = true), added))
        assertFalse(ratingAdditionIsPristine(origin, added.copy(title = "User edit")))
        assertFalse(ratingAdditionIsPristine(origin, added.copy(tracks = listOf(AudioTrack("content://audio", "Audio")))))
        assertFalse(ratingAdditionIsPristine(ratingRecordOrigin(added.copy(finished = false), added), added))
    }
    @Test fun completionRestorationHonorsOriginalFinishedAndLaterPlaybackOrManualFinish() {
        val unfinished = ratingRecordOrigin(added.copy(finished = false), added)
        assertEquals(false, ratingRestoredFlag(unfinished, added))
        assertEquals(true, ratingRestoredFlag(ratingRecordOrigin(added, added), added))
        assertNull(ratingRestoredFlag(unfinished, added.copy(lastPlayedAt = 20)))
        assertNull(ratingRestoredFlag(unfinished.copy(ownsCompletion = false), added))
        assertNull(ratingOrigin(feedback))
    }
    @Test fun readingLegacyFeedbackDropsActionsWithoutChangingOwnershipOrigin() {
        val legacy = candidate.copy(audioUrl = "https://audio.example.org/file", audioKind = "http",
            sourceUrl = "https://source.example.org/book", preview = app.mybooks.sources.AudioPreview("audible", "a", "https://audio.example.org/sample"))
        val origin = RatingOrigin(listOf(ratingRecordOrigin(null, added)))
        val stored = withRatingOrigin(feedback.copy(bookJson = Json.encodeToString(legacy)), origin)
        val read = ratingCatalog(stored)
        assertNull(read.audioUrl); assertNull(read.audioKind); assertNull(read.sourceUrl); assertNull(read.preview)
        assertEquals(origin, ratingOrigin(stored))
        assertEquals(legacy.title, read.title)
    }
}
