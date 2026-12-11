package cz.cartkit.app.cards

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.res.Configuration
import android.os.Build
import android.os.PersistableBundle
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.zxing.common.BitMatrix
import cz.cartkit.app.media.ZoomablePhoto
import cz.cartkit.app.R
import cz.cartkit.app.ui.theme.NakupyType
import cz.cartkit.shared.card.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun BitMatrix.toBitmap(): Bitmap {
    val pixels = IntArray(width * height) { index -> if (get(index % width, index / width)) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

@Composable
private fun CheckoutBrightness(enabled: Boolean) {
    val activity = LocalActivity.current as ComponentActivity
    DisposableEffect(activity, enabled) {
        val window = activity.window
        val before = window.attributes.screenBrightness
        fun set(value: Float) { window.attributes = window.attributes.apply { screenBrightness = value } }
        val observer = LifecycleEventObserver { _, event ->
            if (enabled) when (event) {
                Lifecycle.Event.ON_RESUME -> set(1f)
                Lifecycle.Event.ON_PAUSE -> set(before)
                else -> Unit
            }
        }
        activity.lifecycle.addObserver(observer)
        onDispose {
            activity.lifecycle.removeObserver(observer)
            if (enabled) set(before)
        }
    }
}

@Composable
internal fun CardDetail(row: StoreCard, model: CardsViewModel, files: PhotoFiles?, boost: Boolean,
                        storeLists: @Composable (cz.cartkit.shared.model.Store) -> Unit) {
    CheckoutBrightness(boost)
    val (card, store) = row
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val copied = stringResource(R.string.number_copied)
    fun confirmCopy() {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(copied)
        }
    }
    var deleting by remember { mutableStateOf(false) }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val imageLimit = if (landscape) minOf(280.dp, maxHeight * 0.45f) else 280.dp
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (landscape) 4.dp else 10.dp)) {
            val header = opaqueStoreColor(store.colorArgb)
            Box(Modifier.fillMaxWidth().background(Color(header)).padding(horizontal = 16.dp, vertical = if (landscape) 4.dp else 16.dp)) {
                Text(store.name, modifier = Modifier.semantics { heading() },
                    style = if (landscape) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
                    color = if (darkInk(header)) Color.Black else Color.White)
            }
            val format = BarcodeFormat.entries.find { it.name == card.barcodeFormat }
            var loading by remember(format, card.barcodeValue, card.barcodeEncoding) { mutableStateOf(true) }
            val bitmap by produceState<Bitmap?>(null, format, card.barcodeValue, card.barcodeEncoding) {
                value = withContext(Dispatchers.Default) {
                    val square = format in setOf(BarcodeFormat.AZTEC, BarcodeFormat.QR_CODE, BarcodeFormat.DATA_MATRIX)
                    val code = generateBarcode(format, card.barcodeValue, card.barcodeEncoding, 720, if (square) 720 else 240)
                    (code as? BarcodeImage.Ready)?.matrix?.toBitmap()
                }
                loading = false
            }
            Column(Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 14.dp, vertical = if (landscape) 4.dp else 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                bitmap?.let {
                    Image(it.asImageBitmap(), stringResource(R.string.card_barcode), Modifier.fillMaxWidth().heightIn(max = imageLimit),
                        filterQuality = FilterQuality.None)
                }
                CopyableNumber(card.number, R.string.copy_card_number, ::confirmCopy)
                card.customerNumber?.let {
                    Text(stringResource(R.string.customer_number), style = MaterialTheme.typography.labelMedium,
                        color = checkoutMuted)
                    CopyableNumber(it, R.string.copy_customer_number, ::confirmCopy)
                }
            }
            if (!loading && bitmap == null) Text(stringResource(if (format == BarcodeFormat.NONE) R.string.no_barcode else R.string.barcode_unavailable))
            card.note?.let { Text(it) }
            card.validUntil?.let { Text(stringResource(R.string.valid_until, cz.cartkit.app.displayDate(it, androidx.compose.ui.platform.LocalConfiguration.current.locales[0]))) }
            for ((slot, path) in listOf(PhotoSlot.FRONT to card.frontPhotoPath, PhotoSlot.BACK to card.backPhotoPath)) {
                if (path != null) {
                    val photo = remember(files, card.id, path) { runCatching { files?.resolve(PhotoGroup.CARD, card.id, path) }.getOrNull() }
                    if (photo != null && files != null) ZoomablePhoto(photo, photo, slotLabel(slot),
                        Modifier.fillMaxWidth().heightIn(max = 260.dp))
                }
            }
            OutlinedButton(onClick = { model.favorite(card.id) }) {
                Text(stringResource(if (card.favorite) R.string.favorite_remove else R.string.favorite_add))
            }
            Row {
                Button(onClick = { model.edit(row) }) { Text(stringResource(R.string.card_edit)) }
                TextButton(onClick = { deleting = true }) { Text(stringResource(R.string.card_delete)) }
            }
            PinCardButton(row)
            storeLists(store)
            TextButton(onClick = model::back) { Text(stringResource(R.string.form_back)) }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false },
        title = { Text(stringResource(R.string.card_confirm_delete)) },
        confirmButton = { TextButton(onClick = { deleting = false; model.delete(card.id) }) { Text(stringResource(R.string.card_delete)) } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.card_cancel)) } })
}

// The checkout panel stays white in every theme. Use the light palette's muted ink.
private val checkoutMuted = Color(0xFF4E6372)

@Composable
private fun CopyableNumber(number: String, actionLabel: Int, onCopied: () -> Unit) {
    val context = LocalContext.current
    val label = stringResource(actionLabel)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxWidth()) {
        Text(number, modifier = Modifier.weight(1f, fill = false), fontFamily = NakupyType.cardNumber,
            color = Color.Black, style = MaterialTheme.typography.headlineMedium)
        TextButton(onClick = {
            val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return@TextButton
            val clip = ClipData.newPlainText(label, number)
            if (Build.VERSION.SDK_INT >= 33) {
                clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
            }
            clipboard.setPrimaryClip(clip)
            onCopied()
        }, modifier = Modifier.semantics { contentDescription = label }) {
            Text(stringResource(R.string.card_copy), color = checkoutMuted)
        }
    }
}
