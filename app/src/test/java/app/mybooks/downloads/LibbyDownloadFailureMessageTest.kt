package app.mybooks.downloads

import app.mybooks.sources.libby.LibbyDownloadFailure
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class LibbyDownloadFailureMessageTest {
    @Test fun sourceStageSurvivesRunnerButTransportSecretsDoNot() {
        val raw = IOException("https://example.test/audio?signature=secret-value")
        val failure = LibbyDownloadFailure("reading chapter metadata", raw)
        val message = libbyDownloadFailureMessage(failure)
        assertTrue(message.contains("reading chapter metadata"))
        assertFalse(message.contains("secret-value"))
        assertFalse(libbyDownloadFailureMessage(raw).contains("example.test"))
    }
    @Test fun unexpectedStageCannotWriteArbitraryProviderTextToDurableQueue() {
        val message = libbyDownloadFailureMessage(LibbyDownloadFailure("signature=secret-value", IOException()))
        assertFalse(message.contains("secret-value"))
        assertTrue(message.contains("Check the connection"))
        assertTrue(libbyDownloadFailureMessage(LibbyDownloadFailure("refreshing the loan", IOException())).contains("refreshing the loan"))
    }
}
