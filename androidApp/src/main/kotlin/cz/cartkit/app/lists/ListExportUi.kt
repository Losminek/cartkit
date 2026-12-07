package cz.cartkit.app.lists

import android.widget.Toast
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.cards.toBitmap
import cz.cartkit.shared.card.BarcodeFormat
import cz.cartkit.shared.card.BarcodeImage
import cz.cartkit.shared.card.generateBarcode
import cz.cartkit.shared.list.QrExport
import cz.cartkit.shared.list.encodeListQr
import cz.cartkit.shared.model.ListItem
import cz.cartkit.shared.model.ShoppingList
import java.text.DecimalFormatSymbols
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ExportShare(list: ShoppingList, rows: List<ListItem>, options: ListDialog.Share, model: ListsViewModel) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val comma = DecimalFormatSymbols.getInstance(LocalConfiguration.current.locales[0]).decimalSeparator == ','
    LaunchedEffect(list.id, options) {
        val generation = model.state.value.generation
        fun current(): Boolean {
            val state = model.state.value
            return state.dialog === options && state.selected == list.id && generation == CardStorage.restoreGeneration
        }
        try {
            val chooser = withContext(Dispatchers.IO) {
                planShare(list.name, rows, comma, options.attach)?.let { ShareFiles.chooser(context, it) }
            }
            if (!current()) return@LaunchedEffect
            if (chooser != null) {
                context.startActivity(chooser.intent)
                chooser.warning?.let { Toast.makeText(context, resources.getString(it, chooser.omittedPhotos), Toast.LENGTH_LONG).show() }
            }
            model.shareFinished(if (chooser == null) R.string.list_share_empty else null)
        } catch (e: CancellationException) { throw e }
        catch (e: ShareLimit) { if (current()) model.shareFinished(e.resource) }
        catch (_: Exception) { if (current()) model.shareFinished(R.string.list_share_failed) }
    }
}

@Composable
internal fun ExportQr(list: ShoppingList, rows: List<ListItem>, options: ListDialog.Qr, model: ListsViewModel) {
    val code by produceState<QrExport?>(null, list, rows, options) {
        value = withContext(Dispatchers.Default) { encodeListQr(list.name, rows, options.onlyUnchecked) }
    }
    Dialog(onDismissRequest = { model.dialog(null) }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.list_share_qr), style = MaterialTheme.typography.titleLarge)
                when (val result = code) {
                    null -> CircularProgressIndicator()
                    is QrExport.Ready -> key(result.payload) {
                        var failed by remember { mutableStateOf(false) }
                        val bitmap by produceState<android.graphics.Bitmap?>(null) {
                            value = withContext(Dispatchers.Default) {
                                val image = generateBarcode(BarcodeFormat.QR_CODE, result.payload, "UTF-8", 720, 720)
                                (image as? BarcodeImage.Ready)?.matrix?.toBitmap()
                            }
                            failed = value == null
                        }
                        bitmap?.let {
                            Image(it.asImageBitmap(), stringResource(R.string.list_qr_image, list.name),
                                Modifier.fillMaxWidth().aspectRatio(1f).background(Color.White),
                                filterQuality = FilterQuality.None)
                        }
                        if (failed) ListError(R.string.barcode_unavailable)
                    }
                    QrExport.Empty -> Text(stringResource(if (options.onlyUnchecked) R.string.list_qr_all_checked else R.string.list_share_empty))
                    QrExport.TooLarge -> {
                        Text(stringResource(R.string.list_qr_too_large))
                        if (!options.onlyUnchecked) TextButton(onClick = { model.dialog(ListDialog.Qr(true)) }) {
                            Text(stringResource(R.string.list_qr_remaining))
                        }
                    }
                }
                if (code == QrExport.TooLarge || (code == QrExport.Empty && options.onlyUnchecked)) {
                    TextButton(onClick = { model.dialog(ListDialog.Share(false)) }) { Text(stringResource(R.string.list_share)) }
                }
                TextButton(onClick = { model.dialog(null) }) { Text(stringResource(R.string.form_back)) }
            }
        }
    }
}
