package app.mybooks.sources.audible

/** Durable per-download choice. Bare locators retain the existing settings default. */
data class AudibleAudioChoice(val asin: String, val enhanced: Boolean? = null) {
    val recordingLocator: String get() = "audible:$asin"
    val locator: String get() = recordingLocator + when (enhanced) {
        true -> ".enhanced"
        false -> ".portable"
        null -> ""
    }
    companion object {
        fun parse(locator: String): AudibleAudioChoice? {
            val match = Regex("audible:([A-Z0-9]{10})(?:\\.(enhanced|portable))?").matchEntire(locator) ?: return null
            return AudibleAudioChoice(match.groupValues[1], when (match.groupValues[2]) {
                "enhanced" -> true
                "portable" -> false
                else -> null
            })
        }
        fun sameRecording(first: String, second: String): Boolean {
            val a = parse(first) ?: return false
            return a.asin == parse(second)?.asin
        }
    }
}
