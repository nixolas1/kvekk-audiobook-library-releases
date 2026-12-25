package app.mybooks

import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.data.*
import app.mybooks.ui.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class LibraryListsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp

    @Test fun emptyLibraryKeepsListChoicesAndCreationAvailable() {
        compose.setContent { AppTheme(ThemeMode.DARK) { Surface {
            LibraryListSelectorSheet(emptyList(), emptyList(), emptyList(), null, {}, {}, {}, { _, _ -> }, {})
        } } }
        compose.onNodeWithText("All lists").assertIsDisplayed()
        compose.onNodeWithText("Default").assertIsDisplayed()
        compose.onAllNodesWithText("0 books").assertCountEquals(2)
        compose.onNodeWithText("New list").assertIsDisplayed()
        compose.onNodeWithText("Edit").assertIsDisplayed()
    }

    @Test fun overlappingListsCanBeChosenWithoutMovingBook() {
        var result: Set<String>? = null
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface {
            BookListsDialog("A book", listOf(LibraryList("one", "Weekend"), LibraryList("two", "Favourites")), setOf("one"), {}, { result = it }, {})
        } } }
        compose.onNodeWithText("Favourites").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.runOnIdle { assertEquals(setOf("one", "two"), result) }
    }

    @Test fun creatingNewListInsideBookListsDialogAutoChecksIt() {
        var result: Set<String>? = null
        val listsState = androidx.compose.runtime.mutableStateOf(listOf(LibraryList("one", "Weekend")))
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface {
            BookListsDialog("A book", listsState.value, setOf("one"), {}, { result = it }, { name ->
                listsState.value = listsState.value + LibraryList("created-id", name)
            })
        } } }
        compose.onNodeWithText("New list").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Roadtrip")
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Roadtrip").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Done").performClick()
        compose.runOnIdle { assertEquals(setOf("one", "created-id"), result) }
    }

    @Test fun finishedDisclosureRequiresExplicitReversal() {
        var calls = 0
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface { FinishedDisclosure({ calls++ }) } } }
        compose.onNodeWithText("Mark as unfinished").assertDoesNotExist()
        compose.onNodeWithText("Finished").performClick()
        compose.runOnIdle { assertEquals(0, calls) }
        compose.onNodeWithText("Mark as unfinished").performClick()
        compose.runOnIdle { assertEquals(1, calls) }
    }

    /** Intentionally retains only isolated QA data for an Argent walk through the real Activity. */
    @Test fun seedNativeLibraryReview() = runBlocking {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        app.welcome.finish(skipped = true)
        // Remove only this fixture's records; retain unrelated QA books, grants and lists.
        app.library.dao.allBooks().filter { it.id.startsWith("list-review-") }.forEach { app.library.dao.removeBook(it) }
        val fixturePrefs = app.getSharedPreferences("library-lists-review-fixture", 0)
        fixturePrefs.getStringSet("owned-list-ids", emptySet()).orEmpty().forEach { app.library.deleteList(it) }
        app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.DARK, librarySort = LibrarySort.ADDED))
        app.getSharedPreferences("library_display", 0).edit().putBoolean("series", false).remove("excluded_source_ids").commit()
        val sound = File(app.filesDir, "lists-review.wav")
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { input -> sound.outputStream().use(input::copyTo) }
        val assets = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets
        val fixtureBooks = org.json.JSONArray(assets.open("website-fixtures/books.json").bufferedReader().use { it.readText() })
        repeat(minOf(6, fixtureBooks.length())) { index ->
            val item = fixtureBooks.getJSONObject(index)
            val title = item.getString("title")
            val author = item.getString("author")
            val cover = File(app.filesDir, "lists-cover-$index.jpg")
            assets.open("website-fixtures/" + item.getString("cover")).use { input -> cover.outputStream().use(input::copyTo) }
            app.library.dao.save(Book(id = "list-review-$index", title = title, author = author, coverUrl = cover.toURI().toString(),
                addedAt = 100L - index, tracks = if (index == 1 || index == 3) emptyList() else listOf(AudioTrack(sound.toURI().toString(), "Chapter 1", durationMs = 4000)),
                durationMs = 4000, positionMs = if (index == 0) 1400 else 0, finished = index == 4))
        }
        val weekend = app.library.createList("Classics")
        val favourites = app.library.createList("Philosophy")
        fixturePrefs.edit().putStringSet("owned-list-ids", setOf(weekend.id, favourites.id)).commit()
        app.library.setBookLists("list-review-0", setOf(weekend.id, favourites.id))
        app.library.setBookLists("list-review-2", setOf(weekend.id))
        assertEquals(6, app.library.dao.allBooks().count { it.id.startsWith("list-review-") })
    }
}
