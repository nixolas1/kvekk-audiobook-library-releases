package app.mybooks.companion

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CompanionStoreTest {
    @Test fun firstOpenClearsAbandonedTransfersOnly() {
        val root = Files.createTempDirectory("companion-orphans").toFile()
        try {
            val books = listOf("a", "b").map { File(root, it).apply { mkdirs() } }
            books.forEach { book ->
                for (name in listOf("pending.epub", "pending.epub.part", "book.epub")) File(book, name).writeText("data")
            }
            CompanionStore(root)
            books.forEach { assertEquals(listOf("book.epub"), it.list().orEmpty().toList()) }
            val live = File(books.first(), "pending.epub.part").apply { writeText("live") }
            CompanionStore(root)
            assertTrue(live.exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun incompleteReplacementKeepsPreviousGenerationAndOldReaderFile() {
        val root = Files.createTempDirectory("companion-store").toFile()
        try {
            val store = CompanionStore(root)
            val pending = tempEpub()
            val candidate = CompanionRanking.candidate("Earthsea", result(), false)
            val model = CompanionModel("book", candidate, EpubAnalyzer.analyze(pending), emptyList(), emptyList())
            val original = store.publish(pending, model)
            val originalFile = store.epubFile(original)!!
            val oldBytes = originalFile.readBytes()
            // A crash before pointer replacement leaves an orphan, never a mismatched ready pair.
            File(store.directory("book"), "generation-deadbeef").mkdir()
            File(store.directory("book"), "current.part").writeText("generation-deadbeef")
            assertEquals(original, CompanionStore(root).model("book"))
            assertArrayEquals(oldBytes, store.epubFile("book")!!.readBytes())
            // Metadata publication failure must also keep the last complete generation.
            File(store.directory("book"), "candidates.json.part").mkdir()
            try { store.publish(tempEpub(), model); fail("publication should fail") } catch (_: Exception) { }
            assertEquals(original, store.model("book"))
            File(store.directory("book"), "candidates.json.part").delete()
            val replacement = store.publish(tempEpub(epubBytes(ncx = true)), model)
            assertNotEquals(original.epubGeneration, replacement.epubGeneration)
            assertArrayEquals(oldBytes, store.epubFile(original)!!.readBytes())
            assertEquals(replacement, store.model("book"))
        } finally { root.deleteRecursively() }
    }
}
