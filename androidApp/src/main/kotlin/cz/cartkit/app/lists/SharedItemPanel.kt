package cz.cartkit.app.lists

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cz.cartkit.app.R
import cz.cartkit.app.cards.Choice
import cz.cartkit.app.flyers.SelectablePage
import cz.cartkit.app.flyers.manualPrice
import kotlin.uuid.Uuid

@Composable
internal fun screenshotPicker(model: ListImportViewModel, store: Uuid?, list: Uuid?): () -> Unit {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) model.screenshot(uri, store, list)
    }
    return { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
}

@Composable
internal fun SharedItemPanel(form: SharedItemForm, model: ListImportViewModel, close: () -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val valid = form.price.isEmpty() || manualPrice(form.price) != null
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val title = stringResource(if (form.image == null) R.string.shared_as_item else R.string.shared_image_title)
                Text(title, style = MaterialTheme.typography.titleLarge)
                form.image?.let { bitmap ->
                    var tooSmall by remember(bitmap) { mutableStateOf(false) }
                    Text(stringResource(if (tooSmall) R.string.fs_small else R.string.shared_crop_hint))
                    BoxWithConstraints(Modifier.fillMaxWidth().height(220.dp).clipToBounds()) {
                        SelectablePage(bitmap, IntSize(bitmap.width, bitmap.height),
                            IntSize(constraints.maxWidth, constraints.maxHeight), 1, title, true, emptyList(), form.area,
                            {}, { tooSmall = true }, { selection ->
                                selection.area?.let { tooSmall = false; model.selectArea(it) }
                            }, {})
                    }
                    TextButton(onClick = { model.recognizeItem(locale) }, enabled = !form.recognizing) {
                        Text(stringResource(if (form.recognizing) R.string.fs_preparing else R.string.shared_recognize))
                    }
                    if (form.manualHint) Text(stringResource(R.string.fs_manual))
                }
                OutlinedTextField(form.name, { name -> model.editItem { it.copy(name = name.take(120), automaticName = false) } },
                    singleLine = true, label = { Text(stringResource(R.string.item_name)) })
                OutlinedTextField(form.price, { price -> model.editItem { it.copy(price = price.take(12), automaticPrice = false) } },
                    singleLine = true, label = { Text(stringResource(R.string.fs_price)) }, isError = !valid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                Choice<StoreOption?>(stringResource(R.string.list_store), form.store, listOf(null) + form.stores,
                    { it?.name ?: stringResource(R.string.shared_no_store) }) { store ->
                    val target = store?.id?.let { id ->
                        form.lists.filter { it.storeId == id }.maxByOrNull { it.updatedAt }
                    }
                    model.editItem { it.copy(store = store, target = target?.id) }
                }
                val options = form.lists.filter { form.store == null || form.store.id != null && it.storeId == form.store.id }
                Choice<Uuid?>(stringResource(R.string.list_import_to), form.target, listOf(null) + options.map { it.id },
                    { id -> options.find { it.id == id }?.name ?: stringResource(R.string.list_new) }) { id ->
                    val storeId = options.find { it.id == id }?.storeId
                    val store = storeId?.let { key -> form.stores.find { it.id == key } }
                    model.editItem { it.copy(target = id, store = store ?: it.store) }
                }
                Row {
                    Button(onClick = model::saveItem, enabled = valid && form.name.isNotBlank()) { Text(stringResource(R.string.card_save)) }
                    TextButton(onClick = close) { Text(stringResource(R.string.card_cancel)) }
                }
            }
        }
    }
}
