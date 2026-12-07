package app.mybooks.companion

import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.File
import java.util.zip.ZipFile

object EpubAnalyzer {
    private data class Item(val id: String, val href: String, val type: String, val properties: Set<String>)

    fun analyze(file: File): EpubBook = try {
        ZipFile(file).use { zip -> analyzeZip(zip) }
    } catch (e: Exception) {
        throw IllegalArgumentException("Not a readable EPUB: ${e.message ?: "invalid archive"}", e)
    }

    private fun analyzeZip(zip: ZipFile): EpubBook {
        val entries = zip.entries().asSequence().filterNot { it.isDirectory }.associateBy { it.name }
        fun read(name: String, limit: Int = 5 * 1024 * 1024): String? {
            val entry = entries[name] ?: entries.entries.firstOrNull { it.key.equals(name, true) }?.value ?: return null
            if (entry.size > limit) return null
            return zip.getInputStream(entry).use { input ->
                val bytes = input.readCompanionBytes(limit + 1)
                if (bytes.size > limit) null else bytes.toString(Charsets.UTF_8)
            }
        }
        val container = read("META-INF/container.xml") ?: error("missing container")
        val opfPath = Jsoup.parse(container, "", Parser.xmlParser()).getElementsByTag("rootfile").firstOrNull()
            ?.attr("full-path")?.takeIf { it.isNotBlank() } ?: error("missing rootfile")
        val opfText = read(opfPath) ?: error("missing package document")
        val opf = Jsoup.parse(opfText, "", Parser.xmlParser())
        require(opf.getElementsByTag("package").isNotEmpty()) { "missing package" }
        fun canonical(href: String): String = entries.keys.firstOrNull { it == href }
            ?: entries.keys.firstOrNull { it.equals(href, true) } ?: href
        val items = opf.getElementsByTag("manifest").flatMap { it.getElementsByTag("item") }.mapNotNull {
            val href = epubPath(opfPath, it.attr("href")) ?: return@mapNotNull null
            Item(it.attr("id"), canonical(href), it.attr("media-type"), it.attr("properties").split(Regex("\\s+")).toSet())
        }
        require(items.isNotEmpty()) { "missing manifest" }
        val byId = items.associateBy { it.id }
        val coverId = opf.getElementsByTag("meta").firstOrNull { it.attr("name") == "cover" }?.attr("content")
        val cover = items.firstOrNull { "cover-image" in it.properties }?.href ?: byId[coverId]?.href
        val spine = opf.getElementsByTag("spine").flatMap { it.getElementsByTag("itemref") }
            .filterNot { it.attr("linear").equals("no", true) }.mapNotNull { byId[it.attr("idref")] }
            .filter { it.type in setOf("application/xhtml+xml", "text/html") }
        require(spine.isNotEmpty()) { "missing supported spine documents" }
        val media = items.associate { it.href to it.type }
        val navItem = items.firstOrNull { "nav" in it.properties }
        val toc = mutableListOf<TocEntry>()
        if (navItem != null) {
            val html = read(navItem.href).orEmpty()
            val nav = Jsoup.parse(html).getElementsByTag("nav").firstOrNull {
                "toc" in it.attr("epub:type").split(' ') || it.attr("role") == "doc-toc"
            }
            nav?.select("li > a[href]")?.forEach { a ->
                val href = epubPath(navItem.href, a.attr("href")) ?: return@forEach
                val level = a.parents().count { it.tagName() == "ol" }.coerceAtLeast(1) - 1
                toc += TocEntry(a.text().trim(), canonical(href), level, epubFragment(a.attr("href")))
            }
        }
        if (toc.isEmpty()) items.firstOrNull { it.type == "application/x-dtbncx+xml" }?.let { ncx ->
            val xml = Jsoup.parse(read(ncx.href).orEmpty(), "", Parser.xmlParser())
            xml.getElementsByTag("navPoint").forEach { point ->
                val content = point.children().firstOrNull { it.tagName() == "content" } ?: return@forEach
                val label = point.children().firstOrNull { it.tagName() == "navLabel" }?.text().orEmpty()
                val href = epubPath(ncx.href, content.attr("src")) ?: return@forEach
                toc += TocEntry(label, canonical(href), point.parents().count { it.tagName() == "navPoint" }, epubFragment(content.attr("src")))
            }
        }
        val illustrations = mutableListOf<EpubIllustration>()
        val documents = spine.mapIndexed { index, item ->
            val html = Jsoup.parse(requireNotNull(read(item.href)) { "unreadable spine document: ${item.href}" })
            require(html.body().text().isNotBlank() || html.select("img, image").isNotEmpty()) { "empty spine document: ${item.href}" }
            val docImages = mutableListOf<String>()
            html.getAllElements().filter { (it.tagName() == "img" && it.hasAttr("src")) || it.tagName() == "image" }.forEach { img ->
                val src = if (img.tagName() == "img") img.attr("src") else img.attr("xlink:href").ifEmpty { img.attr("href") }
                val href = epubPath(item.href, src)?.let(::canonical) ?: return@forEach
                val entry = entries[href] ?: return@forEach
                val figure = img.parents().firstOrNull { it.tagName() == "figure" }
                val caption = figure?.getElementsByTag("figcaption")?.firstOrNull()?.text().orEmpty()
                val alt = img.attr("alt").ifBlank { img.attr("title") }.ifBlank { caption }
                val svg = media[href] == "image/svg+xml" || href.endsWith(".svg", true)
                val dimensions = if (entry.size > 40L * 1024 * 1024 || svg) 0 to 0 else
                    zip.getInputStream(entry).use { ImageDimensions.read(it.readCompanionBytes(64 * 1024)) }
                val forced = listOfNotNull(img, figure).any { "illustration" in it.attr("epub:type").lowercase() }
                val kind = when {
                    href == cover -> IllustrationKind.COVER
                    forced || svg || maxOf(dimensions.first, dimensions.second) >= 300 -> IllustrationKind.ILLUSTRATION
                    else -> IllustrationKind.DECORATION
                }
                illustrations += EpubIllustration(href, alt, index, docImages.size, dimensions.first, dimensions.second, kind, caption)
                docImages += href
            }
            val title = html.title().ifBlank { html.selectFirst("h1, h2")?.text().orEmpty() }.ifBlank { null }
            EpubDocument(item.href, title, html.body().text().length / 6, false, false, docImages)
        }
        val chapterDocs = toc.filter { chapterLike(it.label) }.mapNotNull { entry -> documents.indexOfFirst { it.href == entry.href }.takeIf { it >= 0 } }
        val first = chapterDocs.minOrNull() ?: 0
        val last = chapterDocs.maxOrNull() ?: documents.lastIndex
        fun metadata(tag: String): String? = opf.getAllElements().firstOrNull { it.tagName().substringAfter(':') == tag }?.text()?.ifBlank { null }
        return EpubBook(metadata("title"), metadata("creator"), cover,
            documents.mapIndexed { i, doc -> doc.copy(frontMatter = i < first, backMatter = i > last) },
            illustrations, toc, illustrations.count { it.kind == IllustrationKind.ILLUSTRATION } >= 2, media, "")
    }
}

internal fun chapterLike(label: String): Boolean = Regex(
    "chapter|prologue|epilogue|interlude|\\bpart\\b|book (one|two|three|four|five|six|seven|eight|nine|ten|\\d)|^\\d+(?:[.: ]|$)|^[IVXL]+(?:[.: ]|$)",
    RegexOption.IGNORE_CASE,
).containsMatchIn(label.trim())

internal object ImageDimensions {
    fun read(bytes: ByteArray): Pair<Int, Int> {
        fun u(i: Int) = bytes[i].toInt() and 255
        fun be16(i: Int) = (u(i) shl 8) or u(i + 1)
        fun be32(i: Int) = (u(i) shl 24) or (u(i + 1) shl 16) or (u(i + 2) shl 8) or u(i + 3)
        if (bytes.size >= 24 && bytes.copyOfRange(0, 8).contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)))
            return be32(16).coerceAtLeast(0) to be32(20).coerceAtLeast(0)
        if (bytes.size >= 10 && bytes.copyOfRange(0, 3).toString(Charsets.US_ASCII) == "GIF")
            return (u(6) or (u(7) shl 8)) to (u(8) or (u(9) shl 8))
        if (bytes.size >= 4 && u(0) == 255 && u(1) == 216) {
            var i = 2
            while (i + 3 < bytes.size) {
                if (u(i) != 255) { i++; continue }
                while (i < bytes.size && u(i) == 255) i++
                if (i >= bytes.size) break
                val marker = u(i++)
                if (marker == 217 || marker == 218) break
                if (marker in 208..216 || marker == 1) continue
                if (i + 1 >= bytes.size) break
                val length = be16(i)
                if (length < 2 || i + length > bytes.size) break
                if (marker in setOf(192, 193, 194, 201, 202) && length >= 7) return be16(i + 5) to be16(i + 3)
                i += length
            }
        }
        return 0 to 0
    }
}

internal fun java.io.InputStream.readCompanionBytes(limit: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream(minOf(limit, 8192))
    val buffer = ByteArray(minOf(limit, 8192))
    while (output.size() < limit) {
        val count = read(buffer, 0, minOf(buffer.size, limit - output.size()))
        if (count < 0) break
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

internal fun epubFragment(href: String): String? = href.substringAfter('#', "").takeIf { it.isNotEmpty() }?.let {
    try { java.net.URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") } catch (_: IllegalArgumentException) { null }
}
