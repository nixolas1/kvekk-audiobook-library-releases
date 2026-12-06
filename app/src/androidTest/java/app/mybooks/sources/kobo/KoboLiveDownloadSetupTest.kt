package app.mybooks.sources.kobo

import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.Book
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in setup for a user-authorized native download check; never signs in or deletes data. */
class KoboLiveDownloadSetupTest {
    @Test fun prepareSeparateAutomaticNoodleTarget() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        assumeTrue(InstrumentationRegistry.getArguments().getString("prepareKoboTarget") == "true")
        val recording = KoboAccount.get(app).library().single { it.title.equals("Automatic Noodle", true) }
        val gallery = InstrumentationRegistry.getArguments().getString("galleryAvailable") == "true"
        val id = if (gallery) "qa-kobo-gallery-available-20261113" else "qa-kobo-native-download-20261113"
        val existing = app.library.dao.book(id)
        if (existing == null) app.library.dao.save(Book(id = id, title = if (gallery) "Automatic Noodle · available check" else "Automatic Noodle · download check",
            author = recording.author, sourceId = KoboSource.ID, sourceBookId = recording.id,
            description = "Separate QA target for the authorized Kobo download check. The original imported book and its audio remain unchanged."))
        else assertFalse("Use the existing completed fixture rather than downloading again", existing.tracks.isNotEmpty())
        Unit
    }
    @Test fun removeUnusedGalleryTarget() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        assumeTrue(InstrumentationRegistry.getArguments().getString("cleanupGalleryTarget") == "true")
        app.library.dao.book("qa-kobo-gallery-available-20261113")?.let { book ->
            check(book.tracks.isEmpty()) { "A completed book must be preserved" }
            app.library.dao.removeBook(book)
        }
        Unit
    }

}
