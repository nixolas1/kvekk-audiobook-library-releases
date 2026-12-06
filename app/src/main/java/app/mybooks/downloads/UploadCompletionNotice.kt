package app.mybooks.downloads

internal data class UploadCompletionNotice(val title: String, val message: String, val confirmed: Boolean = false)

/** A transfer reaching a terminal state does not by itself confirm server acceptance or indexing. */
internal fun uploadCompletionNotice(state: String, receiptStatus: String?, indexed: Boolean, error: String?): UploadCompletionNotice = when {
    receiptStatus == "accepted" -> if (indexed)
        UploadCompletionNotice("On Audiobookshelf", "The server confirmed this book. Open the app to view it.", true)
    else UploadCompletionNotice("Sent to Audiobookshelf", "Audiobookshelf adds it after its next scan. Open the app to view the library.", true)
    receiptStatus == "uncertain" -> UploadCompletionNotice("Upload unconfirmed", "Audiobookshelf didn't confirm the upload. Check the server before sending again.")
    receiptStatus == "blocked-duplicate" -> UploadCompletionNotice("Upload blocked", "A possible matching book is already on the server. Open the app to check it.")
    state == TransferStates.READY -> UploadCompletionNotice("Upload unconfirmed", "The server did not confirm the upload. Check the server before sending again.")
    state == TransferStates.CANCELLED -> UploadCompletionNotice("Upload cancelled", "Open the app to review the upload.")
    state == TransferStates.PAUSED -> UploadCompletionNotice("Upload paused", error ?: "Open the app to resume.")
    else -> UploadCompletionNotice("Upload failed", error ?: "The server did not confirm the upload. Open the app to review it.")
}
