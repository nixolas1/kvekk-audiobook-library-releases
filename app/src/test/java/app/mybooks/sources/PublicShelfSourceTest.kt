package app.mybooks.sources

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PublicShelfSourceTest {
    private fun manifest(url: String = "https://api.example.org/rss/{profileId}?shelf={shelf}&page={page}",
        shelves: String = "\"read\",\"to-read\",\"currently-reading\"",
        fields: String = "\"id\":\"book_id\",\"title\":\"title\",\"author\":\"author_name\",\"cover\":\"book_image_url\",\"description\":\"book_description\",\"shelves\":\"user_shelves\",\"userRating\":\"user_rating\",\"avgRating\":\"average_rating\"") = """
        {"id":"org.example.books","name":"Example","version":"1.0","protocolVersion":1,
         "execution":"declarative-json","capabilities":["catalog.search","library.public"],
         "domains":["api.example.org","cdn.example.org","www.goodreads.com"],
         "baseUrl":"https://api.example.org/","authentication":{"type":"none"},
         "search":{"url":"https://api.example.org/search?q={query}","resultsPath":"items",
                   "fields":{"id":"id","title":"title"}},
         "publicLibrary":{"format":"rss","url":"$url","shelves":[$shelves],
                          "fields":{$fields},"goodreadsUrlTemplate":"https://www.goodreads.com/book/show/{id}"}}
    """.trimIndent()

    private fun rss(vararg items: String) = "<rss><channel>${items.joinToString("")}</channel></rss>"
    private fun item(id: Int, title: String = "Book $id") = """
        <item><book_id>$id</book_id><title>$title</title><author_name>Writer</author_name>
        <book_image_url>https://cdn.example.org/$id.jpg</book_image_url>
        <book_description>&lt;p&gt;A description&lt;/p&gt;</book_description>
        <average_rating>4.5</average_rating><user_rating>3</user_rating>
        <user_shelves>read, favorites</user_shelves></item>
    """.trimIndent()

    @Test fun streamsDistinctPagesAndStopsOnlyAfterEmptyPage() = runBlocking {
        val fetcher = FakeFetcher { url -> when {
            "page=1" in url -> ok(rss(item(10), item(11)))
            "page=2" in url -> ok(rss(item(11), item(12)))
            else -> ok(rss())
        } }
        val source = DeclarativeSource(SourcePackage.parse(manifest()), fetcher)
        val pages = mutableListOf<List<String>>()
        val result = source.publicShelf("12345", "read") { pages += it.map { b -> b.book.id } }
        assertTrue(source.supportsPublicLibrary)
        assertEquals(listOf("read", "to-read", "currently-reading"), source.publicShelves)
        assertTrue(result.complete)
        assertEquals(listOf(listOf("10", "11"), listOf("12")), pages)
        assertEquals(listOf("10", "11", "12"), result.books.map { it.book.id })
        assertEquals(listOf(1, 2, 3), fetcher.requests.map { it.substringAfter("page=").toInt() })
        val first = result.books.first()
        assertEquals("A description", first.book.description)
        assertEquals(4.5, first.book.goodreadsRating!!, 0.01)
        assertEquals("https://www.goodreads.com/book/show/10", first.book.goodreadsUrl)
        assertEquals("https://cdn.example.org/10.jpg", first.book.coverUrl)
        assertEquals(setOf("read", "favorites"), first.shelves)
        assertEquals(3, first.userRating)
    }

    @Test fun rejectsUnsafeManifestAndProfileBeforeFetching() {
        assertThrows(SourceException.InvalidPackage::class.java) {
            SourcePackage.parse(manifest().replace("\"catalog.search\",\"library.public\"", "\"catalog.search\""))
        }
        assertThrows(SourceException.InvalidPackage::class.java) {
            SourcePackage.parse(manifest().replace("\"publicLibrary\"", "\"unpairedLibrary\""))
        }
        assertThrows(SourceException.InvalidPackage::class.java) {
            SourcePackage.parse(manifest(url = "https://evil.example/rss/{profileId}?shelf={shelf}&page={page}"))
        }
        assertThrows(SourceException.InvalidPackage::class.java) {
            SourcePackage.parse(manifest(url = "https://api.example.org/rss/{profileId}?shelf={shelf}"))
        }
        assertThrows(SourceException.InvalidPackage::class.java) {
            SourcePackage.parse(manifest(fields = "\"id\":\"book_id\",\"title\":\"title\",\"author\":\"../author\""))
        }
        val f = FakeFetcher { ok(rss()) }
        val s = DeclarativeSource(SourcePackage.parse(manifest()), f)
        assertThrows(SourceException.InvalidQuery::class.java) { runBlocking { s.publicShelf("1/2", "read") {} } }
        assertThrows(SourceException.InvalidQuery::class.java) { runBlocking { s.publicShelf("123", "private") {} } }
        assertTrue(f.requests.isEmpty())
    }

    @Test fun repeatedPageAndHttpErrorKeepPartialResultIncomplete() = runBlocking {
        val repeated = FakeFetcher { ok(rss(item(1))) }
        val source = DeclarativeSource(SourcePackage.parse(manifest()), repeated)
        val result = source.publicShelf("42", "read") {}
        assertFalse(result.complete)
        assertEquals(listOf("1"), result.books.map { it.book.id })
        assertEquals(2, repeated.requests.size)

        val failing = FakeFetcher { url -> if ("page=1" in url) ok(rss(item(1))) else FetchResult(503, "") }
        val partial = DeclarativeSource(SourcePackage.parse(manifest()), failing).publicShelf("42", "read") {}
        assertFalse(partial.complete)
        assertEquals(listOf("1"), partial.books.map { it.book.id })
        assertTrue(partial.message!!.contains("503"))
    }

    @Test fun rejectsDtdAndOversizedPagesWithoutCallingPageConsumer() = runBlocking {
        val malicious = "<!DOCTYPE rss [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><rss><channel><item><book_id>&x;</book_id></item></channel></rss>"
        val source = DeclarativeSource(SourcePackage.parse(manifest()), FakeFetcher { ok(malicious) })
        var callbacks = 0
        val result = source.publicShelf("42", "read") { callbacks++ }
        assertFalse(result.complete)
        assertTrue(result.books.isEmpty())
        assertEquals(0, callbacks)

        val tooMany = rss(*(1..101).map { item(it) }.toTypedArray())
        val over = DeclarativeSource(SourcePackage.parse(manifest()), FakeFetcher { ok(tooMany) }).publicShelf("42", "read") { callbacks++ }
        assertFalse(over.complete)
        assertEquals(0, callbacks)
        val malformed = DeclarativeSource(SourcePackage.parse(manifest()), FakeFetcher { ok(rss("<item><title>No ID</title></item>")) })
            .publicShelf("42", "read") { callbacks++ }
        assertFalse(malformed.complete)
        assertEquals(0, callbacks)
    }

    @Test fun fiftyPageLimitDoesNotClaimCompletion() = runBlocking {
        val fetcher = FakeFetcher { url -> ok(rss(item(url.substringAfter("page=").toInt()))) }
        val result = DeclarativeSource(SourcePackage.parse(manifest()), fetcher).publicShelf("42", "read") {}
        assertFalse(result.complete)
        assertEquals(50, result.books.size)
        assertEquals(50, fetcher.requests.size)
    }

    @Test fun cancellationIsNotTurnedIntoPartialSuccess() {
        val source = DeclarativeSource(SourcePackage.parse(manifest()), FakeFetcher { throw CancellationException("stop") })
        assertThrows(CancellationException::class.java) { runBlocking { source.publicShelf("42", "read") {} } }
    }
}
