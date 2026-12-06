package app.mybooks.sources.soulseek

import java.io.IOException

data class SoulseekServerConfig(
    val host: String = DEFAULT_HOST,
    val port: Int = DEFAULT_PORT,
) {
    companion object {
        const val DEFAULT_HOST = "server.slsknet.org"
        const val DEFAULT_PORT = 2242
    }
}

data class SoulseekCredentials(
    val username: String,
    val password: String,
    val serverHost: String = SoulseekServerConfig.DEFAULT_HOST,
    val serverPort: Int = SoulseekServerConfig.DEFAULT_PORT,
) {
    override fun toString(): String =
        "SoulseekCredentials(username=$username, serverHost=$serverHost, serverPort=$serverPort, password=[REDACTED])"
}

data class SoulseekSearchFile(
    val remotePath: String,
    val sizeBytes: Long,
    val bitrateKbps: Int? = null,
    val durationSeconds: Int? = null,
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val vbr: Boolean? = null,
)

data class SoulseekSearchResponse(
    val username: String,
    val token: Int,
    val files: List<SoulseekSearchFile>,
    val slotAvailable: Boolean,
    val uploadSpeedBytesPerSec: Long,
    val queueLength: Int,
)

data class SoulseekRemoteFile(
    val remotePath: String,
    val fileName: String,
    val sizeBytes: Long,
    val bitrateKbps: Int? = null,
    val durationSeconds: Int? = null,
)

data class SoulseekOffer(
    val id: String,
    val username: String,
    val folderPath: String,
    val folderLabel: String,
    val inferredTitle: String,
    val inferredAuthor: String,
    val format: String,
    val bitrateKbps: Int?,
    val totalBytes: Long,
    val totalDurationMs: Long,
    val slotAvailable: Boolean,
    val uploadSpeedBytesPerSec: Long,
    val queueLength: Int,
    val files: List<SoulseekRemoteFile>,
    val abridged: Boolean = false,
)

sealed interface SoulseekConnectionState {
    data object Disconnected : SoulseekConnectionState
    data object Connecting : SoulseekConnectionState
    data class Connected(val username: String, val serverHost: String) : SoulseekConnectionState
    data class Error(val message: String) : SoulseekConnectionState
}

open class SoulseekException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

class SoulseekAuthException(
    message: String,
    val reasonCode: String? = null,
    cause: Throwable? = null,
) : SoulseekException(message, cause)

class SoulseekTransferDeniedException(
    val reason: String,
) : SoulseekException(
    if (reason.isBlank()) "Peer denied file transfer." else "Peer denied file transfer: $reason",
)
