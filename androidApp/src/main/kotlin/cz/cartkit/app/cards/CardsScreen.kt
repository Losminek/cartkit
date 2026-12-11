package cz.cartkit.app.cards

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.cartkit.app.R
import cz.cartkit.shared.card.*
import cz.cartkit.shared.chain.Chain
import cz.cartkit.shared.chain.ChainCategory
import cz.cartkit.shared.chain.searchChains
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.*
import cz.cartkit.shared.chain.TileImage
import cz.cartkit.shared.chain.tileImage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@Composable
internal fun CardRecipeCheckEffect(logos: CardLogos?, model: CardsViewModel, webLogos: Boolean) {
    LaunchedEffect(logos, model, webLogos) {
        if (webLogos) logos?.checkWhileCardsOpen(model.state.map { it.rows })
    }
}

@Composable
fun CardsScreen(model: CardsViewModel, boost: Boolean, webLogos: Boolean,
                storeLists: @Composable (cz.cartkit.shared.model.Store) -> Unit = {}) {
    val state by model.state.collectAsState()
    val media by model.media.collectAsState()
    CardRecipeCheckEffect(media?.logos, model, webLogos)
    var pickerSlot by rememberSaveable { mutableStateOf<PhotoSlot?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && state.draft != null) {
            val slot = pickerSlot
            if (slot == null) model.scanImage(uri) else model.photo(uri, slot)
        }
    }
    fun pick(slot: PhotoSlot?) {
        pickerSlot = slot
        model.form()
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    val selected = state.rows.find { it.card.id == state.selected }
    var order by rememberSaveable { mutableStateOf(CardOrder.RECENT) }
    var query by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        state.error?.let { Text(stringResource(it), Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error) }
        if (state.busy && !state.resolvingTarget) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else when (state.page) {
            Page.GRID -> Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = model::begin) { Text(stringResource(R.string.card_add)) }
                if (state.rows.isEmpty()) Text(stringResource(R.string.cards_empty)) else {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(stringResource(R.string.card_search)) })
                    Choice(stringResource(R.string.card_order), order, CardOrder.entries, { orderLabel(it) }) { order = it }
                    val cards = remember(state.rows, order, query) { cardDirectory(state.rows, query, order) }
                    if (cards.isEmpty()) Text(stringResource(R.string.card_no_matches))
                    LazyVerticalGrid(GridCells.Adaptive(140.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                        items(cards, key = { it.card.id.toString() }) { row ->
                            Column {
                                media?.let { StoreTile(row, it.files, it.logos, webLogos) { model.open(row.card.id) } }
                                if (order == CardOrder.MANUAL) Row {
                                    TextButton(onClick = { model.move(row.card.id, -1) }) { Text(stringResource(R.string.move_up)) }
                                    TextButton(onClick = { model.move(row.card.id, 1) }) { Text(stringResource(R.string.move_down)) }
                                }
                            }
                        }
                    }
                }
            }
            Page.STORES -> StorePicker(state, media?.logos, webLogos, model::choose)
            Page.METHOD -> state.draft?.let { draft -> CardColumn {
                StoreFields(draft, model)
                Button(onClick = { model.camera(null) }) { Text(stringResource(R.string.card_scan)) }
                OutlinedButton(onClick = { pick(null) }) { Text(stringResource(R.string.card_gallery)) }
                TextButton(onClick = model::form) { Text(stringResource(R.string.card_manual)) }
            } }
            Page.FORM -> state.draft?.let { draft -> CardForm(draft, model, media?.files, state, ::pick) }
            Page.CAMERA -> CardCamera(state.cameraSlot != null, model::scanned,
                { file -> state.cameraSlot?.let { model.captured(file, it) } ?: file.delete() },
                model::form, { pick(state.cameraSlot) })
            Page.DETAIL -> selected?.let { key(it.card.id) { CardDetail(it, model, media?.files, boost, storeLists) } }
        }
        if (state.choices.isNotEmpty()) AlertDialog(onDismissRequest = model::form,
            title = { Text(stringResource(R.string.choose_code)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { state.choices.forEach { scan ->
                TextButton(onClick = { model.select(scan) }) {
                    Text((scan.format?.let { barcodeLabel(it) } ?: stringResource(R.string.card_unsupported)) + " · " + scan.value)
                }
            } } }, confirmButton = { TextButton(onClick = model::form) { Text(stringResource(R.string.card_cancel)) } })
    }
}

@Composable
internal fun CardColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable
internal fun <T> Choice(label: String, current: T, options: List<T>, title: @Composable (T) -> String, choose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text(label + " · " + title(current)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { item -> DropdownMenuItem(text = { Text(title(item)) },
                onClick = { open = false; choose(item) }) }
        }
    }
}

@Composable private fun orderLabel(order: CardOrder) = stringResource(when (order) {
    CardOrder.RECENT -> R.string.order_recent
    CardOrder.NAME -> R.string.order_name
    CardOrder.MANUAL -> R.string.order_manual
})

@Composable
internal fun StoreTile(row: StoreCard, files: PhotoFiles, logos: CardLogos, enabled: Boolean, open: () -> Unit) {
    val (card, store) = row
    val path = when (card.tileStyle) {
        TileStyle.PHOTO.name -> card.frontPhotoPath
        TileStyle.CUSTOM.name -> card.customImagePath
        else -> null
    }
    val image = remember(path, card.id) { path?.let {
        runCatching { files.thumbnail(files.resolve(PhotoGroup.CARD, card.id, it)) }.getOrNull()
    } }
    val color = opaqueStoreColor(store.colorArgb)
    val ink = if (darkInk(color)) Color.Black else Color.White
    val logo = bundleLogo(logos, store.chainId, enabled && card.tileStyle == TileStyle.AUTO.name, 128.dp)
    val source = tileImage(card.tileStyle, store.chainId != null, enabled, logo != null,
        card.frontPhotoPath != null, card.customImagePath != null)
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(Color(color))
        .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = stringResource(R.string.open_card), onClick = open).padding(12.dp)) {
        Box(Modifier.fillMaxWidth().height(64.dp), contentAlignment = Alignment.Center) {
            if (source != TileImage.LOGO) Text(store.name.take(1), style = MaterialTheme.typography.headlineMedium, color = ink)
            if (source in setOf(TileImage.FRONT, TileImage.CUSTOM) && image != null)
                StoredPhoto(image, null, Modifier.fillMaxSize(), Color(color))
            if (source == TileImage.LOGO && logo != null) {
                Image(logo, null, Modifier.fillMaxSize().padding(4.dp), contentScale = ContentScale.Fit)
            }
        }
        Text(store.name, style = MaterialTheme.typography.titleMedium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (card.favorite) Text(stringResource(R.string.card_favorite), color = ink, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun StoredPhoto(file: File, description: String?, modifier: Modifier, background: Color = Color.Transparent) {
    val pixels by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, file) {
        value = withContext(Dispatchers.IO) { if (file.isFile) BitmapFactory.decodeFile(file.path)?.asImageBitmap() else null }
    }
    pixels?.let { Image(it, description, modifier.background(background), contentScale = ContentScale.Fit) }
}

@Composable
private fun StorePicker(state: CardsState, logos: CardLogos?, enabled: Boolean, choose: (Chain?, String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(query) { searchChains(query) }
    val personal = remember(state.rows, state.favoriteChains) {
        state.favoriteChains + state.rows.mapNotNull { it.store.chainId }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Text(stringResource(R.string.choose_store), style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() })
        OutlinedTextField(query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.store_search)) })
        LazyVerticalGrid(GridCells.Adaptive(96.dp), contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                TextButton(onClick = { choose(null, "") }) { Text(stringResource(R.string.other_store)) }
            }
            if (matches.isEmpty() && query.isNotBlank()) item(span = { GridItemSpan(maxLineSpan) }) {
                TextButton(onClick = { choose(null, query.trim()) }) {
                    Text(stringResource(R.string.store_add_custom, query.trim()))
                }
            }
            fun section(title: Int, chains: List<Chain>) {
                if (chains.isEmpty()) return
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(stringResource(title), style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(vertical = 6.dp).semantics { heading() })
                }
                items(chains, key = { it.id }) { chain ->
                    val category = stringResource(categoryLabel(chain.category))
                    val description = stringResource(R.string.store_avatar, chain.name, category)
                    val bitmap = bundleLogo(logos, chain.id, enabled, 48.dp)
                    Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { choose(chain, "") }
                        .clearAndSetSemantics { contentDescription = description }
                        .padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(48.dp).clip(CircleShape).background(Color(chain.color)), contentAlignment = Alignment.Center) {
                            if (bitmap == null) Text(chain.name.take(1), color = if (darkInk(chain.color)) Color.Black else Color.White)
                            else Image(bitmap, null, Modifier.fillMaxSize().padding(4.dp), contentScale = ContentScale.Fit)
                        }
                        Text(chain.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
            section(R.string.store_yours, matches.filter { it.id in personal })
            val remaining = matches.filterNot { it.id in personal }.groupBy { it.category }
            for (category in ChainCategory.entries) section(categoryLabel(category), remaining[category].orEmpty())
        }
    }
}

private fun categoryLabel(category: ChainCategory) = when (category) {
    ChainCategory.GROCERY -> R.string.category_grocery
    ChainCategory.WHOLESALE -> R.string.category_wholesale
    ChainCategory.DRUGSTORE -> R.string.category_drugstore
    ChainCategory.PHARMACY -> R.string.category_pharmacy
    ChainCategory.SPORT -> R.string.category_sport
    ChainCategory.FASHION -> R.string.category_fashion
    ChainCategory.HOME -> R.string.category_home
    ChainCategory.ELECTRONICS -> R.string.category_electronics
    ChainCategory.FUEL -> R.string.category_fuel
    ChainCategory.KIDS -> R.string.category_kids
    ChainCategory.OTHER -> R.string.category_other
}
