package app.mybooks.companion

import org.junit.Assert.*
import org.junit.Test

class EpubAnalyzerTest {
    @Test fun rejectsRepeatedSpineAndTooManyImages() {
        val repeated = rewriteZip { name, bytes ->
            if (name == "OEBPS/content.opf") name to bytes.decodeToString()
                .replace("<spine>", "<spine><itemref idref='one'/>").toByteArray() else name to bytes
        }
        val images = rewriteZip { name, bytes ->
            if (name == "OEBPS/text/one.xhtml") name to "<img src='../images/X.png'>".repeat(4100).toByteArray()
            else name to bytes
        }
        for ((file, message) in listOf(repeated to "repeated spine", images to "too many images")) {
            try { EpubAnalyzer.analyze(file); fail(message) }
            catch (e: IllegalArgumentException) { assertTrue(e.message.orEmpty().contains(message)) }
        }
    }

    @Test fun preservesCancellationAndConvertsMemoryFailureToAnEditionError() {
        val file = tempEpub()
        var checks = 0
        try {
            EpubAnalyzer.analyze(file) { if (++checks == 5) throw kotlinx.coroutines.CancellationException("clear") }
            fail()
        } catch (_: kotlinx.coroutines.CancellationException) { assertEquals(5, checks) }
        try {
            EpubAnalyzer.analyze(file) { throw OutOfMemoryError("simulated") }
            fail()
        } catch (e: IllegalArgumentException) { assertTrue(e.cause is OutOfMemoryError) }
    }

    @Test fun epub3KeepsSpineTocMatterAndIllustrations() {
        val book = EpubAnalyzer.analyze(tempEpub())
        assertEquals("Test Edition", book.title)
        assertEquals("Test Author", book.author)
        assertEquals(listOf("OEBPS/text/front.xhtml", "OEBPS/text/one.xhtml", "OEBPS/text/two.xhtml", "OEBPS/text/back.xhtml"), book.documents.map { it.href })
        assertTrue(book.documents.first().frontMatter)
        assertTrue(book.documents.last().backMatter)
        assertFalse(book.documents[1].frontMatter)
        assertFalse(book.documents[2].backMatter)
        assertEquals("OEBPS/images/cover.png", book.coverHref)
        assertEquals(1, book.illustrations.count { it.kind == IllustrationKind.COVER })
        assertEquals(1, book.illustrations.count { it.kind == IllustrationKind.DECORATION })
        assertEquals(4, book.illustrations.count { it.kind == IllustrationKind.ILLUSTRATION })
        assertTrue(book.illustrated)
        assertEquals(4, book.toc.size)
        assertEquals("chapter", book.toc[1].fragment)
        assertEquals("OEBPS/text/one.xhtml", book.toc[1].href)
        assertEquals("OEBPS/images/X.png", book.resolve("OEBPS/text/one.xhtml", "../images/x.png#fragment"))
        assertEquals("OEBPS/images/X.png", book.resolve("OEBPS/text/one.xhtml", "../images/%58.png"))
        assertNull(book.resolve("OEBPS/text/one.xhtml", "https://remote.example/image.png"))
        assertNull(book.resolve("OEBPS/text/one.xhtml", "../../../outside.png"))
        assertEquals("A warrior", book.illustrations[1].caption)
        assertEquals("A warrior", book.illustrations[1].alt)
        assertEquals(400, book.illustrations[1].width)
        assertTrue(book.documents[1].wordCount > 0)
    }

    @Test fun readsNcxIncludingNestedLevels() {
        val book = EpubAnalyzer.analyze(tempEpub(epubBytes(ncx = true)))
        assertEquals(listOf("Chapter I", "Chapter II"), book.toc.map { it.label })
        assertEquals(listOf(0, 1), book.toc.map { it.level })
        assertEquals("OEBPS/text/one.xhtml", book.toc.first().href)
    }

    @Test fun textOnlyIsNotIllustrated() {
        assertFalse(EpubAnalyzer.analyze(tempEpub(epubBytes(images = false))).illustrated)
    }

    @Test fun rejectsNonZip() {
        try { EpubAnalyzer.analyze(tempEpub("<html>not a zip</html>".toByteArray())); fail() }
        catch (e: IllegalArgumentException) { assertTrue(e.message!!.startsWith("Not a readable EPUB:")) }
    }

    private fun rewriteZip(transform: (String, ByteArray) -> Pair<String, ByteArray>?): java.io.File {
        val output = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(output).use { target ->
            java.util.zip.ZipInputStream(epubBytes().inputStream()).use { source ->
                while (true) {
                    val entry = source.nextEntry ?: break
                    val changed = transform(entry.name, source.readBytes()) ?: continue
                    target.putNextEntry(java.util.zip.ZipEntry(changed.first)); target.write(changed.second); target.closeEntry()
                }
            }
        }
        return tempEpub(output.toByteArray())
    }

    @Test fun manifestCanResolveOutsidePackageDirectoryWithinArchive() {
        val file = rewriteZip { name, bytes ->
            when (name) {
                "OEBPS/content.opf" -> name to bytes.toString(Charsets.UTF_8).replace("text/one.xhtml", "../Text/one.xhtml").toByteArray()
                "OEBPS/text/one.xhtml" -> "Text/one.xhtml" to bytes
                else -> name to bytes
            }
        }
        assertEquals("Text/one.xhtml", EpubAnalyzer.analyze(file).documents[1].href)
        assertNull(epubPath("OEBPS/content.opf", "../../escape.xhtml"))
    }

    @Test fun rejectsMissingOversizedEmptyAndUnsupportedSpine() {
        for (mode in listOf("missing", "oversized", "empty", "unsupported")) {
            val file = rewriteZip { name, bytes ->
                when {
                    name == "OEBPS/text/one.xhtml" && mode == "missing" -> null
                    name == "OEBPS/text/one.xhtml" && mode == "oversized" -> name to ByteArray(5 * 1024 * 1024 + 1)
                    name == "OEBPS/text/one.xhtml" && mode == "empty" -> name to "<html><body/></html>".toByteArray()
                    name == "OEBPS/content.opf" && mode == "unsupported" -> name to bytes.toString(Charsets.UTF_8).replace("application/xhtml+xml", "text/plain").toByteArray()
                    else -> name to bytes
                }
            }
            try { EpubAnalyzer.analyze(file); fail(mode) } catch (_: IllegalArgumentException) { }
        }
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
