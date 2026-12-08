package app.mybooks.sources

import app.mybooks.sources.goodreads.GoodreadsRelated
import app.mybooks.sources.librarything.parseOpenLibraryEditions
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ProviderMetadataBoundsTest {
    @Test fun openLibraryNormalizesTitleCreditsAndSubjects() {
        val response = buildJsonObject {
            putJsonObject("ISBN:9780441172719") {
                put("title", "T".repeat(320))
                putJsonArray("authors") { addJsonObject { put("name", "  Frank\tHerbert\u0000 ") } }
                putJsonObject("identifiers") { putJsonArray("isbn_13") { add("9780441172719") } }
                putJsonArray("subjects") { addJsonObject { put("name", "S".repeat(70)) } }
            }
        }
        val book = parseOpenLibraryEditions(response, listOf("9780441172719")).values.single()
        assertEquals(300, book.title.length)
        assertEquals("Frank Herbert", book.author)
        assertEquals(60, book.tags.single().length)
        assertEquals("9780441172719", book.isbn)
        assertNull(book.audioUrl)
    }

    @Test fun goodreadsNormalizesSimilarBookMetadata() {
        val data = buildJsonObject {
            putJsonObject("getSimilarBooks") {
                putJsonArray("edges") {
                    addJsonObject {
                        putJsonObject("node") {
                            put("legacyId", "123")
                            put("title", "T".repeat(320))
                            putJsonObject("primaryContributorEdge") {
                                putJsonObject("node") { put("name", " A\tWriter\u0000 ") }
                            }
                        }
                    }
                }
            }
        }
        val book = GoodreadsRelated.parseSimilar(data).single()
        assertEquals(300, book.title.length)
        assertEquals("A Writer", book.author)
        assertEquals("123", book.id)
        assertNull(book.audioUrl)
    }
}
