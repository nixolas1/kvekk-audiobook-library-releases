package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import app.mybooks.assistant.AssistantMode
import app.mybooks.assistant.NanoStatus
import androidx.compose.runtime.mutableStateOf
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.data.ThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Drives the sheet with a fake model call; the native engine and the suggestion rules are exercised elsewhere. */
class LibraryAssistantSheetTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val alphaTitle = "Alpha Lantern: A Harbour Keeper's Slow and Unhurried Mystery"
    private val books = listOf(
        Book(id = "assistant-alpha", title = alphaTitle, author = "Ada Reader", narrator = "Nora Voice",
            description = "A harbour keeper's slow mystery."),
        Book(id = "assistant-bravo", title = "Bravo Harbor", author = "Ben Writer",
            description = "A harbour mystery with a slow, cosy beginning."),
        Book(id = "assistant-delta", title = "Delta", author = "Dee Writer", durationMs = 3_600_000),
        Book(id = "assistant-charlie", title = "Charlie Orchard", author = "Cy Author", positionMs = 30_000, narrator = "Nora Voice",
            description = "Harbour lights and a long walk home.",
            tracks = listOf(AudioTrack("file:///none.mp3", "One", 60_000))),
    )
    private val resultRows get() = hasClickAction() and hasAnyDescendant(hasContentDescription("Add", substring = true))
    private val listActions get() = hasContentDescription("Add", substring = true) and hasClickAction()
    private fun exists(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    private fun until(condition: () -> Boolean) = compose.waitUntil(10_000, condition)
    private fun setContent(status: suspend () -> NanoStatus = { NanoStatus.READY }, generate: suspend (String) -> String? = { null }, onBook: (Book) -> Unit = {}, onManage: (Book) -> Unit = {}) {
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface {
            LibraryAssistantSheetContent(books, emptyList(), onBook = onBook, onManageBookLists = onManage, onDismiss = { fail("Opening details must keep results") }, status = status, generate = generate)
        } } }
    }
    private fun blockingModel(started: AtomicBoolean, cancelled: AtomicBoolean, gate: CompletableDeferred<String>): suspend (String) -> String? = {
        started.set(true)
        try { gate.await() } catch (e: CancellationException) { cancelled.set(true); throw e }
    }

    @Test fun absentModelStillProducesBasicResultsThatUseExistingPathsAndNoModelSetup() {
        val modelCalls = AtomicInteger(0)
        var opened: Book? = null
        var managed: Book? = null
        setContent(status = { NanoStatus.UNAVAILABLE }, generate = { modelCalls.incrementAndGet(); null }, onBook = { opened = it }, onManage = { managed = it })
        compose.onNodeWithText("Find my next listen").performClick()
        until { exists(hasText("Recommended next")) }
        compose.runOnIdle {
            assertEquals(0, modelCalls.get())
            assertNull("Opening a book stays an explicit action", opened)
        }
        compose.onAllNodes(resultRows).onFirst().performClick()
        compose.runOnIdle { assertNotNull(opened); assertTrue(books.any { it.id == opened!!.id }) }
        compose.onAllNodes(listActions).onFirst().performClick()
        compose.runOnIdle { assertNotNull(managed) }
        compose.onAllNodesWithText("Download model").assertCountEquals(0)
        compose.onAllNodes(hasText("On-device model", substring = true)).assertCountEquals(0)
        compose.onAllNodes(hasText("Basic suggestion", substring = true)).assertCountEquals(0)
    }

    @Test fun noModelOffersKeywordListsAndHidesModelOnlyOptions() {
        val checks = AtomicInteger()
        var saved: Set<String>? = null
        compose.setContent { AppTheme(ThemeMode.DARK) { Surface {
            LibraryAssistantSheetContent(books, emptyList(), {}, {}, {}, onSaveSuggestedList = { _, ids -> saved = ids },
                status = { checks.incrementAndGet(); NanoStatus.UNAVAILABLE }, generate = { error("No model") })
        } } }
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("Mood").assertDoesNotExist()
        compose.onNodeWithText("Summary").assertDoesNotExist()
        compose.onNodeWithText("Resume").performClick()
        compose.onNodeWithText("List").performClick()
        compose.onNodeWithText("Keyword (optional)").assertExists()
        compose.onNode(hasSetTextAction()).performTextInput("harbour")
        compose.onNodeWithText("Build list").performClick()
        until { exists(hasText("Save list")) }
        compose.onNodeWithText("Save list").performClick()
        compose.onNodeWithText("3 books selected").assertExists()
        compose.onNode(hasText("Bravo Harbor") and isToggleable()).performClick()
        compose.onNodeWithText("Save").performClick()
        until { saved != null }
        compose.runOnIdle {
            assertEquals(setOf("assistant-alpha", "assistant-charlie"), saved)
            assertEquals(1, checks.get())
        }
    }

    @Test fun returningFromADetailKeepsResultsAndUpdatedLibraryDropsRemovedRows() {
        val calls = AtomicInteger()
        val current = mutableStateOf(books)
        val showDetail = mutableStateOf(false)
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface {
            LibraryAssistantSheetContent(current.value, emptyList(), { showDetail.value = true }, {}, { fail("Sheet dismissed") },
                status = { NanoStatus.READY }, generate = { calls.incrementAndGet(); "1,2,3" })
            if (showDetail.value) BookDetailSheet({ showDetail.value = false }) {
                androidx.compose.material3.TextButton(onClick = { showDetail.value = false }) { androidx.compose.material3.Text("Back from detail") }
            }
        } } }
        compose.onNodeWithText("Find my next listen").performClick()
        until { exists(hasText("Bravo Harbor")) }
        compose.onNodeWithText("Bravo Harbor").performClick()
        compose.onNodeWithText("Back from detail").performClick()
        compose.onNodeWithText("Bravo Harbor").assertExists()
        compose.runOnIdle { current.value = books.filterNot { it.id == "assistant-bravo" } }
        compose.onNodeWithText("Bravo Harbor").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, calls.get()) }
    }

    @Test fun libraryOnlyModesNeverConsultTheModel() {
        val modelCalls = AtomicInteger(0)
        var opened: Book? = null
        setContent(generate = { modelCalls.incrementAndGet(); null }, onBook = { opened = it })
        compose.onNodeWithText("Short").performClick()
        until { exists(hasText("Delta")) }
        compose.onNodeWithText(AssistantMode.SIMILAR.label).performClick()
        compose.onNodeWithText("Find similar books").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextInput("ada")
        until { exists(hasText(alphaTitle)) }
        compose.onNodeWithText(alphaTitle).performClick()
        compose.onNodeWithText("Ada Reader").assertExists()
        until { exists(hasText("Similar to", substring = true)) }
        compose.onAllNodes(resultRows).onFirst().performClick()
        compose.runOnIdle { assertEquals("assistant-charlie", opened?.id) }
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText(AssistantMode.RESUME.label).performClick()
        until { exists(hasText("Pick up where you stopped")) }
        compose.runOnIdle { assertEquals("Similar, short and resume results come from the library alone", 0, modelCalls.get()) }
    }

    @Test fun seedPickerSearchesTitlesAndAuthorsAndDropsTheSelectionWhenEdited() {
        val modelCalls = AtomicInteger(0)
        setContent(generate = { modelCalls.incrementAndGet(); "A keeper's mystery." })
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText(AssistantMode.SUMMARY.label).performClick()
        compose.onNodeWithText("Summarize").assertIsNotEnabled()
        val field = compose.onNode(hasSetTextAction())
        field.performTextInput("cy")
        until { exists(hasText("Charlie Orchard")) }
        compose.onNodeWithText("Charlie Orchard").performClick()
        compose.onNodeWithText("Cy Author").assertExists()
        compose.onNodeWithText("Summarize").assertIsEnabled()
        field.performTextReplacement("orchard")
        compose.onNodeWithText("Choose from your library").assertExists()
        compose.onNodeWithText("Summarize").assertIsNotEnabled()
        compose.onNodeWithText("Charlie Orchard").performClick()
        compose.onNodeWithText("Summarize").assertIsEnabled().performClick()
        until { exists(hasText("A keeper's mystery.", substring = true)) }
        compose.onNode(hasText("A keeper's mystery.", substring = true))
            .assert(hasText("AI summary of the description. It may contain errors.", substring = true))
        compose.onNodeWithText("About Charlie Orchard").assertExists()
        compose.runOnIdle { assertEquals(1, modelCalls.get()) }
        field.performTextReplacement("zzz")
        until { exists(hasText("No books match \"zzz\".", substring = true)) }
    }

    @Test fun moodNeedsAQueryAndChangingItCancelsTheRunningSuggestion() {
        val started = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        setContent(generate = blockingModel(started, cancelled, CompletableDeferred()))
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText(AssistantMode.MOOD.label).performClick()
        compose.onNodeWithText("Match my mood").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("harbour")
        compose.onNodeWithText("Match my mood").assertIsEnabled().performClick()
        until { started.get() }
        compose.onNode(hasSetTextAction()).performTextReplacement("slow")
        until { cancelled.get() }
        compose.onNodeWithText("Match my mood").assertIsEnabled()
        compose.onAllNodes(hasText("Mood: harbour")).assertCountEquals(0)
    }

    @Test fun leavingTheForegroundCancelsTheRunningSuggestion() {
        val started = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        setContent(generate = blockingModel(started, cancelled, CompletableDeferred()))
        compose.onNodeWithText("Find my next listen").performClick()
        until { started.get() }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        until { cancelled.get() }
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText("Find my next listen").assertIsEnabled()
    }
}
