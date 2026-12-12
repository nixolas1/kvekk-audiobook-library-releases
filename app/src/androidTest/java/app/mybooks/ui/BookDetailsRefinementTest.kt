package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.geometry.Offset
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.DiscoveryTarget
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Focused rendering fixtures; no provider calls, account access or library writes. */
class BookDetailsRefinementTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Before fun isolatedPackageOnly() {
        assumeTrue(InstrumentationRegistry.getInstrumentation().targetContext.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa"))
    }

    private fun capture(name: String, ready: SemanticsMatcher, theme: ThemeMode = ThemeMode.DARK) = DesignCapture.capture(
        compose, name, ready, "Synthetic catalog fixture: " + name.removeSuffix(".png"), theme, captureScope = "component")

    @Test fun commaSeparatedAuthorsHaveIndependentBrowseActions() {
        val targets = mutableListOf<DiscoveryTarget>()
        val book = CatalogBook("fixture", "fixture", "Good Omens", "Neil Gaiman, Terry Pratchett")
        compose.setContent {
            DesignComponent(ThemeMode.DARK) { BookDetailHeader(book, onBrowseTarget = { targets += it }) }
        }
        compose.onNode(hasText("Neil Gaiman,") and hasClickAction()).assertIsDisplayed().performClick()
        compose.onNode(hasText("Terry Pratchett") and hasClickAction()).assertIsDisplayed().performClick()
        compose.onNode(hasText("Neil Gaiman,") and hasClickAction()).performTouchInput {
            click(Offset(center.x, height - 1f))
        }
        compose.onNode(hasText("Terry Pratchett") and hasClickAction()).performTouchInput {
            click(Offset(center.x, 1f))
        }
        capture("book-details-authors.png", hasText("Neil Gaiman,"))
        compose.runOnIdle {
            assertEquals(listOf(
                DiscoveryTarget("author", "Neil Gaiman"), DiscoveryTarget("author", "Terry Pratchett"),
                DiscoveryTarget("author", "Neil Gaiman"), DiscoveryTarget("author", "Terry Pratchett")), targets)
        }
    }

    @Test fun metadataRowsCenterItemsWithAlignedHeadersAndLongNames() {
        val targets = mutableListOf<DiscoveryTarget>()
        val book = CatalogBook("audible.owned", "B000000001", "A Lantern", "Alexandria Montgomery-Wellington",
            narrator = "Christopher Alexander Bellweather", audibleRating = 4.8, audibleRatingCount = 1234,
            audibleUrl = "https://www.audible.com/pd/B000000001")
        compose.setContent { DesignComponent(ThemeMode.DARK) {
            Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                BookDetailHeader(book, onBrowseTarget = { targets += it })
                BookDetailFacts(listOf("Length" to "12 h", "Released" to "Sep 15, 2026"), book)
            }
        } }
        val author = compose.onNodeWithText("By").fetchSemanticsNode().boundsInRoot
        val narrator = compose.onNodeWithText("Narrated by").fetchSemanticsNode().boundsInRoot
        val length = compose.onNodeWithText("Length").fetchSemanticsNode().boundsInRoot
        val release = compose.onNodeWithText("Released").fetchSemanticsNode().boundsInRoot
        val rating = compose.onNodeWithText("Audible").fetchSemanticsNode().boundsInRoot
        val authorName = compose.onNodeWithText(book.author).fetchSemanticsNode().boundsInRoot
        val narratorName = compose.onNodeWithText(book.narrator!!).fetchSemanticsNode().boundsInRoot
        val duration = compose.onNodeWithText("12 h").fetchSemanticsNode().boundsInRoot
        val releaseDate = compose.onNodeWithText("Sep 15, 2026").fetchSemanticsNode().boundsInRoot
        val stars = compose.onNodeWithContentDescription("4.8 out of 5 stars").fetchSemanticsNode().boundsInRoot
        val count = compose.onNodeWithContentDescription("1234 ratings on Audible").fetchSemanticsNode().boundsInRoot
        assertEquals(author.top, narrator.top, 1f)
        assertEquals(authorName.top, narratorName.top, 1f)
        assertEquals(author.center.x, authorName.center.x, 1f)
        assertEquals(narrator.center.x, narratorName.center.x, 1f)
        assertEquals(length.top, release.top, 1f)
        assertEquals(length.top, rating.top, 1f)
        assertEquals(duration.top, releaseDate.top, 1f)
        assertEquals(length.center.x, duration.center.x, 1f)
        assertEquals(release.center.x, releaseDate.center.x, 1f)
        assertEquals(release.center.x - length.center.x, rating.center.x - release.center.x, 1f)
        assertEquals(rating.center.x, (stars.left + count.right) / 2f, 1f)
        compose.onNode(hasText(book.narrator!!) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(listOf(DiscoveryTarget("narrator", book.narrator!!)), targets) }
        capture("book-details-centered-metadata.png", hasText("Narrated by"))
    }

    @Test fun audibleStarsAndCountReplaceGoodreadsUntilAudibleIsUnknown() {
        val book = mutableStateOf(CatalogBook("audible.owned", "B000000001", "Good Omens", "Neil Gaiman, Terry Pratchett",
            audibleRating = 4.8, audibleRatingCount = 1234, audibleUrl = "https://www.audible.com/pd/B000000001",
            goodreadsRating = 4.1, goodreadsRatingCount = 200, goodreadsUrl = "https://www.goodreads.com/book/show/1"))
        compose.setContent {
            DesignComponent(ThemeMode.DARK) {
                Column(Modifier.requiredWidth(360.dp).padding(horizontal = 24.dp, vertical = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    BookDetailHeader(book.value, onBrowseTarget = {})
                    BookDetailFacts(listOf("Length" to formatLength((8 * 60L + 35) * 60_000), "Released" to "Feb 24, 2026"), book.value)
                }
            }
        }
        compose.onNodeWithContentDescription("4.8 out of 5 stars").assertIsDisplayed()
        compose.onNodeWithContentDescription("1234 ratings on Audible").assertIsDisplayed().assertHasClickAction()
        capture("book-details-audible-rating.png", hasContentDescription("4.8 out of 5 stars"))
        compose.runOnIdle { book.value = book.value.copy(audibleRating = 4.6, audibleRatingCount = 26) }
        capture("book-details-audible-rating-context.png", hasContentDescription("4.6 out of 5 stars"))
        compose.runOnIdle { book.value = book.value.copy(audibleRating = null, audibleRatingCount = null, audibleUrl = null) }
        compose.onNodeWithContentDescription("4.1 out of 5 stars").assertIsDisplayed()
        compose.onNodeWithContentDescription("200 ratings on Goodreads").assertIsDisplayed().assertHasClickAction()
        capture("book-details-goodreads-fallback.png", hasContentDescription("4.1 out of 5 stars"))
    }

    @Test fun sourcesToggleAndRefreshRemainIndependent() {
        val expanded = mutableStateOf(false)
        var refreshes = 0
        compose.setContent {
            DesignComponent(ThemeMode.DARK) { Column {
                BookDetailSourcesHeader(expanded.value, false,
                    onToggle = { expanded.value = !expanded.value }, onRefresh = { refreshes++ })
                if (expanded.value) androidx.compose.material3.Text("Fixture source content")
            } }
        }
        compose.onNodeWithText("Fixture source content").assertDoesNotExist()
        compose.onNode(hasText("Sources") and hasClickAction()).performClick()
        compose.onNodeWithText("Fixture source content").assertIsDisplayed()
        compose.onNodeWithContentDescription("Refresh book sources").performClick()
        compose.runOnIdle { assertEquals(1, refreshes) }
        capture("book-details-sources-expanded.png", hasText("Fixture source content"))
        compose.onNode(hasText("Sources") and hasClickAction()).performClick()
        compose.onNodeWithText("Fixture source content").assertDoesNotExist()
    }

    private fun sourceMenu(source: String, item: String) {
        compose.onNodeWithContentDescription("More $source options").performClick()
        compose.onNodeWithText(item).performClick()
    }

    @Test fun downloadAndExactSourcePageUseSeparateActions() {
        var acquisitions = 0
        var openings = 0
        var moreResults = 0
        val landing = mutableStateOf<String?>("https://example.test/recording/42")
        val book = CatalogBook("audiobookbay", "42", "Fixture", "Author",
            language = "English", uploadDate = "2026-10-23", seeders = 0)
        compose.setContent {
            DesignComponent(ThemeMode.DARK) {
                BookDetailSourceCard(book, book, "ABB", false, false, landing.value, "Download from ABB",
                    onMoreResults = { moreResults++ }, onNarrator = {}, onCheckLibrary = {}, onSignIn = {},
                    onAcquire = { acquisitions++ }, onOpenSource = { openings++ })
            }
        }
        compose.onNodeWithText("Download").performClick()
        sourceMenu("ABB", "Open in ABB")
        sourceMenu("ABB", "More ABB results")
        compose.runOnIdle {
            assertEquals(1, acquisitions); assertEquals(1, openings); assertEquals(1, moreResults)
        }
        capture("book-details-abb-actions.png", hasText("Download"))
        compose.runOnIdle { landing.value = null }
        compose.onNodeWithContentDescription("More ABB options").performClick()
        compose.onNodeWithText("Open in ABB").assertDoesNotExist()
        DesignCapture.pressBack()
        compose.onNodeWithText("Download").assertHasClickAction()
    }

    @Test fun matchingSourceCardOmitsDuplicatedActionsButDiscoveryKeepsThem() {
        val suppressed = mutableStateOf(true)
        var downloads = 0
        var openings = 0
        val book = CatalogBook("audible.owned", "B000000001", "Fixture", "Author", language = "English", priceLabel = "USD 13.49 retail · 1 credit")
        compose.setContent { DesignComponent(ThemeMode.DARK) {
            Column(Modifier.padding(24.dp)) {
                BookDetailSourceCard(book, book, "Audible", true, true,
                    "https://www.audible.com/pd/B000000001", "Download from Audible",
                    onMoreResults = {}, onNarrator = {}, onCheckLibrary = {}, onSignIn = {},
                    onAcquire = {}, onOpenSource = { openings++ },
                    downloadAction = { androidx.compose.material3.Button(onClick = { downloads++ }) { androidx.compose.material3.Text("Download recording") } },
                    suppressAcquisition = suppressed.value)
            }
        } }
        compose.onNodeWithText("Download recording").assertDoesNotExist()
        compose.onNodeWithText("USD 13.49 retail · 1 credit").assertIsDisplayed()
        sourceMenu("Audible", "Recording details")
        compose.onNodeWithText("English").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("In your library").assertIsDisplayed()
        sourceMenu("Audible", "Open in Audible")
        compose.runOnIdle { assertEquals(1, openings); suppressed.value = false }
        compose.onNodeWithText("Download recording").performClick()
        compose.runOnIdle { assertEquals(1, downloads) }
    }

    @Test fun ownedAudiblePreorderKeepsStoreActionWithoutFormatsOrSizes() {
        var downloads = 0
        var opens = 0
        val book = CatalogBook("audible.owned", "B000000001", "Unintended Cultivator, Volume Ten", "Author", releaseDate = "2099-11-17")
        compose.setContent {
            DesignComponent(ThemeMode.LIGHT) {
                BookDetailSourceCard(book, book.copy(releaseDate = null), "Audible", true, true,
                    "https://www.audible.com/pd/B000000001", "Download from Audible",
                    onMoreResults = {}, onNarrator = {}, onCheckLibrary = {}, onSignIn = {},
                    onAcquire = { downloads++ }, onOpenSource = { opens++ },
                    downloadAction = { Text("Download HQ · 900 MB") })
            }
        }
        compose.onNodeWithText("Download HQ · 900 MB").assertDoesNotExist()
        compose.onNodeWithText("Download from Audible").assertDoesNotExist()
        compose.onNodeWithText("Available when released").assertIsDisplayed()
        sourceMenu("Audible", "Recording details")
        compose.onNodeWithText("Releases Nov 17, 2099").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        sourceMenu("Audible", "Open in Audible")
        compose.runOnIdle { assertEquals(0, downloads); assertEquals(1, opens) }
    }

    @Test fun unownedAudiblePreservesSignInAndLibraryCheckInsteadOfDownload() {
        val signedIn = mutableStateOf(false)
        val confirmed = mutableStateOf(false)
        val unavailable = mutableStateOf(false)
        var signIns = 0
        var checks = 0
        var acquisitions = 0
        var openings = 0
        val book = CatalogBook("audible", "B000000001", "Fixture", "Author")
        compose.setContent {
            DesignComponent(ThemeMode.LIGHT) {
                BookDetailSourceCard(book, book, "Audible", false, signedIn.value,
                    "https://www.audible.com/pd/B000000001", "Download from Audible",
                    onMoreResults = {}, onNarrator = {}, onCheckLibrary = { checks++ },
                    onSignIn = { signIns++ }, onAcquire = { acquisitions++ }, onOpenSource = { openings++ }, libraryAbsenceConfirmed = confirmed.value, libraryCheckUnavailable = unavailable.value)
            }
        }
        compose.onNodeWithText("Download from Audible").assertDoesNotExist()
        compose.onNodeWithText("Not connected").assertIsDisplayed()
        compose.onNodeWithText("Check library").performClick()
        compose.onNodeWithText("Buy").performClick()
        compose.runOnIdle { signedIn.value = true }
        compose.onNodeWithText("Check library").assertIsDisplayed()
        compose.onNodeWithText("Audible library status unknown.").assertIsDisplayed()
        compose.onNodeWithText("Check library").performClick()
        capture("book-details-unowned-audible.png", hasText("Audible library status unknown."), ThemeMode.LIGHT)
        compose.runOnIdle { unavailable.value = true }
        compose.onNodeWithText("Audible library unavailable. Check library to retry.").assertIsDisplayed()
        compose.onNodeWithText("Not in Audible library").assertDoesNotExist()
        compose.runOnIdle { confirmed.value = true }
        compose.onNodeWithText("Not in Audible library").assertIsDisplayed()
        capture("book-details-audible-confirmed-absence.png", hasText("Not in Audible library"), ThemeMode.LIGHT)
        compose.runOnIdle {
            assertEquals(1, signIns); assertEquals(1, checks)
            assertEquals(0, acquisitions); assertEquals(1, openings)
        }
    }

}
