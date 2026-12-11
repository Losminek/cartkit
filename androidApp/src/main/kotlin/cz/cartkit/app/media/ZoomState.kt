package cz.cartkit.app.media

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize

internal data class PageZoom(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    fun transform(size: IntSize, centroid: Offset, zoom: Float, pan: Offset): PageZoom {
        val nextScale = (scale * zoom).coerceIn(1f, 5f)
        if (nextScale == 1f) return PageZoom()
        val center = Offset(size.width / 2f, size.height / 2f)
        val focus = if (centroid == Offset.Unspecified) Offset.Zero else centroid - center
        // Scaling around the gesture keeps the pixel under the fingers in place before panning.
        val translated = focus + (offset - focus) * (nextScale / scale) + pan
        val limit = center * (nextScale - 1f)
        return PageZoom(nextScale, Offset(translated.x.coerceIn(-limit.x, limit.x),
            translated.y.coerceIn(-limit.y, limit.y)))
    }
}
