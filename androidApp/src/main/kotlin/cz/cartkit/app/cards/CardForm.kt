package cz.cartkit.app.cards

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import cz.cartkit.app.ui.components.DayButton
import cz.cartkit.app.ui.components.SectionHeader
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import cz.cartkit.app.ui.theme.LocalCartColors
import cz.cartkit.shared.CardField
import cz.cartkit.app.media.ZoomablePhoto
import cz.cartkit.app.R
import cz.cartkit.shared.card.*
import cz.cartkit.shared.chain.DEFAULT_CUSTOM_STORE_COLOR
import cz.cartkit.shared.chain.ChainCatalog
import java.time.LocalDate

@Composable
private fun CardInput(value: String, label: Int, change: (String) -> Unit, error: Int?, attempt: Long,
                      singleLine: Boolean = true, hint: Int? = null, placeholder: String? = null,
                      focus: FocusRequester = remember { FocusRequester() }) {
    val location = remember { BringIntoViewRequester() }
    val support = error ?: hint
    OutlinedTextField(value, change, Modifier.fillMaxWidth().focusRequester(focus).bringIntoViewRequester(location),
        shape = MaterialTheme.shapes.small, colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = LocalCartColors.current.field, unfocusedContainerColor = LocalCartColors.current.field),
        label = { Text(stringResource(label)) }, singleLine = singleLine, isError = error != null,
        placeholder = placeholder?.let { { Text(it) } }, supportingText = support?.let { { Text(stringResource(it)) } })
    LaunchedEffect(error, attempt) {
        if (error != null) {
            focus.requestFocus()
            location.bringIntoView()
        }
    }
}

/** The same three ways to enter a code, on the first step of a new card and next to the number in the form. */
@Composable
internal fun CodeSource(scan: () -> Unit, gallery: () -> Unit, manual: () -> Unit) {
    val target = Modifier.heightIn(min = 48.dp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(onClick = scan, modifier = target) { Text(stringResource(R.string.card_scan)) }
        OutlinedButton(onClick = gallery, modifier = target) { Text(stringResource(R.string.card_gallery)) }
        TextButton(onClick = manual, modifier = target) { Text(stringResource(R.string.card_manual)) }
    }
}

/** An unreadable stored date looks empty, but it can still be cleared. */
@Composable
private fun ValidityField(date: String, change: (String) -> Unit, error: Int?, attempt: Long) {
    val location = remember { BringIntoViewRequester() }
    val focus = remember { FocusRequester() }
    val message = error?.let { stringResource(it) }
    val day = remember(date) { runCatching { LocalDate.parse(date) }.getOrNull() }
    Column(Modifier.bringIntoViewRequester(location)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DayButton(day, { stringResource(R.string.card_date) + " · " + (it ?: stringResource(R.string.card_date_none)) },
                Modifier.heightIn(min = 48.dp).focusRequester(focus).focusProperties { canFocus = true }
                    .semantics { if (message != null) error(message) }) { change(it.toString()) }
            if (date.isNotEmpty()) {
                val clear = stringResource(R.string.card_date_clear_label)
                TextButton(onClick = { change("") }, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = clear }) {
                    Text(stringResource(R.string.card_date_clear))
                }
            }
        }
        if (message != null) Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
    LaunchedEffect(error, attempt) {
        if (error != null) {
            focus.requestFocus()
            location.bringIntoView()
        }
    }
}

@Composable
internal fun StoreFields(draft: Draft, model: CardsViewModel, nameError: Int? = null, attempt: Long = 0) {
    if (draft.chain == null || draft.editingCustomStore || draft.originalStore?.name?.isBlank() == true) {
        CardInput(draft.name, R.string.store_name, { name -> model.field { it.copy(name = name) } }, nameError, attempt)
    } else {
        Text(draft.name, style = MaterialTheme.typography.titleMedium)
    }
    val chain = ChainCatalog.entries.find { it.id == draft.chain }
    if (chain?.dynamicWarning == true) Text(stringResource(R.string.dynamic_warning))
    val swatches = mapOf(DEFAULT_CUSTOM_STORE_COLOR to R.string.swatch_green, 0xff225a95L to R.string.swatch_blue,
        0xff87315eL to R.string.swatch_purple, 0xffa43c30L to R.string.swatch_red,
        0xffdeaa32L to R.string.swatch_gold, 0xff4c5461L to R.string.swatch_gray)
    val linking = draft.editingCustomStore && chain != null
    val shownColor = if (linking && draft.color == DEFAULT_CUSTOM_STORE_COLOR) chain.color else draft.color
    val colors = (listOfNotNull(chain?.color) + swatches.keys + listOfNotNull(draft.originalStore?.colorArgb)).distinct()
    val availableColors = if (linking && chain.color != DEFAULT_CUSTOM_STORE_COLOR) colors - DEFAULT_CUSTOM_STORE_COLOR else colors
    Text(stringResource(R.string.store_color), style = MaterialTheme.typography.labelMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (color in availableColors) {
            FilterChip(shape = MaterialTheme.shapes.extraSmall, selected = color == shownColor, onClick = { model.field { it.copy(color = color) } },
                leadingIcon = {
                    val argb = opaqueStoreColor(color)
                    Box(Modifier.size(18.dp).background(Color(argb), CircleShape)) {
                        if (color == shownColor) Icon(painterResource(R.drawable.ic_check), null,
                            tint = if (darkInk(argb)) Color.Black else Color.White)
                    }
                },
                label = { Text(stringResource(swatches[color] ?: R.string.swatch_store), style = MaterialTheme.typography.labelMedium) }, modifier = Modifier.heightIn(min = 48.dp))
        }
    }
}

@Composable
internal fun barcodeLabel(format: BarcodeFormat): String = stringResource(when (format) {
    BarcodeFormat.AZTEC -> R.string.format_aztec
    BarcodeFormat.CODABAR -> R.string.format_codabar
    BarcodeFormat.CODE_39 -> R.string.format_code_39
    BarcodeFormat.CODE_93 -> R.string.format_code_93
    BarcodeFormat.CODE_128 -> R.string.format_code_128
    BarcodeFormat.DATA_MATRIX -> R.string.format_data_matrix
    BarcodeFormat.EAN_8 -> R.string.format_ean_8
    BarcodeFormat.EAN_13 -> R.string.format_ean_13
    BarcodeFormat.ITF -> R.string.format_itf
    BarcodeFormat.PDF_417 -> R.string.format_pdf_417
    BarcodeFormat.QR_CODE -> R.string.format_qr_code
    BarcodeFormat.UPC_A -> R.string.format_upc_a
    BarcodeFormat.UPC_E -> R.string.format_upc_e
    BarcodeFormat.MAXICODE -> R.string.format_maxicode
    BarcodeFormat.RSS_14 -> R.string.format_rss_14
    BarcodeFormat.RSS_EXPANDED -> R.string.format_rss_expanded
    BarcodeFormat.NONE -> R.string.no_barcode
})

@Composable
internal fun slotLabel(slot: PhotoSlot): String = stringResource(when (slot) {
    PhotoSlot.FRONT -> R.string.photo_front
    PhotoSlot.BACK -> R.string.photo_back
    PhotoSlot.CUSTOM -> R.string.photo_custom
    PhotoSlot.ITEM -> R.string.photo_item
})

@Composable
internal fun CardForm(d: Draft, model: CardsViewModel, files: PhotoFiles?, state: CardsState, pick: (PhotoSlot?) -> Unit) {
    var photoMenu by rememberSaveable { mutableStateOf<PhotoSlot?>(null) }
    val invalid = state.invalidCode
    val issue = state.fieldError ?: invalid?.let {
        CardFieldError(if (d.value.isEmpty()) CardField.NUMBER else CardField.VALUE, when (it) {
            BarcodeError.CHECKSUM -> R.string.barcode_checksum
            BarcodeError.LENGTH -> R.string.barcode_length
            BarcodeError.CHARACTERS -> R.string.barcode_chars
            BarcodeError.EMPTY -> R.string.barcode_empty
            BarcodeError.ENCODING -> R.string.barcode_encoding
        })
    }
    fun error(field: CardField) = issue?.takeIf { it.field == field }?.message
    var revealValue by rememberSaveable(d.id.toString(), d.format) { mutableStateOf(false) }
    LaunchedEffect(issue?.field) { if (issue?.field == CardField.VALUE) revealValue = true }
    val attempt = state.validationAttempt
    CardColumn {
        SectionHeader(stringResource(R.string.card_shop_section))
        if (d.editingCustomStore) {
            val selected = ChainCatalog.entries.find { it.id == d.chain }
            OutlinedButton(onClick = model::pickCatalogStore) {
                Text(selected?.let { stringResource(R.string.catalog_selected, it.name) }
                    ?: stringResource(R.string.catalog_pick))
            }
        }
        StoreFields(d, model, error(CardField.NAME), attempt)
        SectionHeader(stringResource(R.string.card_details_section))
        val number = remember { FocusRequester() }
        CardInput(d.number, R.string.card_number, { value -> model.field { it.copy(number = value) } },
            error(CardField.NUMBER), attempt, focus = number)
        CodeSource(scan = { model.camera(null) }, gallery = { pick(null) }, manual = { number.requestFocus() })
        Choice(stringResource(R.string.card_format), d.format, BarcodeFormat.entries,
            { barcodeLabel(it) }, model::chooseFormat)
        if (d.autoFormat) {
            Text(stringResource(R.string.card_format_auto_hint), style = MaterialTheme.typography.bodySmall)
        }
        if (d.format != BarcodeFormat.NONE || revealValue || issue?.field == CardField.VALUE) {
            CardInput(d.value, R.string.barcode_value, { value -> model.field { it.copy(value = value, encoding = null) } },
                error(CardField.VALUE), attempt, hint = R.string.barcode_default, placeholder = d.effectiveBarcodeValue)
        }
        CardInput(d.customerNumber, R.string.customer_number_optional,
            { value -> model.field { it.copy(customerNumber = value) } }, error(CardField.CUSTOMER_NUMBER), attempt)
        CardInput(d.note, R.string.card_note, { value -> model.field { it.copy(note = value) } },
            error(CardField.NOTE), attempt, singleLine = false)
        ValidityField(d.date, { value -> model.field { it.copy(date = value) } }, error(CardField.DATE), attempt)
        SectionHeader(stringResource(R.string.card_appearance_section))
        val tileStyles = TileStyle.entries.filter { it != TileStyle.AUTO || d.chain != null }
        Choice(stringResource(R.string.tile_style), d.tile.takeIf(tileStyles::contains) ?: TileStyle.COLOR, tileStyles, { style -> stringResource(when (style) {
            TileStyle.AUTO -> R.string.tile_logo
            TileStyle.COLOR -> R.string.store_color
            TileStyle.PHOTO -> R.string.tile_photo
            TileStyle.CUSTOM -> R.string.photo_custom
        }) }) { style -> model.field { it.copy(tile = style) } }
        for (slot in listOf(PhotoSlot.FRONT, PhotoSlot.BACK, PhotoSlot.CUSTOM)) {
            val prepared = d.prepared[slot]
            val file = prepared?.image ?: remember(files, d.paths[slot], d.id) {
                d.paths[slot]?.let { path -> runCatching { files?.resolve(PhotoGroup.CARD, d.id, path) }.getOrNull() }
            }
            if (file != null) {
                val thumbnail = prepared?.thumb ?: requireNotNull(files).thumbnail(file)
                ZoomablePhoto(file, thumbnail, slotLabel(slot), Modifier.height(72.dp))
            }
            Row {
                OutlinedButton(onClick = { photoMenu = slot }) { Text(slotLabel(slot)) }
                if (file != null) {
                    val remove = stringResource(R.string.photo_remove_for, slotLabel(slot))
                    TextButton(onClick = { model.removePhoto(slot) }, modifier = Modifier.semantics { contentDescription = remove }) {
                        Text(stringResource(R.string.photo_remove))
                    }
                }
            }
        }
        Button(onClick = model::save, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.card_save)) }
        TextButton(onClick = model::back) { Text(stringResource(R.string.card_cancel)) }
    }
    photoMenu?.let { slot ->
        AlertDialog(onDismissRequest = { photoMenu = null }, title = { Text(slotLabel(slot)) },
            confirmButton = { TextButton(onClick = { photoMenu = null; model.camera(slot) }) { Text(stringResource(R.string.take_photo)) } },
            dismissButton = { TextButton(onClick = { photoMenu = null; pick(slot) }) { Text(stringResource(R.string.card_gallery)) } })
    }
}
