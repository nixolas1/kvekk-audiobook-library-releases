package app.mybooks.sources

import app.mybooks.data.Book
import app.mybooks.data.Follow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class PersonalDiscoveryTest {
    private fun book(n: Int, series: String = "Voyages", author: String = "Ada") = CatalogBook("test", "$n", "Journey $n", author, series = "$series #$n")
    private fun saved(b: CatalogBook, finished: Boolean = false) = Book(title = b.title, author = b.author, series = b.series, finished = finished)

    @Test fun storedAudibleNullSubtitleIsHiddenWithoutChangingOtherTitles() {
        val dirty = Book(title = "Portal to Nova Roma: Empire: null", sourceId = "audible")
        assertEquals("Portal to Nova Roma: Empire", dirty.discoveryBook().title)
        assertEquals("Portal to Nova Roma: Empire", dirty.copy(sourceId = "audible.owned").discoveryBook().title)
        assertEquals(dirty.title, dirty.copy(sourceId = "local").discoveryBook().title)
        for (title in listOf("Null", "The Null", "Story: Null", "Story: nullable", "Null: A Novel")) {
            assertEquals(title, dirty.copy(title = title).discoveryBook().title)
        }
    }

    @Test fun legacyFollowsBecomeOneBrowsableSeriesWithoutDroppingTheDisplayName() {
        val targets = discoveryFollows(listOf(Follow("series", "The Culture #3"), Follow("series", "Culture #4")))
        assertEquals(1, targets.size)
        assertEquals("The Culture", targets.single().name)
        assertTrue(matchesDiscoveryTarget(book(2, "Culture"), targets.single()))
    }

    @Test fun nextUnreadFillsGapsInOwnershipAndSeparatesExtras() {
        val candidates = listOf(book(1), book(2), book(3), book(0).copy(title = "Stories"), book(4).copy(title = "Collected stories"), book(5).copy(series = "Voyages #1–3"))
        val result = seriesReadingList(groupCatalog(candidates), listOf(saved(book(1), true), saved(book(3))))
        assertEquals("Journey 2", result.next?.book?.title)
        assertEquals(3, result.extras.size)
        assertEquals(listOf("Journey 1", "Journey 2", "Journey 3"), result.numbered.map { it.book.title })
    }

    @Test fun missingOrDuplicatePositionPreventsInventingNextBook() {
        assertNull(seriesReadingList(groupCatalog(listOf(book(1), book(3))), listOf(saved(book(1), true))).next)
        assertNull(seriesReadingList(groupCatalog(listOf(book(1), book(1).copy(id = "other", title = "Different first"))), emptyList()).next)
        assertNull(seriesReadingList(groupCatalog(listOf(book(1), book(2, author = "Different author"))), emptyList()).next)
    }

    @Test fun ownershipIsNotAClaimThatABookWasLiked() {
        val pick = PersonalDiscovery.rank(listOf(book(2)), listOf(saved(book(1), true)), emptyList(), emptyList()).single()
        assertEquals("An author in your library", pick.reason)
        assertFalse(pick.reason.contains("liked"))
        val finished = Feedback(book(1).toProfile(), FeedbackKind.FINISHED)
        assertTrue(LocalRecommender.recommend(listOf(book(2).toProfile()), listOf(finished)).isEmpty())
    }

    @Test fun hiddenWorksStayHiddenAcrossSourcesAndAnnotationVariants() {
        val hidden = book(2)
        val variant = hidden.copy(sourceId = "other", id = "different", title = "Journey 2 (Unabridged)")
        assertTrue(PersonalDiscovery.rank(listOf(variant), emptyList(), listOf(Follow("author", "Ada")), listOf(Taste(hidden, "hidden"))).isEmpty())
    }

    @Test fun descriptionsFindNewAuthorsAndLimitSeriesRepetition() {
        val seed = book(1).copy(description = "A spaceship crew explores distant planets and rescues stranded colonists.")
        val related = book(1, "Rescue", "Bea").copy(title = "The rescue", description = "A spaceship crew rescues stranded colonists on distant planets.")
        val unrelated = book(1, "Kitchen", "Cleo").copy(title = "Baking bread", description = "Recipes for sourdough and delicious homemade pastry.")
        val picks = PersonalDiscovery.rank(listOf(related, related.copy(id = "2", title = "Another rescue", series = "Rescue #2"), unrelated), emptyList(), emptyList(), emptyList(), seed)
        assertEquals(1, picks.size)
        assertTrue(picks.single().reason.startsWith("Related to"))
        assertEquals(listOf("Science fiction"), PersonalDiscovery.topics(listOf(seed)))
    }

    @Test fun correctingADislikeReplacesTheOldPreference() {
        val b = book(1).toProfile()
        val result = LocalRecommender.recommend(listOf(book(2).toProfile()), listOf(Feedback(b, FeedbackKind.DISLIKED), Feedback(b, FeedbackKind.LIKED)))
        assertTrue(result.single().score > 0)
    }

    @Test fun newAudioIncludesFollowedAndListenedAuthorsButNotMerelySavedAuthors() {
        val today = LocalDate.of(2026, 10, 17)
        fun release(id: Int, author: String, date: String, source: String = "audible") = book(id, author = author).copy(sourceId = source, series = null, releaseDate = date)
        val heard = Book(title = "Heard", author = "Listened Author", lastPlayedAt = 10)
        val savedOnly = Book(title = "Maybe later", author = "Saved Author")
        val results = PersonalDiscovery.releases(listOf(
            release(1, "Followed Author", "2026-12-01"), release(2, "Listened Author", "2026-10-01"),
            release(3, "Saved Author", "2026-12-01"), release(4, "Followed Author", "2020-01-01"),
            release(5, "Followed Author", "2027-01-01", AudiobookDbSource.ID)),
            listOf(heard, savedOnly), listOf(Follow("author", "Followed Author")), today)
        assertEquals(listOf("Journey 1", "Journey 2"), results.map { it.group.book.title })
        assertEquals("Expected 2026-12-01", results.first().reason)
        assertTrue(PersonalDiscovery.targets(listOf(heard, savedOnly), emptyList(), emptyList()).any { it.kind == "releases" && discoveryName(it.name) == "listened author" })
        assertFalse(PersonalDiscovery.targets(listOf(heard, savedOnly), emptyList(), emptyList()).any { it.kind == "releases" && discoveryName(it.name) == "saved author" })
    }

    @Test fun nextInSeriesCanBeOldAndCanContinueAfterAnImportedLaterVolume() {
        val sixth = book(6).copy(releaseDate = "2008-01-01")
        val seventh = book(7).copy(releaseDate = "2010-01-01")
        val result = seriesReadingList(groupCatalog(listOf(sixth, seventh)), listOf(saved(sixth, true)))
        assertEquals("Journey 7", result.next?.book?.title)
    }

    @Test fun readEditionWinsOverAnUnreadDuplicateRegardlessOfLibraryOrder() {
        val first = book(1)
        val read = saved(first, true)
        val unreadEdition = saved(first.copy(sourceId = "other"))
        for (library in listOf(listOf(read, unreadEdition), listOf(unreadEdition, read))) {
            assertEquals("Journey 2", seriesReadingList(groupCatalog(listOf(first, book(2))), library).next?.book?.title)
            assertTrue(PersonalDiscovery.rank(listOf(first.copy(sourceId = "another", title = "Journey 1 (Unabridged)")),
                library, listOf(Follow("author", "Ada")), emptyList()).isEmpty())
            assertTrue(PersonalDiscovery.releases(listOf(first.copy(sourceId = "audible", releaseDate = "2026-10-29")),
                library, listOf(Follow("author", "Ada")), LocalDate.of(2026, 10, 29)).isEmpty())
        }
    }

    @Test fun metadataDoesNotTransferPrintDatesOrNarratorIntoAudioFacts() {
        val parsed = DiscoveryMetadata.parseBook(Json.parseToJsonElement("""{
            "id":"abc", "title":"Example", "originallyPublishedAt":"2020-01-01", "duration":99,
            "people":[{"role":{"name":"Author"},"person":{"name":"Ada"}},{"role":{"name":"Narrator"},"person":{"name":"Voice"}}],
            "series":[{"ordinal":"2","position":{"label":"1–3"},"series":{"title":"Voyages"}}]
        }""").jsonObject)!!
        assertEquals("Ada", parsed.author)
        assertEquals("Voyages #1–3", parsed.series)
        assertNull(parsed.releaseDate); assertNull(parsed.narrator); assertEquals(0L, parsed.durationMs)
    }
}
