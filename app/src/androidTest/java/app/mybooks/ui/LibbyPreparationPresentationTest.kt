package app.mybooks.ui

import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.sources.libby.LibbyRecoveryStatus
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Offline native renderer fixture. No provider requests, sessions or credentials. */
class LibbyPreparationPresentationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()


    @Test fun actualPreparationSurfaceShowsVerifiedProgressAndRecovery() {
        check(compose.activity.packageName in setOf("app.mybooks.libbydesignqa", "app.mybooks.redesignqa"))
        val status = androidx.compose.runtime.mutableStateOf<LibbyRecoveryStatus>(
            LibbyRecoveryStatus.Preparing("0 of 44 audio parts prepared", 0, 44))
        var retries = 0
        val theme = androidx.compose.runtime.mutableStateOf(ThemeMode.LIGHT)
        compose.setContent { DesignComponent(theme.value) {
            LibbyPreparationContent("Sky Dancers — a long audiobook title to check natural wrapping", status.value) { retries++ }
        } }
        DesignCapture.capture(compose, "libby-frog-preparing-light", hasText("0 of 44 audio parts prepared"),
            "Actual preparation content; synthetic verified-part count, no provider or download", ThemeMode.LIGHT, "libby-preparation", "component")
        compose.runOnIdle { status.value = LibbyRecoveryStatus.Preparing("44 of 44 audio parts prepared", 44, 44) }
        compose.onNode(hasText("44 of 44 audio parts prepared")).assertExists()
        compose.runOnIdle { status.value = LibbyRecoveryStatus.Failure("The connection interrupted preparation. Try again.") }
        compose.onNode(hasText("Try again")).performClick()
        compose.runOnIdle { assertEquals(1, retries) }
        compose.runOnIdle {
            theme.value = ThemeMode.DARK
            status.value = LibbyRecoveryStatus.Preparing("22 of 44 audio parts prepared", 22, 44)
        }
        DesignCapture.capture(compose, "libby-frog-preparing-dark", hasText("22 of 44 audio parts prepared"),
            "Actual preparation content in dark theme; synthetic halfway count", ThemeMode.DARK, "libby-preparation", "component")
    }

    @Test fun preparationBlocksBrowserButSignInUnlocksIt() {
        check(compose.activity.packageName in setOf("app.mybooks.libbydesignqa", "app.mybooks.redesignqa"))
        lateinit var presentation: LibbyPreparationPresentation
        lateinit var browser: WebView
        lateinit var overlay: View
        lateinit var cancel: Button
        var browserTouches = 0
        var cancelled = false
        compose.setContent { DesignComponent(ThemeMode.LIGHT) {
            Column(Modifier.fillMaxSize()) {
                Text("Synthetic Libby preparation fixture")
                AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
                    fun label(value: String) = TextView(context).apply { text = value; setTextColor(Color.BLACK); setPadding(24, 16, 24, 16) }
                    val layout = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(248, 238, 221)) }
                    cancel = Button(context).apply { text = "Cancel preparation"; setOnClickListener { cancelled = true } }
                    layout.addView(cancel)
                    val origin = label("libbyapp.com"); layout.addView(origin)
                    val loginInfo = label(""); layout.addView(loginInfo)
                    browser = object : WebView(context) {
                        override fun onTouchEvent(event: MotionEvent): Boolean { browserTouches++; return true }
                    }.apply { loadData("<html><body><h2>Sample sign-in page</h2><label>Sample card <input></label></body></html>", "text/html", "UTF-8") }
                    val frame = FrameLayout(context)
                    frame.addView(browser, FrameLayout.LayoutParams(-1, -1))
                    val help = label("")
                    val reassurance = label("Kvekk is handling this automatically. No taps needed.")
                    overlay = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; isClickable = true
                        setBackgroundColor(Color.rgb(248, 238, 221))
                        addView(label("Preparing download")); addView(label("Sample audiobook")); addView(ProgressBar(context)); addView(help); addView(reassurance)
                    }
                    frame.addView(overlay, FrameLayout.LayoutParams(-1, -1))
                    layout.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
                    presentation = LibbyPreparationPresentation(browser, overlay, help, loginInfo, origin, reassurance)
                    presentation.render(LibbyRecoveryStatus.Preparing("Preparing this loan’s audio…"))
                    layout
                })
            }
        } }
        compose.runOnIdle {
            assertFalse(presentation.allowsBrowserInteraction)
            assertEquals(View.VISIBLE, overlay.visibility)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, browser.importantForAccessibility)
            val event = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
            browser.dispatchTouchEvent(event); event.recycle()
            assertEquals("Preparation consumes touches before provider controls", 0, browserTouches)
            assertTrue(cancel.isShown && cancel.isEnabled && cancel.isClickable)
        }
        DesignCapture.capture(compose, "libby-preparing-offline-fixture", hasText("Synthetic Libby preparation fixture"),
            "Synthetic native preparation overlay; browser hidden and touch-blocked", ThemeMode.LIGHT, "libby-preparation", "component")
        compose.runOnIdle {
            presentation.render(LibbyRecoveryStatus.SignIn("Sign in to the same library card below."))
            assertTrue(presentation.allowsBrowserInteraction)
            assertEquals(View.GONE, overlay.visibility)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, browser.importantForAccessibility)
            val event = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
            browser.dispatchTouchEvent(event); event.recycle()
            assertTrue("Only typed SignIn state forwards provider touches", browserTouches > 0)
        }
        DesignCapture.capture(compose, "libby-sign-in-offline-fixture", hasText("Synthetic Libby preparation fixture"),
            "Synthetic SignIn status unlocks sample browser; no real provider/login", ThemeMode.LIGHT, "libby-preparation", "component")
        compose.runOnIdle {
            presentation.render(LibbyRecoveryStatus.Failure("Sample connection failure. Try again."))
            assertFalse(presentation.allowsBrowserInteraction)
            assertEquals(View.VISIBLE, overlay.visibility)
            cancel.performClick()
            assertTrue("Cancel stays available above the blocked page", cancelled)
            browser.destroy()
        }
    }
}
