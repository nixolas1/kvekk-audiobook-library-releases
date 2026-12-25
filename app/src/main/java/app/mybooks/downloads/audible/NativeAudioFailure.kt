package app.mybooks.downloads.audible

import app.mybooks.downloads.TransferFailure
import app.mybooks.sources.SourceException
import app.mybooks.sources.audible.AudibleDownloadException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import java.io.IOException

internal enum class NativeAudioStep(val description: String) {
    MANIFEST("The enhanced audio manifest could not be loaded"),
    DOWNLOAD("The enhanced audio file could not be downloaded"),
    LICENSE("The enhanced audio offline license could not be prepared"),
    PROVISION("This device's protected audio setup could not be completed"),
    DECODE("This device could not verify playback of the enhanced audio"),
}

/** Stage context is safe to display; provider exception messages can contain signed URLs or grants. */
internal suspend fun <T> nativeAudioStep(step: NativeAudioStep, action: suspend () -> T): T = try {
    action()
} catch (_: TimeoutCancellationException) {
    currentCoroutineContext().ensureActive()
    throw TransferFailure("${step.description}: the request timed out. Retry; downloaded data is kept.", retryable = true)
} catch (error: CancellationException) {
    throw error
} catch (error: TransferFailure) {
    if (step in listOf(NativeAudioStep.MANIFEST, NativeAudioStep.DOWNLOAD, NativeAudioStep.PROVISION) &&
        error.httpStatus in listOf(401, 403)) {
        val advice = if (step == NativeAudioStep.PROVISION)
            "The device provisioning server denied the request."
        else "The audio server rejected the download link. Retry to request a fresh link."
        throw TransferFailure("${step.description} (HTTP ${error.httpStatus}). $advice", httpStatus = error.httpStatus)
    }
    throw error
} catch (error: NativeAudioUnsupported) {
    throw error
} catch (error: SourceException) {
    throw error
} catch (error: AudibleDownloadException) {
    throw error
} catch (error: IOException) {
    // The exception class is useful for diagnostics while its message may include a signed URL.
    throw TransferFailure("${step.description}: transfer failed (${error.javaClass.simpleName}). Retry; downloaded data is kept.", retryable = true)
} catch (_: android.media.DeniedByServerException) {
    throw TransferFailure("The audio provider denied this device's enhanced offline license. Reconnecting may not change this entitlement.")
} catch (_: Exception) {
    throw TransferFailure("${step.description}. Retry; downloaded data is kept.", retryable = true)
}
