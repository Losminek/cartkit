package cz.cartkit.app.flyers

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.clearAndSetSemantics
import cz.cartkit.app.ui.components.*
import cz.cartkit.shared.card.opaqueStoreColor
import cz.cartkit.shared.model.ShoppingList
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import cz.cartkit.app.R
import cz.cartkit.app.cards.StoredPhoto
import cz.cartkit.shared.flyer.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Composable
internal fun offerUntil(value: String): String {
    val locale = LocalConfiguration.current.locales[0]
    val date = LocalDate.parse(value.substringBefore('T'))
    val pattern = stringResource(R.string.fs_date_pattern)
    return stringResource(R.string.fs_until, date.format(DateTimeFormatter.ofPattern(pattern, locale)))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActionsPanel(result: FlyerActions?, hasPages: Boolean, choose: (FlyerItem) -> Unit, selectArea: () -> Unit, close: () -> Unit) {
    var filter by rememberSaveable { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = close) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding()) {
            Text(stringResource(R.string.fs_actions), style = MaterialTheme.typography.titleLarge)
            when (result) {
                null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                FlyerActions.AreaOnly -> Text(stringResource(R.string.fs_only_area))
                FlyerActions.Unavailable -> Text(stringResource(R.string.fs_unavailable))
                is FlyerActions.Available -> {
                    if (result.truncated) Text(stringResource(R.string.fs_partial))
                    if (result.items.isEmpty()) Text(stringResource(R.string.fs_no_products))
                    else OutlinedTextField(filter, { filter = it }, singleLine = true,
                        label = { Text(stringResource(R.string.fs_filter)) }, modifier = Modifier.fillMaxWidth())
                }
            }
            Row {
                if (hasPages && result is FlyerActions.Available && result.items.any { it.area != null || it.point != null })
                    TextButton(onClick = close) { Text(stringResource(R.string.fs_on_page)) }
                if (hasPages) TextButton(onClick = selectArea) { Text(stringResource(R.string.fs_select)) }
            }
            if (result is FlyerActions.Available) LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                items(result.items.filter { it.name.contains(filter, ignoreCase = true) }) { item ->
                    TextButton(onClick = { choose(item) }, modifier = Modifier.fillMaxWidth()) {
                        Text(item.name.ifBlank { stringResource(R.string.fs_unnamed) }, Modifier.weight(1f))
                        offerPriceMinor(item.price)?.let {
                            Text(cz.cartkit.app.displayCzk(java.math.BigDecimal.valueOf(it, 2), LocalConfiguration.current.locales[0]))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun OfferPanel(editor: FlyerEditor, form: OfferPreview, validity: FlyerValidity, save: () -> Unit) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = choosing) { choosing = false }
    val newLabel = stringResource(R.string.list_new_for, form.chainName)
    val color: @Composable (ShoppingList?) -> Color = { list ->
        form.storeColors[list?.storeId]?.let { Color(opaqueStoreColor(it)) } ?: MaterialTheme.colorScheme.primary
    }
    AnimatedContent(choosing, label = "flyerTarget") { picking ->
        if (picking) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                Column(Modifier.selectableGroup()) {
                    val (matching, others) = form.lists.partition { it.storeId in form.matchingStores }
                    for ((title, lists) in listOf(R.string.fl_store_lists to matching, R.string.fl_other_lists to others)) {
                        if (lists.isNotEmpty()) Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                        for (list in lists) TargetRow(list.name, form.storeNames[list.storeId], color(list), list.id == form.target) {
                            editor.chooseTarget(list.id)
                            choosing = false
                        }
                    }
                    TargetRow(newLabel, null, color(null), form.target == null) { editor.chooseTarget(null); choosing = false }
                }
                TextButton(onClick = { choosing = false }) { Text(stringResource(R.string.card_cancel)) }
            }
        } else {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val selected = form.lists.find { it.id == form.target }
                val store = form.storeNames[selected?.storeId]
                val target = when {
                    form.targetsUnavailable -> stringResource(R.string.fs_reload_targets)
                    form.targetMissing -> stringResource(R.string.fs_choose_target)
                    selected == null -> newLabel
                    store == null -> selected.name
                    else -> stringResource(R.string.fs_target, store, selected.name)
                }
                TargetListChip(store ?: form.chainName, selected?.name ?: newLabel, color(selected), null,
                    onClick = { if (form.targetsUnavailable) editor.retryTargets() else choosing = true },
                    label = target, enabled = !form.saving)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    form.photo?.let { StoredPhoto(it.thumb, stringResource(R.string.fs_thumbnail), Modifier.size(88.dp)) }
                    ValidityChip(validity)
                }
                if (form.loadingHd) Text(stringResource(R.string.fs_loading_hd))
                if (form.saveFailed || form.targetMissing) Text(stringResource(when {
                    form.targetsUnavailable -> R.string.fs_targets_unavailable
                    form.targetMissing -> R.string.fs_target_gone
                    else -> R.string.fs_save_failed
                }), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
                if (form.ocrFailed) Text(stringResource(R.string.fs_manual))
                val shape = RoundedCornerShape(12.dp, 12.dp, 4.dp, 4.dp)
                TextField(form.name, { name -> editor.edit { it.copy(name = name.take(120), editedName = true) } },
                    singleLine = true, label = { Text(stringResource(R.string.item_name)) }, modifier = Modifier.fillMaxWidth(), shape = shape)
                val priceValid = form.price.isEmpty() || manualPrice(form.price) != null
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextField(form.price, { price -> editor.edit { it.copy(price = price.take(12), editedPrice = true, shopPrice = false) } },
                        singleLine = true, label = { Text(stringResource(R.string.fs_price)) }, shape = shape,
                        placeholder = { Text(editPrice(0, LocalConfiguration.current.locales[0])) }, isError = !priceValid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                    TextField(form.quantity, { qty -> editor.edit { it.copy(quantity = qty.take(12)) } },
                        singleLine = true, label = { Text(stringResource(R.string.item_quantity)) }, shape = shape, isError = !form.quantityValid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                }
                if (form.shopPrice) Text(stringResource(R.string.fs_shop_price))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = editor::clear, enabled = !form.saving) { Text(stringResource(R.string.card_cancel)) }
                    Button(onClick = save, modifier = Modifier.weight(1f).testTag("save-flyer-item"),
                        enabled = priceValid && form.quantityValid && !form.saving && !form.targetMissing && !form.targetsUnavailable) {
                        Text(stringResource(R.string.fs_add))
                    }
                }
            }
        }
    }
}

@Composable
private fun TargetRow(name: String, store: String?, color: Color, selected: Boolean, choose: () -> Unit) {
    Surface(modifier = Modifier.fillMaxWidth(),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = choose)
            .heightIn(min = 60.dp).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected, onClick = null)
            Box(Modifier.clearAndSetSemantics {}) { PlasticCardThumb(store ?: name, color, null, Modifier.size(48.dp, 30.dp)) }
            Column(Modifier.weight(1f)) {
                Text(name, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                store?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
            }
        }
    }
}
