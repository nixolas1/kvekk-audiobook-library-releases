package app.mybooks.sources.kobo

import org.junit.Assert.*
import org.junit.Test

class KoboLibraryParserTest {
    private val owned = """{"NewEntitlement":{"AudiobookEntitlement":{"Accessibility":"Full","CrossRevisionId":"work"},"AudiobookMetadata":{"RevisionId":"edition","Title":"Test book","DownloadUrls":[{"DrmType":"None","Url":"https://storedownloads.kobo.com/download?downloadToken=fixture"}]}}}"""
    private fun read(vararg rows: String) = KoboLibraryParser.read(rows.joinToString(",", "[", "]").byteInputStream())
    @Test fun readsOrdinaryAudioFromBothProviderUrlFields() {
        assertEquals("Test book", read(owned).single().title)
        assertEquals("edition", read(owned.replace("DownloadUrls","ContentUrls").replace("\"Url\":","\"DownloadUrl\":")).single().id)
    }
    @Test fun excludesPreviewsLockedRemovedBorrowedAndProtected() {
        for (flag in listOf("IsLocked","IsRemoved","IsBorrowed","IsSubscription"))
            assertTrue(read(owned.replace("\"Accessibility\"", "\"$flag\":true,\"Accessibility\"")).isEmpty())
        for (variant in listOf(owned.replace("Full","Preview"), owned.replace("None","KDRM"), owned.replace("AudiobookMetadata","BookMetadata")))
            assertTrue(read(variant).isEmpty())
    }
    @Test fun laterRemovalInvalidatesEarlierDownloadLink() {
        assertTrue(read(owned, """{"DeletedEntitlement":{"Id":"work"}}""").isEmpty())
        assertTrue(read(owned, owned.replace("NewEntitlement","ChangedEntitlement").replace("Full","Preview")).isEmpty())
    }
    @Test fun coverComesFromDeclaredSafeProviderImageId() {
        val book = read(owned.replace("\"Title\":", "\"CoverImageId\":\"fixture-image-id\",\"Title\":")).single()
        assertEquals("https://cdn.kobo.com/book-images/fixture-image-id/600/600/False/image.jpg", book.coverUrl)
        assertNull(KoboLibraryParser.coverUrl(org.json.JSONObject().put("ImageId", "../another-host")))
    }

}
