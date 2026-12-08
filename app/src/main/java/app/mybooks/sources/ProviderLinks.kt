package app.mybooks.sources

import app.mybooks.sources.audible.AudibleMarkets

/** Provider labels never confer authority on record-supplied URLs. */
object ProviderLinks {
    val audibleHosts: Set<String> = AudibleMarkets.all.flatMap { listOf(it.storeHost, it.storeHost.removePrefix("www.")) }.toSet()
    fun cover(raw: String?): String? = raw?.let { runCatching { UrlPolicy.requireHttps(it, "cover").toString() }.getOrNull() }
    fun rating(raw: String?, provider: String): String? = UrlPolicy.allowedHttpsOrNull(raw, when (provider) {
        "Goodreads" -> setOf("goodreads.com", "www.goodreads.com")
        "Audible" -> audibleHosts
        else -> emptySet()
    })
}
