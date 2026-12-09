package app.mybooks.downloads

import app.mybooks.DistributionChannel
import app.mybooks.downloads.torbox.TorBoxClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Distribution policy applies to durable jobs as well as newly resolved source references. */
object TransferAvailability {
    private val excludedKinds = setOf(TransferKind.TORRENT, TransferKind.TORBOX, TransferKind.SOULSEEK, TransferKind.LIBBY)
    private val excludedSources = setOf("soulseek", "torbox", "audiobookbay", "libby", "no.deichman.libby")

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
            url?.host?.let { TorBoxClient.isTorBoxDownloadHost(it) } == true
        return if (excluded) "This download is not available in the Google Play version." else null
    }
}
