package app.mybooks.downloads

import android.media.MediaMetadataRetriever
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.Level
import com.arthenica.ffmpegkit.LogRedirectionStrategy
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import app.mybooks.media.NativeAudio
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Safe to show to users: never contains the key, IV, input path or FFmpeg command. */
internal class AudibleConversionException(message: String) : Exception(message)

/**
 * Remuxes an Audible AAXC (or classic AAX, via activation bytes) file (AES-128-CBC encrypted AAC packets) into an ordinary M4B without
 * re-encoding. FFmpeg's mov demuxer decrypts each packet when given `-audible_key`/`-audible_iv`.
 * The result is decoded end-to-end before it is published, so a wrong key never yields a file.
 */
internal class AudibleAudioConverter {
    suspend fun convert(
        input: File,
        output: File,
        keyHex: String,
        ivHex: String,
        onProgress: (AudioPreparationProgress) -> Unit = {},
    ) {
        if (!HEX_16.matches(keyHex) || !HEX_16.matches(ivHex)) {
            throw AudibleConversionException("Invalid Audible decryption parameters")
        }
        convertWith(input, output, arrayOf("-audible_key", keyHex, "-audible_iv", ivHex), onProgress)
    }

    /** Classic AAX: the 4-byte account activation bytes (8 hex digits) decrypt the file. */
    suspend fun convertAax(
        input: File,
        output: File,
        activationBytes: String,
        onProgress: (AudioPreparationProgress) -> Unit = {},
    ) {
        if (!HEX_4.matches(activationBytes)) throw AudibleConversionException("Invalid Audible decryption parameters")
        convertWith(input, output, arrayOf("-activation_bytes", activationBytes), onProgress)
    }

    private suspend fun convertWith(input: File, output: File, decryptArgs: Array<String>, onProgress: (AudioPreparationProgress) -> Unit) {
        if (!input.isFile || input.length() == 0L) throw AudibleConversionException("Audible source file is missing or empty")
        if (input.canonicalFile == output.canonicalFile) throw AudibleConversionException("Output must differ from input")
        output.absoluteFile.parentFile?.mkdirs()
        val partial = File(output.absoluteFile.parentFile, "${output.name}.${UUID.randomUUID()}.part")
        try {
            NativeAudio.lock.withLock {
                withContext(Dispatchers.IO) {
                    configureQuietGlobals()
                    try {
                        val durationMs = probeDurationMs(input, decryptArgs)
                        onProgress(AudioPreparationProgress(AudioPreparationStep.CONVERTING, 0, durationMs))
                        remux(input, partial, decryptArgs) { timeMs ->
                            onProgress(AudioPreparationProgress(AudioPreparationStep.CONVERTING, timeMs, durationMs))
                        }
                        // Probe the actual output again if the encrypted container could not report duration.
                        val outputDurationMs = durationMs.takeIf { it > 0 } ?: probeDurationMs(partial)
                        onProgress(AudioPreparationProgress(AudioPreparationStep.VERIFYING, 0, outputDurationMs))
                        verifyDecodable(partial) { timeMs ->
                            onProgress(AudioPreparationProgress(AudioPreparationStep.VERIFYING, timeMs, outputDurationMs))
                        }
                    } finally {
                        // Sessions retain the full command line, which contains the key or activation bytes.
                        FFmpegKitConfig.clearSessions()
                    }
                    if (!partial.renameTo(output)) {
                        partial.copyTo(output, overwrite = true)
                        partial.delete()
                    }
                }
            }
        } finally {
            withContext(NonCancellable) { partial.delete() }
        }
    }

    private fun configureQuietGlobals() {
        FFmpegKitConfig.setLogLevel(Level.AV_LOG_QUIET)
        FFmpegKitConfig.setLogRedirectionStrategy(LogRedirectionStrategy.NEVER_PRINT_LOGS)
        FFmpegKitConfig.enableLogCallback(null)
        FFmpegKitConfig.enableStatisticsCallback(null)
    }

    private suspend fun remux(input: File, partial: File, decryptArgs: Array<String>, onProgress: (Long) -> Unit) {
        val args = arrayOf("-hide_banner", "-nostdin", "-loglevel", "quiet", "-y") + decryptArgs + arrayOf(
            "-protocol_whitelist", "file",
            "-i", input.absolutePath,
            "-map", "0:a:0", "-map_metadata", "0", "-map_chapters", "0",
            "-c:a", "copy", "-vn", "-sn", "-dn",
            "-movflags", "+faststart", "-f", "ipod",
            partial.absolutePath,
        )
        val session = run(args) { stats -> onProgress(stats.time.toLong().coerceAtLeast(0)) }
        if (!ReturnCode.isSuccess(session.returnCode) || !partial.isFile || partial.length() == 0L) {
            throw AudibleConversionException("Audible conversion failed; the decryption key or activation bytes may be wrong, or the file damaged")
        }
    }

    /** Decodes every packet of the output; AES-CBC with a wrong key yields garbage AAC that fails here. */
    private suspend fun verifyDecodable(file: File, onProgress: (Long) -> Unit) {
        val args = arrayOf(
            "-hide_banner", "-nostdin", "-loglevel", "quiet", "-xerror", "-err_detect", "explode",
            "-protocol_whitelist", "file", "-i", file.absolutePath, "-map", "0:a:0", "-f", "null", "-",
        )
        val session = run(args) { stats -> onProgress(stats.time.toLong().coerceAtLeast(0)) }
        if (!ReturnCode.isSuccess(session.returnCode)) {
            throw AudibleConversionException("Converted audio is not decodable; the decryption key may be wrong")
        }
        val durationMs = MediaMetadataRetriever().run {
            try {
                setDataSource(file.absolutePath)
                extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } catch (_: Exception) {
                0L
            } finally {
                release()
            }
        }
        // Android's platform metadata extractor rejects some valid remuxed AAX containers.
        // The complete decode above is the integrity check; FFprobe supplies duration when
        // that extractor cannot. Media3 has its own MP4 extractor for actual playback.
        val probedDurationMs = if (durationMs > 0L) durationMs else {
            probeDurationMs(file)
        }
        if (probedDurationMs <= 0L) throw AudibleConversionException("Converted audio has no playable duration")
    }

    private fun probeDurationMs(file: File, decryptArgs: Array<String> = emptyArray()): Long {
        // AAX may require activation bytes even to read its header. Keep these probe sessions
        // under the same quiet logging / session cleanup as the conversion itself.
        val session = FFprobeKit.executeWithArguments(arrayOf("-v", "quiet") + decryptArgs + arrayOf(
            "-protocol_whitelist", "file", "-i", file.absolutePath, "-show_entries", "format=duration", "-of", "default=noprint_wrappers=1:nokey=1",
        ))
        if (!ReturnCode.isSuccess(session.returnCode)) return 0L
        return session.output?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
            ?.times(1000)?.toLong() ?: 0L
    }

    private suspend fun run(args: Array<String>, onStats: (com.arthenica.ffmpegkit.Statistics) -> Unit): FFmpegSession {
        val done = CompletableDeferred<FFmpegSession>()
        val session = FFmpegKit.executeWithArgumentsAsync(args, { done.complete(it) }, { }, { onStats(it) })
        val result = try { done.await() } catch (e: CancellationException) {
            session.cancel()
            // Do not release the global lock or delete its file until native code has stopped writing.
            withContext(NonCancellable) { done.await() }
            throw e
        }
        if (ReturnCode.isCancel(result.returnCode)) throw CancellationException("Conversion cancelled")
        return result
    }

    private companion object {
        val HEX_16 = Regex("^[0-9a-fA-F]{32}$")
        val HEX_4 = Regex("^[0-9a-fA-F]{8}$")
    }
}
