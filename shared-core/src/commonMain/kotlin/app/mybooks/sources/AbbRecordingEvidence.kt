package app.mybooks.sources

/** Public detail facts for this exact ABB record; never an acquisition authorization. */
@kotlinx.serialization.Serializable
data class AbbRecordingEvidence(val listingTitle: String, val author: String, val audioFiles: List<String>)

/** A comparison-only alias; callers retain the original record for display and acquisition. */
fun abbComparisonBook(abb: CatalogBook, reference: CatalogBook): CatalogBook? {
    if (abb.sourceId != "audiobookbay" || reference.sourceId == "audiobookbay") return null
    val evidence = abb.abbEvidence ?: return null
    if (evidence.listingTitle != abb.title || evidence.author != abb.author ||
        looksLikeBundle(abb.title) || looksLikeBundle(reference.title)) return null
    val author = SearchRanking.normalize(abb.author)
    if (author.isBlank() || author in setOf("unknown", "unknown author", "anonymous", "various", "various authors") ||
        author != SearchRanking.normalize(reference.author)) return null
    val series = SearchRanking.seriesName(reference.series).takeIf { it.isNotBlank() } ?: return null
    val position = SearchRanking.seriesPosition(reference.series)?.takeIf { it > 0 } ?: return null
    val work = detailSearchTitle(reference)
    fun compact(value: String) = SearchRanking.normalize(value).filter { it.isLetterOrDigit() }
    val titleKey = compact(work)
    val seriesKey = compact(series)
    if (titleKey.isBlank() || titleKey == seriesKey) return null
    val listing = compact(abb.title)
    val number = if (position % 1.0 == 0.0) position.toInt().toString() else position.toString()
    val labels = listOf("book$number", "volume$number", "vol$number")
    // Whole title components only: "War" must never match "Warden".
    val allowedListings = setOf(seriesKey, seriesKey + titleKey, titleKey + seriesKey) +
        labels.flatMap { listOf(seriesKey + titleKey + it, titleKey + seriesKey + it, seriesKey + it + titleKey) }
    if (listing !in allowedListings) return null
    val volume = Regex("(?:book|volume|vol)\\s*(\\d+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE)
    val listingVolumes = volume.findAll(abb.title).map { it.groupValues[1].toDouble() }.toSet()
    if (listingVolumes.any { it != position }) return null
    val files = evidence.audioFiles
    if (files.isEmpty() || files.size > 16 || files.any { it.length > 400 }) return null
    val fileVolumes = files.flatMap { volume.findAll(it).map { m -> m.groupValues[1].toDouble() }.toList() }.toSet()
    if (fileVolumes != setOf(position)) return null
    val expected = labels.flatMap { label -> listOf(seriesKey + titleKey + label, seriesKey + titleKey + "part" + seriesKey + label) }.toSet()
    if (files.any { raw ->
        val noExtension = raw.replace(Regex("(?i)\\.(?:mp3|m4a|m4b|aac|ogg|opus|flac|wav)$"), "")
        val chapterless = noExtension.replace(Regex("(?i)((?:book|volume|vol)\\s*\\d+(?:\\.\\d+)?)\\s+-\\s+\\d{2,}$"), "$1")
            .replace(Regex("(?i)part\\s*\\d+"), "part")
        compact(chapterless) !in expected
    }) return null
    return abb.copy(title = work, series = reference.series)
}

fun verifiedAbbReference(abb: CatalogBook, reference: CatalogBook): Boolean = abbComparisonBook(abb, reference) != null

/** Search other catalogs by an independently corroborated series heading, never by filenames. */
fun abbEvidenceSearchQuery(book: CatalogBook): String? {
    if (book.sourceId != "audiobookbay") return null
    val evidence = book.abbEvidence ?: return null
    if (evidence.listingTitle != book.title || evidence.author != book.author || looksLikeBundle(book.title)) return null
    val heading = book.title.substringBefore(" - ").trim()
    val key = SearchRanking.normalize(heading).filter { it.isLetterOrDigit() }
    if (key.length < 4 || evidence.audioFiles.isEmpty()) return null
    return heading.takeIf { evidence.audioFiles.all { name ->
        SearchRanking.normalize(name).filter { it.isLetterOrDigit() }.startsWith(key)
    } }
}
