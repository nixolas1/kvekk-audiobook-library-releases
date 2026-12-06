package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.mybooks.data.ThemeMode
import app.mybooks.data.orderSources
import app.mybooks.sources.SourceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Synthetic compact viewport makes offscreen source movement deterministic without account changes. */
class SourceOrderDragTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun roundedRowsKeepLogoInsetAndLongLabelClearOfIndependentTargets() {
        check(compose.activity.packageName == "app.mybooks.redesignqa")
        check(compose.activity.resources.configuration.fontScale == 1f)
        val source = SourceInfo("fixture-long", "Libby · Deichman public library", "", false)
        compose.setContent {
            AppTheme(ThemeMode.LIGHT) {
                SourceOrderScreen(listOf(source), emptyList(), {}, {}, {})
            }
        }
        val row = compose.onNodeWithTag("source-order-row-${source.id}", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val logo = compose.onNodeWithTag("source-order-logo-${source.id}", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val labelNode = compose.onNodeWithTag("source-order-label-${source.id}", useUnmergedTree = true)
        val label = labelNode.fetchSemanticsNode().boundsInRoot
        val menu = compose.onNode(hasClickAction() and hasAnyDescendant(hasContentDescription("Move ${source.name}")), useUnmergedTree = true).fetchSemanticsNode().touchBoundsInRoot
        val handle = compose.onNodeWithContentDescription("Drag to reorder ${source.name}", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val density = compose.activity.resources.displayMetrics.density
        assertTrue("Logo must sit at least 20dp inside the rounded row, not the former 8dp", logo.left - row.left >= 20f * density - 1f)
        assertTrue("Label remains separate from logo", label.left - logo.right >= 12f * density - 1f)
        assertTrue("Label must not overlap move target", label.right <= menu.left + 1f)
        assertTrue("Move and drag targets stay independent", menu.right <= handle.left + 1f)
        assertTrue("Move touch target retains 48dp, measured ${menu.width / density} × ${menu.height / density}dp", menu.width >= 48f * density - 1f && menu.height >= 48f * density - 1f)
        assertTrue("Drag touch target retains 48dp", handle.width >= 48f * density - 1f && handle.height >= 48f * density - 1f)
        assertTrue("Label stays vertically inside row", label.top >= row.top && label.bottom <= row.bottom)
        val layouts = mutableListOf<TextLayoutResult>()
        labelNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue("Long source name wraps without clipping or ellipsis", layouts.isNotEmpty() && layouts.none { it.hasVisualOverflow })
    }

    @Test fun continuousDragCrossesRowsAndScrollsToOffscreenSourcesThenFinishes() {
        check(compose.activity.packageName == "app.mybooks.redesignqa")
        val sources = (0..11).map { SourceInfo("fixture-$it", "Sample source $it", "", false) }
        var order by mutableStateOf(sources.map { it.id })
        var finished by mutableStateOf(false)
        compose.setContent {
            AppTheme(ThemeMode.LIGHT) {
                Box(Modifier.height(400.dp).testTag("reorder-viewport")) {
                    if (!finished) SourceOrderScreen(sources, order, { order = it }, { order = sources.map { it.id } }, { finished = true })
                    else Text(orderSources(sources, order) { it.id }.joinToString { it.name }, Modifier.testTag("finished-order"))
                }
            }
        }
        val handle = compose.onNodeWithContentDescription("Drag to reorder Sample source 0", useUnmergedTree = true)
        handle.assertIsDisplayed()
        val start = handle.fetchSemanticsNode().boundsInRoot.center
        val viewport = compose.onNodeWithTag("reorder-viewport").fetchSemanticsNode().boundsInRoot
        val root = compose.onRoot()
        root.performTouchInput {
            down(start)
            advanceEventTime(700)
            moveBy(Offset(0f, 2f))
            moveTo(Offset(start.x, viewport.bottom - 20f), delayMillis = 600)
        }
        // Keep the finger down while the real edge-scroll coroutine advances across offscreen rows.
        compose.waitUntil(8_000) { order.indexOf("fixture-0") >= 7 }
        root.performTouchInput { up() }
        compose.runOnIdle { assertTrue(order.indexOf("fixture-0") >= 7) }
        val afterDrag = order.toList()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.onNodeWithContentDescription("Finish reordering sources").assertIsDisplayed()
        compose.onNodeWithContentDescription("Finish reordering sources").performClick()
        compose.onNodeWithTag("finished-order").assertIsDisplayed()
        compose.runOnIdle { assertEquals(afterDrag, order); assertTrue(finished) }
    }
}
