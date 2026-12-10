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
)
class Preferences(context: Context) {
    private val prefs = context.getSharedPreferences("preferences", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(ListeningSettings(
        prefs.getString("folder", null), prefs.getString("folderName", null) ?: "No folder selected",
        prefs.getBoolean("autoSleep", false), prefs.getInt("sleepHour", 22), prefs.getInt("sleepMinutes", 30),
        prefs.getBoolean("shakeSnooze", true), prefs.getFloat("sleepSpeed", .85f), prefs.getFloat("sleepPitch", .95f),
        theme = prefs.getString("theme", null)?.let { name -> ThemeMode.entries.firstOrNull { it.name == name } } ?: ThemeMode.SYSTEM,
        librarySort = librarySortFromSaved(prefs.getString("librarySort", null)),
        librarySortDescending = if (prefs.contains("librarySortDescending")) prefs.getBoolean("librarySortDescending", false) else null,
        useTorBox = prefs.getBoolean("useTorBox", false),
        torrentChoiceMade = prefs.getBoolean("torrentChoiceMade", false),
        leftTime = readTime("leftTime", PlayerTime.CHAPTER_ELAPSED),
        middleTime = readTime("middleTime", PlayerTime.BOOK_REMAINING),
        rightTime = readTime("rightTime", PlayerTime.CHAPTER_DURATION),
        remainingAtPlaybackSpeed = prefs.getBoolean("remainingAtPlaybackSpeed", false),
        sleepMode = prefs.getBoolean("sleepMode", false),
        sleepFadeSeconds = prefs.getInt("sleepFadeSeconds", 30).coerceIn(0, 300),
        playbackSpeed = prefs.getFloat("playbackSpeed", 1f).takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: 1f,
        sleepSnoozeSound = prefs.getBoolean("sleepSnoozeSound", true),
        nighttimeBlackTheme = prefs.getBoolean("nighttimeBlackTheme", false),
        hideNowPlayingMetadata = prefs.getBoolean("hideNowPlayingMetadata", false),
        showUpdateNotice = prefs.getBoolean("showUpdateNotice", true),
        autoSleepOnlyWhileCharging = prefs.getBoolean("autoSleepOnlyWhileCharging", false),
        libbyDownloadMethod = app.mybooks.downloads.LibbyDownloadMethod.fromSaved(prefs.getString("libbyDownloadMethod", null)),
        libbySingleM4b = prefs.getBoolean("libbySingleM4b", false),
        playerArtworkGradient = prefs.getBoolean("playerArtworkGradient", true)))
    private fun readTime(key: String, fallback: PlayerTime) =
        PlayerTime.entries.firstOrNull { it.name == prefs.getString(key, null) } ?: fallback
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
            .putFloat("playbackSpeed", value.playbackSpeed.coerceIn(.5f, 2f)).apply()
        mutable.value = value
        listeners.removeAll { it.get() == null }
        listeners.mapNotNull { it.get() }.forEach { it(value) }
    }
}
