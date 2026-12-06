package app.mybooks.sources.kobo

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class KoboMetadataFailureTest {
    @Test fun metadataServiceFailureDoesNotFailAudioCompletion() = runBlocking {
        bestEffortKoboMetadata { throw IOException("Metadata service unavailable") }
    }

    @Test fun explicitCancellationStillPropagates() = runBlocking {
        val cancellation = CancellationException("Cancelled metadata work")
        try { bestEffortKoboMetadata { throw cancellation }; fail("Cancellation was swallowed") }
        catch (actual: CancellationException) { assertSame(cancellation, actual) }
    }
}
