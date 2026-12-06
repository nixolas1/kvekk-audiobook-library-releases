package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Resume is exercised against the production clock observer with a deterministic local date. */
class ReleaseCalendarLifecycleTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun returningNextDayUpdatesDateAndReconcilesEvenWithoutNewReleaseData() {
        lateinit var registry: LifecycleRegistry
        val owner = object : LifecycleOwner { override val lifecycle: Lifecycle get() = registry }
        var now = ZonedDateTime.parse("2026-11-09T12:00:00+01:00[Europe/Oslo]")
        val refreshes = AtomicInteger()
        compose.runOnUiThread { registry = LifecycleRegistry(owner).apply { currentState = Lifecycle.State.RESUMED } }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                val today = rememberReleaseCalendar(now = { now }, onRefresh = { refreshes.incrementAndGet() })
                Text(today.toString())
            }
        }
        compose.waitUntil { refreshes.get() >= 1 }
        compose.onNodeWithText("2026-11-09").assertExists()
        val before = refreshes.get()
        compose.runOnIdle { registry.currentState = Lifecycle.State.CREATED; now = now.plusDays(1) }
        compose.runOnIdle { registry.currentState = Lifecycle.State.RESUMED }
        compose.waitUntil { refreshes.get() > before }
        compose.onNodeWithText("2026-11-10").assertExists()
        val afterDateChange = refreshes.get()
        compose.runOnIdle { registry.currentState = Lifecycle.State.CREATED }
        compose.runOnIdle { registry.currentState = Lifecycle.State.RESUMED }
        compose.waitUntil { refreshes.get() > afterDateChange }
        assertTrue(refreshes.get() >= 3) // Also reconciles same-day Settings returns.
    }
}
