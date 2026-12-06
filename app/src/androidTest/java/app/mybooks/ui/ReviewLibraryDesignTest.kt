@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.mybooks.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.playback.PlaybackState
import java.io.File
import org.junit.*

/** Native Library surfaces in a fixture shell. Audio/progress/covers are synthetic, never played. */
class ReviewLibraryDesignTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val files = mutableListOf<File>()
    private var previousDisplay: Map<String, *>? = null

    @Before fun setup() {
        check(app.packageName == "app.mybooks.redesignqa")
        check(compose.activity.resources.configuration.fontScale == 1f)
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        val display = app.getSharedPreferences("library_display", 0)
        previousDisplay = display.all.toMap()
        display.edit().clear().putBoolean("series", true).putStringSet("excluded_source_ids", emptySet()).commit()
    }

    @After fun cleanup() {
        if (app.packageName != "app.mybooks.redesignqa") return
        previousDisplay?.let { previous ->
            val editor = app.getSharedPreferences("library_display", 0).edit().clear()
            previous.forEach { (key, value) -> when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is String -> editor.putString(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            } }
            editor.commit()
        }
        files.forEach { it.delete() }
    }

    private fun cover(name: String, square: Boolean, color: Int): String {
        val file = File(app.cacheDir, "review-library-$name.png").also(files::add)
        val bitmap = Bitmap.createBitmap(240, if (square) 240 else 320, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(color)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Color.WHITE; textSize = 24f }
        canvas.drawText("SAMPLE", 24f, 48f, paint)
        canvas.drawText(name, 24f, 88f, paint)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return file.toURI().toString()
    }

    private fun books(): List<Book> {
        val square = cover("Square", true, Color.rgb(111, 81, 62))
        val portrait = cover("Portrait", false, Color.rgb(83, 91, 75))
        fun audio(id: String, title: String, position: Long = 0, finished: Boolean = false, cover: String = portrait) =
            Book(id = id, title = title, author = "Fixture Author", coverUrl = cover, addedAt = 1000,
                lastPlayedAt = if (position > 0) 100 else 0, positionMs = position, finished = finished,
                tracks = listOf(AudioTrack("file:///fixture/$id.m4b", "$id.m4b", durationMs = 36_000_000, sizeBytes = 820_000_000)))
        return listOf(
            audio("current", "Currently listening to a long audiobook title", 9_000_000, cover = square),
            audio("other", "Another book in progress", 18_000_000),
            audio("third", "A square audiobook cover", 3_000_000, cover = square),
            audio("unstarted", "A Very Long Unstarted Book Title with a Subtitle and More Words"),
            audio("finished", "Finished recording", finished = true, cover = square),
            Book(id = "saved", title = "Saved for a future listen", author = "Fixture Writer", coverUrl = portrait, addedAt = 1000),
            Book(id = "missing", title = "Missing audio with a long title", author = "Fixture Writer", coverUrl = square,
                addedAt = 1000, acquisitionId = "missing-audio", durationMs = 36_000_000,
                tracks = listOf(AudioTrack("missing:review-fixture", "Missing recording.m4b", durationMs = 36_000_000))),
        )
    }

    @Composable private fun LibraryShell(books: List<Book>, showSort: Boolean) {
        var sort by remember { mutableStateOf(LibrarySort.ADDED) }
        var descending by remember { mutableStateOf(true) }
        var sortOpen by remember { mutableStateOf(showSort) }
        val current = books.firstOrNull { it.hasAudio }
        Scaffold(topBar = { LibraryTopBar(false, {}, {}) }, bottomBar = {
            Column {
                if (current != null) MiniPlayer(PlaybackState(bookId = current.id, title = current.title,
                    positionMs = current.positionMs, trackIndex = 0, durationMs = 36_000_000), current, onClick = {}, onToggle = {})
                NavigationBar {
                    listOf("Library" to Icons.AutoMirrored.Rounded.MenuBook, "Discover" to Icons.Rounded.Explore,
                        "Profile" to Icons.Rounded.PersonOutline).forEach { (label, icon) ->
                        NavigationBarItem(selected = label == "Library", onClick = {}, icon = { Icon(icon, null) }, label = { Text(label) })
                    }
                }
            }
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                LibraryFilters(false, 0, "All", {}, {})
                LibraryScreen(books = books, follows = emptyList(), sort = sort,
                    onSort = { sort = it; descending = it.defaultDescending }, onBook = {}, onPlay = {},
                    filter = "All", query = "", onClearQuery = {}, onShowAll = {}, onDiscover = {},
                    onUnfollow = {}, onBrowseFollow = {}, onBrowseSeries = { _, _ -> }, onLibraryAction = { _, _ -> },
                    currentBookId = current?.id, descending = descending, onDirection = { descending = it })
            }
        }
        if (sortOpen) LibrarySortSheet(sort, descending, { sort = it }, { descending = it }, { sortOpen = false })
    }

    private fun themes(name: String, books: List<Book>, showSort: Boolean = false, ready: SemanticsMatcher) {
        val theme = mutableStateOf(ThemeMode.LIGHT)
        compose.setContent { AppTheme(theme.value) { Surface(Modifier.fillMaxSize()) { LibraryShell(books, showSort) } } }
        DesignCapture.reviewThemes().forEach { (mode, suffix) ->
            compose.runOnIdle { theme.value = mode }
            DesignCapture.capture(compose, "$name-$suffix", ready,
                "Synthetic library, SAMPLE cover art and paused mini-player in a fixture shell using native Library/header/navigation components; no playback or upgrade claim",
                mode, "review-library-20261108", "full-screen")
        }
    }

    @Test fun shelvesAndContinueThemes() = themes("review-library-books", books(), ready = hasText("Continue listening"))

    @Test fun compactListThemes() {
        app.getSharedPreferences("library_display", 0).edit().putBoolean("series", false).commit()
        themes("review-library-list", books().filter { it.id in setOf("current", "missing", "finished", "saved") },
            ready = hasContentDescription("Options for Currently listening to a long audiobook title"))
    }

    @Test fun savedReleaseRowsThemes() {
        app.getSharedPreferences("library_display", 0).edit().putBoolean("series", false).commit()
        val today = java.time.LocalDate.now()
        val books = listOf(
            Book(id = "future", title = "The next adventure", author = "Fixture Writer", releaseDate = today.plusDays(8).toString()),
            Book(id = "recent", title = "A recent release", author = "Fixture Writer", releaseDate = today.minusMonths(2).toString()),
            Book(id = "old", title = "An older favorite", author = "Fixture Writer", releaseDate = today.minusYears(2).toString()),
            Book(id = "unknown", title = "A saved book without a date", author = "Fixture Writer"),
        )
        themes("listener-review-library-releases", books, ready = hasText("The next adventure"))
        compose.onNodeWithText(requireNotNull(notableRelease(books[0].releaseDate))).assertIsDisplayed()
        compose.onNodeWithText(requireNotNull(notableRelease(books[1].releaseDate))).assertIsDisplayed()
        compose.onAllNodesWithText("Releases", substring = true).assertCountEquals(1)
        compose.onAllNodesWithText("Released", substring = true).assertCountEquals(1)
    }

    @Test fun sortSheetThemes() = themes("review-library-sort", books(), showSort = true, ready = hasText("Narrator"))

    @Test fun freshEmptyThemes() = themes("review-library-empty", emptyList(), ready = hasText("Browse books"))
}
