package app.mybooks.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Kept outside listening settings: replay never resets the listener's configuration. */
internal data class WelcomeState(val disposition: String, val step: Int = 0) {
    val pending get() = disposition == "pending"
}

internal fun initialWelcomeDisposition(hasExistingState: Boolean, firstInstallTime: Long, lastUpdateTime: Long): String =
    if (hasExistingState || lastUpdateTime > firstInstallTime) "existing_install" else "pending"

internal fun fourPageWelcomeStep(storedStep: Int): Int = storedStep.coerceIn(0, 3)

private const val WELCOME_STEP_SCHEMA = 2

internal fun hasLegacyPreferenceFiles(dataDir: String?): Boolean =
    dataDir?.let { java.io.File(it, "shared_prefs").listFiles() }
        .orEmpty()
        .any { it.name.removeSuffix(".xml") in legacyPreferenceNames && it.length() > 0 }

internal class WelcomePreferences(
    context: Context,
    private val prefs: android.content.SharedPreferences = context.getSharedPreferences("welcome", Context.MODE_PRIVATE),
    private val installTimes: () -> Pair<Long, Long> = {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.firstInstallTime to info.lastUpdateTime
    },
) {
    private val initial: WelcomeState
    init {
        if (!prefs.contains("disposition")) {
            // Called before library/native-source startup: bootstrap writes cannot make a fresh install look old.
            val oldPrefs = hasLegacyPreferenceFiles(context.applicationInfo.dataDir)
            val oldDb = context.databaseList().isNotEmpty()
            val (firstInstallTime, lastUpdateTime) = installTimes()
            prefs.edit().putString("disposition", initialWelcomeDisposition(oldPrefs || oldDb, firstInstallTime, lastUpdateTime))
                .putInt("step", 0).putInt("stepSchema", WELCOME_STEP_SCHEMA).commit()
        }
        val storedStep = prefs.getInt("step", 0)
        // Five-page indexes 3 (removed settings) and 4 (Ready) both become Ready at 3.
        val restoredStep = fourPageWelcomeStep(storedStep)
        if (prefs.getInt("stepSchema", 0) < WELCOME_STEP_SCHEMA || storedStep != restoredStep) {
            prefs.edit().putInt("step", restoredStep).putInt("stepSchema", WELCOME_STEP_SCHEMA).commit()
        }
        initial = WelcomeState(prefs.getString("disposition", "existing_install")!!, restoredStep)
    }
    private val mutable = MutableStateFlow(initial)
    val state = mutable.asStateFlow()
    fun step(step: Int) { prefs.edit().putInt("step", fourPageWelcomeStep(step)).apply(); mutable.value = mutable.value.copy(step = fourPageWelcomeStep(step)) }
    fun finish(skipped: Boolean) {
        val value = mutable.value.copy(disposition = if (skipped) "skipped" else "complete")
        prefs.edit().putString("disposition", value.disposition).apply(); mutable.value = value
    }
    fun saveDraft(ids: Set<String>) { prefs.edit().putStringSet("draftSources", ids).apply() }
    fun draft(): Set<String>? = prefs.getStringSet("draftSources", null)?.toSet()
}

internal val legacyPreferenceNames = setOf(
    "preferences", "source-plugin-bootstrap", "libby-library", "native_audible", "listening_history",
    "resume_pause", "resume_rewind", "seek_intervals", "sound_controls", "library_display",
    "series_picks", "source-marketplace", "public-library-profiles", "discovery-sources",
    "source-order-v1", "discovery-languages-v1", "download_network", "download_network_policy",
    "weekly-backup", "chapter-numbering", "sleep_sessions",
)
