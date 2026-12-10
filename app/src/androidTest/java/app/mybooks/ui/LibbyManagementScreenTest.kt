package app.mybooks.ui

import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Person
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignComponent
import app.mybooks.design.DesignCapture
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.auth.SecretStore
import app.mybooks.sources.libby.LibbyClient
import app.mybooks.sources.libby.LibbyLoan
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.lifecycle.Lifecycle

/** Synthetic full management destination. HTTP is intercepted; callbacks prove routing only, not lending or audio. */
@OptIn(ExperimentalMaterial3Api::class)
class LibbyManagementScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Before fun isolatedPackage() {
        check(compose.activity.packageName in setOf("app.mybooks.libbydesignqa", "app.mybooks.dialqa"))
    }
    private val title = CatalogBook("no.deichman.libby", "deichman:42", "The Lantern Library", "Mira Vale")
    private class Fixture(var connected: Boolean = true, val result: String = "exact",
        val firstSyncStarted: CountDownLatch? = null, val releaseFirstSync: CountDownLatch? = null, stored: SecretStore? = null) {
        val syncRequests = AtomicInteger()
        val mutations = AtomicInteger()
        val refusals = AtomicInteger()
        val mutationCard = AtomicInteger(0)
        var holdRefusal: String? = null
        var secondCard = false
        val downloads = mutableListOf<LibbyLoan>()
        val secrets = object : SecretStore {
            override fun read(key: String) = if (connected) "synthetic-fixture-identity" else null
            override fun write(key: String, value: String) { connected = true }
            override fun delete(key: String) { connected = false }
        }
        fun sync(): String {
            val card = if (result == "wrong-card") "card-b" else if (mutationCard.get() == 0) "card-a" else "card-c"
            val key = if (result == "borrowed" || result == "wrong-card" && mutations.get() > 0) "deichman" else "bergen"
            val id = if (result == "wrong-title") "43" else "42"
            val loan = if (mutations.get() > 0 && result !in setOf("missing", "hold")) """{"id":"$id","cardId":"$card","type":"audiobook","title":"The Lantern Library","firstCreatorName":"Mira Vale"}""" else ""
            val hold = if (mutations.get() > 0 && result == "hold") """{"id":"$id","cardId":"$card","type":"audiobook","title":"The Lantern Library","holdListPosition":1}""" else ""
            val activeLoans = if (result == "borrowed") """{"id":"42","cardId":"card-a","type":"audiobook","title":"The Lantern Library","firstCreatorName":"Mira Vale"},{"id":"42","cardId":"card-b","type":"audiobook","title":"The Lantern Library","firstCreatorName":"Mira Vale"}""" else loan
            val second = if (secondCard) """,{"cardId":"card-c","cardName":"Second card","canPlaceHolds":true,"library":{"preferredKey":"deichman","name":"Sample Library"}}""" else ""
            return """{"cards":[{"cardId":"card-a","cardName":"Sample library card","canPlaceHolds":true,"library":{"preferredKey":"deichman","name":"Sample Library"}},{"cardId":"card-b","library":{"preferredKey":"$key"}}$second],"loans":[$activeLoans],"holds":[$hold]}"""
                .let { if (result == "wrong-library" && mutations.get() > 0) it.replace("preferredKey\":\"deichman", "preferredKey\":\"bergen") else it }
        }
        val client = LibbyClient(stored ?: secrets, OkHttpClient.Builder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            val circulation = Regex("/card/(card-[a-z])/(hold|loan)/42").matchEntire(path)
            if (circulation != null && holdRefusal != null) {
                refusals.incrementAndGet()
                return@addInterceptor Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(400).message("Fixture")
                    .body("""{"result":"$holdRefusal"}""".toResponseBody("application/json".toMediaType())).build()
            }
            val body = when {
                path == "/" -> "<script>version: '8.1.0'</script>"
                path == "/chip" -> if (chain.request().header("Authorization") == null) """{"identity":"initial","chip":"123456789-abc"}""" else """{"identity":"paired","chip":"123456789-abc"}"""
                path == "/chip/clone/code" -> """{"result":"${if (chain.request().url.queryParameter("code") == null) "regenerated" else "retained"}","code":"01234567","expiry":${System.currentTimeMillis() / 1000 + 60}}"""
                path == "/chip/sync" -> {
                    if (syncRequests.incrementAndGet() == 1 && firstSyncStarted != null) {
                        firstSyncStarted.countDown()
                        check(requireNotNull(releaseFirstSync).await(10, TimeUnit.SECONDS)) { "Fixture sync was not released" }
                    }
                    if (result == "error") throw java.io.IOException("Synthetic offline")
                    sync()
                }
                path.matches(Regex("/libraries/[a-z]+/media/42")) -> """{"id":"42","title":"The Lantern Library","mediaType":"audiobook"}"""
                path.endsWith("/availability") -> if (result == "hold") """{"items":[{"id":"42","availableCopies":0,"isHoldable":true}]}""" else """{"items":[{"id":"42","availableCopies":2}]}"""
                path.endsWith("/periods") -> """{"preference":[21,"days"]}"""
                circulation != null -> { mutations.incrementAndGet(); mutationCard.set(if (circulation.groupValues[1] == "card-c") 1 else 0); "{}" }
                else -> error("Unexpected fixture request $path")
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build(), "https://fixture.test/".toHttpUrl(), "https://fixture.test/".toHttpUrl(),
            "https://fixture.test/".toHttpUrl(), catalogApi = "https://fixture.test/".toHttpUrl())
    }
    private fun show(f: Fixture, theme: ThemeMode = ThemeMode.LIGHT, selected: Boolean = true,
        books: List<app.mybooks.data.Book> = emptyList(), transfers: List<app.mybooks.downloads.TransferJob> = emptyList(),
        onPlay: (app.mybooks.data.Book) -> Unit = {}, onDownloads: () -> Unit = {}) {
        compose.setContent { LibbyContextFixture(theme) {
            LibbyManagementScreen(f.client, "Sample Library", onBrowse = {}, onLibrary = {},
                onDownload = { f.downloads.add(it) },
                onOpenLibbyApp = {}, onBack = {}, selectedTitle = title.takeIf { selected }, books = books, transfers = transfers, onPlay = onPlay, onDownloads = onDownloads)
        } }
    }
    @Test fun borrowedTitleShowsManagementForEachMatchingCard() {
        show(Fixture(result = "borrowed"))
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Manage in Libby").fetchSemanticsNodes().size == 2 }
        compose.onAllNodesWithText("Manage in Libby").onFirst().performScrollTo().assertIsDisplayed()
        capture("libby-management-borrowed-multiple-cards-light", "Manage in Libby", ThemeMode.LIGHT)
        compose.onAllNodesWithText("Manage in Libby").assertCountEquals(2)
        compose.onAllNodesWithText("Download for offline").assertCountEquals(2)
    }

    private fun ready(text: String) = DesignCapture.awaitDisplayed(compose, hasText(text))
    private fun capture(name: String, text: String, theme: ThemeMode) = DesignCapture.capture(compose, name, hasText(text),
        "Synthetic Libby management contextual fixture: $text", theme, "libby-management", "full-screen")

    @Test fun persistedDownloadedLoanOffersPlayInProfile() {
        val f = Fixture().apply { mutations.incrementAndGet() }
        val saved = app.mybooks.data.Book(title = "The Lantern Library", sourceId = "no.deichman.libby",
            sourceBookId = "deichman:42", acquisitionUri = "libby:card-a:42",
            tracks = listOf(app.mybooks.data.AudioTrack("content://fixture/audio", "Audio")))
        var played: app.mybooks.data.Book? = null
        show(f, selected = false, books = listOf(saved), onPlay = { played = it })
        ready("Play")
        compose.onNodeWithText("Download for offline").assertDoesNotExist()
        capture("libby-management-downloaded-play-light", "Play", ThemeMode.LIGHT)
        compose.onNodeWithText("Play").performClick()
        compose.runOnIdle { assertEquals(saved, played); assertTrue(f.downloads.isEmpty()) }
    }
    @Test fun inProgressLoanRoutesToDownloadsFromTitleContext() {
        val f = Fixture().apply { mutations.incrementAndGet() }
        val transfer = app.mybooks.downloads.TransferJob("job", "The Lantern Library", "libby:card-a:42",
            app.mybooks.downloads.TransferKind.LIBBY, app.mybooks.downloads.TransferStates.WAITING_LIBBY)
        var opened = false
        show(f, transfers = listOf(transfer), onDownloads = { opened = true })
        ready("View download")
        compose.onNodeWithText("Download for offline").assertDoesNotExist()
        capture("libby-management-in-progress-view-download-light", "View download", ThemeMode.LIGHT)
        compose.onNodeWithText("View download").performClick()
        compose.runOnIdle { assertTrue(opened); assertTrue(f.downloads.isEmpty()) }
    }

    @Test fun signedOutContextKeepsTitleAndSetupVisible() {
        show(Fixture(connected = false))
        ready("Connect Libby")
        capture("libby-management-signed-out-light", "Connect Libby", ThemeMode.LIGHT)
        compose.onNodeWithText("How to connect Libby").performScrollTo().performClick()
        compose.onNodeWithText("In Libby, open Menu → Copy To Another Device, then paste the code. You can also type it on another device.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Setup code from Libby").assertDoesNotExist()
    }
    @Test fun upgradedAccountExplainsReconnectionAndUsesDevicePairing() {
        val secrets = app.mybooks.sources.auth.AndroidSecretStore(compose.activity)
        secrets.write("libby.identity", """{"version":2,"accounts":[{"identity":"synthetic-old-session","chip":"old"}]}""")
        try {
            val fixture = Fixture(stored = secrets)
            show(fixture, selected = false)
            ready("Reconnect your Libby account")
            capture("libby-management-reconnect-light", "Reconnect your Libby account", ThemeMode.LIGHT)
            compose.onNodeWithText("Connect Libby").performScrollTo().performClick()
            ready("Copy your Libby setup code")
            compose.onNodeWithText("0123 4567").assertIsDisplayed()
            compose.onNodeWithText("Cancel").performScrollTo().performClick()
            ready("Reconnect your Libby account")
            assertTrue(Fixture(stored = secrets).client.needsReconnect)
            assertEquals(0, fixture.mutations.get())
        } finally { secrets.delete("libby.identity") }
    }

    @Test fun pairingCopiesUnformattedSetupCodeUntilCancelled() {
        show(Fixture(connected = false))
        ready("Connect Libby")
        compose.onNodeWithText("Connect Libby").performScrollTo().performClick()
        ready("Copy your Libby setup code")
        compose.onNodeWithText("0123 4567").assertIsDisplayed()
        compose.onNodeWithText("Connect Libby").assertDoesNotExist()
        compose.onNodeWithText("Copy code").performScrollTo().assertIsEnabled().performClick()
        ready("Code copied. Paste it in Libby.")
        compose.runOnIdle {
            val clipboard = requireNotNull(compose.activity.getSystemService(ClipboardManager::class.java))
            val clip = requireNotNull(clipboard.primaryClip)
            assertEquals("Paste receives only the complete setup code", "01234567",
                clip.getItemAt(0).coerceToText(compose.activity).toString())
            assertTrue("Account setup code is marked sensitive",
                clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
        }
        capture("libby-management-pairing-code-light", "Copy your Libby setup code", ThemeMode.LIGHT)
        compose.onNodeWithText("Cancel").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Copy your Libby setup code").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Connect Libby").assertIsEnabled()
    }
    @Test fun resumedEntryWithDelayedSyncKeepsBorrowingOptions() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val f = Fixture(firstSyncStarted = started, releaseFirstSync = release)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        try {
            show(f)
            assertTrue("Initial sync started", started.await(5, TimeUnit.SECONDS))
            // Resume again while the original response is pending. This must neither
            // invalidate its generation nor admit a competing refresh.
            compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        } finally { release.countDown() }
        ready("Borrow and download")
        compose.runOnIdle {
            assertEquals("No circulation mutation during loading", 0, f.mutations.get())
            assertTrue(f.downloads.isEmpty())
        }
    }

    @Test fun borrowAndDownloadRoutesOnlyFreshExactLoan() {
        val f = Fixture(); show(f)
        ready("Borrow and download")
        capture("libby-management-borrow-light", "Borrow and download", ThemeMode.LIGHT)
        compose.onNodeWithText("Borrow and download").performClick()
        compose.waitUntil(10_000) { f.downloads.size == 1 }
        assertEquals("card-a", f.downloads.single().cardId)
        assertEquals("42", f.downloads.single().id)
        assertEquals("deichman", f.downloads.single().libraryKey)
        assertEquals(1, f.mutations.get())
        ready("Download for offline")
        capture("libby-management-loan-light", "Download for offline", ThemeMode.LIGHT)
    }
    @Test fun darkBorrowOfferKeepsOfflineAction() {
        show(Fixture(), ThemeMode.DARK)
        ready("Borrow and download")
        capture("libby-management-borrow-dark", "Borrow and download", ThemeMode.DARK)
    }
    @Test fun holdDoesNotStartListening() {
        val f = Fixture(result = "hold"); show(f)
        ready("Place hold")
        capture("libby-management-hold-light", "Place hold", ThemeMode.LIGHT)
        compose.onNodeWithText("Place hold").performClick()
        ready("On hold · Sample library card")
        compose.runOnIdle { assertTrue(f.downloads.isEmpty()) }
    }
    @Test fun refusedHoldShowsLibbysReasonInsteadOfAFixedSentence() {
        val f = Fixture(result = "hold").apply { holdRefusal = "PatronHasHoldOnTitle" }; show(f)
        ready("Place hold")
        compose.onNodeWithText("Place hold").performClick()
        ready("Libby rejected the hold (400 PatronHasHoldOnTitle). Open the title in Libby instead.")
        compose.runOnIdle { assertTrue(f.downloads.isEmpty()); assertEquals(1, f.refusals.get()); assertEquals(0, f.mutations.get()) }
        capture("libby-management-hold-refused-light", "Libby rejected the hold (400 PatronHasHoldOnTitle). Open the title in Libby instead.", ThemeMode.LIGHT)
    }
    @Test fun refreshErrorOffersRecovery() {
        show(Fixture(result = "error"), ThemeMode.DARK)
        ready("Refresh loans")
        capture("libby-management-error-dark", "Refresh loans", ThemeMode.DARK)
    }
    @Test fun missingFreshLoanDoesNotRoute() = reject("missing")
    @Test fun wrongCardDoesNotRoute() = reject("wrong-card")
    @Test fun wrongLibraryDoesNotRoute() = reject("wrong-library")
    @Test fun wrongTitleDoesNotRoute() = reject("wrong-title")
    private fun reject(result: String) {
        val f = Fixture(result = result); show(f, ThemeMode.DARK)
        ready("Borrow and download")
        compose.onNodeWithText("Borrow and download").performClick()
        ready("The loan is not confirmed yet. Refresh your loans or check Libby before borrowing again.")
        compose.runOnIdle { assertTrue(f.downloads.isEmpty()); assertEquals(1, f.mutations.get()) }
        if (result == "missing") capture("libby-management-unconfirmed-dark", "The loan is not confirmed yet. Refresh your loans or check Libby before borrowing again.", ThemeMode.DARK)
    }
}

/** Native surrounding chrome with synthetic data, not MyAudiobooks navigation evidence. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun LibbyContextFixture(theme: ThemeMode, heading: String = "Libby", content: @Composable () -> Unit) {
    DesignComponent(theme) {
        Scaffold(topBar = { TopAppBar(title = { Text(heading) }, navigationIcon = {
            IconButton(onClick = {}) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to Explore") }
        }) }, bottomBar = { NavigationBar {
            listOf("Library" to Icons.AutoMirrored.Outlined.MenuBook, "Explore" to Icons.Outlined.Explore,
                "Profile" to Icons.Outlined.Person).forEach { (label, icon) ->
                NavigationBarItem(selected = label == if (heading == "Libby") "Profile" else "Library", onClick = {},
                    icon = { Icon(icon, null) }, label = { Text(label) })
            }
        } }) { padding -> Box(Modifier.padding(padding)) { content() } }
    }
}
