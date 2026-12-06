package app.mybooks.downloads

import java.io.File

internal data class TorrentPeerHint(val address: String, val port: Int)

/** Per-job peer endpoints, never logged; removed with that job's staging files. */
internal object TorrentPeerHints {
    const val MAX_PEERS = 128
    private val literal = Regex("[0-9a-fA-F:.]{2,45}")
    private fun valid(h: TorrentPeerHint) = h.address.matches(literal) && h.port in 1..65535

    fun write(file: File, hash: String, peers: Collection<TorrentPeerHint>) {
        val body = peers.filter(::valid).distinct().take(MAX_PEERS).joinToString("\n") { "${it.address}\t${it.port}" }
        TorrentEngine.writeAtomically(file, "$hash\n$body".toByteArray())
    }

    fun read(file: File, hash: String): List<TorrentPeerHint> = runCatching {
        if (!file.isFile || file.length() > 16_384 || System.currentTimeMillis() - file.lastModified() > 86_400_000) return emptyList()
        val lines = file.readLines()
        if (lines.firstOrNull() != hash) return emptyList()
        lines.drop(1).take(MAX_PEERS).mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size != 2) null else parts[1].toIntOrNull()?.let { TorrentPeerHint(parts[0], it) }?.takeIf(::valid)
        }.distinct()
    }.getOrDefault(emptyList())
}
