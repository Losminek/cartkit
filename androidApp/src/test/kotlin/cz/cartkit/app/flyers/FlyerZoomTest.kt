package cz.cartkit.app.flyers

import cz.cartkit.app.media.PageZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import kotlin.test.assertEquals
import org.testng.annotations.Test

class FlyerZoomTest {
    @Test fun offCenterPinchKeepsItsAnchorAndAppliesPan() {
        val size = IntSize(400, 600)
        val focus = Offset(100f, 250f)
        val zoom = PageZoom().transform(size, focus, 2f, Offset(5f, -10f))
        assertEquals(PageZoom(2f, Offset(105f, 40f)), zoom)
        val capped = zoom.transform(size, focus, 4f, Offset.Zero)
        assertEquals(PageZoom(5f, Offset(412.5f, 175f)), capped)
        assertEquals(PageZoom(), capped.transform(size, focus, 0.1f, Offset.Zero))
    }
}
