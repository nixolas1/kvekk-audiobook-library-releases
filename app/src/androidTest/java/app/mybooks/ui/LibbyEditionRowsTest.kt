package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.sources.LibbyCatalogAvailability
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.auth.SecretStore
import app.mybooks.sources.libby.LibbyClient
import app.mybooks.sources.libby.LibbyHold
import app.mybooks.sources.libby.LibbyLendingOption
import app.mybooks.sources.libby.LibbyLoan
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Component fixture for the one-card-per-edition Libby rows. HTTP is intercepted; nothing here proves live lending. */
class LibbyEditionRowsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Before fun isolatedPackageOnly() {
        check(compose.activity.packageName in setOf("app.mybooks.libbydesignqa", "app.mybooks.redesignqa", "app.mybooks.dialqa"))
    }
    private val oslo = CatalogBook("no.deichman.libby", "oslo:7000001", "The Lantern Library", "Mira Vale",
        durationMs = 15_360_000, sizeBytes = 117_000_000, narrator = "Cynthia Farrell, Emily Woo Zeller",
        availabilityLabel = "Not available now: place a hold · Oslo Public Library")
    private val queer = oslo.copy(id = "queerlib:7000001", availabilityLabel = "Not available now: place a hold · Queer Liberation Library")
    private val cardTag = "detail-source-card-no.deichman.libby"

    /** Two cards at Oslo when `secondCard`; the hold is refused with a reason when `refusal` is set. */
    private class FakeLibby(var refusal: String? = null, var secondCard: Boolean = false, var availableAtQueer: Boolean = false) {
        val availabilityChecks = AtomicInteger()
        val holds = AtomicInteger()
        val loans = AtomicInteger()
        val mutationPaths = java.util.Collections.synchronizedList(mutableListOf<String>())
        @Volatile var borrowedCardId: String? = null
        val secret = object : SecretStore {
            override fun read(key: String) = "synthetic-fixture-identity"
            override fun write(key: String, value: String) {}
            override fun delete(key: String) {}
        }
        fun sync(): String {
            val second = if (secondCard) """,{"cardId":"card-c","cardName":"Second card","canPlaceHolds":true,"library":{"preferredKey":"oslo","name":"Oslo Public Library"}}""" else ""
            val hold = if (holds.get() > 0) """{"id":"7000001","cardId":"${if (secondCard) "card-c" else "card-a"}","title":"The Lantern Library","holdListPosition":1}""" else ""
            val loan = if (loans.get() > 0) """{"id":"7000001","cardId":"$borrowedCardId","type":"audiobook","title":"The Lantern Library","firstCreatorName":"Mira Vale"}""" else ""
            return """{"cards":[{"cardId":"card-a","cardName":"Sample library card","canPlaceHolds":true,"library":{"preferredKey":"oslo","name":"Oslo Public Library"}},{"cardId":"card-b","cardName":"Queer library card","library":{"preferredKey":"queerlib","name":"Queer Liberation Library"},"canPlaceHolds":true}$second],"loans":[$loan],"holds":[$hold]}"""
        }
        val client = LibbyClient(secret, OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            fun ok(body: String) = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(body.toResponseBody("application/json".toMediaType())).build()
            when {
                path == "/" -> ok("<script>version: '8.1.0'</script>")
                path == "/chip/sync" -> ok(sync())
                path.matches(Regex("/libraries/(oslo|queerlib)/media/7000001")) -> ok("""{"id":"7000001","title":"The Lantern Library","mediaType":"audiobook"}""")
                path.endsWith("/availability") -> { availabilityChecks.incrementAndGet(); ok("""{"items":[{"id":"7000001","availableCopies":${if (path.contains("queerlib") && availableAtQueer) 2 else 0},"ownedCopies":3,"isHoldable":true,"isAvailable":${path.contains("queerlib") && availableAtQueer}}]}""") }
                path.endsWith("/periods") -> ok("""{"preference":[21,"days"]}""")
                path.matches(Regex("/card/card-[ab]/loan/7000001")) -> {
                    mutationPaths += path
                    borrowedCardId = path.split("/")[2]
                    loans.incrementAndGet()
                    ok("{}")
                }
                path.matches(Regex("/card/card-[a-z]/hold/7000001")) -> {
                    mutationPaths += path
                    if (refusal != null) Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(400).message("Fixture")
                        .body("""{"result":"$refusal"}""".toResponseBody("application/json".toMediaType())).build()
                    else { holds.incrementAndGet(); ok("{}") }
                }
                else -> error("Unexpected fixture request $path")
            }
        }.build(), "https://fixture.test/".toHttpUrl(), "https://fixture.test/".toHttpUrl(), "https://fixture.test/".toHttpUrl(),
            catalogApi = "https://fixture.test/".toHttpUrl())
    }

    private fun show(fake: FakeLibby?, editions: List<CatalogBook> = listOf(oslo, queer), loans: List<LibbyLoan> = emptyList(),
        holds: List<LibbyHold> = emptyList(), connected: Boolean = true, theme: ThemeMode = ThemeMode.LIGHT,
        onBorrowed: MutableList<Pair<LibbyLoan, CatalogBook>> = mutableListOf(),
        onAcquired: MutableList<CatalogBook> = mutableListOf(), onOpened: MutableList<CatalogBook> = mutableListOf(), onConnected: MutableList<CatalogBook> = mutableListOf()) {
        compose.setContent {
            val scope = rememberCoroutineScope()
            var rowLoans by remember { mutableStateOf(loans) }
            var rowHolds by remember { mutableStateOf(holds) }
            val lending = fake?.let { remember(it) { LibbyLending(it.client, scope, onBorrowed = { option, loan ->
                val candidate = editions.single { row -> libbyTitleScope(row) == (option.libraryKey to option.titleId) }
                onBorrowed += loan to candidate
            }, onSynced = { snapshot -> rowLoans = snapshot.loans; rowHolds = snapshot.holds }) } }
            DesignComponent(theme) {
                Column(Modifier.padding(16.dp)) {
                    Text("Sources", style = androidx.compose.material3.MaterialTheme.typography.titleLarge)
                    BookDetailSourceCard(editions.first(), editions.first(), "Libby", false, false, null, "Borrow or download", trustedLibby = true,
                        onMoreResults = {}, onNarrator = {}, onCheckLibrary = {}, onSignIn = {}, onAcquire = { onAcquired += editions.first() }, onOpenSource = {},
                        editions = editions, libbyConnected = connected, libbyLoans = rowLoans, libbyHolds = rowHolds, lending = lending,
                        onAcquireOffer = { onAcquired += it }, onOpenLibby = { onOpened += it }, onConnect = { onConnected += it })
                }
            }
        }
    }
    private fun inRow(id: String) = hasAnyAncestor(hasTestTag("$cardTag:row:$id"))
    private fun ready(text: String) = DesignCapture.awaitDisplayed(compose, hasText(text))
    private fun confirmProviderTitle(card: String, action: String) {
        ready("Choose a library card")
        compose.onNode(hasText("The Lantern Library", substring = true) and hasText(card, substring = true) and hasText(action, substring = true)).performClick()
    }
    private fun capture(name: String, text: String, theme: ThemeMode, note: String) = DesignCapture.capture(compose, name, hasText(text),
        "Synthetic Libby edition-row component fixture: $note", theme, "libby-edition-rows", "component")

    @Test fun twoLibrariesOfOneEditionShareOneCardWithARowEach() {
        val acquired = mutableListOf<CatalogBook>()
        show(FakeLibby(), onAcquired = acquired)
        ready("Queer Liberation Library")
        compose.onNodeWithTag(cardTag).assertExists()
        compose.onAllNodesWithTag(cardTag).assertCountEquals(1)
        compose.onNodeWithTag("$cardTag:row:oslo:7000001").assertIsDisplayed()
        compose.onNodeWithTag("$cardTag:row:queerlib:7000001").assertIsDisplayed()
        compose.onNodeWithText("4 h 16 min · 112 MB").assertIsDisplayed()
        compose.onNodeWithText("Cynthia Farrell, Emily Woo Zeller").assertIsDisplayed()
        compose.onAllNodesWithText("Not available").assertCountEquals(2)
        compose.onAllNodesWithText("Place hold").assertCountEquals(2)
        compose.onNodeWithText("Borrow or download").assertDoesNotExist()
        compose.onNodeWithText("Not available now: place a hold · Oslo Public Library").assertDoesNotExist()
        capture("libby-edition-rows-two-libraries-light", "Queer Liberation Library", ThemeMode.LIGHT, "one edition at two libraries, both unavailable")

    }

    @Test fun twoLibrariesRenderInDarkTheme() {
        show(FakeLibby(), theme = ThemeMode.DARK)
        ready("Queer Liberation Library")
        capture("libby-edition-rows-two-libraries-dark", "Queer Liberation Library", ThemeMode.DARK, "one edition at two libraries, both unavailable")
    }

    @Test fun mixedAvailabilityShowsBorrowOnlyWhereACopyIsAvailable() {
        show(FakeLibby(availableAtQueer = true), editions = listOf(oslo, queer.copy(availabilityLabel = "Available to borrow now · Queer Liberation Library")))
        ready("Queer Liberation Library")
        compose.onNode(hasText("Place hold") and inRow("oslo:7000001")).assertIsDisplayed()
        compose.onNode(hasText("Borrow") and inRow("queerlib:7000001")).assertIsDisplayed()
        compose.onNode(hasText("Available now") and inRow("queerlib:7000001")).assertIsDisplayed()
        capture("libby-edition-rows-mixed-light", "Queer Liberation Library", ThemeMode.LIGHT, "Oslo unavailable, Queer Liberation available")
    }

    @Test fun inlineBorrowHandsOffOnlyTheConfirmedLibraryLoanOnce() {
        val fake = FakeLibby(availableAtQueer = true)
        val available = queer.copy(availabilityLabel = "Available to borrow now · Queer Liberation Library")
        val handoffs = mutableListOf<Pair<LibbyLoan, CatalogBook>>()
        val transfers = mutableListOf<CatalogBook>()
        show(fake, editions = listOf(oslo, available), onBorrowed = handoffs, onAcquired = transfers)
        ready("Queer Liberation Library")
        compose.onNode(hasText("Borrow") and inRow(available.id)).performClick()
        ready("Choose a library card")
        compose.runOnIdle { assertTrue(fake.mutationPaths.isEmpty()); assertTrue(handoffs.isEmpty()) }
        confirmProviderTitle("Queer library card", "Borrow and download")
        compose.waitUntil(10_000) { handoffs.size == 1 }
        compose.onNode(hasText("Place hold") and inRow(oslo.id)).assertIsDisplayed()
        compose.runOnIdle {
            val (loan, candidate) = handoffs.single()
            assertEquals("7000001", loan.id)
            assertEquals("card-b", loan.cardId)
            assertEquals("queerlib", loan.libraryKey)
            assertEquals(available, candidate)
            assertEquals(listOf("/card/card-b/loan/7000001"), fake.mutationPaths.toList())
            assertEquals(1, fake.loans.get())
            assertEquals(0, fake.holds.get())
            assertTrue(transfers.isEmpty())
        }
    }

    @Test fun staleHoldLabelCannotBorrowWhenAvailabilityChanges() {
        val fake = FakeLibby(availableAtQueer = true)
        val handoffs = mutableListOf<Pair<LibbyLoan, CatalogBook>>()
        val transfers = mutableListOf<CatalogBook>()
        // The displayed unavailable label is stale; the tap-time response now offers a loan.
        show(fake, onBorrowed = handoffs, onAcquired = transfers)
        ready("Queer Liberation Library")
        compose.runOnIdle { assertEquals(0, fake.availabilityChecks.get()) }
        compose.onNode(hasText("Place hold") and inRow(queer.id)).performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Open in Libby") and inRow(queer.id)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Libby needs to check", substring = true) and inRow(queer.id)).assertIsDisplayed()
        compose.onNode(hasText("Open in Libby") and inRow(queer.id)).assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(fake.mutationPaths.isEmpty())
            assertTrue(fake.availabilityChecks.get() > 0)
            assertEquals(0, fake.loans.get())
            assertEquals(0, fake.holds.get())
            assertTrue(handoffs.isEmpty())
            assertTrue(transfers.isEmpty())
        }
    }

    @Test fun loanAtOneLibraryDownloadsFromThatRowWhileTheOtherStillOffersAHold() {
        val acquired = mutableListOf<CatalogBook>()
        val loan = LibbyLoan("7000001", "card-a", "The Lantern Library", "Mira Vale", null, libraryKey = "oslo", dueAtEpochMs = System.currentTimeMillis() + 86_400_000L * 13)
        show(FakeLibby(), loans = listOf(loan), onAcquired = acquired)
        ready("Queer Liberation Library")
        compose.onNode(hasText("In your loans · 13 days left") and inRow("oslo:7000001")).assertIsDisplayed()
        compose.onNode(hasText("Download") and inRow("oslo:7000001")).performClick()
        compose.onNode(hasText("Place hold") and inRow("queerlib:7000001")).assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(oslo), acquired) }
        capture("libby-edition-rows-loan-light", "Queer Liberation Library", ThemeMode.LIGHT, "on loan at Oslo, unavailable at Queer Liberation")
    }

    @Test fun holdFromALibraryLibraryRowIsPlacedInPlaceWithoutLeavingTheCard() {
        val fake = FakeLibby()
        show(fake)
        ready("Queer Liberation Library")
        compose.onNode(hasText("Place hold") and inRow("oslo:7000001")).performClick()
        confirmProviderTitle("Sample library card", "Place hold")
        ready("On hold · You’re #1 in line")
        compose.onNode(hasText("On hold · You’re #1 in line") and inRow("oslo:7000001")).assertIsDisplayed()
        compose.onNode(hasText("Open in Libby") and inRow("oslo:7000001")).assertIsDisplayed()
        compose.onNode(hasText("Place hold") and inRow("queerlib:7000001")).assertIsDisplayed()
        capture("libby-edition-rows-hold-placed-light", "On hold · You’re #1 in line", ThemeMode.LIGHT, "hold placed from the Oslo row; the Queer row is untouched")
    }

    @Test fun refusedHoldShowsTheReasonBesideThatRow() {
        show(FakeLibby(refusal = "PatronHasHoldOnTitle"))
        ready("Queer Liberation Library")
        compose.onNode(hasText("Place hold") and inRow("oslo:7000001")).performClick()
        confirmProviderTitle("Sample library card", "Place hold")
        ready("Libby rejected the hold (400 PatronHasHoldOnTitle). Open the title in Libby instead.")
        compose.onNode(hasText("Open in Libby") and inRow("oslo:7000001")).assertIsDisplayed()
        compose.onNode(hasText("Try again") and inRow("oslo:7000001")).assertIsDisplayed()
        compose.onNode(hasText("Place hold") and inRow("queerlib:7000001")).assertIsDisplayed()
        capture("libby-edition-rows-hold-refused-light", "Libby rejected the hold (400 PatronHasHoldOnTitle). Open the title in Libby instead.", ThemeMode.LIGHT,
            "hold refused by Libby with a reason code; only the Oslo row shows it")
    }

    @Test fun severalCardsAtOneLibraryAskWhichCardBeforeSubmitting() {
        val fake = FakeLibby(secondCard = true)
        show(fake)
        ready("Queer Liberation Library")
        compose.onNode(hasText("Place hold") and inRow("oslo:7000001")).performClick()
        ready("Choose a library card")
        compose.runOnIdle { assertEquals(0, fake.holds.get()) }
        capture("libby-edition-rows-choose-card-light", "Choose a library card", ThemeMode.LIGHT, "two cards at Oslo; nothing is submitted until one is chosen")
        confirmProviderTitle("Second card", "Place hold")
        ready("On hold · You’re #1 in line")
        compose.onNode(hasText("On hold · You’re #1 in line") and inRow("oslo:7000001")).assertIsDisplayed()
    }

    @Test fun signedOutRowsOfferConnectAndOpenInLibbyNeverBorrow() {
        val connected = mutableListOf<CatalogBook>()
        val opened = mutableListOf<CatalogBook>()
        show(null, connected = false, onConnected = connected, onOpened = opened)
        ready("Queer Liberation Library")
        compose.onAllNodesWithText("Connect").assertCountEquals(2)
        compose.onAllNodesWithText("Place hold").assertCountEquals(0)
        compose.onAllNodesWithText("Borrow").assertCountEquals(0)
        compose.onNodeWithText("Borrow or download").assertDoesNotExist()
        compose.onAllNodesWithText("Connect").onFirst().performClick()
        compose.runOnIdle { assertEquals(listOf(oslo), connected) }
        capture("libby-edition-rows-signed-out-light", "Queer Liberation Library", ThemeMode.LIGHT, "not connected; each row offers Connect")
    }

    @Test fun unknownAndLibraryOnlyAvailabilityOpenLibbyWithoutLendingOrTransfer() {
        val fake = FakeLibby()
        val acquired = mutableListOf<CatalogBook>()
        val opened = mutableListOf<CatalogBook>()
        val unknown = oslo.copy(availabilityLabel = "Availability unknown · Oslo Public Library")
        val libraryOnly = queer.copy(availabilityLabel = "Queer Liberation Library")
        show(fake, editions = listOf(unknown, libraryOnly), onAcquired = acquired, onOpened = opened)
        ready("Queer Liberation Library")
        compose.onAllNodesWithText("Place hold").assertCountEquals(0)
        compose.onAllNodesWithText("Borrow").assertCountEquals(0)
        compose.onNode(hasText("Check in Libby") and inRow(unknown.id) and hasClickAction()).performClick()
        compose.onNode(hasText("Check in Libby") and inRow(libraryOnly.id) and hasClickAction()).performClick()
        compose.runOnIdle {
            assertEquals(listOf(unknown, libraryOnly), opened)
            assertTrue(acquired.isEmpty())
            assertEquals(0, fake.holds.get())
            assertEquals(0, fake.loans.get())
        }
    }

    @Test fun confirmedHoldOpensTheTitleInLibbyInsteadOfOfferingAnotherHold() {
        val opened = mutableListOf<CatalogBook>()
        show(null, holds = listOf(LibbyHold("card-a", "7000001", "The Lantern Library", 4, "oslo")), onOpened = opened)
        ready("Queer Liberation Library")
        compose.onNode(hasText("On hold · You’re #4 in line") and inRow("oslo:7000001")).assertIsDisplayed()
        compose.onNode(hasText("Open in Libby") and inRow("oslo:7000001")).performClick()
        compose.onNode(hasText("Place hold") and inRow("oslo:7000001")).assertDoesNotExist()
        compose.onNode(hasText("Place hold") and inRow("queerlib:7000001")).assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(oslo), opened) }
    }
    @Test fun queueBeforeHoldIsSpecificToOneLibraryAndDoesNotFetchOptions() {
        val fake = FakeLibby()
        val queued = oslo.copy(libbyAvailability = LibbyCatalogAvailability("oslo", "7000001", 2, 21))
        show(fake, editions = listOf(queued, queer))
        ready("Queer Liberation Library")
        compose.onNode(hasText("2 waiting · About 3 weeks") and inRow(queued.id)).assertIsDisplayed()
        compose.onNode(hasText("2 waiting · About 3 weeks") and inRow(queer.id)).assertDoesNotExist()
        compose.onNode(hasText("Place hold") and inRow(queued.id)).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, fake.holds.get())
            assertEquals(0, fake.loans.get())
            assertTrue(fake.mutationPaths.isEmpty())
            assertEquals(0, fake.availabilityChecks.get())
        }
    }

}
