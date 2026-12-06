package app.mybooks.sources

import app.mybooks.data.Book
import app.mybooks.data.Follow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ExploreSuggestionsTest {
    private fun topic(label: String, count: Int? = null) = BrowseTopic("libby", label, label, count, "subject")
    @Test fun explicitTagsFromMatchedWorksAndFollowsRankBeforeObservedCooccurrence() {
        val owned = Book(title = "Owned", author = "Jane Writer", description = "Dragons and magic")
        val metadata = listOf(
            CatalogBook("one", "owned", "Owned", "Jane Writer", tags = listOf("Fantasy")),
            CatalogBook("two", "duplicate", "Owned", "Jane Writer", tags = listOf("Fantasy")),
            CatalogBook("one", "followed", "Followed", "Mary Author", tags = listOf("History")),
            CatalogBook("one", "related", "Related", "Another Author", tags = listOf("Fantasy", "Comedy")))
        val ranked = ExploreSuggestions.topics(listOf(topic("Comedy"), topic("Romance", 800), topic("Fantasy"), topic("History")), listOf(owned), listOf(Follow("author", "Mary Author")), metadata)
        assertEquals(setOf("Fantasy", "History"), ranked.take(2).map { it.label }.toSet())
        assertEquals("Comedy", ranked[2].label)
        assertEquals("Related to your tags", ranked[2].evidence)
        assertEquals("Romance", ranked.last().label)
    }
    @Test fun proseDoesNotInventPersonalTagsAndCountRankingIsProviderScoped() {
        val ranked = ExploreSuggestions.topics(listOf(topic("Fantasy", 20), topic("History", 80)), listOf(Book(title = "Magic", description = "Fantasy dragons")), emptyList(), emptyList())
        assertEquals(listOf("History", "Fantasy"), ranked.map { it.label })
        assertTrue(ranked.none { it.evidence == "From your library and follows" })
    }
    @Test fun entityChipsPreserveNamesAndUseActualCatalogRelationships() {
        val owned = Book(title = "Owned", author = "Jane O’Writer", series = "Good Series #1")
        val matched = owned.discoveryBook().copy(tags = listOf("Fantasy"))
        val related = CatalogBook("catalog", "other", "Other", "Mary Author", series = "Another Series #2", tags = listOf("Fantasy"))
        val entities = ExploreSuggestions.entities(listOf(owned), listOf(Follow("author", "Anne Author")), listOf(matched, related))
        assertEquals(listOf("Anne Author", "Jane O’Writer", "Mary Author"), entities.authors)
        assertEquals(listOf("Good Series", "Another Series"), entities.series)
        assertTrue(ExploreSuggestions.entities(emptyList(), emptyList(), emptyList()).authors.isEmpty())
    }
    @Test fun sourcesWithoutTopicSupportNeverRunPlaintextSearch() = runBlocking {
        var searches = 0
        val source = object : CatalogSource {
            override val info = SourceInfo("fixture", "Fixture", "", false)
            override val permissions = SourcePermissions(emptyList(), listOf("catalog.search"))
            override suspend fun search(query: String): List<CatalogBook> { searches++; return emptyList() }
        }
        val result = searchCatalogs("Fantasy", listOf(source), browse = true)
        assertEquals(0, searches)
        assertTrue(result.failures.getValue("fixture").contains("Topic browsing unavailable"))
    }
    @Test fun topicResultsKeepProviderOrderInsteadOfKeywordRelevance() = runBlocking {
        val source = object : CatalogSource {
            override val info = SourceInfo("fixture", "Fixture", "", false)
            override val permissions = SourcePermissions(emptyList(), listOf("catalog.search"))
            override suspend fun search(query: String): List<CatalogBook> = error("Text search must not run")
            override suspend fun browse(topic: String) = listOf(CatalogBook("fixture", "one", "Unrelated title", "Writer"), CatalogBook("fixture", "two", "Fantasy", "Writer"))
        }
        assertEquals(listOf("one", "two"), searchCatalogs("Fantasy", listOf(source), browse = true).books.map { it.id })
    }

}
