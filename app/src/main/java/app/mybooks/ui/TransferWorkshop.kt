package app.mybooks.ui

import app.mybooks.downloads.AudioPreparationStep
import app.mybooks.downloads.TransferJob
import app.mybooks.downloads.TransferStates

/** The illustration follows the current operation, never an elapsed-time animation. */
internal fun TransferJob.bookWorkStage(): BookWorkStage? = when (state) {
    TransferStates.RESOLVING -> BookWorkStage.PREPARING
    TransferStates.DOWNLOADING -> BookWorkStage.DOWNLOADING
    TransferStates.PROCESSING -> when (preparationStep) {
        AudioPreparationStep.JOINING.name -> BookWorkStage.JOINING
        AudioPreparationStep.CONVERTING.name -> BookWorkStage.CONVERTING
        AudioPreparationStep.VERIFYING.name -> BookWorkStage.VERIFYING
        else -> BookWorkStage.PREPARING
    }
    TransferStates.PUBLISHING -> BookWorkStage.SAVING
    else -> null
}

internal fun TransferJob.bookWorkLabel(): String = when (bookWorkStage()) {
    BookWorkStage.PREPARING -> if (state == TransferStates.RESOLVING) "Preparing download" else "Preparing audio"
    BookWorkStage.DOWNLOADING -> "Downloading"
    BookWorkStage.JOINING -> "Joining audio parts"
    BookWorkStage.CONVERTING -> "Converting audio"
    BookWorkStage.VERIFYING -> "Checking audio"
    BookWorkStage.SAVING -> "Saving to your library"
    null -> transferLabel(state)
}

internal fun TransferJob.measuredWorkProgress(): Float? = progress.takeIf { progressKnown }?.coerceIn(0f, 1f)
