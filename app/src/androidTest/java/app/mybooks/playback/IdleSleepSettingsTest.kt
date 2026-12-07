package app.mybooks.playback

import android.content.Context
import android.content.ContextWrapper
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.Preferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class IdleSleepSettingsTest {
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun backgroundRestoreThenMainUpdateRetainsOrderAndPlayerThread() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val base = instrumentation.targetContext
        val name = "thread-sleep-test-${UUID.randomUUID()}"
        val context = object : ContextWrapper(base) {
            override fun getSharedPreferences(ignored: String, mode: Int) = base.getSharedPreferences(name, mode)
        }
        val preferences = Preferences(context)
        val enabled = preferences.state.value.copy(autoSleep = true, autoSleepOnlyWhileCharging = true)
        preferences.update(enabled)
        lateinit var player: ExoPlayer
        lateinit var controller: SleepController
        lateinit var window: AutomaticSleepWindow
        try {
            instrumentation.runOnMainSync {
                player = ExoPlayer.Builder(context).build()
                controller = SleepController(context, preferences)
                controller.attach(player)
                window = SleepController::class.java.getDeclaredField("automaticWindow").let {
                    it.isAccessible = true
                    it.get(controller) as AutomaticSleepWindow
                }
                window.consume("night")
                var failure: Throwable? = null
                val restore = Thread {
                    try { preferences.update(enabled.copy(autoSleep = false, playbackSpeed = .8f)) }
                    catch (error: Throwable) { failure = error }
                }
                restore.start()
                restore.join()
                assertNull("Background restore must not access ExoPlayer", failure)
                // This main update must enqueue behind the IO update, rather than overtake it.
                preferences.update(enabled.copy(playbackSpeed = 1.4f))
                assertFalse(window.available("night"))
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                assertTrue("The queued off/on pair must rearm the consumed window", window.available("night"))
                assertEquals(1.4f, player.playbackParameters.speed, .001f)
            }
        } finally {
            instrumentation.runOnMainSync { controller.detach(); player.release() }
            base.deleteSharedPreferences(name)
        }
    }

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
            val observer: (app.mybooks.data.ListeningSettings) -> Unit = { window.observeSettings(it, idle = true) }
            preferences.observeUpdates(observer)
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
            assertNotNull(observer)
        } finally {
            base.deleteSharedPreferences(name)
        }
    }
}
