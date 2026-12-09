package app.mybooks.sources.libby

import app.mybooks.downloads.libbyDownloadFailureMessage
import org.junit.Assert.*
import org.junit.Test

class LibbyAudioLengthTest {
    @Test fun completeAudioRepresentationOverridesAdvisoryMetadata() {
        for (type in listOf("audio/mpeg", "application/octet-stream")) {
            validateLibbyAudioLength(200, null, 120, type, 120, 164, false)
            validateLibbyAudioLength(206, "bytes 0-119/120", 120, type, 120, 164, false)
        }
    }

    @Test fun truncatedAndPartialRepresentationsAreRejected() {
        rejects { validateLibbyAudioLength(200, null, 120, "audio/mpeg", 119, 164, false) }
        rejects { validateLibbyAudioLength(206, "bytes 0-59/120", 60, "audio/mpeg", 60, 60, false) }
        rejects { validateLibbyAudioLength(206, "bytes 60-119/120", 60, "audio/mpeg", 60, 60, false) }
        rejects { validateLibbyAudioLength(206, "bytes 0-119/120", 119, "audio/mpeg", 120, 120, false) }
        rejects { validateLibbyAudioLength(206, null, 120, "audio/mpeg", 120, 120, false) }
        rejects { validateLibbyAudioLength(206, "bytes 0-119/*", 120, "audio/mpeg", 120, 120, false) }
        rejects { validateLibbyAudioLength(200, "bytes 0-119/120", 120, "audio/mpeg", 120, 120, false) }
    }

    @Test fun unknownLengthAndNonAudioKeepMetadataCheckAndBrowserIdentityStaysStrict() {
        rejects { validateLibbyAudioLength(200, null, -1, "audio/mpeg", 120, 164, false) }
        rejects { validateLibbyAudioLength(200, null, 120, "text/plain", 120, 164, false) }
        rejects { validateLibbyAudioLength(200, null, 120, "audio/mpeg", 120, 164, true) }
        rejects { validateLibbyAudioLength(200, null, 0, "audio/mpeg", 0, 0, false) }
        validateLibbyAudioLength(200, null, 120, "audio/mpeg", 120, 120, true)
    }

    @Test fun incompletePartMessageContainsOnlyBoundedOrdinal() {
        val failure = LibbyDownloadFailure("saving audio files", LibbyIncompleteAudioFailure(), 2, 3)
        assertEquals("Libby audio part 2 of 3 was incomplete. Tap resume to try again.", libbyDownloadFailureMessage(failure))
        val invalid = LibbyDownloadFailure("unknown", IllegalStateException("https://secret.invalid/?token=secret"), 4, 3)
        assertFalse(libbyDownloadFailureMessage(invalid).contains("secret"))
        assertFalse(libbyDownloadFailureMessage(invalid).contains("part 4"))
    }

    private fun rejects(block: () -> Unit) {
        try { block(); fail("Incomplete representation must fail") }
        catch (_: LibbyIncompleteAudioFailure) { }
    }
}
