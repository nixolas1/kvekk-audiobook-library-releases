package app.mybooks.sources.downpour

import app.mybooks.sources.*
import app.mybooks.sources.librarything.canonicalIsbn
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.jsoup.Jsoup
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.net.URLEncoder

/** Public catalog only. Search prices, vendor names and unordered tags do not establish edition facts. */
class DownpourSource(private val fetcher: HttpFetcher = OkHttpFetcher()) : CatalogSource, CatalogDetailSource {
    override val info = SourceInfo(ID, "Downpour", "Buy audiobooks and download eligible purchases", true)
    override val permissions = SourcePermissions(listOf("downpour.com", "www.downpour.com", "cdn.shopify.com", "services.mybcapps.com"), listOf("catalog.search", "acquisition.resolve"), true)
    override suspend fun search(query: String): List<CatalogBook> {
        val q = normalizeQuery(query)
        val books = try {
            withTimeoutOrNull(4_000) {
                val response = fetcher.get(storefrontSearchUrl(q), setOf("services.mybcapps.com"))
                if (response.status != 200) throw SourceException.SourceChanged("Downpour catalog is unavailable. Try again later.")
                parseStorefrontSearch(response.body)
            } ?: throw SourceException.SourceChanged("Downpour catalog took too long to respond.")
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            val url = "https://downpour.com/search/suggest.json?q=${URLEncoder.encode(q, "UTF-8")}&resources%5Btype%5D=product&resources%5Blimit%5D=10"
            val response = withTimeoutOrNull(4_000) { fetcher.get(url, setOf("downpour.com", "www.downpour.com")) }
                ?: throw SourceException.SourceChanged("Downpour catalog took too long to respond.")
            if (response.status != 200) throw SourceException.SourceChanged("Downpour catalog is unavailable. Try again later.")
            parseSearch(response.body)
        }
        val enrichment = Semaphore(4)
        return coroutineScope {
            books.map { book -> async {
                if (book.author != "Unknown author") return@async book
                enrichment.withPermit { try {
                    var confirmedNonAudio = false
                    val enriched = withTimeoutOrNull(2_000) {
                        val page = fetcher.get(requireNotNull(book.sourceUrl), setOf("downpour.com", "www.downpour.com"))
                        if (page.status == 200) {
                            val doc = Jsoup.parse(page.body)
                            val variants = doc.select("[data-variant-options]").map { it.attr("data-variant-options").lowercase() }
                            if (doc.select(".tab-item-content__product-details").isNotEmpty() && variants.isNotEmpty() && variants.none { "audiobook" in it }) {
                                confirmedNonAudio = true
                                book
                            } else enrichProduct(book, page.body)
                        } else book
                    } ?: book
                    if (confirmedNonAudio) null else enriched
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { book } }
            } }.awaitAll().filterNotNull()
        }
    }
    override suspend fun detail(book: CatalogBook): CatalogBook {
        require(book.sourceId == ID)
        val response = fetcher.get(productUrl(book.id), setOf("downpour.com", "www.downpour.com"))
        return if (response.status == 200) enrichProduct(book, response.body) else book
    }
    companion object {
        const val ID = "downpour"
        private val handlePattern = Regex("[a-zA-Z0-9][a-zA-Z0-9-]{0,150}")
        fun productUrlOrNull(handle: String?): String? = handle?.takeIf(handlePattern::matches)?.let { "https://downpour.com/products/$it" }
        fun productUrl(handle: String): String = requireNotNull(productUrlOrNull(handle)) { "Invalid Downpour book identifier." }
        internal fun storefrontSearchUrl(query: String) = "https://services.mybcapps.com/bc-sf-filter/search?shop=572864-5.myshopify.com&q=${URLEncoder.encode(query, "UTF-8")}&limit=10&page=1&build_filter_tree=false"

        /** Public search backend declared by Downpour's storefront. Only named metafields supply contributors. */
        internal fun parseStorefrontSearch(body: String): List<CatalogBook> {
            val root = app.mybooks.sources.SourceJson.parse(body) as? JsonObject
                ?: throw SourceException.SourceChanged("Downpour returned an unsupported catalog response.")
            val products = root["products"] as? JsonArray
                ?: throw SourceException.SourceChanged("Downpour returned an unsupported catalog response.")
            return products.take(10).mapNotNull { value ->
                val item = value as? JsonObject ?: return@mapNotNull null
                fun text(key: String) = (item[key] as? JsonPrimitive)?.contentOrNull
                val handle = text("handle")?.takeIf(handlePattern::matches)?.takeIf { it.startsWith("book-") } ?: return@mapNotNull null
                val title = text("title")?.trim()?.takeIf { it.isNotBlank() && it.length <= 1000 } ?: return@mapNotNull null
                val type = text("product_type").orEmpty().lowercase()
                if (type.isNotBlank() && "audio" !in type) return@mapNotNull null
                val variants = (item["variants"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                val formats = variants.mapNotNull { (it["title"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() }
                if (formats.isNotEmpty() && formats.none { it == "audiobook" }) return@mapNotNull null
                val audiobookOnly = formats.isNotEmpty() && formats.all { it == "audiobook" }
                // Boost's default price is product-wide and can belong to a physical edition.
                // The explicitly named USD field belongs to this exact digital variant, but does
                // not include storefront promotions. Keep that limitation visible to listeners.
                val audioVariant = variants.singleOrNull { (it["title"] as? JsonPrimitive)?.contentOrNull?.trim()?.equals("Audiobook", true) == true }
                val listPrice = audioVariant?.takeUnless { (it["available"] as? JsonPrimitive)?.booleanOrNull == false }
                    ?.let { (it["price_usd"] as? JsonPrimitive)?.contentOrNull }
                    ?.let { app.mybooks.sources.purchase.StorefrontPrice.amount(it, "USD") }
                    ?.let { "$it (list price)" }
                fun names(namespace: String): String? {
                    val fields = (item["metafields"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.filter {
                        (it["namespace"] as? JsonPrimitive)?.contentOrNull == namespace && (it["key"] as? JsonPrimitive)?.contentOrNull == "name"
                    }
                    val names = fields.flatMap { field ->
                        val raw = (field["value"] as? JsonPrimitive)?.contentOrNull ?: return@flatMap emptyList()
                        val values = runCatching { app.mybooks.sources.SourceJson.parse(raw) as? JsonArray }.getOrNull() ?: return@flatMap emptyList()
                        values.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.takeIf { name -> name.isNotBlank() && name.length <= 500 } }
                    }.distinct()
                    return names.joinToString(", ").takeIf { it.isNotBlank() && it.length <= 1000 }
                }
                val image = (item["images_info"] as? JsonArray)?.firstOrNull()?.let { it as? JsonObject }?.get("src")?.let { it as? JsonPrimitive }?.contentOrNull
                    ?.let { UrlPolicy.allowedHttpsOrNull(it, setOf("cdn.shopify.com", "downpour.com", "www.downpour.com")) }
                CatalogBook(ID, handle, title, names("author") ?: "Unknown author", description = app.mybooks.sources.TextSanitizer.paragraphs(text("body_html")),
                    coverUrl = image, sourceUrl = productUrl(handle), narrator = if (audiobookOnly) names("narrator") else null,
                    priceLabel = listPrice, availabilityLabel = "Check edition and availability on Downpour")
            }.distinctBy { it.id }
        }

        fun parseSearch(body: String): List<CatalogBook> {
            val products = app.mybooks.sources.SourceJson.parse(body).jsonObject["resources"]?.jsonObject?.get("results")?.jsonObject?.get("products")?.jsonArray.orEmpty()
            return products.take(10).mapNotNull { value ->
                val item = value as? JsonObject ?: return@mapNotNull null
                fun text(key: String) = (item[key] as? JsonPrimitive)?.contentOrNull
                val handle = text("handle")?.takeIf(handlePattern::matches) ?: return@mapNotNull null
                if (!handle.startsWith("book-")) return@mapNotNull null
                val type = text("type").orEmpty().lowercase()
                if (type.isNotBlank() && !type.contains("audio")) return@mapNotNull null
                val title = text("title")?.trim()?.takeIf { it.isNotBlank() && it.length <= 1000 } ?: return@mapNotNull null
                val image = text("image")?.let { UrlPolicy.allowedHttpsOrNull(it, setOf("cdn.shopify.com", "downpour.com", "www.downpour.com")) }
                CatalogBook(ID, handle, title, "Unknown author", description = app.mybooks.sources.TextSanitizer.paragraphs(text("body")), coverUrl = image,
                    sourceUrl = productUrl(handle), availabilityLabel = "Check edition and availability on Downpour")
            }.distinctBy { it.id }
        }
        /** Mixed-format prices need an explicit offer-to-digital-variant link. */
        private fun audiobookOfferPrice(doc: org.jsoup.nodes.Document, handle: String): String? {
            fun objects(value: JsonElement?): List<JsonObject> = when (value) {
                is JsonObject -> listOf(value) + value.values.flatMap(::objects)
                is JsonArray -> value.flatMap(::objects)
                else -> emptyList()
            }
            fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
            fun sameProduct(raw: String?): Boolean {
                val url = raw?.toHttpUrlOrNull() ?: return false
                return url.isHttps && url.host in setOf("downpour.com", "www.downpour.com") && url.port == 443 &&
                    url.username.isEmpty() && url.password.isEmpty() && url.encodedPath.trimEnd('/') == "/products/$handle"
            }
            val json = doc.select("script[type=application/json], script[type=application/ld+json]")
                .flatMap { runCatching { objects(SourceJson.parse(it.data())) }.getOrDefault(emptyList()) }
            // Match a Shopify product object by its own handle; unrelated recommendations cannot
            // nominate a cheaper variant. Unknown or duplicate digital variants remain unpriced.
            val variants = json.filter { it.text("handle") == handle }
                .flatMap { (it["variants"] as? JsonArray).orEmpty() }.mapNotNull { it as? JsonObject }
                .filter { it.text("title")?.equals("Audiobook", true) == true }
                .distinctBy { it.text("id") to it.text("sku") }
            val variant = variants.singleOrNull() ?: return null
            if ((variant["available"] as? JsonPrimitive)?.booleanOrNull == false) return null
            val prices = json.filter { row ->
                val types = when (val type = row["@type"]) {
                    is JsonArray -> type.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    is JsonPrimitive -> listOf(type.content)
                    else -> emptyList()
                }
                types.any { it in setOf("Product", "Audiobook") } && (sameProduct(row.text("url")) || sameProduct(row.text("@id")))
            }.flatMap { objects(it["offers"]) }.mapNotNull { offer ->
                if (offer.text("@type") != "Offer" || offer.containsKey("eligibleCustomerType")) return@mapNotNull null
                if (offer.text("availability")?.substringAfterLast('/') in setOf("OutOfStock", "Discontinued", "SoldOut")) return@mapNotNull null
                val offerUrl = offer.text("url")?.toHttpUrlOrNull()
                val variantMatch = sameProduct(offer.text("url")) && variant.text("id")?.let { it == offerUrl?.queryParameter("variant") } == true
                val skuMatch = !variant.text("sku").isNullOrBlank() && variant.text("sku") == offer.text("sku")
                // Conflicting identifiers must not let the digital SKU relabel a CD offer.
                if (offer.text("sku") != null && variant.text("sku") != null && !skuMatch) return@mapNotNull null
                if (offerUrl?.queryParameter("variant") != null && !variantMatch) return@mapNotNull null
                if (!variantMatch && !skuMatch) return@mapNotNull null
                val currency = offer.text("priceCurrency")?.takeIf { it.matches(Regex("[A-Z]{3}")) } ?: return@mapNotNull null
                app.mybooks.sources.purchase.StorefrontPrice.amount(offer.text("price"), currency)?.takeUnless { "currency unreported" in it }
            }.distinct()
            return prices.singleOrNull()
        }

        /** Labels and audiobook variant markers are observed on the official recording page. */
        fun enrichProduct(book: CatalogBook, html: String): CatalogBook {
            val doc = Jsoup.parse(html, productUrl(book.id))
            val canonical = doc.selectFirst("link[rel=canonical]")?.absUrl("href")
            if (canonical != null) {
                val url = canonical.toHttpUrlOrNull() ?: return book
                if (!url.isHttps || url.host !in setOf("downpour.com", "www.downpour.com") || url.port != 443 ||
                    url.username.isNotEmpty() || url.password.isNotEmpty() || url.encodedPath.trimEnd('/') != "/products/${book.id}") return book
            }
            fun contributor(label: String) = doc.select("div.flex-container").firstOrNull { container ->
                val labelText = container.clone().also { it.select("a.product-meta__author-link").remove() }.text().trim().removeSuffix(":").trim()
                labelText.equals(label, true)
            }
                ?.select("a.product-meta__author-link")?.map { it.text().trim() }?.filter(String::isNotBlank)?.distinct()?.joinToString(", ")?.takeIf { it.length <= 500 }
            val fields = mutableMapOf<String, String>()
            doc.select(".tab-item-content__product-details").forEach { container ->
                val columns = container.children().filter { it.hasClass("product-details__col") }
                columns.chunked(2).filter { it.size == 2 }.forEach { pair ->
                    fun audiobookOnly(element: org.jsoup.nodes.Element): String? {
                        val marked = element.select("[data-variant-options]")
                        if (marked.isEmpty()) return element.text().trim()
                        return marked.firstOrNull { it.attr("data-variant-options").equals("audiobook", true) }?.text()?.trim()
                    }
                    val label = audiobookOnly(pair[0])?.removeSuffix(":")?.trim()
                    val value = audiobookOnly(pair[1])
                    if (!label.isNullOrBlank() && !value.isNullOrBlank()) fields[label.lowercase()] = value
                }
            }
            fun field(name: String) = fields[name.lowercase()]
            val runtime = field("Runtime")
            val hours = runtime?.let { Regex("(\\d+)\\s*h").find(it)?.groupValues?.get(1)?.toLongOrNull() } ?: 0
            val minutes = runtime?.let { Regex("(\\d+)\\s*m").find(it)?.groupValues?.get(1)?.toLongOrNull() } ?: 0
            val isbn = field("ISBN")?.let(::canonicalIsbn)
            return book.copy(author = contributor("By") ?: book.author, narrator = contributor("Read by") ?: book.narrator,
                durationMs = ((hours * 60 + minutes) * 60_000).takeIf { it > 0 && hours < 1000 } ?: book.durationMs,
                releaseDate = field("Release")?.takeIf { it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) } ?: book.releaseDate,
                language = field("Language") ?: book.language, isbn = isbn ?: book.isbn,
                priceLabel = audiobookOfferPrice(doc, book.id) ?: if (doc.select("[data-variant-options]").isEmpty() || doc.select("[data-variant-options]").any { !it.attr("data-variant-options").equals("audiobook", true) }) book.priceLabel
                    else app.mybooks.sources.purchase.StorefrontPrice.product(doc, productUrl(book.id)) ?: book.priceLabel)
        }
    }
}
