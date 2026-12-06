package app.mybooks.sources.plugins.html

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class HtmlTopicsTest {
    @Test fun actualKeywordPathsStaySeparateFromCategoryPaths() {
        val html = javaClass.getResource("/fixtures/explore/abb-topic-links.html")!!.readText()
        val topics = HtmlCatalogSource.parseTopics(Jsoup.parse(html), "audiobookbay", "https://audiobookbay.lu/".toHttpUrl())
        assertTrue(topics.any { it.id == "/audio-books/tag/fantasy/" && it.kind == "tag" })
        assertTrue(topics.any { it.id == "/audio-books/type/fantasy/" && it.kind == "category" })
        assertTrue(topics.none { '?' in it.id })
    }
    @Test fun foreignHostsAndSearchUrlsCannotBecomeBrowseIdentifiers() {
        val html = """<a href="https://evil.example/audio-books/tag/fantasy/">Fantasy</a><a href="/?s=Fantasy">Fantasy</a><a href="/audio-books/tag/fantasy/page/2/">Next</a>"""
        assertTrue(HtmlCatalogSource.parseTopics(Jsoup.parse(html), "audiobookbay", "https://audiobookbay.lu/".toHttpUrl()).isEmpty())
    }
}
