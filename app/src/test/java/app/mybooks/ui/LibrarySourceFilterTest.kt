package app.mybooks.ui

import app.mybooks.data.Book
import org.junit.Assert.*
import org.junit.Test

class LibrarySourceFilterTest {
    private val books = listOf(
        Book(id = "local", title = "Local", coverUrl = "https://www.goodreads.com/book/show/1"),
        Book(id = "blank", title = "Blank", sourceId = "  "),
        Book(id = "gr", title = "Imported", sourceId = "goodreads"),
        Book(id = "audible", title = "Recording", sourceId = "audible"),
        Book(id = "custom", title = "Plugin", sourceId = "custom-source"),
    )

    @Test fun onlyProvenanceControlsVisibilityAndMultipleSourcesCanBeHidden() {
        assertEquals(listOf("local", "blank", "custom"),
            visibleLibrarySources(books, setOf("goodreads", "audible")).map { it.id })
        assertEquals(listOf("gr", "audible", "custom"),
            visibleLibrarySources(books, setOf("")).map { it.id })
        assertEquals(books, visibleLibrarySources(books, emptySet()))
        assertTrue(visibleLibrarySources(books, books.map(::librarySourceId).toSet()).isEmpty())
    }

    @Test fun choicesUseAvailableSourceNamesAndKeepLocalAndUnknownSourcesReachable() {
        val choices = librarySourceChoices(books, mapOf("custom-source" to "My catalog", "audible" to ""))
        assertEquals(listOf("Audible", "Goodreads", "My catalog", "Other / local books"), choices.map { it.label })
        assertEquals(2, choices.single { it.id == "" }.count)
        assertEquals("custom-source", librarySourceChoices(books, emptyMap()).single { it.id == "custom-source" }.label)
    }

    @Test fun oldGoodreadsOnlyAndHiddenPreferencesRetainTheirCurrentLibrarySelection() {
        val onlyGoodreads = migrateLibrarySourceFilter("goodreads", books)
        assertEquals(listOf("gr"), visibleLibrarySources(books, onlyGoodreads).map { it.id })
        assertEquals(setOf("goodreads"), migrateLibrarySourceFilter("without_goodreads", books))
        assertEquals(books.filterNot { it.sourceId == "goodreads" },
            visibleLibrarySources(books, migrateLibrarySourceFilter("without_goodreads", books)))
        assertTrue(migrateLibrarySourceFilter("all", books).isEmpty())
        assertTrue(migrateLibrarySourceFilter("unknown", books).isEmpty())
    }

    @Test fun libbyUsesCanonicalLabelAndHooplaResolvesToHoopla() {
        val libraryBooks = listOf(
            Book(id = "libby-1", title = "Loan", sourceId = "no.deichman.libby"),
            Book(id = "hoopla-1", title = "Borrow", sourceId = "hoopla"),
        )
        val choices = librarySourceChoices(
            libraryBooks,
            mapOf("no.deichman.libby" to "Libby · 2 libraries"),
        )
        assertEquals(listOf("hoopla", "no.deichman.libby"), choices.map { it.id })
        assertEquals(listOf("Hoopla", "Libby"), choices.map { it.label })
    }
}
