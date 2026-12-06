package app.mybooks.sources.libby

import app.mybooks.sources.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class LibbyTopicsTest {
    private fun fixture() = javaClass.getResource("/fixtures/explore/libby-fiction.json")!!.readText()
    private fun manifest() = listOf("../marketplace/plugins/deichman-libby.source.json", "marketplace/plugins/deichman-libby.source.json").map(::File).first { it.isFile }.readText()
    @Test fun recordedSubjectsPreserveIdentityAndProviderCounts() {
        val topics = LibbyCatalogSource.parseTopics(fixture(), "libby", "deichman")
        assertEquals("deichman:26", topics.first().id)
        assertEquals("Fiction", topics.first().label)
        assertEquals(2176, topics.first().count)
        assertEquals("subject", topics.first().kind)
    }
    @Test fun browsingUsesSingularSubjectFilterWithoutQueryAndRetainsSubjectMetadata() = runBlocking {
        val urls = mutableListOf<String>()
        val source = LibbyCatalogSource(manifest(), HttpFetcher { url, _ -> urls += url; FetchResult(200, fixture()) }) { listOf(LibbyLibrary.DEICHMAN) }
        val ref = source.topics().first { it.id.endsWith(":26") }
        val books = source.browseTopic(ref)
        assertTrue(urls.last().contains("&subject=26"))
        assertFalse(urls.last().contains("query="))
        assertFalse(urls.last().contains("subjects="))
        assertTrue(books.first().tags.isNotEmpty())
        assertTrue(books.first().id.startsWith("deichman:"))
    }
    @Test(expected = SourceException.SourceChanged::class) fun changedTaxonomyIsNotSuccessfulEmpty() {
        LibbyCatalogSource.parseTopics("{}", "libby", "deichman")
    }
    @Test fun multiLibraryTopicsKeepLibraryPrefixForBrowse() = runBlocking {
        val urls = mutableListOf<String>()
        val libs = listOf(LibbyLibrary.DEICHMAN, LibbyLibrary("nypl", "New York Public Library"))
        val source = LibbyCatalogSource(manifest(), HttpFetcher { url, _ -> urls += url; FetchResult(200, fixture()) }) { libs }
        val topics = source.topics()
        val ref = topics.first { it.id.endsWith(":26") }
        val books = source.browseTopic(ref)
        assertTrue(urls.last().contains("/libraries/deichman/media?"))
        assertTrue(books.first().id.startsWith("deichman:"))
    }
}
