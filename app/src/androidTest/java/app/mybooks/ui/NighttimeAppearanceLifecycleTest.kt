package app.mybooks.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.AudiobookApp
import app.mybooks.MainActivityHost
import app.mybooks.R
import app.mybooks.data.ListeningSettings
import app.mybooks.data.ThemeMode
import app.mybooks.playback.AudioService
import app.mybooks.playback.PlaybackConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.time.LocalTime
import java.util.Collections
import java.util.LinkedHashSet
import java.util.concurrent.atomic.AtomicInteger

/** Exercises nighttime theme gating, single active receiver ownership, and lifecycle/clock updates without debug counters. */
class NighttimeAppearanceLifecycleTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun nighttimeGateDisablesClockObserverAndRunsUpdatesOnlyWhenEnabled() {
        val recorder = RecordingTimeReceiverContext(compose.activity)
        lateinit var registry: LifecycleRegistry
        val owner = object : LifecycleOwner { override val lifecycle: Lifecycle get() = registry }
        var settings by mutableStateOf(ListeningSettings(theme = ThemeMode.LIGHT))
        var currentTime = LocalTime.of(21, 59)
        var currentMillis = 0L
        val clockReads = AtomicInteger(0)
        var background = Color.Unspecified
        compose.runOnUiThread { registry = LifecycleRegistry(owner).apply { currentState = Lifecycle.State.STARTED } }
        compose.setContent {
            CompositionLocalProvider(LocalContext provides recorder, LocalLifecycleOwner provides owner) {
                NighttimeAppTheme(
                    settings = settings,
                    now = { clockReads.incrementAndGet(); currentTime },
                    clockMillis = { currentMillis },
                ) {
                    val colors = MaterialTheme.colorScheme
                    SideEffect { background = colors.background }
                    Text("theme-probe")
                }
            }
        }
        compose.onNodeWithText("theme-probe").assertIsDisplayed()
        compose.mainClock.autoAdvance = false

        // Default settings (both false): no receiver, no ticker, selected light theme.
        assertEquals(0, recorder.activeTimeReceivers.size)
        assertEquals(0, clockReads.get())
        assertNotEquals(Color.Black, background)
        compose.mainClock.advanceTimeBy(120_000L)
        assertEquals(0, clockReads.get())

        // Single opt-in (autoSleep only, then nighttimeBlackTheme only): still gated off.
        compose.runOnUiThread { settings = settings.copy(autoSleep = true, nighttimeBlackTheme = false) }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(0, recorder.activeTimeReceivers.size)
        assertEquals(0, clockReads.get())
        compose.runOnUiThread { settings = settings.copy(autoSleep = false, nighttimeBlackTheme = true) }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(0, recorder.activeTimeReceivers.size)
        assertEquals(0, clockReads.get())

        // Both opt-ins enabled: single active receiver, STARTED-only minute ticking.
        compose.runOnUiThread { settings = settings.copy(autoSleep = true, nighttimeBlackTheme = true, sleepHour = 22) }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1, recorder.activeTimeReceivers.size)
        assertNotEquals(Color.Black, background)

        // Stopped (CREATED): minute ticker pauses and does not poll or flip theme.
        compose.runOnUiThread { registry.currentState = Lifecycle.State.CREATED }
        compose.mainClock.advanceTimeByFrame()
        val readsWhileStopped = clockReads.get()
        currentTime = LocalTime.of(22, 0)
        compose.mainClock.advanceTimeBy(120_000L)
        assertEquals(readsWhileStopped, clockReads.get())
        assertNotEquals(Color.Black, background)

        // Back to STARTED at 21:59, then cross the 60 s minute boundary into 22:00.
        currentTime = LocalTime.of(21, 59)
        currentMillis = 0L
        compose.runOnUiThread { registry.currentState = Lifecycle.State.STARTED }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        assertNotEquals(Color.Black, background)
        currentTime = LocalTime.of(22, 0)
        compose.mainClock.advanceTimeBy(59_000L)
        assertNotEquals(Color.Black, background)
        compose.mainClock.advanceTimeBy(1_500L)
        assertEquals(Color.Black, background)

        // ON_RESUME re-evaluates immediately even without leaving STARTED.
        compose.runOnUiThread { registry.currentState = Lifecycle.State.RESUMED }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnUiThread { registry.currentState = Lifecycle.State.STARTED }
        compose.mainClock.advanceTimeByFrame()
        currentTime = LocalTime.of(6, 0)
        compose.runOnUiThread { registry.currentState = Lifecycle.State.RESUMED }
        compose.mainClock.advanceTimeByFrame()
        assertNotEquals(Color.Black, background)

        // ACTION_TIME_CHANGED and ACTION_TIMEZONE_CHANGED update immediately via the active receiver.
        val receiver = recorder.activeTimeReceivers.single()
        currentTime = LocalTime.of(23, 0)
        compose.runOnUiThread { receiver.onReceive(recorder, Intent(Intent.ACTION_TIME_CHANGED)) }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(Color.Black, background)

        currentTime = LocalTime.of(7, 0)
        compose.runOnUiThread { receiver.onReceive(recorder, Intent(Intent.ACTION_TIMEZONE_CHANGED)) }
        compose.mainClock.advanceTimeByFrame()
        assertNotEquals(Color.Black, background)

        // Disabling either opt-in unregisters the receiver and cancels the ticker.
        compose.runOnUiThread { settings = settings.copy(nighttimeBlackTheme = false) }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(0, recorder.activeTimeReceivers.size)
        val readsAfterDisable = clockReads.get()
        compose.mainClock.advanceTimeBy(120_000L)
        assertEquals(readsAfterDisable, clockReads.get())
    }

    @Test fun mainActivityHostComposesSingleNighttimeObserverAcrossLoadingRecoveryAndThemedApp() {
        val recorder = RecordingTimeReceiverContext(compose.activity)
        var ready by mutableStateOf<Boolean?>(null)
        var settings by mutableStateOf(ListeningSettings(theme = ThemeMode.LIGHT))
        var retries = 0
        compose.setContent {
            CompositionLocalProvider(LocalContext provides recorder) {
                MainActivityHost(
                    ready = ready,
                    settings = { settings },
                    onRetry = { retries++ },
                    appContent = { NighttimeAppTheme(settings) { Text("normal-app") } },
                )
            }
        }
        compose.runOnIdle { assertEquals(0, recorder.activeTimeReceivers.size) }

        compose.runOnIdle { settings = settings.copy(autoSleep = true, nighttimeBlackTheme = true) }
        compose.runOnIdle { assertEquals(1, recorder.activeTimeReceivers.size) }

        compose.runOnIdle { ready = false }
        compose.onNodeWithText(compose.activity.getString(R.string.recovery_title)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, recorder.activeTimeReceivers.size) }
        compose.onNodeWithText(compose.activity.getString(R.string.recovery_retry)).performClick()
        compose.runOnIdle { assertEquals(1, retries) }

        compose.runOnIdle { ready = true }
        compose.onNodeWithText("normal-app").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, recorder.activeTimeReceivers.size) }

        compose.runOnIdle { settings = settings.copy(autoSleep = false) }
        compose.runOnIdle { assertEquals(0, recorder.activeTimeReceivers.size) }
        compose.runOnIdle { ready = null }
        compose.runOnIdle { assertEquals(0, recorder.activeTimeReceivers.size) }
        compose.runOnIdle { ready = false }
        compose.runOnIdle { assertEquals(0, recorder.activeTimeReceivers.size) }
    }

    @Test fun launcherAndDirectMyAudiobooksRespectNighttimeGateWithSingleReceiver() {
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName !in setOf("app.mybooks", "no.nixo.kvekk"))
        val originalPreferences = app.preferences.state.value
        val recorder = RecordingTimeReceiverContext(compose.activity)
        var ready by mutableStateOf<Boolean?>(null)
        var useLauncherHost by mutableStateOf(true)
        lateinit var playback: PlaybackConnection
        compose.runOnUiThread { playback = PlaybackConnection(app, initialUiActive = false) }
        try {
            app.preferences.update(originalPreferences.copy(autoSleep = false, nighttimeBlackTheme = false))
            compose.setContent {
                CompositionLocalProvider(LocalContext provides recorder) {
                    if (useLauncherHost) {
                        MainActivityHost(
                            ready = ready,
                            settings = { app.preferences.state.collectAsStateWithLifecycle().value },
                            onRetry = {},
                        ) {
                            MyAudiobooks(app, playback)
                        }
                    } else {
                        MyAudiobooks(app, playback)
                    }
                }
            }
            compose.runOnIdle { assertEquals(0, recorder.activeTimeReceivers.size) }
            compose.runOnIdle { ready = false }
            compose.runOnIdle { assertEquals(0, recorder.activeTimeReceivers.size) }
            compose.runOnIdle { ready = true }
            compose.runOnIdle { assertEquals(0, recorder.activeTimeReceivers.size) }

            app.preferences.update(originalPreferences.copy(autoSleep = true, nighttimeBlackTheme = true))
            compose.waitUntil(5_000) { recorder.activeTimeReceivers.size == 1 }
            compose.runOnIdle { assertEquals(1, recorder.activeTimeReceivers.size) }
            compose.runOnIdle { ready = false }
            compose.runOnIdle { assertEquals(1, recorder.activeTimeReceivers.size) }
            compose.runOnIdle { ready = null }
            compose.runOnIdle { assertEquals(1, recorder.activeTimeReceivers.size) }
            compose.runOnIdle { ready = true }
            compose.runOnIdle { assertEquals(1, recorder.activeTimeReceivers.size) }
            compose.runOnIdle { useLauncherHost = false }
            compose.runOnIdle { assertEquals(1, recorder.activeTimeReceivers.size) }

            app.preferences.update(originalPreferences.copy(autoSleep = true, nighttimeBlackTheme = false))
            compose.waitUntil(5_000) { recorder.activeTimeReceivers.isEmpty() }
            compose.runOnIdle { assertEquals(0, recorder.activeTimeReceivers.size) }
        } finally {
            app.preferences.update(originalPreferences)
            compose.runOnUiThread { playback.release() }
            app.stopService(Intent(app, AudioService::class.java))
        }
    }

    private class RecordingTimeReceiverContext(base: Context) : ContextWrapper(base) {
        private val active = Collections.synchronizedSet(LinkedHashSet<BroadcastReceiver>())
        val activeTimeReceivers: List<BroadcastReceiver> get() = synchronized(active) { active.toList() }

        private fun IntentFilter?.isNighttimeClockFilter(): Boolean =
            this != null &&
                hasAction(Intent.ACTION_TIME_CHANGED) &&
                hasAction(Intent.ACTION_TIMEZONE_CHANGED) &&
                !hasAction(Intent.ACTION_DATE_CHANGED)

        private fun track(receiver: BroadcastReceiver?, filter: IntentFilter?) {
            if (receiver != null && filter.isNighttimeClockFilter()) active.add(receiver)
        }

        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter?): Intent? {
            track(receiver, filter)
            return super.registerReceiver(receiver, filter)
        }

        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter?, flags: Int): Intent? {
            track(receiver, filter)
            return super.registerReceiver(receiver, filter, flags)
        }

        override fun registerReceiver(
            receiver: BroadcastReceiver?,
            filter: IntentFilter?,
            broadcastPermission: String?,
            scheduler: Handler?,
        ): Intent? {
            track(receiver, filter)
            return super.registerReceiver(receiver, filter, broadcastPermission, scheduler)
        }

        override fun registerReceiver(
            receiver: BroadcastReceiver?,
            filter: IntentFilter?,
            broadcastPermission: String?,
            scheduler: Handler?,
            flags: Int,
        ): Intent? {
            track(receiver, filter)
            return super.registerReceiver(receiver, filter, broadcastPermission, scheduler, flags)
        }

        override fun unregisterReceiver(receiver: BroadcastReceiver?) {
            if (receiver != null) active.remove(receiver)
            super.unregisterReceiver(receiver)
        }
    }
}
