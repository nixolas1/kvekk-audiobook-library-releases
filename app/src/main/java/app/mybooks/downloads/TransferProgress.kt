package app.mybooks.downloads

import kotlin.math.ceil

internal enum class AudioPreparationStep(val label: String) {
    JOINING("Joining audio parts"),
    CONVERTING("Preparing audio"),
    VERIFYING("Checking audio"),
}

/** Media time within one pass, never elapsed wall time or downloaded bytes. */
internal data class AudioPreparationProgress(
    val step: AudioPreparationStep,
    val processedMs: Long,
    val durationMs: Long,
)

/** A short rolling rate window. The first observation is a baseline, including on resume. */
internal class RemainingTimeEstimator(private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private data class Sample(val time: Long, val done: Long)
    private val samples = ArrayDeque<Sample>()

    fun reset() = samples.clear()

    fun update(done: Long, total: Long): Long? {
        val now = clockMs()
        if (samples.lastOrNull()?.let { done < it.done || now < it.time } == true) reset()
        samples.addLast(Sample(now, done))
        while (samples.size > 2 && samples.elementAt(1).time <= now - 15_000) samples.removeFirst()
        // Bound memory even for a downloader calling back many times per millisecond.
        if (samples.size > 2 && samples.last().time - samples.elementAt(samples.size - 2).time < 250) {
            val latest = samples.removeLast()
            samples.removeLast()
            samples.addLast(latest)
        }
        val first = samples.first()
        val elapsed = now - first.time
        val advanced = done - first.done
        if (total <= 0 || done >= total || elapsed < 2_000 || advanced <= 0) return null
        return ceil((total - done).toDouble() / advanced * elapsed / 1000).toLong().coerceAtLeast(1)
    }
}

/** HTTP file-list resolution and connection setup have no measured transfer progress. */
internal fun TransferJob.isStartingTransfer(): Boolean = kind == TransferKind.HTTP_SET && downloadedBytes == 0L &&
    state in setOf(TransferStates.QUEUED, TransferStates.RESOLVING, TransferStates.DOWNLOADING)

/** Shared card/notification timing. Audible totals require measured rates for every future phase. */
internal fun TransferJob.progressSummary(): String? {
    if (isStartingTransfer()) return null
    if (state != TransferStates.DOWNLOADING && state != TransferStates.PROCESSING && state != TransferStates.PUBLISHING) return null
    val percent = if (progressKnown) "${(progress * 100).toInt().coerceIn(0, 100)}%" else null
    fun duration(seconds: Long): String = when {
            seconds < 60 -> "${((seconds + 4) / 5) * 5} sec"
            seconds < 3600 -> "${(seconds + 59) / 60} min"
            else -> "${((seconds + 59) / 60) / 60} hr ${((seconds + 59) / 60) % 60} min"
        }
    val remaining = estimatedRemainingSeconds?.let { seconds ->
        "About ${duration(seconds)} left"
    } ?: if (progressKnown && progress >= 1f) "Finishing this step…" else "Estimating time…"
    val scopedRemaining = remaining.replace(" left", if (state == TransferStates.PUBLISHING) " left copying; verification follows" else " left in this step")
    val timing = if (kind == TransferKind.AAXC) {
        estimatedTotalRemainingSeconds?.let { "About ${duration(it)} total remaining" }
            ?: if (estimatedRemainingSeconds == null && !(progressKnown && progress >= 1f))
                "Total time: estimating…"
            else "Total time: estimating… · $scopedRemaining"
    } else if (kind == TransferKind.LIBBY) scopedRemaining else remaining
    return listOfNotNull(percent, timing).joinToString(" · ")
}

/** Four milestones, rather than an invented time-weighted percentage. */
internal fun TransferJob.pipelineStep(): Int? = if (kind !in setOf(TransferKind.AAXC, TransferKind.LIBBY)) null else when (state) {
    TransferStates.READY -> 4
    TransferStates.PUBLISHING -> 4
    TransferStates.PROCESSING -> if (preparationStep == AudioPreparationStep.VERIFYING.name) 3 else 2
    else -> 1
}

internal fun TransferJob.pipelineStepLabel(): String? = pipelineStep()?.let { step ->
    val label = when (step) {
        1 -> "Download"
        2 -> if (kind == TransferKind.LIBBY) detail ?: "Prepare audio" else "Prepare audio"
        3 -> "Check audio"
        else -> "Save to library"
    }
    "$step/4 · $label"
}

internal val TransferJob.pipelineProgress: Float
    get() = if (state == TransferStates.READY) 1f else pipelineStep()?.let {
        // Saving includes read-back verification and library attachment after copying finishes.
        val stepFraction = if (it == 4) progress.coerceAtMost(.95f) else progress
        ((it - 1 + if (progressKnown) stepFraction else 0f) / 4f).coerceIn(0f, .99f)
    } ?: progress

internal fun TransferJob.backgroundPreparationNote(): String? =
    if (kind == TransferKind.AAXC && state == TransferStates.PROCESSING)
        "Audio preparation continues in the background. Follow progress in the notification."
    else null
