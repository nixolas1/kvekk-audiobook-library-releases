package app.mybooks

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.downloads.LibbyReference
import app.mybooks.downloads.TransferKind
import app.mybooks.downloads.TransferStates
import app.mybooks.sources.libby.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Assisted live capture adoption only; this does not claim a normal-tap browser end-to-end pass. */
class LibbyCapturedPartsAdoptionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun adoptActualAuthorizedPartsThroughExistingJobConverterAndSaf() = runBlocking {
        val app = compose.activity.application as AudiobookApp
        check(app.packageName == "app.mybooks.reviewqa") { "Only the isolated live-proof installation may adopt fixture files." }
        val directory = File(app.cacheDir, "libby-actual-audio-proof")
        val metadata = JSONObject(File(directory, "metadata.json").readText())
        val title = metadata.getJSONObject("title").getString("main")
        val reserve = requireNotNull(normalizeLibbyReserveId(metadata.optString("-odread-crid")))
        val job = app.transfers.jobs.value.single { it.kind == TransferKind.LIBBY && it.title == title && it.state in setOf(TransferStates.FAILED, TransferStates.PAUSED) }
        val reference = requireNotNull(LibbyReference.decode(job.source))
        val loan = app.libby.loans().single { it.cardId == reference.first && it.id == reference.second }
        assertEquals(title, loan.title)
        assertEquals(reserve, normalizeLibbyReserveId(loan.reserveId))
        // The base is a parsing fixture only: paths become chapter offsets; no URL is requested or persisted.
        val plan = LibbyProtocol.audio(metadata, "https://fixture.listen.libbyapp.com/".toHttpUrl())
        val files = plan.parts.indices.map { index -> File(directory, "part-$index.mp3") }
        assertEquals(plan.parts.size, files.size)
        assertTrue(files.all { it.isFile && it.length() > 0 })
        assertTrue(plan.chapters.isNotEmpty())
        LibbyBrowserTransfer.stageVerifiedParts(app, loan, job.id, LibbyAudio(files, plan.chapters), plan.parts.map { it.durationMs })
        compose.runOnIdle { app.transfers.resume(job.id) }
        withTimeout(30 * 60_000L) {
            while (app.transfers.jobs.value.first { it.id == job.id }.state !in TransferStates.terminal) delay(250)
        }
        assertEquals(TransferStates.READY, app.transfers.jobs.value.first { it.id == job.id }.state)
        val book = app.library.dao.allBooks().single { it.acquisitionId == job.id }
        assertTrue(book.tracks.isNotEmpty())
        assertTrue(book.tracks.all { it.sizeBytes > 0 })
        assertTrue(book.durationMs > 0)
    }
}
