package app.mybooks.playback

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundControlsTest {
    /** Minimal in-memory SharedPreferences standing in for the platform store. */
    private class MemoryPrefs(val values: MutableMap<String, Any> = mutableMapOf()) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = values
        override fun getString(k: String, d: String?) = values[k] as? String ?: d
        override fun getStringSet(k: String, d: MutableSet<String>?) = d
        override fun getInt(k: String, d: Int) = values[k] as? Int ?: d
        override fun getLong(k: String, d: Long) = values[k] as? Long ?: d
        override fun getFloat(k: String, d: Float) = values[k] as? Float ?: d
        override fun getBoolean(k: String, d: Boolean) = values[k] as? Boolean ?: d
        override fun contains(k: String) = k in values
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            val pending = mutableMapOf<String, Any>()
            override fun putString(k: String, v: String?) = apply { pending[k] = v ?: "" }
            override fun putStringSet(k: String, v: MutableSet<String>?) = this
            override fun putInt(k: String, v: Int) = apply { pending[k] = v }
            override fun putLong(k: String, v: Long) = apply { pending[k] = v }
            override fun putFloat(k: String, v: Float) = apply { pending[k] = v }
            override fun putBoolean(k: String, v: Boolean) = apply { pending[k] = v }
            override fun remove(k: String) = apply { values.remove(k) }
            override fun clear() = apply { values.clear() }
            override fun commit(): Boolean { values.putAll(pending); return true }
            override fun apply() { values.putAll(pending) }
        }
    }

    @Test fun defaultsAreFlat() {
        val s = SoundControls(MemoryPrefs()).state.value
        assertEquals(SoundSettings(), s)
        assertFalse(s.enabled); assertEquals(0f, s.pitchFactor - 1f, 0f)
    }

    @Test fun valuesAreClampedToRange() {
        val c = SoundControls(MemoryPrefs())
        c.setBand(0, 99f); c.setBand(4, -99f); c.setPitch(40f); c.setBalance(-7f)
        val s = c.state.value
        assertEquals(12f, s.gainsDb[0]); assertEquals(-12f, s.gainsDb[4])
        assertEquals(4f, s.pitchSemitones); assertEquals(-1f, s.balance)
        c.setPitch(-40f); c.setBalance(3f)
        assertEquals(-4f, c.state.value.pitchSemitones); assertEquals(1f, c.state.value.balance)
    }

    @Test fun balanceUsesFivePercentagePointStepsAndPersistsTheSnappedValue() {
        val prefs = MemoryPrefs()
        val c = SoundControls(prefs)
        for ((requested, expected) in listOf(.024f to 0f, .026f to .05f, .273f to .25f,
            -.273f to -.25f, -.98f to -1f, .98f to 1f)) {
            c.setBalance(requested)
            assertEquals(expected, c.state.value.balance, 1e-6f)
            assertEquals(expected, SoundControls(prefs).state.value.balance, 1e-6f)
        }
    }

    @Test fun legacyPitchAndBalanceAreClampedAndSnappedWithoutDiscardingEq() {
        val c = SoundControls(MemoryPrefs(mutableMapOf("pitch" to -6f, "balance" to .273f, "gain0" to 3f)))
        assertEquals(-4f, c.state.value.pitchSemitones, 0f)
        assertEquals(.25f, c.state.value.balance, 1e-6f)
        assertEquals(3f, c.state.value.gainsDb[0], 0f)
        c.restore(SoundSettings(pitchSemitones = 6f, balance = -.273f))
        assertEquals(4f, c.state.value.pitchSemitones, 0f)
        assertEquals(-.25f, c.state.value.balance, 1e-6f)
    }

    @Test fun nonFiniteAndBadIndexAreIgnored() {
        val c = SoundControls(MemoryPrefs())
        c.setBand(1, 3f); c.setPitch(2f); c.setBalance(.5f)
        val before = c.state.value
        c.setBand(1, Float.NaN); c.setBand(2, Float.POSITIVE_INFINITY); c.setBand(-1, 5f); c.setBand(5, 5f)
        c.setPitch(Float.NaN); c.setBalance(Float.NEGATIVE_INFINITY)
        assertEquals(before, c.state.value)
    }

    @Test fun settingABandEnablesTheEqButPitchAndBalanceDoNot() {
        val c = SoundControls(MemoryPrefs())
        c.setPitch(2f); c.setBalance(.3f)
        assertFalse(c.state.value.enabled)
        c.setBand(0, 4f)
        assertTrue(c.state.value.enabled)
        c.setEnabled(false)
        assertEquals("disabling keeps the gains", 4f, c.state.value.gainsDb[0])
    }

    @Test fun settingsPersistAcrossInstances() {
        val prefs = MemoryPrefs()
        SoundControls(prefs).apply { setBand(2, -5.5f); setBand(4, 3f); setPitch(-2.5f); setBalance(.25f) }
        val s = SoundControls(prefs).state.value
        assertTrue(s.enabled)
        assertEquals(listOf(0f, 0f, -5.5f, 0f, 3f), s.gainsDb)
        assertEquals(-2.5f, s.pitchSemitones); assertEquals(.25f, s.balance)
    }

    @Test fun corruptStoredValuesAreSanitizedOnLoad() {
        val prefs = MemoryPrefs(mutableMapOf("enabled" to true, "gain0" to 500f, "gain1" to Float.NaN, "pitch" to 90f, "balance" to Float.NaN))
        val s = SoundControls(prefs).state.value
        assertEquals(12f, s.gainsDb[0]); assertEquals(0f, s.gainsDb[1])
        assertEquals(4f, s.pitchSemitones); assertEquals(0f, s.balance)
    }

    @Test fun resetReturnsEverythingToUnityAndPersistsIt() {
        val prefs = MemoryPrefs()
        val c = SoundControls(prefs)
        c.setBand(0, 8f); c.setPitch(3f); c.setBalance(-.5f)
        c.reset()
        assertEquals(SoundSettings(), c.state.value)
        assertEquals(SoundSettings(), SoundControls(prefs).state.value)
    }

    @Test fun pitchFactorIsEqualTemperament() {
        assertEquals(2f, SoundSettings(pitchSemitones = 12f).pitchFactor, 1e-5f)
        assertEquals(1.4142135f, SoundSettings(pitchSemitones = 6f).pitchFactor, 1e-5f)
        assertEquals(0.7071068f, SoundSettings(pitchSemitones = -6f).pitchFactor, 1e-5f)
    }

    @Test fun loudnessPersistsGloballyAcrossLocalOutputsAndUnknownRoutes() {
        val prefs = MemoryPrefs()
        val controls = SoundControls(prefs)
        controls.setPerOutput(true)
        controls.setOutput(EqualizerOutput("bluetooth:buds", "Buds"))
        controls.setLoudness(3)
        assertFalse(controls.state.value.enabled)
        assertEquals(3, SoundControls(prefs).state.value.loudnessLevel)
        for (output in listOf(
            null,
            EqualizerOutput("bluetooth:buds", "Buds"),
            EqualizerOutput("shared:bluetooth", "Bluetooth"),
            EqualizerOutput("builtin:earpiece", "Earpiece"),
            EqualizerOutput("builtin:speaker", "Built-in speaker"),
            EqualizerOutput("shared:wired", "Wired headphones"),
            EqualizerOutput("shared:usb:headset", "USB headset"),
        )) {
            controls.setOutput(output)
            assertEquals(3, controls.state.value.loudnessLevel)
            assertEquals(3, controls.globalSettings().loudnessLevel)
        }
        controls.setPerOutput(false)
        assertEquals(3, controls.state.value.loudnessLevel)
        controls.setLoudness(99)
        assertEquals(5, controls.state.value.loudnessLevel)
        controls.setLoudness(-1)
        assertEquals(0, SoundControls(prefs).state.value.loudnessLevel)
        controls.restore(SoundSettings(loudnessLevel = 4))
        controls.setOutput(EqualizerOutput("bluetooth:other", "Other"))
        assertEquals(4, controls.state.value.loudnessLevel)
        assertEquals(4, SoundControls(prefs).globalSettings().loudnessLevel)
        controls.reset()
        assertEquals(0, controls.state.value.loudnessLevel)
    }

    private val buds = EqualizerOutput("bluetooth:buds", "Buds")
    private val car = EqualizerOutput("bluetooth:car", "Car")

    @Test fun perOutputIsOffByDefaultAndLegacyPrefsStayGlobal() {
        val prefs = MemoryPrefs(mutableMapOf("enabled" to true, "gain0" to 4f, "pitch" to 1f))
        val c = SoundControls(prefs)
        assertFalse(c.perOutput.value)
        c.setOutput(buds)
        assertEquals(4f, c.state.value.gainsDb[0])
        c.setBand(1, 3f)
        assertEquals(3f, c.globalSettings().gainsDb[1])
        assertFalse(prefs.values.containsKey("output_profiles"))
    }

    @Test fun devicesKeepSeparateProfilesSeededFromGlobalAndSurviveReconnectAndRestart() {
        val prefs = MemoryPrefs()
        val c = SoundControls(prefs)
        c.setBand(0, 2f)
        c.setPerOutput(true)
        c.setOutput(buds)
        assertEquals("first encounter seeds from global", 2f, c.state.value.gainsDb[0])
        c.setBand(0, 9f)
        c.setOutput(car)
        assertEquals(2f, c.state.value.gainsDb[0])
        c.setBand(0, -4f); c.setEnabled(false)
        c.setOutput(buds)
        assertEquals(9f, c.state.value.gainsDb[0]); assertTrue(c.state.value.enabled)
        assertEquals("global untouched by device edits", 2f, c.globalSettings().gainsDb[0])

        val again = SoundControls(prefs)
        assertTrue(again.perOutput.value)
        again.setOutput(car)
        assertEquals(-4f, again.state.value.gainsDb[0]); assertFalse(again.state.value.enabled)
        again.setOutput(buds)
        assertEquals(9f, again.state.value.gainsDb[0])
    }

    @Test fun balanceAndPitchProfilesSurviveReconnectRestartAndToggle() {
        val prefs = MemoryPrefs(mutableMapOf("balance" to .2f))
        val c = SoundControls(prefs)
        c.setPerOutput(true); c.setOutput(buds)
        c.setPitch(2f); c.setBalance(.5f)
        c.setOutput(car)
        assertEquals(0f, c.state.value.pitchSemitones)
        assertEquals(.2f, c.state.value.balance)
        c.setBalance(-.3f); c.setPitch(-1f)
        c.setOutput(buds)
        assertEquals(.5f, c.state.value.balance)
        assertEquals(2f, c.state.value.pitchSemitones)
        c.setPerOutput(false)
        assertEquals(.2f, c.state.value.balance)
        c.setPerOutput(true)
        assertEquals(.5f, c.state.value.balance)
        val restarted = SoundControls(prefs)
        restarted.setOutput(car)
        assertEquals(-.3f, restarted.state.value.balance)
        assertEquals(-1f, restarted.state.value.pitchSemitones)
        restarted.setOutput(buds)
        assertEquals(.5f, restarted.state.value.balance)
        assertEquals(2f, restarted.state.value.pitchSemitones)
    }

    @Test fun legacyEqProfileInheritsGlobalBalanceWithoutLosingEq() {
        val prefs = MemoryPrefs(mutableMapOf(
            "balance" to .4f, "pitch" to 2f, "per_output" to true,
            "output_profiles" to """{"bluetooth:buds":{"enabled":true,"gainsDb":[3,0,0,0,0]}}""",
        ))
        val c = SoundControls(prefs)
        c.setOutput(buds)
        assertEquals(.4f, c.state.value.balance)
        assertEquals(3f, c.state.value.gainsDb[0])
        c.setBalance(-.6f)
        c.setOutput(null)
        c.setBalance(.9f)
        assertEquals(.4f, c.state.value.balance)
        assertEquals(.4f, c.globalSettings().balance)
        c.setOutput(buds)
        assertEquals(-.6f, c.state.value.balance)
        assertEquals(3f, c.state.value.gainsDb[0])
        assertEquals(2f, c.state.value.pitchSemitones)
    }

    @Test fun switchingOffRestoresGlobalEqAndSwitchingOnRetainsProfiles() {
        val c = SoundControls(MemoryPrefs())
        c.setBand(0, 1f)
        c.setPerOutput(true); c.setOutput(buds)
        c.setBand(0, 8f)
        c.setPerOutput(false)
        assertEquals(1f, c.state.value.gainsDb[0])
        c.setBand(0, 2f)
        assertEquals(2f, c.globalSettings().gainsDb[0])
        c.setPerOutput(true)
        assertEquals("profile retained", 8f, c.state.value.gainsDb[0])
    }

    @Test fun unknownRouteCannotOverwriteGlobalOrProfileEq() {
        val prefs = MemoryPrefs()
        val c = SoundControls(prefs)
        c.setBand(0, 3f)
        c.setPerOutput(true); c.setOutput(buds); c.setBand(0, 7f)
        c.setOutput(null)
        assertEquals("unknown route shows global", 3f, c.state.value.gainsDb[0])
        c.setBand(0, -9f); c.setEnabled(false); c.setPitch(1.5f)
        assertEquals(3f, c.globalSettings().gainsDb[0]); assertTrue(c.globalSettings().enabled)
        assertEquals(3f, c.state.value.gainsDb[0])
        assertEquals("unknown route cannot overwrite pitch defaults", 0f, c.state.value.pitchSemitones)
        c.setOutput(buds)
        assertEquals(7f, c.state.value.gainsDb[0])
        assertEquals(3f, SoundControls(prefs).globalSettings().gainsDb[0])
    }

    @Test fun restoreReplacesGlobalDefaultsButKeepsDeviceProfiles() {
        val c = SoundControls(MemoryPrefs())
        c.setPerOutput(true); c.setOutput(buds); c.setBand(0, 6f)
        c.restore(SoundSettings(enabled = true, gainsDb = listOf(1f, 0f, 0f, 0f, 0f), pitchSemitones = 2f, balance = .4f))
        assertEquals(1f, c.globalSettings().gainsDb[0]); assertEquals(2f, c.globalSettings().pitchSemitones)
        assertEquals("active profile kept", 6f, c.state.value.gainsDb[0])
        assertEquals(0f, c.state.value.pitchSemitones); assertEquals(0f, c.state.value.balance)
        c.setOutput(car)
        assertEquals("new device seeds from restored defaults", 1f, c.state.value.gainsDb[0])
        assertEquals(.4f, c.state.value.balance)
    }

    @Test fun resetInPerOutputModeFlattensActiveProfileOnly() {
        val c = SoundControls(MemoryPrefs())
        c.setBand(0, 5f)
        c.setPerOutput(true); c.setOutput(buds); c.setBand(0, 8f)
        c.setOutput(car); c.setBand(0, 4f)
        c.setOutput(buds)
        c.reset()
        assertEquals(SoundSettings(), c.state.value)
        assertEquals(5f, c.globalSettings().gainsDb[0])
        c.setOutput(car)
        assertEquals(4f, c.state.value.gainsDb[0])
    }

    @Test fun malformedStoredProfilesAreSanitizedOrIgnored() {
        val bad = MemoryPrefs(mutableMapOf("output_profiles" to "{not json", "per_output" to true))
        val c = SoundControls(bad)
        c.setOutput(buds)
        assertEquals(SoundSettings(), c.state.value)

        val odd = MemoryPrefs(mutableMapOf(
            "per_output" to true,
            "output_profiles" to "{\"bluetooth:buds\":{\"enabled\":true,\"gainsDb\":[99,-99,1],\"extra\":1}}",
        ))
        val s = SoundControls(odd).apply { setOutput(buds) }.state.value
        assertTrue(s.enabled)
        assertEquals(listOf(12f, -12f, 1f, 0f, 0f), s.gainsDb)
    }
}
