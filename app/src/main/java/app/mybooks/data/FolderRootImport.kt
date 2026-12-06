package app.mybooks.data

import android.net.Uri
import android.provider.DocumentsContract

/** Stable document identity also matches tree-child and file-picker aliases. */
internal fun importedAudioIdentity(value: String): String {
    if (!value.startsWith("content:")) return value
    return runCatching {
        val uri = Uri.parse(value)
        "${uri.authority}:${DocumentsContract.getDocumentId(uri)}"
    }.getOrDefault(value)
}

data class FolderRootCandidate(val key: String, val book: Book, val alreadyInLibrary: Boolean = false,
    val repeatedAudio: Boolean = false) {
    val eligible get() = !alreadyInLibrary && !repeatedAudio
}
data class FolderRootPreview(val folderUri: String, val books: List<FolderRootCandidate>, val visited: Int, val skipped: Int) {
    val available get() = books.count { it.eligible }
    val alreadyPresent get() = books.count { it.alreadyInLibrary }
    val repeated get() = books.count { it.repeatedAudio }
}
data class FolderRootImportResult(val added: Int, val alreadyPresent: Int) {
    val summary get() = "Added $added audiobook${if (added == 1) "" else "s"}." +
        if (alreadyPresent > 0) " $alreadyPresent already in your library or repeated; kept unchanged." else ""
}
internal data class FolderRootImportPlan(val additions: List<Book>, val alreadyPresent: Int)

/** Skip whole overlapping recordings; never turn their remaining chapters into another book. */
internal fun classifyFolderRoot(candidates: List<FolderRootCandidate>, existing: List<Book>): List<FolderRootCandidate> {
    val library = existing.flatMap { it.tracks }.mapTo(mutableSetOf()) { importedAudioIdentity(it.uri) }
    val seen = mutableSetOf<String>()
    return candidates.map { candidate ->
        val identities = candidate.book.tracks.map { importedAudioIdentity(it.uri) }
        val present = identities.any { it in library }
        val repeated = !present && identities.any { it in seen }
        if (!present && !repeated) seen += identities
        candidate.copy(alreadyInLibrary = present, repeatedAudio = repeated)
    }
}
internal fun planFolderRootImport(existing: List<Book>, selected: List<FolderRootCandidate>): FolderRootImportPlan {
    val classified = classifyFolderRoot(selected, existing)
    return FolderRootImportPlan(classified.filter { it.eligible }.map { it.book }, classified.count { !it.eligible })
}
