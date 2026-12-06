package app.mybooks.ui

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.playback.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ChapterNumberingTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun prepareDarkWindow() = compose.runOnUiThread {
        compose.activity.enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
    }

    @Test fun numberingDisclosurePersistsAndPreservesSelection() {
        check(compose.activity.packageName == "app.mybooks.redesignqa")
        prepareDarkWindow()
        val prefs = compose.activity.getSharedPreferences("chapter-numbering-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store = ChapterNumberingStore(prefs)
        val raw = listOf(AudioChapter("Spoken title", 0, 0, 14000), AudioChapter("Introduction", 0, 14000, 20000),
            AudioChapter("Original first chapter", 0, 20000, 80000), AudioChapter("Original second chapter", 1, 0, 60000))
        var config by mutableStateOf(store.read("a"))
        var selected = -1
        compose.setContent {
            DesignComponent(ThemeMode.DARK) {
                ChapterSheet(chapterRows(config.project(raw), listOf(80000L, 60000L)), 2, true, {},
                    onSelect = { selected = it }, numbering = config, onNumberingChange = {
                        config = it.bounded(raw.size); store.write("a", config)
                    })
            }
        }
        fun capture(name: String, ready: String) = DesignCapture.capture(compose, name, hasText(ready),
            readyState = "Standalone ChapterSheet component window: $ready; synthetic chapter data", theme = ThemeMode.DARK,
            fixtureCase = "chapter-numbering", captureScope = "full-screen")
        compose.onNodeWithTag("chapter-sheet-list").performScrollToIndex(0)
        compose.onNodeWithText("Spoken title").assertIsDisplayed()
        compose.onNodeWithText("Intro chapters").assertDoesNotExist()
        capture("chapter-numbering-original", "Spoken title")
        compose.onNodeWithText("Chapter numbering").performClick()
        compose.onNodeWithText("Intro chapters").assertIsDisplayed()
        capture("chapter-numbering-expanded", "Intro chapters")
        repeat(2) { compose.onNodeWithContentDescription("More intro chapters").performClick() }
        compose.onNodeWithText("Intro 1").assertIsDisplayed()
        compose.onNodeWithText("Intro 2").assertIsDisplayed()
        compose.onNodeWithText("Chapter 1").assertIsDisplayed()
        capture("chapter-numbering-two-intros", "Chapter 1")
        compose.onNodeWithText("Chapter 1").performClick()
        compose.runOnIdle {
            assertEquals(2, selected)
            assertEquals(20000L, raw[selected].startMs)
            assertEquals(0, raw[selected].trackIndex)
            assertEquals(60000L, raw[selected].endMs!! - raw[selected].startMs)
            assertEquals(ChapterNumbering(2), ChapterNumberingStore(prefs).read("a"))
            assertEquals(ChapterNumbering(), ChapterNumberingStore(prefs).read("b"))
        }
        repeat(2) { compose.onNodeWithContentDescription("Fewer intro chapters").performClick() }
        compose.onNodeWithText("Spoken title").assertIsDisplayed()
        compose.onNodeWithText("Original first chapter").assertIsDisplayed()
        compose.runOnIdle { assertEquals(ChapterNumbering(), ChapterNumberingStore(prefs).read("a")) }
        prefs.edit().clear().commit()
    }

    @Test fun numberingDisclosureStaysReachableWhenOpeningAtLaterChapter() {
        check(compose.activity.packageName == "app.mybooks.redesignqa")
        prepareDarkWindow()
        val chapters = (1..30).map { AudioChapter("Original chapter $it", 0, (it - 1) * 60_000L, it * 60_000L) }
        var numbering by mutableStateOf(ChapterNumbering())
        compose.setContent {
            DesignComponent(ThemeMode.DARK) {
                ChapterSheet(chapterRows(chapters, listOf(1_800_000L)), 25, false, {},
                    numbering = numbering, onNumberingChange = { numbering = it.bounded(chapters.size) }, onSelect = {})
            }
        }
        compose.onNodeWithText("Original chapter 26").assertIsDisplayed()
        compose.onNodeWithText("Chapter numbering").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("More intro chapters").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("Original chapter 26").assertIsDisplayed()
        DesignCapture.capture(compose, "chapter-numbering-later-chapter", hasText("Intro chapters"),
            "Standalone ChapterSheet component window at chapter 26 of 30; numbering counter remains fixed and reachable",
            ThemeMode.DARK, fixtureCase = "chapter-numbering", captureScope = "full-screen")
    }
    @Test fun chapterHeaderFollowsFingerBeforeReleaseAndCancelledDragReturns() {
        check(compose.activity.packageName == "app.mybooks.redesignqa")
        prepareDarkWindow()
        val chapters = (1..30).map { AudioChapter("Sample chapter $it", 0, (it - 1) * 60_000L, it * 60_000L) }
        var dismissed = false
        compose.setContent {
            DesignComponent(ThemeMode.DARK) {
                ChapterSheet(chapterRows(chapters, listOf(1_800_000L)), 2, false, { dismissed = true }, onSelect = {})
            }
        }
        compose.waitForIdle()
        val header = compose.onNodeWithTag("chapter-sheet-header", useUnmergedTree = true)
        val before = header.fetchSemanticsNode().boundsInRoot.top
        header.performTouchInput {
            down(center)
            repeat(8) { moveTo(center + Offset(0f, (it + 1) * 22f), 40) }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        val during = header.fetchSemanticsNode().boundsInRoot.top
        assertTrue("Chapter sheet must move while the pointer is still down", during > before + 60f)
        DesignCapture.capture(compose, "chapter-sheet-mid-drag-dark", hasText("Chapters"),
            "Standalone native ChapterSheet with synthetic sample chapters; pointer held down after 176px downward movement",
            ThemeMode.DARK, fixtureCase = "chapter-drag", captureScope = "component")
        header.performTouchInput { cancel() }
        compose.waitForIdle()
        assertFalse(dismissed)
        assertEquals(before, header.fetchSemanticsNode().boundsInRoot.top, 2f)
    }

}
