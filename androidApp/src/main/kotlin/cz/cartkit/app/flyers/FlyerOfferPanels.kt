package cz.cartkit.app.flyers

import androidx.compose.foundation.layout.*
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProductOfferSheet(editor: FlyerEditor, form: OfferPreview, save: () -> Unit) {
    ModalBottomSheet(onDismissRequest = { if (!form.saving) editor.clear() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        OfferPanel(editor, form, save)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OfferPanel(editor: FlyerEditor, form: OfferPreview, save: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val valid = form.price.isEmpty() || manualPrice(form.price) != null
    Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row {
            form.photo?.let { StoredPhoto(it.thumb, stringResource(R.string.fs_thumbnail), Modifier.size(72.dp)) }
            Text(offerUntil(form.validTo), Modifier.padding(8.dp))
        }
        val selected = form.lists.find { it.id == form.target }
        val newLabel = stringResource(R.string.list_new_for, form.chainName)
        val targetLabel = when {
            form.targetsUnavailable -> stringResource(R.string.fs_reload_targets)
            form.targetMissing -> stringResource(R.string.fs_choose_target)
            selected == null -> newLabel
            else -> form.storeNames[selected.storeId]?.let { stringResource(R.string.fs_target, it, selected.name) }
                ?: selected.name
        }
        AssistChip(onClick = { if (form.targetsUnavailable) editor.retryTargets() else menu = true },
            enabled = !form.saving, label = { Text(targetLabel) }, modifier = Modifier.heightIn(min = 48.dp))
        if (menu) ModalBottomSheet(onDismissRequest = { menu = false }) {
            LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp)) {
                items(form.lists, key = { it.id.toString() }) { list ->
                    TargetRow(list.name, form.storeNames[list.storeId], list.id == form.target) {
                        editor.chooseTarget(list.id); menu = false
                    }
                }
                item { TargetRow(newLabel, null, form.target == null) { editor.chooseTarget(null); menu = false } }
            }
        }
        if (form.loadingHd) Text(stringResource(R.string.fs_loading_hd))
        if (form.saveFailed || form.targetMissing) Text(stringResource(when {
            form.targetsUnavailable -> R.string.fs_targets_unavailable
            form.targetMissing -> R.string.fs_target_gone
            else -> R.string.fs_save_failed
        }),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
        if (form.ocrFailed) Text(stringResource(R.string.fs_manual))
        OutlinedTextField(form.name, { name -> editor.edit { it.copy(name = name.take(120), editedName = true) } },
            singleLine = true, label = { Text(stringResource(R.string.item_name)) }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(form.price, { price -> editor.edit { it.copy(price = price.take(12), editedPrice = true, shopPrice = false) } },
            singleLine = true, label = { Text(stringResource(R.string.fs_price)) },
            placeholder = { Text(editPrice(0, LocalConfiguration.current.locales[0])) }, isError = !valid,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
        if (form.shopPrice) Text(stringResource(R.string.fs_shop_price))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = save, enabled = valid && !form.saving && !form.targetMissing && !form.targetsUnavailable) { Text(stringResource(R.string.fs_add)) }
            TextButton(onClick = editor::clear, enabled = !form.saving) { Text(stringResource(R.string.card_cancel)) }
        }
    }
}

@Composable
private fun TargetRow(name: String, store: String?, selected: Boolean, choose: () -> Unit) {
    Surface(onClick = choose, modifier = Modifier.fillMaxWidth(),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface) {
        Row(Modifier.padding(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            RadioButton(selected, onClick = null)
            Column(Modifier.padding(start = 12.dp)) {
                Text(name)
                store?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
            }
        }
    }
}
