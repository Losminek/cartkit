package cz.cartkit.app.media

import android.graphics.ImageDecoder
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cz.cartkit.app.R
import cz.cartkit.app.cards.StoredPhoto
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ZoomablePhoto(file: File, thumbnail: File, description: String, modifier: Modifier) {
    var openPath by rememberSaveable(file.path) { mutableStateOf<String?>(null) }
    StoredPhoto(thumbnail, description, modifier.clickable(role = Role.Button,
        onClickLabel = stringResource(R.string.open_photo)) { openPath = file.path })
    if (openPath == file.path) PhotoViewer(file, description, onClose = { openPath = null })
}

@Composable
internal fun PhotoViewer(file: File, description: String, onClose: () -> Unit,
                         footer: @Composable (BoxScope.() -> Unit)? = null) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
            val edge = constraints.maxWidth.coerceAtLeast(1) * 2
            var failed by remember(file, edge) { mutableStateOf(false) }
            val pixels by produceState<ImageBitmap?>(null, file, edge) {
                value = withContext(Dispatchers.IO) {
                    try {
                        PhotoCodec.read(ImageDecoder.createSource(file), edge).asImageBitmap()
                    } catch (_: IOException) {
                        null
                    } catch (_: IllegalArgumentException) {
                        null
                    }
                }
                failed = value == null
            }
            var view by remember(file) { mutableStateOf(PageZoom()) }
            Box(Modifier.fillMaxSize().pointerInput(file) {
                detectTapGestures(onDoubleTap = { tap ->
                    view = if (view.scale == 1f) view.transform(size, tap, 2f, Offset.Zero) else PageZoom()
                })
            }.pointerInput(file) {
                detectTransformGestures { centroid, pan, scale, _ ->
                    view = view.transform(size, centroid, scale, pan)
                }
            }) {
                pixels?.let { bitmap ->
                    Image(bitmap, description, Modifier.fillMaxSize().graphicsLayer {
                        scaleX = view.scale
                        scaleY = view.scale
                        translationX = view.offset.x
                        translationY = view.offset.y
                    })
                }
            }
            if (failed) Text(stringResource(R.string.photo_unavailable), Modifier.align(Alignment.Center), color = Color.White)
            footer?.invoke(this)
            FilledTonalButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp)) {
                Text(stringResource(R.string.item_photo_close))
            }
        }
    }
}
