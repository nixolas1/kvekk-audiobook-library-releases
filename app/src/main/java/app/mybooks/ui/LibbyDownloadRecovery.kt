package app.mybooks.ui

import app.mybooks.data.Book
import app.mybooks.downloads.LibbyReference
import app.mybooks.downloads.LibbyDownloadMethod
import app.mybooks.downloads.TransferJob
import app.mybooks.downloads.TransferKind
import app.mybooks.downloads.TransferStates
import app.mybooks.sources.libby.LibbyLoan
import app.mybooks.sources.libby.LibbyLibrary

/** A card identifies the loan, never the public library route. Missing verified scope means no guessed link. */
internal fun libbyDownloadRecoveryUrl(reference: String, books: List<Book>, loanLibraryKey: String? = null): String? {
    val (_, titleId) = LibbyReference.decode(reference) ?: return null
    if (!titleId.matches(Regex("[0-9]+"))) return null
    val persistedKeys = books.filter { it.sourceId == "no.deichman.libby" && it.acquisitionUri == reference }
        .mapNotNull { book ->
            val parts = book.sourceBookId?.split(':') ?: return@mapNotNull null
            parts.takeIf { it.size == 2 && it[1] == titleId }?.first()
        }.filter { LibbyLibrary.KEY.matches(it) }.distinct()
    val key = loanLibraryKey?.takeIf { LibbyLibrary.KEY.matches(it) } ?: persistedKeys.singleOrNull() ?: return null
    val url = "https://libbyapp.com/library/$key/everything/page-1/$titleId"
    return url.takeIf(::isOfficialLibbyDestination)
}

/** A click cannot authorize a different phase or a job changed while its loan refresh was in flight. */
internal fun isLiveLibbyWebRecovery(
    requested: TransferJob,
    current: TransferJob?,
): Boolean = current != null && requested.id == current.id && requested.source == current.source &&
    requested.kind == TransferKind.LIBBY && current.kind == requested.kind &&
    requested.libbyDownloadMethod == LibbyDownloadMethod.WEB && current.libbyDownloadMethod == requested.libbyDownloadMethod &&
    requested.needsLibbyWebPreparation && current.needsLibbyWebPreparation && current.state == requested.state &&
    current.state in setOf(TransferStates.WAITING_LIBBY, TransferStates.FAILED, TransferStates.PAUSED) &&
    LibbyReference.decode(current.source) != null

internal sealed interface LibbyWebRecoveryDecision {
    data object Ignore : LibbyWebRecoveryDecision
    data object RefreshLoans : LibbyWebRecoveryDecision
    data class Open(val loan: LibbyLoan) : LibbyWebRecoveryDecision
}

/** Fresh exact-card/title loan scope supersedes any persisted recovery URL. */
internal fun libbyWebRecoveryDecision(
    requested: TransferJob,
    current: TransferJob?,
    loans: List<LibbyLoan>,
    nowMs: Long = System.currentTimeMillis(),
): LibbyWebRecoveryDecision {
    if (!isLiveLibbyWebRecovery(requested, current)) return LibbyWebRecoveryDecision.Ignore
    val reference = checkNotNull(LibbyReference.decode(requested.source))
    val loan = loans.singleOrNull { it.cardId == reference.first && it.id == reference.second }
        ?.takeIf { it.dueAtEpochMs == null || it.dueAtEpochMs > nowMs }
        ?.takeIf { libbyDownloadRecoveryUrl(requested.source, emptyList(), it.libraryKey) != null }
        ?: return LibbyWebRecoveryDecision.RefreshLoans
    return LibbyWebRecoveryDecision.Open(loan)
}
