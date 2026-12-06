package app.mybooks

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.data.ThemeMode
import app.mybooks.ui.PlayerCoverCutouts
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Isolated native artwork persistence checks and an opt-in real-cover manual fixture. */
class PlayerCoverCutoutTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as AudiobookApp

    @Test fun playerArtworkRoundTripsAlphaWithoutReplacingOriginal() = runBlocking {
        assumeTrue(app.packageName == "app.mybooks.coverqa")
        val original = File(app.cacheDir, "cutout-store-original.jpg")
        instrumentation.context.assets.open("website-fixtures/cover-0.jpg").use { input -> original.outputStream().use(input::copyTo) }
        val before = original.readBytes()
        val source = Uri.fromFile(original).toString()
        val store = PlayerCoverCutouts(app)
        val bitmap = Bitmap.createBitmap(3, 3, Bitmap.Config.ARGB_8888)
        bitmap.setPixel(1, 1, 0xffcc8833.toInt())
        try {
            val path = store.apply("alpha-roundtrip", source, bitmap)
            assertEquals(path, PlayerCoverCutouts(app).find("alpha-roundtrip", source))
            assertNull(store.find("other-book", source))
            assertNull(store.find("alpha-roundtrip", "$source?changed"))
            val saved = BitmapFactory.decodeFile(path)
            assertEquals(0, saved.getPixel(0, 0) ushr 24)
            assertEquals(255, saved.getPixel(1, 1) ushr 24)
            saved.recycle()
            bitmap.setPixel(1, 1, 0)
            val replacement = store.apply("alpha-roundtrip", source, bitmap)
            assertNotEquals("Re-editing must invalidate the image-loader identity", path, replacement)
            assertFalse("Superseded player override is removed", File(path).exists())
            val replaced = BitmapFactory.decodeFile(replacement)
            assertEquals(0, replaced.getPixel(1, 1) ushr 24)
            replaced.recycle()
            assertArrayEquals(before, original.readBytes())
            store.restore("alpha-roundtrip", source)
            store.restore("alpha-roundtrip", source)
            assertNull(store.find("alpha-roundtrip", source))
            assertArrayEquals(before, original.readBytes())
        } finally { bitmap.recycle(); store.restore("alpha-roundtrip", source); original.delete() }
    }

    @Test fun seedRealCoverForManualPlayerCheck() = runBlocking {
        assumeTrue(app.packageName == "app.mybooks.coverqa")
        assumeTrue(InstrumentationRegistry.getArguments().getString("seedCoverFixture") == "yes")
        val coverName = InstrumentationRegistry.getArguments().getString("fixtureCover") ?: "cover-0.jpg"
        check(coverName in setOf("cover-0.jpg", "cover-3.jpg", "floralinda.jpg", "pick-5.jpg"))
        val art = File(app.filesDir, "cover-qa-$coverName")
        instrumentation.context.assets.open("website-fixtures/$coverName").use { input -> art.outputStream().use(input::copyTo) }
        val audio = File(app.filesDir, "cover-qa.wav")
        instrumentation.context.assets.open("playback-check.wav").use { input -> audio.outputStream().use(input::copyTo) }
        app.welcome.finish(skipped = true)
        val theme = ThemeMode.valueOf(InstrumentationRegistry.getArguments().getString("fixtureTheme") ?: "LIGHT")
        app.preferences.update(app.preferences.state.value.copy(theme = theme, autoSleep = false, nighttimeBlackTheme = false))
        check(app.getSharedPreferences("preferences", 0).edit().putString("theme", theme.name).commit())
        app.library.dao.save(Book(id = "cover-qa", title = when (coverName) {
            "cover-3.jpg" -> "All Systems Red"
            "floralinda.jpg" -> "Floralinda"
            "pick-5.jpg" -> "Project Hail Mary"
            else -> "Dungeon Crawler Carl"
        }, author = "Real cover artwork · sample audio", coverUrl = Uri.fromFile(art).toString(),
            lastPlayedAt = System.currentTimeMillis(), tracks = List(30) { AudioTrack(Uri.fromFile(audio).toString(), "QA audio ${it + 1}", 4_000) }))
    }
}
