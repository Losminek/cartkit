package cz.cartkit.app.lists

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import cz.cartkit.app.displayUnit
import androidx.compose.ui.platform.LocalResources
import cz.cartkit.app.R
import cz.cartkit.app.cards.Choice
import cz.cartkit.app.media.PhotoViewer
import cz.cartkit.app.ui.components.DayButton
import cz.cartkit.app.flyers.FlyerPhotoLink
import cz.cartkit.shared.FieldLimits
import cz.cartkit.app.flyers.editPrice
import cz.cartkit.app.flyers.manualPrice
import cz.cartkit.shared.ItemSource
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.card.searchKey
import cz.cartkit.shared.list.ArchiveChoice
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
            is ListDialog.SaveTemplate -> SaveTemplateDialog(dialog.original, state, model, close)
            is ListDialog.TemplateActions -> ActionDialog(dialog.original.name, state, close) {
                Action(R.string.list_rename) { model.dialog(ListDialog.Rename(dialog.original)) }
                Action(R.string.card_delete) { model.delete(dialog.original) }
            }
            is ListDialog.Archive -> if (dialog.chooseTarget) {
                val targets = state.overview.map { it.list }.filter { !it.archived && it.id != dialog.original.id }
                var targetId by rememberSaveable { mutableStateOf(targets.firstOrNull()?.id?.toString()) }
                var name by rememberSaveable { mutableStateOf("") }
                val target = targets.firstOrNull { it.id.toString() == targetId }
                FormDialog(R.string.archive_move, state, close, {
                    val choice = target?.let { ArchiveChoice.Move(it.id) } ?: ArchiveChoice.Create(name)
                    model.archive(dialog.original, choice)
                }, target != null || (targetId == null && validName(name))) {
                    Choice<String?>(stringResource(R.string.list_import_to), targetId, targets.map { it.id.toString() } + listOf(null),
                        { id -> if (id == null) stringResource(R.string.list_new)
                            else targets.find { it.id.toString() == id }?.name ?: stringResource(R.string.list_unavailable) }) { targetId = it }
                    if (targetId == null) NameField(name) { name = it }
                }
            } else ActionDialog(stringResource(R.string.archive_remaining), state, close) {
                Action(R.string.archive_move) { model.dialog(dialog.copy(chooseTarget = true)) }
                Action(R.string.archive_keep) { model.archive(dialog.original, ArchiveChoice.Keep) }
            }
            is ListDialog.Budget -> BudgetDialog(dialog.original, state, model, close)
            is ListDialog.Rename -> {
                var name by rememberSaveable { mutableStateOf(dialog.original.name) }
                FormDialog(R.string.list_rename, state, close, { model.rename(dialog.original, name) }, validName(name)) {
                    NameField(name, if (dialog.original.template) R.string.template_name else R.string.list_name) { name = it }
                }
            }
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
                PhotoViewer(file, stringResource(R.string.item_photo_desc, dialog.original.text), close) {
                    Box(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(8.dp)) {
                        FlyerPhotoLink(dialog.original)
                    }
                }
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
private fun NameField(value: String, label: Int = R.string.list_name, change: (String) -> Unit) {
    OutlinedTextField(value, change, singleLine = true, label = { Text(stringResource(label)) })
}

@Composable
private fun ListForm(state: ListsState, model: ListsViewModel, dialog: ListDialog, close: () -> Unit) {
    val source: ShoppingList? = (dialog as? ListDialog.Reuse)?.original
    val initialStore = (dialog as? ListDialog.New)?.store
    val options = remember(state.stores) {
        storeOptions(state.stores)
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
        if (kind == ListKind.DAY) DayButton(LocalDate.parse(day), { stringResource(R.string.list_date, it.orEmpty()) }) { day = it.toString() }
        NameField(name) { custom = it }
    }
}

@Composable
private fun SaveTemplateDialog(original: ShoppingList, state: ListsState, model: ListsViewModel, close: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(original.name) }
    val matching = remember(state.templates, original) {
        state.templates.map { it.list }.filter { it.kind == original.kind && it.storeId == original.storeId }
    }
    val canSave = validName(name) && !state.busy
    val atLimit = state.templates.size >= FieldLimits.TEMPLATES
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.template_save)) },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { NameField(name, R.string.template_name) { name = it } }
                if (atLimit) item { Text(stringResource(R.string.template_limit)) }
                state.message?.let { error -> item { ListError(error) } }
                items(matching, key = { it.id.toString() }) { template ->
                    TextButton(enabled = canSave, onClick = { model.saveTemplate(original, name, template) }) {
                        Text(stringResource(R.string.template_replace, template.name))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = canSave && !atLimit, onClick = { model.saveTemplate(original, name, null) }) {
                Text(stringResource(if (matching.isEmpty()) R.string.card_save else R.string.template_save_new))
            }
        },
        dismissButton = { Cancel(close) })
}

@Composable
private fun BudgetDialog(original: ShoppingList, state: ListsState, model: ListsViewModel, close: () -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    var amount by rememberSaveable { mutableStateOf(original.budgetMinor?.let { editPrice(it, locale) }.orEmpty()) }
    val parsed = manualPrice(amount)
    val valid = parsed != null && parsed in 1..FieldLimits.MAX_BUDGET_MINOR
    FormDialog(R.string.list_budget, state, close, { model.budget(original, parsed) }, valid) {
        MoneyField(amount, { amount = it }, R.string.list_budget_amount, amount.isNotEmpty() && !valid)
        if (original.budgetMinor != null) {
            TextButton(enabled = !state.busy, onClick = { model.budget(original, null) }) {
                Text(stringResource(R.string.list_budget_remove))
            }
        }
    }
}

@Composable
private fun MoneyField(value: String, change: (String) -> Unit, label: Int, invalid: Boolean) {
    OutlinedTextField(value, change, singleLine = true, label = { Text(stringResource(label)) },
        isError = invalid, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}

@Composable
private fun ItemEditor(row: ListItem, state: ListsState, model: ListsViewModel) {
    var text by rememberSaveable { mutableStateOf(row.text) }
    val locale = LocalConfiguration.current.locales[0]
    var quantity by rememberSaveable { mutableStateOf(row.quantity.orEmpty().replace('.', DecimalFormatSymbols.getInstance(locale).decimalSeparator)) }
    var unit by rememberSaveable { mutableStateOf(row.unit) }
    var note by rememberSaveable { mutableStateOf(row.note.orEmpty()) }
    var category by rememberSaveable { mutableStateOf(row.category.orEmpty()) }
    var price by rememberSaveable { mutableStateOf(row.offerPriceMinor?.let { editPrice(it, locale) }.orEmpty()) }
    val minor = manualPrice(price)
    val priceAllowed = row.source == ItemSource.MANUAL || row.offerValidTo != null
    val priceValid = price.isEmpty() || (minor != null && priceAllowed)
    val canonical = canonicalQuantity(quantity.trim())
    FormDialog(R.string.card_edit, state, { model.dialog(null) }, {
        model.edit(row, text, canonical, unit.takeIf { canonical != null }, category.trim().ifEmpty { null }, note.trim().ifEmpty { null }, minor)
    }, text.isNotBlank() && FieldLimits.itemText(text.trim()) && (quantity.isBlank() || canonical != null) && priceValid) {
        OutlinedTextField(text, { text = it }, label = { Text(stringResource(R.string.item_name)) })
        OutlinedTextField(quantity, { quantity = it }, singleLine = true, label = { Text(stringResource(R.string.item_quantity)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        if (canonical != null) Choice(stringResource(R.string.item_unit), unit, listOf(null) + quantityUnits,
            { LocalResources.current.displayUnit(it) ?: stringResource(R.string.item_no_unit) }) { unit = it }
        MoneyField(price, { price = it }, R.string.fs_price, !priceValid)
        if (!priceAllowed) Text(stringResource(R.string.list_price_requires_date))
        OutlinedTextField(category, { category = it }, singleLine = true, label = { Text(stringResource(R.string.item_category)) })
        val categories = remember(state.history, category) {
            state.history.mapNotNull { it.category }.distinctBy(::searchKey)
                .filter { it != category && searchKey(it).startsWith(searchKey(category)) }.take(8)
        }
        if (categories.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            categories.forEach { SuggestionChip(onClick = { category = it }, shape = MaterialTheme.shapes.extraSmall,
                label = { Text(it, style = MaterialTheme.typography.bodyMedium) }) }
        }
        OutlinedTextField(note, { note = it }, label = { Text(stringResource(R.string.card_note)) })
    }
}
