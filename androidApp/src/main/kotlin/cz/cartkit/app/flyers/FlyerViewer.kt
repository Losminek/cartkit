package cz.cartkit.app.flyers

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import cz.cartkit.app.ui.theme.CartShapes
import cz.cartkit.app.ui.theme.NakupyType
import cz.cartkit.app.ui.theme.LocalCartColors
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.app.lists.widget.OPEN_LIST
import cz.cartkit.app.ui.components.FlyerValidity
import cz.cartkit.shared.chain.ChainCatalog
import cz.cartkit.shared.chain.LogoPolicy
import cz.cartkit.shared.flyer.*
import java.nio.ByteBuffer
import kotlinx.coroutines.*

internal fun decodePage(bytes: ByteArray, width: Int, dimensions: (IntSize) -> Unit = {}): Bitmap {
    require(bytes.size <= PAGE_IMAGE_BYTES && LogoPolicy.type(bytes) != null)
    return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        val (w, h) = info.size.let { it.width to it.height }
        requirePageDimensions(w, h)
        dimensions(IntSize(w, h))
        val target = width.coerceIn(1, w)
        decoder.setTargetSize(target, (h.toLong() * target / w).toInt().coerceAtLeast(1))
    }
}

internal fun canOpenCachedPage(bytes: ByteArray): Boolean = try {
    decodePage(bytes, 1).recycle()
    true
} catch (_: java.io.IOException) {
    false
} catch (_: IllegalArgumentException) {
    false
}

@Composable
internal fun FlyerViewer(model: FlyersViewModel, key: FlyerKey, initialPage: Int,
                        onPageChanged: (Int) -> Unit, bookmark: OfferSelection? = null, initialList: kotlin.uuid.Uuid? = null, searchPageNumber: Int? = null, close: () -> Unit) {
    val editor = model.editor
    val activity = LocalActivity.current as? ComponentActivity
    var selecting by rememberSaveable(key.chain, key.branch, key.source) { mutableStateOf(false) }
    DisposableEffect(key, model, activity) {
        model.bindViewer(key, initialList)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && activity?.isChangingConfigurations != true) {
                model.pauseViewer(key)
            }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose {
            activity?.lifecycle?.removeObserver(observer)
            if (activity?.isChangingConfigurations != true) {
                val foreground = activity?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true
                if (foreground || activity?.isFinishing == true) model.closeViewer() else model.pauseViewer(key)
            }
        }
    }
    fun exit() { model.closeViewer(); close() }
    fun back() {
        when {
            editor.preview.value?.saving == true -> return
            editor.preview.value != null -> editor.clear()
            selecting -> { editor.clear(); selecting = false }
            else -> exit()
        }
    }
    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        var session by remember(key) { mutableStateOf<FlyerRefresher.Viewer?>(null) }
        var pages by remember(key) { mutableStateOf(emptyList<PageRef>()) }
        var meta by remember(key) { mutableStateOf<FlyerMeta?>(null) }
        var hasWeb by remember(key) { mutableStateOf(false) }
        var error by remember(key) { mutableStateOf<FailureKind?>(null) }
        FlyerEffect(model, key) {
            try {
                withContext(Dispatchers.IO) {
                    model.view(key, cachedOnly = bookmark != null) { result ->
                        val flyer = metadata()
                        withContext(Dispatchers.Main.immediate) {
                            meta = flyer
                            hasWeb = result.webUrl.isNotEmpty()
                            when (result) {
                                is FlyerResult.Failure -> error = result.kind
                                is FlyerResult.Success -> {
                                    pages = result.value
                                    if (pages.isEmpty()) error = FailureKind.DATA
                                }
                            }
                            session = this@view
                        }
                        awaitCancellation()
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = FailureKind.DATA }
        }
        Surface(modifier = Modifier.fillMaxSize()) {
            // Keep the crop editor and the selectable page in the same window.
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))) {
                val current = session
                val failure = error
                if (current != null) {
                    val start = if (initialPage < 0 && searchPageNumber != null)
                        pages.indexOfFirst { it.number == searchPageNumber }.coerceAtLeast(0) else initialPage
                    PagePager(model, pages, current, failure, start, onPageChanged, bookmark,
                        selecting, { selecting = it }, meta, hasWeb, ::back, ::exit)
                } else {
                    IconButton(onClick = ::back) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.form_back)) }
                    if (failure != null) Text(stringResource(errorText(failure))) else CircularProgressIndicator()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColumnScope.PagePager(model: FlyersViewModel, pages: List<PageRef>, session: FlyerRefresher.Viewer, failure: FailureKind?, initialPage: Int,
                      onPageChanged: (Int) -> Unit, bookmark: OfferSelection?,
                      selecting: Boolean, setSelecting: (Boolean) -> Unit, meta: FlyerMeta?, hasWeb: Boolean, back: () -> Unit, close: () -> Unit) {
    val bookmarkIndex = bookmark?.let { mark -> pages.indexOfFirst { it.number == mark.page } }
    if (bookmarkIndex == -1) {
        IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.form_back)) }
        Text(stringResource(R.string.fs_page_gone))
        return
    }
    val start = if (initialPage >= 0) initialPage else bookmarkIndex ?: 0
    val pager = rememberPagerState(initialPage = start.coerceIn(0, pages.lastIndex.coerceAtLeast(0)), pageCount = { pages.size })
    val page = pager.currentPage
    SideEffect { if (pages.isNotEmpty()) onPageChanged(page) }
    val scope = flyerScope()
    var jump by rememberSaveable { mutableStateOf(false) }
    var zoomed by remember(pager.currentPage) { mutableStateOf(false) }
    val app = LocalContext.current.applicationContext as Application
    val context = LocalContext.current
    val resources = LocalResources.current
    val locale = LocalConfiguration.current.locales[0]
    val editor = model.editor
    val preview by editor.preview.collectAsState()
    val working by editor.working.collectAsState()
    val message by editor.message.collectAsState()
    val added by editor.added.collectAsState()
    val snack = remember { SnackbarHostState() }
    val actions by model.actions.collectAsState()
    val chainName = ChainCatalog.entries.first { it.id == session.key.chain }.name
    val fallbackName = stringResource(R.string.fs_fallback, chainName)
    fun choose(selection: OfferSelection, displayedBytes: ByteArray? = null) {
        model.dismissActions()
        val source = pages.firstOrNull { it.number == selection.page }
        val blocks = source?.blocks.orEmpty()
        val layer = selection.area?.takeIf { selection.item == null && blocks.isNotEmpty() }?.let { area ->
            pennySuggestion(blocks, area)
        }
        editor.select(app, session.key, selection.copy(layer = layer), locale, displayedBytes, session, source)
    }
    LaunchedEffect(message) {
        message?.let { snack.showSnackbar(resources.getString(it)); editor.consumeMessage() }
    }
    LaunchedEffect(added) {
        added?.let { (id, name, duplicate) ->
            setSelecting(false)
            if (snack.showSnackbar(resources.getString(if (duplicate) R.string.list_added_duplicate else R.string.fs_added, name), resources.getString(R.string.fs_show),
                    duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                close()
                context.startActivity(Intent(context, MainActivity::class.java).setAction(OPEN_LIST)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra("listId", id.toString()))
            }
            editor.consumeAdded()
        }
    }
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < colors.onSurface.luminance()
    val desk = if (dark) Color(0xFF070B0F) else colors.surfaceContainerHighest
    Row(Modifier.fillMaxWidth().background(if (dark) colors.surface else colors.surfaceContainer).heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.form_back)) }
        Column(Modifier.weight(1f)) {
            Text(meta?.name ?: chainName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val until = meta?.let { offerUntil(it.to) }
            Text(if (until == null) chainName else stringResource(R.string.fl_chain_store, chainName, until),
                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (pages.isNotEmpty()) {
            val jumpLabel = stringResource(R.string.fl_jump)
            val position = pluralStringResource(R.plurals.fl_page_position, pages.size, page + 1, pages.size)
            TextButton(onClick = { jump = true }, enabled = !selecting, contentPadding = PaddingValues(4.dp),
                modifier = Modifier.semantics {
                    contentDescription = jumpLabel
                    stateDescription = position
                    liveRegion = LiveRegionMode.Polite
                }) {
                Text(stringResource(R.string.fl_counter, page + 1, pages.size), style = NakupyType.listDetail)
            }
            IconToggleButton(checked = selecting, enabled = preview?.saving != true,
                onCheckedChange = { editor.clear(); setSelecting(it) }) {
                Icon(painterResource(R.drawable.ic_screenshot), stringResource(if (selecting) R.string.card_cancel else R.string.fs_select))
            }
        }
        if (session.key.chain in PRODUCT_CHAINS && !selecting) IconButton(onClick = { model.openActions(session.key) }) {
            Icon(painterResource(R.drawable.ic_lists), stringResource(R.string.fs_actions))
        }
        if (hasWeb) FlyerWebButton(model, session.key.chain) { _, description, open ->
            IconButton(onClick = open) { Icon(painterResource(R.drawable.ic_flyer_web), description) }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).imePadding()) {
        val hasPreview = preview != null
        val panelHeight = if (hasPreview) minOf(maxHeight * .55f, 450.dp) else 0.dp
        // A zero-height sheet settles at Hidden, including when its value is saved on rotation.
        val sheet = rememberBottomSheetState(
            initialValue = if (hasPreview) SheetValue.Expanded else SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
        LaunchedEffect(sheet, hasPreview) {
            if (hasPreview) sheet.expand() else sheet.hide()
        }
        BottomSheetScaffold(modifier = Modifier.fillMaxSize(), sheetPeekHeight = panelHeight,
            scaffoldState = rememberBottomSheetScaffoldState(bottomSheetState = sheet),
            sheetSwipeEnabled = false, sheetContainerColor = LocalCartColors.current.sheet,
            sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), sheetDragHandle = null,
            sheetContent = {
                preview?.let { form ->
                    Column(Modifier.fillMaxWidth().height(panelHeight), horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.padding(vertical = 6.dp).size(32.dp, 4.dp)
                            .background(LocalCartColors.current.dim, RoundedCornerShape(2.dp)))
                        val validity = meta?.let { flyerValidity(it) }
                            ?: FlyerValidity.Current(cz.cartkit.app.displayDate(form.validTo, locale))
                        OfferPanel(editor, form, validity) { editor.save(app, session.key, chainName, fallbackName) }
                    }
                }
            }) { insets ->
            Box(Modifier.fillMaxSize().padding(insets).background(desk).padding(6.dp)
                .clip(CartShapes.flyerPage)) {
                if (failure != null) Text(stringResource(errorText(failure)))
                else HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed && !selecting) { i ->
                    if (i == pager.currentPage) key(pages[i].number) {
                        val n = pages[i].number
                        ViewerPage(session, n, i + 1, pages.size, bookmark?.page == n, selecting,
                            (actions.result as? FlyerActions.Available)?.items.orEmpty().filter { it.page == n },
                            bookmark?.takeIf { it.page == n }?.area,
                            {
                                // Keep the draft in place during the gesture so its viewport stays stable.
                                if (editor.preview.value?.saving != true) {
                                    editor.interruptCrop()
                                    setSelecting(true)
                                }
                            }, { if (editor.preview.value?.saving != true) { editor.clear(); editor.selectionTooSmall() } }, ::choose) { zoomed = it }
                    }
                }
                if (working) Surface(Modifier.align(Alignment.BottomCenter)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(24.dp))
                        Text(stringResource(R.string.fs_preparing), Modifier.padding(8.dp))
                        TextButton(onClick = editor::clear) { Text(stringResource(R.string.card_cancel)) }
                    }
                }
                cz.cartkit.app.ui.components.CartSnackbarHost(snack, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
    if (actions.visible) ActionsPanel(actions.result, pages.isNotEmpty(), { choose(productSelection(it)) }, {
        model.dismissActions(); setSelecting(true)
    }, model::dismissActions)
    if (jump) {
        var input by rememberSaveable { mutableStateOf("") }
        val target = input.toIntOrNull()?.takeIf { it in 1..pages.size }
        AlertDialog(onDismissRequest = { jump = false }, title = { Text(stringResource(R.string.fl_jump)) },
            text = { OutlinedTextField(input, { input = it }, singleLine = true,
                label = { Text(stringResource(R.string.fl_page_number, pages.size)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)) },
            confirmButton = { TextButton(enabled = target != null, onClick = {
                jump = false
                target?.let { scope.launch { pager.scrollToPage(it - 1) } }
            }) { Text(stringResource(R.string.fl_go)) } },
            dismissButton = { TextButton(onClick = { jump = false }) { Text(stringResource(R.string.card_cancel)) } })
    }
}

// Only the visible page retains its bounded encoded buffer for source-resolution crops.
private data class DisplayedPage(val bitmap: Bitmap, val size: IntSize, val bytes: ByteArray)

@Composable
private fun ViewerPage(session: FlyerRefresher.Viewer, number: Int, index: Int, count: Int,
                       cachedOnly: Boolean, selecting: Boolean, items: List<FlyerItem>, highlight: NormRect?,
                       start: () -> Unit, small: () -> Unit, choose: (OfferSelection, ByteArray) -> Unit, zoomChanged: (Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
        if (constraints.maxWidth <= 0 || constraints.maxHeight <= 0) return@BoxWithConstraints
        val width = with(LocalDensity.current) { maxWidth.roundToPx() }.coerceAtLeast(1)
        var attempt by remember { mutableIntStateOf(0) }
        var displayed by remember { mutableStateOf<DisplayedPage?>(null) }
        var failure by remember { mutableStateOf<FailureKind?>(null) }
        FlyerEffect(session, number, width, attempt) {
            failure = null
            try {
                when (val result = withContext(Dispatchers.IO) {
                    if (cachedOnly) {
                        session.cachedPage(number)?.let { FlyerResult.Success(session.key.chain, "", it, FlyerDiagnostics()) }
                            ?: FlyerResult.Failure(session.key.chain, "", FailureKind.DATA, "")
                    } else session.image(number, width, retry = attempt > 0)
                }) {
                    is FlyerResult.Success -> try {
                        displayed = withContext(Dispatchers.Default) {
                            var size = IntSize.Zero
                            val bitmap = decodePage(result.value, width) { size = it }
                            DisplayedPage(bitmap, size, result.value)
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) {
                        withContext(Dispatchers.IO) { session.discardUndecodable(number, result.value) }
                        failure = FailureKind.DATA
                    }
                    is FlyerResult.Failure -> failure = result.kind
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failure = FailureKind.DATA }
        }
        val image = displayed
        when {
            failure != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(errorText(requireNotNull(failure))))
                Button(onClick = { attempt++ }) { Text(stringResource(R.string.fl_retry)) }
            }
            image == null -> CircularProgressIndicator()
            else -> {
                SelectablePage(image.bitmap, image.size, IntSize(constraints.maxWidth, constraints.maxHeight), number,
                    stringResource(R.string.fl_page_desc, index, count), selecting, items, highlight, start, small, { choose(it, image.bytes) }, zoomChanged)
            }
        }
    }
}
