package cz.cartkit.app.cards

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import cz.cartkit.app.ui.theme.LocalCartColors
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import cz.cartkit.app.R
import cz.cartkit.app.ui.components.CartSnackbarHost
import cz.cartkit.app.ui.components.UndoEffect
import cz.cartkit.shared.card.*
import java.io.File
import kotlin.uuid.Uuid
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
                onRestore: () -> Unit, onDetailBack: () -> Unit = model::back, storeLists: @Composable (cz.cartkit.shared.model.Store) -> Unit = {}) {
    val state by model.state.collectAsState()
    val media by model.media.collectAsState()
    CardRecipeCheckEffect(media?.logos, model, webLogos)
    var pickerSlot by rememberSaveable { mutableStateOf<PhotoSlot?>(null) }
    var pickerDraft by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val draft = pickerDraft
        pickerDraft = null
        if (uri != null && draft != null) model.picked(uri, pickerSlot, Uuid.parse(draft))
    }
    fun pick(slot: PhotoSlot?) {
        pickerSlot = slot
        pickerDraft = state.draft?.id?.toString()
        model.form()
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    val snackbar = remember { SnackbarHostState() }
    UndoEffect(snackbar, state.undo, model.undoVisits, model::finishDeletion)
    val walletState = rememberSaveableStateHolder()
    val grid = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    // Steps that do not move the grid clear its own direction flags, so keep the last real direction.
    var scrolledBack by rememberSaveable { mutableStateOf(false) }
    val direction = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (consumed.y != 0f) scrolledBack = consumed.y > 0f
                return Offset.Zero
            }
        }
    }
    val expanded by remember(grid) { derivedStateOf { !grid.canScrollBackward || scrolledBack } }
    CheckoutBrightness(boost && state.page == Page.DETAIL)
    if (state.page == Page.DETAIL) {
        val view = androidx.compose.ui.platform.LocalView.current
        DisposableEffect(view) {
            val previous = view.keepScreenOn
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = previous }
        }
    }
    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { CartSnackbarHost(snackbar) },
        floatingActionButton = {
            if (state.page == Page.GRID && state.rows.isNotEmpty()) {
                val add = stringResource(R.string.card_add)
                ExtendedFloatingActionButton(onClick = model::begin, expanded = expanded,
                    modifier = Modifier.semantics {
                        if (expanded) text = AnnotatedString(add) else contentDescription = add
                    },
                    icon = { Icon(painterResource(R.drawable.ic_card_plus), null) },
                    text = { Text(add) }, shape = MaterialTheme.shapes.medium,
                    containerColor = MaterialTheme.colorScheme.primary)
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            state.error?.let { Text(stringResource(it), Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error) }
            if (state.busy && !state.resolvingTarget && state.page !in setOf(Page.GRID, Page.DETAIL)) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else when (state.page) {
                Page.GRID, Page.DETAIL -> walletState.SaveableStateProvider("wallet") {
                    CardWallet(state, model, media, boost, webLogos, grid, direction, onRestore, onDetailBack, storeLists)
                }
                Page.STORES -> StorePicker(state, media?.logos, webLogos, model::choose)
                Page.LINK_STORE -> StorePicker(state, media?.logos, webLogos, choose = { chain, _ ->
                    chain?.let(model::selectCatalogStore)
                }, unavailable = state.claimedChains)
                Page.METHOD -> state.draft?.let { draft -> CardColumn {
                    cz.cartkit.app.ui.components.SectionHeader(stringResource(R.string.card_add))
                    StoreFields(draft, model)
                    CodeSource(scan = { model.camera(null) }, gallery = { pick(null) }, manual = model::form)
                } }
                Page.FORM -> state.draft?.let { draft -> CardForm(draft, model, media?.files, state, ::pick) }
                Page.CAMERA -> CardCamera(state.cameraSlot != null, model::scanned,
                    { file -> state.cameraSlot?.let { model.captured(file, it) } ?: file.delete() },
                    model::form, { pick(state.cameraSlot) })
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
}

/** Drawn over every tab: the card can also be left from a flyer or a list. */
@Composable
internal fun DiscardDraftDialog(state: CardsState, model: CardsViewModel) {
    if (!state.confirmDiscard) return
    AlertDialog(onDismissRequest = model::dismissQuestion,
        title = { Text(stringResource(R.string.card_discard_title)) },
        text = { Text(stringResource(R.string.card_discard_text)) },
        confirmButton = { TextButton(onClick = model::discardChanges) { Text(stringResource(R.string.card_discard)) } },
        dismissButton = { TextButton(onClick = model::keepEditing) { Text(stringResource(R.string.card_keep_editing)) } })
}

@Composable
internal fun DraftBanner(draft: Draft, lineage: Long, enabled: Boolean, model: CardsViewModel) {
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            Text(if (draft.name.isBlank()) stringResource(R.string.card_draft_unnamed)
                else stringResource(R.string.card_draft_banner, draft.name.trim()),
                Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
            FlowRow {
                TextButton(onClick = model::continueDraft, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.card_draft_continue))
                }
                TextButton(onClick = { model.discardStoredDraft(lineage) }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.card_discard))
                }
            }
        }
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
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = MaterialTheme.shapes.small, containerColor = LocalCartColors.current.menu) {
            options.forEach { item -> DropdownMenuItem(text = { Text(title(item), style = MaterialTheme.typography.bodyMedium) },
                onClick = { open = false; choose(item) }) }
        }
    }
}

@Composable
internal fun StoredPhoto(file: File, description: String?, modifier: Modifier, background: Color = Color.Transparent) {
    val pixels by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, file) {
        value = withContext(Dispatchers.IO) { if (file.isFile) BitmapFactory.decodeFile(file.path)?.asImageBitmap() else null }
    }
    pixels?.let { Image(it, description, modifier.background(background), contentScale = ContentScale.Fit) }
}
