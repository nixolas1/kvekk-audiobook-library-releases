package app.mybooks.playback

data class CastDevice(val id: String, val name: String, val description: String?)

data class CastUiState(
    /** False on devices without Google Play services or builds without Cast; the cast control is then never shown. */
    val supported: Boolean = false,
    val devices: List<CastDevice> = emptyList(),
    val connecting: Boolean = false,
    val connectedTo: String? = null,
) {
    val visible get() = supported && (devices.isNotEmpty() || connecting || connectedTo != null)
}

/** Cast device discovery and connection for the Now Playing control. All calls must run on the main thread. */
data class CastVolume(val level: Int, val maximum: Int)
