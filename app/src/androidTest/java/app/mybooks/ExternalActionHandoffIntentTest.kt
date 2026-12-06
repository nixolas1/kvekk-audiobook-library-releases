package app.mybooks

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.mybooks.ui.openExternalAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** Captures intents without launching an app or modifying device data. */
@RunWith(AndroidJUnit4::class)
class ExternalActionHandoffIntentTest {
    private val shareUrl = "https://share.libbyapp.com/title/5821063"
    private val libraryUrl = "https://libbyapp.com/library/deichman/everything/page-1/5821063"

    @Test fun libbyIsTriedDirectlyBeforeAnyBrowser() {
        val intents = mutableListOf<Intent>()
        openExternalAction("no.deichman.libby", shareUrl) { intents += it }
        assertEquals(1, intents.size)
        assertEquals(Intent.ACTION_VIEW, intents.single().action)
        assertEquals("com.overdrive.mobile.android.libby", intents.single().`package`)
        assertEquals(libraryUrl, intents.single().dataString)
    }

    @Test fun unavailableLibbyFallsBackToSameHttpsLibraryRoute() {
        val intents = mutableListOf<Intent>()
        openExternalAction("no.deichman.libby", shareUrl) {
            intents += it
            if (it.`package` != null) throw ActivityNotFoundException()
        }
        assertEquals(2, intents.size)
        assertEquals(libraryUrl, intents.last().dataString)
        assertEquals(Intent.ACTION_VIEW, intents.last().action)
        assertNull(intents.last().`package`)
    }

    @Test fun otherSourcesAndUnexpectedLibbyUrlsUseOriginalIntent() {
        listOf("other" to shareUrl, "no.deichman.libby" to "https://example.org/book").forEach { (source, url) ->
            val intents = mutableListOf<Intent>()
            openExternalAction(source, url) { intents += it }
            assertEquals(1, intents.size)
            assertEquals(url, intents.single().dataString)
            assertNull(intents.single().`package`)
        }
    }

    @Test(expected = SecurityException::class)
    fun otherLaunchFailuresAreNotMistakenForMissingLibby() {
        openExternalAction("no.deichman.libby", shareUrl) { throw SecurityException("blocked") }
    }
}
