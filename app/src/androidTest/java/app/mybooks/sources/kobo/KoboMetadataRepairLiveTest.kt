package app.mybooks.sources.kobo

import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Opt-in reconstruction check using the listener-authorized Nov13 audio copy, never a real upgrade claim. */
class KoboMetadataRepairLiveTest {
    @Test fun repairReconstructedPriorTrackNamesWithoutChangingAudioOrProgress() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        assumeTrue(InstrumentationRegistry.getArguments().getString("repairPriorKoboMetadata") == "true")
        val prior = app.library.dao.allBooks().single { it.title == "Automatic Noodle - restored Nov13 check" }
        check(prior.tracks.size == 25)
        val edition = KoboAccount.get(app).library().single { it.title.equals("Automatic Noodle", true) }
        val shaped = prior.copy(title = "Automatic Noodle · restored Nov13 check", author = edition.author, sourceId = KoboSource.ID, sourceBookId = edition.id, coverUrl = null,
            positionMs = 13_000, tracks = prior.tracks.mapIndexed { index, track ->
                track.copy(name = "%03d - %05d.mp3".format(index + 1, index + 1))
            })
        app.library.dao.save(shaped)
        app.koboLibrary.ownedBooks()
        val repaired = requireNotNull(app.library.dao.book(prior.id))
        val urisPreserved = repaired.tracks.map { it.uri } == shaped.tracks.map { it.uri }
        val namesReadable = repaired.tracks.all { !Regex("^[\\d .-]+(?:mp3)?$").matches(it.name) }
        check(urisPreserved && repaired.positionMs == 13_000L && namesReadable && repaired.coverUrl?.startsWith("file:") == true)
        File(app.getExternalFilesDir(null), "kobo-prior-metadata-repair.json").writeText(JSONObject()
            .put("scope", "reconstructed prior download from preserved original files")
            .put("tracks", repaired.tracks.size).put("urisPreserved", urisPreserved)
            .put("progressPreserved", repaired.positionMs == 13_000L).put("readableNames", namesReadable)
            .put("cachedCoverPresent", repaired.coverUrl?.startsWith("file:") == true).toString(2))
        Unit
    }
    @Test fun recordActualDefaultFolderDownloadEvidence() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        assumeTrue(InstrumentationRegistry.getArguments().getString("inspectKoboDownload") == "true")
        val book = app.library.dao.allBooks().single { it.title == "Automatic Noodle" && it.sourceId == KoboSource.ID }
        val root = android.provider.DocumentsContract.getTreeDocumentId(requireNotNull(app.preferences.destination))
        val documentIds = book.tracks.map { android.provider.DocumentsContract.getDocumentId(android.net.Uri.parse(it.uri)) }
        val perBookFolder = documentIds.all { it.startsWith("$root/Automatic Noodle/") }
        val cover = book.coverUrl?.let { android.net.Uri.parse(it).path }?.let(::File)
        check(book.tracks.size == 25 && perBookFolder && cover?.isFile == true)
        val result = JSONObject().put("scope", "actual authorized Kobo account download")
            .put("trackCount", book.tracks.size).put("preferencesDestinationReused", true)
            .put("perBookFolder", perBookFolder).put("cachedLocalCover", cover?.isFile == true)
            .put("firstChapterReadable", book.tracks.first().name.contains("Opening Credits"))
            .put("durationMs", book.tracks.sumOf { it.durationMs })
        check(result.getBoolean("firstChapterReadable"))
        File(app.getExternalFilesDir(null), "kobo-default-download-evidence.json").writeText(result.toString(2))
        Unit
    }

}
