package app.mybooks.downloads

import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** HTTPS transport plus AAXC/AAX conversion. Source authentication stays behind the resolver. */
internal class ProtectedAudioEngine(
    private val secrets: SecretStore,
    private val http: HttpDownloader,
    private val resolve: suspend (String) -> ProtectedAudioInput,
    private val convert: suspend (File, File, String, String, (AudioPreparationProgress) -> Unit) -> Unit,
    private val spaceReserve: Long = 64L * 1024 * 1024,
    private val validUrl: (String) -> Boolean = { UrlRules.httpsUrl(it) != null },
    /** Classic AAX: (encrypted, output, activationBytes, onProgress). Null means AAX is unsupported. */
    private val convertAax: (suspend (File, File, String, (AudioPreparationProgress) -> Unit) -> Unit)? = null,
) : AudibleDecryptEngine {
    override suspend fun download(
        id: String, locator: String, title: String, directory: File,
        onStatus: (String, String?) -> Unit, onProgress: (Long, Long) -> Unit,
        onPreparation: (AudioPreparationProgress) -> Unit,
    ): StagedFile {
        val key = secretKey(id)
        val part = File(directory, "protected.part")
        val encrypted = File(directory, "protected.aaxc")
        val output = File(directory, "decrypted.m4b")
        directory.mkdirs()
        val cached = secrets.read(key)?.let { raw ->
            try {
                JSONObject(raw).let {
                    ProtectedAudioInput(it.getString("url"), it.getString("key"), it.getString("iv"), it.optString("activation").ifEmpty { null })
                }
            }
            catch (_: Exception) { null }
        }
        val input = cached ?: run {
            // A new license may describe a different encrypted representation: never reuse its predecessor's bytes.
            part.delete(); File(part.path + ".meta").delete(); encrypted.delete(); output.delete()
            onStatus(TransferStates.RESOLVING, "Getting your audiobook download")
            val resolved = try { resolve(locator) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { throw TransferFailure(e.message ?: "The source could not prepare this download.") }
            checkInput(resolved)
            secrets.write(key, JSONObject().put("url", resolved.url).put("key", resolved.keyHex).put("iv", resolved.ivHex)
                .apply { resolved.activationBytes?.let { put("activation", it) } }.toString())
            resolved
        }
        checkInput(input)
        if (!encrypted.isFile) {
            onStatus(TransferStates.DOWNLOADING, null)
            try { http.download(input.url, part, title, onProgress) }
            catch (e: TransferFailure) {
                if (e.httpStatus == 401 || e.httpStatus == 403) {
                    forget(id); part.delete(); File(part.path + ".meta").delete()
                    throw TransferFailure("The audiobook download link expired. Tap Resume to get a fresh link.")
                }
                if (e.invalidContent || (!e.retryable && part.length() >= 8 && !looksLikeMp4(part))) {
                    // A web page or other non-audio answer: this license/URL is useless, so Resume must ask for a new one.
                    forget(id); part.delete(); File(part.path + ".meta").delete()
                }
                throw e
            }
            if (!looksLikeMp4(part)) {
                // An error page or login redirect, not audio: drop it and the license so Resume starts fresh.
                forget(id); part.delete(); File(part.path + ".meta").delete()
                throw TransferFailure("The download did not return audio data. Tap Resume to try again.")
            }
            Files.move(part.toPath(), encrypted.toPath(), StandardCopyOption.REPLACE_EXISTING)
            File(part.path + ".meta").delete()
        }
        if (directory.usableSpace < encrypted.length() + spaceReserve) {
            throw TransferFailure("Free more storage to prepare this audiobook, then tap Resume. The downloaded data is kept.")
        }
        onStatus(TransferStates.PROCESSING, "Preparing playable M4B audio")
        try {
            val activation = input.activationBytes
            if (activation != null) {
                val aax = convertAax ?: throw TransferFailure("Audible AAX conversion is not available.")
                aax(encrypted, output, activation, onPreparation)
            } else {
                convert(encrypted, output, input.keyHex, input.ivHex, onPreparation)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: AudibleConversionException) { throw TransferFailure(e.message ?: "Audio conversion failed.") }
        if (!output.isFile || output.length() == 0L) throw TransferFailure("Audio conversion produced no playable file.")
        return StagedFile(output.name, FileNames.sanitize(title).take(170) + ".m4b", "audio/mp4", output.length())
    }

    /** Existing legacy work must resume its own representation, never switch acquisition backend mid-file. */
    override fun hasPending(id: String, directory: File): Boolean = secrets.read(secretKey(id)) != null ||
        directory.listFiles()?.any { file ->
            file.name in setOf("protected.part", "protected.part.meta", "protected.aaxc", "decrypted.m4b") ||
                file.name.startsWith("decrypted.m4b.") && file.name.endsWith(".part")
        } == true

    override fun forget(id: String) = secrets.delete(secretKey(id))

    private fun checkInput(input: ProtectedAudioInput) {
        val activation = input.activationBytes
        val keyed = if (activation == null) input.keyHex.matches(HEX_16) && input.ivHex.matches(HEX_16)
        else activation.matches(HEX_4) && input.keyHex.isEmpty() && input.ivHex.isEmpty()
        if (!validUrl(input.url) || !keyed) throw TransferFailure("The source returned an invalid audio download or key.")
    }

    /** Every MP4-family container (M4B, AAX, AAXC) starts with a size field followed by `ftyp`. */
    private fun looksLikeMp4(file: File): Boolean {
        if (!file.isFile) return false
        val head = ByteArray(8)
        val n = file.inputStream().use { it.read(head) }
        return n == 8 && String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp"
    }

    private fun secretKey(id: String) = "transfer.aaxc.$id"
    companion object {
        private val HEX_16 = Regex("[a-fA-F0-9]{32}")
        private val HEX_4 = Regex("[a-fA-F0-9]{8}")
    }
}
