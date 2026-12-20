package cz.cartkit.app.cards

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.res.Configuration
import android.os.Build
import android.os.PersistableBundle
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.Image
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.zIndex
import androidx.compose.runtime.saveable.rememberSaveable
import cz.cartkit.app.ui.components.StoreCardFace
import cz.cartkit.app.ui.components.SectionHeader
import cz.cartkit.app.ui.theme.LocalCartColors
import cz.cartkit.shared.model.Store
import kotlinx.coroutines.CancellationException
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.zxing.common.BitMatrix
import cz.cartkit.app.media.ZoomablePhoto
import cz.cartkit.app.ui.theme.CartSpacing
import cz.cartkit.app.R
import cz.cartkit.app.ui.theme.CartPaper
import cz.cartkit.app.ui.theme.NakupyType
import cz.cartkit.shared.card.*
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal fun BitMatrix.toBitmap(): Bitmap {
    val pixels = IntArray(width * height) { index -> if (get(index % width, index / width)) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

@Composable
internal fun CheckoutBrightness(enabled: Boolean) {
    val activity = LocalActivity.current as ComponentActivity
    DisposableEffect(activity, enabled) {
        val window = activity.window
        val before = window.attributes.screenBrightness
        fun set(value: Float) { window.attributes = window.attributes.apply { screenBrightness = value } }
        val observer = LifecycleEventObserver { _, event ->
            if (enabled) when (event) {
                Lifecycle.Event.ON_RESUME -> set(1f)
                Lifecycle.Event.ON_PAUSE -> set(before)
                else -> Unit
            }
        }
        activity.lifecycle.addObserver(observer)
        onDispose {
            activity.lifecycle.removeObserver(observer)
            if (enabled) set(before)
        }
    }
}

@Composable
private fun CopyableNumber(number: String, actionLabel: Int, style: TextStyle, onCopied: () -> Unit,
                           display: String = number) {
    val context = LocalContext.current
    val label = stringResource(actionLabel)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), itemVerticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()) {
        Text(display, color = Color.Black, style = style)
        TextButton(onClick = {
            val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return@TextButton
            val clip = ClipData.newPlainText(label, number)
            if (Build.VERSION.SDK_INT >= 33) {
                clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
            }
            clipboard.setPrimaryClip(clip)
            onCopied()
        }, modifier = Modifier.semantics { contentDescription = label },
            colors = ButtonDefaults.textButtonColors(containerColor = CartPaper.copyBackground, contentColor = CartPaper.copyInk)) {
            Text(stringResource(R.string.card_copy))
        }
    }
}

private class CardShareConfirmation(val omittedPhotos: Int) {
    val decision = CompletableDeferred<Boolean>()
}

@Composable
internal fun CardDetail(row: StoreCard, model: CardsViewModel, media: CardMedia?, boost: Boolean, logos: Boolean,
                        face: Modifier, receiptMotion: Modifier, contentMotion: Modifier,
                        day: CardDay, state: CardsState, onBack: () -> Unit,
                        storeSections: @Composable (Store) -> Unit) {
    val (card, store) = row
    val header = remember(store.colorArgb) { storeHeader(store.colorArgb) }
    val background = Color(header.background)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val copiedMessage = stringResource(R.string.number_copied)
    val failed = stringResource(R.string.card_failed)
    val context = LocalContext.current
    val active = state.page == Page.DETAIL && state.selected == card.id
    val checkoutKey = "${card.id}:${state.restoreGeneration}"
    var fullscreen by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(active, checkoutKey) { if (!active || fullscreen != checkoutKey) fullscreen = null }
    var shareJob by remember { mutableStateOf<Job?>(null) }
    val activity = LocalActivity.current as ComponentActivity
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) shareJob?.cancel()
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }
    var shareConfirmation by remember { mutableStateOf<CardShareConfirmation?>(null) }
    val displayNumber = remember(card.number) {
        if (card.number.all { it in '0'..'9' || it.category == CharCategory.SPACE_SEPARATOR }) {
            card.number.filter { it in '0'..'9' }.chunked(4).joinToString(" ")
        } else card.number
    }
    val rendered by model.detailBarcode.collectAsState()
    val barcode = rendered?.takeIf { it.input == BarcodeInput(card) }
    val bitmap = barcode?.bitmap
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val artwork = cardArtwork(row, media?.files, media?.logos, logos, if (landscape) 136.dp else 380.dp)
    val cardFace: @Composable (Modifier) -> Unit = { modifier ->
        StoreCardFace(store.name, Color(opaqueStoreColor(store.colorArgb)), artwork, modifier.then(face), lifted = true)
    }
    val receipt: @Composable (Modifier, Dp) -> Unit = { modifier, squareSize ->
        Surface(modifier.clipToBounds().then(receiptMotion), shape = RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp),
            color = CartPaper.background, contentColor = Color.Black, border = BorderStroke(1.dp, Color.Black.copy(alpha = .08f))) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = if (landscape) 20.dp else 46.dp, bottom = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                val image = bitmap
                if (image != null) {
                    val size = if (image.width == image.height) Modifier.widthIn(max = squareSize).aspectRatio(1f)
                        else Modifier.fillMaxWidth().height(92.dp)
                    Image(image.asImageBitmap(), stringResource(R.string.card_barcode),
                        size.clickable(onClickLabel = stringResource(R.string.card_full_code), role = Role.Button) { fullscreen = checkoutKey },
                        filterQuality = FilterQuality.None)
                    Spacer(Modifier.height(20.dp))
                } else if (barcode != null) {
                    Text(stringResource(if (card.barcodeFormat == BarcodeFormat.NONE.name) R.string.no_barcode else R.string.barcode_unavailable))
                }
                fun copied() {
                    scope.launch {
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(copiedMessage)
                    }
                }
                CopyableNumber(card.number, R.string.copy_card_number, NakupyType.receiptNumber, ::copied, displayNumber)
                card.customerNumber?.takeIf { it.isNotBlank() }?.let {
                    HorizontalDivider(color = CartPaper.receiptDivider)
                    Column(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 6.dp)) {
                        Text(stringResource(R.string.customer_number), style = MaterialTheme.typography.labelMedium, color = CartPaper.receiptLabel)
                        CopyableNumber(it, R.string.copy_customer_number, NakupyType.customerNumber, ::copied)
                    }
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        var toolbarHeightPx by remember { mutableIntStateOf(0) }
        // Keep the quiet zone and the number/copy row in the initial landscape viewport.
        val toolbarHeight = with(density) { toolbarHeightPx.toDp() }.coerceAtLeast(48.dp)
        val squareSize = (maxHeight - toolbarHeight - 20.dp - 20.dp - 48.dp - 6.dp).coerceIn(92.dp, 200.dp)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            CompositionLocalProvider(LocalContentColor provides Color(header.ink)) {
                Row(Modifier.fillMaxWidth().onSizeChanged { toolbarHeightPx = it.height }.background(background).heightIn(min = if (landscape) 48.dp else 64.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    CardIcon(R.drawable.ic_card_back, R.string.form_back, onBack)
                    Column(Modifier.weight(1f)) {
                        Text(store.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        previousUse(state.previousUse.takeIf { state.selected == card.id }, day)?.let { used ->
                            Text(used.label(),
                                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    IconToggleButton(checked = card.favorite, onCheckedChange = { model.favorite(card.id) }) {
                        Icon(painterResource(if (card.favorite) R.drawable.ic_card_favorite else R.drawable.ic_card_favorite_outline),
                            stringResource(if (card.favorite) R.string.favorite_remove else R.string.favorite_add),
                            tint = Color(header.ink))
                    }
                    CardIcon(R.drawable.ic_card_edit, R.string.card_edit) { model.edit(row) }
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        CardIcon(R.drawable.ic_card_more, R.string.card_more_actions) { menu = true }
                        DropdownMenu(menu, { menu = false }, shape = MaterialTheme.shapes.small, containerColor = LocalCartColors.current.menu) {
                            PinCardMenuItem(row) { menu = false }
                            DropdownMenuItem(text = { MenuLabel(R.string.card_full_code) }, enabled = bitmap != null,
                                onClick = { menu = false; fullscreen = checkoutKey })
                            DropdownMenuItem(text = { MenuLabel(R.string.card_share) }, enabled = shareJob == null, onClick = {
                                if (shareJob != null) return@DropdownMenuItem
                                menu = false
                                shareJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                    try {
                                        shareCard(activity.application, row,
                                            confirm = { omitted ->
                                                val dialog = CardShareConfirmation(omitted)
                                                shareConfirmation = dialog
                                                try { dialog.decision.await() } finally { shareConfirmation = null }
                                            },
                                            openChooser = { context.startActivity(it) })
                                    } catch (e: CancellationException) { throw e }
                                    catch (_: Exception) { snackbar.showSnackbar(failed) }
                                    finally { shareJob = null }
                                }
                            })
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text(stringResource(R.string.card_delete), color = LocalCartColors.current.danger,
                                style = MaterialTheme.typography.bodyMedium) }, onClick = { menu = false; model.delete(card.id) })
                        }
                    }
                }
            }
            if (landscape) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    cardFace(Modifier.fillMaxWidth(.26f).widthIn(max = 136.dp))
                    receipt(Modifier.weight(1f), squareSize)
                }
            } else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy((-26).dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.zIndex(1f).fillMaxWidth().drawBehind { drawRect(background, size = Size(size.width, size.height * .52f)) }
                    .padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                    cardFace(Modifier.widthIn(max = 380.dp).fillMaxWidth())
                }
                Box(Modifier.padding(horizontal = 26.dp).widthIn(max = 360.dp).fillMaxWidth()) { receipt(Modifier.fillMaxWidth(), 148.dp) }
            }
            Column(Modifier.fillMaxWidth().then(contentMotion).padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                card.note?.let { Text(it, Modifier.padding(horizontal = CartSpacing.screen)) }
                card.validUntil?.let { date ->
                    val warning = validityWarning(daysUntil(date, day.today))
                    val margin = Modifier.padding(horizontal = CartSpacing.screen)
                    if (warning != null) cz.cartkit.app.ui.components.WarningValidityChip(warning, margin)
                    else Text(stringResource(R.string.valid_until, cz.cartkit.app.displayDate(date, LocalConfiguration.current.locales[0])), margin)
                }
                SectionHeader(stringResource(R.string.card_photos_title), Modifier.padding(horizontal = CartSpacing.screen))
                LazyRow(contentPadding = PaddingValues(horizontal = CartSpacing.screen), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for ((slot, path) in listOf(PhotoSlot.FRONT to card.frontPhotoPath, PhotoSlot.BACK to card.backPhotoPath)) {
                        if (path != null && media != null) item(key = slot.name) {
                            val file = remember(media.files, card.id, path) {
                                runCatching { media.files.resolve(PhotoGroup.CARD, card.id, path) }.getOrNull()
                            }
                            if (file != null) Column(Modifier.width(140.dp)) {
                                ZoomablePhoto(file, media.files.thumbnail(file), slotLabel(slot),
                                    Modifier.size(140.dp, 88.dp).clip(MaterialTheme.shapes.small)
                                        .border(1.dp, LocalCartColors.current.ring, MaterialTheme.shapes.small))
                                Text(slotLabel(slot), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    if (card.frontPhotoPath == null || card.backPhotoPath == null) item {
                        val outline = LocalCartColors.current.dim
                        Column(Modifier.size(140.dp, 88.dp).clip(MaterialTheme.shapes.small).drawBehind {
                            drawRoundRect(outline, cornerRadius = CornerRadius(12.dp.toPx()), style = Stroke(
                                3.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))))
                        }.clickable(role = Role.Button) {
                            model.edit(row, if (card.frontPhotoPath == null) PhotoSlot.FRONT else PhotoSlot.BACK)
                        }, verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(painterResource(R.drawable.ic_card_plus), null, tint = MaterialTheme.colorScheme.primary)
                            Text(stringResource(R.string.card_add_photo), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                storeSections(store)
            }
        }
        cz.cartkit.app.ui.components.CartSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    shareConfirmation?.let { share ->
        AlertDialog(onDismissRequest = { share.decision.complete(false) }, title = { Text(stringResource(R.string.card_share)) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.card_share_contents))
                if (share.omittedPhotos > 0) Text(stringResource(R.string.card_share_omitted))
            } },
            confirmButton = { TextButton(onClick = { share.decision.complete(true) }) { Text(stringResource(R.string.card_share)) } },
            dismissButton = { TextButton(onClick = { share.decision.complete(false) }) { Text(stringResource(R.string.card_cancel)) } })
    }
    if (active && fullscreen == checkoutKey && bitmap != null) {
        CheckoutBarcode(BarcodeInput(card), boost) { fullscreen = null }
    }
}

@Composable
private fun MenuLabel(label: Int) = Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
