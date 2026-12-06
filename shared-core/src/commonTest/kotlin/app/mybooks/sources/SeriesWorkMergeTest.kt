package app.mybooks.sources

import kotlin.test.Test
import kotlin.test.assertEquals

class SeriesWorkMergeTest {
    private fun b(source: String, title: String, author: String, series: String?) =
        CatalogBook(source, "$source:$title:$author", title, author, series = series)

    @Test fun stormlightVariantsCollapseToOneBook() {
        val sa = "The Stormlight Archive"
        val way = listOf(
            b("audible", "The Way of Kings", "Brandon Sanderson", "$sa #1"),
            b("libro", "The Way of Kings: The Stormlight Archive, Book 1", "Brandon Sanderson", "$sa #1"),
            b("abb", "Stormlight Archive 1 - The Way of Kings", "Sanderson, Brandon", null),
            b("x", "The Way of Kings (Unabridged)", "Brandon Sanderson, Michael Kramer - narrator", "$sa #1"),
            b("y", "The Way of Kings", "Brandon Sanderson read by Michael Kramer", null),
        )
        val words = b("audible", "Words of Radiance", "Brandon Sanderson", "$sa #2")
        val result = seriesWorkClusters(way + words, sa)
        assertEquals(2, result.size)
        assertEquals(5, result.first().size)
    }

    @Test fun observedStormlightDuplicatesIncludingDecimalExtrasMerge() {
        val sa = "The Stormlight Archive"
        val a = "Brandon Sanderson"
        val result = seriesWorkClusters(listOf(
            b("audible", "Words of Radiance", a, "$sa #2"),
            b("meta", "Words of Radiance: Book Two of the Stormlight Archive", a, "$sa #2"),
            b("audible", "Edgedancer", a, "$sa #2.5"),
            b("meta", "Edgedancer: Stormlight Archive", a, "$sa #2.5"),
            b("audible", "Dawnshard", a, "$sa #3.5"),
            b("meta", "Dawnshard: Stormlight Archive", a, "$sa #3.5"),
        ), sa)
        assertEquals(3, result.size)
        assertEquals(listOf(2, 2, 2), result.map { it.size })
    }

    @Test fun discworldGuardsGuardsMerges() {
        val s = "Discworld"
        val result = seriesWorkClusters(listOf(
            b("a", "Guards! Guards!", "Terry Pratchett", "$s #8"),
            b("b", "Guards! Guards!: Discworld, Book 8", "Terry Pratchett, Nigel Planer - narrator", "$s #8"),
            b("c", "Guards! Guards! (Unabridged)", "Terry Pratchett", null),
            b("a", "Men at Arms", "Terry Pratchett", "$s #15"),
        ), s)
        assertEquals(2, result.size)
    }

    @Test fun unnumberedCopyJoinsPositionOne() {
        val result = seriesWorkClusters(listOf(
            b("a", "Mistborn: The Final Empire", "Brandon Sanderson", "Mistborn #1"),
            b("b", "The Final Empire", "Brandon Sanderson", null),
        ), "Mistborn")
        assertEquals(1, result.size)
    }

    @Test fun bundleStaysSeparate() {
        val result = seriesWorkClusters(listOf(
            b("a", "Book One", "Author", "Saga #1"),
            b("b", "Saga Books 1-3", "Author", "Saga #1"),
        ), "Saga")
        assertEquals(2, result.size)
    }

    @Test fun differentTitlesAtSamePositionStaySeparate() {
        val result = seriesWorkClusters(listOf(
            b("a", "Alpha", "Author", "Saga #1"), b("b", "Beta", "Author", "Saga #1")), "Saga")
        assertEquals(2, result.size)
    }

    @Test fun neighbouringBooksNeverMerge() {
        val result = seriesWorkClusters(listOf(
            b("a", "Saga Book 2", "Author", "Saga #2"), b("b", "Saga Book 3", "Author", "Saga #3")), "Saga")
        assertEquals(2, result.size)
    }

    @Test fun differentAuthorsNeverMerge() {
        val result = seriesWorkClusters(listOf(
            b("a", "Alpha", "Alice Smith", "Saga #1"), b("b", "Alpha", "Bob Smith", "Saga #1")), "Saga")
        assertEquals(2, result.size)
    }

    @Test fun deterministicOrder() {
        val input = listOf(b("a", "Alpha", "A B", "S #1"), b("b", "Alpha (Unabridged)", "A B", "S #1"), b("a", "Gamma", "A B", "S #3"))
        assertEquals(seriesWorkClusters(input, "S"), seriesWorkClusters(input.reversed().reversed(), "S"))
        assertEquals(listOf("Alpha", "Alpha (Unabridged)"), seriesWorkClusters(input, "S").first().map { it.title })
    }
    @Test fun genericAliasesJoinOnlyOneExplicitNamedWorkWithoutChangingOffers() {
        val named = b("audible", "Across the River: A LitRPG Adventure", "Author", "Saga #1")
        val genre = b("metadata", "A LitRPG Adventure", "Author", "Saga #1").copy(coverUrl = "https://fixture/cover", narrator = "Reader", durationMs = 999)
        val bare = b("abb", "Saga", "Author", "Saga #1")
        val input = listOf(genre, bare, named)
        val result = seriesWorkClusters(input, "Saga")
        assertEquals(listOf(input), result)
        assertEquals("Across the River", seriesWorkDisplayTitle(result.single(), "Saga"))
        assertEquals(input, result.single())
    }

    @Test fun genericAliasesNeverBridgeConflictingNamesOrAuthorsOrBundles() {
        val alpha = b("a", "Alpha", "Author", "Saga #1")
        val beta = b("b", "Beta", "Author", "Saga #1")
        val aliases = listOf(b("c", "Saga, Book 1", "Author", "Saga #1"), b("d", "A LitRPG Adventure", "Author", "Saga #1"))
        assertEquals(4, seriesWorkClusters(listOf(alpha, beta) + aliases, "Saga").size)
        assertEquals(2, seriesWorkClusters(listOf(alpha, aliases.first().copy(author = "Other")), "Saga").size)
        assertEquals(2, seriesWorkClusters(listOf(alpha, aliases.first().copy(title = "Saga Books 1-3")), "Saga").size)
        assertEquals(2, seriesWorkClusters(listOf(alpha, aliases.first().copy(series = null)), "Saga").size)
        assertEquals(2, seriesWorkClusters(listOf(alpha, aliases.last().copy(series = "Saga #2")), "Saga").size)
    }

    @Test fun verifiedFilenameEvidenceAdmitsBareSeriesWithoutGuessingFirstVolume() {
        val named = b("audible", "Across the River", "Author", "Saga #1")
        val bare = b("audiobookbay", "Saga", "Author", null).copy(abbEvidence =
            AbbRecordingEvidence("Saga", "Author", listOf("Saga Across the River Book 1 - 01.mp3")))
        assertEquals(1, seriesWorkClusters(listOf(named, bare), "Saga").size)
        assertEquals(2, seriesWorkClusters(listOf(named.copy(series = "Saga #2"), bare), "Saga").size)
        assertEquals(2, seriesWorkClusters(listOf(named, bare.copy(abbEvidence = null)), "Saga").size)
        val conflict = named.copy(id = "conflict", title = "Another Work")
        val resolved = seriesWorkClusters(listOf(named, conflict, bare), "Saga")
        assertEquals(2, resolved.size)
        assertEquals(listOf(named, bare), resolved.first())
        assertEquals(listOf(conflict), resolved.last())
    }

    @Test fun identicalTitlesAtConflictingPositionsStaySeparateBeforeAnyMerge() {
        for (title in listOf("A LitRPG Adventure", "An Actual Named Work")) {
            val first = b("a", title, "Author", "Saga #1")
            val second = b("b", title, "Author", "Saga #2")
            assertEquals(2, seriesWorkClusters(listOf(first, second), "Saga").size)
        }
    }

    @Test fun genericNumberedTitleCannotAnchorAnAliasWithoutARealName() {
        val input = listOf(b("a", "Book 1", "Author", "Saga #1"), b("b", "Saga", "Author", "Saga #1"))
        assertEquals(2, seriesWorkClusters(input, "Saga").size)
    }

}
