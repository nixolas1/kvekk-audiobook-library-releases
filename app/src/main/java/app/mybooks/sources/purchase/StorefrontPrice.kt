package app.mybooks.sources.purchase

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import java.math.RoundingMode
import java.util.Currency

/** Read only the selected product's advertised cash offer, never a recommendation or price range. */
internal object StorefrontPrice {
    fun amount(raw: String?, currency: String?): String? {
        // Bound both scale and magnitude before constructing/formatting an external decimal.
        // In particular 1e2147483647 must never reach BigDecimal.toPlainString().
        val value = raw?.takeIf { it.matches(Regex("[0-9]{1,12}(?:\\.[0-9]{1,20})?")) }
            ?.toBigDecimalOrNull() ?: return null
        val reported = currency?.takeIf { it.matches(Regex("[A-Z]{3}")) }
            ?.let { runCatching { Currency.getInstance(it) }.getOrNull() }
            ?.takeIf { it.defaultFractionDigits in 0..3 }
        val code = reported?.currencyCode
        val number = value.setScale(reported?.defaultFractionDigits ?: 2, RoundingMode.HALF_UP).toPlainString()
        return if (code != null) "$code $number" else "$number (currency unreported)"
    }

    fun product(doc: Document, expectedUrl: String): String? {
        fun sameUrl(raw: String?) = raw?.substringBefore('?')?.substringBefore('#')?.trimEnd('/') == expectedUrl.trimEnd('/')
        val canonical = doc.selectFirst("link[rel=canonical]")?.absUrl("href")
        if (canonical != null && !sameUrl(canonical)) return null
        fun objects(value: Any?): List<JSONObject> = when (value) {
            is JSONObject -> listOf(value) + objects(value.opt("@graph"))
            is JSONArray -> (0 until value.length()).flatMap { objects(value.opt(it)) }
            else -> emptyList()
        }
        val products = doc.select("script[type=application/ld+json]").flatMap { script ->
            runCatching { objects(org.json.JSONTokener(script.data()).nextValue()) }.getOrDefault(emptyList())
        }.filter { row ->
            val type = row.opt("@type")
            (type == "Product" || type == "Audiobook" || (type is JSONArray && (0 until type.length()).any { type.optString(it) in setOf("Product", "Audiobook") })) &&
                (sameUrl(row.optString("url")) || sameUrl(row.optString("@id")))
        }
        val prices = products.flatMap { objects(it.opt("offers")) }.mapNotNull { offer ->
            if (offer.optString("@type") == "AggregateOffer" || offer.has("eligibleCustomerType")) return@mapNotNull null
            val availability = offer.optString("availability").substringAfterLast('/')
            if (availability in setOf("OutOfStock", "Discontinued", "SoldOut")) return@mapNotNull null
            // Structured storefront prices require their declared currency; bare '$' is ambiguous.
            val currency = offer.optString("priceCurrency").takeIf { it.matches(Regex("[A-Z]{3}")) } ?: return@mapNotNull null
            amount(offer.opt("price")?.toString(), currency)?.takeUnless { "currency unreported" in it }
        }.distinct()
        return prices.singleOrNull()
    }
}
