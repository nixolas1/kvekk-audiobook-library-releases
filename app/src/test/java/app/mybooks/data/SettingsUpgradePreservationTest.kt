package app.mybooks.data

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import app.mybooks.downloads.DownloadNetworkMode
import app.mybooks.downloads.DownloadNetworkPolicy
import app.mybooks.downloads.LibbyDownloadMethod
import app.mybooks.downloads.NetworkWatcher
import app.mybooks.playback.SeekIntervals
import app.mybooks.playback.SeekPreference
import app.mybooks.playback.SoundControls
import app.mybooks.playback.SoundSettings
import app.mybooks.sources.DiscoverySelection
import java.io.File
import java.nio.file.Files
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class SettingsUpgradePreservationTest {
    /** Strict in-memory SharedPreferences that mirrors Android's ClassCastException behavior on type mismatch. */
    private class StrictMemoryPrefs(val values: MutableMap<String, Any> = mutableMapOf()) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(values)
        override fun getString(k: String, d: String?): String? =
            if (k !in values) d else values[k] as String
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(k: String, d: MutableSet<String>?): MutableSet<String>? =
            if (k !in values) d else (values[k] as Set<String>).toMutableSet()
        override fun getInt(k: String, d: Int): Int =
            if (k !in values) d else values[k] as Int
        override fun getLong(k: String, d: Long): Long =
            if (k !in values) d else values[k] as Long
        override fun getFloat(k: String, d: Float): Float =
            if (k !in values) d else values[k] as Float
        override fun getBoolean(k: String, d: Boolean): Boolean =
            if (k !in values) d else values[k] as Boolean
        override fun contains(k: String): Boolean = k in values
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(k: String, v: String?) = apply {
                if (v == null) { pending.remove(k); removals += k } else { removals.remove(k); pending[k] = v }
            }
            override fun putStringSet(k: String, v: MutableSet<String>?) = apply {
                if (v == null) { pending.remove(k); removals += k } else { removals.remove(k); pending[k] = v.toSet() }
            }
            override fun putInt(k: String, v: Int) = apply { removals.remove(k); pending[k] = v }
            override fun putLong(k: String, v: Long) = apply { removals.remove(k); pending[k] = v }
            override fun putFloat(k: String, v: Float) = apply { removals.remove(k); pending[k] = v }
            override fun putBoolean(k: String, v: Boolean) = apply { removals.remove(k); pending[k] = v }
            override fun remove(k: String) = apply { pending.remove(k); removals += k }
            override fun clear() = apply { clearAll = true; pending.clear(); removals.clear() }
            override fun commit(): Boolean { flush(); return true }
            override fun apply() { flush() }
            private fun flush() {
                if (clearAll) values.clear()
                removals.forEach { values.remove(it) }
                values.putAll(pending)
            }
        }
    }

    private class FakePrefsContext(
        private val stores: MutableMap<String, StrictMemoryPrefs> = mutableMapOf(),
        private val dataDirPath: String? = null,
    ) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            stores.getOrPut(name) { StrictMemoryPrefs() }
        override fun getApplicationInfo(): ApplicationInfo = ApplicationInfo().apply {
            dataDir = dataDirPath
        }
        override fun databaseList(): Array<String> = emptyArray()
    }

    private fun resetSeekPreferenceSingleton() {
        val field = SeekPreference::class.java.getDeclaredField("instance")
        field.isAccessible = true
        field.set(null, null)
    }

    @Test fun preferencesPreserveNonDefaultSettingsAndUnknownLegacyKeysAcrossUpgrade() {
        val prefs = StrictMemoryPrefs(mutableMapOf(
            "folder" to "content://com.android.externalstorage.documents/tree/audiobooks",
            "folderName" to "My Audiobooks",
            "autoSleep" to true,
            "sleepHour" to 21,
            "sleepMinutes" to 45,
            "shakeSnooze" to false,
            "sleepSpeed" to 0.75f,
            "sleepPitch" to 0.9f,
            "theme" to ThemeMode.BLACK.name,
            "librarySort" to LibrarySort.AUTHOR.name,
            "librarySortDescending" to true,
            "useTorBox" to true,
            "torrentChoiceMade" to true,
            "leftTime" to PlayerTime.BOOK_ELAPSED.name,
            "middleTime" to PlayerTime.CHAPTER_REMAINING.name,
            "rightTime" to PlayerTime.BOOK_DURATION.name,
            "remainingAtPlaybackSpeed" to true,
            "sleepMode" to true,
            "sleepFadeSeconds" to 90,
            "playbackSpeed" to 1.35f,
            "sleepSnoozeSound" to false,
            "nighttimeBlackTheme" to true,
            "hideNowPlayingMetadata" to true,
            "showUpdateNotice" to false,
            "autoSleepOnlyWhileCharging" to true,
            "libbyDownloadMethod" to LibbyDownloadMethod.WEB.name,
            "libbySingleM4b" to true,
            "playerArtworkGradient" to false,
            "librarySuggestions" to true,
            "legacy_unrecognized_key" to "keep-intact",
        ))
        // Also verifies fallback when context.applicationContext returns null.
        val nullAppContext = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = prefs
        }
        val restored = Preferences(nullAppContext)
        val expected = ListeningSettings(
            folder = "content://com.android.externalstorage.documents/tree/audiobooks",
            folderName = "My Audiobooks",
            autoSleep = true,
            sleepHour = 21,
            sleepMinutes = 45,
            shakeSnooze = false,
            sleepSpeed = 0.75f,
            sleepPitch = 0.9f,
            theme = ThemeMode.BLACK,
            librarySort = LibrarySort.AUTHOR,
            useTorBox = true,
            torrentChoiceMade = true,
            leftTime = PlayerTime.BOOK_ELAPSED,
            middleTime = PlayerTime.CHAPTER_REMAINING,
            rightTime = PlayerTime.BOOK_DURATION,
            remainingAtPlaybackSpeed = true,
            sleepMode = true,
            sleepFadeSeconds = 90,
            playbackSpeed = 1.35f,
            sleepSnoozeSound = false,
            nighttimeBlackTheme = true,
            hideNowPlayingMetadata = true,
            librarySortDescending = true,
            showUpdateNotice = false,
            autoSleepOnlyWhileCharging = true,
            libbySingleM4b = true,
            libbyDownloadMethod = LibbyDownloadMethod.WEB,
            playerArtworkGradient = false,
            librarySuggestions = true,
        )
        assertEquals(expected, restored.state.value)

        restored.update(expected.copy(sleepMinutes = 60))
        assertEquals("keep-intact", prefs.values["legacy_unrecognized_key"])
        assertEquals(expected.copy(sleepMinutes = 60), Preferences(nullAppContext).state.value)
    }

    @Test fun preferencesRecoverPerKeyFromMismatchedTypesWithoutResettingSiblings() {
        val prefs = StrictMemoryPrefs(mutableMapOf(
            "folderName" to "Preserved Folder",
            "sleepHour" to "twenty-two",          // String instead of Int
            "autoSleep" to 1,                     // Int instead of Boolean
            "playbackSpeed" to "1.5x",            // String instead of Float
            "theme" to 42,                        // Int instead of String
            "librarySortDescending" to "yes",     // String instead of Boolean
            "sleepMinutes" to 45,                 // valid sibling Int
            "nighttimeBlackTheme" to true,        // valid sibling Boolean
            "sleepFadeSeconds" to 120,            // valid sibling Int
            "libbyDownloadMethod" to LibbyDownloadMethod.WEB.name, // valid sibling String
            "librarySuggestions" to "yes",     // String instead of Boolean
        ))
        val context = FakePrefsContext(mutableMapOf("preferences" to prefs))
        val loaded = Preferences(context).state.value

        assertEquals(22, loaded.sleepHour)
        assertFalse(loaded.autoSleep)
        assertEquals(1f, loaded.playbackSpeed, 0.0001f)
        assertEquals(ThemeMode.SYSTEM, loaded.theme)
        assertNull(loaded.librarySortDescending)

        assertEquals("Preserved Folder", loaded.folderName)
        assertEquals(45, loaded.sleepMinutes)
        assertTrue(loaded.nighttimeBlackTheme)
        assertEquals(120, loaded.sleepFadeSeconds)
        assertEquals(LibbyDownloadMethod.WEB, loaded.libbyDownloadMethod)
        assertFalse("Suggestions stay off until the listener opts in", loaded.librarySuggestions)
    }

    @Test fun seekPreferencePreservesSavedIntervalsAcrossUpgrade() {
        val seekPrefs = StrictMemoryPrefs(mutableMapOf("back" to 15, "forward" to 45))
        val context = FakePrefsContext(mutableMapOf("seek_intervals" to seekPrefs))
        resetSeekPreferenceSingleton()
        try {
            val first = SeekPreference.get(context)
            assertEquals(SeekIntervals(backSeconds = 15, forwardSeconds = 45), first.state.value)
            assertEquals(SeekIntervals(backSeconds = 15, forwardSeconds = 45), first.current)

            first.update(SeekIntervals(backSeconds = 10, forwardSeconds = 60))
            resetSeekPreferenceSingleton()

            val reopened = SeekPreference.get(context)
            assertEquals(SeekIntervals(backSeconds = 10, forwardSeconds = 60), reopened.state.value)
            assertEquals(SeekIntervals(backSeconds = 10, forwardSeconds = 60), reopened.current)
        } finally {
            resetSeekPreferenceSingleton()
        }
    }

    @Test fun soundControlsPreserveGlobalAndPerOutputSettingsAcrossUpgrade() {
        val soundPrefs = StrictMemoryPrefs(mutableMapOf(
            "enabled" to true,
            "gain0" to -2f,
            "gain1" to 1f,
            "gain2" to 3f,
            "gain3" to 0.5f,
            "gain4" to -1.5f,
            "pitch" to 1.5f,
            "balance" to -0.25f,
            "loudness" to 3,
            "per_output" to true,
        ))
        val controls = SoundControls(soundPrefs)
        val expected = SoundSettings(
            enabled = true,
            gainsDb = listOf(-2f, 1f, 3f, 0.5f, -1.5f),
            pitchSemitones = 1.5f,
            balance = -0.25f,
            loudnessLevel = 3,
        )
        assertEquals(expected, controls.globalSettings())
        assertTrue(controls.perOutput.value)

        controls.setLoudness(4)
        val reopened = SoundControls(soundPrefs)
        assertEquals(expected.copy(loudnessLevel = 4), reopened.globalSettings())
        assertTrue(reopened.perOutput.value)
    }

    @Test fun sourceOrderLanguageDownloadNetworkAndDiscoverySelectionSurviveUpgrade() {
        val orderPrefs = StrictMemoryPrefs(mutableMapOf("order" to "librofm\nlibby\naudible.owned\ndownpour"))
        val ctx = FakePrefsContext(mutableMapOf("source-order-v1" to orderPrefs))
        val order = SourceOrderPreferences(ctx)
        assertEquals(listOf("librofm", "no.deichman.libby", "audible", "downpour"), order.state.value)
        order.update(listOf("downpour", "librofm"))
        assertEquals(listOf("downpour", "librofm"), SourceOrderPreferences(ctx).state.value)

        val langPrefs = StrictMemoryPrefs(mutableMapOf(
            "allowed" to setOf("no", "en"),
            "includeUnknown" to false,
        ))
        val languages = LanguagePreferences(langPrefs)
        assertEquals(setOf("no", "en"), languages.filter.value.allowed)
        assertFalse(languages.filter.value.includeUnknown)
        languages.setLanguage("sv", true)
        assertEquals(setOf("no", "en", "sv"), LanguagePreferences(langPrefs).filter.value.allowed)

        val networkPrefs = StrictMemoryPrefs(mutableMapOf("mode" to "unmetered"))
        val watcher = object : NetworkWatcher {
            override fun isMetered(): Boolean = false
            override fun register(onChange: () -> Unit): () -> Unit = {}
        }
        val policy = DownloadNetworkPolicy(
            read = { networkPrefs.getString("mode", null) },
            write = { networkPrefs.edit().putString("mode", it).apply() },
            network = watcher,
        )
        assertEquals(DownloadNetworkMode.UNMETERED_ONLY, policy.mode.value)
        assertEquals("unmetered", policy.exportState())

        val discoveryPrefs = StrictMemoryPrefs(mutableMapOf(
            "enabled" to setOf("audible", "librofm", "audiobookbay"),
            "terms-accepted" to setOf("audiobookbay"),
        ))
        val discovery = DiscoverySelection(ctx, discoveryPrefs)
        assertEquals(setOf("audible", "librofm", "audiobookbay"), discovery.state.value)
        assertTrue(discovery.termsAccepted("audiobookbay"))
        assertFalse(discovery.termsAccepted("soulseek"))
        discovery.acceptTerms("soulseek")
        assertTrue(DiscoverySelection(ctx, discoveryPrefs).termsAccepted("soulseek"))
    }

    @Test fun welcomePreferencesRecognizesAllNewerPreferenceFilesWithoutRetriggeringOnboarding() {
        val upgradedFiles = listOf(
            "source-order-v1",
            "discovery-languages-v1",
            "download_network",
            "download_network_policy",
            "weekly-backup",
            "chapter-numbering",
            "sleep_sessions",
        )
        for (name in upgradedFiles) {
            val dataDir = Files.createTempDirectory("welcome-upgrade-$name").toFile()
            try {
                val sharedPrefsDir = File(dataDir, "shared_prefs").apply { mkdirs() }
                File(sharedPrefsDir, "$name.xml").writeText("<map><string name=\"k\">v</string></map>")
                val ctx = FakePrefsContext(dataDirPath = dataDir.absolutePath)
                val welcomePrefs = StrictMemoryPrefs()
                val welcome = WelcomePreferences(ctx, welcomePrefs, installTimes = { 100L to 100L })
                assertEquals("Expected existing_install for $name.xml", "existing_install", welcome.state.value.disposition)
                assertFalse("Onboarding must not re-trigger for $name.xml", welcome.state.value.pending)
            } finally {
                dataDir.deleteRecursively()
            }
        }

        // Fresh install with empty shared_prefs still starts pending.
        val freshDir = Files.createTempDirectory("welcome-fresh").toFile()
        try {
            File(freshDir, "shared_prefs").mkdirs()
            val ctx = FakePrefsContext(dataDirPath = freshDir.absolutePath)
            val freshWelcome = WelcomePreferences(ctx, StrictMemoryPrefs(), installTimes = { 100L to 100L })
            assertEquals("pending", freshWelcome.state.value.disposition)
            assertTrue(freshWelcome.state.value.pending)
        } finally {
            freshDir.deleteRecursively()
        }

        // Previously completed welcome state is preserved on reopen.
        val completedPrefs = StrictMemoryPrefs(mutableMapOf("disposition" to "complete", "step" to 3, "stepSchema" to 2))
        val completed = WelcomePreferences(FakePrefsContext(), completedPrefs, installTimes = { 100L to 100L })
        assertEquals("complete", completed.state.value.disposition)
        assertFalse(completed.state.value.pending)
    }

    @Test fun backupCodecRoundTripsRewindProfileAndSeekIntervalsAndDecodesLegacyV1Json() {
        val backup = LibraryBackup(
            createdAt = 1_792_699_200_000,
            books = emptyList(),
            follows = emptyList(),
            feedback = emptyList(),
            settings = ListeningSettings(playbackSpeed = 1.25f, sleepMinutes = 45, hideNowPlayingMetadata = true),
            sound = SoundSettings(enabled = true, gainsDb = listOf(-2f, 1f, 3f, 0f, -1f), pitchSemitones = 1f, balance = -0.25f, loudnessLevel = 2),
            rewindSeconds = 30,
            unmeteredOnly = true,
            rewindProfile = ResumeRewindBackup(enabled = true, maxSeconds = 60, maxPauseMinutes = 720),
            seekIntervals = SeekIntervalsBackup(backSeconds = 15, forwardSeconds = 45),
        )
        val encoded = BackupCodec.encode(backup)
        val decoded = BackupCodec.decode(encoded)
        assertEquals(backup, decoded)
        assertEquals(ResumeRewindBackup(enabled = true, maxSeconds = 60, maxPauseMinutes = 720), decoded.rewindProfile)
        assertEquals(SeekIntervalsBackup(backSeconds = 15, forwardSeconds = 45), decoded.seekIntervals)

        // Strip new optional fields to simulate a legacy v1 backup file.
        val legacyObject = JsonObject(
            Json.parseToJsonElement(encoded).jsonObject.filterKeys { it != "rewindProfile" && it != "seekIntervals" },
        )
        val legacyJson = legacyObject.toString()
        assertFalse(legacyJson.contains("rewindProfile"))
        assertFalse(legacyJson.contains("seekIntervals"))

        val legacyDecoded = BackupCodec.decode(legacyJson)
        assertEquals("my-audiobooks-backup", legacyDecoded.format)
        assertEquals(1, legacyDecoded.version)
        assertEquals(30, legacyDecoded.rewindSeconds)
        assertNull(legacyDecoded.rewindProfile)
        assertNull(legacyDecoded.seekIntervals)
        assertEquals(backup.settings, legacyDecoded.settings)
        assertEquals(backup.sound, legacyDecoded.sound)
        assertTrue(legacyDecoded.unmeteredOnly)
    }
}
