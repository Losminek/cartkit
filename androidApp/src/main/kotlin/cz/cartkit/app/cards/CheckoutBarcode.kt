package cz.cartkit.app.cards

import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.zxing.common.BitMatrix
import cz.cartkit.app.R
import cz.cartkit.app.ui.theme.CartPaper
import cz.cartkit.app.ui.theme.NakupyType
import cz.cartkit.shared.card.BarcodeFormat
import cz.cartkit.shared.card.BarcodeImage
import cz.cartkit.shared.card.generateBarcode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class CheckoutSymbol(
    val matrix: BitMatrix, val linear: Boolean, val firstBar: Int, val leftQuiet: Int, val width: Int,
)

internal fun checkoutSymbol(input: BarcodeInput): CheckoutSymbol? {
    val format = BarcodeFormat.entries.find { it.name == input.format } ?: return null
    val matrix = (generateBarcode(format, input.value, input.encoding, 1, 1) as? BarcodeImage.Ready)?.matrix ?: return null
    if (format in setOf(BarcodeFormat.QR_CODE, BarcodeFormat.AZTEC, BarcodeFormat.DATA_MATRIX, BarcodeFormat.PDF_417)) {
        return CheckoutSymbol(matrix, false, 0, 0, matrix.width)
    }
    val first = (0 until matrix.width).first { matrix[it, 0] }
    val last = (matrix.width - 1 downTo first).first { matrix[it, 0] }
    val left = maxOf(first, if (format == BarcodeFormat.EAN_13) 11 else 10)
    val right = maxOf(matrix.width - 1 - last, if (format == BarcodeFormat.EAN_13) 7 else 10)
    return CheckoutSymbol(matrix, true, first, left, left + last - first + 1 + right)
}

internal data class CheckoutFit(val rotated: Boolean, val modulePx: Int)

internal fun checkoutFit(symbol: CheckoutSymbol, widthPx: Int, heightPx: Int, density: Float): CheckoutFit {
    val horizontal = widthPx / symbol.width
    if (!symbol.linear) return CheckoutFit(false, minOf(horizontal, heightPx / symbol.matrix.height))
    val rotate = horizontal < 2 * density && heightPx > widthPx
    val module = if (rotate) heightPx / symbol.width else horizontal
    return CheckoutFit(rotate, if (minOf(widthPx, heightPx) > 0) module else 0)
}

// Place the number and bars in one coordinate system. Rotate about an integer pixel corner.
private fun Modifier.quarterTurn() = layout { measurable, bounds ->
    val child = measurable.measure(Constraints.fixed(bounds.maxHeight, bounds.maxWidth))
    layout(bounds.maxWidth, bounds.maxHeight) {
        child.placeWithLayer(bounds.maxWidth, 0) {
            transformOrigin = TransformOrigin(0f, 0f)
            rotationZ = 90f
        }
    }
}

@Composable
internal fun CheckoutBarcode(input: BarcodeInput, boost: Boolean, close: () -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val window = (LocalView.current.parent as DialogWindowProvider).window
        DisposableEffect(window, boost) {
            val bars = WindowCompat.getInsetsController(window, window.decorView)
            val previous = window.attributes.screenBrightness
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            bars.hide(WindowInsetsCompat.Type.systemBars())
            if (boost) window.attributes = window.attributes.apply { screenBrightness = 1f }
            onDispose {
                bars.show(WindowInsetsCompat.Type.systemBars())
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (boost) window.attributes = window.attributes.apply { screenBrightness = previous }
            }
        }
        var loading by remember(input) { mutableStateOf(true) }
        var symbol by remember(input) { mutableStateOf<CheckoutSymbol?>(null) }
        LaunchedEffect(input) {
            symbol = withContext(Dispatchers.Default) { checkoutSymbol(input) }
            loading = false
        }
        Box(Modifier.fillMaxSize().background(Color.White).pointerInput(close) { detectTapGestures { close() } }) {
            Column(Modifier.fillMaxSize().displayCutoutPadding().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                TextButton(onClick = close, modifier = Modifier.align(Alignment.End),
                    colors = ButtonDefaults.textButtonColors(contentColor = CartPaper.copyInk)) {
                    Text(stringResource(R.string.item_photo_close))
                }
                if (!loading) CheckoutContent(symbol, input.value)
            }
        }
    }
}

@Composable
internal fun CheckoutContent(symbol: CheckoutSymbol?, value: String) {
    BoxWithConstraints(Modifier.fillMaxSize().testTag("checkout-area"), contentAlignment = Alignment.Center) {
        val density = LocalDensity.current
        val fit = symbol?.let { checkoutFit(it, constraints.maxWidth, constraints.maxHeight, density.density) }
        if (symbol == null || fit == null || fit.modulePx == 0) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.card_manual_checkout), color = Color.Black)
                Text(value, style = NakupyType.receiptNumber, color = Color.Black)
            }
        } else {
            val cross = if (fit.rotated) maxWidth else maxHeight
            Column(Modifier.fillMaxSize().then(if (fit.rotated) Modifier.quarterTurn() else Modifier),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                // Keep long manual values readable by scrolling, while reserving space for the code.
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val module = if (symbol.linear) fit.modulePx else minOf(fit.modulePx, constraints.maxHeight / symbol.matrix.height)
                    if (module > 0) {
                        val height = if (symbol.linear) minOf(constraints.maxHeight, with(density) { 140.dp.roundToPx() })
                            else symbol.matrix.height * module
                        CheckoutBars(symbol, module, height)
                    } else Text(stringResource(R.string.card_manual_checkout), color = Color.Black)
                }
                Text(value, Modifier.heightIn(max = cross / 2).verticalScroll(rememberScrollState()),
                    style = NakupyType.receiptNumber, color = Color.Black)
            }
        }
    }
}

@Composable
private fun CheckoutBars(symbol: CheckoutSymbol, module: Int, height: Int) {
    val density = LocalDensity.current
    val description = stringResource(R.string.card_barcode)
    Canvas(Modifier.size(with(density) { (symbol.width * module).toDp() }, with(density) { height.toDp() })
        .testTag("checkout-bars").semantics { contentDescription = description }
        .pointerInput(Unit) { detectTapGestures { } }) {
        drawRect(Color.White)
        val matrix = symbol.matrix
        val rowHeight = if (symbol.linear) height else module
        for (y in 0 until matrix.height) {
            var x = 0
            while (x < matrix.width) {
                if (!matrix[x, y]) { x++; continue }
                val start = x
                while (x < matrix.width && matrix[x, y]) x++
                val left = (symbol.leftQuiet + start - symbol.firstBar) * module
                drawRect(Color.Black, Offset(left.toFloat(), (y * rowHeight).toFloat()),
                    Size(((x - start) * module).toFloat(), rowHeight.toFloat()))
            }
        }
    }
}
