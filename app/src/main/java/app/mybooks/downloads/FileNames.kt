package app.mybooks.downloads

import java.io.File
import java.io.IOException
import java.net.URLDecoder

/** Name sanitising and audio format detection. Pure; no Android dependencies. */
internal object FileNames {
    val audioExtensions = setOf("mp3", "m4b", "m4a", "aac", "ogg", "oga", "opus", "flac", "wav")
    private const val MAX_NAME_INPUT = 4096
    private const val MAX_DISPOSITION_HEADER = 8192
    private val whitespace = Regex("\\s+")
    private val illegal = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")

    fun extension(name: String): String = name.substringAfterLast('.', "").lowercase()

    fun isAudioName(name: String) = extension(name) in audioExtensions

    /** Safe single path segment: no separators, controls or leading dots; at most [max] UTF-8 bytes. */
    fun sanitize(raw: String, fallback: String = "audiobook", max: Int = 120): String {
        // Bound normalization work, retaining a short extension from the original tail.
        val tail = raw.takeLast(6)
        val tailDot = tail.lastIndexOf('.')
        val retainedExtension = if (tailDot >= 0) tail.substring(tailDot) else ""
        val bounded = if (raw.length > MAX_NAME_INPUT) raw.take(MAX_NAME_INPUT) + retainedExtension else raw
        var s = bounded.replace(illegal, " ").replace(whitespace, " ").trim().trimStart('.', ' ').trimEnd('.', ' ')
        if (s.isEmpty() || s == "..") s = fallback.take(MAX_NAME_INPUT)
        val dot = s.lastIndexOf('.')
        val ext = if (dot > 0 && s.length - dot <= 6) s.substring(dot) else ""
        val budget = max.coerceAtLeast(0)
        val stemSource = s.removeSuffix(ext)
        val stemBudget = budget - ext.toByteArray(Charsets.UTF_8).size
        val stemWithExtension = utf8Prefix(stemSource, stemBudget.coerceAtLeast(0)).trim()
        if (ext.isNotEmpty() && stemWithExtension.isNotEmpty()) return stemWithExtension + ext
        // An extension alone would create a hidden/dot-only segment. Small budgets
        // keep the stem instead, and still never split a multibyte character.
        return utf8Prefix(stemSource, budget).trim().ifEmpty {
            utf8Prefix(fallback.take(MAX_NAME_INPUT), budget).trim().trimStart('.', ' ')
        }
    }

    /** One pass over code points; never split a UTF-16 surrogate pair. */
    private fun utf8Prefix(value: String, budget: Int): String {
        var end = 0
        var bytes = 0
        while (end < value.length) {
            val codePoint = value.codePointAt(end)
            val size = when {
                codePoint <= 0x7f || codePoint in 0xd800..0xdfff -> 1
                codePoint <= 0x7ff -> 2
                codePoint <= 0xffff -> 3
                else -> 4
            }
            if (size > budget - bytes) break
            bytes += size
            end += Character.charCount(codePoint)
        }
        return value.substring(0, end)
    }

    /** `Name (2).ext` style collision names. */
    fun withSuffix(name: String, n: Int): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) "${name.substring(0, dot)} ($n)${name.substring(dot)}" else "$name ($n)"
    }

    /** Extracts a filename from a Content-Disposition header, already sanitised; null if absent. */
    fun fromContentDisposition(header: String?): String? {
        if (header == null || header.length > MAX_DISPOSITION_HEADER) return null
        var plain: String? = null
        var start = 0
        var quoted = false
        var escaped = false
        // Scan each parameter once. In particular, missing apostrophes in filename*
        // must not restart a greedy search at every subsequent filename* token.
        for (index in 0..header.length) {
            val ch = header.getOrNull(index)
            if (ch == null || (ch == ';' && !quoted)) {
                val parameter = header.substring(start, index)
                val equals = parameter.indexOf('=')
                if (equals >= 0) {
                    val key = parameter.substring(0, equals).trim()
                    val value = parameter.substring(equals + 1).trim().removeSurrounding("\"")
                    if (key.equals("filename*", ignoreCase = true)) {
                        val firstQuote = value.indexOf('\'')
                        val secondQuote = if (firstQuote >= 0) value.indexOf('\'', firstQuote + 1) else -1
                        if (secondQuote >= 0) {
                            val decoded = runCatching {
                                URLDecoder.decode(value.substring(secondQuote + 1).replace("+", "%2B"), "UTF-8")
                            }.getOrNull()
                            if (!decoded.isNullOrEmpty()) return sanitize(decoded)
                        }
                    } else if (plain == null && key.equals("filename", ignoreCase = true) && value.isNotEmpty()) {
                        plain = value
                    }
                }
                start = index + 1
            }
            if (escaped) escaped = false
            else if (ch == '\\' && quoted) escaped = true
            else if (ch == '"') quoted = !quoted
        }
        return plain?.let { sanitize(it) }
    }

    class Sniffed(val extension: String, val mimeType: String)

    /** Identifies audio by magic bytes, so HTML error pages, ZIPs and DRM blobs are rejected. */
    fun sniff(file: File): Sniffed? {
        val b = ByteArray(64)
        val n = try {
            file.inputStream().use { it.read(b) }
        } catch (_: IOException) {
            return null
        }
        if (n < 12) return null
        fun at(i: Int, s: String) = s.indices.all { b[i + it] == s[it].code.toByte() }
        val b0 = b[0].toInt() and 0xFF
        val b1 = b[1].toInt() and 0xFF
        return when {
            at(0, "ID3") -> Sniffed("mp3", "audio/mpeg")
            at(4, "ftyp") -> Sniffed(if (at(8, "M4B ")) "m4b" else "m4a", "audio/mp4")
            at(0, "OggS") -> {
                val opus = (0 until n - 8).any { at(it, "OpusHead") }
                Sniffed(if (opus) "opus" else "ogg", "audio/ogg")
            }
            at(0, "fLaC") -> Sniffed("flac", "audio/flac")
            at(0, "RIFF") && at(8, "WAVE") -> Sniffed("wav", "audio/wav")
            b0 == 0xFF && (b1 and 0xF6) == 0xF0 -> Sniffed("aac", "audio/aac")
            b0 == 0xFF && (b1 and 0xE0) == 0xE0 && (b1 and 0x06) != 0 -> Sniffed("mp3", "audio/mpeg")
            else -> null
        }
    }

    fun mimeForExtension(ext: String): String = when (ext.lowercase()) {
        "mp3" -> "audio/mpeg"
        "m4b", "m4a" -> "audio/mp4"
        "aac" -> "audio/aac"
        "ogg", "oga", "opus" -> "audio/ogg"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        else -> "application/octet-stream"
    }
}
