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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import cz.cartkit.app.R
import cz.cartkit.shared.card.*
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
                onRestore: () -> Unit, storeLists: @Composable (cz.cartkit.shared.model.Store) -> Unit = {}) {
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
    val snackbar = remember { SnackbarHostState() }
    val removed = stringResource(R.string.card_deleted_message)
    val undo = stringResource(R.string.item_undo)
    val undoId = state.undoId
    LaunchedEffect(undoId) {
        if (undoId != null) {
            val result = snackbar.showSnackbar(removed, undo, duration = SnackbarDuration.Long)
            model.finishDeletion(undoId, result == SnackbarResult.ActionPerformed)
        }
    }
    val activity = androidx.activity.compose.LocalActivity.current
    DisposableEffect(model, activity) {
        onDispose {
            if (activity?.isChangingConfigurations != true) model.state.value.undoId?.let { model.finishDeletion(it, false) }
        }
    }
    val walletState = rememberSaveableStateHolder()
    CheckoutBrightness(boost && state.page == Page.DETAIL)
    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { CardSnackbarHost(snackbar, Modifier) },
        floatingActionButton = {
            if (state.page == Page.GRID && state.rows.isNotEmpty()) {
                ExtendedFloatingActionButton(onClick = model::begin, shape = MaterialTheme.shapes.medium,
                    containerColor = MaterialTheme.colorScheme.primary) {
                    Icon(painterResource(R.drawable.ic_card_plus), null)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.card_add))
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            state.error?.let { Text(stringResource(it), Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error) }
            if (state.busy && !state.resolvingTarget && state.page !in setOf(Page.GRID, Page.DETAIL)) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else when (state.page) {
                Page.GRID, Page.DETAIL -> walletState.SaveableStateProvider("wallet") {
                    CardWallet(state, model, media, boost, webLogos, onRestore, storeLists)
                }
                Page.STORES -> StorePicker(state, media?.logos, webLogos, model::choose)
                Page.LINK_STORE -> StorePicker(state, media?.logos, webLogos, choose = { chain, _ ->
                    chain?.let(model::selectCatalogStore)
                }, unavailable = state.claimedChains)
                Page.METHOD -> state.draft?.let { draft -> CardColumn {
                    cz.cartkit.app.ui.components.SectionHeader(stringResource(R.string.card_add))
                    StoreFields(draft, model)
                    Button(onClick = { model.camera(null) }) { Text(stringResource(R.string.card_scan)) }
                    OutlinedButton(onClick = { pick(null) }) { Text(stringResource(R.string.card_gallery)) }
                    TextButton(onClick = model::form) { Text(stringResource(R.string.card_manual)) }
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
