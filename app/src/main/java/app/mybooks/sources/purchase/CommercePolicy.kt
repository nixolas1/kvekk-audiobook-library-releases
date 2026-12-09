package app.mybooks.sources.purchase

import app.mybooks.DistributionChannel
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Play is consumption-only; account access and free/library listening remain available. */
internal object CommercePolicy {
    val allowsPurchases: Boolean get() = !DistributionChannel.isPlayDistribution
    private val retailers = setOf("audible", "audible.owned", "kobo", "downpour", "librofm")

    fun allowsEditionLink(sourceId: String, isPlay: Boolean = DistributionChannel.isPlayDistribution): Boolean =
        !isPlay || sourceId !in retailers

    fun allowsExternalAcquisition(sourceId: String, url: String, isPlay: Boolean = DistributionChannel.isPlayDistribution): Boolean =
        allowsEditionLink(sourceId, isPlay) && allowsNavigation(url, isPlay)

    fun allowsNavigation(url: String, isPlay: Boolean = DistributionChannel.isPlayDistribution): Boolean {
        if (!isPlay) return true
        val parsed = url.toHttpUrlOrNull() ?: return false
        val checkoutNames = setOf("cart", "checkout", "checkouts", "basket")
        return parsed.host.substringBefore('.').lowercase() !in checkoutNames &&
            parsed.pathSegments.none { it.lowercase() in checkoutNames } &&
            parsed.queryParameterNames.none { it.lowercase() in setOf("add-to-cart", "checkout", "checkout_url") }
    }
}
