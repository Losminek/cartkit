package cz.cartkit.app.lists

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import cz.cartkit.shared.card.opaqueStoreColor
import cz.cartkit.app.displayUnit
import androidx.compose.ui.platform.LocalResources
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardCamera
import cz.cartkit.app.media.ZoomablePhoto
import cz.cartkit.app.cards.StoredPhoto
import cz.cartkit.shared.card.darkInk
import cz.cartkit.shared.list.ListSummary
import cz.cartkit.shared.list.Suggestion
import cz.cartkit.shared.list.suggestions
import cz.cartkit.shared.model.ListItem
import cz.cartkit.shared.model.ShoppingList
import java.text.DecimalFormatSymbols
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ListsScreen(model: ListsViewModel, imports: ListImportViewModel, back: () -> Unit) {
    val state by model.state.collectAsState()
    LaunchedEffect(model) { model.enterTab() }
    val dialog = state.dialog
    val current = state.current
    val host = remember { SnackbarHostState() }
    val deleted = stringResource(R.string.item_deleted)
    val undoLabel = stringResource(R.string.item_undo)
    LaunchedEffect(state.undo) {
        state.undo?.let { row ->
            val result = host.showSnackbar(deleted, undoLabel, duration = SnackbarDuration.Long)
            model.finishUndo(row, result == SnackbarResult.ActionPerformed)
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val target = model.state.value.dialog as? ListDialog.Photo
        if (target?.stage == PhotoStage.PICKER) {
            if (uri == null) model.dialog(null) else model.gallery(target, uri)
        }
    }
    fun pick(target: ListDialog.Photo) {
        model.dialog(target.copy(stage = PhotoStage.PICKER))
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    Box(Modifier.fillMaxSize().imePadding()) {
        Column(Modifier.fillMaxSize()) {
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (dialog == null) state.message?.let { ListError(it) }
            if (dialog is ListDialog.Photo && dialog.stage == PhotoStage.CAMERA) {
                BackHandler { model.dialog(null) }
                CardCamera(true, {}, { model.captured(dialog, it) }, { model.dialog(null) }, { pick(dialog) })
            } else if (dialog is ListDialog.Photo && dialog.stage in setOf(PhotoStage.PICKER, PhotoStage.PREPARING)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else if (current == null) {
                ListOverview(state.overview, { model.dialog(ListDialog.New()) }, model::open, imports)
            } else key(current.list.id) {
                ListToolbar(current.list, model, imports, back)
                if (!current.list.archived) QuickEntry(state, model)
                val rows = state.items
                val today by produceState(java.time.Instant.now().toString()) {
                    val zone = java.time.ZoneId.of("Europe/Prague")
                    while (true) {
                        val now = java.time.ZonedDateTime.now(zone)
                        value = now.toInstant().toString()
                        val midnight = now.toLocalDate().plusDays(1).atStartOfDay(zone)
                        kotlinx.coroutines.delay(java.time.Duration.between(now, midnight).toMillis().coerceAtLeast(1L))
                    }
                }
                LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 16.dp)) {
                    val firstChecked = rows.indexOfFirst { it.checked }
                    items(rows.size, key = { rows[it].id.toString() }) { index ->
                        if (index == firstChecked) {
                            val count = rows.size - firstChecked
                            Text(pluralStringResource(R.plurals.item_cart, count, count),
                                Modifier.padding(vertical = 12.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                        }
                        ItemRow(rows[index], current.list.archived, model, today)
                        HorizontalDivider()
                    }
                }
            }
        }
        SnackbarHost(host, Modifier.align(Alignment.BottomCenter))
    }
    ListDialogs(state, model, ::pick, back)
}

@Composable
internal fun ListError(id: Int) {
    Text(stringResource(id), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun ListOverview(summaries: List<ListSummary>, create: () -> Unit, open: (kotlin.uuid.Uuid) -> Unit,
                         imports: ListImportViewModel) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = create) { Text(stringResource(R.string.list_new)) }
                ImportMenu(imports)
            }
        }
        if (summaries.isEmpty()) item { Text(stringResource(R.string.lists_empty)) }
        items(summaries.filterNot { it.list.archived }, key = { it.list.id.toString() }) { summary ->
            SummaryRow(summary) { open(summary.list.id) }
        }
        val archive = summaries.filter { it.list.archived }
        if (archive.isNotEmpty()) item {
            val status = stringResource(if (expanded) R.string.expanded else R.string.collapsed)
            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.semantics { stateDescription = status }) {
                Text(pluralStringResource(R.plurals.list_archive_count, archive.size, archive.size))
                Icon(painterResource(if (expanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more), null)
            }
        }
        if (expanded) items(archive, key = { it.list.id.toString() }) { summary ->
            SummaryRow(summary) { open(summary.list.id) }
        }
    }
}

@Composable
internal fun SummaryRow(summary: ListSummary, modifier: Modifier = Modifier, open: () -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.open_list), onClick = open).heightIn(min = 48.dp).padding(12.dp)) {
            Text(summary.list.name, style = MaterialTheme.typography.titleMedium)
            if (summary.past) Text(stringResource(R.string.list_past), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(if (summary.total == 0) stringResource(R.string.list_empty) else
                pluralStringResource(R.plurals.list_remaining, summary.remaining, summary.remaining, summary.total),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            summary.store?.let { store ->
                val color = opaqueStoreColor(store.colorArgb)
                Text(store.name, Modifier.padding(top = 4.dp).background(Color(color), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium,
                    color = if (darkInk(color)) Color.Black else Color.White)
            }
        }
    }
}

@Composable
private fun ListToolbar(list: ShoppingList, model: ListsViewModel, imports: ListImportViewModel, back: () -> Unit) {
    val pick = screenshotPicker(imports, list.storeId, list.id)
    var options by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(list.name, Modifier.weight(1f).padding(vertical = 20.dp).semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
        TextButton(onClick = back) { Text(stringResource(R.string.form_back)) }
        Box {
            TextButton(onClick = { options = true }) { Text(stringResource(R.string.list_more)) }
            DropdownMenu(options, { options = false }) {
                if (!list.archived) DropdownMenuItem(text = { Text(stringResource(R.string.shared_screenshot)) },
                    onClick = { options = false; pick() })
                DropdownMenuItem(text = { Text(stringResource(R.string.list_share)) },
                    onClick = { options = false; model.dialog(ListDialog.Share(false)) })
                DropdownMenuItem(text = { Text(stringResource(R.string.list_share_photos)) },
                    onClick = { options = false; model.dialog(ListDialog.Share(true)) })
                DropdownMenuItem(text = { Text(stringResource(R.string.list_share_qr)) },
                    onClick = { options = false; model.dialog(ListDialog.Qr()) })
                if (!list.archived) DropdownMenuItem(text = { Text(stringResource(R.string.list_rename)) },
                    onClick = { options = false; model.dialog(ListDialog.Rename(list)) })
                DropdownMenuItem(text = { Text(stringResource(if (list.archived) R.string.list_unarchive else R.string.list_archive_action)) },
                    onClick = { options = false; model.archive(list) })
                DropdownMenuItem(text = { Text(stringResource(R.string.card_delete)) },
                    onClick = { options = false; model.dialog(ListDialog.Delete(list)) })
            }
        }
    }
    if (list.archived) {
        Text(stringResource(R.string.widget_archived))
        Button(onClick = { model.dialog(ListDialog.Reuse(list)) }) { Text(stringResource(R.string.list_reuse)) }
    }
}

@Composable
private fun QuickEntry(state: ListsState, model: ListsViewModel) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(state.focusEntry) {
        if (state.focusEntry) {
            focus.requestFocus()
            model.focusedEntry()
        }
    }
    val submit = { model.submit(); focus.requestFocus(); Unit }
    OutlinedTextField(state.draft.text, { model.type(it) }, Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent {
        if (it.key == Key.Enter || it.key == Key.NumPadEnter) {
            if (it.type == KeyEventType.KeyDown && it.nativeKeyEvent.repeatCount == 0) submit()
            true
        } else false
    }, singleLine = true, label = { Text(stringResource(R.string.item_input)) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }),
        trailingIcon = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { model.dialog(ListDialog.Photo(null)) }) {
                    Icon(painterResource(R.drawable.ic_item_camera), stringResource(R.string.item_photo_action))
                }
                if (state.draft.text.isNotBlank()) TextButton(onClick = submit) { Text(stringResource(R.string.quick_add)) }
            }
        })
    state.draft.photo?.let { photo ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            ZoomablePhoto(photo.files.image, photo.files.thumb, stringResource(R.string.item_photo_draft),
                Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)))
            TextButton(onClick = { model.removePhoto(null) }) { Text(stringResource(R.string.item_photo_remove)) }
        }
    }
    val chips by produceState<List<Suggestion>>(emptyList(), state.history, state.items, state.draft.text) {
        value = withContext(Dispatchers.Default) { suggestions(state.history, state.items, state.draft.text) }
    }
    if (chips.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        chips.forEach { chip ->
            SuggestionChip(onClick = { model.type(chip.text, chip.category); focus.requestFocus() }, label = { Text(chip.text) })
        }
    }
}

@Composable
internal fun resolvedPhoto(row: ListItem, model: ListsViewModel, thumbnail: Boolean): java.io.File? =
    key(row.id, row.photoPath, thumbnail) {
        produceState<java.io.File?>(null) {
            value = withContext(Dispatchers.IO) { model.photoFile(row, thumbnail) }
        }.value
    }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemRow(row: ListItem, archived: Boolean, model: ListsViewModel, today: String) {
    val edit = stringResource(R.string.card_edit)
    val photo = stringResource(R.string.item_photo_action)
    val move = stringResource(R.string.item_move)
    val delete = stringResource(R.string.card_delete)
    val archivedState = stringResource(if (row.checked) R.string.archived_checked else R.string.archived_unchecked)
    val modifier = if (archived) Modifier.semantics(mergeDescendants = true) { stateDescription = archivedState } else Modifier.combinedClickable(
        role = Role.Checkbox, onLongClick = { model.dialog(ListDialog.Actions(row)) }, onClick = { model.check(row) },
    ).semantics {
        toggleableState = ToggleableState(row.checked)
        customActions = listOf(
            CustomAccessibilityAction(edit) { model.dialog(ListDialog.Edit(row)); true },
            CustomAccessibilityAction(photo) { model.dialog(ListDialog.Photo(row)); true },
            CustomAccessibilityAction(move) { model.dialog(ListDialog.Move(row)); true },
            CustomAccessibilityAction(delete) { model.delete(row); true },
        )
    }
    Row(Modifier.fillMaxWidth().then(modifier).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!archived) Checkbox(row.checked, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
        Column(Modifier.weight(1f)) {
            Text(row.text, color = if (row.checked) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                textDecoration = if (row.checked) TextDecoration.LineThrough else null)
            val price = row.offerPriceMinor
            val until = row.offerValidTo
            if (price != null && until != null) OfferPrice(price, until, today)
            else if (price != null) Text(cz.cartkit.app.displayCzk(java.math.BigDecimal.valueOf(price, 2),
                LocalConfiguration.current.locales[0]))
            row.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        row.quantity?.let { quantity ->
            val locale = LocalConfiguration.current.locales[0]
            val localized = quantity.replace('.', DecimalFormatSymbols.getInstance(locale).decimalSeparator)
            Text(listOfNotNull(localized, LocalResources.current.displayUnit(row.unit)).joinToString(" "), Modifier.padding(horizontal = 6.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val thumbnail = resolvedPhoto(row, model, true)
        if (row.photoPath == null && row.flyerPage != null) cz.cartkit.app.flyers.FlyerPhotoLink(row)
        thumbnail?.let { file ->
            Box(Modifier.size(48.dp).clickable(role = Role.Button, onClickLabel = stringResource(R.string.open_photo)) { model.dialog(ListDialog.Zoom(row)) }, contentAlignment = Alignment.Center) {
                StoredPhoto(file, stringResource(R.string.item_photo_desc, row.text), Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)))
            }
        }
    }
}

@Composable
internal fun OfferPrice(price: Long, until: String, today: String) {
    val expired = cz.cartkit.shared.list.offerState(until, today) == cz.cartkit.shared.list.OfferState.EXPIRED
    val money = cz.cartkit.app.displayCzk(java.math.BigDecimal.valueOf(price, 2), LocalConfiguration.current.locales[0])
    val validity = cz.cartkit.app.flyers.offerUntil(until)
    val label = stringResource(if (expired) R.string.fs_expired else R.string.fs_valid, money, validity)
    Text(label, Modifier.clearAndSetSemantics { contentDescription = label },
        textDecoration = if (expired) TextDecoration.LineThrough else null, style = MaterialTheme.typography.bodyMedium)
}
