package app.mybooks.downloads

import org.junit.Assert.*
import org.junit.Test

class UploadCompletionNoticeTest {
    @Test fun acceptedIsSentUntilServerItemIsConfirmed() {
        val sent = uploadCompletionNotice(TransferStates.READY, "accepted", false, null)
        assertEquals("Sent to Audiobookshelf", sent.title)
        assertTrue(sent.confirmed)
        assertEquals("Sent to Audiobookshelf", uploadCompletionNotice(TransferStates.CANCELLED, "accepted", false, null).title)
        assertEquals("On Audiobookshelf", uploadCompletionNotice(TransferStates.READY, "accepted", true, null).title)
    }
    @Test fun terminalTransferStateCannotInventServerSuccess() {
        assertFalse(uploadCompletionNotice(TransferStates.READY, null, false, null).confirmed)
        assertEquals("Upload unconfirmed", uploadCompletionNotice(TransferStates.CANCELLED, "uncertain", false, null).title)
        assertEquals("Upload blocked", uploadCompletionNotice(TransferStates.FAILED, "blocked-duplicate", false, null).title)
        assertEquals("Upload cancelled", uploadCompletionNotice(TransferStates.CANCELLED, null, false, null).title)
        assertEquals("Connection lost", uploadCompletionNotice(TransferStates.FAILED, null, false, "Connection lost").message)
    }
}
