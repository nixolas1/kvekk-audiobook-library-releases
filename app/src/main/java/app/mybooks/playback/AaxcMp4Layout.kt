package app.mybooks.playback

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSourceException
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The sample table of one Audible AAXC file: ISO BMFF with AAC packets that are AES-128-CBC encrypted per sample
 * (FFmpeg `aax_filter`: whole 16-byte blocks of each sample use the file key and the file IV, which restarts for every
 * sample; the trailing bytes of a sample stay plain). Offsets are absolute file positions in ascending order.
 */
internal class AaxcLayout(
    val fileLength: Long,
    val sampleOffsets: LongArray,
    val sampleSizes: IntArray,
    val durationMs: Long,
    val chapters: List<RawChapter>,
    /** Sample-entry type as stored (`aavd`, `mp4a` or `aaxc`) and the absolute offset of its four type bytes. */
    val sampleEntryType: String,
    val sampleEntryTypeOffset: Long,
) {
    val sampleCount: Int get() = sampleSizes.size

    /** Index of the sample containing [position], or -1 when the byte is ordinary container data. */
    fun sampleIndexAt(position: Long): Int {
        var low = 0
        var high = sampleOffsets.size - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val offset = sampleOffsets[mid]
            if (position < offset) high = mid - 1
            else if (position >= offset + sampleSizes[mid]) low = mid + 1
            else return mid
        }
        return -1
    }

    /** Start of the first sample after [position], or [Long.MAX_VALUE] when none follows. */
    fun nextSampleOffset(position: Long): Long {
        var low = 0
        var high = sampleOffsets.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (sampleOffsets[mid] <= position) low = mid + 1 else high = mid
        }
        return if (low < sampleOffsets.size) sampleOffsets[low] else Long.MAX_VALUE
    }
}

/** Minimal MP4 box reader for the one layout the in-place player supports; anything else raises [IOException]. */
internal object AaxcMp4 {
    private const val MAX_FTYP_BYTES = 64L * 1024
    private const val MAX_MOOV_BYTES = 128L * 1024 * 1024
    private const val MAX_SAMPLES = 20_000_000L
    private val AUDIO_ENTRIES = setOf("aavd", "mp4a", "aaxc")

    fun parse(file: File): AaxcLayout {
        RandomAccessFile(file, "r").use { raf ->
            val fileLength = raf.length()
            val head = ByteArray(16)
            var position = 0L
            var seenFtyp = false
            var hasAaxcBrand = false
            var moovPos = -1L
            var moovSize = 0L
            while (position + 8 <= fileLength) {
                raf.seek(position)
                raf.readFully(head, 0, 8)
                var size = u32(head, 0)
                var header = 8L
                if (size == 1L) {
                    if (position + 16 > fileLength) throw IOException("Truncated MP4 box")
                    raf.readFully(head, 8, 8)
                    size = u64(head, 8)
                    header = 16
                } else if (size == 0L) size = fileLength - position
                val type = text(head, 4, 4)
                if (size < header || size > fileLength - position) throw IOException("Invalid MP4 box")
                if (type == "ftyp") {
                    val payload = size - header
                    if (payload < 8 || payload > MAX_FTYP_BYTES) throw IOException("Invalid MP4 file type box")
                    val ftyp = ByteArray(payload.toInt())
                    raf.seek(position + header)
                    raf.readFully(ftyp)
                    seenFtyp = true
                    hasAaxcBrand = hasAaxcBrand || ftypHasBrand(ftyp, "aaxc")
                    if (!hasAaxcBrand) throw IOException("Not an AAXC container")
                } else if (type == "moov") {
                    if (size - header > MAX_MOOV_BYTES) throw IOException("MP4 metadata too large")
                    if (moovPos < 0L) {
                        moovPos = position + header
                        moovSize = size - header
                    }
                }
                if (seenFtyp && hasAaxcBrand && moovPos >= 0L) break
                position += size
            }
            if (!hasAaxcBrand) throw IOException("Not an AAXC container")
            if (moovPos < 0L) throw IOException("No MP4 metadata")
            val moov = ByteArray(moovSize.toInt())
            raf.seek(moovPos)
            raf.readFully(moov)
            return parseMoov(moov, moovPos, fileLength)
        }
    }

    private fun ftypHasBrand(ftyp: ByteArray, brand: String): Boolean {
        if (text(ftyp, 0, 4) == brand) return true
        var i = 8
        while (i + 4 <= ftyp.size) {
            if (text(ftyp, i, 4) == brand) return true
            i += 4
        }
        return false
    }

    private class Track(val offsets: LongArray, val sizes: IntArray, val durationMs: Long, val entryType: String, val entryTypeOffset: Long)

    private fun parseMoov(moov: ByteArray, moovOffset: Long, fileLength: Long): AaxcLayout {
        var movieDurationMs = 0L
        var chapters = emptyList<RawChapter>()
        var audioTrackCount = 0
        var track: Track? = null
        moov.forEach(0, moov.size) { type, payload, end ->
            when (type) {
                "mvhd" -> movieDurationMs = durationMs(moov, payload, end)
                "trak" -> parseTrak(moov, payload, end, moovOffset, fileLength)?.let {
                    audioTrackCount++
                    track = it
                }
                "udta" -> moov.forEach(payload, end) { inner, p, e -> if (inner == "chpl") chapters = parseChpl(moov, p, e) }
            }
        }
        val parsed = track ?: throw IOException("No audio track")
        if (audioTrackCount != 1) throw IOException("Unsupported track layout")
        return AaxcLayout(fileLength, parsed.offsets, parsed.sizes, movieDurationMs.takeIf { it > 0 } ?: parsed.durationMs,
            chapters, parsed.entryType, parsed.entryTypeOffset)
    }

    private fun parseTrak(moov: ByteArray, start: Int, end: Int, moovOffset: Long, fileLength: Long): Track? {
        var mediaDurationMs = 0L
        var handler: String? = null
        var stbl: Pair<Int, Int>? = null
        moov.forEach(start, end) { type, payload, trakEnd ->
            if (type != "mdia") return@forEach
            moov.forEach(payload, trakEnd) { media, p, e ->
                when (media) {
                    "mdhd" -> mediaDurationMs = durationMs(moov, p, e)
                    "hdlr" -> if (e - p >= 12) handler = text(moov, p + 8, 4)
                    "minf" -> moov.forEach(p, e) { minf, mp, me -> if (minf == "stbl") stbl = mp to me }
                }
            }
        }
        if (handler != "soun") return null
        val (stblStart, stblEnd) = stbl ?: throw IOException("No sample table")
        var sizes: IntArray? = null
        var chunkOffsets: LongArray? = null
        var stsc: IntArray? = null
        var entryType: String? = null
        var entryTypeOffset = -1L
        moov.forEach(stblStart, stblEnd) { type, p, e ->
            when (type) {
                "stsd" -> {
                    if (e - p < 16 || u32(moov, p + 4) != 1L) throw IOException("Unsupported sample description count")
                    entryType = text(moov, p + 12, 4)
                    entryTypeOffset = moovOffset + p + 12
                }
                "stsz" -> sizes = parseStsz(moov, p, e, fileLength)
                "stz2" -> sizes = parseStz2(moov, p, e, fileLength)
                "stsc" -> stsc = parseStsc(moov, p, e)
                "stco" -> chunkOffsets = parseChunkOffsets(moov, p, e, long = false)
                "co64" -> chunkOffsets = parseChunkOffsets(moov, p, e, long = true)
            }
        }
        val type = entryType ?: throw IOException("No sample entry")
        if (type !in AUDIO_ENTRIES) throw IOException("Unsupported sample entry")
        val sampleSizes = sizes ?: throw IOException("No sample sizes")
        val chunks = chunkOffsets ?: throw IOException("No chunk offsets")
        val runs = stsc ?: throw IOException("No sample-to-chunk table")
        return Track(sampleOffsets(sampleSizes, chunks, runs, fileLength), sampleSizes, mediaDurationMs, type, entryTypeOffset)
    }

    /** Expands the chunk table into absolute sample offsets; only ascending, non-overlapping layouts are supported. */
    private fun sampleOffsets(sizes: IntArray, chunks: LongArray, runs: IntArray, fileLength: Long): LongArray {
        val count = sizes.size
        val offsets = LongArray(count)
        if (chunks.isEmpty() || runs.isEmpty()) throw IOException("Empty sample table")
        if (runs[0] != 1) throw IOException("Invalid sample-to-chunk table")
        var previousFirstChunk = 0
        for (i in runs.indices step 3) {
            val firstChunk = runs[i]
            val perChunk = runs[i + 1]
            if (firstChunk <= previousFirstChunk || firstChunk > chunks.size || perChunk <= 0 || runs[i + 2] != 1) {
                throw IOException("Invalid sample-to-chunk table")
            }
            previousFirstChunk = firstChunk
        }
        var run = 0
        var sample = 0
        var previousEnd = -1L
        for (chunk in chunks.indices) {
            while (run + 1 < runs.size / 3 && runs[(run + 1) * 3].toLong() <= chunk + 1L) run++
            var offset = chunks[chunk]
            if (offset < 0 || offset < previousEnd) throw IOException("Samples are not in file order")
            val perChunk = runs[run * 3 + 1]
            if (perChunk < 0) throw IOException("Invalid sample-to-chunk table")
            repeat(perChunk) {
                if (sample >= count || sizes[sample] <= 0 || offset > fileLength || sizes[sample].toLong() > fileLength - offset) throw IOException("Sample count mismatch")
                offsets[sample] = offset
                offset += sizes[sample]
                sample++
            }
            previousEnd = offset
        }
        if (sample != count || previousEnd > fileLength) throw IOException("Sample count mismatch")
        return offsets
    }

    private fun parseStsz(data: ByteArray, p: Int, end: Int, fileLength: Long): IntArray {
        if (end - p < 12) throw IOException("Truncated sample size table")
        val fixed = u32(data, p + 4)
        val count = u32(data, p + 8)
        requireCount(count, if (fixed == 0L) end - (p + 12) else 0, if (fixed == 0L) 4 else 0, fileLength)
        if (fixed != 0L) {
            if (fixed > Int.MAX_VALUE || count > fileLength / fixed) throw IOException("Sample sizes exceed file length")
            return IntArray(count.toInt()) { fixed.toInt() }
        }
        return IntArray(count.toInt()) {
            val size = u32(data, p + 12 + it * 4)
            if (size <= 0L || size > Int.MAX_VALUE) throw IOException("Invalid sample size")
            size.toInt()
        }
    }

    private fun parseStz2(data: ByteArray, p: Int, end: Int, fileLength: Long): IntArray {
        if (end - p < 12) throw IOException("Truncated sample size table")
        val fieldBits = data[p + 7].toInt() and 0xFF
        if (fieldBits !in setOf(4, 8, 16)) throw IOException("Unsupported sample size field")
        val count = u32(data, p + 8)
        val bytesPerSample = when (fieldBits) { 4 -> 0; 8 -> 1; else -> 2 }
        if (fieldBits == 4 && (count + 1) / 2 > end - (p + 12)) throw IOException("Truncated compact sample size table")
        requireCount(count, end - (p + 12), bytesPerSample, fileLength)
        return IntArray(count.toInt()) { i ->
            when (fieldBits) {
                4 -> (data[p + 12 + i / 2].toInt() shr (if (i % 2 == 0) 4 else 0)) and 0xF
                8 -> data[p + 12 + i].toInt() and 0xFF
                else -> ((data[p + 12 + i * 2].toInt() and 0xFF) shl 8) or (data[p + 13 + i * 2].toInt() and 0xFF)
            }
        }
    }

    private fun requireCount(count: Long, available: Int, perSample: Int, fileLength: Long) {
        if (count <= 0 || count > MAX_SAMPLES || count > fileLength || (perSample > 0 && count * perSample > available)) throw IOException("Invalid sample count")
    }

    /** first_chunk / samples_per_chunk / sample_description_index triples. */
    private fun parseStsc(data: ByteArray, p: Int, end: Int): IntArray {
        if (end - p < 8) throw IOException("Truncated sample-to-chunk table")
        val count = u32(data, p + 4)
        if (count <= 0 || count > 1_000_000 || count * 12 > end - (p + 8)) throw IOException("Invalid sample-to-chunk table")
        return IntArray(count.toInt() * 3) { u32(data, p + 8 + it * 4).toInt() }
    }

    private fun parseChunkOffsets(data: ByteArray, p: Int, end: Int, long: Boolean): LongArray {
        if (end - p < 8) throw IOException("Truncated chunk offset table")
        val count = u32(data, p + 4)
        val width = if (long) 8 else 4
        if (count <= 0 || count > MAX_SAMPLES || count * width > end - (p + 8)) throw IOException("Invalid chunk offset table")
        return LongArray(count.toInt()) { if (long) u64(data, p + 8 + it * 8) else u32(data, p + 8 + it * 4) }
    }

    /** `mvhd`/`mdhd`: version 0 keeps 32-bit fields, version 1 64-bit ones. */
    private fun durationMs(data: ByteArray, p: Int, end: Int): Long {
        val version = data[p].toInt() and 0xFF
        val wide = version == 1
        val scaleAt = if (wide) 20 else 12
        val durationAt = if (wide) 24 else 16
        if (end - p < durationAt + (if (wide) 8 else 4)) return 0L
        val scale = u32(data, p + scaleAt)
        val duration = if (wide) u64(data, p + durationAt) else u32(data, p + durationAt)
        if (scale <= 0 || duration <= 0 || duration == -1L) return 0L
        if (duration > Long.MAX_VALUE / 1000) return 0L
        return duration * 1000 / scale
    }

    /** Nero chapter list as FFmpeg writes it: 100 ns starts, one-byte title lengths. */
    private fun parseChpl(data: ByteArray, p: Int, end: Int): List<RawChapter> {
        if (end - p < 5) return emptyList()
        var i = p + 4 + (if (data[p].toInt() != 0) 4 else 0)
        if (i >= end) return emptyList()
        val count = data[i++].toInt() and 0xFF
        val starts = ArrayList<Long>(count)
        val titles = ArrayList<String>(count)
        for (k in 0 until count) {
            if (i + 9 > end) break
            val start = u64(data, i) / 10_000
            val length = data[i + 8].toInt() and 0xFF
            i += 9
            if (i + length > end) break
            starts += start
            titles += String(data, i, length, Charsets.UTF_8)
            i += length
        }
        val chapters = ArrayList<RawChapter>(starts.size)
        for (k in starts.indices) {
            if (k > 0 && starts[k] <= starts[k - 1]) continue
            chapters += RawChapter(titles[k], starts[k], starts.getOrNull(k + 1)?.takeIf { k + 1 < starts.size })
            if (chapters.size >= ChapterBuilder.MAX_CHAPTERS_PER_FILE) break
        }
        return chapters
    }

    /** Visits the direct children of the container spanning `[start, end)`. */
    private inline fun ByteArray.forEach(start: Int, end: Int, visitor: (type: String, payload: Int, boxEnd: Int) -> Unit) {
        var pos = start
        while (pos + 8 <= end) {
            var size = u32(this, pos)
            var header = 8
            if (size == 1L) {
                if (pos + 16 > end) throw IOException("Truncated MP4 box")
                size = u64(this, pos + 8)
                header = 16
            } else if (size == 0L) size = (end - pos).toLong()
            if (size < header || size > (end - pos).toLong()) throw IOException("Invalid MP4 box")
            val boxEnd = pos + size.toInt()
            visitor(text(this, pos + 4, 4), pos + header, boxEnd.toInt())
            pos = boxEnd.toInt()
        }
    }

    private fun u32(data: ByteArray, at: Int): Long {
        if (at < 0 || at + 4 > data.size) throw IOException("Truncated MP4 box")
        return ((data[at].toLong() and 0xFF) shl 24) or ((data[at + 1].toLong() and 0xFF) shl 16) or
            ((data[at + 2].toLong() and 0xFF) shl 8) or (data[at + 3].toLong() and 0xFF)
    }

    private fun u64(data: ByteArray, at: Int): Long {
        if (at < 0 || at + 8 > data.size) throw IOException("Truncated MP4 box")
        return (u32(data, at) shl 32) or u32(data, at + 4)
    }

    private fun text(data: ByteArray, at: Int, length: Int): String {
        if (at < 0 || at + length > data.size) throw IOException("Truncated MP4 box")
        return String(data, at, length, Charsets.ISO_8859_1)
    }
}

/** Key material for in-place playback. Exists only in memory: never logged, persisted or put into a URI. */
internal class EncryptedAudioSource(val file: File, val key: ByteArray, val iv: ByteArray, val layout: AaxcLayout) {
    init { require(key.size == 16 && iv.size == 16) { "Invalid Audible decryption parameters" } }
    override fun toString() = "EncryptedAudioSource(redacted)"
}

/**
 * Presents an AAXC file as its decrypted self. Any [open] position is served by locating the covering sample with a
 * binary search and decrypting only the 16-byte blocks the read touches, so seeking is exact and cheap.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class AaxcDecryptingReader(source: EncryptedAudioSource) : Closeable {
    private val layout = source.layout
    private val key = source.key
    private val iv = source.iv
    private val file = RandomAccessFile(source.file, "r")
    private val cipher = Cipher.getInstance("AES/CBC/NoPadding")
    private var cipherText = ByteArray(0)
    private var plainText = ByteArray(0)
    private var position = 0L
    private var remaining = 0L
    /** Audible-branded sample entries read as plain AAC to standard extractors; same four bytes, same length. */
    private val entryPatch = if (source.layout.sampleEntryType == "mp4a") null
        else source.layout.sampleEntryTypeOffset to "mp4a".toByteArray(Charsets.ISO_8859_1)

    val length: Long get() = layout.fileLength

    /** [length] is [C.LENGTH_UNSET] or a byte count; returns the number of bytes this read will produce. */
    @Throws(IOException::class)
    fun open(position: Long, length: Long): Long {
        if (position < 0 || position > layout.fileLength) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        this.position = position
        remaining = if (length == C.LENGTH_UNSET.toLong()) layout.fileLength - position else minOf(length, layout.fileLength - position)
        return remaining
    }

    @Throws(IOException::class)
    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (offset < 0 || length < 0 || offset > buffer.size - length) throw IndexOutOfBoundsException()
        if (length == 0) return 0
        if (remaining <= 0L) return C.RESULT_END_OF_INPUT
        val from = position
        var produced = 0
        while (produced < length && remaining > 0L) {
            val at = position
            val limit = minOf((length - produced).toLong(), remaining)
            val sample = layout.sampleIndexAt(at)
            val count = if (sample < 0) {
                // Container bytes between or around samples are stored plain.
                val plain = minOf(limit, layout.nextSampleOffset(at) - at).toInt()
                readRaw(at, buffer, offset + produced, plain)
                plain
            } else {
                val sampleEnd = layout.sampleOffsets[sample] + layout.sampleSizes[sample]
                decryptSample(sample, at, minOf(limit, sampleEnd - at).toInt(), buffer, offset + produced)
            }
            position += count
            remaining -= count
            produced += count
        }
        if (entryPatch != null) {
            val (patchAt, type) = entryPatch
            val start = maxOf(from, patchAt)
            val end = minOf(from + produced, patchAt + type.size)
            if (start < end) System.arraycopy(type, (start - patchAt).toInt(), buffer, offset + (start - from).toInt(), (end - start).toInt())
        }
        return produced
    }

    /**
     * Serves [count] bytes of sample [sample] from absolute [from] and returns [count]. Blocks are aligned to the sample
     * start; a block that is not the first one chains to the previous ciphertext block, exactly as CBC would after
     * decrypting everything before it, so only the needed blocks are ever read.
     */
    @Throws(IOException::class)
    private fun decryptSample(sample: Int, from: Long, count: Int, out: ByteArray, outOffset: Int): Int {
        val start = layout.sampleOffsets[sample]
        val encryptedEnd = start + (layout.sampleSizes[sample].toLong() / 16) * 16
        val plainBytes = minOf(count.toLong(), (encryptedEnd - from).coerceAtLeast(0L)).toInt()
        if (plainBytes > 0) {
            val relative = from - start
            val blockStart = start + (relative / 16) * 16
            val blockEnd = minOf(encryptedEnd, start + ((relative + plainBytes + 15) / 16) * 16)
            val chained = blockStart > start
            val readFrom = if (chained) blockStart - 16 else start
            val read = (blockEnd - readFrom).toInt()
            if (cipherText.size < read) { cipherText = ByteArray(read); plainText = ByteArray(read) }
            readRaw(readFrom, cipherText, 0, read)
            val payload = if (chained) 16 else 0
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"),
                if (chained) IvParameterSpec(cipherText, 0, 16) else IvParameterSpec(iv))
            cipher.doFinal(cipherText, payload, read - payload, plainText, payload)
            System.arraycopy(plainText, payload + (from - blockStart).toInt(), out, outOffset, plainBytes)
        }
        if (plainBytes < count) readRaw(from + plainBytes, out, outOffset + plainBytes, count - plainBytes)
        return count
    }

    @Throws(IOException::class)
    private fun readRaw(at: Long, out: ByteArray, offset: Int, count: Int) {
        if (count <= 0) return
        file.seek(at)
        file.readFully(out, offset, count)
    }

    override fun close() { file.close() }
}
