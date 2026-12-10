package app.mybooks

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.data.Preferences
import app.mybooks.data.ListeningSettings
import app.mybooks.data.ThemeMode
import app.mybooks.ui.AppTheme
import app.mybooks.ui.PlayerPreferencesSheet
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

class PlayerPreferencesLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private fun shot(name: String) {
        compose.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(compose.activity.getExternalFilesDir(null), "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    @Test fun enhancedAudioIsExplicitDefaultOffAndPersists() {
        org.junit.Assume.assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        val context = compose.activity
        val name = "native-opt-in-fixture-${java.util.UUID.randomUUID()}"
        try {
            val prefs = context.getSharedPreferences(name, android.content.Context.MODE_PRIVATE)
            val first = app.mybooks.downloads.audible.NativeAudiblePreference(prefs)
            org.junit.Assert.assertFalse(first.enabled)
            first.setEnabled(true)
            assertTrue(app.mybooks.downloads.audible.NativeAudiblePreference(prefs).enabled)
        } finally { context.deleteSharedPreferences(name) }
        val preference = app.mybooks.downloads.audible.NativeAudiblePreference.get(context)
        val original = preference.enabled
        try {
            preference.setEnabled(false)
            compose.setContent { AppTheme(ThemeMode.DARK) {
                Surface(Modifier.fillMaxSize()) { Box(Modifier.safeDrawingPadding()) {
                    app.mybooks.ui.SettingsPanel(ListeningSettings(), "Downloads", false, {}, {}, {}, {}, {})
                } }
            } }
            compose.onNodeWithContentDescription("Enhanced Audible audio").assertIsOff().performClick().assertIsOn()
            compose.runOnIdle { assertTrue(preference.enabled) }
            compose.onNodeWithText("New downloads only; availability depends on the book and your Audible account.").assertIsDisplayed()
            shot("enhanced-audible-opt-in")
        } finally { preference.setEnabled(original) }
    }

    @Test fun coverOptionsDescribeTheCurrentGlobalVisibilityAndDismissCleanly() {
        var hidden by mutableStateOf(false)
        var dismissed = 0
        var picked = 0
        var details = 0
        compose.setContent { AppTheme(ThemeMode.LIGHT) {
            app.mybooks.ui.PlayerCoverOptionsDialog(hidden, { dismissed++ }, { picked++ }, { hidden = !hidden }, onOpenBookDetails = { details++ })
        } }
        compose.onNodeWithText("Open book details").performClick()
        compose.onNodeWithText("Hide title and author").performClick()
        compose.onNodeWithText("Show title and author").assertIsDisplayed()
        compose.onNodeWithText("Change cover").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertTrue(hidden); assertEquals(1, picked); assertEquals(1, details); assertEquals(1, dismissed) }
    }

    @Test fun displayMetadataSwitchPreservesTheStoredInversePreference() {
        org.junit.Assume.assumeTrue(compose.activity.packageName == "app.mybooks.coverfeedback.discoveryqa" ||
            compose.activity.packageName == "app.mybooks.redesignqa")
        var saved by mutableStateOf(ListeningSettings(hideNowPlayingMetadata = true))
        compose.setContent { AppTheme(ThemeMode.LIGHT) {
            Surface(Modifier.fillMaxSize()) { Box(Modifier.safeDrawingPadding()) {
                app.mybooks.ui.SettingsPanel(saved, "Appearance & storage", false, {}, {}, { saved = it }, {}, {})
            } }
        } }
        val display = compose.onNodeWithContentDescription("Display book name and author in player")
        display.assertIsOff().performClick().assertIsOn()
        compose.runOnIdle { assertEquals(false, saved.hideNowPlayingMetadata) }
        display.performClick().assertIsOff()
        compose.runOnIdle { assertEquals(true, saved.hideNowPlayingMetadata) }
        shot("display-book-metadata-positive-setting")
    }

    @Test fun coverColorSwitchDefaultsOnAndCanBeReenabled() {
        org.junit.Assume.assumeTrue(compose.activity.packageName == "app.mybooks.coverfeedback.discoveryqa" ||
            compose.activity.packageName == "app.mybooks.redesignqa")
        var saved by mutableStateOf(ListeningSettings())
        compose.setContent { AppTheme(ThemeMode.LIGHT) {
            Surface(Modifier.fillMaxSize()) { Box(Modifier.safeDrawingPadding()) {
                app.mybooks.ui.SettingsPanel(saved, "Appearance & storage", false, {}, {}, { saved = it }, {}, {})
            } }
        } }
        val colors = compose.onNodeWithContentDescription("Use cover colors in player")
        colors.performScrollTo().assertIsOn().performClick().assertIsOff()
        compose.runOnIdle { assertEquals(false, saved.playerArtworkGradient) }
        colors.performClick().assertIsOn()
        compose.runOnIdle { assertTrue(saved.playerArtworkGradient) }
    }

    @Test fun protectedOfflineRenewalIsExplicitAndDisabledWhilePending() {
        org.junit.Assume.assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        var renewing by mutableStateOf(false)
        var requested = 0
        compose.setContent { AppTheme(ThemeMode.DARK) {
            PlayerPreferencesSheet(ListeningSettings(), {}, {}, {}, onRenewOfflineAccess = {
                requested++; renewing = true
            }, renewingOfflineAccess = renewing)
        } }
        compose.onNodeWithText("Renew offline access").assertIsDisplayed().performClick()
        compose.onNodeWithText("Renewing offline access…").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(1, requested) }
        shot("native-offline-renewal-pending")
    }

    @Test fun ordinaryPlayerSettingsHaveNoOfflineRenewalAction() {
        compose.setContent { AppTheme(ThemeMode.DARK) {
            PlayerPreferencesSheet(ListeningSettings(), {}, {}, {})
        } }
        compose.onNodeWithText("Renew offline access").assertDoesNotExist()
    }

    @Test fun skipRowsShowSavedValuesAndKeepDirectionsIndependent() {
        org.junit.Assume.assumeTrue(compose.activity.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa"))
        val preference = app.mybooks.playback.SeekPreference.get(compose.activity)
        val original = preference.current
        try {
            preference.update(app.mybooks.playback.SeekIntervals(20, 30))
            compose.setContent { AppTheme(ThemeMode.DARK) {
                PlayerPreferencesSheet(ListeningSettings(), {}, {}, {})
            } }
            compose.onNodeWithContentDescription("Manual rewind: Back 20 s").performScrollTo().performClick()
            app.mybooks.playback.SeekPreference.OPTIONS.forEach { seconds ->
                compose.onNodeWithText("Back $seconds s").assertIsDisplayed()
            }
            compose.onNodeWithText("Back 60 s").performClick()
            compose.onNodeWithContentDescription("Manual rewind: Back 60 s").assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(60, preference.current.backSeconds)
                assertEquals(30, preference.current.forwardSeconds)
            }
            compose.onNodeWithContentDescription("Manual forward: Forward 30 s").performClick()
            compose.onNodeWithText("Cancel").performClick()
            compose.runOnIdle { assertEquals(30, preference.current.forwardSeconds) }
        } finally { preference.update(original) }
    }

    @Test fun settingsGroupRelatedControlsAndKeepChanges() {
        var saved by mutableStateOf(ListeningSettings())
        var displayOpened = false
        compose.setContent { AppTheme(ThemeMode.DARK) {
            PlayerPreferencesSheet(saved, { saved = it }, { displayOpened = true }, {})
        } }
        compose.onNodeWithText("Display").assertIsDisplayed()
        compose.onNodeWithText("Time display").performClick()
        assertTrue(displayOpened)
        compose.onNodeWithText("Rewind on resume").performScrollTo().assertIsDisplayed()
        shot("player-settings-top")
        compose.onAllNodes(hasText("20 min") and hasClickAction()).assertCountEquals(0)
        compose.onNodeWithContentDescription("Default sleep timer duration").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(8f) }
        compose.runOnIdle { assertEquals(60, saved.sleepMinutes) }
        compose.onNodeWithText("Shake or turn to snooze").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Snooze ding").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(false, saved.sleepSnoozeSound) }
        shot("player-settings-timer")
        compose.onNodeWithText("Start at night").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Automatic timer start hour").assertDoesNotExist()
        compose.onNodeWithContentDescription("Black theme at night").assertDoesNotExist()
        compose.onNodeWithContentDescription("Start at night").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Black theme at night").performScrollTo().assertIsOff().performClick()
        compose.runOnIdle { assertTrue(saved.autoSleep); assertTrue(saved.nighttimeBlackTheme) }
        compose.onNodeWithContentDescription("Automatic timer start hour").performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(23f) }
        compose.runOnIdle { assertEquals(23, saved.sleepHour) }
        shot("player-settings-nighttime")
        compose.onNodeWithContentDescription("Start at night").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Black theme at night").assertDoesNotExist()
        compose.onNodeWithContentDescription("Start at night").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Black theme at night").performScrollTo().assertIsOn()
        compose.onNodeWithText("Sleep mode EQ").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Sleep mode pitch").performScrollTo().assertIsDisplayed()
        shot("player-settings-sound")
    }

    @Test fun appearancePreferencesSurviveReload() {
        // Store fixture preferences in the instrumentation package, never the listener's app.
        val context = InstrumentationRegistry.getInstrumentation().context
        val preferences = Preferences(context)
        val original = preferences.state.value
        try {
            context.getSharedPreferences("preferences", android.content.Context.MODE_PRIVATE).edit()
                .remove("playerArtworkGradient").commit()
            assertTrue(Preferences(context).state.value.playerArtworkGradient)
            preferences.update(original.copy(nighttimeBlackTheme = true, hideNowPlayingMetadata = true, playerArtworkGradient = true))
            val restored = Preferences(context).state.value
            assertTrue(restored.nighttimeBlackTheme)
            assertTrue(restored.hideNowPlayingMetadata)
            assertTrue(restored.playerArtworkGradient)
            assertEquals(original.theme, restored.theme)
            preferences.update(restored.copy(nighttimeBlackTheme = false, hideNowPlayingMetadata = false, playerArtworkGradient = false))
            val disabled = Preferences(context).state.value
            assertEquals(false, disabled.nighttimeBlackTheme)
            assertEquals(false, disabled.hideNowPlayingMetadata)
            assertEquals(false, disabled.playerArtworkGradient)
        } finally {
            preferences.update(original)
        }
    }

}
