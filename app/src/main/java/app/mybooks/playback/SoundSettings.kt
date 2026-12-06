package app.mybooks.playback

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * App-wide sound shaping. [enabled] gates only the five EQ bands; [pitchSemitones] and [balance]
 * always apply. [loudnessLevel] applies to all locally rendered audio outputs. Values are clamped by [SoundControls];
 * use [sanitized] on untrusted input. Remote renderers do not run this PCM pipeline.
 */
@kotlinx.serialization.Serializable
data class SoundSettings(
    val enabled: Boolean = false,
    val gainsDb: List<Float> = List(SoundBands.COUNT) { 0f },
    val pitchSemitones: Float = 0f,
    val balance: Float = 0f,
    /** Off (0), then five local-output boosts. Stored globally, independent of EQ profiles. */
    val loudnessLevel: Int = 0,
) {
    /** Playback pitch factor for [pitchSemitones] (equal temperament). */
    val pitchFactor: Float get() = 2f.pow(pitchSemitones / 12f)

    /** Copy with finite values clamped into range and exactly [SoundBands.COUNT] gains. */
    fun sanitized() = copy(
        loudnessLevel = loudnessLevel.coerceIn(0, 5),
        gainsDb = List(SoundBands.COUNT) { gainsDb.getOrNull(it).clampedOr(SoundBands.MAX_GAIN_DB, 0f) },
        pitchSemitones = pitchSemitones.clampedOr(MAX_PITCH_SEMITONES, 0f),
        balance = (balance.clampedOr(1f, 0f) * BALANCE_STEPS_PER_SIDE).roundToInt() / BALANCE_STEPS_PER_SIDE,
    )

    companion object {
        const val MAX_PITCH_SEMITONES = 4f
        /** Twenty positions on either side of centre: five percentage points per step. */
        const val BALANCE_STEPS_PER_SIDE = 20f
    }
}

private fun Float?.clampedOr(limit: Float, fallback: Float): Float =
    if (this == null || !this.isFinite()) fallback else coerceIn(-limit, limit)

/** The five fixed equaliser bands, lowest to highest. */
object SoundBands {
    const val COUNT = 5
    const val MAX_GAIN_DB = 12f
    enum class Kind { LOW_SHELF, PEAK, HIGH_SHELF }
    class Band(val label: String, val frequencyHz: Float, val kind: Kind)
    val all = listOf(
        Band("Bass", 150f, Kind.LOW_SHELF),
        Band("Low mids", 500f, Kind.PEAK),
        Band("Voice", 1500f, Kind.PEAK),
        Band("Presence", 4000f, Kind.PEAK),
        Band("Treble", 8000f, Kind.HIGH_SHELF),
    )
}

/** Persistent global defaults plus optional output-specific EQ. EQ, balance and pitch follow the optional output profiles. */
class SoundControls(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("sound_controls", Context.MODE_PRIVATE))

    private val json = Json { ignoreUnknownKeys = true }
    private var defaults = load()
    private val profiles = runCatching {
        json.decodeFromString<Map<String, EqualizerPreset>>(prefs.getString("output_profiles", "{}") ?: "{}")
            .mapValues { it.value.sanitized() }.toMutableMap()
    }.getOrDefault(mutableMapOf())
    private val outputState = MutableStateFlow<EqualizerOutput?>(null)
    val output = outputState.asStateFlow()
    private val perOutputState = MutableStateFlow(prefs.getBoolean("per_output", false))
    val perOutput = perOutputState.asStateFlow()
    internal val outputRefreshRequests = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    fun refreshOutput() { outputRefreshRequests.tryEmit(Unit) }
    private val mutable = MutableStateFlow(defaults)
    val state: StateFlow<SoundSettings> = mutable.asStateFlow()
    /** Portable backups contain defaults, never hardware identifiers or a particular device's EQ. */
    @Synchronized fun globalSettings(): SoundSettings = defaults

    @Synchronized fun setPerOutput(enabled: Boolean) {
        perOutputState.value = enabled
        prefs.edit().putBoolean("per_output", enabled).apply()
        publish()
    }

    /** Called only with the actual playback route, never a guessed connected device. */
    @Synchronized fun setOutput(value: EqualizerOutput?) {
        outputState.value = value
        publish()
    }

    fun setEnabled(enabled: Boolean) = update { it.copy(enabled = enabled) }
    fun setBand(index: Int, db: Float) {
        if (index !in 0 until SoundBands.COUNT || !db.isFinite()) return
        update { s -> s.copy(enabled = true, gainsDb = s.gainsDb.toMutableList().also { it[index] = db }) }
    }
    fun setPitch(semitones: Float) { if (semitones.isFinite()) update { it.copy(pitchSemitones = semitones) } }
    fun setBalance(balance: Float) { if (balance.isFinite()) update { it.copy(balance = balance) } }
    fun setLoudness(level: Int) = update { it.copy(loudnessLevel = level) }
    fun reset() = update { SoundSettings() }

    /** Restore the portable global defaults; device profiles remain local to this installation. */
    @Synchronized fun restore(settings: SoundSettings) {
        defaults = settings.sanitized()
        persistDefaults()
        publish()
    }

    @Synchronized private fun update(change: (SoundSettings) -> SoundSettings) {
        val current = mutable.value
        val next = change(current).sanitized()
        if (next == current) return
        val key = outputState.value?.key?.takeIf { perOutputState.value }
        defaults = if (key != null || perOutputState.value) {
            // An unknown route must never overwrite defaults with a device-specific edit.
            if (key != null && (next.enabled != current.enabled || next.gainsDb != current.gainsDb || next.balance != current.balance || next.pitchSemitones != current.pitchSemitones)) {
                profiles[key] = EqualizerPreset(next.enabled, next.gainsDb, next.balance, next.pitchSemitones)
                persistProfiles()
            }
            defaults.copy(loudnessLevel = next.loudnessLevel)
        } else next
        persistDefaults()
        publish()
    }

    private fun publish() {
        val key = outputState.value?.key?.takeIf { perOutputState.value }
        val preset = if (key == null) null else profiles[key] ?: EqualizerPreset(defaults.enabled, defaults.gainsDb, defaults.balance, defaults.pitchSemitones).also {
            profiles[key] = it
            persistProfiles()
        }
        mutable.value = if (preset == null) defaults else defaults.copy(enabled = preset.enabled, gainsDb = preset.gainsDb, balance = preset.balance ?: defaults.balance, pitchSemitones = preset.pitchSemitones ?: defaults.pitchSemitones)
    }
    private fun persistProfiles() { prefs.edit().putString("output_profiles", json.encodeToString(profiles)).apply() }
    private fun persistDefaults() {
        prefs.edit().putBoolean("enabled", defaults.enabled).putFloat("pitch", defaults.pitchSemitones)
            .putInt("loudness", defaults.loudnessLevel).putFloat("balance", defaults.balance).also { e -> defaults.gainsDb.forEachIndexed { i, g -> e.putFloat("gain$i", g) } }.apply()
    }
    private fun load() = SoundSettings(
        enabled = prefs.getBoolean("enabled", false),
        gainsDb = List(SoundBands.COUNT) { prefs.getFloat("gain$it", 0f) },
        pitchSemitones = prefs.getFloat("pitch", 0f),
        balance = prefs.getFloat("balance", 0f),
        loudnessLevel = prefs.getInt("loudness", 0),
    ).sanitized()
}

@kotlinx.serialization.Serializable
internal data class EqualizerPreset(
    val enabled: Boolean = false,
    val gainsDb: List<Float> = List(SoundBands.COUNT) { 0f },
    // Missing in legacy EQ profiles: retain their former global balance until first edit.
    val balance: Float? = null,
    val pitchSemitones: Float? = null,
) {
    fun sanitized() = copy(
        gainsDb = SoundSettings(gainsDb = gainsDb).sanitized().gainsDb,
        balance = balance?.let { SoundSettings(balance = it).sanitized().balance },
        pitchSemitones = pitchSemitones?.let { SoundSettings(pitchSemitones = it).sanitized().pitchSemitones },
    )
}
