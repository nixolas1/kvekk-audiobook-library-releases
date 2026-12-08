package app.mybooks.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileNamesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun sanitizeRemovesTraversalAndSeparators() {
        val s = FileNames.sanitize("../../etc/passwd")
        assertFalse(s.contains('/')); assertFalse(s.startsWith("."))
        assertEquals("audiobook", FileNames.sanitize("..", "audiobook"))
        assertEquals("audiobook", FileNames.sanitize("   ///   "))
        assertFalse(FileNames.sanitize("a\u0000b\nc:d*e").any { it.isISOControl() || it in ":*" })
    }

    @Test fun sanitizeLimitsLengthButKeepsExtension() {
        val s = FileNames.sanitize("x".repeat(500) + ".m4b")
        assertTrue(s.toByteArray().size <= 120); assertTrue(s.endsWith(".m4b"))
    }

    @Test fun sanitizeUsesUtf8BudgetWithoutSplittingCodePoints() {
        val emoji = "\uD83D\uDE03"
        assertEquals(emoji.repeat(29) + ".m4b", FileNames.sanitize(emoji.repeat(40) + ".m4b"))
        assertEquals("é".repeat(58) + ".mp3", FileNames.sanitize("é".repeat(80) + ".mp3"))
        assertEquals("x".repeat(115) + ".flac", FileNames.sanitize("x".repeat(5000) + ".flac"))
        assertEquals("n", FileNames.sanitize("name.mp3", max = 1))
        assertEquals("nam", FileNames.sanitize("name.mp3", max = 3))
        assertEquals("é", FileNames.sanitize("é.mp3", max = 3))
        assertEquals("é", FileNames.sanitize("é.mp3", max = 5))
        assertEquals("é.mp3", FileNames.sanitize("é.mp3", max = 6))
        assertEquals("a", FileNames.sanitize("é.mp3", max = 1))
    }

    @Test fun collisionSuffix() {
        assertEquals("Book (2).m4b", FileNames.withSuffix("Book.m4b", 2))
        assertEquals("Book (3)", FileNames.withSuffix("Book", 3))
    }

    @Test fun contentDisposition() {
        assertEquals("a b.mp3", FileNames.fromContentDisposition("attachment; filename=\"a b.mp3\""))
        assertEquals("é.mp3", FileNames.fromContentDisposition("attachment; filename*=UTF-8''%C3%A9.mp3"))
        assertFalse(FileNames.fromContentDisposition("attachment; filename=\"../../x.mp3\"")!!.contains('/'))
        assertNull(FileNames.fromContentDisposition("inline"))
    }

    @Test fun contentDispositionBoundsHeaderAndParsesParametersOnce() {
        assertNull(FileNames.fromContentDisposition("attachment; filename=\"" + "x".repeat(8192) + ".mp3\""))
        assertNull(FileNames.fromContentDisposition("attachment; " + "filename*=missing; ".repeat(100)))
        assertEquals("fallback.mp3", FileNames.fromContentDisposition(
            "attachment; " + "filename*=missing; ".repeat(100) + "filename=fallback.mp3"))
        assertEquals("a+b.mp3", FileNames.fromContentDisposition("attachment; filename*=UTF-8''a+b.mp3"))
        assertEquals("é.mp3", FileNames.fromContentDisposition(
            "attachment; filename=plain.mp3; FILENAME*=UTF-8'en'%C3%A9.mp3"))
        assertEquals("plain.mp3", FileNames.fromContentDisposition(
            "attachment; filename*=UTF-8''%invalid; filename=plain.mp3"))
        assertEquals("a;b.mp3", FileNames.fromContentDisposition("attachment; filename=\"a;b.mp3\""))
    }

    private fun sniff(vararg b: Int): FileNames.Sniffed? {
        val f = File(tmp.root, "f${System.nanoTime()}")
        f.writeBytes(ByteArray(64).also { arr -> b.forEachIndexed { i, v -> arr[i] = v.toByte() } })
        return FileNames.sniff(f)
    }

    private fun ascii(s: String) = s.map { it.code }.toIntArray()

    @Test fun sniffRecognisesAudioAndRejectsOthers() {
        assertEquals("mp3", sniff(*ascii("ID3"))!!.extension)
        assertEquals("mp3", sniff(0xFF, 0xFB)!!.extension)
        assertEquals("aac", sniff(0xFF, 0xF1)!!.extension)
        assertEquals("m4b", sniff(0, 0, 0, 0x20, *ascii("ftypM4B "))!!.extension)
        assertEquals("m4a", sniff(0, 0, 0, 0x20, *ascii("ftypisom"))!!.extension)
        assertEquals("flac", sniff(*ascii("fLaC"))!!.extension)
        assertEquals("ogg", sniff(*ascii("OggS"))!!.extension)
        assertEquals("opus", sniff(*ascii("OggS"), *IntArray(20), *ascii("OpusHead"))!!.extension)
        assertEquals("wav", sniff(*ascii("RIFF"), 0, 0, 0, 0, *ascii("WAVE"))!!.extension)
        assertNull(sniff(*ascii("<!DOCTYPE html>")))
        assertNull(sniff(*ascii("PK"), 3, 4))
        assertNotNull(FileNames.mimeForExtension("m4b"))
        val tiny = File(tmp.root, "tiny").also { it.writeBytes(byteArrayOf(1, 2)) }
        assertNull(FileNames.sniff(tiny))
    }

    @Test fun audioNames() {
        assertTrue(FileNames.isAudioName("Chapter 01.MP3"))
        assertFalse(FileNames.isAudioName("cover.jpg")); assertFalse(FileNames.isAudioName("book.pdf"))
        assertFalse(FileNames.isAudioName("Audible.aax"))
    }
}
