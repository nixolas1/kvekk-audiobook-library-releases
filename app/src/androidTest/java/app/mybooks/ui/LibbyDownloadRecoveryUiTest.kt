package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.design.DesignComponent
import app.mybooks.design.DesignCapture
import app.mybooks.data.Book
import app.mybooks.data.ThemeMode
import app.mybooks.downloads.LibbyReference
import app.mybooks.downloads.TransferErrorCode
import app.mybooks.downloads.TransferJob
import app.mybooks.downloads.TransferKind
import app.mybooks.downloads.TransferStates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Synthetic denied-loan row; verifies the real Downloads action and retry without a live account. */
class LibbyDownloadRecoveryUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun interruptedPreparationCanContinueWithoutFailedDownload() {
        check(compose.activity.packageName == "app.mybooks.libbydesignqa")
        val job = TransferJob("waiting-fixture", "Borrowed title fixture", LibbyReference.encode("sample-card", "42"),
            TransferKind.LIBBY, TransferStates.WAITING_LIBBY)
        val prepared = AtomicReference<String>()
        val resumed = AtomicReference<String>()
        compose.setContent { LibbyContextFixture(ThemeMode.LIGHT, "Library") {
            DownloadsScreen(listOf(job), emptyList(), {}, {}, {}, { resumed.set(it) }, {}, { _, _ -> },
                libbyRecoveryUrl = { "https://libbyapp.com/library/bergen/everything/page-1/42" },
                onLibbyWebDownload = { prepared.set(it.id) })
        } }
        compose.onNodeWithText("Download failed").assertDoesNotExist()
        compose.onNodeWithText("Continue download").performClick()
        assertEquals(job.id, prepared.get())
        compose.onNodeWithContentDescription("Resume ${job.title}").performClick()
        assertEquals(job.id, resumed.get())
    }
    @Test fun missingLibraryOffersRefreshInsteadOfUnavailableContinue() {
        check(compose.activity.packageName == "app.mybooks.libbydesignqa")
        val job = TransferJob("missing-library", "Borrowed title fixture", LibbyReference.encode("sample-card", "42"),
            TransferKind.LIBBY, TransferStates.FAILED, error = "Libby needs help authorizing this download.",
            errorCode = TransferErrorCode.LIBBY_AUTHORIZATION_DENIED)
        compose.setContent { LibbyContextFixture(ThemeMode.LIGHT, "Library") {
            DownloadsScreen(listOf(job), emptyList(), {}, {}, {}, {}, {}, { _, _ -> },
                libbyRecoveryUrl = { null }, onLibbyWebDownload = { error("Unavailable recovery must not run") })
        } }
        compose.onNodeWithText("Continue download").assertDoesNotExist()
        compose.onNodeWithText("Refresh your loans in Profile → Sources → Libby, then return here.").assertIsDisplayed()
        DesignCapture.capture(compose, "libby-download-missing-library-light",
            hasText("Refresh your loans in Profile → Sources → Libby, then return here."),
            "Synthetic failed download without verified library page", ThemeMode.LIGHT, "libby-download-recovery", "full-screen")
    }
    @Test fun refusedLoanKeepsRetryAndOpensVerifiedBorrowedTitle() {
        check(compose.activity.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.libbydesignqa"))
        val reference = LibbyReference.encode("private-card-fixture", "42")
        val book = Book(title = "Borrowed title fixture", sourceId = "no.deichman.libby",
            sourceBookId = "bergen:42", acquisitionUri = reference, acquisitionKind = "LIBBY")
        val job = TransferJob("refused-fixture", book.title, reference, TransferKind.LIBBY, TransferStates.FAILED,
            error = "Libby needs help authorizing this download.",
            errorCode = TransferErrorCode.LIBBY_AUTHORIZATION_DENIED)
        val row = mutableStateOf(job)
        val opened = AtomicReference<String>()
        val retried = AtomicBoolean(false)
        val browserJob = AtomicReference<String>()
        compose.setContent { LibbyContextFixture(ThemeMode.BLACK, "Library") {
            DownloadsScreen(listOf(row.value), listOf(book), {}, {}, {}, { retried.set(it == job.id) }, {}, { _, _ -> },
                libbyRecoveryUrl = { libbyDownloadRecoveryUrl(it.source, listOf(book)) }, onOpenLibby = { opened.set(it) },
                onLibbyWebDownload = { browserJob.set(it.id) })
        } }
        DesignCapture.capture(compose, "libby-download-recovery-oled", hasText("Continue download"),
            "Synthetic failed Libby loan download, recovery visible", ThemeMode.BLACK, "libby-download-recovery", "full-screen")
        compose.onNodeWithText("Continue download").assertIsDisplayed().performClick()
        assertEquals(job.id, browserJob.get())
        // A browser-prepared media failure replaces the original authorization code.
        compose.runOnIdle { row.value = job.copy(error = "Libby could not complete saving audio files.", errorCode = null) }
        compose.onNodeWithText("Continue download").assertIsDisplayed().performClick()
        assertEquals(job.id, browserJob.get())
        compose.onNodeWithText("Open in Libby").assertIsDisplayed().performClick()
        assertEquals("https://libbyapp.com/library/bergen/everything/page-1/42", opened.get())
        assertFalse(opened.get().contains("private-card-fixture"))
        compose.onNodeWithContentDescription("Retry ${book.title}").assertIsDisplayed().performClick()
        assertTrue(retried.get())
    }
}
