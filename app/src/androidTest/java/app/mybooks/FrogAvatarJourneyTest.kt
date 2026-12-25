package app.mybooks

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.ui.FrogAvatar
import app.mybooks.ui.FrogAvatarStore
import app.mybooks.ui.FrogChoice
import app.mybooks.ui.FrogPart
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*

/** Full MainActivity journeys on a disposable, normal-text QA installation only.
 * The dated rows exercise the real ledger and its UI, not audio output. */
@OptIn(ExperimentalTestApi::class)
class FrogAvatarJourneyTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AudiobookApp
    private val ledger get() = ListeningActivityRepository.get(app)
    private val store get() = FrogAvatarStore(app)
    private val book = Book(id = "frog-" + UUID.randomUUID(), title = "The Pond Reader", author = "QA Fixture")
    private var scenario: ActivityScenario<MainActivity>? = null
    private var originalSettings: ListeningSettings? = null
    private var originalLook = FrogAvatar.original
    private var originalAwards: Set<FrogReward> = emptySet()
    private var tracking = true
    private var seeded = false
    private var theme = ThemeMode.LIGHT

    @Before fun prepare() {
        Assume.assumeTrue(app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.frogqa"))
        runBlocking { ledger.checkpoint() }
        check(ledger.state.value.days.isEmpty() && ledger.state.value.completions.isEmpty()) {
            "Use a fresh isolated QA package for the frog fixtures."
        }
        tracking = ledger.state.value.enabled
        originalSettings = app.preferences.state.value
        originalLook = store.read()
        originalAwards = store.rewards.earned
        store.rewards.preferences.edit().clear().commit()
        assertTrue(store.save(FrogAvatar.original))
        ledger.setEnabled(true)
        runBlocking { ledger.checkpoint() }
        app.welcome.finish(skipped = true)
    }

    @After fun restore() {
        val settings = originalSettings ?: return
        scenario?.close()
        runBlocking {
            if (seeded) {
                ledger.clear()
                app.library.dao.removeBook(book)
            }
            ledger.setEnabled(tracking)
            ledger.checkpoint()
        }
        store.rewards.preferences.edit().clear().commit()
        originalAwards.forEach { store.rewards.earn(it) }
        store.save(originalLook)
        app.preferences.update(settings)
    }

    private fun launchProfile() {
        scenario?.close()
        app.preferences.update(app.preferences.state.value.copy(theme = theme, nighttimeBlackTheme = false))
        scenario = ActivityScenario.launch(MainActivity::class.java)
        val profile = hasText("Profile") and hasClickAction()
        DesignCapture.awaitDisplayed(compose, profile)
        compose.onNode(profile).performClick()
        val appearance = hasText("Appearance & storage") and hasClickAction()
        DesignCapture.awaitDisplayed(compose, appearance)
        compose.onAllNodesWithTag("frog-edit").assertCountEquals(0)
        compose.onNode(appearance).performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("frog-edit").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("frog-edit").performScrollTo().assertIsDisplayed()
    }

    private fun capture(name: String, ready: SemanticsMatcher, description: String) {
        DesignCapture.capture(compose, "frog-$name", ready, description, theme, "frog-avatar")
    }

    private fun tap(id: String) {
        val tag = "frog-$id"
        DesignCapture.awaitDisplayed(compose, hasTestTag(tag))
        compose.onNodeWithTag(tag).performClick()
    }

    private fun choose(part: String, choice: String) {
        tap("part-$part")
        val target = hasTestTag("frog-choice-$choice")
        compose.onNodeWithTag("frog-options").performScrollToNode(target)
        compose.onNode(target).assertIsDisplayed().performClick()
        compose.onNode(target).assertIsSelected()
    }

    private fun description(id: String) = compose.onNodeWithTag("frog-$id").fetchSemanticsNode()
        .config[SemanticsProperties.StateDescription]

    @Test fun previewUndoShuffleSaveRelaunchCancelAndReset() {
        launchProfile()
        val original = description("edit")
        tap("edit")
        compose.onNodeWithTag("frog-choice-pond").assertIsSelected()
        compose.onNodeWithTag("frog-streak").assertTextContains("1 min counts today")
        capture("editor-light", hasTestTag("frog-preview"), "Starter portrait and type choices in the Profile editor")
        tap("achievements")
        capture("achievements-light", hasTestTag("frog-reward-tiger"), "Unclaimed milestones in an empty QA ledger")
        tap("reward-tiger")
        compose.onNodeWithTag("frog-save").assertIsNotEnabled()
        compose.onNodeWithText("Best 0 of 3 days", substring = true).assertIsDisplayed()
        assertTrue(description("preview").contains("Tiger"))
        capture("locked-light", hasTestTag("frog-locked"), "Locked Tiger try-on, zero days, Save disabled")
        tap("stop-preview")
        assertEquals(original, description("preview"))
        compose.onNodeWithTag("frog-save").assertIsEnabled()
        tap("randomize")
        val shuffled = description("preview")
        assertNotEquals(original, shuffled)
        tap("save")
        assertTrue(store.read().isAvailable(emptySet()))
        assertEquals(shuffled, description("edit"))

        launchProfile()
        assertEquals(shuffled, description("edit"))
        tap("edit")
        assertEquals(shuffled, description("preview"))
        tap("reset")
        assertEquals(original, description("preview"))
        tap("cancel")
        assertEquals(shuffled, description("edit"))

        tap("edit")
        choose("type", "speckled")
        choose("color", "mint")
        choose("mood", "wink")
        choose("hat", "beanie")
        choose("glasses", "round")
        choose("neckwear", "bowtie")
        val custom = description("preview")
        assertEquals("Speckled, Mint, Winking, Beanie, Round, Bow tie", custom)
        capture("outfit-light", hasTestTag("frog-choice-bowtie"), "All three accessories stacked on the live preview")
        tap("save")
        assertEquals(custom, description("edit"))
        capture("profile-light", hasTestTag("frog-edit"), "Saved frog in Profile")
        launchProfile()
        assertEquals(custom, description("edit"))
        compose.onNodeWithContentDescription("Back to Profile").performClick()
        val pond = hasContentDescription("Make your frog jump into the pond")
        compose.onNode(pond).performScrollTo().assertIsDisplayed()
        capture("pond-light", pond, "Custom shore frog in the original tappable pond")
        compose.onNode(hasText("About & Help") and hasClickAction()).performScrollTo().performClick()
        val version = app.getString(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        DesignCapture.awaitDisplayed(compose, hasText(version))
        compose.onNodeWithText(version).performClick()
        capture("game-light", hasContentDescription("Woodland hopping game"), "Saved look at the woodland starting line")
        compose.onNodeWithText("Close").performClick()
        launchProfile()
        tap("edit")
        tap("reset")
        tap("save")
        assertEquals(FrogAvatar.original, store.read())
        assertEquals(original, description("edit"))
    }

    private fun minute(day: LocalDate) {
        val zone = ZoneId.systemDefault()
        val start = day.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        repeat(12) { ledger.recordInterval(book.id, 5_000, start + 5_000L * it, zone) }
        runBlocking { ledger.checkpoint() }
    }

    @Test fun activeStreakUnlocksWhileEditingAndSurvivesClearingAndReset() {
        theme = ThemeMode.DARK
        seeded = true
        runBlocking {
            app.library.dao.save(book)
            val list = app.library.createList("Pond " + UUID.randomUUID().toString().take(6))
            app.library.deleteList(list.id)
        }
        ledger.recordCompletion(book, automatic = false)
        val today = LocalDate.now()
        minute(today.minusDays(2))
        minute(today.minusDays(1))
        assertTrue(FrogReward.FIRST_LIST in store.rewards.earned)
        assertFalse(FrogReward.BOOK_1 in store.rewards.earned)
        assertFalse(store.save(FrogAvatar.original.selecting(FrogChoice.CROWN)))
        launchProfile()
        tap("edit")
        compose.onNodeWithTag("frog-streak").assertTextContains("2-day streak").assertTextContains("1 min counts today")
        choose("type", "tiger")
        compose.onNodeWithTag("frog-save").assertIsNotEnabled()
        capture("streak-dark", hasTestTag("frog-locked"), "Two days through yesterday, previewing the third-day reward")
        minute(today)
        compose.waitUntil(8_000) {
            compose.onAllNodes(hasTestTag("frog-save") and isEnabled()).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag("frog-locked").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("frog-streak").assertTextContains("3-day streak").assertTextContains("Today’s minute counted")
        compose.onNodeWithTag("frog-choice-tiger").assertIsSelected()
        compose.onNodeWithTag("frog-locked").assertDoesNotExist()
        choose("color", "rose")
        choose("hat", "sprout")
        tap("achievements")
        compose.onNodeWithText("Best streak 3 days · Next reward at 7 days").assertIsDisplayed()
        capture("achievements-dark", hasTestTag("frog-reward-tiger"), "Retained list and earned two- and three-day awards")
        tap("achievements-back")
        capture("editor-dark", hasTestTag("frog-preview"), "Newly earned Tiger and Rose in a populated QA library")
        tap("save")
        assertEquals(FrogChoice.TIGER, store.read()[FrogPart.TYPE])
        runBlocking { ledger.clear(); ledger.setEnabled(false); ledger.checkpoint() }
        ledger.recordCompletion(book, automatic = true)
        minute(today)
        assertTrue(ledger.state.value.days.isEmpty())
        assertTrue(ledger.state.value.completions.isEmpty())
        assertFalse(FrogReward.BOOK_1 in store.rewards.earned)
        launchProfile()
        tap("edit")
        compose.onNodeWithTag("frog-streak").assertTextContains("Listening activity is paused")
        compose.onNodeWithTag("frog-choice-tiger").assertIsSelected()
        tap("reset")
        tap("save")
        assertEquals(FrogAvatar.original, store.read())
        assertTrue(store.rewards.earned.containsAll(setOf(FrogReward.FIRST_LIST, FrogReward.STREAK_2, FrogReward.STREAK_3)))
    }
}
