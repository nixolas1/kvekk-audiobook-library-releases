package app.mybooks.support

/** Fixed public project links. */
internal object SupportLinks {
    const val PUBLIC_SUPPORT_URL = "https://github.com/nixolas1/kvekk-audiobook-library-releases"
    const val PLAY_PRIVACY_URL = "https://kvekk.no/play-privacy/"
    const val PLAY_SUPPORT_URL = PLAY_PRIVACY_URL + "#contact"
    fun helpUrl(isPlay: Boolean = app.mybooks.DistributionChannel.isPlayDistribution): String =
        if (isPlay) PLAY_SUPPORT_URL else PROJECT_URL + "/issues"
    const val PROJECT_URL = PUBLIC_SUPPORT_URL
    const val NOTICES_URL = PROJECT_URL + "/blob/main/OPEN_SOURCE_NOTICES.txt"
    const val SOURCES_URL = PUBLIC_SUPPORT_URL + "/tree/main/marketplace"
    const val SOURCE_REQUEST_LABEL = "source-request"
    const val SOURCE_REQUESTS_URL = PUBLIC_SUPPORT_URL + "/issues?q=is%3Aissue+label%3A" + SOURCE_REQUEST_LABEL
    const val LOOT_TABLE_URL = "https://github.com/Feanaroo/loot-table"
}
