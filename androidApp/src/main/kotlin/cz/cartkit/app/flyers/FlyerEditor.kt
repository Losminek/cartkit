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
internal data class OfferPreview(
    val selection: OfferSelection, val validTo: String, val lists: List<ShoppingList>, val target: Uuid?,
    val name: String, val price: String, val photo: PreparedPhoto?, val ocrFailed: Boolean, val saving: Boolean = false,
    val saveFailed: Boolean = false, val targetsUnavailable: Boolean = false,
) {
    val targetMissing: Boolean get() = !targetsUnavailable && target != null && lists.none { it.id == target }
    fun withTargets(active: List<ShoppingList>?) = copy(lists = active.orEmpty(), targetsUnavailable = active == null)
}

internal fun editPrice(minor: Long, locale: Locale) = String.format(locale, "%d%s%02d", minor / 100,
    DecimalFormatSymbols.getInstance(locale).decimalSeparator, minor % 100)

internal fun manualPrice(value: String): Long? {
    if (!Regex("""[0-9]{1,5}([.,][0-9]{0,2})?""").matches(value)) return null
    val parts = value.replace(',', '.').split('.')
    return parts.first().toLong() * 100 + parts.getOrNull(1).orEmpty().padEnd(2, '0').toLong()
}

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
    val labels = words.filter { PriceText.parse(it.text) == null && !it.text.equals("Kč", true) }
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
    return OcrSuggestion(OcrSuggestion.from(OcrResult(lines, 0)).name, price)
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
    private val savedItem = MutableStateFlow<Pair<Uuid, String>?>(null)
    val added = savedItem.asStateFlow()
    private var engine: OcrPort? = null
    private var preparation: Job? = null
    private var reload: Job? = null
    private var owner: FlyerKey? = null
    private var generation = 0L

    fun consumeMessage() { pendingMessage.value = null }
    fun consumeAdded() { savedItem.value = null }
    fun selectionTooSmall() { pendingMessage.value = R.string.fs_small }

    fun close() {
        clear()
        owner = null
        closeEngine()
    }

    fun stopRecognition() {
        stopPreparation()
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
               locale: Locale, displayedBytes: ByteArray? = null) {
        if (draft.value?.saving == true) return
        clear()
        owner = key
        generation = CardStorage.restoreGeneration
        val port = if (selection.item == null && selection.layer == null) engine ?: model.createOcr(app).also { engine = it } else null
        preparing.value = true
        preparation = scope.launch {
            var prepared: PreparedPhoto? = null
            try {
                val result = withContext(cropWorker) {
                    val meta = requireNotNull(model.cachedMetadata(key))
                    val (lists, target) = model.listTargets(key.chain)
                    var suggestion: OcrSuggestion? = selection.layer
                    val area = selection.area
                    val bytes = area?.let { displayedBytes ?: model.cachedPage(key, requireNotNull(selection.page)) }
                    if (selection.item == null && bytes == null) return@withContext null
                    if (area != null && bytes != null) {
                        ensureActive()
                        val bitmap = decodeCrop(bytes, area)
                        val pixels = try {
                            prepared = PhotoCodec.prepare(bitmap, CardStorage.photoScratch(app), PhotoProfile.ITEM)
                            if (port != null) bitmap.toOcrImage() else null
                        } finally { bitmap.recycle() }
                        ensureActive()
                        if (pixels != null && port != null) {
                            val outcome = try { port.recognize(pixels) }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { OcrOutcome.Failure(OcrFailure.ENGINE) }
                            ensureActive()
                            suggestion = (outcome as? OcrOutcome.Success)?.let { OcrSuggestion.from(it.result) }
                        }
                    }
                    OfferPreview(selection, meta.to, lists, target, selection.item?.name ?: suggestion?.name.orEmpty(),
                        (offerPriceMinor(selection.item?.price) ?: suggestion?.priceMinor)?.let { editPrice(it, locale) }.orEmpty(),
                        prepared, selection.item == null && suggestion?.name.isNullOrEmpty())
                }
                if (result == null) pendingMessage.value = R.string.fs_page_missing
                else { draft.value = result; prepared = null }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { ensureActive(); pendingMessage.value = R.string.fs_crop_failed }
            finally {
                prepared?.discard()
                if (isActive) preparing.value = false
            }
        }
    }

    fun edit(change: (OfferPreview) -> OfferPreview) {
        draft.value?.takeUnless { it.saving }?.let { draft.value = change(it) }
    }

    private suspend fun readTargets() = withContext(Dispatchers.IO) {
        try { model.activeLists() }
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
        if (current.price.isNotEmpty() && price == null) return
        val revision = generation
        val selection = current.selection
        val data = FlyerListDraft(key, if (selection.item == null) ItemSource.FLYER_CROP else ItemSource.FLYER_ITEM,
            selection.page, selection.area, current.name, price, current.validTo,
            productPageMissing = selection.item != null && selection.area != null && current.photo == null)
        val saving = current.copy(saving = true, saveFailed = false)
        draft.value = saving
        scope.launch {
            var retained = false
            try {
                val saved = withContext(Dispatchers.IO) {
                    model.save(app, current.target, data, chainName, fallbackName,
                        current.photo, revision)
                }
                if (draft.value === saving) savedItem.value = saved
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                val activeLists = readTargets()
                if (draft.value === saving) {
                    draft.value = current.withTargets(activeLists).copy(saveFailed = true)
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
