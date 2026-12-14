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
    const val MAX_REWIND_SECONDS = 60
    const val DEFAULT_MAX_SECONDS = 30
    const val MIN_PAUSE_MINUTES = 15
    const val MAX_PAUSE_MINUTES = 720
    const val PAUSE_STEP_MINUTES = 15
    const val DEFAULT_MAX_PAUSE_MINUTES = 60

    /** Unknown or tampered values fall back to the default instead of rewinding by an arbitrary amount. */
    fun sanitize(seconds: Int): Int = if (seconds in OPTIONS) seconds else DEFAULT_SECONDS

    fun snapMaxPauseMinutes(minutes: Int): Int {
        val clamped = minutes.coerceIn(MIN_PAUSE_MINUTES, MAX_PAUSE_MINUTES)
        val steps = ((clamped - MIN_PAUSE_MINUTES) + PAUSE_STEP_MINUTES / 2) / PAUSE_STEP_MINUTES
        return (MIN_PAUSE_MINUTES + steps * PAUSE_STEP_MINUTES).coerceIn(MIN_PAUSE_MINUTES, MAX_PAUSE_MINUTES)
    }
}

/**
 * Decides whether resuming should rewind. Feed it the player's pause/seek/selection events;
 * [onResume] answers with the position to seek to, or null to leave playback alone.
 * No pause is known at startup or after a new selection, so those never rewind.
 */
data class ResumeRewindRule(val afterMinutes: Int, val seconds: Int)
data class ResumeRewindProfile(
    val enabled: Boolean = true,
    val maxSeconds: Int = ResumeRewind.DEFAULT_MAX_SECONDS,
    val maxPauseMinutes: Int = ResumeRewind.DEFAULT_MAX_PAUSE_MINUTES,
) {
    /** Retain the old constructor for callers that still supply threshold rules. */
    constructor(enabled: Boolean, rules: List<ResumeRewindRule>) : this(
        enabled, rules.filter { it.afterMinutes in 1..10080 && it.seconds in 0..ResumeRewind.MAX_REWIND_SECONDS }
            .maxOfOrNull { it.seconds } ?: ResumeRewind.DEFAULT_MAX_SECONDS,
    )

    fun secondsFor(pauseMs: Long): Int {
        val maxSec = maxSeconds.coerceIn(0, ResumeRewind.MAX_REWIND_SECONDS)
        if (!enabled || maxSec == 0 || pauseMs < ResumeRewind.MIN_PAUSE_MS) return 0
        val maximumPauseMs = ResumeRewind.snapMaxPauseMinutes(maxPauseMinutes) * 60_000L
        val fraction = pauseMs.coerceAtMost(maximumPauseMs).toDouble() / maximumPauseMs
        val computed = (maxSec * ln(1.0 + 24.0 * fraction) / ln(25.0)).roundToInt()
        return computed.coerceIn(1, maxSec)
    }

    fun previewStops(): List<Pair<Int, Int>> {
        val max = ResumeRewind.snapMaxPauseMinutes(maxPauseMinutes)
        val stops = when {
            max == 15 -> listOf(1, 5, 15)
            max in 30..45 -> listOf(1, 15, max)
            max in 60..120 -> listOf(5, 15, max)
            else -> listOf(15, 60, max)
        }
        return stops.map { minutes -> minutes to secondsFor(minutes * 60_000L) }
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
                        ?.takeIf { it in 0..ResumeRewind.MAX_REWIND_SECONDS }
                }.maxOrNull() ?: ResumeRewind.DEFAULT_MAX_SECONDS
            else seconds.takeIf { it > 0 } ?: ResumeRewind.DEFAULT_MAX_SECONDS
            val enabled = prefs.getBoolean("dynamic_enabled", !prefs.contains(KEY) || seconds > 0)
            return ResumeRewindProfile(
                enabled = enabled,
                maxSeconds = prefs.getInt("dynamic_max_seconds", legacyMax).coerceIn(0, ResumeRewind.MAX_REWIND_SECONDS),
                maxPauseMinutes = ResumeRewind.snapMaxPauseMinutes(
                    prefs.getInt("dynamic_max_pause_minutes", ResumeRewind.DEFAULT_MAX_PAUSE_MINUTES),
                ),
            )
        }
        set(value) {
            prefs.edit().putBoolean("dynamic_enabled", value.enabled)
                .putInt("dynamic_max_seconds", value.maxSeconds.coerceIn(0, ResumeRewind.MAX_REWIND_SECONDS))
                .putInt("dynamic_max_pause_minutes", ResumeRewind.snapMaxPauseMinutes(value.maxPauseMinutes)).apply()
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
