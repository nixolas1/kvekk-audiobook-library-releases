package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import org.json.JSONArray
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class LibraryBookshelfTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun browseAndReorder() {
        val app = compose.activity.application
        check(app.packageName in setOf("app.mybooks.workshopqa", "app.mybooks.redesignqa"))
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val data = JSONArray(assets.open("website-fixtures/books.json").bufferedReader().use { it.readText() })
        val books = List(data.length()) { i ->
            val record = data.getJSONObject(i)
            val cover = File(app.cacheDir, "shelf-test-$i.jpg")
            assets.open("website-fixtures/${record.getString("cover")}").use { input -> cover.outputStream().use(input::copyTo) }
            Book(id = "sample-$i", title = record.getString("title"), author = record.getString("author"),
                coverUrl = cover.toURI().toString(), addedAt = 1000L - i)
        }
        val lists = listOf(LibraryList("up", "Up next"), LibraryList("space", "Space opera"), LibraryList("epic", "Epic fantasy"))
        val members = listOf(listOf(0, 1, 2), listOf(3, 4, 5, 9, 10, 11), listOf(6, 7, 8)).flatMapIndexed { i, ids ->
            ids.map { LibraryListMembership(lists[i].id, books[it].id) }
        }
        val prefs = app.getSharedPreferences("library_display", 0)
        val order = app.getSharedPreferences("bookshelf_order", 0)
        val before = order.all
        val original = prefs.all["bookshelf"] as? Boolean
        try {
            order.edit().clear().commit()
            prefs.edit().putBoolean("bookshelf", false).commit()
            compose.setContent {
                DesignComponent(ThemeMode.DARK) {
                    Column {
                        LibraryTopBar(false, {}, {}) {
                            TextButton(onClick = {}, contentPadding = PaddingValues(horizontal = 4.dp)) {
                                Text("All lists", style = MaterialTheme.typography.labelMedium)
                                Icon(Icons.Rounded.ExpandMore, null, Modifier.size(16.dp))
                            }
                        }
                        LibraryFilters(false, 0, "All", {}, {})
                        LibraryScreen(books, emptyList(), LibrarySort.ADDED, {}, {}, {}, "All", "", {}, {}, {}, {}, {},
                            { _, _ -> }, { _, _ -> }, lists = lists, memberships = members)
                    }
                }
            }
            DesignCapture.awaitDisplayed(compose, hasContentDescription("Library display"))
            compose.onNodeWithContentDescription("Library display").performClick()
            compose.onNodeWithText("Edit shelves").assertDoesNotExist()
            compose.onNodeWithText("Bookshelf").performClick()
            DesignCapture.capture(compose, "library-bookshelf", hasText("Up next"), "Three lists", ThemeMode.DARK)
            compose.onNodeWithContentDescription("Next books in Up next").assertDoesNotExist()
            val next = compose.onNodeWithContentDescription("Next books in Space opera")
            val previous = compose.onNodeWithContentDescription("Previous books in Space opera")
            previous.assertIsNotEnabled()
            next.assertIsEnabled().performClick()
            previous.assertIsEnabled().performClick()
            val summary = "3 shelves · ${books.size} books"
            compose.onNodeWithText(summary).assertIsDisplayed()
            compose.onNodeWithText("Edit shelves").assertDoesNotExist()
            compose.onNodeWithContentDescription("Library display").performClick()
            DesignCapture.capture(compose, "library-bookshelf-menu", hasText("Edit shelves"), "Bookshelf display menu", ThemeMode.DARK)
            compose.onNodeWithText("Edit shelves").performClick()
            compose.onNodeWithText("Done").assertIsDisplayed()
            DesignCapture.capture(compose, "library-bookshelf-edit", hasContentDescription("Move Up next"),
                "Arrange books and rows", ThemeMode.DARK, captureScope = "component")
            // Keep the pointer down across recompositions to exercise placement during a live drag.
            fun drag(node: SemanticsNodeInteraction, delta: Offset) {
                val start = node.fetchSemanticsNode().boundsInRoot.center
                val root = compose.onRoot()
                root.performTouchInput { down(start) }
                repeat(16) { step ->
                    root.performTouchInput { moveTo(start + delta * ((step + 1) / 16f), 40) }
                    compose.waitForIdle()
                }
                root.performTouchInput { up() }
            }
            val cover = compose.onNodeWithContentDescription(books[0].title)
            drag(cover, Offset(cover.fetchSemanticsNode().boundsInRoot.width * 1.1f, 0f))
            compose.waitForIdle()
            val first = compose.onNodeWithContentDescription("Move Up next")
            val second = compose.onNodeWithContentDescription("Move Space opera")
            val distance = second.fetchSemanticsNode().boundsInRoot.top - first.fetchSemanticsNode().boundsInRoot.top
            drag(first, Offset(0f, distance))
            compose.onNodeWithText("Done").performClick()
            compose.waitForIdle()
            fun left(i: Int) = compose.onNodeWithContentDescription(books[i].title).fetchSemanticsNode().boundsInRoot.left
            fun top(name: String) = compose.onNodeWithText(name).fetchSemanticsNode().boundsInRoot.top
            assertTrue("Book order persisted", left(1) < left(0))
            assertTrue("Shelf order persisted", top("Space opera") < top("Up next"))
            DesignCapture.capture(compose, "library-bookshelf-reordered", hasText(summary), "After both drags", ThemeMode.DARK)
            compose.onNodeWithContentDescription("Library display").performClick()
            compose.onNodeWithText("Edit shelves").performClick()
            compose.onNodeWithText("Done").assertIsDisplayed()
            DesignCapture.pressBack()
            DesignCapture.awaitDisplayed(compose, hasText(summary))
            compose.onNodeWithContentDescription("Move Up next").assertDoesNotExist()
        } finally {
            order.edit().clear().apply { before.forEach { (k, v) -> putString(k, v as String) } }.commit()
            prefs.edit().apply { if (original == null) remove("bookshelf") else putBoolean("bookshelf", original) }.commit()
        }
    }
}
