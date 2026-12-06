package app.mybooks.downloads.audible

import app.mybooks.downloads.TransferFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class NativeAudioFailureTest {
    @Test fun providerDiagnosticsAreSanitizedAndIdentifyTheFailedStep() {
        for (step in NativeAudioStep.entries) {
            val error = assertThrows(TransferFailure::class.java) { runBlocking {
                nativeAudioStep(step) { throw IOException("PRIVATE signed URL") }
            } }
            assertTrue(error.message.orEmpty().contains(step.description))
            assertFalse(error.toString().contains("PRIVATE"))
            assertTrue(error.retryable)
        }
    }

    @Test fun httpDenialsKeepStatusAndDoNotRecommendReauthentication() {
        for (step in listOf(NativeAudioStep.MANIFEST, NativeAudioStep.DOWNLOAD, NativeAudioStep.PROVISION)) {
            val error = assertThrows(TransferFailure::class.java) { runBlocking {
                nativeAudioStep(step) { throw TransferFailure("PRIVATE", httpStatus = 403) }
            } }
            assertEquals(403, error.httpStatus)
            assertFalse(error.retryable)
            assertTrue(error.message.orEmpty().contains(step.description))
            assertFalse(error.toString().contains("PRIVATE"))
            assertFalse(error.message.orEmpty().contains("Reconnect"))
        }
    }

    @Test fun timeoutIsAVisibleRetryableFailureButUserCancellationStaysCancellation() {
        val error = assertThrows(TransferFailure::class.java) { runBlocking {
            nativeAudioStep(NativeAudioStep.LICENSE) { withTimeout(1) { awaitCancellation() } }
        } }
        assertTrue(error.retryable)
        assertTrue(error.message.orEmpty().contains("timed out"))
        val canceled = CancellationException("pause")
        val actual = assertThrows(CancellationException::class.java) { runBlocking {
            nativeAudioStep(NativeAudioStep.LICENSE) { throw canceled }
        } }
        assertSame(canceled, actual)
    }

    @Test fun provisioningDenialKeepsItsStageInsideTheLicenseOperation() {
        val error = assertThrows(TransferFailure::class.java) { runBlocking {
            nativeAudioStep(NativeAudioStep.LICENSE) {
                nativeAudioStep(NativeAudioStep.PROVISION) { throw TransferFailure("PRIVATE", httpStatus = 403) }
            }
        } }
        assertEquals(403, error.httpStatus)
        assertTrue(error.message.orEmpty().contains(NativeAudioStep.PROVISION.description))
        assertFalse(error.message.orEmpty().contains("download link"))
    }

    @Test fun cancellationFromAnOuterTimeoutRemainsCancellation() {
        assertThrows(kotlinx.coroutines.TimeoutCancellationException::class.java) { runBlocking {
            withTimeout(1) { nativeAudioStep(NativeAudioStep.LICENSE) { awaitCancellation() } }
        } }
    }

    @Test fun onlyExplicitUnsupportedStillAuthorizesFallback() {
        val unsupported = NativeAudioUnsupported()
        val actual = assertThrows(NativeAudioUnsupported::class.java) { runBlocking {
            nativeAudioStep(NativeAudioStep.DECODE) { throw unsupported }
        } }
        assertSame(unsupported, actual)
    }
}
