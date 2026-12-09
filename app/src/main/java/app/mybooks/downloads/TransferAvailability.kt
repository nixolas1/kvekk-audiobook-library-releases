package app.mybooks.downloads

import app.mybooks.DistributionChannel
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Distribution policy applies to durable jobs as well as newly resolved source references. */
object TransferAvailability {
    private val excludedKinds = setOf(TransferKind.TORRENT, TransferKind.TORBOX, TransferKind.SOULSEEK)
    private val excludedSources = setOf("soulseek", "torbox", "audiobookbay")
    private val torBoxHosts = setOf(
        "torbox.app", "tb-cdn.cx", "tb-cdn.io", "tb-cdn.pw", "tb-cdn.sh",
        "tb-cdn.st", "tb-cdn.to", "tb-cdn.earth",
    )

    fun allows(kind: TransferKind, source: String = "", originSourceId: String? = null): Boolean =
        problem(source, kind, originSourceId) == null

    internal fun problem(
        source: String,
        kind: TransferKind,
        originSourceId: String? = null,
        isPlayDistribution: Boolean = DistributionChannel.isPlayDistribution,
    ): String? {
        if (!isPlayDistribution) return null
        val reference = source.trim()
        val scheme = reference.substringBefore(':').lowercase()
        val url = reference.toHttpUrlOrNull()
        val excluded = kind in excludedKinds || originSourceId?.lowercase() in excludedSources ||
            scheme in excludedSources || scheme == "magnet" ||
            url?.pathSegments?.lastOrNull()?.endsWith(".torrent", ignoreCase = true) == true ||
            url?.host?.let { host -> torBoxHosts.any { host == it || host.endsWith(".$it") } } == true
        return if (excluded) "This download is not available in the Google Play version." else null
    }
}
