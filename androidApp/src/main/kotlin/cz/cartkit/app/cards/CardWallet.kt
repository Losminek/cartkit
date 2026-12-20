package cz.cartkit.app.cards

import android.graphics.BitmapFactory
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import cz.cartkit.app.R
import cz.cartkit.app.ui.components.EmptyState
import cz.cartkit.app.ui.components.SectionHeader
import cz.cartkit.app.ui.components.StoreAvatar
import cz.cartkit.app.ui.components.StoreTile as PlasticTile
import cz.cartkit.app.ui.theme.*
import cz.cartkit.shared.CatalogCandidate
import cz.cartkit.shared.card.*
import cz.cartkit.shared.chain.TileImage
import cz.cartkit.shared.chain.tileImage
import cz.cartkit.shared.model.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid

@Composable
internal fun cardArtwork(row: StoreCard, files: PhotoFiles?, logos: CardLogos?, enabled: Boolean, edge: Dp): ImageBitmap? {
    val card = row.card
    val logo = bundleLogo(logos, row.store.chainId, enabled && card.tileStyle == TileStyle.AUTO.name, edge)
    val source = tileImage(card.tileStyle, row.store.chainId != null, enabled, logo != null,
        card.frontPhotoPath != null, card.customImagePath != null)
    val path = when (source) {
        TileImage.FRONT -> card.frontPhotoPath
        TileImage.CUSTOM -> card.customImagePath
        TileImage.LOGO -> return logo
        TileImage.INITIAL -> return null
    }
    return key(files, card.id, path) {
        produceState<ImageBitmap?>(null) {
            if (path != null && files != null) value = withContext(Dispatchers.IO) {
                val thumb = runCatching { files.thumbnail(files.resolve(PhotoGroup.CARD, card.id, path)) }.getOrNull()
                thumb?.takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path)?.asImageBitmap() }
            }
        }.value
    }
}

@Composable
internal fun StoreTile(row: StoreCard, files: PhotoFiles?, logos: CardLogos?, enabled: Boolean,
                       face: Modifier = Modifier, warning: String? = null, open: () -> Unit) {
    PlasticTile(row.store.name, Color(opaqueStoreColor(row.store.colorArgb)), cardArtwork(row, files, logos, enabled, 184.dp),
        row.card.favorite, open, Modifier.fillMaxWidth().testTag("card-tile-${row.card.id}"), face, warning)
}

@Composable
internal fun CardWallet(state: CardsState, model: CardsViewModel, media: CardMedia?, boost: Boolean, logos: Boolean,
                        grid: LazyGridState, direction: NestedScrollConnection, restore: () -> Unit, onDetailBack: () -> Unit, sections: @Composable (Store) -> Unit) {
    var order by rememberSaveable { mutableStateOf(CardOrder.RECENT) }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var origin by rememberSaveable { mutableStateOf<String?>(null) }
    var fromAvatar by rememberSaveable { mutableStateOf(false) }
    val offers = remember(state.candidates, state.dismissedCatalogStores) { state.offeredCandidates }
    val offerCount = remember(offers, state.rows) {
        val stores = offers.mapTo(mutableSetOf()) { it.store.id }
        state.rows.count { it.store.id in stores }
    }
    val showOffer = !searching && offerCount > 0
    var review by remember { mutableStateOf<List<CatalogCandidate>?>(null) }
    review?.let { candidates ->
        CatalogDialog(candidates, onClose = { review = null },
            onDismiss = { model.dismissCatalog(candidates); review = null },
            onLink = { model.linkCatalog(it); review = null })
    }
    val day = currentCardDay()
    val avatarScroll = androidx.compose.foundation.lazy.rememberLazyListState()
    val cards = remember(state.rows, order, query) { cardDirectory(state.rows, query, order) }
    val manualOrder = remember(state.rows, order, query) {
        if (order == CardOrder.MANUAL && query.isNotBlank()) cardDirectory(state.rows, "", order) else cards
    }
    val frequent = remember(state.rows, state.openings) {
        state.rows.filter { it.card.lastUsedAt != null || it.card.id.toString() in state.openings }.groupBy { it.store.id }.values
            .takeIf { it.size >= 3 }.orEmpty()
            .sortedWith(compareByDescending<List<StoreCard>> { group -> group.sumOf { state.openings[it.card.id.toString()] ?: 1L } }
                .thenByDescending { group -> group.maxOf { it.card.lastUsedAt ?: 0L } })
            .take(8).map { group -> group.maxBy { it.card.lastUsedAt ?: 0L } }
    }
    var shownTop by remember { mutableStateOf<Pair<Boolean, Boolean>?>(null) }
    // Keep the source in place while markCardUsed changes both recent order and the avatar row.
    var departure by remember { mutableStateOf<Pair<List<StoreCard>, List<StoreCard>>?>(null) }
    fun open(row: StoreCard, avatar: Boolean) {
        departure = cards to frequent
        origin = row.card.id.toString()
        fromAvatar = avatar
        model.open(row.card.id)
    }
    val id = state.selected.takeIf { state.page == Page.DETAIL }
    val resolver = LocalContext.current.contentResolver
    val motion = origin != null && (id == null || origin == id.toString()) && Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    BackHandler(enabled = searching && id == null) { searching = false; query = "" }
    SharedTransitionLayout(Modifier.fillMaxSize()) {
        AnimatedContent(id, transitionSpec = {
            if (motion) fadeIn(tween(160)) togetherWith fadeOut(tween(140))
            else EnterTransition.None togetherWith ExitTransition.None
        }, label = "card-wallet") { visibleId ->
            val leavingGrid = visibleId == null && (id != null || state.busy)
            val tiles = if (leavingGrid) departure?.first ?: cards else cards
            val avatars = if (leavingGrid) departure?.second ?: frequent else frequent
            if (visibleId == null && id == null) LaunchedEffect(Unit) {
                if (departure != null && origin != null) {
                    if (fromAvatar) {
                        grid.scrollToItem(0)
                        val index = avatars.indexOfFirst { it.card.id.toString() == origin }
                        if (index >= 0 && avatarScroll.layoutInfo.visibleItemsInfo.none { it.index == index }) avatarScroll.scrollToItem(index)
                    } else {
                        val index = tiles.indexOfFirst { it.card.id.toString() == origin }
                        val target = index + 1 + (if (!searching && avatars.isNotEmpty()) 1 else 0) + (if (showOffer) 1 else 0)
                        if (index >= 0 && grid.layoutInfo.visibleItemsInfo.none { it.index == target && it.key == origin }) {
                            grid.scrollToItem(target)
                        }
                    }
                    departure = null
                }
            }
            val flight = this
            val progress by transition.animateFloat(transitionSpec = { tween(if (motion) 480 else 0) }, label = "card-tilt") {
                if (it == EnterExitState.Visible) 1f else 0f
            }
            @Composable fun face(cardId: Uuid, avatar: Boolean): Modifier {
                if (!motion || origin != cardId.toString() || (visibleId == null && fromAvatar != avatar)) return Modifier
                return Modifier.sharedElement(rememberSharedContentState(cardId.toString()), flight,
                    boundsTransform = { _, _ -> tween(480, easing = CubicBezierEasing(.3f, .7f, .2f, 1f)) })
                    .graphicsLayer {
                        val peak = minOf(progress / .55f, (1f - progress) / .45f).coerceIn(0f, 1f)
                        rotationZ = -2.2f * peak
                        scaleX = 1f + .03f * peak
                        scaleY = scaleX
                        if (fromAvatar && visibleId != null && progress < 1f) {
                            shape = androidx.compose.foundation.shape.RoundedCornerShape((50 - 46 * progress).toInt())
                            clip = true
                        }
                    }
            }
            if (visibleId != null) {
                state.rows.find { it.card.id == visibleId }?.let { row ->
                    val entering = motion && origin == visibleId.toString()
                    val receipt = if (entering) Modifier.animateEnterExit(enter = slideInVertically(tween(340, 480)) { -it },
                        exit = ExitTransition.None) else Modifier
                    val rise = with(LocalDensity.current) { 12.dp.roundToPx() }
                    val content = if (entering) Modifier.animateEnterExit(enter = fadeIn(tween(260, 520)) +
                        slideInVertically(tween(260, 520)) { rise },
                        exit = ExitTransition.None) else Modifier
                    CardDetail(row, model, media, boost && id == visibleId, logos, face(visibleId, fromAvatar),
                        receipt, content, day, state, onDetailBack, sections)
                }
            } else Column(Modifier.fillMaxSize()) {
                val showStrip = !searching && avatars.isNotEmpty()
                val top = showStrip to showOffer
                SideEffect {
                    // The grid follows its first key, which would leave a newly added strip or offer above the viewport.
                    if (top != shownTop && grid.firstVisibleItemIndex == 0 && grid.firstVisibleItemScrollOffset == 0)
                        grid.requestScrollToItem(0)
                    shownTop = top
                }
                WalletHeading(searching, query, state.rows.isNotEmpty(), { query = it },
                    { searching = true }, { searching = false; query = "" })
                state.offeredDraft?.let { DraftBanner(it, state.storedLineage, !state.busy, model) }
                if (state.rows.isEmpty()) EmptyState(model::begin, restore, Modifier.verticalScroll(rememberScrollState()))
                else LazyVerticalGrid(GridCells.Fixed(2), state = grid,
                    modifier = Modifier.fillMaxSize().nestedScroll(direction).testTag("cards-grid"),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 88.dp),
                    horizontalArrangement = Arrangement.spacedBy(CartSpacing.columnGap),
                    verticalArrangement = Arrangement.spacedBy(CartSpacing.cardRow)) {
                    if (showStrip) item(key = "frequent", span = { GridItemSpan(maxLineSpan) }) {
                        FrequentStores(avatars, avatarScroll, media, logos, { face(it, true) }, { open(it, true) })
                    }
                    if (showOffer) item(key = "catalog", span = { GridItemSpan(maxLineSpan) }) {
                        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(pluralStringResource(R.plurals.catalog_banner, offerCount, offerCount),
                                    Modifier.weight(1f).padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                                    style = MaterialTheme.typography.bodyMedium)
                                val label = stringResource(R.string.catalog_show_label)
                                TextButton(onClick = { review = offers }, enabled = !state.busy,
                                    modifier = Modifier.semantics { contentDescription = label }) {
                                    Text(stringResource(R.string.catalog_show))
                                }
                            }
                        }
                    }
                    item(key = "sort", span = { GridItemSpan(maxLineSpan) }) {
                        SortHeading(order, tiles.size) { order = it }
                    }
                    if (tiles.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Text(stringResource(R.string.card_no_matches)) }
                    items(tiles, key = { it.card.id.toString() }) { row ->
                        Column {
                            StoreTile(row, media?.files, media?.logos, logos, face(row.card.id, false),
                                validityWarning(daysUntil(row.card.validUntil, day.today))) { open(row, false) }
                            if (order == CardOrder.MANUAL) FlowRow {
                                val up = stringResource(R.string.card_move_up_for, row.store.name)
                                val down = stringResource(R.string.card_move_down_for, row.store.name)
                                TextButton(onClick = { model.move(row.card.id, -1) }, enabled = row != manualOrder.firstOrNull(),
                                    modifier = Modifier.semantics { contentDescription = up }) { Text(stringResource(R.string.move_up)) }
                                TextButton(onClick = { model.move(row.card.id, 1) }, enabled = row != manualOrder.lastOrNull(),
                                    modifier = Modifier.semantics { contentDescription = down }) { Text(stringResource(R.string.move_down)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogDialog(candidates: List<CatalogCandidate>, onClose: () -> Unit, onDismiss: () -> Unit,
                          onLink: (List<CatalogCandidate>) -> Unit) {
    var selected by remember(candidates) { mutableStateOf(candidates.map { it.store.id }.toSet()) }
    AlertDialog(onDismissRequest = onClose, title = { Text(stringResource(R.string.catalog_title)) },
        text = {
            LazyColumn {
                items(candidates, key = { it.store.id.toString() }) { (store, chain) ->
                    val checked = store.id in selected
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox,
                        onValueChange = { selected = if (it) selected + store.id else selected - store.id }),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, onCheckedChange = null)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.catalog_pair, store.name, chain.name))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onLink(candidates.filter { it.store.id in selected }) }, enabled = selected.isNotEmpty()) {
                Text(stringResource(R.string.catalog_link))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.catalog_later)) } })
}

@Composable
private fun WalletHeading(searching: Boolean, query: String, hasCards: Boolean, update: (String) -> Unit,
                          search: () -> Unit, close: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = CartSpacing.screen).heightIn(min = 64.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (searching) {
            val focus = remember { FocusRequester() }
            OutlinedTextField(query, update, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
                shape = MaterialTheme.shapes.extraLarge, label = { Text(stringResource(R.string.card_search)) },
                trailingIcon = { CardIcon(R.drawable.ic_card_back, R.string.form_back, close) })
            LaunchedEffect(Unit) { focus.requestFocus() }
        } else {
            Text(stringResource(R.string.cards), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
            if (hasCards) CardIcon(R.drawable.ic_card_search, R.string.card_search, search)
        }
    }
}

@Composable
private fun FrequentStores(rows: List<StoreCard>, scroll: androidx.compose.foundation.lazy.LazyListState,
                           media: CardMedia?, logos: Boolean, face: @Composable (Uuid) -> Modifier, open: (StoreCard) -> Unit) {
    Column {
        SectionHeader(stringResource(R.string.cards_frequent))
        LazyRow(state = scroll, modifier = Modifier.testTag("frequent-cards"), contentPadding = PaddingValues(vertical = 8.dp)) {
            items(rows, key = { it.store.id.toString() }) { row ->
                Column(Modifier.width(76.dp).clickable(role = Role.Button, onClickLabel = stringResource(R.string.open_card)) { open(row) },
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.clearAndSetSemantics {}) {
                        StoreAvatar(row.store.name, Color(opaqueStoreColor(row.store.colorArgb)),
                            cardArtwork(row, media?.files, media?.logos, logos, 56.dp),
                            Modifier.size(56.dp).then(face(row.card.id)))
                    }
                    Text(row.store.name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
internal fun CardIcon(icon: Int, label: Int, click: () -> Unit) {
    IconButton(onClick = click) { Icon(painterResource(icon), stringResource(label)) }
}

@Composable
private fun SortHeading(order: CardOrder, count: Int, choose: (CardOrder) -> Unit) {
    fun label(value: CardOrder) = when (value) {
        CardOrder.RECENT -> R.string.order_recent
        CardOrder.NAME -> R.string.order_name
        CardOrder.MANUAL -> R.string.order_manual
    }
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            TextButton(onClick = { open = true }, modifier = Modifier.testTag("card-sort")) {
                Text(stringResource(label(order)), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                Icon(painterResource(R.drawable.ic_expand_more), stringResource(R.string.card_order), Modifier.size(18.dp))
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = MaterialTheme.shapes.small,
                containerColor = LocalCartColors.current.menu) {
                CardOrder.entries.forEach { option ->
                    DropdownMenuItem(text = { Text(stringResource(label(option)), style = MaterialTheme.typography.bodyMedium) },
                        modifier = Modifier.semantics { selected = option == order; role = Role.RadioButton },
                        onClick = { open = false; choose(option) })
                }
            }
        }
        Text(stringResource(R.string.cards_count, count), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
