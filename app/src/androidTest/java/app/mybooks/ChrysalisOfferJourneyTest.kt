package app.mybooks

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignComponent
import app.mybooks.design.DesignCapture
import app.mybooks.sources.*
import app.mybooks.ui.*
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Opens the actual Audible detail sheet; its automatic source lookup must find ABB without More results. */
class ChrysalisOfferJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun audibleDetailsAutomaticallyOfferOnlyMatchingChrysalisRecording() {
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa"))
        val seed = CatalogBook("audible", "QA_CHRYSALIS", "Chrysalis: The Antventure Begins: A LitRPG Adventure",
            "RinoZ", series = "Chrysalis #1")
        // A URL makes this deterministic even if ABB's add-on has not been installed in this QA profile.
        // onDownload is intercepted below: this test never transfers audio or mutates the library.
        val abb = CatalogBook("audiobookbay", "qa-chrysalis-one", "Chrysalis Book 1 - The Antventure Begins", "RinoZ",
            narrator = "ABB fixture reader", durationMs = 3_600_000, sizeBytes = 12_345_678,
            audioUrl = "https://fixture.invalid/chrysalis.m4b")
        val decoys = listOf(
            abb.copy(id = "wrong-volume", title = "Chrysalis Book 2 - The Antventure Begins", narrator = "Wrong volume reader"),
            abb.copy(id = "wrong-author", author = "Another Author", narrator = "Wrong author reader"),
            abb.copy(id = "wrong-title", title = "Chrysalis Book 1 - The Antventure Continues", narrator = "Wrong title reader"),
            abb.copy(id = "bundle", title = "Chrysalis Books 1-3 - The Antventure Begins", narrator = "Bundle reader"),
        )
        val queries = CopyOnWriteArrayList<String>()
        val downloads = CopyOnWriteArrayList<CatalogBook>()
        compose.setContent {
            CompositionLocalProvider(LocalDetailCatalogLoader provides { query: String ->
                queries += query
                CatalogSearchBatch(decoys + abb, emptyMap(), 0)
            }) {
                DesignComponent(ThemeMode.LIGHT) {
                    DiscoverDetail(app, groupCatalog(listOf(seed)).single(),
                        listOf(SourceInfo("audible", "Audible", "", true), SourceInfo("audiobookbay", "AudiobookBay", "", true)),
                        emptyList(), emptyList(), {}, onSave = {}, onFollow = {}, onDownload = { downloads += it },
                        onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {})
                }
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("ABB fixture reader").fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { assertEquals(listOf("The Antventure Begins"), queries.toList()) }
        compose.onNodeWithText("ABB fixture reader").performScrollTo().assertIsDisplayed()
        decoys.forEach { compose.onNodeWithText(it.narrator!!).assertDoesNotExist() }
        compose.onAllNodesWithText("No confirmed match", substring = true).assertCountEquals(0)
        DesignCapture.capture(compose, "chrysalis-abb-automatic-match-light", hasText("ABB fixture reader"),
            "Audible Chrysalis details after automatic catalog lookup; matching ABB recording visible; decoys rejected",
            ThemeMode.LIGHT, "chrysalis-auto-offer", "full-screen")
        // This is the normal recording action, not a manual source-search or More results action.
        compose.onNode(hasText("Download") and hasClickAction() and hasAnyAncestor(hasTestTag("detail-source-card-audiobookbay"))).performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, downloads.size)
            val offered = downloads.single()
            assertEquals(abb.sourceId, offered.sourceId)
            assertEquals(abb.id, offered.id)
            assertEquals(abb.title, offered.title)
            assertEquals(abb.author, offered.author)
            assertEquals(abb.narrator, offered.narrator)
            assertEquals(abb.durationMs, offered.durationMs)
            assertEquals(abb.sizeBytes, offered.sizeBytes)
            assertEquals(listOf("The Antventure Begins"), queries.toList())
        }
    }
}
