package app.mybooks.sources

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Turns a source's audio *reference* into a transport plan for the core engines.
 * Pure: validates and describes; never opens a connection or touches storage.
 */
object AcquisitionPlanner {
    private val hex40 = Regex("^[0-9a-fA-F]{40}$")
    private val base32 = Regex("^[A-Za-z2-7]{32}$")

    /** Picks a kind from the reference when a source says "auto". */
    fun inferKind(ref: String): String {
        val lower = ref.lowercase()
        val path = lower.substringBefore('?').substringBefore('#')
        return when {
            lower.startsWith("magnet:") || path.endsWith(".torrent") -> AudioKinds.TORRENT
            path.endsWith(".m3u8") -> AudioKinds.HLS
            path.endsWith(".mpd") -> AudioKinds.DASH
            else -> AudioKinds.HTTP
        }
    }

    /**
     * Validates an audio reference from untrusted source data. Returns (normalizedRef, kind) or
     * null when it is unsafe or malformed. https references must be on [allowedHosts]; magnets are
     * host-less and only accepted for torrent.
     */
    fun validateReference(ref: String?, kindHint: String?, allowedHosts: Set<String>): Pair<String, String>? {
        val raw = ref?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val kind = if (kindHint == null || kindHint == "auto") inferKind(raw) else kindHint
        if (kind !in AudioKinds.all) return null
        if (raw.startsWith("magnet:", ignoreCase = true)) {
            if (kind != AudioKinds.TORRENT) return null
            return app.mybooks.downloads.TorrentNetworkPolicy.sanitizedMagnet(raw)?.let { it to kind }
        }
        val url = UrlPolicy.allowedHttpsOrNull(raw, allowedHosts) ?: return null
        return url to kind
    }

    /** Extracts and validates the btih from a magnet URI; null if absent or malformed. */
    fun magnetInfoHash(magnet: String): String? {
        if (!magnet.startsWith("magnet:?", ignoreCase = true) || magnet.length > 4096) return null
        val url = ("http://m/?" + magnet.substring(8)).toHttpUrlOrNull() ?: return null
        val xt = url.queryParameterValues("xt").firstOrNull { it?.startsWith("urn:btih:", ignoreCase = true) == true }
            ?: return null
        val hash = xt.substring(9)
        return when {
            hex40.matches(hash) -> hash.lowercase()
            base32.matches(hash) -> hash.uppercase()
            else -> null
        }
    }

    fun transferItem(book: CatalogBook, allowedHosts: Set<String>): TransferItem? {
        val (ref, kind) = validateReference(book.audioUrl, book.audioKind, allowedHosts) ?: return null
        return when (kind) {
            AudioKinds.HTTP -> TransferItem.HttpFile(book.sourceId, ref, displayName = book.title)
            AudioKinds.HLS -> TransferItem.Stream(book.sourceId, ref, StreamFormat.HLS)
            AudioKinds.DASH -> TransferItem.Stream(book.sourceId, ref, StreamFormat.DASH)
            else -> if (ref.startsWith("magnet:", ignoreCase = true)) {
                TransferItem.Torrent(book.sourceId, magnetInfoHash(ref)!!, magnetUri = ref)
            } else {
                // A .torrent file reference has no known hash until the core fetches it.
                TransferItem.Torrent(book.sourceId, infoHash = "", torrentUrl = ref)
            }
        }
    }

    /** Plan for [book]; the locator holds only source and book ids, never URLs or tokens. */
    fun planFor(book: CatalogBook, allowedHosts: Set<String>): AcquisitionPlan {
        val item = transferItem(book, allowedHosts)
            ?: return AcquisitionPlan.Unavailable(
                if (book.audioUrl.isNullOrBlank()) "This source does not offer audio for this book" else "The source's audio reference was rejected as unsafe",
                retryable = false,
            )
        return AcquisitionPlan.Ready(listOf(item), locator = "${book.sourceId}:${book.id}")
    }
}
