package app.mybooks.ui

import app.mybooks.sources.purchase.CommercePolicy
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri

private const val LIBBY_SOURCE_ID = "no.deichman.libby"
private const val LIBBY_PACKAGE = "com.overdrive.mobile.android.libby"
private val libbyShareTitle = Regex("https://share\\.libbyapp\\.com/title/([0-9]+)")

private val libbyTitleRoute = Regex("https://libbyapp\\.com/library/[a-zA-Z0-9][a-zA-Z0-9_-]{0,99}/everything/page-1/[0-9]+")

/** Preserve each result's library; legacy unscoped share links belong to Deichman. */
internal fun libbyLibraryUrl(sourceId: String, url: String): String? {
    if (sourceId != LIBBY_SOURCE_ID) return null
    if (libbyTitleRoute.matches(url)) return url
    val titleId = libbyShareTitle.matchEntire(url)?.groupValues?.get(1) ?: return null
    return "https://libbyapp.com/library/deichman/everything/page-1/$titleId"
}

internal fun openExternalAction(sourceId: String, url: String, startActivity: (Intent) -> Unit) {
    if (!CommercePolicy.allowsExternalAcquisition(sourceId, url)) return
    val libbyUrl = libbyLibraryUrl(sourceId, url)
    if (libbyUrl != null) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(libbyUrl)).setPackage(LIBBY_PACKAGE))
            return
        } catch (_: ActivityNotFoundException) {
            // Libby is absent or cannot handle this route; let Android open its HTTPS fallback.
        }
    }
    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(libbyUrl ?: url)))
}

/** App-first handoff preserves the title scope. Play uses an external browser fallback. */
internal fun openLibbyApp(url: String, startActivity: (Intent) -> Unit, openWeb: (String) -> Unit) {
    require(isOfficialLibbyDestination(url)) { "Invalid Libby destination." }
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(LIBBY_PACKAGE))
    } catch (_: ActivityNotFoundException) {
        if (app.mybooks.DistributionChannel.isPlayDistribution) startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        else openWeb(url)
    }
}

internal fun isOfficialLibbyDestination(url: String): Boolean = libbyTitleRoute.matches(url) ||
    Regex("https://libbyapp\\.com/library/[a-zA-Z0-9][a-zA-Z0-9_-]{0,99}").matches(url)
