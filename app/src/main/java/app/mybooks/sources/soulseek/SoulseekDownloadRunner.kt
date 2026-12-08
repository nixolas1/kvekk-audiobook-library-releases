package app.mybooks.sources.soulseek

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

data class SoulseekStagedResult(
    val relativePath: String,
    val displayName: String,
    val expectedBytes: Long,
)

interface SoulseekDownloadEngine {
    suspend fun downloadOffer(
        offerId: String,
        stagingDir: File,
        onStatus: (String, String?) -> Unit,
        onProgress: (Long, Long) -> Unit,
    ): List<SoulseekStagedResult>
}

/**
 * Downloads all tracks of a cached [SoulseekOffer] sequentially into [stagingDir],
 * supporting both per-file resume (`.part`) and multi-file skip-completed resume (`.audio`).
 */
class SoulseekDownloadRunner(
    private val account: SoulseekAccount,
    private val client: SoulseekClient,
    private val offerStore: SoulseekOfferStore,
) : SoulseekDownloadEngine {

    override suspend fun downloadOffer(
        offerId: String,
        stagingDir: File,
        onStatus: (String, String?) -> Unit,
        onProgress: (Long, Long) -> Unit,
    ): List<SoulseekStagedResult> {
        offerStore.awaitLoaded()
        val offer = offerStore.get(offerId)
            ?: throw SoulseekException("This Soulseek offer is no longer cached. Search again to download.")
        val credentials = account.credentials()
            ?: throw SoulseekAuthException("Sign in to Soulseek in Sources before downloading.")
        if (offer.files.isEmpty()) {
            throw SoulseekException("This Soulseek offer contains no audio files.")
        }
        if (!stagingDir.exists()) stagingDir.mkdirs()

        val totalExpectedBytes = offer.files.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        var completedBytes = 0L
        val results = ArrayList<SoulseekStagedResult>(offer.files.size)

        for ((index, remoteFile) in offer.files.withIndex()) {
            currentCoroutineContext().ensureActive()
            val doneName = "track-%04d.audio".format(Locale.US, index)
            val partName = "track-%04d.part".format(Locale.US, index)
            val doneFile = File(stagingDir, doneName)
            val partFile = File(stagingDir, partName)

            if (doneFile.isFile && (remoteFile.sizeBytes <= 0L || doneFile.length() == remoteFile.sizeBytes)) {
                val len = doneFile.length()
                completedBytes += len
                onProgress(completedBytes, maxOf(totalExpectedBytes, completedBytes))
                results += SoulseekStagedResult(
                    relativePath = doneName,
                    displayName = remoteFile.fileName,
                    expectedBytes = len,
                )
                continue
            }

            val multi = offer.files.size > 1
            val fileCounter = "${index + 1} of ${offer.files.size}"
            val streamingDetail = if (multi) "Downloading $fileCounter" else "Downloading from ${offer.username}"
            var streamingReported = false

            onStatus("downloading", if (multi) "Connecting to ${offer.username} ($fileCounter)" else "Connecting to ${offer.username}")

            val baseCompleted = completedBytes
            client.downloadFile(
                credentials = credentials,
                username = offer.username,
                remotePath = remoteFile.remotePath,
                expectedSize = remoteFile.sizeBytes,
                partFile = partFile,
                onStatus = { detail ->
                    val suffix = if (multi) " ($fileCounter)" else ""
                    onStatus("downloading", "$detail$suffix")
                },
                onProgress = { fileDone, fileTotal ->
                    if (!streamingReported && fileDone > 0L) {
                        streamingReported = true
                        onStatus("downloading", streamingDetail)
                    }
                    val aggregateDone = baseCompleted + fileDone
                    val aggregateTotal = maxOf(totalExpectedBytes, baseCompleted + fileTotal)
                    onProgress(aggregateDone, aggregateTotal)
                },
            )

            moveFileAtomic(partFile, doneFile)
            val actualBytes = doneFile.length()
            completedBytes += actualBytes
            onProgress(completedBytes, maxOf(totalExpectedBytes, completedBytes))

            results += SoulseekStagedResult(
                relativePath = doneName,
                displayName = remoteFile.fileName,
                expectedBytes = actualBytes,
            )
        }

        return results
    }

    private fun moveFileAtomic(source: File, destination: File) {
        try {
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            try {
                Files.move(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                if (destination.exists()) destination.delete()
                check(source.renameTo(destination)) { "Could not finalize staged Soulseek audio file." }
            }
        }
    }
}
