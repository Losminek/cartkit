package cz.cartkit.shared.flyer

import cz.cartkit.shared.ocr.OcrFailure
import kotlin.math.hypot

/** ContentScale.Fit, followed by a centre-origin scale and a translation in display pixels. */
class PageGeometry(
    val viewportWidth: Int, val viewportHeight: Int,
    val pageWidth: Int, val pageHeight: Int,
    val zoom: Double = 1.0, val panX: Double = 0.0, val panY: Double = 0.0
) {
    init {
        require(minOf(viewportWidth, viewportHeight, pageWidth, pageHeight) > 0)
        require(zoom.isFinite() && zoom > 0 && panX.isFinite() && panY.isFinite())
    }
    private val scale = zoom * minOf(viewportWidth.toDouble() / pageWidth, viewportHeight.toDouble() / pageHeight)
    private fun normalized(x: Double, y: Double) = NormPoint(
        .5 + (x - viewportWidth * .5 - panX) / (pageWidth * scale),
        .5 + (y - viewportHeight * .5 - panY) / (pageHeight * scale)
    )

    fun displayX(x: Double) = viewportWidth * .5 + panX + (x - .5) * pageWidth * scale
    fun displayY(y: Double) = viewportHeight * .5 + panY + (y - .5) * pageHeight * scale

    fun point(x: Double, y: Double) = normalized(x, y).takeIf { it.x in 0.0..1.0 && it.y in 0.0..1.0 }

    sealed interface Crop {
        data class Selected(val rect: NormRect) : Crop
        data class Failure(val kind: OcrFailure) : Crop
    }

    fun crop(x1: Double, y1: Double, x2: Double, y2: Double): Crop {
        val a = normalized(x1, y1)
        val b = normalized(x2, y2)
        val left = minOf(a.x, b.x).coerceIn(0.0, 1.0)
        val top = minOf(a.y, b.y).coerceIn(0.0, 1.0)
        val width = maxOf(a.x, b.x).coerceIn(0.0, 1.0) - left
        val height = maxOf(a.y, b.y).coerceIn(0.0, 1.0) - top
        // Inverting the viewport transform can lose a fraction of an ulp at an exact boundary.
        fun largeEnough(span: Double, pixels: Int) = span + 1e-14 >= maxOf(.02, 32.0 / pixels)
        return if (largeEnough(width, pageWidth) && largeEnough(height, pageHeight))
            Crop.Selected(NormRect(left, top, width, height))
        else Crop.Failure(OcrFailure.TOO_SMALL)
    }

    companion object {
        fun inCrop(items: List<FlyerItem>, page: Int, crop: NormRect): FlyerItem? {
            var best: FlyerItem? = null
            var bestCoverage = -1.0
            var bestIou = -1.0
            val epsilon = 1e-14
            for (item in items) {
                if (item.page != page || item.name.isBlank()) continue
                val area = item.area
                val intersection = if (area != null && area.width > 0 && area.height > 0) {
                    val width = minOf(crop.left + crop.width, area.left + area.width) - maxOf(crop.left, area.left)
                    val height = minOf(crop.top + crop.height, area.top + area.height) - maxOf(crop.top, area.top)
                    width.coerceAtLeast(0.0) * height.coerceAtLeast(0.0)
                } else 0.0
                val productArea = area?.let { it.width * it.height } ?: 0.0
                val coverage = if (productArea > 0) intersection / productArea else 0.0
                val inside = item.point?.let { it.x in crop.left..crop.left + crop.width &&
                    it.y in crop.top..crop.top + crop.height } == true
                if (coverage + epsilon < .5 && !inside) continue
                val union = crop.width * crop.height + productArea - intersection
                val iou = if (union > 0) intersection / union else 0.0
                val sameCoverage = kotlin.math.abs(coverage - bestCoverage) <= epsilon
                if (coverage > bestCoverage + epsilon || (sameCoverage && iou > bestIou + epsilon)) {
                    best = item
                    bestCoverage = coverage
                    bestIou = iou
                } else if (sameCoverage && kotlin.math.abs(iou - bestIou) <= epsilon) {
                    best = null
                }
            }
            return best
        }

        fun hit(items: List<FlyerItem>, page: Int, point: NormPoint): FlyerItem? {
            if (point.x !in 0.0..1.0 || point.y !in 0.0..1.0) return null
            val candidates = items.filter { it.page == page }
            val rect = candidates.filter { item ->
                val r = item.area ?: return@filter false
                r.left >= 0 && r.top >= 0 && r.width > 0 && r.height > 0 &&
                    r.left + r.width <= 1 && r.top + r.height <= 1 &&
                    point.x in r.left..r.left + r.width && point.y in r.top..r.top + r.height
            }.minByOrNull { requireNotNull(it.area).let { r -> r.width * r.height } }
            return rect ?: candidates.firstOrNull { item ->
                item.area == null && item.point?.let { p ->
                    p.x in 0.0..1.0 && p.y in 0.0..1.0 && hypot(p.x - point.x, p.y - point.y) <= .03 + 1e-14
                } == true
            }
        }
    }
}
