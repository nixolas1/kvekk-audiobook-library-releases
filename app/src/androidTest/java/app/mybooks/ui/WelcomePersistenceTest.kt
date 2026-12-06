package app.mybooks.ui

import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.WelcomePreferences
import app.mybooks.sources.DiscoverySelection
import org.junit.Assert.*
import org.junit.Test

/** Dedicated preference files only: never clears a listener's app, settings, accounts or library. */
class WelcomePersistenceTest {
    @Test fun wizardAndSelectionSurviveNewStoreInstances() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "welcome-fixture-${java.util.UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(name, 0)
        try {
            prefs.edit().putString("disposition", "pending").commit()
            val first = WelcomePreferences(context, prefs)
            first.step(3); first.saveDraft(setOf("goodreads"))
            val restored = WelcomePreferences(context, prefs)
            assertEquals(3, restored.state.value.step)
            assertTrue(restored.state.value.pending)
            assertEquals(setOf("goodreads"), restored.draft())
            restored.finish(skipped = true)
            assertEquals("skipped", WelcomePreferences(context, prefs).state.value.disposition)
            val selection = DiscoverySelection(context, prefs)
            assertNull(selection.state.value)
            selection.update(emptySet())
            assertEquals(emptySet<String>(), DiscoverySelection(context, prefs).state.value)
            selection.update(setOf("audible"))
            assertEquals(setOf("audible"), DiscoverySelection(context, prefs).state.value)
        } finally { context.deleteSharedPreferences(name) }
    }
    @Test fun oldFivePageProgressMigratesOnceWithoutResettingDisposition() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (oldStep in 0..4) {
            val name = "welcome-migration-${java.util.UUID.randomUUID()}"
            val prefs = context.getSharedPreferences(name, 0)
            try {
                prefs.edit().putString("disposition", "pending").putInt("step", oldStep).commit()
                val migrated = WelcomePreferences(context, prefs)
                assertEquals(minOf(oldStep, 3), migrated.state.value.step)
                assertEquals(2, prefs.getInt("stepSchema", 0))
                assertEquals("pending", migrated.state.value.disposition)
                assertEquals(migrated.state.value, WelcomePreferences(context, prefs).state.value)
                migrated.step(3)
                assertEquals(3, WelcomePreferences(context, prefs).state.value.step)
                migrated.finish(skipped = true)
                assertEquals("skipped", WelcomePreferences(context, prefs).state.value.disposition)
            } finally { context.deleteSharedPreferences(name) }
        }
    }

}
