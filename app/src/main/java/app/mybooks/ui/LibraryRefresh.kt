package app.mybooks.ui

import app.mybooks.data.FolderRootImportResult
import app.mybooks.data.FolderRootPreview
import kotlinx.coroutines.CancellationException

/** Keep independent refresh sources useful when another source is unavailable. */
internal suspend fun refreshLibrarySteps(steps: List<Pair<String, suspend () -> String>>): List<String> =
    steps.map { (name, refresh) ->
        try { refresh() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { "$name: ${error.message ?: "Could not refresh. Try again."}" }
    }

/** Use the same preview and atomic duplicate check as the reviewed folder importer. */
internal suspend fun scanLibraryFolder(
    preview: suspend () -> FolderRootPreview,
    confirm: suspend (FolderRootPreview, Set<String>) -> FolderRootImportResult,
): String {
    val found = preview()
    val result = confirm(found, found.books.filter { it.eligible }.mapTo(mutableSetOf()) { it.key })
    return result.summary + if (found.skipped > 0) " ${found.skipped} folders or files could not be scanned." else ""
}
