package app.mybooks

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.mybooks.sources.audible.AudibleMarkets
import app.mybooks.sources.audible.AudibleProfile
import app.mybooks.ui.AudibleSignInDialog
import app.mybooks.data.Book
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudibleSignInDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test fun choosingStoreUsesDefaultWithoutAskingAboutProfiles() {
        var chosen: Pair<String, AudibleProfile>? = null
        compose.setContent { AudibleSignInDialog({}, { market, profile -> chosen = market to profile }) }
        compose.onNodeWithText("Use alternate sign-in").assertDoesNotExist()
        compose.onNodeWithText(AudibleMarkets.US.label).performClick()
        compose.runOnIdle { assertEquals("us" to AudibleProfile.ANDROID, chosen) }
    }

    @Test fun alternateMethodIsExplicitAndResetsAfterDismissal() {
        val open = mutableStateOf(true)
        var chosen: Pair<String, AudibleProfile>? = null
        compose.setContent {
            if (open.value) AudibleSignInDialog({ open.value = false }, { market, profile -> chosen = market to profile })
        }
        compose.onNodeWithText("Trouble signing in?").performClick()
        compose.onNodeWithText("Use alternate sign-in").performScrollTo().performClick()
        compose.onNodeWithText("Hide sign-in help").performScrollTo().performClick()
        compose.onNodeWithText("Alternate sign-in enabled").assertExists()
        compose.onNodeWithText(AudibleMarkets.UK.label).performScrollTo().performClick()
        compose.runOnIdle { assertEquals("uk" to AudibleProfile.IPHONE, chosen) }
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { open.value = true }
        compose.onNodeWithText("Alternate sign-in enabled").assertDoesNotExist()
        compose.onNodeWithText(AudibleMarkets.DE.label).performClick()
        compose.runOnIdle { assertEquals("de" to AudibleProfile.ANDROID, chosen) }
    }
}

@RunWith(AndroidJUnit4::class)
class AudibleSignInExistingLibraryTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun openingAndCancellingSignInKeepsExistingBook() = runBlocking {
        val app = compose.activity.application as AudiobookApp
        val saved = Book(title = "Sign-in library check", positionMs = 12_345, finished = true)
        app.library.dao.save(saved)
        try {
            compose.onNode(hasClickAction() and hasText("Profile")).performClick()
            compose.onNode(hasClickAction() and hasText("Sources")).performClick()
            compose.onAllNodes(hasClickAction() and hasText("Sign in")).onFirst().performClick()
            compose.onNodeWithText("Sign in to Audible").assertIsDisplayed()
            compose.onNodeWithText("Use alternate sign-in").assertDoesNotExist()
            compose.onNodeWithText("Cancel").performClick()
            assertEquals(saved, app.library.dao.book(saved.id))
        } finally {
            app.library.dao.removeBook(saved)
        }
    }
}
