package app.mybooks.downloads

import java.io.File
import java.io.IOException
import java.net.URLDecoder

/** Name sanitising and audio format detection. Pure; no Android dependencies. */
internal object FileNames {
    val audioExtensions = setOf("mp3", "m4b", "m4a", "aac", "ogg", "oga", "opus", "flac", "wav")
    private val illegal = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")

    fun extension(name: String): String = name.substringAfterLast('.', "").lowercase()

    fun isAudioName(name: String) = extension(name) in audioExtensions

    /** Safe single path segment: no separators, controls or leading dots; at most [max] UTF-8 bytes. */
    fun sanitize(raw: String, fallback: String = "audiobook", max: Int = 120): String {
        var s = raw.replace(illegal, " ").replace(Regex("\\s+"), " ").trim().trimStart('.', ' ').trimEnd('.', ' ')
        if (s.isEmpty() || s == "..") s = fallback
        val dot = s.lastIndexOf('.')
        val ext = if (dot > 0 && s.length - dot <= 6) s.substring(dot) else ""
        var stem = s.removeSuffix(ext)
        while (stem.toByteArray().size + ext.toByteArray().size > max && stem.isNotEmpty()) stem = stem.dropLast(1)
        return (stem.trim().ifEmpty { fallback }) + ext
    }

    /** `Name (2).ext` style collision names. */
    fun withSuffix(name: String, n: Int): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) "${name.substring(0, dot)} ($n)${name.substring(dot)}" else "$name ($n)"
    }

    /** Extracts a filename from a Content-Disposition header, already sanitised; null if absent. */
    fun fromContentDisposition(header: String?): String? {
        if (header == null) return null
        Regex("filename\\*\\s*=\\s*[^']*'[^']*'([^;]+)", RegexOption.IGNORE_CASE).find(header)?.let {
            runCatching { URLDecoder.decode(it.groupValues[1].trim().replace("+", "%2B"), "UTF-8") }
                .getOrNull()?.let { n -> return sanitize(n) }
        }
        Regex("filename\\s*=\\s*\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(header)?.let {
            return sanitize(it.groupValues[1])
        }
        return null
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
