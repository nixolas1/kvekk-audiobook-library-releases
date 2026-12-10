package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.sources.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class CoverSearchSheetTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun selectCatalogArtworkAndSaveOnlyOnConfirmation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName in setOf("app.mybooks.coverqa", "app.mybooks.redesignqa"))
        val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        val dir = File(context.cacheDir, "cover-search-fixture").apply { mkdirs() }
        val original = Book(id = "lantern", title = "The Lantern Keeper", author = "Rowan Vale",
            coverUrl = "https://example.org/original", narrator = "Original narrator", positionMs = 5800)
        val candidates = listOf("Catalog edition", "Public catalog").mapIndexed { i, provider ->
            val image = File(dir, "sample-$i.jpg")
            instrumentation.context.assets.open("website-fixtures/cover-$i.jpg").use { input -> image.outputStream().use(input::copyTo) }
            CoverCandidate(image.toURI().toString(), original.title, original.author, provider, null, exactEdition = i == 0)
        }
        val search = CoverSearch(listOf(CoverSearchProvider("Fixture") { candidates }))
        val dao = db.library()
        var resultFile: File? = null
        try {
            runBlocking { dao.save(original) }
            var applied by mutableStateOf(false)
            compose.setContent {
                val scope = rememberCoroutineScope()
                DesignComponent(ThemeMode.LIGHT) {
                    CoverSearchSheet(original.discoveryBook(), search, false, null, {}, { chosen ->
                        scope.launch {
                            UserCoverStore(context, dao).replaceFromCatalog(original.id, chosen.image)
                            applied = true
                        }
                    }, {})
                }
            }
            val first = hasTestTag("cover_candidate") and hasText(candidates.first().provider) and isEnabled()
            DesignCapture.awaitDisplayed(compose, first)
            compose.onNodeWithTag("cover_apply").assertIsNotEnabled()
            compose.onNode(first).performClick()
            assertEquals(original, runBlocking { dao.book(original.id) })
            compose.onNodeWithTag("cover_apply").assertIsEnabled()
            DesignCapture.capture(compose, "cover-search-selected-light", hasText("Selected"),
                "Synthetic catalog matches with one selected, before confirming", ThemeMode.LIGHT, "cover-search", "component")
            compose.onNodeWithTag("cover_apply").performClick()
            compose.waitUntil(10_000) { applied }
            val saved = runBlocking { dao.book(original.id)!! }
            assertTrue(isUserCover(saved.coverUrl))
            resultFile = File(android.net.Uri.parse(saved.coverUrl).path!!)
            assertTrue(resultFile.isFile)
            assertEquals(original.copy(coverUrl = saved.coverUrl), saved)
        } finally { resultFile?.delete(); dir.deleteRecursively(); db.close() }
    }

    @Test fun offlineSearchKeepsPickerCancelAndRetryAvailable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName in setOf("app.mybooks.coverqa", "app.mybooks.redesignqa"))
        var local = false
        var dismissed = false
        var requests = 0
        val search = CoverSearch(listOf(CoverSearchProvider("Sample catalog") { requests++; error("Offline") }))
        compose.setContent {
            DesignComponent(ThemeMode.DARK) {
                CoverSearchSheet(CatalogBook("qa", "one", "Sample book", "Sample author"), search, false, null,
                    { local = true }, { fail("Offline result cannot be applied") }, { dismissed = true })
            }
        }
        DesignCapture.awaitDisplayed(compose, hasText("No covers available"))
        compose.onNodeWithText("Search again").performClick()
        compose.waitUntil { requests == 2 }
        compose.onNodeWithTag("cover_local").performClick()
        compose.onNodeWithTag("cover_apply").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertTrue(local); assertTrue(dismissed) }
    }
}
