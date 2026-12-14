package app.mybooks.ui

import app.mybooks.sources.CatalogBook
import java.net.URI
import java.net.URISyntaxException
import java.time.LocalDate

internal fun detailReleaseIsFuture(releaseDate: String?, today: LocalDate = LocalDate.now()): Boolean =
    releaseIsFuture(releaseDate, today)

internal fun mainAudibleActionsCover(offer: CatalogBook, primaryAudibleAsin: String?): Boolean =
    primaryAudibleAsin != null && offer.sourceId in setOf("audible", "audible.owned") && offer.id == primaryAudibleAsin

private fun CatalogBook.isAudibleOffer() = sourceId in setOf("audible", "audible.owned")

/** Suppress only facts already visible above; differing recording facts remain on their offer. */
internal fun detailOfferFacts(offer: CatalogBook, displayed: CatalogBook): List<String> = listOfNotNull(
    formatLength(offer.durationMs).takeUnless { offer.isAudibleOffer() && formatLength(offer.durationMs) == formatLength(displayed.durationMs) },
    formatBytes(offer.sizeBytes).takeUnless { offer.isAudibleOffer() }, reportedQuality(offer).takeUnless { offer.isAudibleOffer() },
    offer.priceLabel?.takeIf(String::isNotBlank), offer.availabilityLabel?.takeIf { it.isNotBlank() && !it.trim().startsWith("Check ", ignoreCase = true) },
    if (offer.sourceId == "audiobookbay") formatReleaseDate(offer.uploadDate)?.let { "Uploaded $it" } else null,
    if (offer.sourceId == "audiobookbay") offer.seeders?.takeIf { it >= 0 }?.let { "$it seeders" } else null,
)

internal fun detailOfferLanguage(offer: CatalogBook): String? = offer.language?.trim()?.takeIf(String::isNotBlank)?.let {
    when (it.lowercase(java.util.Locale.ROOT)) {
        "en", "eng", "english" -> "English"
        "de", "deu", "ger", "german" -> "Deutsch"
        "no", "nor", "nb", "nob" -> "Norsk"
        else -> it
    }
}

internal enum class AudibleLibraryStatus { Owned, Absent, SignedOut, Unavailable, Unknown }
internal fun audibleLibraryStatus(owned: Boolean, signedIn: Boolean, absenceConfirmed: Boolean, unavailable: Boolean) = when {
    owned -> AudibleLibraryStatus.Owned
    !signedIn -> AudibleLibraryStatus.SignedOut
    absenceConfirmed -> AudibleLibraryStatus.Absent
    unavailable -> AudibleLibraryStatus.Unavailable
    else -> AudibleLibraryStatus.Unknown
}

internal fun detailOfferRelease(offer: CatalogBook, displayed: CatalogBook): String? =
    formatReleaseDate(offer.releaseDate).takeUnless {
        offer.isAudibleOffer() && formatReleaseDate(offer.releaseDate) == formatReleaseDate(displayed.releaseDate)
    }

internal fun detailOfferNarrator(offer: CatalogBook, displayed: CatalogBook): String? =
    offer.narrator?.takeIf(String::isNotBlank)?.takeUnless {
        offer.isAudibleOffer() && it.trim().equals(displayed.narrator?.trim(), ignoreCase = true)
    }

/** Source landing pages are separate from acquisition locators, including legacy ABB URL IDs. */
internal fun detailSourceLandingPage(offer: CatalogBook, audibleStoreHost: String, allowedHosts: Set<String> = emptySet()): String? {
    val hosts = if (offer.isAudibleOffer()) app.mybooks.sources.ProviderLinks.audibleHosts else allowedHosts
    fun landing(raw: String?): String? = app.mybooks.sources.UrlPolicy.allowedHttpsOrNull(raw, hosts)?.takeUnless {
        val path = try { URI(it).path } catch (_: URISyntaxException) { return@takeUnless true }
        Regex("\\.(torrent|mp3|m4b|m4a|aac|ogg|opus|flac|wav|zip)$", RegexOption.IGNORE_CASE).containsMatchIn(path.orEmpty())
    }
    return landing(offer.sourceUrl)
        ?: if (offer.isAudibleOffer()) landing(offer.audibleUrl)
            ?: offer.id.takeIf { it.matches(Regex("[A-Za-z0-9]{10}")) }?.let { landing("https://$audibleStoreHost/pd/$it") }
        else if (offer.sourceId == "audiobookbay") landing(offer.id) else null
}

/** Select exact owned editions first without combining recording-specific facts. */
internal fun detailSourceEditions(offers: List<CatalogBook>, ownedLibroIds: Set<String>): List<List<CatalogBook>> {
    val groups = LinkedHashMap<List<Any>, MutableList<CatalogBook>>()
    offers.forEach { offer -> groups.getOrPut(detailEditionGroupKey(offer)) { mutableListOf() }.add(offer) }
    return groups.values.map { editions ->
        editions.sortedByDescending { it.sourceId == "librofm" && it.id in ownedLibroIds }
    }
}

/** The same recording offered twice (for example at two libraries) is one edition; any unknown fact keeps offers apart. */
internal fun detailEditionGroupKey(offer: CatalogBook): List<Any> {
    if (offer.sourceId in setOf("librofm", "soulseek")) return listOf(offer.sourceId)
    val title = offer.title.trim()
    val author = offer.author.trim()
    val known = title.isNotBlank() && author.isNotBlank() && offer.durationMs > 0 && offer.sizeBytes > 0
    return if (known) listOf(offer.sourceId, "recording", title.lowercase(java.util.Locale.ROOT), author.lowercase(java.util.Locale.ROOT), offer.durationMs, offer.sizeBytes)
    else listOf(offer.sourceId, offer.id)
}

/** Only facts shared by every library row belong above the rows. */
internal fun libbySharedNarrator(offers: List<CatalogBook>): String? =
    offers.map { it.narrator?.takeIf(String::isNotBlank) }.distinct().singleOrNull()

internal fun libbyVaryingRowFacts(offer: CatalogBook, offers: List<CatalogBook>): List<String> = buildList {
    if (offers.map { it.narrator }.distinct().size > 1) offer.narrator?.takeIf(String::isNotBlank)?.let(::add)
    if (offers.map { it.language }.distinct().size > 1) detailOfferLanguage(offer)?.let(::add)
    if (offers.map { it.releaseDate }.distinct().size > 1) formatReleaseDate(offer.releaseDate)?.let(::add)
    if (offers.map(::reportedQuality).distinct().size > 1) reportedQuality(offer)?.let(::add)
    if (offers.map { it.priceLabel }.distinct().size > 1) offer.priceLabel?.takeIf(String::isNotBlank)?.let(::add)
}
