package cz.cartkit.app.lists

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.Duration
import cz.cartkit.app.ui.theme.NakupyType
import cz.cartkit.app.ui.theme.CartPaper
import cz.cartkit.app.flyers.FlyerListing
import cz.cartkit.app.ui.components.CartSnackbarHost
import cz.cartkit.app.ui.components.FlyerValidity
import cz.cartkit.app.ui.components.UndoEffect
import cz.cartkit.app.ui.components.ValidityChip
import cz.cartkit.app.ui.theme.LocalCartColors
import cz.cartkit.shared.card.StoreCard
import cz.cartkit.app.nav.recentCardOrder
import kotlin.uuid.Uuid
import cz.cartkit.shared.PhotoSource
import cz.cartkit.app.displayCzk
import cz.cartkit.app.displayUnit
import androidx.compose.ui.platform.LocalResources
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardCamera
import cz.cartkit.app.media.ZoomablePhoto
import cz.cartkit.app.cards.StoredPhoto
import cz.cartkit.shared.list.Suggestion
import cz.cartkit.shared.list.ListTotal
import cz.cartkit.shared.list.listTotal
import cz.cartkit.shared.list.suggestions
import cz.cartkit.shared.model.ListItem
import cz.cartkit.shared.model.ShoppingList
import java.text.DecimalFormatSymbols
import java.math.BigDecimal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun listStoreCard(list: ShoppingList, rows: List<StoreCard>): Uuid? {
    if (list.archived || list.template || list.storeId == null) return null
    return rows.asSequence().map { it.card }.filter { it.storeId == list.storeId && it.deletedAt == null }
        .minWithOrNull(recentCardOrder)?.id
}

@Composable
internal fun ListsScreen(model: ListsViewModel, imports: ListImportViewModel, showLogos: Boolean = true,
                        cards: List<StoreCard> = emptyList(), openCard: ((Uuid, Uuid) -> Unit)? = null,
                        openWatch: ((Uuid, String) -> Unit)? = null,
                        cancelPendingCardOpen: () -> Unit = {}, back: () -> Unit) {
    val state by model.state.collectAsState()
    LaunchedEffect(model) { model.enterTab() }
    val dialog = state.dialog
    val current = state.current
    val host = remember { SnackbarHostState() }
    UndoEffect(host, state.undo, model.undoVisits, model::finishUndo)

    val duplicateText = stringResource(R.string.list_duplicate)
    val addAnyway = stringResource(R.string.list_add_anyway)
    LaunchedEffect(state.duplicate) {
        state.duplicate?.let { submission ->
            val result = host.showSnackbar(duplicateText, addAnyway, duration = SnackbarDuration.Long)
            model.finishDuplicate(submission, result == SnackbarResult.ActionPerformed)
        }
    }
    val importPage by imports.page.collectAsState()
    val opened = importPage as? ImportPage.Opened
    opened?.addition?.takeIf { it.duplicate && it.listId == state.selected }?.let { result ->
        val text = stringResource(R.string.list_added_duplicate, result.listName)
        LaunchedEffect(result) {
            host.showSnackbar(text)
            imports.additionShown(result)
        }
    }

    state.templateResult?.takeIf { it.list.id == current?.list?.id }?.let { result ->
        val text = if (result.skipped == 0) {
            pluralStringResource(R.plurals.template_added, result.added, result.added)
        } else {
            pluralStringResource(R.plurals.template_created, result.skipped, result.added, result.skipped)
        }
        LaunchedEffect(result) {
            host.showSnackbar(text)
            model.templateResultShown(result)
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
                ListOverview(state.overview, state.templates, { model.dialog(ListDialog.New()) }, model::open,
                    model::createFromTemplate, { model.dialog(ListDialog.TemplateActions(it)) }, state.busy, imports, showLogos)
            } else key(current.list.id) {
                var cartExpanded by rememberSaveable { mutableStateOf(true) }
                val scroll = androidx.compose.foundation.lazy.rememberLazyListState()
                if (state.browsingFlyers) {
                    ListFlyers(current.store?.chainId, current.list.id, showLogos, imports) { model.browseFlyers(false) }
                } else {
                    val launch = screenshotPicker(imports, current.list.storeId, current.list.id)
                    val pick = { cancelPendingCardOpen(); launch() }
                    val card = remember(current.list, cards) { listStoreCard(current.list, cards) }
                    ListToolbar(current.list, current.store, model, pick, back, card, openCard)
                    if (openWatch != null && current.list.kind == cz.cartkit.shared.ListKind.STORE) {
                        cz.cartkit.app.watchlist.WatchOffersRow(current.store?.chainId) { openWatch(current.list.id, it) }
                    }
                    val rows = state.items
                    val zone = remember { ZoneId.of("Europe/Prague") }
                    val today by produceState(LocalDate.now(zone)) {
                        while (true) {
                            val now = ZonedDateTime.now(zone)
                            value = now.toLocalDate()
                            val midnight = now.toLocalDate().plusDays(1).atStartOfDay(zone)
                            kotlinx.coroutines.delay(Duration.between(now, midnight).toMillis().coerceAtLeast(1L))
                        }
                    }
                    ListTotalRow(remember(rows, today) { listTotal(rows, today.toString()) }, current.list.budgetMinor)
                    val (checked, remaining) = remember(rows) { rows.partition { it.checked } }
                    val focus = remember { FocusRequester() }
                    if (!current.list.archived) QuickEntry(state, model, focus)
                    LaunchedEffect(state.focusEntry) { if (state.focusEntry) scroll.scrollToItem(0) }
                    LazyColumn(Modifier.fillMaxWidth(), state = scroll, contentPadding = PaddingValues(bottom = 16.dp)) {
                        if (!current.list.archived) item(key = "suggestions") {
                            QuickEntryExtras(state, model, focus, pick, cancelPendingCardOpen) { model.browseFlyers(true) }
                        }
                        if (state.aisleSessions >= 2 && current.store != null) item(key = "aisle-order") {
                            val label = stringResource(R.string.list_aisle_order, state.aisleSessions)
                            Row(Modifier.fillMaxWidth().toggleable(state.aisleEnabled, role = Role.Switch) { enabled ->
                                model.setAisleEnabled(requireNotNull(current.list.storeId), enabled)
                            }.heightIn(min = 48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(label, style = MaterialTheme.typography.bodyMedium)
                                    if (!state.aisleEnabled) Text(stringResource(R.string.list_by_addition),
                                        style = MaterialTheme.typography.labelMedium)
                                }
                                Switch(checked = state.aisleEnabled, onCheckedChange = null)
                            }
                        }
                        items(remaining, key = { it.id.toString() }) { row ->
                            ItemRow(row, current.list.archived, model, today, row == remaining.first(), row == remaining.last(), Modifier.animateItem())
                        }
                        if (checked.isNotEmpty()) item(key = "cart") {
                            val status = stringResource(if (cartExpanded) R.string.expanded else R.string.collapsed)
                            TextButton(onClick = { cartExpanded = !cartExpanded },
                                modifier = Modifier.fillMaxWidth().semantics { stateDescription = status; heading() }) {
                                Icon(painterResource(if (cartExpanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more), null)
                                Text(pluralStringResource(R.plurals.item_cart, checked.size, checked.size),
                                    style = MaterialTheme.typography.titleMedium)
                            }
                        }
                        if (cartExpanded) items(checked, key = { it.id.toString() }) { row ->
                            ItemRow(row, current.list.archived, model, today, row == checked.first(), row == checked.last(), Modifier.animateItem())
                        }
                    }
                }
            }
        }
        CartSnackbarHost(host, Modifier.align(Alignment.BottomCenter))
    }
    ListDialogs(state, model, ::pick, back)
}

@Composable
private fun ListFlyers(storeChain: String?, list: kotlin.uuid.Uuid, showLogos: Boolean, imports: ListImportViewModel, close: () -> Unit) {
    var filter by rememberSaveable(storeChain) {
        mutableStateOf(storeChain?.takeIf { id -> cz.cartkit.shared.chain.ChainCatalog.entries.any { it.id == id } })
    }
    var settings by rememberSaveable { mutableStateOf(false) }
    var manualSelection by rememberSaveable { mutableStateOf(false) }
    val back = { if (settings) settings = false else close() }
    BackHandler(onBack = back)
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.form_back)) }
        Text(stringResource(if (settings) R.string.fl_settings else R.string.list_from_flyer),
            style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    }
    if (settings) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            cz.cartkit.app.flyers.FlyerSettings(openSelection = {
                filter = it
                manualSelection = true
                settings = false
            }, initiallyExpanded = true)
        }
    } else {
        FlyerListing(filter, showLogos, imports = imports, initialList = list, clearFilter = { filter = null },
            manualOnOpen = manualSelection, consumed = { manualSelection = false }, openSettings = { settings = true })
    }
}

@Composable
internal fun ListError(id: Int) {
    Text(stringResource(id), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun ListToolbar(list: ShoppingList, store: cz.cartkit.shared.model.Store?, model: ListsViewModel, pick: () -> Unit, back: () -> Unit,
                        card: Uuid?, openCard: ((Uuid, Uuid) -> Unit)?) {
    var options by remember { mutableStateOf(false) }
    var forget by rememberSaveable { mutableStateOf(false) }
    val canForget = !list.archived && !list.template && store != null
    if (forget && canForget) AisleResetDialog(
        stringResource(if (store.chainId == null) R.string.list_aisle_confirm_store else R.string.list_aisle_confirm_chain, store.name),
        dismiss = { forget = false }, confirm = { forget = false; model.forgetAisles(store) })
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.form_back)) }
        Text(list.name, Modifier.weight(1f).padding(vertical = 12.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        if (openCard != null && store != null && card != null) IconButton(onClick = { openCard(list.id, card) }) {
            Icon(painterResource(R.drawable.ic_cards), stringResource(R.string.list_open_store_card, store.name))
        }
        IconButton(onClick = { model.dialog(ListDialog.Share(false)) }) {
            Icon(painterResource(R.drawable.ic_share), stringResource(R.string.list_share))
        }
        Box {
            IconButton(onClick = { options = true }) {
                Icon(painterResource(R.drawable.ic_more), stringResource(R.string.list_more))
            }
            DropdownMenu(options, { options = false }, shape = MaterialTheme.shapes.small,
                containerColor = LocalCartColors.current.menu) {
                val dismiss = { options = false }
                if (!list.archived) ListMenuItem(R.string.shared_screenshot, dismiss, pick)
                ListMenuItem(R.string.template_save, dismiss) { model.dialog(ListDialog.SaveTemplate(list)) }
                if (!list.archived) ListMenuItem(R.string.list_budget_menu, dismiss) { model.dialog(ListDialog.Budget(list)) }
                ListMenuItem(R.string.list_share, dismiss) { model.dialog(ListDialog.Share(false)) }
                ListMenuItem(R.string.list_share_photos, dismiss) { model.dialog(ListDialog.Share(true)) }
                ListMenuItem(R.string.list_share_qr, dismiss) { model.dialog(ListDialog.Qr()) }
                if (!list.archived) ListMenuItem(R.string.list_rename, dismiss) { model.dialog(ListDialog.Rename(list)) }
                if (canForget) ListMenuItem(R.string.list_aisle_forget, dismiss) { forget = true }
                ListMenuItem(if (list.archived) R.string.list_unarchive else R.string.list_archive_action, dismiss) { model.archive(list) }
                HorizontalDivider()
                ListMenuItem(R.string.card_delete, dismiss) { model.delete(list) }
            }
        }
    }
    if (list.archived) {
        Text(stringResource(R.string.widget_archived))
        Button(onClick = { model.dialog(ListDialog.Reuse(list)) }) { Text(stringResource(R.string.list_reuse)) }
    }
}

@Composable
private fun ListTotalRow(total: ListTotal, budget: Long?) {
    if (total.priced == 0 && budget == null) return
    val locale = LocalConfiguration.current.locales[0]
    val money = displayCzk(BigDecimal.valueOf(total.totalMinor, 2), locale)
    val cart = displayCzk(BigDecimal.valueOf(total.cartMinor, 2), locale)
    val approximate = total.approximate || total.missing > 0
    val estimate = stringResource(if (approximate) R.string.list_total_approx else R.string.list_total_estimate, money)
    val spoken = if (approximate) stringResource(R.string.list_total_approx_spoken, money) else estimate
    val details = listOfNotNull(
        stringResource(R.string.list_total_cart, cart),
        if (total.missing > 0) pluralStringResource(R.plurals.list_total_missing, total.missing, total.missing) else null,
        if (total.expired > 0) pluralStringResource(R.plurals.list_total_expired, total.expired, total.expired) else null,
    )
    val overBudget = budget != null && total.totalMinor > budget
    val balance = budget?.let {
        val difference = displayCzk(BigDecimal.valueOf(kotlin.math.abs(it - total.totalMinor), 2), locale)
        stringResource(if (overBudget) R.string.list_budget_over else R.string.list_budget_remaining, difference)
    }
    val description = (listOf(spoken) + details + listOfNotNull(balance)).joinToString(", ", postfix = ".")
    Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = description }
        .padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text((listOf(estimate) + details).joinToString(" · "),
            style = NakupyType.listDetail, color = MaterialTheme.colorScheme.onSurface)
        if (budget != null && balance != null) {
            val color = if (overBudget) LocalCartColors.current.warn else MaterialTheme.colorScheme.primary
            Text(balance, style = NakupyType.listDetail, color = color)
            val fraction = (total.totalMinor.toFloat() / budget).coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                Spacer(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(color))
            }
        }
    }
}

@Composable
private fun ListMenuItem(label: Int, dismiss: () -> Unit, click: () -> Unit) {
    DropdownMenuItem(text = { Text(stringResource(label), style = MaterialTheme.typography.bodyMedium,
        color = if (label == R.string.card_delete) LocalCartColors.current.danger else MaterialTheme.colorScheme.onSurface) },
        onClick = { dismiss(); click() })
}

@Composable
private fun QuickEntry(state: ListsState, model: ListsViewModel, focus: FocusRequester) {
    LaunchedEffect(state.focusEntry) {
        if (state.focusEntry) {
            focus.requestFocus()
            model.focusedEntry()
        }
    }
    val submit = { model.submit(); focus.requestFocus(); Unit }
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val outline = if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.medium) else Modifier
    val description = stringResource(R.string.item_input)
    TextField(state.draft.text, { model.type(it) }, Modifier.fillMaxWidth().heightIn(min = 56.dp).then(outline)
        .semantics { contentDescription = description }.focusRequester(focus).onPreviewKeyEvent {
        if (it.key == Key.Enter || it.key == Key.NumPadEnter) {
            if (it.type == KeyEventType.KeyDown && it.nativeKeyEvent.repeatCount == 0) submit()
            true
        } else false
    }, singleLine = true, placeholder = { Text(description, style = MaterialTheme.typography.bodyLarge) },
        interactionSource = interactions, shape = MaterialTheme.shapes.medium, colors = TextFieldDefaults.colors(
            focusedContainerColor = LocalCartColors.current.field, unfocusedContainerColor = LocalCartColors.current.field,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
        leadingIcon = {
            if (state.draft.text.isNotBlank()) IconButton(onClick = submit) {
                Icon(painterResource(R.drawable.ic_widget_add), stringResource(R.string.quick_add), tint = MaterialTheme.colorScheme.primary)
            } else Icon(painterResource(R.drawable.ic_widget_add), null, tint = MaterialTheme.colorScheme.primary)
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }),
        trailingIcon = {
            IconButton(onClick = { model.dialog(ListDialog.Photo(null)) }) {
                Icon(painterResource(R.drawable.ic_item_camera), stringResource(R.string.item_photo_action))
            }
        })
}

@Composable
private fun QuickEntryExtras(state: ListsState, model: ListsViewModel, focus: FocusRequester, pick: () -> Unit,
                             openingRecent: () -> Unit, flyers: () -> Unit) {
    state.draft.photo?.let { photo ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            ZoomablePhoto(photo.files.image, photo.files.thumb, stringResource(R.string.item_photo_draft),
                Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)))
            TextButton(onClick = { model.removePhoto(null) }) { Text(stringResource(R.string.item_photo_remove)) }
        }
    }
    var recent by rememberSaveable { mutableStateOf(false) }
    QuickActions(pick, flyers, { openingRecent(); recent = true })
    if (recent) {
        val store = state.current?.list?.storeId
        val purchases = remember(state.history, state.overview, store) {
            val lists = state.overview.filter { store == null || it.list.storeId == store }.map { it.list.id }.toSet()
            state.history.asSequence().filter { it.checked && it.deletedAt == null && it.listId in lists }
                .distinctBy { cz.cartkit.shared.card.searchKey(it.text) }.take(20).toList()
        }
        AlertDialog(onDismissRequest = { recent = false }, title = { Text(stringResource(R.string.list_recent)) },
            text = {
                LazyColumn {
                    if (purchases.isEmpty()) item { Text(stringResource(R.string.list_no_recent)) }
                    items(purchases, key = { it.id.toString() }) { row ->
                        TextButton(onClick = { model.type(row.text, row.category); recent = false; focus.requestFocus() }) {
                            Text(row.text)
                        }
                    }
                }
            }, confirmButton = { TextButton(onClick = { recent = false }) { Text(stringResource(R.string.dialog_close)) } })
    }
    val chips by produceState<List<Suggestion>>(emptyList(), state.history, state.storeHistory, state.items, state.draft.text) {
        value = withContext(Dispatchers.Default) { suggestions(state.history, state.items, state.draft.text, state.storeHistory) }
    }
    if (chips.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        chips.forEach { chip ->
            SuggestionChip(onClick = { model.type(chip.text, chip.category); focus.requestFocus() }, shape = MaterialTheme.shapes.extraSmall,
                label = { Text(chip.text, style = MaterialTheme.typography.bodyMedium) })
        }
    }
}

@Composable
internal fun QuickActions(pick: () -> Unit, flyers: () -> Unit, recent: () -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        QuickAction(R.string.list_recent, R.drawable.ic_history, recent)
        QuickAction(R.string.list_from_flyer, R.drawable.ic_flyers, flyers)
        QuickAction(R.string.list_from_screenshot, R.drawable.ic_screenshot, pick)
    }
}

@Composable
private fun QuickAction(label: Int, icon: Int, click: () -> Unit) {
    AssistChip(onClick = click, shape = MaterialTheme.shapes.extraSmall,
        label = { Text(stringResource(label), style = MaterialTheme.typography.bodyMedium) },
        leadingIcon = { Icon(painterResource(icon), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary) })
}

@Composable
internal fun resolvedPhoto(row: ListItem, model: ListsViewModel, thumbnail: Boolean): java.io.File? =
    key(row.id, row.photoPath, thumbnail) {
        produceState<java.io.File?>(null) {
            value = withContext(Dispatchers.IO) { model.photoFile(row, thumbnail) }
        }.value
    }

internal fun interface ListCheckHaptic { fun confirm() }
internal val LocalListCheckHaptic = staticCompositionLocalOf<ListCheckHaptic?> { null }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemRow(row: ListItem, archived: Boolean, model: ListsViewModel, today: LocalDate, first: Boolean, last: Boolean, modifier: Modifier) {
    val edit = stringResource(R.string.card_edit)
    val photo = stringResource(R.string.item_photo_action)
    val move = stringResource(R.string.item_move)
    val delete = stringResource(R.string.card_delete)
    val view = LocalView.current
    val haptic = LocalListCheckHaptic.current ?: remember(view) {
        ListCheckHaptic {
            val effect = if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
                else HapticFeedbackConstants.VIRTUAL_KEY
            view.performHapticFeedback(effect)
        }
    }
    val archivedState = stringResource(if (row.checked) R.string.archived_checked else R.string.archived_unchecked)
    val interaction = if (archived) Modifier.semantics(mergeDescendants = true) { stateDescription = archivedState } else Modifier.combinedClickable(
        role = Role.Checkbox, onLongClick = { model.dialog(ListDialog.Actions(row)) }, onClick = {
            if (!row.checked) haptic.confirm()
            model.check(row)
        },
    ).semantics {
        toggleableState = ToggleableState(row.checked)
        customActions = listOf(
            CustomAccessibilityAction(edit) { model.dialog(ListDialog.Edit(row)); true },
            CustomAccessibilityAction(photo) { model.dialog(ListDialog.Photo(row)); true },
            CustomAccessibilityAction(move) { model.dialog(ListDialog.Move(row)); true },
            CustomAccessibilityAction(delete) { model.delete(row); true },
        )
    }
    val top = if (first) 20.dp else 0.dp
    val bottom = if (last) 20.dp else 0.dp
    val colors = MaterialTheme.colorScheme
    val groupShape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
    Column(modifier.fillMaxWidth().clip(groupShape).background(colors.surfaceContainer)) {
        val imageAlpha = if (row.checked) 0.62f else 1f
        Row(Modifier.fillMaxWidth().then(interaction).heightIn(min = 72.dp).padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!archived) Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) {
                Checkbox(row.checked, onCheckedChange = null, modifier = Modifier.alpha(imageAlpha))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(row.text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    color = if (row.checked) colors.onSurfaceVariant else colors.onSurface,
                    textDecoration = if (row.checked) TextDecoration.LineThrough else null)
                row.quantity?.let { quantity ->
                    val locale = LocalConfiguration.current.locales[0]
                    val localized = quantity.replace('.', DecimalFormatSymbols.getInstance(locale).decimalSeparator)
                    Text(listOfNotNull(localized, LocalResources.current.displayUnit(row.unit)).joinToString(" "),
                        style = NakupyType.listDetail, color = colors.onSurfaceVariant)
                }
                val price = row.offerPriceMinor
                val until = row.offerValidTo
                if (until != null) OfferPrice(price, until, today)
                else if (price != null) Text(cz.cartkit.app.displayCzk(java.math.BigDecimal.valueOf(price, 2),
                    LocalConfiguration.current.locales[0]), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.ExtraBold)
                row.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant) }
                if (row.photoPath == null && row.flyerPage != null) cz.cartkit.app.flyers.FlyerPhotoLink(row)
            }
            val thumbnail = resolvedPhoto(row, model, true)
            thumbnail?.let { file ->
                val shape = MaterialTheme.shapes.small
                val tokens = LocalCartColors.current
                val outline = if (row.photoSource == PhotoSource.FLYER) Modifier.drawWithCache {
                    val stroke = 2.dp.toPx()
                    val dashed = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())))
                    onDrawWithContent {
                        drawContent()
                        drawRoundRect(tokens.dim, Offset(stroke / 2, stroke / 2), Size(size.width - stroke, size.height - stroke),
                            CornerRadius(12.dp.toPx()), style = dashed)
                    }
                } else Modifier.border(1.dp, tokens.ring, shape)
                val description = stringResource(R.string.item_photo_desc, row.text)
                Box(Modifier.size(if (row.checked) 48.dp else 56.dp).alpha(imageAlpha).clip(shape).background(CartPaper.background).then(outline)
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.open_photo)) { model.dialog(ListDialog.Zoom(row)) }
                    .semantics { contentDescription = description }) {
                    StoredPhoto(file, null, Modifier.fillMaxSize())
                }
            }
        }
        if (!last) HorizontalDivider(color = LocalCartColors.current.line)
    }
}

@Composable
internal fun OfferPrice(price: Long?, until: String, today: LocalDate) {
    val day = today.toString()
    val expired = cz.cartkit.shared.list.offerState(until, day) == cz.cartkit.shared.list.OfferState.EXPIRED
    val locale = LocalConfiguration.current.locales[0]
    val date = cz.cartkit.app.displayDate(until, locale)
    val money = price?.let { cz.cartkit.app.displayCzk(java.math.BigDecimal.valueOf(it, 2), locale) }
    val semantics = if (money != null) {
        val label = stringResource(if (expired) R.string.fs_expired else R.string.fs_valid, money, cz.cartkit.app.flyers.offerUntil(until))
        Modifier.clearAndSetSemantics { contentDescription = label }
    } else Modifier
    FlowRow(semantics, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (money != null) Text(money, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.ExtraBold,
            textDecoration = if (expired) TextDecoration.LineThrough else null)
        if (expired) {
            Text(stringResource(R.string.list_offer_expired, date), Modifier.background(
                MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.shapes.extraSmall).padding(horizontal = 8.dp, vertical = 3.dp),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            ValidityChip(if (until == day) FlyerValidity.EndsToday else FlyerValidity.Current(date))
        }
    }
}
