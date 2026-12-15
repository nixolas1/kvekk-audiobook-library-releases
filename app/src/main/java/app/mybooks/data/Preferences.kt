package app.mybooks.data

import android.content.Context
import android.net.Uri
import java.lang.ref.WeakReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Appearance choice. [SYSTEM] follows the phone's light/dark setting. */
enum class ThemeMode(val label: String) { SYSTEM("System"), LIGHT("Light"), DARK("Dark"), BLACK("Black") }

@kotlinx.serialization.Serializable
data class ListeningSettings(
    val folder: String? = null,
    val folderName: String = "No folder selected",
    val autoSleep: Boolean = false,
    val sleepHour: Int = 22,
    val sleepMinutes: Int = 30,
    val shakeSnooze: Boolean = true,
    val sleepSpeed: Float = 0.85f,
    val sleepPitch: Float = 0.95f,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val librarySort: LibrarySort = LibrarySort.ADDED,
    val useTorBox: Boolean = false,
    val torrentChoiceMade: Boolean = false,
    val leftTime: PlayerTime = PlayerTime.CHAPTER_ELAPSED,
    val middleTime: PlayerTime = PlayerTime.BOOK_REMAINING,
    val rightTime: PlayerTime = PlayerTime.CHAPTER_DURATION,
    val remainingAtPlaybackSpeed: Boolean = false,
    val sleepMode: Boolean = false,
    val sleepFadeSeconds: Int = 30,
    val playbackSpeed: Float = 1f,
    val sleepSnoozeSound: Boolean = true,
    val nighttimeBlackTheme: Boolean = false,
    val hideNowPlayingMetadata: Boolean = false,
    val librarySortDescending: Boolean? = null,
    val showUpdateNotice: Boolean = true,
    val autoSleepOnlyWhileCharging: Boolean = false,
    val libbySingleM4b: Boolean = false,
    val libbyDownloadMethod: app.mybooks.downloads.LibbyDownloadMethod = app.mybooks.downloads.LibbyDownloadMethod.NATIVE,
    val playerArtworkGradient: Boolean = true,
    /** Off until the listener opts in; only then does the Library show the Suggestions action and touch the on-device model. */
    val librarySuggestions: Boolean = false,
)
class Preferences(context: Context) {
    private val prefs = (context.applicationContext ?: context).getSharedPreferences("preferences", Context.MODE_PRIVATE)
    private fun safeString(key: String, fallback: String? = null): String? = try {
        prefs.getString(key, fallback)
    } catch (_: ClassCastException) {
        fallback
    }
    private fun safeBoolean(key: String, fallback: Boolean): Boolean = try {
        prefs.getBoolean(key, fallback)
    } catch (_: ClassCastException) {
        fallback
    }
    private fun safeInt(key: String, fallback: Int): Int = try {
        prefs.getInt(key, fallback)
    } catch (_: ClassCastException) {
        fallback
    }
    private fun safeFloat(key: String, fallback: Float): Float = try {
        prefs.getFloat(key, fallback)
    } catch (_: ClassCastException) {
        fallback
    }
    private fun safeContainsBoolean(key: String): Boolean? = if (!prefs.contains(key)) null else try {
        prefs.getBoolean(key, false)
    } catch (_: ClassCastException) {
        null
    }
    private val mutable = MutableStateFlow(ListeningSettings(
        safeString("folder", null), safeString("folderName", null) ?: "No folder selected",
        safeBoolean("autoSleep", false), safeInt("sleepHour", 22), safeInt("sleepMinutes", 30),
        safeBoolean("shakeSnooze", true), safeFloat("sleepSpeed", .85f), safeFloat("sleepPitch", .95f),
        theme = safeString("theme", null)?.let { name -> ThemeMode.entries.firstOrNull { it.name == name } } ?: ThemeMode.SYSTEM,
        librarySort = librarySortFromSaved(safeString("librarySort", null)),
        librarySortDescending = safeContainsBoolean("librarySortDescending"),
        useTorBox = safeBoolean("useTorBox", false),
        torrentChoiceMade = safeBoolean("torrentChoiceMade", false),
        leftTime = readTime("leftTime", PlayerTime.CHAPTER_ELAPSED),
        middleTime = readTime("middleTime", PlayerTime.BOOK_REMAINING),
        rightTime = readTime("rightTime", PlayerTime.CHAPTER_DURATION),
        remainingAtPlaybackSpeed = safeBoolean("remainingAtPlaybackSpeed", false),
        sleepMode = safeBoolean("sleepMode", false),
        sleepFadeSeconds = safeInt("sleepFadeSeconds", 30).coerceIn(0, 300),
        playbackSpeed = safeFloat("playbackSpeed", 1f).takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: 1f,
        sleepSnoozeSound = safeBoolean("sleepSnoozeSound", true),
        nighttimeBlackTheme = safeBoolean("nighttimeBlackTheme", false),
        hideNowPlayingMetadata = safeBoolean("hideNowPlayingMetadata", false),
        showUpdateNotice = safeBoolean("showUpdateNotice", true),
        autoSleepOnlyWhileCharging = safeBoolean("autoSleepOnlyWhileCharging", false),
        libbyDownloadMethod = app.mybooks.downloads.LibbyDownloadMethod.fromSaved(safeString("libbyDownloadMethod", null)),
        libbySingleM4b = safeBoolean("libbySingleM4b", false),
        playerArtworkGradient = safeBoolean("playerArtworkGradient", true),
        librarySuggestions = safeBoolean("librarySuggestions", false)))
    private fun readTime(key: String, fallback: PlayerTime) =
        PlayerTime.entries.firstOrNull { it.name == safeString(key, null) } ?: fallback
    val state = mutable.asStateFlow()
    val destination get() = mutable.value.folder?.let(Uri::parse)
    // Synchronous delivery preserves quick off→on changes that StateFlow collectors may conflate.
    private val listeners = mutableListOf<WeakReference<(ListeningSettings) -> Unit>>()
    @Synchronized internal fun observeUpdates(listener: (ListeningSettings) -> Unit) {
        listeners += WeakReference(listener)
    }
    @Synchronized fun update(requested: ListeningSettings) {
        val value = requested.copy(playbackSpeed = requested.playbackSpeed.takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: 1f)
        prefs.edit().putString("folder", value.folder).putString("folderName", value.folderName)
            .putBoolean("autoSleep", value.autoSleep).putInt("sleepHour", value.sleepHour)
            .putInt("sleepMinutes", value.sleepMinutes).putBoolean("shakeSnooze", value.shakeSnooze)
            .putFloat("sleepSpeed", value.sleepSpeed).putFloat("sleepPitch", value.sleepPitch)
            .putString("theme", value.theme.name).putString("librarySort", value.librarySort.name)
            .also { if (value.librarySortDescending == null) it.remove("librarySortDescending") else it.putBoolean("librarySortDescending", value.librarySortDescending) }
            .putBoolean("useTorBox", value.useTorBox).putBoolean("torrentChoiceMade", value.torrentChoiceMade)
            .putString("leftTime", value.leftTime.name).putString("middleTime", value.middleTime.name).putString("rightTime", value.rightTime.name)
            .putBoolean("remainingAtPlaybackSpeed", value.remainingAtPlaybackSpeed).putBoolean("sleepMode", value.sleepMode)
            .putInt("sleepFadeSeconds", value.sleepFadeSeconds.coerceIn(0, 300))
            .putBoolean("sleepSnoozeSound", value.sleepSnoozeSound)
            .putBoolean("nighttimeBlackTheme", value.nighttimeBlackTheme)
            .putBoolean("hideNowPlayingMetadata", value.hideNowPlayingMetadata)
            .putBoolean("showUpdateNotice", value.showUpdateNotice)
            .putBoolean("autoSleepOnlyWhileCharging", value.autoSleepOnlyWhileCharging)
            .putString("libbyDownloadMethod", value.libbyDownloadMethod.name)
            .putBoolean("libbySingleM4b", value.libbySingleM4b)
            .putBoolean("playerArtworkGradient", value.playerArtworkGradient)
            .putBoolean("librarySuggestions", value.librarySuggestions)
            .putFloat("playbackSpeed", value.playbackSpeed.coerceIn(.5f, 2f)).apply()
        mutable.value = value
        listeners.removeAll { it.get() == null }
        listeners.mapNotNull { it.get() }.forEach { it(value) }
    }
}
