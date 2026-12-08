package app.mybooks.sources.soulseek

internal object SoulseekLimits {
    const val MAX_PATH = 1024
    const val MAX_SEGMENT = 255
    const val MAX_FILES = 1000
    const val MAX_RESPONSES = 64
    const val MAX_SEARCH_FILES = 4000
    const val MAX_PATH_BYTES = 2 * 1024 * 1024
    const val MAX_CONNECTIONS = 8
    const val MAX_OFFERS = 200
    const val MAX_STORE_BYTES = 4 * 1024 * 1024

    fun validPath(path: String): Boolean = path.length in 1..MAX_PATH &&
        path.none { it.isISOControl() } && path.split('/', '\\').all { it.length <= MAX_SEGMENT }

    fun validOffer(offer: SoulseekOffer): Boolean = offer.id.length in 1..128 &&
        offer.id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "._-" } &&
        SoulseekProtocol.validateUsername(offer.username) == null &&
        listOf(offer.folderPath, offer.folderLabel, offer.inferredTitle, offer.inferredAuthor, offer.format).all { it.length <= MAX_PATH } &&
        offer.files.size in 1..MAX_FILES && offer.files.all { validPath(it.remotePath) && it.fileName.length in 1..MAX_SEGMENT } &&
        offer.files.sumOf { it.remotePath.length.toLong() * 2 + it.fileName.length * 2 } <= 64 * 1024
}

/** Admission is atomic across all peer readers sharing an active search token. */
internal class SoulseekSearchBudget {
    private val kept = ArrayList<SoulseekSearchResponse>()
    private val perPeer = HashMap<String, Int>()
    private var files = 0
    private var pathBytes = 0L
    @Synchronized fun add(peer: String, response: SoulseekSearchResponse): Boolean {
        if (kept.size >= SoulseekLimits.MAX_RESPONSES || (perPeer[peer] ?: 0) >= 2 ||
            SoulseekProtocol.validateUsername(response.username) != null) return false
        val validFiles = response.files.asSequence().take(SoulseekLimits.MAX_FILES)
            .filter { SoulseekLimits.validPath(it.remotePath) }.toList()
        val bytes = validFiles.sumOf { it.remotePath.length.toLong() * 2 }
        if (files + validFiles.size > SoulseekLimits.MAX_SEARCH_FILES || pathBytes + bytes > SoulseekLimits.MAX_PATH_BYTES) return false
        kept += response.copy(files = validFiles)
        perPeer[peer] = (perPeer[peer] ?: 0) + 1
        files += validFiles.size; pathBytes += bytes
        return true
    }
    @Synchronized fun snapshot(): List<SoulseekSearchResponse> = kept.toList()
    @Synchronized fun size(): Int = kept.size
}

/** Small admission tables avoid queuing coroutines or sockets behind a remote request flood. */
internal class SoulseekPeerAdmission(private val now: () -> Long = System::nanoTime) {
    private var started = now()
    private var requests = 0
    @Synchronized fun admit(active: Boolean): Boolean {
        if (!active) return false
        val time = now()
        if (time - started >= 60_000_000_000L) { started = time; requests = 0 }
        if (requests >= 64) return false
        requests++
        return true
    }
}

internal class SoulseekConnectionBudget<T> {
    private data class Entry(val address: String, var download: Boolean)
    private val entries = LinkedHashMap<T, Entry>()
    private val maxSearch = SoulseekLimits.MAX_CONNECTIONS - 2
    @Synchronized fun acquire(key: T, address: String, download: Boolean = false): Boolean {
        if (entries.size >= SoulseekLimits.MAX_CONNECTIONS || entries.values.count { it.address == address } >= 2 ||
            !download && entries.values.count { !it.download } >= maxSearch) return false
        entries[key] = Entry(address, download)
        return true
    }
    @Synchronized fun priority(key: T, download: Boolean): Boolean {
        val entry = entries[key] ?: return false
        if (!download && entry.download && entries.values.count { !it.download } >= maxSearch) return false
        entry.download = download
        return true
    }
    @Synchronized fun searchVictim(address: String): T? {
        val addressFull = entries.values.count { it.address == address } >= 2
        return entries.entries.firstOrNull { !it.value.download && (!addressFull || it.value.address == address) }?.key
    }
    @Synchronized fun release(key: T) { entries.remove(key) }
    @Synchronized fun clear() { entries.clear() }
}
