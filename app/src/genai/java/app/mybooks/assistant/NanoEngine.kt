package app.mybooks.assistant

import android.util.Log
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Gemini Nano engine backed by ML Kit's GenAI Prompt API (AICore).
 *
 * The model is only downloaded by an explicit [download]; [status] and [generate] never start one.
 * Inference must run while the app is in the foreground.
 */
class NanoEngine internal constructor(
    private val backend: NanoBackend,
    private val statusTimeoutMs: Long = STATUS_TIMEOUT_MS,
    private val downloadTimeoutMs: Long = DOWNLOAD_TIMEOUT_MS,
    private val generateTimeoutMs: Long = GENERATE_TIMEOUT_MS,
) : Closeable {
    constructor() : this(MlKitNanoBackend())

    private val busy = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    suspend fun status(): NanoStatus {
        if (closed.get()) return NanoStatus.UNAVAILABLE
        if (busy.get()) return NanoStatus.BUSY
        return queryStatus()
    }

    suspend fun download(): NanoStatus {
        if (closed.get()) return NanoStatus.UNAVAILABLE
        if (!busy.compareAndSet(false, true)) return NanoStatus.BUSY
        return try {
            try {
                withTimeoutOrNull(downloadTimeoutMs) { backend.download() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logFailure("download", e)
            }
            queryStatus()
        } finally {
            busy.set(false)
        }
    }

    suspend fun generate(prompt: String): String? {
        if (closed.get()) return null
        if (!busy.compareAndSet(false, true)) return null
        return try {
            if (queryStatus() != NanoStatus.READY) return null
            withTimeoutOrNull(generateTimeoutMs) { backend.generate(prompt) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logFailure("generate", e)
            null
        } finally {
            busy.set(false)
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) backend.close()
    }

    private suspend fun queryStatus(): NanoStatus = try {
        when (withTimeoutOrNull(statusTimeoutMs) { backend.checkStatus() }) {
            FeatureStatus.AVAILABLE -> NanoStatus.READY
            FeatureStatus.DOWNLOADABLE -> NanoStatus.DOWNLOADABLE
            FeatureStatus.DOWNLOADING -> NanoStatus.DOWNLOADING
            else -> NanoStatus.UNAVAILABLE
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logFailure("status", e)
        NanoStatus.UNAVAILABLE
    }

    private companion object {
        const val STATUS_TIMEOUT_MS = 10_000L
        const val DOWNLOAD_TIMEOUT_MS = 10 * 60_000L
        const val GENERATE_TIMEOUT_MS = 120_000L
    }
}

private const val TAG = "NanoEngine"

private fun logFailure(operation: String, error: Exception) {
    val detail = (error as? GenAiException)?.let { "code=${it.errorCode}" } ?: error::class.java.simpleName
    Log.w(TAG, "$operation failed: $detail")
}

internal interface NanoBackend : Closeable {
    suspend fun checkStatus(): Int

    /** Returns when the model download completes; throws when AICore reports a failure. */
    suspend fun download()

    suspend fun generate(prompt: String): String?
}

/**
 * The ML Kit client is created on first use, not at construction: on a device without AICore that call
 * can throw, and the sheet constructs this engine while composing and closes it while dismissing.
 */
internal class MlKitNanoBackend(
    private val createModel: () -> GenerativeModel = Generation::getClient,
) : NanoBackend {
    @Volatile private var model: GenerativeModel? = null

    /** Null when the client cannot be created; the feature is then unavailable rather than a crash. */
    private fun client(): GenerativeModel? = model ?: try {
        createModel().also { model = it }
    } catch (e: Exception) {
        logFailure("client", e)
        null
    }

    override suspend fun checkStatus(): Int = client()?.checkStatus() ?: FeatureStatus.UNAVAILABLE

    override suspend fun download() {
        val client = client() ?: throw GenAiException(IllegalStateException("No GenAI client"), GenAiException.ErrorCode.NOT_AVAILABLE)
        client.download().first { status ->
            if (status is DownloadStatus.DownloadFailed) throw status.e
            status is DownloadStatus.DownloadCompleted
        }
    }

    override suspend fun generate(prompt: String): String? =
        client()?.generateContent(prompt)?.candidates?.firstOrNull()?.text?.takeIf { it.isNotBlank() }

    /** Closing never creates a client and never throws. */
    override fun close() {
        val current = model ?: return
        model = null
        try {
            current.close()
        } catch (e: Exception) {
            logFailure("close", e)
        }
    }
}
