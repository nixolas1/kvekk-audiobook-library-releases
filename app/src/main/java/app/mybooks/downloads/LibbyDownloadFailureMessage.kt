package app.mybooks.downloads

import app.mybooks.sources.libby.LibbyDownloadFailure

/** Only source-owned stage names are safe for the durable queue; raw transport errors may contain signed URLs. */
internal fun libbyDownloadFailureMessage(failure: Exception): String {
    if (failure is LibbyDownloadFailure && failure.authorizationDenied) return "Libby needs help authorizing this download."
    if (failure is LibbyDownloadFailure && failure.incompletePart != null && failure.partCount != null &&
        failure.partCount in 1..10_000 && failure.incompletePart in 1..failure.partCount) {
        return "Libby audio part ${failure.incompletePart} of ${failure.partCount} was incomplete. Tap resume to try again."
    }
    val safeStages = setOf("refreshing the loan", "loan authorization", "opening the loan player",
        "reading chapter metadata", "authorizing audio files", "saving audio files")
    return if (failure is LibbyDownloadFailure && failure.stage in safeStages) failure.message!!
    else "Libby could not download this loan. Check the connection and loan in Libby, then resume."
}

internal fun libbyDownloadTransferFailure(failure: Exception) = TransferFailure(libbyDownloadFailureMessage(failure),
    errorCode = if (failure is LibbyDownloadFailure && failure.authorizationDenied) TransferErrorCode.LIBBY_AUTHORIZATION_DENIED else null)
