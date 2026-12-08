package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import app.mybooks.data.Book
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.AudiobookApp
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.sources.*
import app.mybooks.sources.libby.LibbyLoan
import app.mybooks.sources.libro.LibroNativeUi
import app.mybooks.sources.libro.LibroSource
import app.mybooks.sources.libro.LibroAccountUi
import app.mybooks.ui.sources.NativeSourceUi
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Actual detail sheet with deterministic catalog/account boundaries, no provider traffic or library writes. */
class BookDetailSourceJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Before fun isolatedPackageOnly() {
        assumeTrue(compose.activity.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa", "app.mybooks.libbydesignqa"))
    }
    private val libby = CatalogBook("no.deichman.libby", "deichman:42", "The Lantern Library", "Mira Vale",
        narrator = "Libby reader", durationMs = 3_600_000, audioUrl = "https://fixture.invalid/loan.m4b", availabilityLabel = "Borrowed")
    private val older = CatalogBook("librofm", "9780000000001", libby.title, libby.author,
        narrator = "Same narrator", durationMs = 7_200_000, releaseDate = "2001-01-01", sourceUrl = "https://libro.fm/audiobooks/9780000000001",
        availabilityLabel = "Check edition and availability on Libro.fm", priceLabel = "USD 19.99")
    private val newer = older.copy(id = "9780000000002", releaseDate = "2020-01-01", durationMs = 10_800_000,
        sourceUrl = "https://libro.fm/audiobooks/9780000000002", priceLabel = "USD 24.99")
    private val managed = CopyOnWriteArrayList<CatalogBook>()
    private val accessRequests = CopyOnWriteArrayList<Triple<Boolean, Boolean, Boolean>>()
    private fun show(offers: List<CatalogBook>, access: DetailSourceAccess, theme: ThemeMode = ThemeMode.LIGHT) {
        val app = compose.activity.application as AudiobookApp
        compose.setContent {
            CompositionLocalProvider(
                LocalDetailRecordingLoader provides { it },
                LocalDetailCatalogLoader provides { _: String -> CatalogSearchBatch(offers, emptyMap(), 0) },
                LocalDetailSourceAccessLoader provides { libro, libby, refresh ->
                    accessRequests += Triple(libro, libby, refresh); access
                },
                LocalDetailLoanManagement provides { managed += it },
            ) {
                DesignComponent(theme) {
                    DiscoverDetail(app, CatalogGroup("source-journey", offers.first(), offers),
                        listOf(SourceInfo("no.deichman.libby", "Libby", "", true), SourceInfo("librofm", "Libro.fm", "", true)),
                        emptyList(), emptyList(), {}, onSave = {}, onFollow = {}, onDownload = {},
                        onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {})
                }
            }
        }
    }
    @Test fun exactOwnedLibroEditionIsDefaultAndOtherRecordingRemainsReachable() {
        show(listOf(older, newer), DetailSourceAccess(setOf(newer.id)), ThemeMode.DARK)
        compose.waitUntil(10_000) { accessRequests.isNotEmpty() }
        compose.onNodeWithText("USD 24.99", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("2 editions").performScrollTo().performClick()
        compose.onNodeWithText("3 h · Jan 1, 2020").assertIsDisplayed()
        compose.onNodeWithText("2 h · Jan 1, 2001").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("More Libro.fm options").performScrollTo().performClick()
        compose.onNodeWithText("Recording details").performClick()
        compose.onNodeWithText("Released Jan 1, 2001").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("USD 19.99", substring = true).performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("USD 24.99", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("Check edition and availability", substring = true).assertCountEquals(0)
        compose.onAllNodesWithContentDescription("More Libro.fm options").assertCountEquals(1)
        DesignCapture.capture(compose, "book-detail-libro-selected-a-dark", hasText("USD 19.99", substring = true),
            "Actual catalog detail sheet; selected compact A production card; synthetic older edition USD 19.99, newer USD 24.99", ThemeMode.DARK,
            "book-detail-source-journey", "full-screen")
        compose.onNodeWithText("2 editions").performScrollTo().performClick()
        compose.onNodeWithText("3 h · Jan 1, 2020").performClick()
        compose.onNodeWithText("USD 24.99", substring = true).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertTrue(accessRequests.all { it.first && !it.second }) }
    }
    @Test fun selectedCompactCardKeepsEditionPriceAndIndependentActions() {
        val selected = mutableStateOf(older)
        var acquired: String? = null
        var opened = 0
        var searched = 0
        compose.setContent { DesignComponent(ThemeMode.DARK) {
            Column(Modifier.padding(24.dp)) {
                Text("Sample recording · exact edition prices")
                BookDetailSourceCard(selected.value, older, "Libro.fm", false, true,
                    selected.value.sourceUrl, "Buy", onMoreResults = { searched++ }, onNarrator = {},
                    onCheckLibrary = {}, onSignIn = {}, onAcquire = { acquired = selected.value.id },
                    onOpenSource = { opened++ }, editions = listOf(older, newer), onSelectEdition = { selected.value = it })
            }
        } }
        compose.onNodeWithText("USD 19.99", substring = true).assertIsDisplayed()
        compose.onNodeWithText("2 editions").performClick()
        compose.onNodeWithText("3 h · Jan 1, 2020").performClick()
        compose.onNodeWithText("USD 24.99", substring = true).assertIsDisplayed()
        compose.onAllNodesWithText("USD 19.99", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Buy").performClick()
        compose.onNodeWithContentDescription("More Libro.fm options").performClick()
        compose.onNodeWithText("Open in Libro.fm").performClick()
        compose.onNodeWithContentDescription("More Libro.fm options").performClick()
        compose.onNodeWithText("More Libro.fm results").performClick()
        compose.runOnIdle {
            assertEquals(newer.id, acquired)
            assertEquals(1, opened)
            assertEquals(1, searched)
        }
        val heightPx = compose.onNodeWithTag("detail-source-card-librofm").fetchSemanticsNode().boundsInRoot.height
        val density = compose.activity.resources.displayMetrics.density
        assertTrue("Selected A should remain a compact comparison card, got ${heightPx / density}dp", heightPx / density <= 200f)
        DesignCapture.capture(compose, "selected-a-exact-price-component-dark", hasText("USD 24.99"),
            "Production compact A card; exact-edition price, edition switch and independent Buy/Open/results callbacks verified",
            ThemeMode.DARK, "selected-a", "component")
    }

    @Test fun compactNativeLibroSignedOutKeepsExactPurchaseLink() = nativeLibroCard(false, false)
    @Test fun compactNativeLibroSignedInUnownedKeepsCheckAndPurchase() = nativeLibroCard(true, false)
    @Test fun compactNativeLibroOwnedKeepsDownloadAndHidesPurchase() = nativeLibroCard(true, true)

    private fun nativeLibroCard(signedIn: Boolean, owned: Boolean) {
        val app = compose.activity.application as AudiobookApp
        var accountChecks = 0
        val opened = mutableListOf<String>()
        val nativeOffer = LibroSource.enrichCatalogDetail(older, """
            {"data":{"audiobook":{"isbn":"9780000000001","title":"The Lantern Library",
            "authors":["Mira Vale"],"publication_date":"2001-01-01",
            "audiobook_info":{"narrators":["Same narrator"],"duration":7200}},
            "purchase_info":{"for_sale":true,"price":"12.38"}}}
        """.trimIndent())
        assertEquals("USD 12.38", nativeOffer.priceLabel)
        val fake = object : LibroAccountUi {
            override fun isSignedIn() = signedIn
            override suspend fun signIn(email: String, password: String) = Unit
            override suspend fun library(): List<CatalogBook> {
                accountChecks++
                return if (owned) listOf(older) else emptyList()
            }
            override fun disconnect() = Unit
            override suspend fun supportsDownload(isbn: String) = owned
        }
        @Suppress("UNCHECKED_CAST")
        val bindings = app.nativeSourceUi as MutableMap<String, NativeSourceUi>
        val native = LibroNativeUi(app, app.libroLibrary, fake)
        val intercepted = object : NativeSourceUi by native {
            @Composable override fun CatalogAcquisition(book: CatalogBook, targetBook: Book?) {
                CompositionLocalProvider(LocalUriHandler provides object : UriHandler {
                    override fun openUri(uri: String) { opened += uri }
                }) { native.CatalogAcquisition(book, targetBook) }
            }
        }
        val previous = requireNotNull(bindings.put("librofm", intercepted))
        try {
            show(listOf(libby, nativeOffer), DetailSourceAccess(if (owned) setOf(older.id) else emptySet()), ThemeMode.DARK)
            val inCard = hasAnyAncestor(hasTestTag("detail-source-card-librofm"))
            val ready = hasText(if (owned) "Download" else "Buy") and inCard
            compose.onNodeWithTag("detail-source-card-librofm").performScrollTo()
            DesignCapture.awaitDisplayed(compose, ready)
            compose.onNode(hasText(nativeOffer.priceLabel!!) and inCard).assertIsDisplayed()
            if (owned) {
                compose.onAllNodes(hasText("Buy") and inCard).assertCountEquals(0)
                compose.onNode(ready).assertIsEnabled()
            } else {
                compose.onNode(ready).performClick()
                compose.runOnIdle { assertEquals(listOf(older.sourceUrl), opened) }
                compose.onNode(hasText("Check library") and inCard).performClick()
                if (signedIn) compose.waitUntil(10_000) { accountChecks >= 2 }
                else compose.runOnIdle {
                    assertEquals(0, accountChecks)
                    assertTrue(opened.last().contains("/library"))
                }
            }
            DesignCapture.capture(compose, "selected-a-native-libro-${if (owned) "owned" else if (signedIn) "unowned" else "signed-out"}-dark", ready,
                "Actual detail sheet and native Libro compact adapter; synthetic exact edition USD 12.38 from currency-omitted Libro payload; signedIn=$signedIn owned=$owned; purchase link intercepted, no live purchase/download",
                ThemeMode.DARK, "selected-a-native", "full-screen")
        } finally { bindings["librofm"] = previous }
    }

    @Test fun borrowedCardsManageOnlyMatchingLoansAndRefreshTheirAccess() {
        val loan = LibbyLoan("42", "card-a", libby.title, libby.author, null, libraryKey = "deichman")
        val wrongLibrary = loan.copy(cardId = "card-c", libraryKey = "bergen")
        show(listOf(libby), DetailSourceAccess(loans = listOf(loan, loan.copy(cardId = "card-b"), wrongLibrary)))
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Manage loans").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Manage loans").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Borrow or download").assertDoesNotExist()
        compose.onNodeWithText("Download").assertDoesNotExist()
        DesignCapture.capture(compose, "book-detail-borrowed-libby-light", hasText("Manage loans"),
            "Actual catalog detail sheet with two matching card loans; unrelated-library loan excluded", ThemeMode.LIGHT,
            "book-detail-source-journey", "full-screen")
        compose.onNodeWithText("Manage loans").performClick()
        compose.runOnIdle { assertEquals(listOf(libby.id), managed.map { it.id }) }
        compose.onNodeWithContentDescription("Refresh book sources").performScrollTo().performClick()
        compose.waitUntil(10_000) { accessRequests.any { it.third } }
        compose.runOnIdle { assertTrue(accessRequests.all { !it.first && it.second }) }
    }
    @Test fun oneLoanDownloadsDirectlyAndExistingPrimaryActionsStaySuppressed() {
        val suppressed = mutableStateOf(false)
        var downloads = 0
        val loan = LibbyLoan("42", "card-a", libby.title, libby.author, null, libraryKey = "deichman")
        compose.setContent {
            DesignComponent(ThemeMode.LIGHT) {
                BookDetailSourceCard(libby, libby, "Libby", false, false, null, "Borrow or download", trustedLibby = true,
                    onMoreResults = {}, onNarrator = {}, onCheckLibrary = {}, onSignIn = {},
                    onAcquire = { downloads++ }, onOpenSource = {}, libbyLoans = listOf(loan), libbyConnected = true,
                    suppressAcquisition = suppressed.value,
                    downloadAction = if (suppressed.value) ({ Text("Duplicate Play") }) else null)
            }
        }
        compose.onNodeWithText("Borrow or download").assertDoesNotExist()
        compose.onNodeWithText("In your loans").assertIsDisplayed()
        compose.onNodeWithText("Download").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, downloads); suppressed.value = true }
        compose.onNodeWithText("In your loans").assertIsDisplayed()
        compose.onNodeWithText("Download").assertDoesNotExist()
        compose.onNodeWithText("Duplicate Play").assertDoesNotExist()
    }

}
