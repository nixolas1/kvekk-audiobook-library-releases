package app.mybooks.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailOfferMatchingTest {
    private val wells = "Martha Wells"
    private fun book(title: String, author: String = wells, series: String? = null, source: String = "s", id: String = title) =
        CatalogBook(source, id, title, author, series = series)

    private val seed = book("Fugitive Telemetry", series = "Murderbot Diaries #6", source = "seed")
    private val abb = listOf(
        "Fugitive Telemetry - The Murderbot Diaries 6",
        "Murderbot Diaries Book 6: Fugitive Telemetry",
        "Murderbot Diaries #06 - Fugitive Telemetry",
    ).map { book(it, source = "abb") }

    private fun symmetric(a: CatalogBook, b: CatalogBook, expected: Boolean) {
        assertEquals(expected, sameDetailWork(a, b))
        assertEquals(expected, sameDetailWork(b, a))
    }

    @Test fun searchKeepsNumberedTitleWhenSubtitleIsOnlyAGenrePromise() {
        val base = CatalogBook("audible", "one", "1% Lifesteal, Volume 4: A LitRPG Adventure", "Author", series = "1% Lifesteal #4")
        assertEquals("1% Lifesteal, Volume 4", detailSearchTitle(base))
        assertEquals("1% Lifesteal, Volume 4", detailSearchTitle(base.copy(title = "1% Lifesteal, Volume 4: A Shapeshifter LitRPG")))
        assertEquals("Fugitive Telemetry", detailSearchTitle(base.copy(title = "Murderbot Diaries Book 6: Fugitive Telemetry", series = "Murderbot Diaries #6")))
    }

    @Test fun seriesEditionsPreservePositionsLanguagesAndRecordingFacts() {
        val first = CatalogBook("audible", "one", "Erstes Buch", "Author", series = "Series #1", language = "de", durationMs = 100)
        val second = first.copy(id = "two", title = "Book two", series = "Series #2", language = "en", durationMs = 200)
        val better = first.copy(id = "one-new", coverUrl = "https://covers.example/one.jpg", narrator = "Narrator", releaseDate = "2026-01-01", durationMs = 300)
        val grouped = groupSeriesEditions(listOf(second, first, better, first))
        assertEquals(listOf(1.0, 2.0), grouped.map { it.position })
        assertEquals(2, grouped.first().editions.size)
        assertEquals("one-new", grouped.first().preferred.id)
        assertEquals("de", grouped.first().preferred.language)
        assertEquals(100L, grouped.first().editions.last().durationMs)
        assertEquals(300L, grouped.first().preferred.durationMs)
    }

    @Test fun actualAbbTitlesMatchSeed() = abb.forEach { symmetric(seed, it, true) }

    @Test fun abbTitlesMatchSeedWithoutSeriesPosition() {
        val bare = book("Fugitive Telemetry", series = "Murderbot Diaries", source = "seed")
        abb.forEach { symmetric(bare, it, true) }
    }

    @Test fun abbTitlesMatchEachOther() {
        symmetric(abb[0], abb[1], false) // no series metadata on either: unknown series, not decoded
        val withSeries = abb.map { it.copy(series = "The Murderbot Diaries") }
        symmetric(withSeries[0], withSeries[2], true)
    }

    @Test fun plainLibbyMatchesSeedAndDecoratedOffers() {
        val libby = book("Fugitive Telemetry", series = "The Murderbot Diaries", source = "libby")
        symmetric(seed, libby, true)
        abb.forEach { symmetric(libby, it, true) }
    }

    @Test fun goodreadsBracketSeedMatches() {
        val gr = book("Fugitive Telemetry (The Murderbot Diaries, #6)", source = "gr")
        abb.forEach { symmetric(gr, it, true) }
        symmetric(gr, book("Fugitive Telemetry", series = "The Murderbot Diaries"), true)
        assertEquals("Fugitive Telemetry", detailSearchTitle(gr))
    }

    @Test fun exactKeyStillMatchesAndKeepsAnnotationHandling() {
        symmetric(seed, book("The Fugitive Telemetry (Unabridged)", source = "x"), true)
    }

    @Test fun conflictingVolumesRejected() {
        symmetric(book("Fugitive Telemetry", series = "Murderbot Diaries #5"), abb[0], false)
        symmetric(seed, book("Fugitive Telemetry - The Murderbot Diaries 5"), false)
        symmetric(seed, book("Murderbot Diaries Book 5: Fugitive Telemetry"), false)
        symmetric(book("Fugitive Telemetry (The Murderbot Diaries, #5)"), abb[2], false)
        // Plain same-title offers with conflicting metadata positions hit the exact-key path; the caller rejects those.
    }

    @Test fun differentTitleOrSeriesRejected() {
        symmetric(seed, book("Rogue Protocol - The Murderbot Diaries 3"), false)
        symmetric(seed, book("Murderbot Diaries Book 6: Network Effect"), false)
        symmetric(seed, book("Fugitive Telemetry - Other Saga 6"), false)
        symmetric(seed, book("Fugitive Telemetry Returns"), false)
    }

    @Test fun bundlesAndRangesRejected() {
        listOf(
            "Fugitive Telemetry - The Murderbot Diaries 6 Omnibus",
            "Murderbot Diaries Books 1-6: Fugitive Telemetry",
            "Murderbot Diaries Collection: Fugitive Telemetry",
            "Fugitive Telemetry - The Murderbot Diaries 5-6",
            "Murderbot Diaries #5-6 - Fugitive Telemetry",
            "Fugitive Telemetry (The Murderbot Diaries Box Set, #6)",
            "The Murderbot Diaries Complete Series: Fugitive Telemetry",
        ).forEach { symmetric(seed, book(it), false) }
    }

    @Test fun unknownOrDifferentAuthorRejected() {
        symmetric(seed, book("Fugitive Telemetry - The Murderbot Diaries 6", author = "Unknown Author"), false)
        symmetric(seed, book("Fugitive Telemetry - The Murderbot Diaries 6", author = ""), false)
        symmetric(seed, book("Fugitive Telemetry - The Murderbot Diaries 6", author = "Someone Else"), false)
        symmetric(book("Fugitive Telemetry", author = "Unknown Author", series = "Murderbot Diaries #6"), abb[0], false)
    }

    @Test fun sameSourceAndIdWithUnknownAuthorStaysExact() {
        val a = book("X", author = "", source = "s", id = "1")
        assertTrue(sameDetailWork(a, a.copy()))
    }

    @Test fun partialContributorCreditsMatchButOverlappingOrUnknownCreditsDoNot() {
        val multiple = book("The Maelstrom", "Always RollsAOne, Erick Thiemke", "World Sphere #3")
        symmetric(multiple, book("The Maelstrom", "AlwaysRollsAOne"), true)
        symmetric(multiple, book("The Maelstrom - World Sphere 3", "AlwaysRollsAOne"), true)
        symmetric(multiple, book("The Maelstrom", "Always RollsAOne, Someone Else"), false)
        symmetric(multiple, book("The Maelstrom Omnibus", "AlwaysRollsAOne"), false)
        symmetric(multiple, book("The Maelstrom", "Unknown author"), false)
        symmetric(book("Same Title", "Various Authors, Person"), book("Same Title", "Various Authors"), false)
        symmetric(multiple, book("The Maelstrom", "AlwaysRollsAOne", "Other Series #3"), false)
    }

    @Test fun numberedTitlesMatchExplicitBookLabelsWithoutMatchingUnnumberedOrOtherVolumes() {
        val seed = book("Reborn as a Demonic Tree 7", "Xkarnation")
        listOf("Reborn as a Demonic Tree, Book 7 (Unabridged)", "Reborn as a Demonic Tree, Book 7", "Reborn as a Demonic Tree #7", "Reborn as a Demonic Tree Volume 07").forEach {
            symmetric(seed, book(it, "XKarnation"), true)
        }
        listOf("Reborn as a Demonic Tree", "Reborn as a Demonic Tree, Book 6",
            "Reborn as a Demonic Tree; An Isekai LitRPG Adventure", "Reborn as a Demonic Tree, Books 1-7").forEach {
            symmetric(seed, book(it, "Xkarnation"), false)
        }
        symmetric(seed, book("Reborn as a Demonic Tree, Book 7", "Other Author"), false)
        symmetric(seed.copy(series = "Reborn as a Demonic Tree #6"), book("Reborn as a Demonic Tree, Book 7", "Xkarnation"), false)
        assertEquals(seed.title, detailSearchTitle(seed)) // preserve the number in provider queries
    }

    @Test fun godokMatchesAbbSeriesOnlyTitleAndCorroboratedContributorTypo() {
        val seed = book("Adventures in Godok", "Always RollsAOne, Erick Thiemke", "A Soldier’s Life #6", source = "audible")
        val decorated = book("Adventures in Godok (A Soldier’s Life #6)", "Erik Thiemke", source = "audiobookbay")
        val seriesOnly = book("A Soldier’s Life Book 6", "Always RollsAOne, Erick Thiemke", source = "audiobookbay")
        symmetric(seed, decorated, true)
        symmetric(seed, seriesOnly, true)
        symmetric(seed.copy(series = null), decorated, false) // typo without independent series evidence
        symmetric(seed.copy(series = null), seriesOnly, false)
        symmetric(seed, decorated.copy(sourceId = "other"), false)
        symmetric(seed, decorated.copy(author = "Eric Someone"), false)
        symmetric(seed, decorated.copy(title = "Other Adventure (A Soldier’s Life #6)"), false)
        symmetric(seed, decorated.copy(title = "Adventures in Godok (A Soldier’s Life #5)"), false)
        symmetric(seed, seriesOnly.copy(title = "A Soldier’s Life Book 5"), false)
        symmetric(seed, seriesOnly.copy(author = "Erik Thiemke"), false) // don't relax both title and author
        symmetric(seed, seriesOnly.copy(title = "Other Series Book 6"), false)
        symmetric(seed, seriesOnly.copy(title = "A Soldier’s Life Books 1-6"), false)
        assertEquals(seriesOnly.title, detailSearchTitle(seriesOnly.copy(series = seed.series)))
    }

    @Test fun unnumberedFirstBookMatchesExplicitBookOneButNotLaterVolumes() {
        val seed = book("The Legend of William Oh", "Macronomicon")
        val first = book("The Legend of William Oh Book 1", "Macronomicon", source = "audiobookbay")
        symmetric(seed, first, true)
        symmetric(seed.copy(series = "The Legend of William Oh #1"), first, true)
        symmetric(seed, first.copy(title = "The Legend of William Oh Book 1 (Unabridged)"), true)
        symmetric(seed.copy(series = "The Legend of William Oh #2"), first, false)
        symmetric(seed, first.copy(title = "The Legend of William Oh Book 2"), false)
        symmetric(seed, first.copy(title = "The City of Akul The Legend of William Oh, Book 2"), false)
        symmetric(seed, first.copy(title = "The Legend of William Oh 1"), false) // require explicit Book/Volume/#
        symmetric(seed, first.copy(author = "Someone Else"), false)
        symmetric(seed, first.copy(author = "Unknown author"), false)
        symmetric(seed, first.copy(title = "The Legend of William Oh Books 1-2"), false)
    }

    @Test fun romanVolumeAndRepeatedAbbSeriesLabelMatchOnlyWhenNumbersAgree() {
        val seed = book("Player Reached the Top: LitRPG Series, Book XI", "Rick Scar")
        val abb = book("Player Reached the Top: LitRPG Series, Book XI Player Reached the Top, Book 11", "Rick Scar", source = "audiobookbay")
        symmetric(seed, abb, true)
        symmetric(seed.copy(title = "Player Reached the Top: LitRPG Series, Book 11"), abb, true)
        symmetric(seed, abb.copy(title = abb.title.replace("Book 11", "Book 12")), false)
        symmetric(seed.copy(title = seed.title.replace("XI", "X")), abb, false)
        symmetric(seed, abb.copy(author = "Other Author"), false)
        symmetric(seed, book("Entire Audiobooks Collection", "Various", source = "audiobookbay"), false)
        symmetric(book("Some Novel Book IV", "Writer"), book("Some Novel Book 4", "Writer"), true)
        symmetric(book("Title (Saga Book IV)", "Writer"), book("Saga Book 4: Title", "Writer"), true)
        symmetric(book("Some Novel Book IIII", "Writer"), book("Some Novel Book 4", "Writer"), false)
    }

    @Test fun appendedVolumeMatchesBareTitleWhenItsMetadataConfirmsTheVolume() {
        val seed = book("Syl: Diffusion", "Lunadea", "Syl #3")
        val abb = book("Syl: Diffusion, Book 3", "Lunadea", source = "audiobookbay")
        symmetric(seed, abb, true)
        symmetric(seed, abb.copy(title = "Syl: Diffusion, Book III"), true)
        symmetric(seed.copy(series = null), abb, false)
        symmetric(seed.copy(series = "Syl #2"), abb, false)
        symmetric(seed, abb.copy(title = "Syl: Diffusion, Book 2"), false)
        symmetric(seed, abb.copy(title = "Syl: Diffusion, Books 1-3"), false)
        symmetric(seed, abb.copy(author = "Other Author"), false)
        symmetric(seed, abb.copy(title = "Syl: Different Story, Book 3"), false)
        symmetric(seed, abb.copy(series = "Other Series #3"), false)
    }

    @Test fun colonSeriesSubtitleMatchesOnlyKnownSeriesAndVolume() {
        val seed = book("New Freedoms", "Shawn Wilson", "Ultimate Level 1 #5")
        val abb = book("New Freedoms: Ultimate Level 1, Book 5", "Shawn Wilson", source = "audiobookbay")
        symmetric(seed, abb, true)
        symmetric(seed.copy(series = null), abb, false)
        symmetric(seed, abb.copy(title = "New Freedoms: Ultimate Level 1, Book 4"), false)
        symmetric(seed, abb.copy(title = "New Freedoms: Other Series, Book 5"), false)
        symmetric(seed, abb.copy(author = "Other Writer"), false)
    }

    @Test fun finalBookNoteAndStrayBracketDoNotHideTopHat() {
        val seed = book("Top Hat", "Luke Chmilenko, G. D. Penman", "Hat Trick #3")
        val abb = book("Top Hat - Hat Trick, Book 3 [The final book] [", "Luke Chmilenko, G. D. Penman", source = "audiobookbay")
        symmetric(seed, abb, true)
        symmetric(seed, abb.copy(title = "Top Hat - Hat Trick, Book 3 [The final book]"), true)
        symmetric(seed, abb.copy(title = "Top Hat - Hat Trick, Book 2 [The final book] ["), false)
        symmetric(seed, abb.copy(title = "Top Hat - Hat Trick, Books 1-3 [The final book] ["), false)
        symmetric(seed, abb.copy(author = "Avon Gale, Piper Vaughn"), false)
        symmetric(seed, abb.copy(title = "Trade Deadline (Hat Trick, Book 3)"), false)
        symmetric(seed, abb.copy(title = "Top Hat - Hat Trick, Book 3 [Bonus novella]"), false)
    }

    @Test fun searchTitleStripsKnownDecorationOnly() {
        assertEquals("Fugitive Telemetry", detailSearchTitle(abb[0].copy(series = "Murderbot Diaries")))
        assertEquals("Fugitive Telemetry", detailSearchTitle(abb[1].copy(series = "Murderbot Diaries")))
        assertEquals("Fugitive Telemetry", detailSearchTitle(abb[2].copy(series = "Murderbot Diaries")))
        assertEquals(abb[0].title, detailSearchTitle(abb[0]))
        assertFalse(detailSearchTitle(seed).isBlank())
    }
}
