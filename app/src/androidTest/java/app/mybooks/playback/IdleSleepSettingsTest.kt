package app.mybooks.playback

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.Preferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class IdleSleepSettingsTest {
    @Test fun quickIdlePreferenceTransitionsRearmWithoutServiceOrClock() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "idle-sleep-test-${UUID.randomUUID()}"
        val context = object : ContextWrapper(base) {
            override fun getSharedPreferences(ignored: String, mode: Int) = base.getSharedPreferences(name, mode)
        }
        try {
            val preferences = Preferences(context)
            val enabled = preferences.state.value.copy(autoSleep = true, autoSleepOnlyWhileCharging = true)
            preferences.update(enabled)
            val window = AutomaticSleepWindow(true, true)
            val night = "2026-12-07"
            preferences.observeUpdates { window.observeSettings(it, idle = true) }
            window.consume(night)
            preferences.update(enabled)
            assertFalse(window.available(night))
            preferences.update(enabled.copy(autoSleep = false))
            preferences.update(enabled)
            assertTrue(window.available(night))
            window.consume(night)
            preferences.update(enabled.copy(autoSleepOnlyWhileCharging = false))
            preferences.update(enabled)
            assertTrue(window.available(night))
        } finally {
            base.deleteSharedPreferences(name)
        }
    }
}
