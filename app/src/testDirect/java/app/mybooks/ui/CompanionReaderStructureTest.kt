package app.mybooks.ui

import app.mybooks.companion.*
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class CompanionReaderStructureTest {
    private val epub = EpubBook(null, null, null,
        listOf(EpubDocument("chapter.xhtml", null, 10, false, false, emptyList())),
        emptyList(), listOf(TocEntry("One", "chapter.xhtml", 0, "one"),
            TocEntry("Two", "chapter.xhtml", 0, "two")), false,
        mapOf("image.jpg" to "image/jpeg"))

    @Test fun childContextsAreRemovedAndTrustedScriptIsSerializedAsData() {
        val html = rewriteEpubHtml(
            "<html><frameset><frame src='appendix.xhtml'></frameset><body><iframe src='note.xhtml'></iframe><a href='note.xhtml'><img src='image.jpg'></a></body></html>",
            epub, "chapter.xhtml", "#fff", "#000", "#555", false, 24, null, "two")
        val doc = Jsoup.parse(html)
        assertTrue(doc.select("iframe, frame, frameset, object, embed").isEmpty())
        assertEquals("two", doc.body().attr("data-kvekk-scroll"))
        assertEquals(1, doc.select("script").size)
        assertTrue(doc.select("script").single().data().contains("node && node"))
        assertFalse(doc.select("script").single().data().contains("&amp;"))
        assertTrue(doc.select("style").html().contains("pointer-events: auto !important"))
    }

    @Test fun passiveResourcesExcludeDocumentsAndExecutableTypes() {
        assertTrue("image/jpeg" in PASSIVE_COMPANION_MIME_TYPES)
        listOf("text/html", "application/xhtml+xml", "application/javascript", "application/xml")
            .forEach { assertFalse(it, it in PASSIVE_COMPANION_MIME_TYPES) }
    }

    @Test fun navigationRetainsDistinctFragmentsInOneDocument() {
        assertEquals(listOf(CompanionChapterTarget(0, "one"), CompanionChapterTarget(0, "two")),
            buildChapterNavTargets(epub))
    }

    @Test fun repeatedAudioTitlesUseTheirIndex() {
        val candidate = CompanionCandidate("Title", "Author", null, "en", "epub", null, "", "a", false, 0)
        val matches = listOf(AudioChapterMatch(0, "Chapter", 0, epub.toc[0], 1f, false),
            AudioChapterMatch(1, "Chapter", 0, epub.toc[1], 1f, false))
        val model = CompanionModel("book", candidate, epub, matches, emptyList())
        assertEquals(matches[1], findAudioChapterMatch(model, 1))
        assertNull(findAudioChapterMatch(model, -1))
    }
}
