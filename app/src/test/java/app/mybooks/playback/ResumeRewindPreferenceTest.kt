package app.mybooks.playback

import android.content.SharedPreferences
import android.content.Context
import android.content.ContextWrapper
import org.junit.Assert.*
import org.junit.Test

class ResumeRewindPreferenceTest {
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

    @Test fun `existing enabled and maximum migrate without resetting choice`() {
        val prefs = MemoryPrefs(mutableMapOf("dynamic_enabled" to false, "dynamic_max_seconds" to 45))
        val value = ResumeRewindPreference(prefs).profile
        assertFalse(value.enabled)
        assertEquals(45, value.maxSeconds)
        assertEquals(60, value.maxPauseMinutes)
    }

    @Test fun `legacy amounts migrate and legacy off remains disabled`() {
        val prefs = MemoryPrefs(mutableMapOf("seconds" to 0, "amount_0" to 15, "amount_1" to 20))
        val value = ResumeRewindPreference(prefs).profile
        assertFalse(value.enabled)
        assertEquals(20, value.maxSeconds)
        assertEquals(60, value.maxPauseMinutes)
    }

    @Test fun `pause interval persists and out of range values are clamped`() {
        val prefs = MemoryPrefs()
        val preference = ResumeRewindPreference(prefs)
        preference.profile = ResumeRewindProfile(true, 20, 15)
        assertEquals(ResumeRewindProfile(true, 20, 15), ResumeRewindPreference(prefs).profile)
        preference.profile = ResumeRewindProfile(true, 100, 300)
        assertEquals(ResumeRewindProfile(true, 60, 300), preference.profile)
        preference.profile = ResumeRewindProfile(true, -5, 1000)
        assertEquals(ResumeRewindProfile(true, 0, 720), preference.profile)
        prefs.values["dynamic_max_pause_minutes"] = -10
        assertEquals(15, preference.profile.maxPauseMinutes)
    }

    @Test fun `snapMaxPauseMinutes clamps and rounds to nearest fifteen minute increment`() {
        assertEquals(15, ResumeRewind.snapMaxPauseMinutes(0))
        assertEquals(15, ResumeRewind.snapMaxPauseMinutes(-10))
        assertEquals(15, ResumeRewind.snapMaxPauseMinutes(15))
        assertEquals(15, ResumeRewind.snapMaxPauseMinutes(22))
        assertEquals(30, ResumeRewind.snapMaxPauseMinutes(23))
        assertEquals(45, ResumeRewind.snapMaxPauseMinutes(45))
        assertEquals(705, ResumeRewind.snapMaxPauseMinutes(712))
        assertEquals(720, ResumeRewind.snapMaxPauseMinutes(713))
        assertEquals(720, ResumeRewind.snapMaxPauseMinutes(720))
        assertEquals(720, ResumeRewind.snapMaxPauseMinutes(1000))
    }

    @Test fun `legacy non-fifteen-minute stored pause minutes snap on read`() {
        val prefs = MemoryPrefs(mutableMapOf("dynamic_enabled" to true, "dynamic_max_seconds" to 30, "dynamic_max_pause_minutes" to 5))
        val preference = ResumeRewindPreference(prefs)
        assertEquals(15, preference.profile.maxPauseMinutes)
        prefs.values["dynamic_max_pause_minutes"] = 22
        assertEquals(15, preference.profile.maxPauseMinutes)
        prefs.values["dynamic_max_pause_minutes"] = 23
        assertEquals(30, preference.profile.maxPauseMinutes)
        prefs.values["dynamic_max_pause_minutes"] = 40
        assertEquals(45, preference.profile.maxPauseMinutes)
    }
    @Test fun `both settings entry points share updates without restoring stale fields`() {
        val prefs = MemoryPrefs()
        val context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = prefs
        }
        val profileScreen = ResumeRewindPreference.get(context)
        val playerScreen = ResumeRewindPreference.get(context)
        assertSame(profileScreen, playerScreen)
        playerScreen.profile = playerScreen.profile.copy(maxSeconds = 45, maxPauseMinutes = 15)
        assertEquals(ResumeRewindProfile(true, 45, 15), profileScreen.profileState.value)
        profileScreen.profile = profileScreen.profileState.value.copy(maxSeconds = 20)
        assertEquals(ResumeRewindProfile(true, 20, 15), playerScreen.profileState.value)
    }

}
