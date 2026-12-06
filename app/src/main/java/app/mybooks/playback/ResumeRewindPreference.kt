package app.mybooks.playback

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.ln
import kotlin.math.roundToInt

/** Rules for rewinding a little when listening resumes after a pause. Pure, so they can be unit-tested. */
object ResumeRewind {
    /** Choices offered in settings, in seconds; 0 turns the feature off. */
    val OPTIONS = listOf(0, 5, 10, 15, 20, 30)
    /** Off until the listener opts in, so existing playback behaves as before. */
    const val DEFAULT_SECONDS = 0
    /** A shorter pause (a glance at the phone, an audio-focus blip) never rewinds. */
    const val MIN_PAUSE_MS = 10_000L

    /** Unknown or tampered values fall back to the default instead of rewinding by an arbitrary amount. */
    fun sanitize(seconds: Int): Int = if (seconds in OPTIONS) seconds else DEFAULT_SECONDS
}

/**
 * Decides whether resuming should rewind. Feed it the player's pause/seek/selection events;
 * [onResume] answers with the position to seek to, or null to leave playback alone.
 * No pause is known at startup or after a new selection, so those never rewind.
 */
data class ResumeRewindRule(val afterMinutes: Int, val seconds: Int)
data class ResumeRewindProfile(val enabled: Boolean = true, val maxSeconds: Int = 30, val maxPauseMinutes: Int = 60) {
    /** Retain the old constructor for callers that still supply threshold rules. */
    constructor(enabled: Boolean, rules: List<ResumeRewindRule>) : this(
        enabled, rules.filter { it.afterMinutes in 1..10080 && it.seconds in 0..60 }
            .maxOfOrNull { it.seconds } ?: 30,
    )

    fun secondsFor(pauseMs: Long): Int {
        if (!enabled || pauseMs < ResumeRewind.MIN_PAUSE_MS) return 0
        val maximumPauseMs = maxPauseMinutes.coerceIn(1, 60) * 60_000L
        val fraction = pauseMs.coerceAtMost(maximumPauseMs).toDouble() / maximumPauseMs
        return (maxSeconds.coerceIn(0, 60) * ln(1.0 + 24.0 * fraction) / ln(25.0)).roundToInt()
    }
    companion object {
        val DEFAULT_RULES = listOf(ResumeRewindRule(60, 10), ResumeRewindRule(240, 15), ResumeRewindRule(720, 20), ResumeRewindRule(1440, 30))
    }
}

class ResumeRewindTracker(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private var pausedAt: Long? = null
    private var suppressed = false

    /** Playback stopped. Repeated pauses keep the first one so the pause length is not shortened. */
    fun onPaused() { if (pausedAt == null) { pausedAt = clock(); suppressed = false } }

    /** The listener moved the position. Only a seek made while paused cancels the rewind; seeks while playing precede the next pause. */
    fun onSeek() { if (pausedAt != null) suppressed = true }

    /** A different book or playlist was chosen, or playback was stopped: forget the pause. */
    fun onNewSelection() { pausedAt = null; suppressed = false }

    fun onResume(positionMs: Long, profile: ResumeRewindProfile): Long? {
        val since = pausedAt
        val skip = suppressed
        val seconds = since?.let { profile.secondsFor((clock() - it).coerceAtLeast(0)) } ?: 0
        onNewSelection()
        return if (since == null || skip || seconds <= 0 || positionMs <= 0) null
            else (positionMs - seconds * 1000L).coerceAtLeast(0)
    }

    /** Playback is starting at [positionMs] within its file; returns where to seek instead, or null. */
    fun onResume(positionMs: Long, rewindSeconds: Int): Long? {
        val since = pausedAt
        val skip = suppressed
        onNewSelection()
        val seconds = ResumeRewind.sanitize(rewindSeconds)
        if (since == null || skip || seconds == 0 || positionMs <= 0) return null
        if (clock() - since < ResumeRewind.MIN_PAUSE_MS) return null
        return (positionMs - seconds * 1000L).coerceAtLeast(0)
    }
}

/** Persistent, observable rewind-after-pause choice, kept in its own `resume_rewind` preferences file. */
class ResumeRewindPreference(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("resume_rewind", Context.MODE_PRIVATE))

    private val mutable = MutableStateFlow(seconds)
    val state: StateFlow<Int> = mutable.asStateFlow()

    /** Always read from storage so a change made in settings applies to the very next resume. */
    var seconds: Int
        get() = ResumeRewind.sanitize(prefs.getInt(KEY, ResumeRewind.DEFAULT_SECONDS))
        set(value) {
            val clean = ResumeRewind.sanitize(value)
            prefs.edit().putInt(KEY, clean).apply()
            mutable.value = clean
        }

    private val profileMutable = MutableStateFlow(profile)
    val profileState = profileMutable.asStateFlow()
    var profile: ResumeRewindProfile
        get() {
            val legacyMax = if ((0..3).any { prefs.contains("amount_$it") })
                (0..3).mapNotNull { index ->
                    prefs.takeIf { it.contains("amount_$index") }?.getInt("amount_$index", 0)
                        ?.takeIf { it in 0..60 }
                }.maxOrNull() ?: 30
            else seconds.takeIf { it > 0 } ?: 30
            val enabled = prefs.getBoolean("dynamic_enabled", !prefs.contains(KEY) || seconds > 0)
            return ResumeRewindProfile(enabled, prefs.getInt("dynamic_max_seconds", legacyMax).coerceIn(0, 60),
                prefs.getInt("dynamic_max_pause_minutes", 60).coerceIn(1, 60))
        }
        set(value) {
            prefs.edit().putBoolean("dynamic_enabled", value.enabled)
                .putInt("dynamic_max_seconds", value.maxSeconds.coerceIn(0, 60))
                .putInt("dynamic_max_pause_minutes", value.maxPauseMinutes.coerceIn(1, 60)).apply()
            profileMutable.value = profile
        }

    companion object {
        private const val KEY = "seconds"
        @Volatile private var instance: ResumeRewindPreference? = null

        /** Both settings screens and the service observe the same application-owned state. */
        fun get(context: Context): ResumeRewindPreference = instance ?: synchronized(this) {
            instance ?: ResumeRewindPreference(context.applicationContext).also { instance = it }
        }
    }
}
