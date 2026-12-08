package app.mybooks.downloads

import app.mybooks.media.NativeAudio
import app.mybooks.sources.libby.LibbyChapter
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.FFprobeSession
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** No URLs or account credentials are stored in durable jobs. */
internal object LibbyReference {
    fun encode(card: String, loan: String): String = "libby:" + listOf(card, loan).joinToString(":") { URLEncoder.encode(it, "UTF-8") }
    fun decode(value: String): Pair<String, String>? = runCatching {
        val pieces = value.split(':')
        require(pieces.size == 3 && pieces[0] == "libby" && value.length <= 2048)
        val ids = pieces.drop(1).map { URLDecoder.decode(it, "UTF-8") }
        require(ids.all { it.isNotBlank() && it.length <= 500 && it.none(Char::isISOControl) })
        ids[0] to ids[1]
    }.getOrNull()
}

/** Joins ordered audio into a chaptered M4B, preserving compatible MP3 payloads and decoding before publishing. */
internal class LibbyAudioConverter {
    suspend fun convert(parts: List<File>, chapters: List<LibbyChapter>, title: String, author: String, output: File,
        onProgress: (AudioPreparationProgress) -> Unit = {}) {
        if (parts.isEmpty() || parts.any { !it.isFile || it.length() == 0L }) throw TransferFailure("Libby returned missing audio parts. Resume to try again.")
        val dir = output.absoluteFile.parentFile!!
        dir.mkdirs()
        val playlist = File(dir, "libby-concat.txt")
        val metadata = File(dir, "libby-metadata.txt")
        val partial = File(dir, "libby-output.part")
        try {
            NativeAudio.lock.withLock {
                try {
                    val probes = probePartsInOrder(parts, ::probe)
                    val durations = probes.map { it.first }
                    if (durations.any { it <= 0 }) throw TransferFailure("A Libby audio part has no playable duration.")
                    val duration = durations.sum()
                    if (duration <= 0) throw TransferFailure("Libby audio has no playable duration.")
                    playlist.writeText(parts.joinToString("\n") { "file '${it.canonicalPath.replace("'", "'\\''")}'" })
                    metadata.writeText(metadata(title, author, chapters.map { it.title to it.startMs }, duration))
                    val inputs = arrayOf("-hide_banner", "-nostdin", "-loglevel", "quiet", "-y", "-f", "concat", "-safe", "0", "-protocol_whitelist", "file", "-i", playlist.path,
                        "-f", "ffmetadata", "-protocol_whitelist", "file", "-i", metadata.path, "-map", "0:a:0", "-map_metadata", "1", "-map_chapters", "1")
                    val profiles = probes.map { it.second }
                    val compatible = profiles.first() != null && profiles.all { it == profiles.first() }
                    val copied = if (compatible) {
                        try {
                            // Offline files are seekable: keep the MP4 index at the end instead of
                            // rewriting the entire book for progressive network playback.
                            // The ipod muxer rejects MP3; ISO MP4 carries it without re-encoding.
                            runPass(inputs + arrayOf("-c:a", "copy", "-vn", "-f", "mp4", partial.path), AudioPreparationStep.JOINING, duration, onProgress)
                            validate(partial, duration, onProgress)
                            true
                        } catch (e: TransferFailure) {
                            if (app.mybooks.BuildConfig.DEBUG) android.util.Log.d("LibbyPreparation", "copyRejected=${e.message}")
                            partial.delete()
                            false
                        }
                    } else false
                    if (!copied) {
                        runPass(inputs + arrayOf("-c:a", "aac", "-q:a", "2", "-vn", "-f", "ipod", partial.path), AudioPreparationStep.CONVERTING, duration, onProgress)
                        validate(partial, duration, onProgress)
                    }
                    currentCoroutineContext().ensureActive()
                    Files.move(partial.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING)
                } finally { FFmpegKitConfig.clearSessions() }
            }
        } finally {
            playlist.delete(); metadata.delete(); partial.delete()
        }
    }

    internal data class Mp3Profile(val sampleRate: Int, val channels: Int)

    /** One native probe supplies both duration and stream compatibility. */
    private suspend fun probe(file: File): Pair<Long, Mp3Profile?> {
        val session = runProbe(arrayOf("-v", "quiet", "-protocol_whitelist", "file", "-i", file.path,
            "-show_entries", "format=duration:stream=codec_type,codec_name,sample_rate,channels:stream_disposition=attached_pic", "-of", "json"))
        if (!ReturnCode.isSuccess(session.returnCode)) throw TransferFailure("A Libby audio part could not be read.")
        val json = session.output.orEmpty()
        val duration = JSONObject(json).optJSONObject("format")?.optString("duration")?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it > 0 }?.times(1000)?.toLong() ?: 0L
        return duration to parseMp3Profile(json)
    }

    private suspend fun validate(file: File, expectedDuration: Long, onProgress: (AudioPreparationProgress) -> Unit) {
        // Full decode remains mandatory for either path; container metadata alone is insufficient.
        runPass(arrayOf("-hide_banner", "-nostdin", "-loglevel", "quiet", "-xerror", "-err_detect", "explode", "-protocol_whitelist", "file", "-i", file.path,
            "-map", "0:a:0", "-f", "null", "-"), AudioPreparationStep.VERIFYING, expectedDuration, onProgress)
        val actual = durationMs(file)
        if (actual <= 0 || kotlin.math.abs(actual - expectedDuration) > maxOf(1000L, expectedDuration / 1000) ||
            FileNames.sniff(file)?.mimeType != "audio/mp4") {
            if (app.mybooks.BuildConfig.DEBUG) android.util.Log.d("LibbyPreparation", "durationExpected=$expectedDuration durationActual=$actual mp4=${FileNames.sniff(file)?.mimeType == "audio/mp4"}")
            throw TransferFailure("The converted Libby audiobook could not be verified.")
        }
    }

    internal suspend fun partDurationMs(file: File): Long = NativeAudio.lock.withLock {
        try { durationMs(file) } finally { FFmpegKitConfig.clearSessions() }
    }

    private suspend fun durationMs(file: File): Long {
        val session = runProbe(arrayOf("-v", "quiet", "-protocol_whitelist", "file", "-i", file.path, "-show_entries", "format=duration", "-of", "default=noprint_wrappers=1:nokey=1"))
        return session.output?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }?.times(1000)?.toLong() ?: 0
    }

    private suspend fun runProbe(args: Array<String>): FFprobeSession {
        currentCoroutineContext().ensureActive()
        val done = CompletableDeferred<FFprobeSession>()
        val session = FFprobeKit.executeWithArgumentsAsync(args, { done.complete(it) }, {})
        val result = try { done.await() } catch (cancelled: CancellationException) {
            session.cancel()
            // The global native lock and temporary files remain owned until the
            // cancelled native operation has actually stopped.
            withContext(NonCancellable) { done.await() }
            throw cancelled
        }
        if (ReturnCode.isCancel(result.returnCode)) throw CancellationException("Libby probing cancelled")
        return result
    }

    private suspend fun runPass(args: Array<String>, step: AudioPreparationStep, durationMs: Long, onProgress: (AudioPreparationProgress) -> Unit) {
        onProgress(AudioPreparationProgress(step, 0, durationMs))
        run(args) { time -> onProgress(AudioPreparationProgress(step, time.coerceIn(0, durationMs), durationMs)) }
        onProgress(AudioPreparationProgress(step, durationMs, durationMs))
    }

    private suspend fun run(args: Array<String>, onTime: (Long) -> Unit = {}) {
        currentCoroutineContext().ensureActive()
        val done = CompletableDeferred<FFmpegSession>()
        val session = FFmpegKit.executeWithArgumentsAsync(args, { done.complete(it) }, {}, { onTime(it.time.toLong().coerceAtLeast(0)) })
        val result = try { done.await() } catch (e: CancellationException) {
            session.cancel()
            withContext(NonCancellable) { done.await() }
            throw e
        }
        if (ReturnCode.isCancel(result.returnCode)) throw CancellationException("Libby conversion cancelled")
        if (!ReturnCode.isSuccess(result.returnCode)) {
            if (app.mybooks.BuildConfig.DEBUG) android.util.Log.d("LibbyPreparation", "nativeFailureCode=${result.returnCode}")
            throw TransferFailure("Libby audio conversion failed. Resume to try again.")
        }
    }

    companion object {
        /** Only independent read-only probes overlap; the caller retains NativeAudio.lock.
         * awaitAll preserves input order and structured cancellation stops active native sessions.
         */
        internal suspend fun <T, R> probePartsInOrder(parts: List<T>, probe: suspend (T) -> R): List<R> = coroutineScope {
            val permits = Semaphore(2)
            parts.map { part -> async { permits.withPermit { probe(part) } } }.awaitAll()
        }

        internal fun parseMp3Profile(json: String): Mp3Profile? = runCatching {
            val streams = JSONObject(json).getJSONArray("streams")
            val entries = (0 until streams.length()).map { streams.getJSONObject(it) }
            val (audioStreams, otherStreams) = entries.partition { it.optString("codec_type") == "audio" }
            // Reject mixed/unknown streams rather than assuming concat compatibility,
            // while allowing embedded cover art (attached_pic) which -map 0:a:0 -vn strips.
            val audio = audioStreams.singleOrNull() ?: return null
            if (audio.optString("codec_name") != "mp3") return null
            val rate = audio.optInt("sample_rate")
            val channels = audio.optInt("channels")
            if (rate <= 0 || channels !in 1..2) return null
            val onlyAttachedArt = otherStreams.all { stream ->
                stream.optString("codec_type") == "video" &&
                    stream.optJSONObject("disposition")?.optInt("attached_pic") == 1
            }
            if (!onlyAttachedArt) return null
            Mp3Profile(rate, channels)
        }.getOrNull()

        internal fun metadata(title: String, author: String, chapters: List<Pair<String, Long>>, duration: Long): String = buildString {
            fun escape(value: String) = value.replace("\\", "\\\\").replace("\n", " ").replace("\r", " ").replace("=", "\\=").replace(";", "\\;").replace("#", "\\#")
            append(";FFMETADATA1\ntitle=${escape(title)}\nartist=${escape(author)}\n")
            val ordered = chapters.filter { it.second >= 0 && it.second < duration }.distinctBy { it.second }.sortedBy { it.second }
            ordered.forEachIndexed { index, chapter ->
                append("[CHAPTER]\nTIMEBASE=1/1000\nSTART=${chapter.second}\nEND=${ordered.getOrNull(index + 1)?.second ?: duration}\ntitle=${escape(chapter.first)}\n")
            }
        }
    }
}
