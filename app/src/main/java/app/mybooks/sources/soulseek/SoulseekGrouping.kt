package app.mybooks.sources.soulseek

import app.mybooks.data.naturalOrder
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.SearchRanking
import java.security.MessageDigest
import java.util.Locale

object SoulseekGrouping {
    const val MAX_OFFERS = 25

    val AUDIO_EXTENSIONS = setOf("m4b", "mp3", "m4a", "opus", "ogg", "flac", "aac", "wav", "wma")

    private const val MB = 1024L * 1024L
    private const val GB = 1024L * 1024L * 1024L

    private val GENERIC_SEGMENTS = setOf(
        "audiobooks", "audio books", "audiobook", "audio book", "books", "book",
        "ebooks", "ebook", "shared", "share", "downloads", "download",
        "complete", "completed", "media", "music", "audio", "incoming",
        "slsk", "soulseek", "public", "library", "fiction", "nonfiction", "non fiction",
        "scifi", "sci fi", "science fiction", "fantasy", "english", "eng",
        "unabridged", "abridged", "m4b", "m4bs", "mp3", "mp3s", "flac", "opus",
        "users", "home", "data", "files", "storage", "mnt", "volumes",
    )

    private val QUERY_STOPWORDS = setOf("the", "a", "an", "of", "and", "in", "to", "by", "for")
    private val LEADING_ARTICLES = setOf("the", "a", "an")
    private val NON_PERSON_NAME_WORDS = setOf(
        "the", "a", "an", "of", "and", "in", "for", "with", "from", "into",
        "at", "on", "to", "by", "book", "books", "vol", "volume", "part",
        "series", "chronicles", "trilogy", "edition", "complete", "collection",
        "omnibus", "tale", "tales", "story", "stories", "guide", "history",
    )
    private val AUTHOR_SUFFIXES = setOf("jr", "sr", "ii", "iii", "iv", "phd", "md", "esq")
    private val TITLE_BY_PRONOUNS = setOf("me", "you", "us", "him", "her", "them", "myself", "yourself", "night", "day", "side")

    private val JOINING_APOSTROPHE_REGEX = Regex("(?<=[\\p{L}\\p{N}])['’](?=[\\p{L}\\p{N}])")
    private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")

    private val DISC_SEGMENT_REGEX = Regex(
        "^(?:(?:cd|disc|disk|part|pt\\.?)\\s*[-_.]?\\s*\\d+[a-z]?|side\\s*[-_.]?\\s*[a-z0-9]+)$",
        RegexOption.IGNORE_CASE,
    )
    private val SAMPLE_BASENAME_REGEX = Regex(
        "(?:^(?:sample|preview|trailer)\\b|\\b(?:sample|preview)\\b)",
        RegexOption.IGNORE_CASE,
    )
    private val AUDIOBOOK_PATH_REGEX = Regex("\\b(?:audiobooks?|audio\\s+books?)\\b", RegexOption.IGNORE_CASE)
    private val M4B_PATH_REGEX = Regex("\\bm4bs?\\b", RegexOption.IGNORE_CASE)
    private val ABRIDGED_REGEX = Regex("\\babridged\\b", RegexOption.IGNORE_CASE)
    private val UNABRIDGED_REGEX = Regex("\\bunabridged\\b", RegexOption.IGNORE_CASE)
    private val NARRATOR_TAG_REGEX = Regex(
        "^(?:narrated|read|performed|voiced)\\s+by\\b.*$",
        RegexOption.IGNORE_CASE,
    )
    private val TITLE_BY_AUTHOR_REGEX = Regex("^(.+?)\\s+by\\s+(.+)$", RegexOption.IGNORE_CASE)

    private val NON_AUDIOBOOK_MARKERS = listOf(
        "original soundtrack", "motion picture", "soundtrack", "ost",
        "score", "vinyl", "discography", "ringtones", "ringtone",
        "karaoke", "instrumental", "remixes", "remix", "bootleg",
        "podcasts", "podcast", "samples", "trailers",
    )
    private val NON_AUDIOBOOK_MARKER_REGEXES = NON_AUDIOBOOK_MARKERS.associateWith { marker ->
        Regex("\\b${Regex.escape(marker)}\\b", RegexOption.IGNORE_CASE)
    }

    private val BUNDLE_KEYWORD_REGEXES = listOf(
        "omnibus", "collection", "trilogy", "box set", "boxset",
        "boxed set", "complete series", "complete collection", "anthology",
    ).map { Regex("\\b${Regex.escape(it)}\\b", RegexOption.IGNORE_CASE) }
    // No two adjacent quantifiers share whitespace: each run around "to" or the dash has a single owner, so a
    // peer path of digits and whitespace that never reaches the final digit costs linear instead of cubic time.
    private val BUNDLE_RANGE_REGEX = Regex(
        "(?:\\b(?:books?|vols?\\.?|volumes?|novels?)\\s*\\d+(?:\\s*[-–—]\\s*|\\s+to\\s+)\\d+\\b|\\b0?1\\s*[-–—]\\s*(?:0?[2-9]|[1-9]\\d)\\b)",
        RegexOption.IGNORE_CASE,
    )

    private val LEADING_INDEX_REGEX = Regex("^\\d{1,3}\\s*[-._)]\\s+(?=[\\p{L}])")
    private val BRACKET_TAG_REGEX = Regex("\\s*[(\\[]([^)\\]]+)[)\\]]")
    private val TRAILING_TAG_REGEX = Regex(
        "(?:\\s*[-–—]\\s*|\\s+)(?:\\d+\\s*k(?:bps|bit)?|vbr|cbr|m4b|mp3|m4a|opus|flac|ogg|aac|unabridged|abridged|audiobook|retail)\\s*$",
        RegexOption.IGNORE_CASE,
    )
    private val YEAR_ONLY_REGEX = Regex("^(?:19|20)\\d{2}$")
    private val BITRATE_TOKEN_REGEX = Regex("^\\d+\\s*k(?:bps|bit)?$", RegexOption.IGNORE_CASE)
    private val PURE_NUMBER_REGEX = Regex("^\\d+$")
    private val TAG_WORDS = setOf(
        "m4b", "mp3", "m4a", "opus", "ogg", "flac", "aac", "wav", "wma",
        "unabridged", "abridged", "audiobook", "audio", "book", "books",
        "kbps", "kbit", "bitrate", "vbr", "cbr", "stereo", "mono", "hq",
        "retail", "chapterized", "chapterised", "full", "cast", "fullcast",
        "dramatized", "dramatised", "eng", "english", "ch",
    )

    fun sanitizeSearchQuery(raw: String): String {
        val withoutJoiningApostrophes = JOINING_APOSTROPHE_REGEX.replace(raw.take(512), "")
        return NON_ALNUM_REGEX.replace(withoutJoiningApostrophes, " ").trim()
    }

    internal fun fallbackSearchQuery(sanitizedQuery: String): String? {
        val words = sanitizedQuery.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val meaningfulCount = words.count { it.lowercase(Locale.ROOT) !in QUERY_STOPWORDS }
        if (meaningfulCount < 3) return null

        val withoutLeadingArticle = if (words.size > 1 && words.first().lowercase(Locale.ROOT) in LEADING_ARTICLES) {
            words.drop(1)
        } else {
            words
        }
        val candidateWords = if (
            withoutLeadingArticle.size >= 3 &&
            withoutLeadingArticle[withoutLeadingArticle.size - 2].lowercase(Locale.ROOT) !in QUERY_STOPWORDS
        ) {
            withoutLeadingArticle.dropLast(2) + withoutLeadingArticle.last()
        } else {
            withoutLeadingArticle
        }
        val candidate = candidateWords.joinToString(" ").trim()
        return candidate.takeIf { it.isNotBlank() && !it.equals(sanitizedQuery.trim(), ignoreCase = true) }
    }

    fun extensionOf(path: String): String {
        val fileName = fileNameOf(path)
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0 && dot < fileName.length - 1) fileName.substring(dot + 1).lowercase(Locale.ROOT) else ""
    }

    fun isAudioFile(path: String): Boolean = extensionOf(path) in AUDIO_EXTENSIONS

    fun normalizePath(rawPath: String): String =
        (if (SoulseekLimits.validPath(rawPath)) rawPath else "").replace('\\', '/').replace(Regex("/+"), "/").trimEnd('/')

    fun parentFolderOf(rawPath: String): String {
        val normalized = normalizePath(rawPath)
        val slash = normalized.lastIndexOf('/')
        return if (slash > 0) normalized.substring(0, slash) else ""
    }

    fun fileNameOf(rawPath: String): String {
        val normalized = normalizePath(rawPath)
        val slash = normalized.lastIndexOf('/')
        return if (slash >= 0) normalized.substring(slash + 1) else normalized
    }

    internal fun groupingFolderOf(rawPath: String): String {
        val parent = parentFolderOf(rawPath)
        if (parent.isEmpty()) return parent
        val immediateName = parent.substringAfterLast('/').replace(Regex("\\s+"), " ").trim()
        if (!DISC_SEGMENT_REGEX.matches(immediateName)) return parent
        val grandparent = parentFolderOf(parent)
        if (grandparent.isEmpty()) return parent
        val grandparentName = grandparent.substringAfterLast('/').trim()
        if (grandparentName.isEmpty() ||
            grandparentName.startsWith("@@") ||
            (grandparentName.length == 2 && grandparentName[1] == ':') ||
            isGenericSegment(grandparentName)
        ) {
            return parent
        }
        return grandparent
    }

    fun stableOfferId(username: String, normalizedFolderPath: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$username\n$normalizedFolderPath".toByteArray(Charsets.UTF_8))
        val hex = "0123456789abcdef"
        val chars = CharArray(24)
        for (i in 0 until 12) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = hex[v ushr 4]
            chars[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(chars)
    }

    fun group(query: String, responses: List<SoulseekSearchResponse>): List<SoulseekOffer> {
        data class GroupKey(val usernameKey: String, val folderPath: String)
        data class MutableGroup(
            val username: String,
            val folderPath: String,
            var slotAvailable: Boolean,
            var uploadSpeedBytesPerSec: Long,
            var queueLength: Int,
            val filesByPath: LinkedHashMap<String, SoulseekSearchFile> = LinkedHashMap(),
        )

        val groups = LinkedHashMap<GroupKey, MutableGroup>()
        var processed = 0
        var pathBytes = 0L
        for (response in responses.take(SoulseekLimits.MAX_RESPONSES)) {
            val username = response.username.trim()
            if (SoulseekProtocol.validateUsername(username) != null) continue
            val usernameKey = username.lowercase(Locale.ROOT)
            for (file in response.files.take(SoulseekLimits.MAX_FILES)) {
                if (++processed > SoulseekLimits.MAX_SEARCH_FILES) break
                if (!SoulseekLimits.validPath(file.remotePath)) continue
                pathBytes += file.remotePath.length * 2L
                if (pathBytes > SoulseekLimits.MAX_PATH_BYTES) break
                if (!isAudioFile(file.remotePath)) continue
                val folderPath = groupingFolderOf(file.remotePath)
                val key = GroupKey(usernameKey, folderPath)
                val group = groups.getOrPut(key) {
                    MutableGroup(
                        username = username,
                        folderPath = folderPath,
                        slotAvailable = response.slotAvailable,
                        uploadSpeedBytesPerSec = response.uploadSpeedBytesPerSec,
                        queueLength = response.queueLength,
                    )
                }
                group.slotAvailable = group.slotAvailable || response.slotAvailable
                group.uploadSpeedBytesPerSec = maxOf(group.uploadSpeedBytesPerSec, response.uploadSpeedBytesPerSec)
                group.queueLength = minOf(group.queueLength, response.queueLength)
                group.filesByPath.putIfAbsent(file.remotePath, file)
            }
        }

        val normalizedQuery = SearchRanking.normalize(query.take(512))
        val allQueryTokens = normalizedTokens(query.take(512))
        val meaningfulQueryTokens = allQueryTokens
            .filterNot { it in QUERY_STOPWORDS }
            .distinct()
            .ifEmpty { allQueryTokens.distinct() }

        val offers = groups.values.mapNotNull { g ->
            if (hasNonAudiobookMarker(g.folderPath, normalizedQuery)) return@mapNotNull null

            val sortedFiles = g.filesByPath.values
                .map { f ->
                    val fileParent = parentFolderOf(f.remotePath)
                    val relativeSubpath = if (g.folderPath.isNotEmpty() && fileParent.startsWith("${g.folderPath}/")) {
                        fileParent.removePrefix("${g.folderPath}/")
                    } else {
                        ""
                    }
                    relativeSubpath to SoulseekRemoteFile(
                        remotePath = f.remotePath,
                        fileName = fileNameOf(f.remotePath),
                        sizeBytes = f.sizeBytes.coerceAtLeast(0L),
                        bitrateKbps = f.bitrateKbps?.takeIf { it > 0 },
                        durationSeconds = f.durationSeconds?.takeIf { it > 0 },
                    )
                }
                .sortedWith(
                    compareBy<Pair<String, SoulseekRemoteFile>, String>(naturalOrder) { it.first }
                        .thenBy(naturalOrder) { it.second.fileName }
                        .thenBy { it.second.remotePath },
                )
                .map { it.second }
            if (sortedFiles.isEmpty()) return@mapNotNull null

            val effectiveFiles = if (sortedFiles.size > 1) {
                val withoutSamples = sortedFiles.filterNot { isSampleAudioFile(it.fileName) }
                if (withoutSamples.isNotEmpty()) withoutSamples else sortedFiles
            } else {
                sortedFiles
            }

            val format = dominantFormat(effectiveFiles)
            if (isSingleTrackMusicJunk(g.folderPath, effectiveFiles, format)) return@mapNotNull null

            val totalBytes = effectiveFiles.sumOf { it.sizeBytes }
            val totalDurationMs = if (effectiveFiles.all { (it.durationSeconds ?: 0) > 0 }) {
                effectiveFiles.sumOf { it.durationSeconds!!.toLong() } * 1000L
            } else {
                0L
            }
            val bitrateKbps = representativeBitrate(effectiveFiles)
            val folderLabel = g.folderPath.substringAfterLast('/').ifBlank {
                effectiveFiles.first().fileName.substringBeforeLast('.')
            }
            val (inferredTitle, inferredAuthor) = inferTitleAndAuthor(g.folderPath, effectiveFiles, query)
            val abridged = isExplicitlyAbridged(g.folderPath, effectiveFiles)

            val offer = SoulseekOffer(
                id = stableOfferId(g.username, g.folderPath),
                username = g.username,
                folderPath = g.folderPath,
                folderLabel = folderLabel,
                inferredTitle = inferredTitle,
                inferredAuthor = inferredAuthor,
                format = format,
                bitrateKbps = bitrateKbps,
                totalBytes = totalBytes,
                totalDurationMs = totalDurationMs,
                slotAvailable = g.slotAvailable,
                uploadSpeedBytesPerSec = g.uploadSpeedBytesPerSec,
                queueLength = g.queueLength,
                files = effectiveFiles,
                abridged = abridged,
            )

            if (!meetsQueryRelevance(offer, meaningfulQueryTokens)) return@mapNotNull null
            offer
        }

        return offers
            .map { it to rankScore(it, meaningfulQueryTokens, query) }
            .sortedWith(
                compareByDescending<Pair<SoulseekOffer, Int>> { it.second }
                    .thenByDescending { it.first.slotAvailable }
                    .thenByDescending { it.first.uploadSpeedBytesPerSec }
                    .thenByDescending { it.first.totalBytes }
                    .thenBy { it.first.id },
            )
            .map { it.first }
            .take(MAX_OFFERS)
    }

    private fun isSampleAudioFile(fileName: String): Boolean {
        val stem = fileName.substringBeforeLast('.').replace('_', ' ').trim()
        return SAMPLE_BASENAME_REGEX.containsMatchIn(stem)
    }

    private fun hasNonAudiobookMarker(folderPath: String, normalizedQuery: String): Boolean {
        val segments = folderPath.split('/')
            .map { SearchRanking.normalize(it.replace('_', ' ')) }
            .filter { it.isNotEmpty() }
        for (segment in segments) {
            for ((_, regex) in NON_AUDIOBOOK_MARKER_REGEXES) {
                if (regex.containsMatchIn(segment) && !regex.containsMatchIn(normalizedQuery)) {
                    return true
                }
            }
        }
        return false
    }

    private fun hasAudiobookPathMarker(folderPath: String): Boolean =
        folderPath.split('/').any { seg ->
            AUDIOBOOK_PATH_REGEX.containsMatchIn(SearchRanking.normalize(seg.replace('_', ' ')))
        }

    private fun hasAudiobookOrM4bPathMarker(folderPath: String): Boolean =
        folderPath.split('/').any { seg ->
            val norm = SearchRanking.normalize(seg.replace('_', ' '))
            AUDIOBOOK_PATH_REGEX.containsMatchIn(norm) || M4B_PATH_REGEX.containsMatchIn(norm)
        }

    private fun isSingleTrackMusicJunk(
        folderPath: String,
        files: List<SoulseekRemoteFile>,
        format: String,
    ): Boolean {
        if (files.size != 1 || format == "M4B") return false
        val only = files.single()
        val durationSec = only.durationSeconds
        if (durationSec != null && durationSec < 600 && only.sizeBytes < 15L * MB) {
            return true
        }
        if (only.sizeBytes < 3L * MB && !hasAudiobookOrM4bPathMarker(folderPath)) {
            return true
        }
        return false
    }

    private fun offerHaystackTokens(offer: SoulseekOffer): Set<String> =
        normalizedTokens(
            "${offer.inferredTitle} ${offer.inferredAuthor} ${offer.folderPath} ${offer.files.firstOrNull()?.fileName.orEmpty()}",
        ).toSet()

    private fun countMatchedTokens(queryTokens: List<String>, haystack: Set<String>): Int =
        queryTokens.count { q -> haystack.any { it == q || (q.length >= 3 && it.startsWith(q)) } }

    private fun meetsQueryRelevance(offer: SoulseekOffer, meaningfulQueryTokens: List<String>): Boolean {
        if (meaningfulQueryTokens.isEmpty()) return true
        val required = if (meaningfulQueryTokens.size == 1) 1 else (meaningfulQueryTokens.size + 1) / 2
        val matched = countMatchedTokens(meaningfulQueryTokens, offerHaystackTokens(offer))
        return matched >= required
    }

    private fun isExplicitlyAbridged(folderPath: String, files: List<SoulseekRemoteFile>): Boolean {
        val combined = buildString {
            append(folderPath.replace('_', ' '))
            append(' ')
            files.firstOrNull()?.fileName?.let { append(it.replace('_', ' ')) }
        }
        return ABRIDGED_REGEX.containsMatchIn(combined) && !UNABRIDGED_REGEX.containsMatchIn(combined)
    }

    private fun isExplicitlyUnabridged(folderPath: String, files: List<SoulseekRemoteFile>): Boolean {
        val combined = buildString {
            append(folderPath.replace('_', ' '))
            append(' ')
            files.firstOrNull()?.fileName?.let { append(it.replace('_', ' ')) }
        }
        return UNABRIDGED_REGEX.containsMatchIn(combined)
    }

    private fun isUnrequestedBundle(offer: SoulseekOffer, query: String): Boolean {
        val target = buildString {
            append(offer.folderPath.replace('_', ' '))
            append(' ')
            append(offer.folderLabel.replace('_', ' '))
            append(' ')
            offer.files.firstOrNull()?.fileName?.let { append(it.replace('_', ' ')) }
        }.replace(Regex("\\s+"), " ")
        for (regex in BUNDLE_KEYWORD_REGEXES) {
            if (regex.containsMatchIn(target) && !regex.containsMatchIn(query)) {
                return true
            }
        }
        if (BUNDLE_RANGE_REGEX.containsMatchIn(target) && !BUNDLE_RANGE_REGEX.containsMatchIn(query)) {
            return true
        }
        return false
    }

    private fun dominantFormat(files: List<SoulseekRemoteFile>): String {
        val grouped = files.groupBy { extensionOf(it.fileName) }.filterKeys { it.isNotEmpty() }
        val winner = grouped.entries.maxWithOrNull(
            compareBy<Map.Entry<String, List<SoulseekRemoteFile>>> { it.value.size }
                .thenBy { entry -> entry.value.sumOf { it.sizeBytes } }
                .thenBy { it.key },
        )?.key ?: ""
        return winner.uppercase(Locale.ROOT)
    }

    private fun representativeBitrate(files: List<SoulseekRemoteFile>): Int? {
        val rates = files.mapNotNull { it.bitrateKbps?.takeIf { b -> b > 0 } }
        if (rates.isEmpty()) return null
        val counts = rates.groupingBy { it }.eachCount()
        val maxFreq = counts.values.maxOrNull() ?: return null
        val modes = counts.filterValues { it == maxFreq }.keys.sorted()
        return modes[modes.size / 2]
    }

    internal fun inferTitleAndAuthor(
        folderPath: String,
        files: List<SoulseekRemoteFile>,
        query: String = "",
    ): Pair<String, String> {
        if (!SoulseekLimits.validPath(folderPath) || files.any { !SoulseekLimits.validPath(it.remotePath) || it.fileName.length > SoulseekLimits.MAX_SEGMENT }) return "" to ""
        val queryTokens = normalizedTokens(query.take(512))
        val rawSegments = folderPath.split('/')
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it.startsWith("@@") || (it.length == 2 && it[1] == ':') }

        val meaningful = rawSegments.dropWhile { isGenericSegment(it) }
            .let { segs ->
                if (segs.size >= 2 && DISC_SEGMENT_REGEX.matches(segs.last())) segs.dropLast(1) else segs
            }

        if (meaningful.isEmpty()) {
            val single = files.singleOrNull()
            if (single != null) {
                val stem = single.fileName.substringBeforeLast('.')
                return parseSingleSegment(stem, queryTokens)
            }
            val fallback = rawSegments.lastOrNull()?.let(::cleanSegment).orEmpty()
                .ifBlank { files.firstOrNull()?.fileName?.substringBeforeLast('.')?.let(::cleanSegment).orEmpty() }
            return fallback to ""
        }

        val leaf = meaningful.last()
        if (leaf.contains(" - ") || leaf.contains(" by ", ignoreCase = true)) {
            val (parsedTitle, parsedAuthor) = parseSingleSegment(leaf, queryTokens)
            if (parsedAuthor.isNotEmpty()) {
                return parsedTitle to parsedAuthor
            }
        }

        return when {
            meaningful.size == 1 -> parseSingleSegment(leaf, queryTokens)
            else -> {
                val authorCandidate = flipLastFirstAuthor(cleanSegment(meaningful.first()))
                val titleCandidate = stripLeadingIndex(cleanSegment(leaf))
                val author = if (isPlausibleAuthor(authorCandidate) && !authorCandidate.equals(titleCandidate, ignoreCase = true)) {
                    authorCandidate
                } else {
                    ""
                }
                titleCandidate.ifBlank { cleanSegment(leaf) } to author
            }
        }
    }

    private fun parseSingleSegment(raw: String, queryTokens: List<String> = emptyList()): Pair<String, String> {
        val normalized = normalizeUnderscores(raw).trim()
        val parts = normalized.split(Regex("\\s+-\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size == 2) {
            val leftRaw = cleanSegment(parts[0])
            val rightRaw = cleanSegment(parts[1])
            if (leftRaw.isNotEmpty() && rightRaw.isNotEmpty()) {
                val leftPlausible = isPlausibleAuthor(leftRaw)
                val rightPlausible = isPlausibleAuthor(rightRaw)
                if (!leftPlausible && rightPlausible && YEAR_ONLY_REGEX.matches(leftRaw)) {
                    // Handles e.g. "1984 - George Orwell" while keeping "01 - The Final Empire" as an indexed title.
                    return leftRaw to flipLastFirstAuthor(rightRaw)
                }
                if (leftPlausible) {
                    val leftIsLastFirst = isLastFirstFormat(leftRaw)
                    val rightIsLastFirst = isLastFirstFormat(rightRaw)
                    if (rightIsLastFirst && !leftIsLastFirst) {
                        return stripLeadingIndex(leftRaw).ifBlank { leftRaw } to flipLastFirstAuthor(rightRaw)
                    }
                    if (shouldTreatDashAsTitleThenAuthor(leftRaw, rightRaw, queryTokens)) {
                        return stripLeadingIndex(leftRaw).ifBlank { leftRaw } to flipLastFirstAuthor(rightRaw)
                    }
                    return stripLeadingIndex(rightRaw).ifBlank { rightRaw } to flipLastFirstAuthor(leftRaw)
                }
            }
        } else if (parts.size >= 3) {
            val left = cleanSegment(parts.first())
            val right = stripLeadingIndex(cleanSegment(parts.last()))
            if (left.isNotEmpty() && right.isNotEmpty() && isPlausibleAuthor(left)) {
                return right to flipLastFirstAuthor(left)
            }
        }

        val cleanedNormalized = cleanSegment(normalized)
        parseTitleByAuthor(cleanedNormalized, queryTokens)?.let { return it }

        val cleaned = stripLeadingIndex(cleanedNormalized)
        return cleaned.ifBlank { cleanedNormalized } to ""
    }

    private fun parseTitleByAuthor(cleaned: String, queryTokens: List<String>): Pair<String, String>? {
        val match = TITLE_BY_AUTHOR_REGEX.matchEntire(cleaned) ?: return null
        val left = stripLeadingIndex(cleanSegment(match.groupValues[1]))
        val rightRaw = cleanSegment(match.groupValues[2])
        if (left.isEmpty() || rightRaw.isEmpty()) return null
        val leftLastWord = left.substringAfterLast(' ').lowercase(Locale.ROOT)
        if (leftLastWord in setOf("narrated", "read", "performed", "voiced")) return null

        val author = flipLastFirstAuthor(rightRaw)
        if (!isPlausibleAuthor(author) || author.any { it.isDigit() }) return null
        val authorWords = author.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (authorWords.isEmpty() || authorWords.size > 5) return null
        if (authorWords.size == 1) {
            val lower = authorWords.single().lowercase(Locale.ROOT)
            if (lower in TITLE_BY_PRONOUNS || lower in NON_PERSON_NAME_WORDS) return null
            if (queryTokens.isEmpty() || lower !in queryTokens) return null
        }
        return left to author
    }

    private fun shouldTreatDashAsTitleThenAuthor(
        left: String,
        right: String,
        queryTokens: List<String>,
    ): Boolean {
        if (queryTokens.size < 2 || !isPlausibleAuthor(right) || !looksLikePersonName(right)) return false
        val leftTokens = normalizedTokens(left)
        val rightTokens = normalizedTokens(right)
        if (leftTokens.isEmpty() || rightTokens.isEmpty()) return false

        val querySet = queryTokens.toSet()
        val leftMatchesStart = leftTokens.first() == queryTokens.first()
        val rightMatchesEnd = rightTokens.last() == queryTokens.last()
        val leftMatchesEnd = leftTokens.last() == queryTokens.last()
        if (leftMatchesStart && rightMatchesEnd && !leftMatchesEnd) {
            return true
        }

        val leftMatchesQuery = leftTokens.any { it in querySet }
        val rightMatchesQuery = rightTokens.any { it in querySet }
        if (leftMatchesQuery && rightMatchesQuery && !looksLikePersonName(left)) {
            return true
        }
        return false
    }

    private fun isLastFirstFormat(candidate: String): Boolean =
        flipLastFirstAuthor(candidate) != candidate.trim()

    internal fun flipLastFirstAuthor(candidate: String): String {
        val trimmed = candidate.trim()
        val commaIdx = trimmed.indexOf(',')
        if (commaIdx <= 0 || commaIdx != trimmed.lastIndexOf(',')) return trimmed
        val last = trimmed.substring(0, commaIdx).trim()
        val first = trimmed.substring(commaIdx + 1).trim()
        if (last.isEmpty() || first.isEmpty()) return trimmed
        if (last.any { it.isDigit() } || first.any { it.isDigit() }) return trimmed
        if (!last.any { it.isLetter() } || !first.any { it.isLetter() }) return trimmed
        val lastWords = last.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val firstWords = first.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (lastWords.size !in 1..3 || firstWords.size !in 1..3) return trimmed
        if (first.lowercase(Locale.ROOT).trimEnd('.') in AUTHOR_SUFFIXES) return trimmed
        return "$first $last"
    }

    private fun looksLikePersonName(candidate: String): Boolean {
        val trimmed = candidate.trim()
        if (isLastFirstFormat(trimmed)) return true
        if (trimmed.any { it.isDigit() } || '\'' in trimmed || '’' in trimmed) return false
        val words = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.size !in 2..4) return false
        val normalizedWords = words.map { it.lowercase(Locale.ROOT).trimEnd('.') }
        if (normalizedWords.first() in LEADING_ARTICLES) return false
        if (normalizedWords.any { it in NON_PERSON_NAME_WORDS }) return false
        return words.all { word -> word.any { it.isLetter() } }
    }

    private fun isGenericSegment(segment: String): Boolean {
        val norm = SearchRanking.normalize(segment)
        return norm.isEmpty() || norm in GENERIC_SEGMENTS
    }

    private fun isPlausibleAuthor(candidate: String): Boolean {
        if (candidate.isBlank()) return false
        if (PURE_NUMBER_REGEX.matches(candidate)) return false
        if (YEAR_ONLY_REGEX.matches(candidate)) return false
        if (DISC_SEGMENT_REGEX.matches(candidate)) return false
        if (isGenericSegment(candidate)) return false
        return candidate.any { it.isLetter() }
    }

    private fun normalizeUnderscores(text: String): String =
        if (' ' !in text && '_' in text) text.replace('_', ' ') else text

    private fun stripLeadingIndex(text: String): String =
        LEADING_INDEX_REGEX.replace(text, "").trim()

    internal fun cleanSegment(raw: String): String {
        if (raw.length > SoulseekLimits.MAX_SEGMENT) return ""
        var s = normalizeUnderscores(raw).replace(Regex("\\s+"), " ").trim()
        s = BRACKET_TAG_REGEX.replace(s) { match ->
            if (isTechnicalTag(match.groupValues[1])) "" else match.value
        }
        var previous: String
        do {
            previous = s
            s = TRAILING_TAG_REGEX.replace(s, "").trim()
        } while (s != previous)
        return s.replace(Regex("\\s+"), " ").trim(' ', '-', '_')
    }

    private fun isTechnicalTag(inner: String): Boolean {
        val trimmed = inner.trim()
        if (trimmed.isEmpty()) return true
        if (YEAR_ONLY_REGEX.matches(trimmed)) return true
        if (BITRATE_TOKEN_REGEX.matches(trimmed)) return true
        if (NARRATOR_TAG_REGEX.matches(trimmed)) return true
        val words = SearchRanking.normalize(trimmed).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val hasAudioMetric = words.any { BITRATE_TOKEN_REGEX.matches(it) || it in setOf("kbps", "kbit", "bitrate", "khz", "hz") }
        return words.all { word ->
            word in TAG_WORDS ||
                BITRATE_TOKEN_REGEX.matches(word) ||
                YEAR_ONLY_REGEX.matches(word) ||
                (hasAudioMetric && PURE_NUMBER_REGEX.matches(word))
        }
    }

    private fun normalizedTokens(text: String): List<String> =
        SearchRanking.normalize(JOINING_APOSTROPHE_REGEX.replace(text, ""))
            .split(' ')
            .filter { it.isNotEmpty() }

    private fun rankScore(offer: SoulseekOffer, queryTokens: List<String>, rawQuery: String): Int {
        var score = 0
        if (queryTokens.isNotEmpty()) {
            val haystack = offerHaystackTokens(offer)
            val matched = countMatchedTokens(queryTokens, haystack)
            score += (matched * 400) / queryTokens.size
            if (matched == queryTokens.size) score += 80
        }

        val bitrate = offer.bitrateKbps
        score += when (offer.format) {
            "M4B" -> 150 + when {
                bitrate == null -> 0
                bitrate >= 64 -> 40
                bitrate >= 48 -> 20
                bitrate < 32 -> -40
                else -> 0
            }
            "OPUS" -> 100 + when {
                bitrate == null -> 0
                bitrate >= 32 -> 35
                bitrate < 16 -> -30
                else -> 0
            }
            "M4A", "AAC", "OGG" -> 85 + when {
                bitrate == null -> 0
                bitrate >= 64 -> 30
                bitrate < 32 -> -40
                else -> 0
            }
            "MP3" -> 75 + when {
                bitrate == null -> 0
                bitrate >= 96 -> 30
                bitrate >= 64 -> 15
                bitrate < 48 -> -40
                else -> 0
            }
            "FLAC", "WAV", "WMA" -> 25
            else -> 10
        }

        if (hasAudiobookPathMarker(offer.folderPath)) score += 40
        if (offer.abridged) {
            score -= 150
        } else if (isExplicitlyUnabridged(offer.folderPath, offer.files)) {
            score += 25
        }

        score += when {
            offer.totalBytes in (50L * MB)..(3L * GB) -> 80
            offer.totalBytes in (15L * MB) until (50L * MB) -> 35
            offer.totalBytes > 3L * GB -> 10
            else -> 0
        }

        when {
            offer.totalDurationMs >= 3_600_000L -> score += 30
            offer.totalDurationMs >= 600_000L -> score += 15
        }

        if (isUnrequestedBundle(offer, rawQuery)) score -= 120

        if (offer.slotAvailable) {
            score += 120
        } else {
            score -= minOf(offer.queueLength * 5, 100)
        }
        score += if (offer.uploadSpeedBytesPerSec == 0L) {
            -40
        } else {
            minOf((offer.uploadSpeedBytesPerSec / 50_000L).toInt(), 80)
        }
        return score
    }
}

fun SoulseekOffer.toCatalogBook(): CatalogBook {
    val availability = when {
        slotAvailable -> "Ready now"
        queueLength > 0 -> "$queueLength in queue"
        else -> "Queued"
    }
    val labelParts = listOfNotNull(
        format.takeIf { it.isNotBlank() },
        bitrateKbps?.takeIf { it > 0 }?.let { "$it kbps" },
        if (abridged) "Abridged" else null,
        if (files.size > 1) "${files.size} files" else null,
        availability,
    )
    return CatalogBook(
        sourceId = SoulseekSource.ID,
        id = id,
        title = inferredTitle.ifBlank { folderLabel },
        author = inferredAuthor,
        description = "",
        coverUrl = null,
        series = null,
        releaseDate = null,
        narrator = null,
        durationMs = totalDurationMs,
        sizeBytes = totalBytes,
        availabilityLabel = labelParts.joinToString(" · ").ifBlank { null },
    )
}
