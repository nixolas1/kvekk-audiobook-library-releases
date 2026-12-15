package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.data.Book
import app.mybooks.data.ThemeMode
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** Drives the review with a fake repository callback; the createSuggestedList transaction is exercised elsewhere. */
class SaveSuggestedListTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val books = listOf(
        Book(id = "list-alpha", title = "Alpha Lantern", author = "Ada Reader"),
        Book(id = "list-bravo", title = "Bravo Harbor", author = "Ben Writer"),
        Book(id = "list-charlie", title = "Charlie Orchard", author = "Cy Author"),
    )
    private val saved get() = "Saved \"Rainy weekends\""
    private val failure get() = hasText("The list couldn't be saved. Try again.")
    private fun exists(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    private fun until(condition: () -> Boolean) = compose.waitUntil(10_000, condition)
    private fun setContent(name: String = "Rainy weekends", list: List<Book> = books, onSave: suspend (String, Set<String>) -> Unit) {
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface { SaveSuggestedList(name, list, onSave) } } }
    }

    @Test fun savesTheReviewedNameAndPicksOnlyOnExplicitSave() {
        val writes = mutableListOf<Pair<String, Set<String>>>()
        setContent(onSave = { name, ids -> writes += name to ids })
        compose.onNodeWithText("Save list").performClick()
        compose.onNode(hasSetTextAction()).assert(hasText("Rainy weekends"))
        compose.onNodeWithText("3 books selected").assertExists()
        compose.onNodeWithText("Alpha Lantern").assertIsOn()
        compose.runOnIdle { assertEquals("Opening the review writes nothing", 0, writes.size) }
        compose.onNodeWithText("Bravo Harbor").performClick().assertIsOff()
        compose.onNodeWithText("2 books selected").assertExists()
        compose.onNode(hasSetTextAction()).performTextReplacement("  Rainy weekends  ")
        compose.onNodeWithText("Save").performClick()
        until { exists(hasText(saved)) }
        compose.onAllNodesWithText("Save list").assertCountEquals(0)
        compose.onAllNodesWithText("Rainy weekends", substring = true).assertCountEquals(1)
        compose.runOnIdle { assertEquals(listOf("Rainy weekends" to setOf("list-alpha", "list-charlie")), writes) }
    }

    @Test fun cancellingAndEmptySelectionsNeverWrite() {
        val writes = AtomicInteger()
        setContent(onSave = { _, _ -> writes.incrementAndGet() })
        compose.onNodeWithText("Save list").performClick()
        compose.onNodeWithText("Bravo Harbor").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("2 books selected").assertDoesNotExist()
        compose.onNodeWithText("Save list").assertExists()
        compose.onNodeWithText("Save list").performClick()
        compose.onNodeWithText("3 books selected").assertExists()
        books.forEach { compose.onNodeWithText(it.title).performClick() }
        compose.onNodeWithText("0 books selected").assertExists()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText(saved).assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, writes.get()) }
    }

    @Test fun theSuggestedNameFollowsListNameRules() {
        val writes = AtomicInteger()
        setContent(name = "Default", onSave = { _, _ -> writes.incrementAndGet() })
        compose.onNodeWithText("Save list").performClick()
        compose.onNodeWithText("Choose a name other than Default or All lists.").assertExists()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextReplacement("   ")
        compose.onNodeWithText("Use a list name between 1 and 80 characters.").assertExists()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextReplacement("  Ember evenings  ")
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        until { exists(hasText("Saved \"Ember evenings\"")) }
        compose.runOnIdle { assertEquals(1, writes.get()) }
    }

    @Test fun aFailedSaveKeepsTheReviewForRetryAndSubmitsOnce() {
        val calls = AtomicInteger()
        val gates = Array(2) { CompletableDeferred<Unit>() }
        setContent(onSave = { _, _ -> gates[calls.getAndIncrement()].await() })
        compose.onNodeWithText("Save list").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("Saving…").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").assertIsNotEnabled()
        compose.runOnIdle { assertEquals("A second Save while in flight never reaches the repository", 1, calls.get()) }
        gates[0].completeExceptionally(IOException("disk"))
        until { exists(failure) }
        compose.onNode(hasSetTextAction()).assert(hasText("Rainy weekends"))
        compose.onNodeWithText("3 books selected").assertExists()
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        until { calls.get() == 2 }
        gates[1].complete(Unit)
        until { exists(hasText(saved)) }
        compose.onAllNodes(failure).assertCountEquals(0)
    }

    @Test fun playbackUpdatesKeepTheReviewAndSavedConfirmation() {
        var list by mutableStateOf(books)
        val writes = AtomicInteger()
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface {
            SaveSuggestedList("Rainy weekends", list) { _, _ -> writes.incrementAndGet() }
        } } }
        compose.onNodeWithText("Save list").performClick()
        compose.onNodeWithText("Bravo Harbor").performClick()
        compose.runOnIdle { list = books.map { it.copy(positionMs = 5000) } }
        compose.onNodeWithText("2 books selected").assertExists()
        compose.onNodeWithText("Save").performClick()
        until { exists(hasText(saved)) }
        compose.runOnIdle { list = books.map { it.copy(positionMs = 6000) } }
        compose.onNodeWithText(saved).assertExists()
        compose.onNodeWithText("Save list").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, writes.get()) }
    }

    @Test fun aDifferentDraftStartsOver() {
        var name by mutableStateOf("Rainy weekends")
        var list by mutableStateOf(books)
        val writes = AtomicInteger()
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface { SaveSuggestedList(name, list) { _, _ -> writes.incrementAndGet() } } } }
        compose.onNodeWithText("Save list").performClick()
        compose.onNodeWithText("Save").performClick()
        until { exists(hasText(saved)) }
        compose.runOnIdle { name = "Harbour mysteries"; list = books.take(2) }
        compose.onNodeWithText(saved).assertDoesNotExist()
        compose.onNodeWithText("Save list").assertExists()
        compose.onNodeWithText("Save list").performClick()
        compose.onNode(hasSetTextAction()).assert(hasText("Harbour mysteries"))
        compose.onNodeWithText("2 books selected").assertExists()
        compose.runOnIdle { assertEquals(1, writes.get()) }
    }

    @Test fun longListsKeepTheActionsReachable() {
        val many = (1..8).map { Book(id = "list-$it", title = "Book $it", author = "Author $it") }
        setContent(name = "Eight", list = many) { _, _ -> }
        compose.onNodeWithText("Save list").performClick()
        compose.onNodeWithText("8 books selected").assertExists()
        compose.onNodeWithText("Save").assertIsDisplayed()
        compose.onNodeWithText("Cancel").assertIsDisplayed()
    }
}
