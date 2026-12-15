package app.mybooks.assistant

import java.io.Closeable

/** No-op Gemini Nano engine for the FLOSS F-Droid distribution without Google's AICore. */
class NanoEngine : Closeable {
    suspend fun status(): NanoStatus = NanoStatus.UNAVAILABLE

    suspend fun download(): NanoStatus = NanoStatus.UNAVAILABLE

    suspend fun generate(@Suppress("UNUSED_PARAMETER") prompt: String): String? = null

    override fun close() = Unit
}
