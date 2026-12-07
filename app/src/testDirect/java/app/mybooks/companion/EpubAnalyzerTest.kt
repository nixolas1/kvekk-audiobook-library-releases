package app.mybooks.companion

import org.junit.Assert.*
import org.junit.Test

class EpubAnalyzerTest {
    @Test fun epub3KeepsSpineTocMatterAndIllustrations() {
        val book = EpubAnalyzer.analyze(tempEpub())
        assertEquals("Test Edition", book.title)
        assertEquals("Test Author", book.author)
        assertEquals(listOf("text/front.xhtml", "text/one.xhtml", "text/two.xhtml", "text/back.xhtml"), book.documents.map { it.href })
        assertTrue(book.documents.first().frontMatter)
        assertTrue(book.documents.last().backMatter)
        assertFalse(book.documents[1].frontMatter)
        assertFalse(book.documents[2].backMatter)
        assertEquals("images/cover.png", book.coverHref)
        assertEquals(1, book.illustrations.count { it.kind == IllustrationKind.COVER })
        assertEquals(1, book.illustrations.count { it.kind == IllustrationKind.DECORATION })
        assertEquals(4, book.illustrations.count { it.kind == IllustrationKind.ILLUSTRATION })
        assertTrue(book.illustrated)
        assertEquals(4, book.toc.size)
        assertEquals("text/one.xhtml", book.toc[1].href)
        assertEquals("images/X.png", book.resolve("text/one.xhtml", "../images/x.png#fragment"))
        assertEquals("images/X.png", book.resolve("text/one.xhtml", "../images/%58.png"))
        assertNull(book.resolve("text/one.xhtml", "https://remote.example/image.png"))
        assertNull(book.resolve("text/one.xhtml", "../../outside.png"))
        assertEquals("A warrior", book.illustrations[1].caption)
        assertEquals("A warrior", book.illustrations[1].alt)
        assertEquals(400, book.illustrations[1].width)
        assertTrue(book.documents[1].wordCount > 0)
    }

    @Test fun readsNcxIncludingNestedLevels() {
        val book = EpubAnalyzer.analyze(tempEpub(epubBytes(ncx = true)))
        assertEquals(listOf("Chapter I", "Chapter II"), book.toc.map { it.label })
        assertEquals(listOf(0, 1), book.toc.map { it.level })
        assertEquals("text/one.xhtml", book.toc.first().href)
    }

    @Test fun textOnlyIsNotIllustrated() {
        assertFalse(EpubAnalyzer.analyze(tempEpub(epubBytes(images = false))).illustrated)
    }

    @Test fun rejectsNonZip() {
        try { EpubAnalyzer.analyze(tempEpub("<html>not a zip</html>".toByteArray())); fail() }
        catch (e: IllegalArgumentException) { assertTrue(e.message!!.startsWith("Not a readable EPUB:")) }
    }

    @Test fun dimensionsUseImageHeaders() {
        assertEquals(640 to 480, ImageDimensions.read(png(640, 480)))
        assertEquals(32 to 48, ImageDimensions.read(byteArrayOf(71, 73, 70, 56, 55, 97, 32, 0, 48, 0)))
        val jpeg = byteArrayOf(-1, -40, -1, -64, 0, 11, 8, 1, -32, 2, -128, 1, 1, 17, 0, -1, -39)
        assertEquals(640 to 480, ImageDimensions.read(jpeg))
        for (marker in listOf(193, 194, 201, 202)) {
            assertEquals(640 to 480, ImageDimensions.read(jpeg.copyOf().apply { this[3] = marker.toByte() }))
        }
        assertEquals(0 to 0, ImageDimensions.read(byteArrayOf(1, 2, 3)))
        assertEquals(0 to 0, ImageDimensions.read(jpeg.copyOf(7)))
    }
}
