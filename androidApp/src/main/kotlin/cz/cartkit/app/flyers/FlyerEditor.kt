package cz.cartkit.app.flyers

import android.app.Application
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.media.PhotoCodec
import cz.cartkit.app.media.PhotoProfile
import cz.cartkit.app.media.PreparedPhoto
import cz.cartkit.app.ocr.toOcrImage
import cz.cartkit.shared.ItemSource
import cz.cartkit.shared.flyer.*
import cz.cartkit.shared.list.FlyerListDraft
import cz.cartkit.shared.model.ShoppingList
import cz.cartkit.shared.ocr.*
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class OfferSelection(val page: Int?, val area: NormRect?, val item: FlyerItem? = null,
    val layer: OcrSuggestion? = null)
internal data class OfferTargets(val lists: List<ShoppingList>, val default: Uuid?, val chainName: String,
    val storeNames: Map<Uuid, String>, val matchingStores: Set<Uuid> = emptySet(),
    val storeColors: Map<Uuid, Long> = emptyMap())

internal class ViewerTarget {
    private var chosen = false
    private var id: Uuid? = null
    fun resolve(default: Uuid?) = if (chosen) id else default
    fun choose(target: Uuid?) { chosen = true; id = target }
    fun reset() { chosen = false; id = null }
}

internal data class OfferPreview(
    val selection: OfferSelection, val validTo: String, val lists: List<ShoppingList>, val target: Uuid?,
    val name: String, val price: String, val photo: PreparedPhoto?, val ocrFailed: Boolean, val saving: Boolean = false,
    val saveFailed: Boolean = false, val targetsUnavailable: Boolean = false,
    val chainName: String = "", val storeNames: Map<Uuid, String> = emptyMap(),
    val loadingHd: Boolean = false, val shopPrice: Boolean = false,
    val quantity: String = "", val matchingStores: Set<Uuid> = emptySet(), val storeColors: Map<Uuid, Long> = emptyMap(),
    val editedName: Boolean = false, val editedPrice: Boolean = false,
) {
    val quantityValid get() = quantity.isEmpty() || cz.cartkit.shared.list.canonicalQuantity(quantity) != null
    val targetMissing: Boolean get() = !targetsUnavailable && target != null && lists.none { it.id == target }
    fun withTargets(active: List<ShoppingList>?) = copy(lists = active.orEmpty(), targetsUnavailable = active == null)
}

internal fun editPrice(minor: Long, locale: Locale): String {
    val separator = if (DecimalFormatSymbols.getInstance(locale).decimalSeparator == ',') ',' else '.'
    return String.format(Locale.ROOT, "%d%c%02d", minor / 100, separator, minor % 100)
}

internal fun manualPrice(value: String): Long? {
    if (!Regex("""[0-9]{1,5}([.,][0-9]{0,2})?""").matches(value)) return null
    val parts = value.replace(',', '.').split('.')
    return parts.first().toLong() * 100 + parts.getOrNull(1).orEmpty().padEnd(2, '0').toLong()
}

private val currencyMarker = Regex("""(?<!\p{L})Kč(?!\p{L})""", RegexOption.IGNORE_CASE)

/** The text layer is word-based. Join neighbouring words on the same baseline before
 * choosing a name, while keeping the original price boxes for amount/currency recognition. */
internal fun pennySuggestion(blocks: List<PennyTextBlock>, area: NormRect): OcrSuggestion? {
    val words = blocks.filter { block ->
        val x = block.area.left + block.area.width / 2
        val y = block.area.top + block.area.height / 2
        x in area.left..(area.left + area.width) && y in area.top..(area.top + area.height)
    }.map { OcrLine(it.text, it.area, 100, it.area.height) }
    if (words.isEmpty()) return null
    val price = OcrSuggestion.from(OcrResult(words, 0)).priceMinor
    val currencyBoxes = words.filter { it.text.trim().equals("Kč", ignoreCase = true) }.map { it.box }
    val labels = words.filter { word ->
        PriceText.parse(word.text) == null && !currencyMarker.containsMatchIn(word.text) &&
            !PriceText.hasAdjacentCurrency(word, currencyBoxes)
    }
        .sortedWith(compareBy({ it.box.top + it.box.height / 2 }, { it.box.left }))
    val lines = mutableListOf<OcrLine>()
    val pending = labels.toMutableList()
    while (pending.isNotEmpty()) {
        val anchor = pending.removeAt(0)
        val sameLine = pending.filter {
            kotlin.math.abs(it.box.top + it.height / 2 - anchor.box.top - anchor.height / 2) <=
                minOf(it.height, anchor.height) * .45
        }
        pending.removeAll(sameLine.toSet())
        val line = (sameLine + anchor).sortedBy { it.box.left }
        lines += anchor.copy(text = line.joinToString(" ") { it.text })
    }
    return OcrSuggestion(OcrSuggestion.from(OcrResult(lines, 0), textLayer = true).name, price)
}

internal fun productSelection(item: FlyerItem): OfferSelection {
    val rect = item.area?.takeIf { it.width > 0 && it.height > 0 } ?: item.point?.let { point ->
        val left = (point.x - .15).coerceAtLeast(0.0)
        val top = (point.y - .11).coerceAtLeast(0.0)
        NormRect(left, top, (point.x + .15).coerceAtMost(1.0) - left, (point.y + .11).coerceAtMost(1.0) - top)
    }
    return OfferSelection(item.page, rect.takeIf { item.page != null }, item)
}

/** The ViewModel owns the editable draft across rotation. Only an explicit save owns a published photo. */
internal class FlyerEditor(private val model: FlyersViewModel, private val scope: CoroutineScope) {
    // A replaced drag may still be inside a synchronous bitmap decoder.
    private val cropWorker = Dispatchers.IO.limitedParallelism(1)
    private val draft = MutableStateFlow<OfferPreview?>(null)
    val preview = draft.asStateFlow()
    private val preparing = MutableStateFlow(false)
    val working = preparing.asStateFlow()
    private val pendingMessage = MutableStateFlow<Int?>(null)
    val message = pendingMessage.asStateFlow()
    private val savedItem = MutableStateFlow<cz.cartkit.shared.list.ItemAddition?>(null)
    val added = savedItem.asStateFlow()
    private var engine: OcrPort? = null
    private var preparation: Job? = null
    private var reload: Job? = null
    private val viewerTarget = ViewerTarget()
    private var owner: FlyerKey? = null
    private var generation = 0L

    fun consumeMessage() { pendingMessage.value = null }
    fun consumeAdded() { savedItem.value = null }
    fun selectionTooSmall() { pendingMessage.value = R.string.fs_small }

    fun close() {
        clear()
        viewerTarget.reset()
        owner = null
        closeEngine()
    }

    fun interruptCrop() {
        stopPreparation()
        edit { it.copy(loadingHd = false, ocrFailed = it.name.isBlank()) }
    }

    fun stopRecognition() {
        interruptCrop()
        closeEngine()
    }

    private fun closeEngine() {
        (engine as? AutoCloseable)?.close()
        engine = null
    }

    private fun stopPreparation() {
        preparation?.cancel()
        preparation = null
        preparing.value = false
    }

    fun clear() {
        stopPreparation()
        reload?.cancel()
        val previous = draft.value
        draft.value = null
        if (previous?.saving == false) previous.photo?.discard()
        pendingMessage.value = null
        savedItem.value = null
    }

    fun select(app: Application, key: FlyerKey, selection: OfferSelection,
               locale: Locale, displayedBytes: ByteArray? = null, session: FlyerRefresher.Viewer? = null,
               sourcePage: PageRef? = null) {
        if (draft.value?.saving == true) return
        clear()
        owner = key
        generation = CardStorage.restoreGeneration
        val manual = selection.item == null
        preparing.value = true
        preparation = scope.launch {
            var scratch: PreparedPhoto? = null
            try {
                val area = selection.area
                val number = selection.page
                val targets = withContext(cropWorker) { model.listTargets(key.chain) }
                val meta = withContext(cropWorker) { requireNotNull(model.cachedMetadata(key)) }
                val product = selection.item ?: if (number != null && area != null) withContext(cropWorker) {
                    PageGeometry.inCrop(sourcePage?.cropItems.orEmpty().ifEmpty { session?.cachedProducts().orEmpty() }, number, area)
                } else null
                val bytes = displayedBytes ?: if (area != null && number != null) withContext(cropWorker) { model.cachedPage(key, number) } else null
                if (manual && bytes == null) {
                    pendingMessage.value = R.string.fs_page_missing
                    return@launch
                }
                val layer = selection.layer.takeIf { product == null }
                val port = if (manual && layer == null) engine ?: model.createOcr(app).also { engine = it } else null
                val shop = offerPriceMinor(product?.price)
                val initialPrice = layer?.priceMinor ?: shop
                suspend fun preparePhoto(encoded: ByteArray): OcrImage? = withContext(cropWorker) {
                    val bitmap = decodeCrop(encoded, requireNotNull(area))
                    try {
                        scratch = PhotoCodec.prepare(bitmap, CardStorage.photoScratch(app), PhotoProfile.ITEM)
                        if (port == null) null else bitmap.toOcrImage()
                    } finally { bitmap.recycle() }
                }
                var pixels = if (area != null && bytes != null) preparePhoto(bytes) else null
                val hd = manual && session != null && number != null && area != null
                draft.value = OfferPreview(selection, meta.to, targets.lists, viewerTarget.resolve(targets.default),
                    product?.name ?: layer?.name.orEmpty(), initialPrice?.let { editPrice(it, locale) }.orEmpty(),
                    scratch, false, chainName = targets.chainName, storeNames = targets.storeNames, loadingHd = hd,
                    matchingStores = targets.matchingStores, storeColors = targets.storeColors,
                    shopPrice = manual && shop != null && layer?.priceMinor == null)
                scratch = null
                preparing.value = false
                if (hd) {
                    val sharper = withContext(cropWorker) { optionalHd { requireNotNull(session).cropImage(requireNotNull(number)) } }
                    if (sharper != null) {
                        try {
                            pixels = preparePhoto(sharper)
                            val old = draft.value?.photo
                            edit { it.copy(photo = scratch) }
                            scratch = null
                            old?.discard()
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) {
                            scratch?.discard()
                            scratch = null
                            withContext(cropWorker) { optionalHd { requireNotNull(session).discardCrop(requireNotNull(number), sharper) } }
                        }
                    }
                    edit { it.copy(loadingHd = false) }
                }
                val image = pixels
                val suggestion = if (image != null && port != null) {
                    val result = try { port.recognize(image) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { OcrOutcome.Failure(OcrFailure.ENGINE) }
                    ensureActive()
                    (result as? OcrOutcome.Success)?.let {
                        withContext(Dispatchers.Default) { OcrSuggestion.from(it.result, sourcePage?.text) }
                    }
                } else layer
                edit { current ->
                    val name = if (current.editedName) current.name else product?.name ?: suggestion?.name.orEmpty()
                    val price = suggestion?.priceMinor ?: shop
                    current.copy(name = name, ocrFailed = name.isBlank(),
                        price = if (current.editedPrice) current.price else price?.let { editPrice(it, locale) }.orEmpty(),
                        shopPrice = manual && !current.editedPrice && shop != null && suggestion?.priceMinor == null)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { ensureActive(); pendingMessage.value = R.string.fs_crop_failed }
            finally {
                scratch?.discard()
                if (isActive) preparing.value = false
            }
        }
    }

    fun chooseTarget(id: Uuid?) {
        viewerTarget.choose(id)
        edit { it.copy(target = id, saveFailed = false) }
    }

    fun edit(change: (OfferPreview) -> OfferPreview) {
        draft.value?.takeUnless { it.saving }?.let { draft.value = change(it) }
    }

    private suspend fun readTargets() = withContext(Dispatchers.IO) {
        try { owner?.let { model.listTargets(it.chain).lists } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }

    fun retryTargets() {
        if (draft.value?.targetsUnavailable != true || reload?.isActive == true) return
        reload = scope.launch {
            val active = readTargets()
            edit { it.withTargets(active) }
        }
    }

    fun save(app: Application, key: FlyerKey, chainName: String, fallbackName: String) {
        val current = draft.value ?: return
        if (current.saving || current.targetMissing || current.targetsUnavailable || owner != key) return
        val price = manualPrice(current.price)
        if ((current.price.isNotEmpty() && price == null) || !current.quantityValid) return
        val revision = generation
        val selection = current.selection
        val data = FlyerListDraft(key, if (selection.item == null) ItemSource.FLYER_CROP else ItemSource.FLYER_ITEM,
            selection.page, selection.area, current.name, price, current.validTo,
            quantity = cz.cartkit.shared.list.canonicalQuantity(current.quantity),
            productPageMissing = selection.item != null && selection.area != null && current.photo == null)
        stopPreparation()
        val saving = current.copy(saving = true, loadingHd = false, saveFailed = false)
        draft.value = saving
        scope.launch {
            var retained = false
            try {
                val saved = withContext(Dispatchers.IO) {
                    model.save(app, current.target, data, chainName, fallbackName,
                        current.photo, revision)
                }
                if (draft.value === saving) {
                    viewerTarget.choose(saved.listId)
                    savedItem.value = saved
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                val activeLists = readTargets()
                if (draft.value === saving) {
                    draft.value = current.withTargets(activeLists).copy(saveFailed = true, loadingHd = false)
                    retained = true
                }
            }
            finally {
                if (!retained) current.photo?.discard()
                if (draft.value === saving) draft.value = null
            }
        }
    }
}
