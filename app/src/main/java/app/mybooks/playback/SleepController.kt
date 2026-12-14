package app.mybooks.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.PowerManager
import android.os.BatteryManager
import app.mybooks.data.ListeningSettings
import android.media.AudioAttributes
import android.media.SoundPool
import app.mybooks.R
import androidx.media3.common.Player
import androidx.media3.common.PlaybackParameters
import app.mybooks.data.Preferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDateTime
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

fun inSleepWindow(hour: Int, startsAt: Int): Boolean = if (startsAt < 6) hour in startsAt until 6 else hour >= startsAt || hour < 6

/**
 * Determines whether the device is on external power or actively charging.
 * Sticky ACTION_BATTERY_CHANGED extras are authoritative over [BatteryManager.isCharging], which
 * returns false on modern Android devices (e.g. Pixel Charging Optimization / 80% limit, Qi2
 * wireless negotiation, thermal pause, or 100% full) while still connected to a charger.
 */
internal fun isChargingFromBattery(
    plugged: Int,
    status: Int,
    managerCharging: Boolean,
    managerStatus: Int = BatteryManager.BATTERY_STATUS_UNKNOWN,
): Boolean {
    if (plugged > 0 || status == BatteryManager.BATTERY_STATUS_CHARGING) return true
    if (plugged == 0 && status == BatteryManager.BATTERY_STATUS_UNKNOWN) {
        return managerCharging || managerStatus == BatteryManager.BATTERY_STATUS_CHARGING
    }
    return false
}

/** The charging option gates starting a timer, never cancels an existing timer on unplug. */
internal fun automaticSleepEligible(settings: ListeningSettings, hour: Int, charging: Boolean): Boolean =
    settings.autoSleep && inSleepWindow(hour, settings.sleepHour) && (!settings.autoSleepOnlyWhileCharging || charging)

/** Once per book/night; explicit Cancel suppresses retries until a new book, night, or re-enable. */
internal class AutomaticSleepWindow(
    private var lastAutoSleep: Boolean = false,
    private var lastOnlyWhileCharging: Boolean = false,
) {
    private var consumed: String? = null
    fun available(window: String): Boolean = consumed != window
    fun consume(window: String) { consumed = window }
    fun newBook() { consumed = null }
    fun observeSettings(settings: ListeningSettings, idle: Boolean) {
        val rearmed = (!lastAutoSleep && settings.autoSleep) ||
            (!lastOnlyWhileCharging && settings.autoSleepOnlyWhileCharging)
        lastAutoSleep = settings.autoSleep
        lastOnlyWhileCharging = settings.autoSleepOnlyWhileCharging
        if (rearmed && idle) newBook()
    }
}

/** Session-only activation leaves the listener's saved Sleep mode and EQ untouched. */
internal class AutomaticSleepMode {
    private var active = false
    fun start(chargingTriggered: Boolean) { active = chargingTriggered }
    fun clear() { active = false }
    fun effective(savedMode: Boolean): Boolean = savedMode || active
}

/** [sleepMode] is the listener's choice; it only takes effect ([sleepActive]) while a timer is running. */
data class SleepState(val remainingSeconds: Long? = null, val sleepMode: Boolean = false, val expired: Boolean = false,
    val target: SleepTarget? = null, val chapterEndPositionMs: Long? = null,
    val chapterRemainingSeconds: Long? = null, val lastSession: LastSleepSession? = null,
    val upcomingChapters: List<SleepChapterOption> = emptyList()) {
    val sleepActive: Boolean get() = sleepMode && remainingSeconds != null
}

/** Effective (speed, pitch): the sleep pace only while it is active, otherwise the listener's own settings. */
internal fun effectivePace(active: Boolean, normalSpeed: Float, normalPitch: Float, sleepSpeed: Float, sleepPitch: Float): Pair<Float, Float> =
    if (active) sleepSpeed to sleepPitch * normalPitch else normalSpeed to normalPitch

/** Discrete fade-out lengths offered in settings; 0 means the volume stays full until the stop. */
internal val SLEEP_FADE_STOPS = listOf(0, 10, 30, 60, 120, 180, 300)

internal fun fadeVolume(remainingMs: Long, fadeSeconds: Int): Float =
    if (fadeSeconds <= 0) 1f else (remainingMs / (fadeSeconds * 1000f)).coerceIn(0f, 1f)

internal fun snoozeWindowMs(fadeSeconds: Int): Long = maxOf(30_000L, fadeSeconds.coerceAtLeast(0) * 1000L)

/** One short-lived confirmation request; restarting/cancelling the timer invalidates it. */
internal class PendingSnoozeDing {
    private var requestedAt: Long? = null
    fun request(now: Long) { requestedAt = now }
    fun clear() { requestedAt = null }
    fun consume(now: Long, enabled: Boolean): Boolean {
        val requested = requestedAt ?: return false
        clear()
        return enabled && now - requested in 0L..5_000L
    }
}

internal fun lowPass(previous: Float, sample: Float, alpha: Float = .8f): Float = alpha * previous + (1 - alpha) * sample

internal fun angleBetweenDegrees(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float): Float {
    val na = Math.sqrt((ax * ax + ay * ay + az * az).toDouble()); val nb = Math.sqrt((bx * bx + by * by + bz * bz).toDouble())
    if (na < 1e-6 || nb < 1e-6) return 0f
    val cos = ((ax * bx + ay * by + az * bz) / (na * nb)).coerceIn(-1.0, 1.0)
    return Math.toDegrees(Math.acos(cos)).toFloat()
}

/** Reports a turn when the smoothed gravity stays more than [thresholdDegrees] from the reference direction for [holdMs]. */
internal class TurnDetector(private val thresholdDegrees: Float = 60f, private val holdMs: Long = 300, private val alpha: Float = .8f) {
    private var sx = 0f; private var sy = 0f; private var sz = 0f
    private var rx = 0f; private var ry = 0f; private var rz = 0f
    private var primed = false
    private var farSince = -1L
    fun reset() { primed = false; farSince = -1L }
    fun onSample(x: Float, y: Float, z: Float, nowMs: Long): Boolean {
        if (!primed) { sx = x; sy = y; sz = z; rx = x; ry = y; rz = z; primed = true; return false }
        sx = lowPass(sx, x, alpha); sy = lowPass(sy, y, alpha); sz = lowPass(sz, z, alpha)
        if (angleBetweenDegrees(rx, ry, rz, sx, sy, sz) <= thresholdDegrees) { farSince = -1L; return false }
        if (farSince < 0) farSince = nowMs
        if (nowMs - farSince < holdMs) return false
        reset(); return true
    }
}

/** A pause reason survives queued Media3 callbacks, then is consumed exactly once. */
internal class SleepPauseReason {
    private var pending = false
    fun expiring(playWhenReady: Boolean) { pending = playWhenReady }
    fun consume(playWhenReady: Boolean): Boolean {
        val stoppedByTimer = pending && !playWhenReady
        pending = false
        return stoppedByTimer
    }
    fun clear() { pending = false }
}

class SleepController(context: Context, private val preferences: Preferences) : SensorEventListener {
    private val appContext = context.applicationContext
    private val battery = context.getSystemService(BatteryManager::class.java)
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val wakeLock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mybooks:sleep-snooze").apply { setReferenceCounted(false) }
    private val motionSensor = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER, true)
        ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private var sensing = false
    private val handler = Handler(Looper.getMainLooper())
    private val pendingDing = PendingSnoozeDing()
    private var dingUntil = 0L
    private val restoreDingVolume = Runnable { dingUntil = 0; restoreTimerVolume() }
    private val sound = SoundPool.Builder().setMaxStreams(1).setAudioAttributes(AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
    private var dingReady = false
    private val ding = sound.apply { setOnLoadCompleteListener { _, _, status ->
        dingReady = status == 0
        val requested = pendingDing.consume(SystemClock.elapsedRealtime(), preferences.state.value.sleepSnoozeSound)
        if (dingReady && requested) playSnoozeDing()
    } }
        .load(context, R.raw.snooze_ding, 1)
    private var player: Player? = null
    private var onTimerStarted: ((Int) -> Unit)? = null
    private val pauseReason = SleepPauseReason()
    private val sessionPrefs = context.getSharedPreferences("sleep_sessions", Context.MODE_PRIVATE)
    private val sessionTracker = SleepSessionTracker()
    private var lastSession = runCatching { Json.decodeFromString<LastSleepSession>(sessionPrefs.getString("last", "")!!) }.getOrNull()
        ?.takeIf { it.isFresh(System.currentTimeMillis()) }
    private var bookId: String? = null
    private var positionMs = 0L
    private var chapterEnds = emptyList<Long>()
    private var chapterTitles: Map<Long, String> = emptyMap()
    private var target: SleepTarget? = null
    private var deadline: Long? = null
    private var expiredAt = 0L
    private var timerMinutes = 30
    var normalSpeed = preferences.state.value.playbackSpeed
        private set
    /** Pitch factor chosen in the sound settings; multiplied by the sleep pitch while sleep mode is active. */
    var normalPitch = 1f
        private set
    private val automaticWindow = preferences.state.value.let {
        AutomaticSleepWindow(it.autoSleep, it.autoSleepOnlyWhileCharging)
    }
    private val automaticMode = AutomaticSleepMode()
    private var pulseAt = 0L
    private var snoozedAt = 0L
    private val turn = TurnDetector()
    private val mutable = SleepStateFlows(SleepState(sleepMode = preferences.state.value.sleepMode, lastSession = lastSession))
    val state = mutable.full.asStateFlow()
    /** [state] without the per-tick chapter fields, so the player panel does not recompose every second. */
    val playerState = mutable.player.asStateFlow()

    private var charging = false
    private var observingPower = false
    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            charging = chargingFromIntent(intent)
            tick()
        }
    }
    // Keep the callback alive while this controller exists; Preferences only holds a weak reference.
    private val settingsObserver: (ListeningSettings) -> Unit = { settings ->
        // Always enqueue, including main-thread updates, to retain the serialized update order.
        // Backup restore calls Preferences.update on IO. Player access must stay on main.
        handler.post {
            automaticWindow.observeSettings(settings, idle = target == null && expiredAt == 0L)
            if (settings == preferences.state.value) {
                tick()
                applySpeed()
            }
        }
    }
    init { preferences.observeUpdates(settingsObserver) }
    internal val onExternalPower: Boolean get() = charging
    fun attach(player: Player, onTimerStarted: ((Int) -> Unit)? = null) {
        this.player = player; this.onTimerStarted = onTimerStarted; applySpeed()
        if (!observingPower) {
            observingPower = true
            val initial = appContext.registerReceiver(powerReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            charging = chargingFromIntent(initial)
        }
    }
    fun detach() {
        cancel(suppressAutomatic = false); player = null; onTimerStarted = null; pauseReason.clear()
        if (observingPower) { appContext.unregisterReceiver(powerReceiver); observingPower = false }
    }
    internal fun consumeTimerPause(playWhenReady: Boolean): Boolean {
        val stopped = pauseReason.consume(playWhenReady)
        if (stopped) sessionTracker.pausedByTimer(bookId, positionMs, System.currentTimeMillis())?.let {
            lastSession = it
            sessionPrefs.edit().putString("last", Json.encodeToString(it)).apply()
            mutable.value = mutable.value.copy(lastSession = it)
        }
        return stopped
    }
    /** AudioService supplies the authoritative chapter map and full-book clock. */
    fun updateContext(
        id: String?,
        position: Long,
        ends: List<Long>,
        seeking: Boolean = false,
        chapterTitles: Map<Long, String> = emptyMap(),
    ) {
        if (bookId != id) {
            if (target != null) cancel(suppressAutomatic = false)
            // A previous book's automatic timer or cleanup must not suppress this book.
            automaticWindow.newBook()
        }
        bookId = id; positionMs = position; chapterEnds = ends; this.chapterTitles = chapterTitles
        val speed = player?.playbackParameters?.speed ?: normalSpeed
        val upcoming = buildUpcomingChapters(position, ends, speed, chapterTitles)
        val previous = lastSession
        if (previous != null && shouldClearSleepSession(previous, id, position, ends, seeking,
                player?.playWhenReady == true, System.currentTimeMillis())) {
            lastSession = null; sessionPrefs.edit().remove("last").apply()
        }
        mutable.value = mutable.value.copy(
            chapterEndPositionMs = upcoming.firstOrNull()?.endPositionMs,
            chapterRemainingSeconds = upcoming.firstOrNull()?.remainingSeconds,
            upcomingChapters = upcoming,
            lastSession = lastSession,
        )
    }
    /** Reject a choice rendered for an older book/chapter without disturbing the current timer. */
    fun startChapterEnd(expectedBookId: String, expectedEndPositionMs: Long): Boolean {
        if (bookId != expectedBookId || expectedEndPositionMs <= positionMs || expectedEndPositionMs !in chapterEnds) return false
        arm(SleepTarget.ChapterEnd(expectedEndPositionMs), false)
        return true
    }
    /** Delivered by Media3's playback clock; stale messages from a cancelled/snoozed timer do nothing. */
    internal fun reachedChapterBoundary(id: String, targetMs: Long): Boolean {
        val chapter = target as? SleepTarget.ChapterEnd ?: return false
        if (bookId != id || chapter.positionMs != targetMs || mutable.value.remainingSeconds == null) return false
        expireTimer()
        return true
    }
    private fun expireTimer() {
        pauseReason.expiring(player?.playWhenReady == true)
        deadline = null; expiredAt = SystemClock.elapsedRealtime()
        automaticMode.clear()
        mutable.value = mutable.value.copy(remainingSeconds = null, expired = true, sleepMode = preferences.state.value.sleepMode)
        player?.pause(); player?.volume = 1f
        applySpeed()
    }
    fun setSpeed(speed: Float) { if (!speed.isFinite()) return; normalSpeed = speed.coerceIn(.5f, 2f); preferences.update(preferences.state.value.copy(playbackSpeed = normalSpeed)); applySpeed() }
    fun setNormalPitch(factor: Float) { if (factor.isFinite() && factor > 0f) { normalPitch = factor; applySpeed() } }
    fun setSleepMode(enabled: Boolean) {
        automaticMode.clear()
        mutable.value = mutable.value.copy(sleepMode = enabled)
        preferences.state.value.let { if (it.sleepMode != enabled) preferences.update(it.copy(sleepMode = enabled)) }
        applySpeed()
    }
    private fun applySpeed() {
        val settings = preferences.state.value
        normalSpeed = settings.playbackSpeed
        val (speed, pitch) = effectivePace(mutable.value.sleepActive, normalSpeed, normalPitch, settings.sleepSpeed, settings.sleepPitch)
        val desired = PlaybackParameters(speed, pitch)
        if (player?.playbackParameters != desired) player?.playbackParameters = desired
        if (bookId != null && chapterEnds.isNotEmpty()) {
            val upcoming = buildUpcomingChapters(positionMs, chapterEnds, desired.speed, chapterTitles)
            mutable.value = mutable.value.copy(
                chapterEndPositionMs = upcoming.firstOrNull()?.endPositionMs,
                chapterRemainingSeconds = upcoming.firstOrNull()?.remainingSeconds,
                upcomingChapters = upcoming,
            )
        }
    }
    fun start(minutes: Int = preferences.state.value.sleepMinutes) = arm(SleepTarget.Minutes(minutes.coerceIn(1, 180)), false)
    private fun arm(value: SleepTarget, snoozing: Boolean, chargingTriggered: Boolean = false) {
        if (!snoozing) automaticMode.start(chargingTriggered)
        clearSnoozeDing()
        pauseReason.clear()
        target = value
        sessionTracker.start(bookId, positionMs, snoozing)
        if (value is SleepTarget.Minutes) timerMinutes = value.minutes
        deadline = if (value is SleepTarget.Minutes) SystemClock.elapsedRealtime() + value.minutes * 60_000L else null
        expiredAt = 0L
        val seconds = if (value is SleepTarget.Minutes) value.minutes * 60L else chapterRemainingSeconds(positionMs, (value as SleepTarget.ChapterEnd).positionMs, player?.playbackParameters?.speed ?: normalSpeed) ?: 0
        mutable.value = mutable.value.copy(remainingSeconds = seconds, expired = false, target = value,
            sleepMode = automaticMode.effective(preferences.state.value.sleepMode))
        player?.volume = 1f
        applySpeed()
        stopSensing()
        updateSensing(SystemClock.elapsedRealtime())
        onTimerStarted?.invoke(((seconds + 59) / 60).toInt())
    }
    fun cancel() = cancel(suppressAutomatic = true)
    private fun cancel(suppressAutomatic: Boolean) {
        automaticMode.clear()
        clearSnoozeDing()
        deadline = null; expiredAt = 0; target = null; sessionTracker.clear(); pauseReason.clear()
        mutable.value = mutable.value.copy(remainingSeconds = null, expired = false, target = null, sleepMode = preferences.state.value.sleepMode)
        player?.volume = 1f
        applySpeed()
        stopSensing()
        val now = LocalDateTime.now()
        if (suppressAutomatic && inSleepWindow(now.hour, preferences.state.value.sleepHour)) automaticWindow.consume(windowKey(now))
    }
    fun snooze() {
        val next = when (val current = target) {
            is SleepTarget.ChapterEnd -> chapterEnds.firstOrNull { it > maxOf(current.positionMs, positionMs) }?.let { SleepTarget.ChapterEnd(it) } ?: return
            else -> SleepTarget.Minutes(timerMinutes)
        }
        arm(next, true)
        player?.play()
        if (preferences.state.value.sleepSnoozeSound) {
            if (dingReady) playSnoozeDing()
            else pendingDing.request(SystemClock.elapsedRealtime())
        }
    }
    private fun playSnoozeDing() {
        if (!preferences.state.value.sleepSnoozeSound) return
        // The cue must remain audible over the resumed book, on the same media route.
        if (sound.play(ding, .55f, .55f, 1, 0, 1f) == 0) return
        dingUntil = SystemClock.elapsedRealtime() + 350
        player?.volume = .12f
        handler.removeCallbacks(restoreDingVolume)
        handler.postDelayed(restoreDingVolume, 350)
    }
    private fun restoreTimerVolume() {
        player?.volume = remainingAt(SystemClock.elapsedRealtime())?.let { fadeVolume(it.coerceAtLeast(0), preferences.state.value.sleepFadeSeconds) } ?: 1f
    }
    private fun clearSnoozeDing() {
        pendingDing.clear(); dingUntil = 0
        handler.removeCallbacks(restoreDingVolume)
    }
    private fun stopSensing() {
        if (sensing) sensors.unregisterListener(this)
        sensing = false; turn.reset(); pulseAt = 0
        if (wakeLock.isHeld) wakeLock.release()
    }
    private fun remainingAt(now: Long): Long? = (target as? SleepTarget.ChapterEnd)?.let {
        ((it.positionMs - positionMs).coerceAtLeast(0) / (player?.playbackParameters?.speed ?: normalSpeed)).toLong()
    } ?: deadline?.minus(now)
    private fun updateSensing(now: Long) {
        val settings = preferences.state.value
        val active = settings.shakeSnooze && ((remainingAt(now)?.let { it in 0..snoozeWindowMs(settings.sleepFadeSeconds) } == true)
            || (expiredAt > 0 && now - expiredAt <= 120_000))
        if (!active) { if (sensing) stopSensing(); return }
        if (sensing || motionSensor == null) return
        sensing = sensors.registerListener(this, motionSensor, SensorManager.SENSOR_DELAY_GAME)
        if (sensing && !motionSensor.isWakeUpSensor) {
            // Only hold the CPU through the fade/snooze window, never the whole night's timer.
            wakeLock.acquire(snoozeWindowMs(settings.sleepFadeSeconds) + 125_000)
        }
    }
    private fun motionSnooze(now: Long) {
        snooze(); snoozedAt = now
    }
    /** Read only on attachment or a battery event, never from the playback clock. */
    private fun chargingFromIntent(intent: Intent?): Boolean {
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            ?: BatteryManager.BATTERY_STATUS_UNKNOWN
        if (intent != null && (plugged > 0 || status != BatteryManager.BATTERY_STATUS_UNKNOWN)) {
            return isChargingFromBattery(plugged, status, managerCharging = false)
        }
        val managerCharging = runCatching { battery?.isCharging == true }.getOrDefault(false)
        val managerStatus = runCatching {
            battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_STATUS) ?: BatteryManager.BATTERY_STATUS_UNKNOWN
        }.getOrDefault(BatteryManager.BATTERY_STATUS_UNKNOWN)
        return isChargingFromBattery(plugged, status, managerCharging, managerStatus)
    }
    private fun windowKey(now: LocalDateTime) = (if (now.hour < 6) now.toLocalDate().minusDays(1) else now.toLocalDate()).toString()
    fun tick() {
        val settings = preferences.state.value
        val effectiveMode = automaticMode.effective(settings.sleepMode)
        if (mutable.value.sleepMode != effectiveMode) mutable.value = mutable.value.copy(sleepMode = effectiveMode)
        if (settings.autoSleep && player?.isPlaying == true && target == null && expiredAt == 0L) {
            val wall = LocalDateTime.now()
            val window = windowKey(wall)
            if (inSleepWindow(wall.hour, settings.sleepHour) && automaticWindow.available(window)) {
                val charging = !settings.autoSleepOnlyWhileCharging || this.charging
                if (automaticSleepEligible(settings, wall.hour, charging)) {
                    automaticWindow.consume(window)
                    arm(SleepTarget.Minutes(settings.sleepMinutes.coerceIn(1, 180)), false,
                        chargingTriggered = settings.autoSleepOnlyWhileCharging)
                }
            }
        }
        val time = SystemClock.elapsedRealtime()
        updateSensing(time)
        val chapterTarget = target as? SleepTarget.ChapterEnd
        val chapterRemaining = chapterTarget?.let { ((it.positionMs - positionMs).coerceAtLeast(0) / (player?.playbackParameters?.speed ?: normalSpeed)).toLong() }
        val remainingMs = chapterRemaining ?: deadline?.let { (it - time).coerceAtLeast(0) }
        if (remainingMs != null && !mutable.value.expired) {
            val remaining = remainingMs
            mutable.value = mutable.value.copy(remainingSeconds = (remaining + 999) / 1000)
            val volume = if (time < dingUntil) .12f else fadeVolume(remaining, settings.sleepFadeSeconds)
            if (player?.volume != volume) player?.volume = volume
            if (remaining == 0L) expireTimer()
        }
        if (expiredAt > 0 && time - expiredAt > 120_000) { stopSensing(); expiredAt = 0; target = null; sessionTracker.clear(); mutable.value = mutable.value.copy(expired = false, target = null) }
    }
    override fun onSensorChanged(event: SensorEvent) {
        val settings = preferences.state.value
        if (!settings.shakeSnooze) return
        val now = SystemClock.elapsedRealtime()
        val window = snoozeWindowMs(settings.sleepFadeSeconds)
        val nearEnd = (remainingAt(now)?.let { it in 0..window } == true) || (expiredAt > 0 && now - expiredAt <= 120_000)
        if (!nearEnd) { turn.reset(); return }
        if (now - snoozedAt < 2000) { turn.reset(); return }
        val g = event.values.take(3).sumOf { (it / SensorManager.GRAVITY_EARTH).toDouble().let { n -> n * n } }
        if (g > 5.5 && now - pulseAt > 150) {
            if (now - pulseAt < 800) { motionSnooze(now); turn.reset() }
            pulseAt = now
        }
        if (event.values.size >= 3 && turn.onSample(event.values[0], event.values[1], event.values[2], now)) { motionSnooze(now) }
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

/** One writable sleep state that also publishes its player projection; equal projections do not re-emit. */
private class SleepStateFlows(initial: SleepState) {
    val full = MutableStateFlow(initial)
    val player = MutableStateFlow(initial.forPlayer())
    var value: SleepState
        get() = full.value
        set(next) { full.value = next; player.value = next.forPlayer() }
}

private fun SleepState.forPlayer() = copy(
    chapterEndPositionMs = null,
    chapterRemainingSeconds = null,
    upcomingChapters = emptyList(),
)
