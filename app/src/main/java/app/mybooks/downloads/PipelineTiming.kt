package app.mybooks.downloads

import org.json.JSONObject
import java.io.File
import kotlin.math.ceil

/** Local measurements, in seconds per encrypted input byte. No assumed conversion speed. */
internal class PipelineTiming(private val file: File) {
    private val rates = mutableMapOf<Int, Double>()

    init {
        runCatching {
            val json = JSONObject(file.readText())
            for (step in 2..4) json.optDouble(step.toString()).takeIf { it.isFinite() && it > 0 }
                ?.let { rates[step] = it }
        }
    }

    @Synchronized
    fun record(step: Int, bytes: Long, elapsedMs: Long) {
        if (step !in 2..4 || bytes <= 0 || elapsedMs <= 0) return
        val measured = elapsedMs / 1000.0 / bytes
        rates[step] = rates[step]?.let { it * .5 + measured * .5 } ?: measured
    }

    /** A missing future phase invalidates the total; never return a download-only total. */
    @Synchronized
    fun remaining(step: Int, bytes: Long, currentSeconds: Long?, elapsedMs: Long): Long? {
        if (bytes <= 0) return null
        val current = if (step == 4) {
            rates[4]?.let { (it * bytes - elapsedMs / 1000.0).coerceAtLeast(1.0) } ?: return null
        } else currentSeconds?.toDouble() ?: return null
        var seconds = current
        for (future in (step + 1)..4) seconds += (rates[future] ?: return null) * bytes
        return ceil(seconds).toLong().coerceAtLeast(1)
    }

    @Synchronized
    fun save() {
        runCatching {
            file.parentFile?.mkdirs()
            val json = JSONObject()
            rates.forEach { (step, rate) -> json.put(step.toString(), rate) }
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(json.toString())
            java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }
    }
}
