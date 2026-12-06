package app.mybooks.ui

import app.mybooks.downloads.TransferStates

internal fun transferLabel(state: String): String = when (state) {
    TransferStates.WAITING_LIBBY -> "Ready to prepare with Libby"
    TransferStates.QUEUED -> "Waiting to download"
    TransferStates.RESOLVING -> "Finding audio files"
    TransferStates.SELECTING_FILES -> "Choose files to download"
    TransferStates.DOWNLOADING -> "Downloading"
    TransferStates.PROCESSING -> "Preparing audio"
    TransferStates.PUBLISHING -> "Saving audio to your folder"
    TransferStates.READY -> "Ready to play"
    TransferStates.PAUSED -> "Paused"
    TransferStates.NEEDS_STORAGE -> "Choose a writable audio folder in Profile"
    TransferStates.FAILED -> "Download failed"
    TransferStates.CANCELLED -> "Cancelled"
    else -> "Preparing download"
}
