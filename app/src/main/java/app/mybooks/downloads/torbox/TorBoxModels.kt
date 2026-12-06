package app.mybooks.downloads.torbox

/** One file inside a TorBox torrent. [name] is the path TorBox reports (may contain folders). */
data class TorBoxFile(val id: Int, val name: String, val sizeBytes: Long)

/**
 * Snapshot of a TorBox torrent. [ready] means TorBox has finished and the files can be requested.
 * [detail] is a short, sanitized state label for display. Holds no URLs or credentials.
 */
data class TorBoxStatus(
    val id: Long,
    val name: String,
    val files: List<TorBoxFile>,
    val ready: Boolean,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val detail: String,
)
