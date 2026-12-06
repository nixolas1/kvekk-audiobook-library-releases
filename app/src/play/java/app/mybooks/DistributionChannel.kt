package app.mybooks

import android.content.Context
import app.mybooks.downloads.AudibleDecryptEngine
import app.mybooks.downloads.ProtectedAudioInput

internal object DistributionChannel {
    const val isPlayDistribution: Boolean = true
    const val supportsInAppUpdates: Boolean = false
    const val allowsAudibleDecrypt: Boolean = false

    fun audiobookBayLogoRes(): Int? = null

    fun initializeUpdater(context: Context) = Unit

    fun createAudibleDecryptEngine(
        context: Context,
        resolver: suspend (String) -> ProtectedAudioInput,
    ): AudibleDecryptEngine? = null
}
