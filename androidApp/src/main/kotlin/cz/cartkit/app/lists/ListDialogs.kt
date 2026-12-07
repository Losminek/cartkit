package cz.cartkit.app.lists

import android.app.DatePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cz.cartkit.app.displayUnit
import androidx.compose.ui.platform.LocalResources
import cz.cartkit.app.R
import cz.cartkit.app.cards.Choice
import cz.cartkit.app.cards.StoredPhoto
import cz.cartkit.shared.FieldLimits
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.card.searchKey
import cz.cartkit.shared.chain.ChainCatalog
import cz.cartkit.shared.list.canonicalQuantity
import cz.cartkit.shared.list.listDate
import cz.cartkit.shared.list.quantityUnits
import cz.cartkit.shared.model.ListItem
import cz.cartkit.shared.model.ShoppingList
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.text.DecimalFormatSymbols

@Composable
internal fun ListDialogs(state: ListsState, model: ListsViewModel, pick: (ListDialog.Photo) -> Unit, close: () -> Unit) {
    val dialog = state.dialog ?: return
    key(dialog) {
        when (dialog) {
            is ListDialog.New, is ListDialog.Reuse -> ListForm(state, model, dialog, close)
            is ListDialog.Rename -> {
                var name by rememberSaveable { mutableStateOf(dialog.original.name) }
                FormDialog(R.string.list_rename, state, close, { model.rename(dialog.original, name) }, validName(name)) {
                    NameField(name) { name = it }
                }
            }
            is ListDialog.Delete -> AlertDialog(onDismissRequest = close,
                title = { Text(stringResource(R.string.list_delete_confirm, dialog.original.name)) },
                text = { state.message?.let { ListError(it) } },
                confirmButton = { TextButton(enabled = !state.busy, onClick = { model.delete(dialog.original) }) { Text(stringResource(R.string.card_delete)) } },
                dismissButton = { Cancel(close) })
            is ListDialog.Edit -> ItemEditor(dialog.original, state, model)
            is ListDialog.Actions -> ActionDialog(dialog.original.text, state, close) {
                Action(R.string.card_edit) { model.dialog(ListDialog.Edit(dialog.original)) }
                Action(R.string.item_photo_action) { model.dialog(ListDialog.Photo(dialog.original)) }
                Action(R.string.item_move) { model.dialog(ListDialog.Move(dialog.original)) }
                Action(R.string.card_delete) { model.delete(dialog.original) }
            }
            is ListDialog.Move -> ActionDialog(stringResource(R.string.item_move), state, close) {
                val targets = state.overview.filter { !it.list.archived && it.list.id != dialog.original.listId }
                if (targets.isEmpty()) Text(stringResource(R.string.item_move_empty))
                targets.forEach { target ->
                    TextButton(onClick = { model.move(dialog.original, target.list.id) }) { Text(target.list.name) }
                }
            }
            is ListDialog.Photo -> if (dialog.stage == PhotoStage.MENU) {
                ActionDialog(stringResource(R.string.item_photo_action), state, close) {
                    Action(R.string.take_photo) { model.dialog(dialog.copy(stage = PhotoStage.CAMERA)) }
                    Action(R.string.item_photo_gallery) { pick(dialog) }
                    if (dialog.original?.photoPath != null || (dialog.original == null && state.draft.photo != null)) {
                        Action(R.string.item_photo_remove) { model.removePhoto(dialog.original) }
                    }
                }
            }
            is ListDialog.Share -> state.current?.let { current ->
                var confirmed by rememberSaveable { mutableStateOf(false) }
                if (!confirmed && state.items.any { it.photoSource == cz.cartkit.shared.PhotoSource.FLYER }) {
                    AlertDialog(onDismissRequest = close, text = { Text(stringResource(R.string.fs_share_notice)) },
                        confirmButton = { TextButton(onClick = { confirmed = true }) { Text(stringResource(R.string.list_share)) } },
                        dismissButton = { Cancel(close) })
                } else ExportShare(current.list, state.items, dialog, model)
            }
            is ListDialog.Qr -> state.current?.let { ExportQr(it.list, state.items, dialog, model) }
            is ListDialog.Zoom -> resolvedPhoto(dialog.original, model, false)?.let { file ->
                FullPhoto(file, stringResource(R.string.item_photo_desc, dialog.original.text), close, dialog.original)
            }
        }
    }
}

@Composable
private fun Cancel(close: () -> Unit) { TextButton(onClick = close) { Text(stringResource(R.string.card_cancel)) } }

@Composable
private fun Action(label: Int, run: () -> Unit) {
    TextButton(onClick = run, modifier = Modifier.fillMaxWidth()) { Text(stringResource(label)) }
}

@Composable
private fun ActionDialog(title: String, state: ListsState, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            content()
            state.message?.let { ListError(it) }
        }
    }, confirmButton = { Cancel(close) })
}

@Composable
private fun FormDialog(title: Int, state: ListsState, close: () -> Unit, save: () -> Unit,
                       valid: Boolean, content: @Composable ColumnScope.() -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(title)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
            state.message?.let { ListError(it) }
        } },
        dismissButton = { Cancel(close) },
        confirmButton = { TextButton(onClick = save, enabled = valid && !state.busy) { Text(stringResource(R.string.card_save)) } })
}

private fun validName(name: String) = name.isNotBlank() && name.length <= FieldLimits.NAME

@Composable
private fun NameField(value: String, change: (String) -> Unit) {
    OutlinedTextField(value, change, singleLine = true, label = { Text(stringResource(R.string.list_name)) })
}

@Composable
private fun ListForm(state: ListsState, model: ListsViewModel, dialog: ListDialog, close: () -> Unit) {
    val source: ShoppingList? = (dialog as? ListDialog.Reuse)?.original
    val initialStore = (dialog as? ListDialog.New)?.store
    val options = remember(state.stores) {
        state.stores.map { StoreOption(it.name, it.colorArgb, it.id, it.chainId) } +
            ChainCatalog.entries.filter { chain -> state.stores.none { it.chainId == chain.id } }
                .map { StoreOption(it.name, it.color, null, it.id) }
    }
    fun storeKey(store: StoreOption) = store.id?.toString() ?: store.chain
    var storeId by rememberSaveable { mutableStateOf(initialStore?.id?.toString()) }
    val store = when {
        initialStore != null && initialStore.id.toString() == storeId ->
            StoreOption(initialStore.name, initialStore.colorArgb, initialStore.id, initialStore.chainId)
        storeId == null -> options.firstOrNull()
        else -> options.find { storeKey(it) == storeId }
    }
    var kind by rememberSaveable { mutableStateOf(source?.kind ?: if (initialStore != null) ListKind.STORE else ListKind.FREE) }
    var day by rememberSaveable { mutableStateOf(localListDay(Instant.now(), ZoneId.systemDefault())) }
    val locale = LocalConfiguration.current.locales[0]
    val pattern = stringResource(R.string.list_date_pattern)
    val dayName = remember(day, locale, pattern) {
        LocalDate.parse(day).format(DateTimeFormatter.ofPattern(pattern, locale)).replaceFirstChar { it.titlecase(locale) }
    }
    val suggested = when {
        kind == ListKind.DAY -> dayName
        source != null -> source.name
        kind == ListKind.STORE -> store?.name.orEmpty()
        else -> ""
    }
    var custom by rememberSaveable { mutableStateOf<String?>(null) }
    val name = custom ?: suggested
    val date = day.takeIf { kind == ListKind.DAY }
    FormDialog(if (source == null) R.string.list_new else R.string.list_reuse, state, close, {
        if (source != null) model.reuse(source, name, date) else model.create(name, kind, date, store)
    }, validName(name) && (date == null || listDate(date) != null) && (source != null || kind != ListKind.STORE || store != null)) {
        if (source == null && initialStore == null) Choice(stringResource(R.string.list_kind), kind, ListKind.entries, {
            stringResource(when (it) {
                ListKind.FREE -> R.string.list_free
                ListKind.STORE -> R.string.list_store
                ListKind.DAY -> R.string.list_day
            })
        }) { kind = it; custom = null }
        if (source == null && kind == ListKind.STORE) {
            Choice<StoreOption?>(stringResource(R.string.list_store), store, options, { it?.name ?: stringResource(R.string.choose_store) }) {
                if (it != null) { storeId = storeKey(it); custom = null }
            }
        }
        if (kind == ListKind.DAY) DayPicker(day) { day = it }
        NameField(name) { custom = it }
    }
}

@Composable
private fun DayPicker(value: String, change: (String) -> Unit) {
    val context = LocalContext.current
    var open by rememberSaveable { mutableStateOf(false) }
    val formatter = DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
        .withLocale(LocalConfiguration.current.locales[0])
    OutlinedButton(onClick = { open = true }) { Text(stringResource(R.string.list_date, LocalDate.parse(value).format(formatter))) }
    if (open) DisposableEffect(value) {
        val day = LocalDate.parse(value)
        val picker = DatePickerDialog(context, { _, y, m, d ->
            change(LocalDate.of(y, m + 1, d).toString())
            open = false
        }, day.year, day.monthValue - 1, day.dayOfMonth)
        picker.setOnCancelListener { open = false }
        picker.show()
        onDispose { picker.dismiss() }
    }
}

@Composable
private fun ItemEditor(row: ListItem, state: ListsState, model: ListsViewModel) {
    var text by rememberSaveable { mutableStateOf(row.text) }
    val locale = LocalConfiguration.current.locales[0]
    var quantity by rememberSaveable { mutableStateOf(row.quantity.orEmpty().replace('.', DecimalFormatSymbols.getInstance(locale).decimalSeparator)) }
    var unit by rememberSaveable { mutableStateOf(row.unit) }
    var note by rememberSaveable { mutableStateOf(row.note.orEmpty()) }
    var category by rememberSaveable { mutableStateOf(row.category.orEmpty()) }
    val canonical = canonicalQuantity(quantity.trim())
    FormDialog(R.string.card_edit, state, { model.dialog(null) }, {
        model.edit(row, text, canonical, unit.takeIf { canonical != null }, category.trim().ifEmpty { null }, note.trim().ifEmpty { null })
    }, text.isNotBlank() && FieldLimits.itemText(text.trim()) && (quantity.isBlank() || canonical != null)) {
        OutlinedTextField(text, { text = it }, label = { Text(stringResource(R.string.item_name)) })
        OutlinedTextField(quantity, { quantity = it }, singleLine = true, label = { Text(stringResource(R.string.item_quantity)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        if (canonical != null) Choice(stringResource(R.string.item_unit), unit, listOf(null) + quantityUnits,
            { LocalResources.current.displayUnit(it) ?: stringResource(R.string.item_no_unit) }) { unit = it }
        OutlinedTextField(category, { category = it }, singleLine = true, label = { Text(stringResource(R.string.item_category)) })
        val categories = remember(state.history, category) {
            state.history.mapNotNull { it.category }.distinctBy(::searchKey)
                .filter { it != category && searchKey(it).startsWith(searchKey(category)) }.take(8)
        }
        if (categories.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            categories.forEach { SuggestionChip(onClick = { category = it }, label = { Text(it) }) }
        }
        OutlinedTextField(note, { note = it }, label = { Text(stringResource(R.string.card_note)) })
    }
}

@Composable
private fun FullPhoto(file: java.io.File, description: String, close: () -> Unit, row: ListItem) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        var zoom by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Box(Modifier.fillMaxSize().pointerInput(file) {
                detectTapGestures(onDoubleTap = {
                    zoom = if (zoom == 1f) 2f else 1f
                    offset = Offset.Zero
                })
            }.pointerInput(file) {
                detectTransformGestures { _, pan, scale, _ ->
                    zoom = (zoom * scale).coerceIn(1f, 5f)
                    val x = size.width * (zoom - 1f) / 2
                    val y = size.height * (zoom - 1f) / 2
                    offset = Offset((offset.x + pan.x).coerceIn(-x, x), (offset.y + pan.y).coerceIn(-y, y))
                }
            }) {
                StoredPhoto(file, description, Modifier.fillMaxSize().graphicsLayer {
                    scaleX = zoom; scaleY = zoom; translationX = offset.x; translationY = offset.y
                })
            }
            Box(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(8.dp)) {
                cz.cartkit.app.flyers.FlyerPhotoLink(row)
            }
            FilledTonalButton(onClick = close, modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp)) {
                Text(stringResource(R.string.item_photo_close))
            }
        }
    }
}
