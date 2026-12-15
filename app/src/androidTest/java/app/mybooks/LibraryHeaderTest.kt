package app.mybooks

import android.content.Intent
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.playback.*
import app.mybooks.ui.MyAudiobooks
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File
import coil.imageLoader

/** Runs only against this task's isolated package. Never touches the real app or account data. */
class LibraryHeaderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private lateinit var connection: PlaybackConnection
    private var launched = false
    private val isolatedQa get() = app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.workshopqa")

    @Before fun setup() {
        assumeTrue(isolatedQa)
        app.welcome.finish(skipped = true)
        clearLibrary()
        app.getSharedPreferences("library_display", 0).edit().putBoolean("series", true).remove("source_filter").remove("excluded_source_ids").commit()
        app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.BLACK))
        compose.runOnUiThread { compose.activity.enableEdgeToEdge(); connection = PlaybackConnection(app) }
    }
    @After fun cleanup() {
        if (!isolatedQa) return
        if (::connection.isInitialized) compose.runOnUiThread { connection.stop(); connection.release() }
        app.stopService(Intent(app, AudioService::class.java))
        clearLibrary()
    }
    private fun clearLibrary() = runBlocking { app.library.dao.allBooks().forEach { app.library.dao.removeBook(it); ListeningHistory.get(app).removeBook(it.id) } }
    private fun launch() { if (!launched) { compose.setContent { MyAudiobooks(app, connection) }; launched = true } }
    private fun save(book: Book) = runBlocking { app.library.dao.save(book); book }
    private fun until(timeoutMs: Long = 15_000, condition: () -> Boolean) = compose.waitUntil(timeoutMs, condition)
    private fun exists(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    private fun waitText(text: String) = until { exists(hasText(text)) }
    private fun waitGone(matcher: SemanticsMatcher) = until { !exists(matcher) }
    private fun clickable(text: String, substring: Boolean = false) = hasText(text, substring = substring) and hasClickAction()
    private fun click(text: String, substring: Boolean = false) = compose.onAllNodes(clickable(text, substring)).onFirst().performClick()
    private fun clickDescription(description: String) =
        compose.onAllNodes(hasContentDescription(description) and hasClickAction()).onFirst().performClick()
    private fun back() { InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); compose.waitForIdle() }
    private fun screenshot(name: String) {
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        Thread.sleep(350) // Let the Android window compositor present the settled Compose frame.
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.getExternalFilesDir(null), "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    private fun clickFilter(label: String) = compose.onAllNodes(clickable(label, substring = label == "Downloads")).onFirst().performScrollTo().performClick()
    private fun chip(label: String) = hasText(label) and hasClickAction()
    private fun assertChipSelected(label: String) = compose.onAllNodes(chip(label)).onFirst().assertIsSelected()
    private fun waitChipSelected(label: String) = until { compose.onAllNodes(chip(label) and isSelected()).fetchSemanticsNodes().isNotEmpty() }
    private fun waitCount(text: String) = until { exists(hasText(text)) }
    private fun waitSort(label: String) = until { exists(hasContentDescription("Sort library, currently $label")) }
    private fun sortMenu(label: String) {
        compose.onAllNodes(hasContentDescription("Sort library, currently", substring = true) and hasClickAction()).onFirst().performClick()
        until { exists(clickable(label)) }
        click(label)
        back() // Sorting now lives in a sheet; close it before inspecting the library.
        waitSort(label)
    }
    private fun assertTitleUpperLeft() {
        val root = compose.onRoot().fetchSemanticsNode().size
        val title = compose.onAllNodes(hasText("Library") and !hasClickAction()).fetchSemanticsNodes()
        assertTrue("Library title should be a non-interactive heading", title.isNotEmpty())
        val bounds = title.minBy { it.boundsInRoot.top }.boundsInRoot
        assertTrue("Library title should sit in the upper left, was $bounds of $root", bounds.left < root.width / 2f && bounds.top < root.height / 3f)
    }
    private fun assertIconActions() {
        compose.onAllNodes(hasContentDescription("Search library") and hasClickAction()).onFirst().assertIsDisplayed()
        compose.onAllNodes(hasContentDescription("Library options") and hasClickAction()).onFirst().assertIsDisplayed()
    }

    @Test fun goodreadsFilterAndDirectRemoval() {
        save(Book(id = "gr-filter", title = "Fugitive Telemetry", author = "Martha Wells", sourceId = "goodreads"))
        save(Book(id = "local-filter", title = "The Maelstrom", author = "Peter J. Lee", lastPlayedAt = 12))
        app.preferences.update(app.preferences.state.value.copy(librarySort = LibrarySort.ADDED))
        launch(); waitCount("2 books")
        clickDescription("Filter library sources")
        compose.onNode(hasText("Goodreads") and hasClickAction()).assertIsOn()
        compose.onNode(hasText("Other / local books") and hasClickAction()).assertIsOn()
        screenshot("library-source-checklist")
        click("Other / local books")
        compose.onNode(hasText("Other / local books") and hasClickAction()).assertIsOff()
        click("Done"); waitCount("1 of 2 books")
        compose.onAllNodesWithText("The Maelstrom").assertCountEquals(0)
        compose.onNodeWithContentDescription("Filter library sources").assertIsSelected()
        screenshot("library-goodreads-filter")
        clickDescription("Filter library sources")
        click("Goodreads"); click("Done"); waitCount("0 of 2 books")
        compose.onNodeWithText("Show all sources").performClick(); waitCount("2 books")
        clickDescription("Filter library sources")
        click("Goodreads"); click("Done"); waitCount("1 of 2 books")
        compose.onAllNodesWithText("Fugitive Telemetry").assertCountEquals(0)
        clickDescription("Filter library sources")
        click("All sources"); click("Done"); waitCount("2 books")
        sortMenu("Recently played"); waitCount("1 of 2 books")
        compose.onAllNodesWithText("Fugitive Telemetry").assertCountEquals(0)
        sortMenu("Newest added")
        clickDescription("Library display"); click("Book list")
        clickDescription("Options for Fugitive Telemetry")
        click("Remove from library")
        until { runBlocking { app.library.dao.allBooks().none { it.id == "gr-filter" } } }
        compose.onAllNodesWithText("Remove from library?").assertCountEquals(0)
    }

    @Test fun sourceChecklistHidesMultipleProvidersAndResetRestoresTheLibrary() {
        save(Book(id = "sources-goodreads", title = "Readers’ Shelf", sourceId = "goodreads"))
        save(Book(id = "sources-audible", title = "Audible Recording", sourceId = "audible"))
        save(Book(id = "sources-local", title = "Local Recording"))
        app.preferences.update(app.preferences.state.value.copy(librarySort = LibrarySort.ADDED))
        launch(); waitCount("3 books")
        clickDescription("Filter library sources")
        compose.onNode(hasText("Goodreads") and hasClickAction()).assertIsOn()
        compose.onNode(hasText("Audible") and hasClickAction()).assertIsOn()
        compose.onNode(hasText("Other / local books") and hasClickAction()).assertIsOn()
        screenshot("library-source-providers")
        click("Goodreads")
        click("Audible")
        compose.onNode(hasText("Goodreads") and hasClickAction()).assertIsOff()
        compose.onNode(hasText("Audible") and hasClickAction()).assertIsOff()
        compose.onNode(hasText("Other / local books") and hasClickAction()).assertIsOn()
        click("Done"); waitCount("1 of 3 books")
        compose.onAllNodesWithText("Readers’ Shelf").assertCountEquals(0)
        compose.onAllNodesWithText("Audible Recording").assertCountEquals(0)
        compose.onAllNodesWithText("Local Recording").onFirst().assertIsDisplayed()
        compose.onNodeWithContentDescription("Filter library sources").assertIsSelected()
        screenshot("library-source-providers-filtered")
        clickDescription("Filter library sources")
        click("All sources"); click("Done"); waitCount("3 books")
        compose.onAllNodesWithText("Readers’ Shelf").onFirst().assertExists()
        compose.onAllNodesWithText("Audible Recording").onFirst().assertExists()
        compose.onAllNodesWithText("Local Recording").onFirst().assertExists()
        compose.onNodeWithContentDescription("Filter library sources").assertIsNotSelected()
    }

    private fun seed(): Triple<Book, Book, Book> {
        // No lastPlayedAt: a freshly played book would open the player. Dummy URIs are never played.
        val onDevice = save(Book(id = "header-on-device", title = "Alpha Lantern", author = "Ada Reader",
            tracks = listOf(AudioTrack("file:///data/local/tmp/header-alpha.mp3", "Chapter one", 4000))))
        val finished = save(Book(id = "header-finished", title = "Bravo Harbor", author = "Ben Writer", finished = true,
            tracks = listOf(AudioTrack("file:///data/local/tmp/header-bravo.mp3", "Chapter one", 4000))))
        val saved = save(Book(id = "header-saved", title = "Charlie Orchard", author = "Cy Author"))
        return Triple(onDevice, finished, saved)
    }

    @Test fun emptyLibrarySearchHandsTheQueryToExplore() {
        launch()
        clickDescription("Search library")
        compose.onNode(hasSetTextAction()).performTextInput("  The Culture  ")
        waitText("Search in Explore")
        screenshot("library-empty-search-explore")
        click("Search in Explore")
        until { exists(hasContentDescription("Back to Explore")) && exists(hasText("The Culture")) }
        compose.onAllNodesWithText("The Culture").onFirst().assertIsDisplayed()
        compose.onNodeWithContentDescription("Back to Explore").assertIsDisplayed()
        screenshot("library-query-in-explore")
    }

    @Test fun seededLibraryHeaderFiltersSearchesAndKeepsStateAcrossDownloads() {
        val (onDevice, finished, saved) = seed()
        launch(); waitText(onDevice.title)
        waitCount("3 books")
        assertTitleUpperLeft(); assertIconActions()
        compose.onAllNodes(hasContentDescription("Library display") and hasClickAction()).onFirst().assertIsDisplayed()
        listOf("Books", "Downloads", "Saved", "On device", "Not started", "Finished").forEach { label ->
            compose.onAllNodes(clickable(label, substring = label == "Downloads")).onFirst().assertExists()
        }
        assertChipSelected("Books")
        screenshot("library-header-seeded")

        // Status chips select the library and report a filtered count.
        clickFilter("On device"); waitChipSelected("On device"); waitCount("2 of 3 books")
        compose.onAllNodesWithText(saved.title).assertCountEquals(0)
        clickFilter("Finished"); waitChipSelected("Finished"); waitCount("1 of 3 books")
        compose.onAllNodesWithText(finished.title).onFirst().assertExists()
        compose.onAllNodesWithText(onDevice.title).assertCountEquals(0)
        clickFilter("Saved"); waitChipSelected("Saved"); waitCount("1 of 3 books")
        compose.onAllNodesWithText(saved.title).onFirst().assertExists()
        clickFilter("Books"); waitChipSelected("Books"); waitCount("3 books")

        // Search expands to a text field and closes back to the count.
        clickDescription("Search library")
        until { exists(hasText("Search your library")) }
        compose.onAllNodes(hasContentDescription("Close search") and hasClickAction()).onFirst().assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextInput("Alpha")
        until { !exists(hasText(finished.title)) && !exists(hasText(saved.title)) }
        compose.onAllNodesWithText(onDevice.title).onFirst().assertExists()
        clickDescription("Clear search")
        until { exists(hasText(finished.title)) && exists(hasText(saved.title)) }
        compose.onNode(hasSetTextAction()).performTextInput("Alpha")

        // Search and filter survive a Downloads round trip.
        clickFilter("On device"); waitChipSelected("On device")
        clickFilter("Downloads")
        waitText("No downloads")
        back()
        until { exists(hasText(onDevice.title)) }
        waitChipSelected("On device")
        compose.onAllNodes(hasSetTextAction() and hasText("Alpha")).onFirst().assertExists()
        compose.onAllNodesWithText(finished.title).assertCountEquals(0)

        // Selecting a status chip from Downloads returns to the library with that filter.
        clickFilter("Downloads"); waitText("No downloads")
        clickFilter("Saved"); waitChipSelected("Saved")
        clickDescription("Close search")
        until { !exists(hasContentDescription("Close search")) && exists(hasText(saved.title)) }
        waitCount("1 of 3 books")
        clickFilter("Books"); waitChipSelected("Books"); waitCount("3 books")

        // Sort toolbar: description and visible label follow the chosen sort.
        sortMenu("Author")
        until { exists(hasText("Author")) }
        sortMenu("Title")
        until { exists(hasText("Title")) }
        sortMenu("Recently played")
        waitText("No recently played books")
        click("Show newest added")

        // Library display menu switches between shelves and a flat list.
        clickDescription("Library display")
        until { exists(clickable("Series shelves")) && exists(clickable("Book list")) }
        click("Book list")
        until { exists(hasContentDescription("Options for ${onDevice.title}")) }
        clickDescription("Library display")
        until { exists(clickable("Series shelves")) }
        click("Series shelves")
        until { !exists(hasContentDescription("Options for ${onDevice.title}")) }
        compose.onAllNodesWithText(onDevice.title).onFirst().assertExists()
    }

    @Test fun freshEmptyLibraryHeaderAndOptionsAreAccessible() {
        launch(); waitText("Find your first listen")
        compose.onAllNodesWithText("Browse books").onFirst().assertIsDisplayed()
        assertTitleUpperLeft(); assertIconActions()
        listOf("Books", "Downloads", "On device", "Finished", "Saved").forEach { label ->
            compose.onAllNodes(clickable(label, substring = label == "Downloads")).onFirst().assertExists()
        }
        screenshot("library-header-empty")
        clickDescription("Library options")
        until { exists(hasText("Import audio files")) }
        compose.onAllNodes(hasText("Import audio files") and hasClickAction()).onFirst().assertIsDisplayed()
        // Dismiss the menu without launching the system file picker.
        back()
        waitGone(hasText("Import audio files"))
    }
    private fun assertNewListAboveNavigationInset() {
        compose.onNodeWithTag("library-new-list-action").assertIsDisplayed()
        val bounds = compose.onNodeWithTag("library-new-list-action").fetchSemanticsNode().boundsInWindow
        compose.runOnIdle {
            val decor = compose.activity.window.decorView
            val bottomInset = androidx.core.view.ViewCompat.getRootWindowInsets(decor)
                ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())?.bottom ?: 0
            val safeBottom = decor.height - bottomInset
            assertTrue("New list button must stay above navigation inset: $bounds, safe bottom $safeBottom",
                bounds.bottom <= safeBottom + 1f)
            assertTrue("New list must retain a full 48dp target", bounds.height >= 48f * decor.resources.displayMetrics.density - 1f)
        }
    }

    @Test fun emptyLibraryAllListsSheetKeepsCreationAvailable() {
        launch()
        click("All lists")
        waitText("Lists")
        compose.onNodeWithText("Default").assertIsDisplayed()
        compose.onNodeWithText("New list").assertIsDisplayed()
        assertNewListAboveNavigationInset()
        DesignCapture.capture(compose, "dec03-library-all-lists-empty-oled", hasText("New list"),
            "Actual Library opened All lists sheet with no books; isolated QA may retain unrelated empty lists",
            ThemeMode.BLACK, "library-header")
    }

    @Test fun allListsSheetShowsPopulatedSeparatedRowsAndSelectsList() {
        app.preferences.update(app.preferences.state.value.copy(librarySort = LibrarySort.ADDED, librarySortDescending = null))
        val lists = runBlocking { listOf(app.library.createList("Sample · Weekend listens"),
            app.library.createList("Sample · Favourite books with a longer list name")) }
        try {
            save(Book(id = "list-sheet-one", title = "Sample · One saved book", author = "Sample Author"))
            save(Book(id = "list-sheet-two", title = "Sample · Two saved books", author = "Sample Author"))
            save(Book(id = "list-sheet-default", title = "Sample · Unsorted book", author = "Sample Author"))
            runBlocking {
                app.library.setBookLists("list-sheet-one", setOf(lists[0].id, lists[1].id))
                app.library.setBookLists("list-sheet-two", setOf(lists[0].id))
            }
            launch()
            waitCount("3 books")
            click("All lists")
            waitText("Lists")
            compose.onNodeWithText(lists[0].name).assertIsDisplayed()
            compose.onNodeWithText(lists[1].name).assertIsDisplayed()
            assertNewListAboveNavigationInset()
            DesignCapture.capture(compose, "dec03-library-all-lists-populated-oled", hasText(lists[1].name),
                "Actual Library All lists sheet; three saved sample books, overlapping custom lists, and a long list name",
                ThemeMode.BLACK, "library-header")
            click(lists[0].name)
            waitGone(hasText("New list"))
            waitCount("2 of 3 books")
            compose.onAllNodesWithText("Sample · Unsorted book").assertCountEquals(0)
        } finally { runBlocking { lists.forEach { app.library.deleteList(it.id) } } }
    }

    @Test fun continueStripSeeAllHasBackAndRestoresOriginalLibrary() {
        val file = File(app.filesDir, "continue-fixture.wav")
        InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { input -> file.outputStream().use(input::copyTo) }
        try {
            save(Book(id = "continue-one", title = "One in progress", positionMs = 30_000, lastPlayedAt = 5,
                tracks = listOf(AudioTrack(file.toURI().toString(), "One", durationMs = 120_000)), durationMs = 120_000))
            save(Book(id = "finished-one", title = "Finished book", finished = true, lastPlayedAt = 4,
                tracks = listOf(AudioTrack(file.toURI().toString(), "Finished", durationMs = 120_000))))
            app.preferences.update(app.preferences.state.value.copy(librarySort = LibrarySort.ADDED, librarySortDescending = null))
            launch(); waitText("Continue listening")
            compose.onNodeWithContentDescription("Continue One in progress").assertIsDisplayed()
            compose.onNodeWithContentDescription("Continue One in progress").performTouchInput { longClick() }
            waitText("Manage lists")
            compose.onNodeWithText("Open book details").assertDoesNotExist()
            back()
            waitGone(hasText("Manage lists"))
            click("See all →")
            until { exists(hasContentDescription("Back to library")) }
            compose.onNodeWithText("One in progress").assertIsDisplayed()
            compose.onAllNodesWithText("Finished book").assertCountEquals(0)
            compose.onAllNodesWithContentDescription("Continue One in progress").assertCountEquals(0)
            assertEquals(LibrarySort.ADDED, app.preferences.state.value.librarySort)
            DesignCapture.capture(compose, "dec03-library-continue-all-oled", hasContentDescription("Back to library"),
                "Actual Library Continue listening destination; unfinished playable sample book and visible Back, finished book omitted",
                ThemeMode.BLACK, "library-header")
            compose.onNodeWithText("One in progress").performClick()
            waitText("Added to library")
            back()
            until { exists(hasContentDescription("Back to library")) }
            compose.onNodeWithContentDescription("Back to library").performClick()
            until { exists(hasContentDescription("Continue One in progress")) }
            waitSort("Newest added")
            click("See all →")
            until { exists(hasContentDescription("Back to library")) }
            back()
            until { exists(hasContentDescription("Continue One in progress")) }
            waitSort("Newest added")
        } finally { file.delete() }
    }

    @Test fun restoredCustomListSurvivesInitialLoadAndDeletedListFallsBack() {
        val (member, other, _) = seed()
        val list = runBlocking { app.library.createList("Restored weekend list") }
        try {
            runBlocking { app.library.setBookLists(member.id, setOf(list.id)) }
            app.preferences.update(app.preferences.state.value.copy(librarySort = LibrarySort.ADDED))
            val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(compose)
            restoration.setContent { MyAudiobooks(app, connection) }
            launched = true
            waitCount("3 books")
            click("All lists"); waitText("Lists"); click(list.name)
            waitCount("1 of 3 books")
            compose.onNodeWithText(member.title).assertExists()
            compose.onAllNodesWithText(other.title).assertCountEquals(0)

            restoration.emulateSavedInstanceStateRestore()
            waitText(list.name); waitCount("1 of 3 books")
            compose.onNodeWithText(member.title).assertExists()
            compose.onAllNodesWithText(other.title).assertCountEquals(0)

            runBlocking { app.library.deleteList(list.id) }
            waitText("All lists"); waitCount("3 books")
            compose.onNodeWithText(other.title).assertExists()
            restoration.emulateSavedInstanceStateRestore()
            waitText("All lists"); waitCount("3 books")
        } finally { runBlocking { app.library.deleteList(list.id) } }
    }

    @Test fun bookshelfDragScrollsPastRecycledSourceToDistantList() {
        val prefs = app.getSharedPreferences("library_display", 0)
        val oldMode = prefs.all["bookshelf"] as? Boolean
        val order = app.getSharedPreferences("bookshelf_order", 0)
        val oldOrder = order.all
        val lists = List(12) { LibraryList(name = "Reading list ${it + 1}", createdAt = it.toLong()) }
        val cover = File(app.cacheDir, "edge-scroll-qa.jpg")
        try {
            InstrumentationRegistry.getInstrumentation().context.assets.open("website-fixtures/cover-0.jpg")
                .use { input -> cover.outputStream().use(input::copyTo) }
            val book = save(Book(id = "edge-move", title = "Dungeon Crawler Carl", author = "Matt Dinniman",
                coverUrl = cover.toURI().toString()))
            runBlocking {
                lists.forEach { app.library.dao.insertList(it) }
                app.library.setBookLists(book.id, setOf(lists.first().id))
            }
            order.edit().clear().commit()
            prefs.edit().putBoolean("bookshelf", true).commit()
            launch()
            waitText(lists.first().name)
            clickDescription("Library display")
            click("Edit shelves")
            waitText("Done")
            val target = compose.onNodeWithContentDescription("Drop on ${lists.last().name}")
            target.assertDoesNotExist()
            val viewport = compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("Done")))
                .fetchSemanticsNode().boundsInRoot
            val start = compose.onNodeWithContentDescription(book.title).fetchSemanticsNode().boundsInRoot.center
            val root = compose.onRoot()
            root.performTouchInput {
                down(start)
                moveTo(androidx.compose.ui.geometry.Offset(start.x, viewport.bottom - 12f), delayMillis = 600)
            }
            // Keep holding through lazy disposal of the original row. Default follows the last custom list.
            val lastRow = hasContentDescription("Drop on Default") or hasStateDescription("Move to Default")
            until(timeoutMs = 35_000) {
                runCatching { compose.onNode(lastRow).assertIsDisplayed() }.isSuccess
            }
            compose.onNodeWithText(lists.first().name).assertDoesNotExist()
            val end = target.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.center
            root.performTouchInput { moveTo(end, delayMillis = 200) }
            DesignCapture.awaitDisplayed(compose, hasStateDescription("Move to ${lists.last().name}"))
            root.performTouchInput { up() }
            until { runBlocking { app.library.dao.allListMemberships() } == listOf(LibraryListMembership(lists.last().id, book.id)) }
            click("Done")
            waitText(lists.last().name)
            compose.onNodeWithContentDescription(book.title).assertIsDisplayed()
        } finally {
            runBlocking { lists.forEach { app.library.deleteList(it.id) } }
            cover.delete()
            order.edit().clear().apply { oldOrder.forEach { (key, value) -> putString(key, value as String) } }.commit()
            prefs.edit().apply { if (oldMode == null) remove("bookshelf") else putBoolean("bookshelf", oldMode) }.commit()
        }
    }

    @Test fun bookshelfMovesBooksAcrossListsAndRestoresInsertionOrder() {
        val prefs = app.getSharedPreferences("library_display", 0)
        val oldMode = prefs.all["bookshelf"] as? Boolean
        val order = app.getSharedPreferences("bookshelf_order", 0)
        val oldOrder = order.all
        val source = LibraryList(name = "Up next", createdAt = 1L)
        val destination = LibraryList(name = "Weekend listens", createdAt = 2L)
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val records = org.json.JSONArray(assets.open("website-fixtures/books.json").bufferedReader().use { it.readText() })
        val covers = List(5) { File(app.cacheDir, "move-qa-$it.jpg") }
        try {
            val books = covers.mapIndexed { index, cover ->
                val record = records.getJSONObject(index)
                assets.open("website-fixtures/${record.getString("cover")}").use { input -> cover.outputStream().use(input::copyTo) }
                save(Book(id = "move-$index", title = record.getString("title"), author = record.getString("author"),
                    addedAt = 1000L - index, coverUrl = cover.toURI().toString()))
            }
            runBlocking {
                app.library.dao.insertList(source)
                app.library.dao.insertList(destination)
                books.forEach { app.library.setBookLists(it.id, setOf(source.id)) }
            }
            order.edit().clear().commit()
            prefs.edit().putBoolean("bookshelf", true).commit()
            app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.DARK))
            launch()
            fun cover(index: Int) = compose.onNodeWithContentDescription(books[index].title)
            fun center(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().boundsInRoot.center
            fun memberships() = runBlocking { app.library.dao.allListMemberships().toSet() }
            fun expected(moved: Int) = books.mapIndexed { index, book ->
                LibraryListMembership(if (index < moved) destination.id else source.id, book.id)
            }.toSet()
            fun drag(index: Int, end: androidx.compose.ui.geometry.Offset, canceled: Boolean = false,
                whileHeld: () -> Unit = {}) {
                val start = center(cover(index))
                val root = compose.onRoot()
                root.performTouchInput { down(start) }
                // Deliver separate frames so a placement animation can run while the pointer is moving.
                compose.mainClock.autoAdvance = false
                try {
                    repeat(24) { step ->
                        root.performTouchInput { moveTo(start + (end - start) * ((step + 1) / 24f), 32) }
                        compose.mainClock.advanceTimeBy(32)
                        compose.waitForIdle()
                    }
                } finally {
                    compose.mainClock.autoAdvance = true
                }
                compose.waitForIdle()
                whileHeld()
                root.performTouchInput { if (canceled) cancel() else up() }
                compose.waitForIdle()
            }
            fun captureDrag(name: String, list: LibraryList) {
                DesignCapture.capture(compose, name, hasStateDescription("Move to ${list.name}"),
                    "Library with a book held over ${list.name} before release", ThemeMode.DARK, "library-header",
                    captureScope = "component")
            }
            waitText(source.name)
            clickDescription("Library display")
            click("Edit shelves")
            val empty = compose.onNodeWithContentDescription("Drop on ${destination.name}")
            DesignCapture.awaitDisplayed(compose, hasContentDescription("Drop on ${destination.name}"))
            val first = center(cover(0))
            val second = center(cover(1))
            val step = second.x - first.x
            // The neighbor must have moved a full slot before release, then returned on cancellation.
            drag(0, second.copy(x = second.x + step * .2f), canceled = true) {
                assertEquals(first.x, center(cover(1)).x, step * .1f)
                captureDrag("bookshelf-same-shelf-gap", source)
            }
            assertEquals(second.x, center(cover(1)).x, step * .1f)
            assertEquals(first.x, center(cover(0)).x, step * .1f)
            // Neither a canceled drag nor a drop above the shelves may write through to Room.
            drag(0, center(empty), canceled = true)
            assertEquals(expected(0), memberships())
            drag(0, center(compose.onNodeWithText("Done")))
            assertEquals(expected(0), memberships())
            assertTrue(center(cover(0)).x < center(cover(1)).x)
            drag(0, center(empty)) {
                captureDrag("bookshelf-move-empty", destination)
                // Moving the first spacer to the end of a wide shelf must not scroll the row.
                assertEquals(first.x, center(cover(1).assertIsDisplayed()).x, step * .1f)
                assertEquals(second.x, center(cover(2).assertIsDisplayed()).x, step * .1f)
            }
            until { memberships() == expected(1) }
            waitGone(hasContentDescription("Drop on ${destination.name}"))
            until { runCatching { center(cover(0)).y > center(cover(1)).y }.getOrDefault(false) }
            val target = center(cover(0))
            // Both rows preview the move, while the persisted lists remain unchanged until drop.
            fun assertPreview() {
                assertEquals(first.x, center(cover(2)).x, step * .1f)
                assertEquals(target.x + step, center(cover(0)).x, step * .1f)
                assertEquals(expected(1), memberships())
            }
            drag(1, target, canceled = true) { assertPreview() }
            assertEquals(second.x, center(cover(2)).x, step * .1f)
            assertEquals(target.x, center(cover(0)).x, step * .1f)
            assertEquals(expected(1), memberships())
            drag(1, target) {
                captureDrag("bookshelf-move-insert", destination)
                assertPreview()
            }
            until { memberships() == expected(2) }
            click("Done")
            waitText("2 shelves · 5 books")
            clickDescription("Library display")
            click("Book list")
            waitText("5 books")
            clickDescription("Library display")
            click("Bookshelf")
            waitText("2 shelves · 5 books")
            assertTrue(center(cover(1)).y > center(cover(2)).y)
            assertTrue(center(cover(1)).x < center(cover(0)).x)
            assertEquals(expected(2), memberships())
            DesignCapture.capture(compose, "bookshelf-moved", hasText(destination.name),
                "Library after switching views and returning to the saved list order", ThemeMode.DARK, "library-header")
        } finally {
            runBlocking {
                app.library.deleteList(source.id)
                app.library.deleteList(destination.id)
            }
            covers.forEach { it.delete() }
            order.edit().clear().apply { oldOrder.forEach { (key, value) -> putString(key, value as String) } }.commit()
            prefs.edit().apply { if (oldMode == null) remove("bookshelf") else putBoolean("bookshelf", oldMode) }.commit()
        }
    }

    @Test fun bookshelfFooterCreatesListWithoutChangingSelection() {
        val prefs = app.getSharedPreferences("library_display", 0)
        val oldMode = prefs.all["bookshelf"] as? Boolean
        val originalLists = runBlocking { app.library.dao.allLists() }
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val covers = List(3) { File(app.cacheDir, "footer-qa-$it.jpg") }
        val name = "Weekend listens"
        try {
            val titles = listOf("Dungeon Crawler Carl", "Carl’s Doomsday Scenario", "The Dungeon Anarchist’s Cookbook")
            covers.forEachIndexed { index, cover ->
                assets.open("website-fixtures/cover-$index.jpg").use { input -> cover.outputStream().use(input::copyTo) }
                save(Book(id = "footer-$index", title = titles[index], author = "Matt Dinniman",
                    addedAt = 1000L - index, coverUrl = cover.toURI().toString()))
            }
            prefs.edit().putBoolean("bookshelf", true).commit()
            app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.DARK))
            launch()
            val footer = compose.onNodeWithText("Create a list")
            waitText("Create a list")
            footer.assertIsDisplayed().assertHasClickAction()
            DesignCapture.capture(compose, "bookshelf-create-list", hasText("Create a list"),
                "Library in Bookshelf view with three saved books and the list prompt", ThemeMode.DARK, "library-header")
            footer.performClick()
            waitText("New list")
            compose.onNodeWithText("Save").assertIsNotEnabled()
            click("Cancel")
            waitGone(hasText("New list"))
            assertEquals(originalLists, runBlocking { app.library.dao.allLists() })
            clickDescription("Library display")
            click("Edit shelves")
            waitText("Done")
            footer.assertDoesNotExist()
            click("Done")
            waitText("Create a list")
            footer.performClick()
            waitText("New list")
            compose.onNode(hasSetTextAction()).performTextInput(name)
            DesignCapture.capture(compose, "bookshelf-name-list", hasText(name),
                "Direct list creation from the Bookshelf footer", ThemeMode.DARK, "library-header")
            click("Save")
            waitText("List created. Long-press a book and choose Manage lists.")
            compose.onNodeWithText("All lists").assertIsDisplayed()
            val created = runBlocking { app.library.dao.allLists() }.minus(originalLists.toSet()).single()
            assertEquals(name, created.name)
            compose.onNodeWithText(name).assertDoesNotExist()
            compose.onNodeWithContentDescription(titles.first()).performTouchInput { longClick() }
            waitText("Manage lists")
            click("Manage lists")
            waitText(name)
            click(name)
            click("Done")
            waitText("2 shelves · 3 books")
            compose.onNodeWithText(name).assertIsDisplayed()
            assertTrue(runBlocking { app.library.dao.allListMemberships() }.contains(LibraryListMembership(created.id, "footer-0")))
            clickDescription("Search library")
            until { exists(hasSetTextAction()) }
            footer.assertDoesNotExist()
            clickDescription("Close search")
            waitText("Create a list")
            footer.performScrollTo().assertIsDisplayed()
            DesignCapture.capture(compose, "bookshelf-added-list", hasText("Create a list"),
                "New list becomes a shelf after assigning the first book", ThemeMode.DARK, "library-header")
            click("All lists")
            waitText("New list")
            click(name)
            waitText("1 shelf · 1 book")
            footer.assertDoesNotExist()
        } finally {
            runBlocking {
                app.library.dao.allLists().filter { it.name == name && it !in originalLists }.forEach { app.library.deleteList(it.id) }
            }
            covers.forEach { it.delete() }
            prefs.edit().apply { if (oldMode == null) remove("bookshelf") else putBoolean("bookshelf", oldMode) }.commit()
        }
    }

    @Test fun customListSearchAndSortSurviveDownloadsRoundTrip() {
        val (first, _, _) = seed()
        val list = runBlocking { app.library.createList("Weekend listening") }
        try {
            runBlocking { app.library.setBookLists(first.id, setOf(list.id)) }
            app.preferences.update(app.preferences.state.value.copy(librarySort = LibrarySort.TITLE, librarySortDescending = true))
            launch(); waitCount("3 books")
            click("All lists"); click(list.name); waitCount("1 of 3 books")
            clickFilter("On device")
            clickDescription("Search library")
            compose.onNode(hasSetTextAction()).performTextInput("Alpha")
            clickFilter("Downloads"); waitText("No downloads")
            compose.onNodeWithText(list.name).assertIsDisplayed()
            assertIconActions()
            clickFilter("Downloads")
            waitChipSelected("On device")
            assertEquals(LibrarySort.TITLE, app.preferences.state.value.librarySort)
            assertEquals(true, app.preferences.state.value.librarySortDescending)
            compose.onNode(hasSetTextAction() and hasText("Alpha")).assertExists()
            compose.onNodeWithText(list.name).assertIsDisplayed()
            back(); waitCount("1 of 3 books")
            DesignCapture.capture(compose, "listener-library-original-custom-list-oled", hasText(list.name),
                "Original single-row Library after queue round trip with custom list and filter retained", ThemeMode.BLACK, "library-header")
            click("Library"); waitChipSelected("Books")
            compose.onNodeWithText(list.name).assertIsDisplayed()
            waitCount("1 of 3 books")
        } finally { runBlocking { app.library.deleteList(list.id) } }
    }

    @Test fun emptyOriginalLibraryKeepsCloudActionReachable() {
        launch()
        assertChipSelected("Books")
        DesignCapture.capture(compose, "listener-library-original-fresh-oled", hasText("Books"),
            "Actual fresh Library with original single filter and destination row", ThemeMode.BLACK, "library-header")
        clickFilter("Downloads"); waitText("No downloads")
        assertChipSelected("Downloads")
        assertIconActions()
        clickFilter("In cloud")
        waitText("Connect Audiobookshelf")
        click("Connect Audiobookshelf")
        until { exists(hasContentDescription("Back to Profile")) }
    }

    @Test fun populatedLibraryHeaderUsesRealArtwork() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val fixtures = org.json.JSONArray(assets.open("website-fixtures/books.json").bufferedReader().use { it.readText() })
        repeat(minOf(8, fixtures.length())) { index ->
            val item = fixtures.getJSONObject(index)
            val cover = File(app.cacheDir, "library-header-cover-$index.jpg")
            assets.open("website-fixtures/${item.getString("cover")}").use { input -> cover.outputStream().use(input::copyTo) }
            save(Book(id = "header-artwork-$index", title = item.getString("title"), author = item.getString("author"),
                coverUrl = cover.toURI().toString(), addedAt = 1_000L - index))
            runBlocking { check(app.imageLoader.execute(coil.request.ImageRequest.Builder(app).data(cover.toURI().toString()).build()) is coil.request.SuccessResult) }
        }
        app.preferences.update(app.preferences.state.value.copy(librarySort = LibrarySort.ADDED))
        launch(); waitCount("8 books")
        DesignCapture.capture(compose, "listener-library-original-populated-oled", hasText("8 books"),
            "Actual original single-row Library header with matched sample title/artwork", ThemeMode.BLACK, "library-header")
    }

}
