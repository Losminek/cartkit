package cz.cartkit.shared.flyer

import cz.cartkit.shared.ocr.OcrFailure
import kotlin.test.*

class PageGeometryTest {
    @Test fun fitZoomPanAndLetterbox() {
        val fit = PageGeometry(1000, 500, 2000, 3000)
        val expected = fit.point(550.0, 300.0)!!
        assertNull(fit.point(200.0, 250.0))
        val zoomed = PageGeometry(1000, 500, 2000, 3000, 2.5, 70.0, -30.0)
        assertEquals(expected, zoomed.point(695.0, 345.0))
        val area = assertIs<PageGeometry.Crop.Selected>(fit.crop(1000.0, 700.0, 500.0, 250.0))
        assertEquals(NormRect(.5, .5, .5, .5), area.rect)
        assertEquals(PageGeometry.Crop.Failure(OcrFailure.TOO_SMALL), fit.crop(500.0, 250.0, 503.0, 300.0))
        val scaled = PageGeometry(1000, 1000, 2000, 2000)
        assertIs<PageGeometry.Crop.Selected>(scaled.crop(12.0, 100.0, 32.0, 500.0))
        assertIs<PageGeometry.Crop.Failure>(scaled.crop(12.0, 100.0, 31.5, 500.0))
        val small = PageGeometry(1000, 1000, 100, 100)
        assertIs<PageGeometry.Crop.Failure>(small.crop(0.0, 0.0, 300.0, 900.0))
    }

    @Test fun smallestAreaAndStableOrder() {
        fun item(box: NormRect?) = FlyerItem("Test", null, null, null, box, 2)
        val p = NormPoint(.5, .5)
        val first = item(NormRect(.4, .4, .25, .25))
        val list = listOf(item(NormRect(.1, .1, .8, .8)), first, first.copy(name = "Další"),
            first.copy(area = NormRect(.4, .4, .0, .1)), first.copy(area = NormRect(.4, -.1, .4, 1.0)),
            first.copy(area = NormRect(Double.NaN, .4, .25, .25)))
        assertSame(first, PageGeometry.hit(list, 2, p))
        assertNull(PageGeometry.hit(list, 1, p))
        val dot = item(null).copy(point = p)
        assertSame(dot, PageGeometry.hit(listOf(dot), 2, NormPoint(.52, .51)))
        assertSame(dot, PageGeometry.hit(listOf(dot), 2, NormPoint(.53, .5)))
        assertNull(PageGeometry.hit(listOf(dot), 2, NormPoint(.53, .52)))
    }
}
