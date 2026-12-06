package app.mybooks.ui

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.playback.SoundControls
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.DiscoveryTarget
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Offline component fixtures rendered as complete native sheet windows, not app navigation evidence.
 * Run only in the isolated QA package at normal text size. Optional polishTheme: LIGHT, DARK, BLACK.
 */
class ListenerPolishCaptureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val theme: ThemeMode
        get() = InstrumentationRegistry.getArguments().getString("polishTheme")
            ?.let(ThemeMode::valueOf) ?: ThemeMode.LIGHT

    private fun requireQa() {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        check(compose.activity.resources.configuration.fontScale == 1f)
    }

    private fun capture(name: String, ready: SemanticsMatcher, state: String, fixture: String) {
        DesignCapture.capture(compose, "listener-polish-${theme.name.lowercase()}-$name", ready,
            state, theme, fixtureCase = fixture, captureScope = "full-screen")
    }

    @Test fun offlineAuthorSheet() = related("author", "Morgan Rivers")

    @Test fun offlineSeriesSheet() = related("series", "The Quiet Worlds")

    private fun related(kind: String, name: String) {
        requireQa()
        val titles = listOf("The Lantern Keeper", "A Journey Through Quiet Worlds",
            "The Last Observatory", "Letters from the Far Shore", "The House Beyond the Pines")
        val books = titles.mapIndexed { index, title ->
            CatalogBook("fixture", "listener-polish-$index", title, "Morgan Rivers",
                series = "The Quiet Worlds", durationMs = (index + 4) * 3_600_000L,
                releaseDate = "202${index + 1}-06-12")
        }
        compose.setContent {
            DesignComponent(theme) {
                RelatedBooksSheetContent(DiscoveryTarget(kind, name), books, loading = false,
                    warning = null, following = false, onToggleFollow = {}, onDismiss = {}, onOpenBook = {})
            }
        }
        capture("$kind-sheet", hasContentDescription("Back to book details"),
            "Offline populated $kind component sheet; five sample books; no discovery service or parent navigation",
            "listener-polish-related-component")
    }

    @Test fun equalizerAndHelpDialogs() {
        requireQa()
        val prefs = compose.activity.getSharedPreferences("listener_polish_capture", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val controls = SoundControls(prefs)
        controls.setPitch(-1f)
        controls.setLoudness(2)
        try {
            compose.setContent {
                val settings by controls.state.collectAsState()
                DesignComponent(theme) { EqualizerSheet(settings, controls, sleepMode = true, onDismiss = {}) }
            }
            capture("equalizer", hasContentDescription("About Pitch"),
                "EQ component sheet; sleep mode flag on; pitch -1 semitone; loudness saved at level 2; no output identified",
                "listener-polish-equalizer-component")
            help("Pitch", "pitch-help", dismissWithBack = true)
            compose.onNodeWithContentDescription("About Loudness").performScrollTo()
            help("Loudness", "loudness-help")
            compose.onNodeWithContentDescription("About Remember EQ & balance per output").performScrollTo()
            capture("equalizer-output-memory", hasContentDescription("About Remember EQ & balance per output"),
                "EQ component sheet scrolled to output memory; per-output memory off; no Bluetooth identity claim",
                "listener-polish-equalizer-component")
            help("Remember EQ & balance per output", "output-memory-help")
        } finally {
            prefs.edit().clear().commit()
        }
    }

    private fun help(label: String, name: String, dismissWithBack: Boolean = false) {
        val button = hasContentDescription("About $label") and hasClickAction()
        compose.onNode(button).performClick()
        val dismiss = hasText("Got it") and hasClickAction()
        capture(name, dismiss, "Native $label help dialog over EQ component fixture",
            "listener-polish-equalizer-help-component")
        if (dismissWithBack) DesignCapture.pressBack() else compose.onNode(dismiss).performClick()
        compose.onNode(dismiss).assertDoesNotExist()
        compose.onNode(button).assertIsDisplayed()
    }
}
