package app.mybooks

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.ui.ProfileScreen
import app.mybooks.ui.SettingsPanel
import app.mybooks.updates.ProfileUpdateCard
import app.mybooks.updates.UpdateManifest
import org.junit.*
import org.junit.Assume.assumeTrue

/** Synthetic release fixture embedded in the complete Profile surface, never a live update claim. */
class ProfileListenerRefinementsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private var original: ListeningSettings? = null
    @Before fun setup() {
        assumeTrue(app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa"))
        original = app.preferences.state.value
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
    }
    @After fun cleanup() { original?.let(app.preferences::update) }
    @Test fun profileUpdateDisclosureAndPeriodSelection() {
        val release = UpdateManifest(1, "no.nixo.kvekk", 999999, "2099.01.01", "https://example.invalid/release", "https://example.invalid/update.apk")
        var opened = ""
        compose.setContent { DesignComponent(ThemeMode.LIGHT) {
            Column {
                Text("Sample release for UI review")
                ProfileScreen(onPage = {}, onImport = {}, onLink = {}, updateNotice = {
                    ProfileUpdateCard(release, "## Sample release\n- Improved sample listening controls.\n- Kept sample books and progress.\n- This is fixture data for layout review.") { opened = it }
                })
            }
        } }
        DesignCapture.awaitDisplayed(compose, hasText("Update available"))
        assertUpdateGeometry(expanded = false)
        DesignCapture.capture(compose, "profile-update-collapsed-sample-light", hasText("Update available"), "Full Profile surface with explicitly labeled synthetic release", ThemeMode.LIGHT, "listener-refinements")
        compose.onNodeWithContentDescription("Release notes").performClick()
        compose.onNodeWithContentDescription("Collapse release notes").assertIsDisplayed()
        assertUpdateGeometry(expanded = true)
        DesignCapture.capture(compose, "profile-update-expanded-sample-light", hasContentDescription("Collapse release notes"), "Expanded real-shaped synthetic release notes in Profile", ThemeMode.LIGHT, "listener-refinements")
        compose.onNodeWithText("Update", useUnmergedTree = false).performClick()
        Assert.assertEquals(release.apkUrl, opened)
        compose.onNodeWithContentDescription("Collapse release notes").performClick()
        compose.onNodeWithText("last 7 days").performClick()
        compose.onNodeWithText("Last 30 days").performClick()
        compose.onNodeWithText("last 30 days").assertIsDisplayed()
        compose.onNodeWithText("last 30 days").performClick()
        compose.onNodeWithText("Last 6 months").performClick()
        compose.onNodeWithText("last 6 months").assertIsDisplayed()
        compose.onNodeWithText("last 6 months").performClick()
        compose.onNodeWithText("Last 12 months").performClick()
        compose.onNodeWithText("last 12 months").assertIsDisplayed()
        compose.onNodeWithText("last 12 months").performClick()
        compose.onNodeWithText("This year").performClick()
        compose.onNodeWithText("this year").assertIsDisplayed()
        DesignCapture.capture(compose, "profile-year-sample-light", hasText("this year"), "Profile selected yearly period with empty activity", ThemeMode.LIGHT, "listener-refinements")
    }
    /** Relative edge checks catch the previous header-chevron layout without pixel snapshots. */
    private fun assertUpdateGeometry(expanded: Boolean) {
        val density = compose.activity.resources.displayMetrics.density
        fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val card = bounds("profile-update-card")
        val action = bounds("profile-update-action")
        val notes = bounds("profile-update-notes")
        val disclosure = bounds("profile-update-disclosure")
        val tolerance = 2f * density
        Assert.assertEquals("Update stays at the card content's trailing edge", card.right - 12f * density, action.right, tolerance)
        Assert.assertEquals("Chevron stays at the same trailing edge", action.right, disclosure.right, tolerance)
        Assert.assertEquals("Chevron stays at the bottom content edge", card.bottom - 12f * density, disclosure.bottom, tolerance)
        Assert.assertTrue("Chevron belongs below the header", disclosure.top >= action.bottom)
        Assert.assertTrue("Notes do not overlap the disclosure touch target", notes.right <= disclosure.left - 8f * density + tolerance)
        Assert.assertTrue("Disclosure keeps its native touch height", disclosure.height >= 48f * density - tolerance)
        Assert.assertTrue("Expanded notes still finish above the card inset", notes.bottom <= disclosure.bottom + tolerance)
        if (!expanded) Assert.assertTrue("Collapsed update card stays compact", card.height <= 136f * density)
    }
    @Test fun updateSettingPersistsOff() {
        compose.setContent { DesignComponent(ThemeMode.LIGHT) {
            val settings by app.preferences.state.collectAsState()
            SettingsPanel(settings, torBoxConnected = false, onTorBoxConnect = {}, onTorBoxDisconnect = {}, onUpdate = app.preferences::update, onFolder = {}, onScan = {})
        } }
        if (!app.preferences.state.value.showUpdateNotice) compose.runOnIdle { app.preferences.update(app.preferences.state.value.copy(showUpdateNotice = true)) }
        compose.onNodeWithText("Show app updates").assertIsDisplayed()
        compose.onAllNodes(isToggleable()).onLast().performClick()
        compose.runOnIdle { Assert.assertFalse(Preferences(app).state.value.showUpdateNotice) }
    }
}
