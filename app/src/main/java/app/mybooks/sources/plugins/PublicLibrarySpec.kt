package app.mybooks.sources.plugins

import app.mybooks.sources.CatalogBook
import app.mybooks.sources.PublicShelfBook
import app.mybooks.sources.SourceException
import app.mybooks.sources.TextSanitizer
import app.mybooks.sources.UrlPolicy
import app.mybooks.sources.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.w3c.dom.Element
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/** Declarative RSS item mapping; tag names select direct children only, never XPath or executable XML. */
internal class PublicLibrarySpec private constructor(
    val url: UrlTemplate,
    val shelves: List<String>,
    private val fields: Map<String, String>,
    private val goodreadsUrlTemplate: UrlTemplate?,
) {
    fun books(xml: String, sourceId: String, requestedShelf: String, hosts: Set<String>): List<PublicShelfBook> {
        if (xml.length > MAX_XML_CHARS) throw SourceException.SourceChanged("public shelf response is too large")
        if (DTD.containsMatchIn(xml)) throw SourceException.SourceChanged("public shelf XML declares a DTD or entity")
        val doc = try {
            // SAX checks depth without creating a recursively traversed DOM first.
            val sax = javax.xml.parsers.SAXParserFactory.newInstance()
            runCatching { sax.setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { sax.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            sax.newSAXParser().parse(InputSource(StringReader(xml)), object : org.xml.sax.helpers.DefaultHandler() {
                private var depth = 0
                override fun startElement(uri: String?, localName: String?, qName: String?, attributes: org.xml.sax.Attributes?) {
                    if (++depth > 64) throw SAXException("RSS is nested too deeply")
                }
                override fun endElement(uri: String?, localName: String?, qName: String?) { depth-- }
            })
            val factory = DocumentBuilderFactory.newInstance()
            // Android's parser does not support every JAXP feature. The declaration check above
            // rejects entity-bearing XML even if one of these defense-in-depth flags is absent.
            runCatching { factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            runCatching { factory.isXIncludeAware = false }
            runCatching { factory.isExpandEntityReferences = false }
            factory.isValidating = false
            factory.newDocumentBuilder().apply {
                setEntityResolver { _, _ -> throw SAXException("External XML entities are not allowed") }
            }.parse(InputSource(StringReader(xml)))
        } catch (e: Exception) {
            throw SourceException.SourceChanged("public shelf response is not safe RSS XML", e)
        }
        val root = doc.documentElement ?: throw SourceException.SourceChanged("public shelf response has no RSS root")
        if (root.tagName != "rss") throw SourceException.SourceChanged("public shelf response is not RSS")
        val channel = root.child("channel") ?: throw SourceException.SourceChanged("public shelf RSS has no channel")
        val items = channel.children("item")
        if (items.size > MAX_PAGE_BOOKS) throw SourceException.SourceChanged("public shelf page has more than $MAX_PAGE_BOOKS books")
        val books = items.mapNotNull { item ->
            fun field(name: String): String? = fields[name]?.let(item::childText)
            val id = TextSanitizer.line(field("id"), 200).takeIf(String::isNotEmpty) ?: return@mapNotNull null
            val title = TextSanitizer.line(field("title"), TextSanitizer.MAX_TITLE).takeIf(String::isNotEmpty) ?: return@mapNotNull null
            val author = TextSanitizer.line(field("author"), TextSanitizer.MAX_AUTHOR)
            val cover = UrlPolicy.allowedHttpsOrNull(field("cover"), hosts)
            val description = TextSanitizer.description(field("description"))
            val rating = field("avgRating")?.toDoubleOrNull()?.takeIf { it in 0.0..5.0 }
            val userRating = field("userRating")?.toIntOrNull()?.takeIf { it in 1..5 }
            val listed = field("shelves")?.split(',')?.map { TextSanitizer.line(it, 64) }?.filter(String::isNotEmpty).orEmpty().toSet()
            val book = CatalogBook(sourceId, id, title, author, description = description, coverUrl = cover,
                goodreadsRating = rating, goodreadsUrl = goodreadsUrlTemplate?.expand(hosts) { if (it == "id") id else null })
            PublicShelfBook(book, listed + requestedShelf, userRating)
        }
        if (books.size != items.size) throw SourceException.SourceChanged("public shelf page contains unmappable books")
        return books
    }

    companion object {
        const val MAX_PAGE_BOOKS = 100
        const val MAX_PAGES = 50
        private const val MAX_XML_CHARS = 2 * 1024 * 1024
        private val SHELF = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$")
        private val TAG = Regex("^[A-Za-z_][A-Za-z0-9_.-]{0,63}$")
        private val DTD = Regex("<!\\s*(?:DOCTYPE|ENTITY)\\b", RegexOption.IGNORE_CASE)
        private val KEYS = setOf("format", "url", "shelves", "fields", "goodreadsUrlTemplate")
        private val FIELD_KEYS = setOf("id", "title", "author", "cover", "description", "shelves", "userRating", "avgRating")

        fun parse(block: JsonObject, hosts: Set<String>, baseHost: String): PublicLibrarySpec {
            block.keys.firstOrNull { it !in KEYS }?.let { bad("publicLibrary.$it is not a known key") }
            if (block.str("format") != "rss") bad("publicLibrary.format must be rss")
            val rawUrl = block.str("url") ?: bad("publicLibrary.url is required")
            val url = UrlTemplate.parse(rawUrl, hosts, setOf("profileId", "shelf", "page"), "publicLibrary.url")
            if (url.host != baseHost) bad("publicLibrary.url must use the baseUrl host")
            if (url.placeholders != setOf("profileId", "shelf", "page")) bad("publicLibrary.url must use {profileId}, {shelf} and {page}")
            val rawShelves = block["shelves"] as? JsonArray ?: bad("publicLibrary.shelves must be an array")
            val shelves = rawShelves.map { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content ?: bad("publicLibrary.shelves entries must be strings") }
            if (shelves.isEmpty() || shelves.size > 20 || shelves.toSet().size != shelves.size || shelves.any { !SHELF.matches(it) })
                bad("publicLibrary.shelves must list 1..20 unique shelf names")
            val fieldBlock = block["fields"] as? JsonObject ?: bad("publicLibrary.fields must be an object")
            fieldBlock.keys.firstOrNull { it !in FIELD_KEYS }?.let { bad("publicLibrary.fields.$it is not supported") }
            val fields = fieldBlock.mapValues { (key, value) ->
                val tag = (value as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content
                    ?: bad("publicLibrary.fields.$key must be an XML tag name")
                if (!TAG.matches(tag)) bad("publicLibrary.fields.$key must be a direct XML tag name")
                tag
            }
            if (listOf("id", "title", "author").any { it !in fields }) bad("publicLibrary.fields needs id, title and author")
            val bookUrl = block.str("goodreadsUrlTemplate")?.let {
                UrlTemplate.parse(it, hosts, setOf("id"), "publicLibrary.goodreadsUrlTemplate")
            }
            if (block["goodreadsUrlTemplate"] != null && bookUrl == null) bad("publicLibrary.goodreadsUrlTemplate must be a URL")
            if (bookUrl != null && bookUrl.placeholders != setOf("id")) bad("publicLibrary.goodreadsUrlTemplate must use {id}")
            return PublicLibrarySpec(url, shelves, fields, bookUrl)
        }

        private fun bad(reason: String): Nothing = throw SourceException.InvalidPackage(reason)
    }
}

private fun Element.children(tag: String): List<Element> {
    val out = ArrayList<Element>()
    val nodes = childNodes
    for (i in 0 until nodes.length) (nodes.item(i) as? Element)?.takeIf { it.tagName == tag }?.let(out::add)
    return out
}

private fun Element.child(tag: String): Element? = children(tag).firstOrNull()
private fun Element.childText(tag: String): String? = child(tag)?.textContent?.trim()
