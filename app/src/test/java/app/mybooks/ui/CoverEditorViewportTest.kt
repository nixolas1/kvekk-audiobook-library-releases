package app.mybooks.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.*
import org.junit.Test

class CoverEditorViewportTest {
    @Test fun portraitFitIgnoresLetterboxAndMapsSourceEdges() {
        val view = CoverEditorViewport(Size(300f, 300f), 100, 200)
        assertNull(view.point(Offset(50f, 100f)))
        assertEquals(0f, view.point(Offset(75f, 0f))!!.x, 0f)
        assertEquals(1f, view.point(Offset(225f, 300f))!!.y, 0f)
        assertEquals(.5f, view.point(Offset(150f, 150f))!!.x, 0f)
        assertEquals(.5f, view.point(Offset(150f, 150f))!!.y, 0f)
    }

    @Test fun zoomAndPanUseSameCoordinatesAsArtwork() {
        val view = CoverEditorViewport(Size(300f, 300f), 100, 200, 2f, Offset(0f, 75f))
        val point = view.point(Offset(150f, 225f))!!
        assertEquals(.5f, point.x, 0f)
        assertEquals(.5f, point.y, 0f)
        assertEquals(Offset(0f, 150f), view.clampedPan(Offset(120f, 500f)))
    }
}
