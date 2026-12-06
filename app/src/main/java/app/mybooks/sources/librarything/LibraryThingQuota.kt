package app.mybooks.sources.librarything

import java.io.File
import java.io.RandomAccessFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable data class LibraryThingQuotaState(val dispatched: List<Long> = emptyList())
data class LibraryThingQuotaReservation(val allowed: Boolean, val state: LibraryThingQuotaState, val retryAt: Long = 0)
fun reserveLibraryThingAttempt(state: LibraryThingQuotaState, now: Long): LibraryThingQuotaReservation {
    val last = state.dispatched.maxOrNull()
    val recent = state.dispatched.filter { it > now - DAY }
    val retryAt = maxOf(if (last != null) last + 1_000L else 0L, if (recent.size >= 25) recent.minOrNull()!! + DAY else 0L)
    if (now < retryAt) return LibraryThingQuotaReservation(false, state, retryAt)
    return LibraryThingQuotaReservation(true, LibraryThingQuotaState((recent + now).takeLast(25)))
}
private const val DAY = 24 * 60 * 60_000L

/** One persisted, cross-instance/cross-process reservation before every dispatched attempt. Failures count. */
class LibraryThingQuota(private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    fun reserve(): LibraryThingQuotaReservation = synchronized(PROCESS_LOCK) {
        file.parentFile?.mkdirs()
        RandomAccessFile(File(file.parentFile, file.name + ".lock"), "rw").channel.use { channel ->
            channel.lock().use {
                val old = if (!file.exists()) LibraryThingQuotaState() else runCatching { Json.decodeFromString<LibraryThingQuotaState>(file.readText()) }
                    .getOrElse { return@synchronized LibraryThingQuotaReservation(false, LibraryThingQuotaState(), Long.MAX_VALUE) }
                val result = reserveLibraryThingAttempt(old, now())
                if (result.allowed) {
                    val pending = File(file.parentFile, file.name + ".pending")
                    pending.outputStream().use { stream -> stream.write(Json.encodeToString(result.state).toByteArray()); stream.flush(); (stream as java.io.FileOutputStream).fd.sync() }
                    check(pending.renameTo(file)) { "Could not reserve a recommendation request." }
                }
                result
            }
        }
    }
    companion object { private val PROCESS_LOCK = Any() }
}

/** Canonical ISBN-13 identity, including validated ISBN-10 response normalization. */
fun canonicalIsbn(value: String): String? {
    val isbn = value.replace("-", "").replace(" ", "").uppercase()
    if (isbn.length == 13 && (isbn.startsWith("978") || isbn.startsWith("979")) && isbn.all { it in '0'..'9' }) {
        val sum = isbn.take(12).mapIndexed { index, c -> (c - '0') * if (index % 2 == 0) 1 else 3 }.sum()
        if ((10 - sum % 10) % 10 == isbn.last() - '0') return isbn
    }
    if (isbn.length == 10 && isbn.take(9).all { it in '0'..'9' } && (isbn.last() in '0'..'9' || isbn.last() == 'X')) {
        val sum = isbn.mapIndexed { index, c -> (10 - index) * if (c == 'X') 10 else c - '0' }.sum()
        if (sum % 11 != 0) return null
        val head = "978" + isbn.take(9)
        val checksum = (10 - head.mapIndexed { index, c -> (c - '0') * if (index % 2 == 0) 1 else 3 }.sum() % 10) % 10
        return head + checksum
    }
    return null
}
