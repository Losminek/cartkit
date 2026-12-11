package cz.cartkit.app.flyers

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import cz.cartkit.app.media.PageZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import cz.cartkit.app.R
import cz.cartkit.shared.flyer.*
import kotlin.math.abs

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun SelectablePage(image: Bitmap, source: IntSize, viewport: IntSize, number: Int,
                            description: String, selecting: Boolean, items: List<FlyerItem>,
                            highlight: NormRect?, start: () -> Unit, tooSmall: () -> Unit,
                            choose: (OfferSelection) -> Unit, zoomChanged: (Boolean) -> Unit) {
    var view by remember { mutableStateOf(PageZoom()) }
    var drag by remember { mutableStateOf<Pair<Offset, Offset>?>(null) }
    val geometry by rememberUpdatedState(PageGeometry(viewport.width, viewport.height, source.width, source.height,
        view.scale.toDouble(), view.offset.x.toDouble(), view.offset.y.toDouble()))
    val inSelection by rememberUpdatedState(selecting)
    val productRows by rememberUpdatedState(items)
    val begin by rememberUpdatedState(start)
    val selected by rememberUpdatedState(choose)
    val small by rememberUpdatedState(tooSmall)
    fun transform(center: Offset, zoom: Float, pan: Offset) {
        view = view.transform(viewport, center, zoom, pan)
        zoomChanged(view.scale > 1f)
    }
    val transformable = rememberTransformableState { centroid, zoom, pan, _ -> transform(centroid, zoom, pan) }
    val whole = stringResource(R.string.fs_whole)
    val accent = MaterialTheme.colorScheme.primary
    Box(Modifier.fillMaxSize()
        .pointerInput(image, viewport) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                // Outside selection, the pager and transformable retain the gesture until a long press wins.
                val first = if (inSelection) down else {
                    // Ignore the tap detector consuming the initial down. A later consumed move belongs to the pager/pinch.
                    awaitPointerEvent(PointerEventPass.Final)
                    awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                }
                if (currentEvent.changes.count { it.pressed } > 1 && !inSelection) return@awaitEachGesture
                begin()
                first.consume()
                val origin = first.position
                drag = origin to origin
                var pinching = false
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.count { it.pressed } >= 2) {
                            pinching = true
                            drag = null
                            val centroid = event.calculateCentroid(useCurrent = false)
                            if (centroid != Offset.Unspecified) transform(centroid, event.calculateZoom(), event.calculatePan())
                        } else if (!pinching) {
                            val end = event.changes.first().position
                            drag = origin to end
                            if (!event.changes.any { it.pressed }) {
                                when (val crop = geometry.crop(origin.x.toDouble(), origin.y.toDouble(), end.x.toDouble(), end.y.toDouble())) {
                                    is PageGeometry.Crop.Selected -> selected(OfferSelection(number, crop.rect))
                                    is PageGeometry.Crop.Failure -> small()
                                }
                            }
                        }
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                } finally { drag = null }
            }
        }
        .pointerInput(image, number) {
            var pressedProduct: FlyerItem? = null
            detectTapGestures(onPress = { location ->
                pressedProduct = if (inSelection) null else geometry.point(
                    location.x.toDouble(), location.y.toDouble()
                )?.let { PageGeometry.hit(productRows, number, it) }
            }, onDoubleTap = {
                if (!inSelection) transform(it, if (view.scale > 1f) 1f / view.scale else 2f, Offset.Zero)
            }, onTap = {
                if (!inSelection) pressedProduct?.let { selected(productSelection(it)) }
            })
        }
        .transformable(transformable, canPan = { view.scale > 1f }, enabled = !selecting)
        .semantics(mergeDescendants = true) {
            customActions = listOf(CustomAccessibilityAction(whole) {
                begin(); selected(OfferSelection(number, NormRect(0.0, 0.0, 1.0, 1.0))); true
            })
        }) {
        Image(image.asImageBitmap(), description, Modifier.fillMaxSize().graphicsLayer {
            scaleX = view.scale
            scaleY = view.scale
            translationX = view.offset.x
            translationY = view.offset.y
        }, contentScale = ContentScale.Fit)
        Canvas(Modifier.matchParentSize()) {
            val stroke = Stroke(2.dp.toPx())
            fun rect(area: NormRect) {
                val x = geometry.displayX(area.left).toFloat()
                val y = geometry.displayY(area.top).toFloat()
                drawRect(accent, Offset(x, y), Size(geometry.displayX(area.left + area.width).toFloat() - x,
                    geometry.displayY(area.top + area.height).toFloat() - y), style = stroke)
            }
            items.forEach { item ->
                item.area?.let(::rect) ?: item.point?.let { p ->
                    drawCircle(accent, 8.dp.toPx(), Offset(geometry.displayX(p.x).toFloat(), geometry.displayY(p.y).toFloat()),
                        style = stroke)
                }
            }
            highlight?.let(::rect)
            drag?.let { (a, b) ->
                drawRect(accent, Offset(minOf(a.x, b.x), minOf(a.y, b.y)), Size(abs(a.x - b.x), abs(a.y - b.y)), style = stroke)
            }
        }
    }
}
