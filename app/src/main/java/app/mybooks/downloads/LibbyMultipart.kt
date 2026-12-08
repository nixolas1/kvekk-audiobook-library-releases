package app.mybooks.downloads

import app.mybooks.playback.RawChapter
import app.mybooks.sources.libby.LibbyAudio
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Keeps original playable parts in spine order. No joining, encoding or full audio decode. */
internal object LibbyMultipart {
    suspend fun stage(audio: LibbyAudio, directory: File, duration: suspend (File) -> Long): List<StagedFile> {
        if (audio.parts.isEmpty()) throw TransferFailure("Libby returned no audio parts.")
        var start = 0L
        return audio.parts.mapIndexed { index, part ->
            currentCoroutineContext().ensureActive()
            val type = FileNames.sniff(part) ?: throw TransferFailure("A Libby audio part is unreadable.")
            if (!part.isFile || part.length() <= 0) throw TransferFailure("A Libby audio part is missing.")
            val ms = audio.durationsMs.getOrNull(index)?.takeIf { it > 0 } ?: duration(part)
            if (ms <= 0) throw TransferFailure("A Libby audio part has no playable duration.")
            val end = Math.addExact(start, ms)
            val active = audio.chapters.filter { it.startMs < start }.maxByOrNull { it.startMs }
            val entries = audio.chapters.filter { it.startMs >= start && it.startMs < end }
            val chapters = (if (entries.none { it.startMs == start } && active != null) listOf(active.copy(startMs = start)) + entries else entries)
                .distinctBy { it.startMs }.sortedBy { it.startMs }.map { RawChapter(it.title, it.startMs - start, null) }
            val name = "Part %04d.%s".format(index + 1, type.extension)
            val target = File(directory, name)
            val pending = File(directory, "$name.pending")
            try {
                Files.copy(part.toPath(), pending.toPath(), StandardCopyOption.REPLACE_EXISTING)
                if (pending.length() != part.length()) throw TransferFailure("A Libby audio part was incomplete.")
                Files.move(pending.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally { pending.delete() }
            start = end
            StagedFile(name, name, type.mimeType, target.length(), ms, chapters)
        }
    }
}
