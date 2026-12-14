package app.mybooks.companion

import kotlinx.serialization.Serializable
import java.net.URLDecoder

data class LibGenResult(
    val title: String, val author: String, val series: String, val year: Int?, val language: String,
    val extension: String, val sizeText: String, val sizeBytes: Long?, val pages: Int, val md5: String, val fileId: String,
)

@Serializable
data class CompanionCandidate(
    val title: String, val author: String, val year: Int?, val language: String, val extension: String,
    val sizeBytes: Long?, val sizeText: String, val md5: String, val illustratedQuery: Boolean, val score: Int,
)

@Serializable
data class TocEntry(val label: String, val href: String, val level: Int, val fragment: String? = null)

@Serializable
enum class IllustrationKind { COVER, ILLUSTRATION, DECORATION }

@Serializable
data class EpubIllustration(
    val href: String, val alt: String, val docIndex: Int, val orderInDoc: Int,
    val width: Int, val height: Int, val kind: IllustrationKind, val caption: String = "",
)

@Serializable
data class EpubDocument(
    val href: String, val title: String?, val wordCount: Int, val frontMatter: Boolean,
    val backMatter: Boolean, val illustrations: List<String>,
)

@Serializable
data class EpubBook(
    val title: String?, val author: String?, val coverHref: String?, val documents: List<EpubDocument>,
    val illustrations: List<EpubIllustration>, val toc: List<TocEntry>, val illustrated: Boolean,
    val mediaTypes: Map<String, String>, val opfDir: String = "",
) {
    fun resolve(docHref: String, relative: String): String? {
        val path = epubPath(docHref, relative) ?: return null
        val names = mediaTypes.keys + documents.map { it.href } + illustrations.map { it.href }
        return names.firstOrNull { it == path } ?: names.firstOrNull { it.equals(path, ignoreCase = true) }
    }
}

@Serializable
data class AudioChapterMatch(
    val index: Int, val audioTitle: String, val docIndex: Int, val toc: TocEntry?, val score: Float, val approximate: Boolean,
)

@Serializable
data class CompanionModel(
    val bookId: String, val candidate: CompanionCandidate, val epub: EpubBook,
    val chapters: List<AudioChapterMatch>, val alternatives: List<CompanionCandidate>, val epubGeneration: String? = null,
)

sealed interface CompanionState {
    data object Idle : CompanionState
    data object Searching : CompanionState
    data class Downloading(val candidate: CompanionCandidate, val bytes: Long, val total: Long?) : CompanionState
    data object Analyzing : CompanionState
    data class Ready(val model: CompanionModel) : CompanionState
    data class NotFound(val alternatives: List<CompanionCandidate>) : CompanionState
    data class Error(val message: String, val retryable: Boolean) : CompanionState
    data object Unreachable : CompanionState
}

internal fun epubPath(base: String, relative: String): String? {
    val raw = relative.substringBefore('#').substringBefore('?')
    if (raw.startsWith('/') || Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(raw)) return null
    val decoded = try { URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") } catch (_: IllegalArgumentException) { return null }
    val joined = if (decoded.isEmpty()) base else base.substringBeforeLast('/', "").let { if (it.isEmpty()) decoded else "$it/$decoded" }
    val parts = mutableListOf<String>()
    for (part in joined.split('/')) when (part) {
        "", "." -> Unit
        ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.lastIndex)
        else -> parts += part
    }
    return parts.joinToString("/")
}
