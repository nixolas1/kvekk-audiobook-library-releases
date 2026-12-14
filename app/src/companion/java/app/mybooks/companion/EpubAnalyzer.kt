package app.mybooks.companion

import kotlinx.coroutines.CancellationException
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

object EpubAnalyzer {
    private data class Item(val id: String, val href: String, val type: String, val properties: Set<String>)

    private const val MAX_ENTRIES = 8192
    private const val MAX_ITEMS = 4096
    private const val MAX_SPINE = 1024
    private const val MAX_TOC = 2048
    private const val MAX_IMAGES = 4096
    private const val MAX_INFLATED = 48 * 1024 * 1024
    private const val MAX_PATH = 1024

    fun analyze(file: File, checkActive: () -> Unit = {}): EpubBook = try {
        checkActive()
        ZipFile(file).use { zip -> analyzeZip(zip, checkActive) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: OutOfMemoryError) {
        throw IllegalArgumentException("Not a readable EPUB: memory limit exceeded", e)
    } catch (e: StackOverflowError) {
        throw IllegalArgumentException("Not a readable EPUB: excessive nesting", e)
    } catch (e: Exception) {
        throw IllegalArgumentException("Not a readable EPUB: ${e.message ?: "invalid archive"}", e)
    }

    private fun analyzeZip(zip: ZipFile, checkActive: () -> Unit): EpubBook {
        require(zip.size() <= MAX_ENTRIES) { "too many archive entries" }
        val entries = mutableMapOf<String, ZipEntry>()
        val names = sortedMapOf<String, String>(String.CASE_INSENSITIVE_ORDER)
        for (entry in zip.entries()) {
            checkActive()
            require(entry.name.length <= MAX_PATH) { "archive path too long" }
            if (entry.isDirectory) continue
            entries[entry.name] = entry
            names.putIfAbsent(entry.name, entry.name)
        }
        fun canonical(href: String): String {
            require(href.length <= MAX_PATH) { "resource path too long" }
            return entries[href]?.name ?: names[href] ?: href
        }
        var remaining = MAX_INFLATED
        fun inflate(entry: ZipEntry, limit: Int): ByteArray {
            checkActive()
            val bytes = zip.getInputStream(entry).use { it.readCompanionBytes(minOf(limit, remaining + 1), checkActive) }
            remaining -= bytes.size
            require(remaining >= 0) { "too much decompressed content" }
            return bytes
        }
        val parsedDocuments = mutableSetOf<String>()
        fun read(name: String): String {
            val entry = requireNotNull(entries[canonical(name)]) { "missing document" }
            require(parsedDocuments.add(entry.name)) { "repeated document" }
            val limit = minOf(5 * 1024 * 1024, remaining)
            require(entry.size <= limit) { "document too large" }
            val bytes = inflate(entry, limit + 1)
            require(bytes.size <= limit) { "document too large" }
            // Bound DOM allocation before parsing even if a small file contains only tiny tags.
            require(bytes.count { it == '<'.code.toByte() } <= 60_000) { "document too complex" }
            return bytes.toString(Charsets.UTF_8)
        }
        var remainingMetadata = 1024 * 1024
        fun String.metadata(): String {
            remainingMetadata -= length
            require(remainingMetadata >= 0) { "too much metadata" }
            require(length <= 2048) { "metadata too long" }
            return this
        }
        val container = read("META-INF/container.xml")
        val opfPath = Jsoup.parse(container, "", Parser.xmlParser()).getElementsByTag("rootfile").firstOrNull()
            ?.attr("full-path")?.takeIf { it.isNotBlank() } ?: error("missing rootfile")
        val opfText = read(opfPath)
        val opf = Jsoup.parse(opfText, "", Parser.xmlParser())
        require(opf.getElementsByTag("package").isNotEmpty()) { "missing package" }
        val manifest = opf.getElementsByTag("manifest").singleOrNull() ?: error("invalid manifest")
        val rawItems = manifest.getElementsByTag("item")
        require(rawItems.size <= MAX_ITEMS) { "too many manifest items" }
        val items = rawItems.mapNotNull {
            checkActive()
            val href = epubPath(opfPath, it.attr("href")) ?: return@mapNotNull null
            Item(it.attr("id"), canonical(href), it.attr("media-type").metadata(), it.attr("properties").metadata().split(Regex("\\s+")).toSet())
        }
        require(items.isNotEmpty()) { "missing manifest" }
        val byId = items.associateBy { it.id }
        val coverId = opf.getElementsByTag("meta").firstOrNull { it.attr("name") == "cover" }?.attr("content")
        val cover = items.firstOrNull { "cover-image" in it.properties }?.href ?: byId[coverId]?.href
        val spineElement = opf.getElementsByTag("spine").singleOrNull() ?: error("invalid spine")
        val references = spineElement.getElementsByTag("itemref")
        require(references.size <= MAX_SPINE) { "too many spine references" }
        val spine = references
            .filterNot { it.attr("linear").equals("no", true) }.mapNotNull { byId[it.attr("idref")] }
            .filter { it.type in setOf("application/xhtml+xml", "text/html") }
        require(spine.isNotEmpty()) { "missing supported spine documents" }
        require(spine.distinctBy { it.href }.size == spine.size) { "repeated spine document" }
        val media = items.associate { it.href to it.type }
        val navItem = items.firstOrNull { "nav" in it.properties }
        val toc = mutableListOf<TocEntry>()
        val navigation = navItem?.let { Jsoup.parse(read(it.href)) }
        if (navItem != null && navigation != null) {
            val nav = navigation.getElementsByTag("nav").firstOrNull {
                "toc" in it.attr("epub:type").split(' ') || it.attr("role") == "doc-toc"
            }
            val links = nav?.select("li > a[href]").orEmpty()
            require(links.size <= MAX_TOC) { "too many navigation links" }
            links.forEach { a ->
                checkActive()
                val href = epubPath(navItem.href, a.attr("href")) ?: return@forEach
                val level = a.parents().count { it.tagName() == "ol" }.coerceAtLeast(1) - 1
                toc += TocEntry(a.text().trim().metadata(), canonical(href), level, epubFragment(a.attr("href"))?.metadata())
            }
        }
        if (toc.isEmpty()) items.firstOrNull { it.type == "application/x-dtbncx+xml" }?.let { ncx ->
            val xml = Jsoup.parse(read(ncx.href), "", Parser.xmlParser())
            val points = xml.getElementsByTag("navPoint")
            require(points.size <= MAX_TOC) { "too many navigation points" }
            points.forEach { point ->
                checkActive()
                val content = point.children().firstOrNull { it.tagName() == "content" } ?: return@forEach
                val label = point.children().firstOrNull { it.tagName() == "navLabel" }?.text().orEmpty()
                val href = epubPath(ncx.href, content.attr("src")) ?: return@forEach
                toc += TocEntry(label.metadata(), canonical(href), point.parents().count { it.tagName() == "navPoint" }, epubFragment(content.attr("src"))?.metadata())
            }
        }
        val illustrations = mutableListOf<EpubIllustration>()
        val dimensionsByPath = mutableMapOf<String, Pair<Int, Int>>()
        var imageCount = 0
        val documents = spine.mapIndexed { index, item ->
            checkActive()
            val html = if (item.href == navItem?.href) requireNotNull(navigation) else Jsoup.parse(read(item.href))
            val bodyText = html.body().text()
            val images = html.select("img, image")
            imageCount += images.size
            require(imageCount <= MAX_IMAGES) { "too many images" }
            require(bodyText.isNotBlank() || images.isNotEmpty()) { "empty spine document: ${item.href}" }
            val captions = mutableMapOf<Element, String>()
            val docImages = mutableListOf<String>()
            images.forEach { img ->
                checkActive()
                val src = if (img.tagName() == "img") img.attr("src") else img.attr("xlink:href").ifEmpty { img.attr("href") }
                val href = epubPath(item.href, src)?.let(::canonical) ?: return@forEach
                val entry = entries[href] ?: return@forEach
                val figure = img.parents().firstOrNull { it.tagName() == "figure" }
                val caption = if (figure == null) "" else captions.getOrPut(figure) {
                    figure.selectFirst("figcaption")?.text().orEmpty().metadata()
                }
                val alt = img.attr("alt").ifBlank { img.attr("title") }.ifBlank { caption }.metadata()
                val svg = media[href] == "image/svg+xml" || href.endsWith(".svg", true)
                val dimensions = if (entry.size > 40L * 1024 * 1024 || svg) 0 to 0 else
                    dimensionsByPath.getOrPut(href) { ImageDimensions.read(inflate(entry, 64 * 1024)) }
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
            EpubDocument(item.href, title?.metadata(), bodyText.length / 6, false, false, docImages)
        }
        val byPath = documents.indices.associateBy { documents[it].href }
        val chapterDocs = toc.filter { chapterLike(it.label) }.mapNotNull { byPath[it.href] }
        val first = chapterDocs.minOrNull() ?: 0
        val last = chapterDocs.maxOrNull() ?: documents.lastIndex
        fun metadata(tag: String): String? = opf.getAllElements().firstOrNull { it.tagName().substringAfter(':') == tag }?.text()?.metadata()?.ifBlank { null }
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

internal fun java.io.InputStream.readCompanionBytes(limit: Int, checkActive: () -> Unit = {}): ByteArray {
    val output = java.io.ByteArrayOutputStream(minOf(limit, 8192))
    val buffer = ByteArray(minOf(limit, 8192))
    while (output.size() < limit) {
        checkActive()
        val count = read(buffer, 0, minOf(buffer.size, limit - output.size()))
        if (count < 0) break
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

internal fun epubFragment(href: String): String? = href.substringAfter('#', "").takeIf { it.isNotEmpty() }?.let {
    try { java.net.URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") } catch (_: IllegalArgumentException) { null }
}
