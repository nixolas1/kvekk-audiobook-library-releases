package app.mybooks

import android.content.Context
import app.mybooks.downloads.AudibleAudioConverter
import app.mybooks.downloads.AudibleDecryptEngine
import app.mybooks.downloads.HttpDownloader
import app.mybooks.downloads.ProtectedAudioEngine
import app.mybooks.downloads.ProtectedAudioInput
import app.mybooks.sources.auth.AndroidSecretStore

internal object DistributionChannel {
    const val isPlayDistribution: Boolean = false
    const val supportsInAppUpdates: Boolean = false
    const val allowsAudibleDecrypt: Boolean = true
    const val supportsCast: Boolean = false

    fun audiobookBayLogoRes(): Int? = R.drawable.source_logo_audiobookbay

    fun initializeUpdater(context: Context) = Unit

    fun createAudibleDecryptEngine(
        context: Context,
        resolver: suspend (String) -> ProtectedAudioInput,
    ): AudibleDecryptEngine {
        val converter = AudibleAudioConverter()
        return ProtectedAudioEngine(
            AndroidSecretStore(context.applicationContext),
            HttpDownloader(),
            resolver,
            { input, output, key, iv, progress -> converter.convert(input, output, key, iv, progress) },
            convertAax = converter::convertAax,
        )
    }
}
