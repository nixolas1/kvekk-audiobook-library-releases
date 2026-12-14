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
            epub, 0, "#fff", "#000", "#555", false, 24, null, "two")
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

    @Test fun scriptSchemeUrlsAreStrippedFromEveryUrlAttribute() {
        val html = rewriteEpubHtml(
            "<html><body>" +
                "<a href='javascript:alert(1)'>a</a>" +
                "<a href='JaVaScRiPt:alert(1)'>b</a>" +
                "<a href='jav&#x09;ascript:alert(1)'>c</a>" +
                "<form action='vbscript:msgbox(1)'><button formaction='javascript:alert(1)'>go</button></form>" +
                "<img src='image.jpg' poster='javascript:alert(1)'>" +
                "<svg><a xlink:href='javascript:alert(1)'><text>t</text></a></svg>" +
                "<a href='chapter.xhtml'>keep</a>" +
                "</body></html>",
            epub, 0, "#fff", "#000", "#555", false, 24, null)
        val doc = Jsoup.parse(html)
        doc.allElements.forEach { el ->
            SCRIPT_URL_ATTRIBUTES.forEach { attr ->
                assertFalse(el.attr(attr), isScriptSchemeUrl(el.attr(attr)))
            }
        }
        assertEquals("chapter.xhtml", doc.select("a[href=\"chapter.xhtml\"]").attr("href"))
    }

    @Test fun readerPolicyAuthorisesOnlyTheAppsOwnScript() {
        val html = rewriteEpubHtml("<html><body><p>t</p></body></html>",
            epub, 0, "#fff", "#000", "#555", false, 24, null)
        val doc = Jsoup.parse(html)
        val policy = doc.select("meta[http-equiv=\"Content-Security-Policy\"]").single().attr("content")
        assertTrue(policy.contains("default-src 'none'"))
        assertTrue(policy.contains("style-src 'unsafe-inline' https://companion.kvekk.invalid"))
        assertTrue(policy.contains("img-src https://companion.kvekk.invalid"))
        assertTrue(policy.contains("font-src https://companion.kvekk.invalid"))
        assertTrue(policy.contains("form-action 'none'"))
        val nonce = Regex("script-src 'nonce-([^']+)'").find(policy)!!.groupValues[1]
        assertTrue(nonce.length >= 16)
        assertEquals(nonce, doc.select("script").single().attr("nonce"))
    }

    @Test fun noscriptAndHandlerAttributesNeverSurvive() {
        val html = rewriteEpubHtml(
            "<html><body><noscript><img src='image.jpg' onerror='alert(1)'><a href='javascript:alert(1)'>x</a></noscript>" +
                "<p onclick='alert(1)' ONMOUSEOVER='alert(2)'>t</p></body></html>",
            epub, 0, "#fff", "#000", "#555", false, 24, null)
        val doc = Jsoup.parse(html)
        assertTrue(doc.select("noscript").isEmpty())
        assertTrue(doc.select("[onclick], [onmouseover]").isEmpty())
    }
}
