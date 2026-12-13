package cz.cartkit.app.cards

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cz.cartkit.app.appearanceStore
import cz.cartkit.shared.CatalogCandidate
import cz.cartkit.shared.CatalogLinkFailure
import cz.cartkit.shared.CatalogLinkResult
import cz.cartkit.shared.chain.DEFAULT_CUSTOM_STORE_COLOR
import cz.cartkit.shared.CardField
import cz.cartkit.app.R
import cz.cartkit.app.media.PhotoCodec
import cz.cartkit.app.media.PreparedPhoto
import cz.cartkit.app.nav.AppTarget
import cz.cartkit.app.nav.quickCard
import cz.cartkit.shared.card.*
import cz.cartkit.shared.FieldLimits
import cz.cartkit.shared.StaleCardDraft
import cz.cartkit.shared.chain.Chain
import cz.cartkit.shared.model.Card
import cz.cartkit.shared.model.Store

import java.io.File
import java.time.LocalDate
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

internal val dismissedCatalogStoresKey = stringSetPreferencesKey("dismissed_catalog_stores")

enum class Page { GRID, STORES, LINK_STORE, METHOD, FORM, CAMERA, DETAIL }

enum class BarcodeInputMode { AUTO, MANUAL, VERBATIM }

data class Draft(
    val id: Uuid = Uuid.random(), val original: Card? = null, val originalStore: Store? = null,
    val chain: String? = null, val name: String = "", val color: Long = DEFAULT_CUSTOM_STORE_COLOR,
    val number: String = "", val value: String = "", val format: BarcodeFormat = BarcodeFormat.EAN_13,
    val customerNumber: String = "", val encoding: String? = null, val note: String = "", val date: String = "",
    val tile: TileStyle = TileStyle.AUTO, val paths: Map<PhotoSlot,String> = emptyMap(),
    val prepared: Map<PhotoSlot,PreparedPhoto> = emptyMap(),
    val barcodeInputMode: BarcodeInputMode = if (original == null) BarcodeInputMode.AUTO else BarcodeInputMode.VERBATIM,
) {
    internal fun writeFields(card: Card, photos: Map<PhotoSlot, String>) = card.copy(
        customerNumber = customerNumber, note = note.ifBlank { null }, validUntil = date.ifBlank { null },
        tileStyle = tile.name, barcodeEncoding = encoding, frontPhotoPath = photos[PhotoSlot.FRONT],
        backPhotoPath = photos[PhotoSlot.BACK], customImagePath = photos[PhotoSlot.CUSTOM],
    )

    val editingCustomStore get() = original != null && originalStore != null && originalStore.chainId == null
    val autoFormat get() = barcodeInputMode == BarcodeInputMode.AUTO
    val rawBarcodeValue get() = value.ifEmpty { number }
    val effectiveBarcodeValue get() = when (barcodeInputMode) {
        BarcodeInputMode.AUTO -> normalizeBarcodeValue(rawBarcodeValue)
        BarcodeInputMode.MANUAL -> value.ifEmpty { normalizeBarcodeValue(number) }
        BarcodeInputMode.VERBATIM -> rawBarcodeValue
    }
}
data class CardFieldError(val field: CardField, val message: Int)

data class CardsState(
    val rows: List<StoreCard> = emptyList(), val page: Page = Page.GRID,
    val favoriteChains: Set<String> = emptySet(),
    val claimedChains: Set<String> = emptySet(),
    val candidates: List<CatalogCandidate> = emptyList(),
    val dismissedCatalogStores: Set<String>? = null,
    val openings: Map<String, Long> = emptyMap(), val undoId: Uuid? = null,
    val selected: Uuid? = null, val draft: Draft? = null, val error: Int? = null,
    val invalidCode: BarcodeError? = null, val fieldError: CardFieldError? = null, val validationAttempt: Long = 0,
    val busy: Boolean = false,
    val cameraSlot: PhotoSlot? = null, val choices: List<Scan> = emptyList(),
    val resolvingTarget: Boolean = false,
) {
    val offeredCandidates get() = dismissedCatalogStores?.let { dismissed ->
        candidates.filterNot { it.store.id.toString() in dismissed }
    }.orEmpty()
}

internal data class CardMedia(val files: PhotoFiles, val logos: CardLogos)

internal data class BarcodeInput(val format: String, val value: String, val encoding: String?) {
    constructor(card: Card) : this(card.barcodeFormat, card.barcodeValue, card.barcodeEncoding)

    fun render(): RenderedBarcode {
        val type = BarcodeFormat.entries.find { it.name == format }
        val square = type == BarcodeFormat.AZTEC || type == BarcodeFormat.QR_CODE || type == BarcodeFormat.DATA_MATRIX
        val image = generateBarcode(type, value, encoding, 720, if (square) 720 else 240)
        return RenderedBarcode(this, (image as? BarcodeImage.Ready)?.matrix?.toBitmap())
    }
}

internal data class RenderedBarcode(val input: BarcodeInput, val bitmap: Bitmap?)

class CardsViewModel internal constructor(private val app: Application, changes: Flow<Long>?) : AndroidViewModel(app) {
    constructor(app: Application) : this(app, CardStorage.version)
    private val repo by lazy { CardStorage.repository(app) }
    private val files by lazy { PhotoFiles(CardStorage.mediaRoot(app)) }
    private val mutableMedia = MutableStateFlow<CardMedia?>(null)
    internal val media = mutableMedia.asStateFlow()
    private val scanner: BarcodeScanner by lazy { NativeScanner() }
    private val mutable = MutableStateFlow(CardsState())
    val state = mutable.asStateFlow()
    internal val detailBarcode by lazy {
        state.map { current ->
            if (current.page == Page.DETAIL) current.rows.find { it.card.id == current.selected }?.let { BarcodeInput(it.card) }
            else null
        }.distinctUntilChanged().map { it?.render() }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    }
    private var deletion: cz.cartkit.shared.CardDeletion? = null
    private var deletionGeneration = 0L
    private var pendingTarget: (() -> Unit)? = null
    private data class Capture(val file: File, val slot: PhotoSlot, val draftId: Uuid)
    private var pendingCapture: Capture? = null

    init {
        if (changes != null) {
            observeStorage(changes)
            viewModelScope.launch {
                try {
                    app.appearanceStore.data.map { it[dismissedCatalogStoresKey].orEmpty() }
                        .distinctUntilChanged().collect { ids -> mutable.update { it.copy(dismissedCatalogStores = ids) } }
                } catch (_: java.io.IOException) { mutable.update { it.copy(error = R.string.card_failed) } }
            }
        }
    }

    private data class WalletRows(
        val cards: List<StoreCard>, val openings: Map<String, Long>, val stores: List<Store>,
        val candidates: List<CatalogCandidate>,
    )

    private fun observeStorage(changes: Flow<Long>) {
        viewModelScope.launch {
            changes.collect {
                try {
                    val cleanupFailed = if (mutableMedia.value == null) {
                        val (media, failed) = io {
                            val media = CardMedia(files, CardStorage.logos(app))
                            CardStorage.photoScratch(app)
                            media to runCatching { cleanPhotos() }.isFailure
                        }
                        mutableMedia.value = media
                        failed
                    } else false
                    val (latest, openings, stores, candidates) = io {
                        WalletRows(rows(), repo.usageCounts(), repo.stores(), repo.catalogCandidates())
                    }
                    val favorites = stores.filter { it.favorite }.mapNotNull { it.chainId }.toSet()
                    val claimed = stores.mapNotNullTo(mutableSetOf()) { it.chainId }
                    mutable.update { state ->
                        val wallet = state.copy(rows = latest, openings = openings, favoriteChains = favorites,
                            claimedChains = claimed, candidates = candidates, error = if (cleanupFailed) R.string.photo_cleanup else state.error)
                        if (state.page == Page.DETAIL && latest.none { it.card.id == state.selected })
                            wallet.copy(page = Page.GRID, selected = null)
                        else wallet
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { mutable.update { it.copy(error = R.string.card_failed) } }
            }
        }
    }

    private suspend fun <T> io(block: () -> T) = withContext(Dispatchers.IO) { synchronized(CardStorage) { block() } }
    private fun rows() = repo.activeStoreCards()
    private fun cleanPhotos() {
        val keep = repo.cards().flatMap { listOfNotNull(it.frontPhotoPath, it.backPhotoPath, it.customImagePath) }
        files.collect(PhotoGroup.CARD, keep.toSet() + CardStorage.retainedPhotoPaths())
    }

    private fun action(external: Boolean = false, block: suspend () -> Unit) {
        if (state.value.busy) return
        mutable.update {
            if (external) it.copy(busy = true, resolvingTarget = true)
            else it.copy(busy = true, error = null, invalidCode = null, fieldError = null)
        }
        viewModelScope.launch {
            try { block() }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { mutable.update { it.copy(error = R.string.card_failed) } }
            finally {
                mutable.update { it.copy(busy = false, resolvingTarget = false) }
                val next = pendingTarget
                pendingTarget = null
                if (isActive) {
                    next?.invoke()
                    if (!state.value.busy) drainPendingCapture()
                }
            }
        }
    }

    fun begin() {
        val current = state.value
        if (current.busy && !current.resolvingTarget) return
        current.draft?.prepared?.values?.forEach { it.discard() }
        mutable.update { it.copy(page = Page.STORES, draft = Draft(), error = null) }
    }
    fun choose(chain: Chain?, customName: String = "") = action {
        val existing = chain?.let { c -> io { repo.stores().firstOrNull { it.chainId == c.id } } }
        mutable.update { it.copy(page = Page.METHOD, draft = Draft(originalStore = existing, chain = chain?.id,
            name = existing?.name ?: chain?.name ?: customName, color = existing?.colorArgb ?: chain?.color ?: DEFAULT_CUSTOM_STORE_COLOR)) }
    }
    fun pickCatalogStore() { mutable.update { it.copy(page = Page.LINK_STORE) } }

    fun selectCatalogStore(chain: Chain) {
        mutable.update { state -> state.copy(page = Page.FORM, draft = state.draft?.copy(chain = chain.id), error = null) }
    }

    fun dismissCatalog(offered: List<CatalogCandidate>) = action {
        val ids = offered.map { it.store.id.toString() }
        app.appearanceStore.edit { it[dismissedCatalogStoresKey] = it[dismissedCatalogStoresKey].orEmpty() + ids }
    }

    fun linkCatalog(selected: List<CatalogCandidate>) = action {
        val error = io {
            val current = repo.catalogCandidates().associateBy { it.store.id }
            var message: Int? = null
            var changed = false
            try {
                for ((store, chain) in selected) {
                    val candidate = current[store.id]
                    if (candidate == null || candidate.chain.id != chain.id || candidate.store.name != store.name) {
                        message = R.string.catalog_offer_changed
                        continue
                    }
                    val result = repo.linkStoreToChain(store.id, chain.id)
                    if (result == CatalogLinkResult.LINKED) changed = true else message = linkError(result)
                }
            } finally {
                if (changed) CardStorage.changed()
            }
            message
        }
        mutable.update { it.copy(error = error) }
    }

    private fun linkError(result: CatalogLinkResult): Int = when (result) {
        CatalogLinkResult.VERSION_LIMIT -> R.string.catalog_version_limit
        CatalogLinkResult.CHAIN_TAKEN -> R.string.catalog_chain_taken
        else -> R.string.catalog_offer_changed
    }

    fun form() { mutable.update { it.copy(page = Page.FORM, choices = emptyList()) } }
    fun camera(slot: PhotoSlot?) { mutable.update { it.copy(page = Page.CAMERA, cameraSlot = slot, error = null) } }
    fun field(change: (Draft) -> Draft) {
        mutable.update { state ->
            val draft = state.draft?.let { previous ->
                val next = change(previous)
                if (next.autoFormat && next.rawBarcodeValue != previous.rawBarcodeValue) {
                    next.copy(format = inferBarcodeFormat(next.rawBarcodeValue) ?: next.format)
                } else next
            }
            state.copy(draft = draft, invalidCode = null, fieldError = null, error = null)
        }
    }

    fun chooseFormat(format: BarcodeFormat) = field { draft ->
        // An explicit value keeps its exact text. Grouping is stripped only when the text would not encode
        // as is: invalid for the chosen format, or a non-ASCII separator (NBSP) that 1D generators reject.
        // 2D formats encode such text, so it stays.
        val matrix = format in setOf(BarcodeFormat.QR_CODE, BarcodeFormat.AZTEC, BarcodeFormat.DATA_MATRIX,
            BarcodeFormat.PDF_417, BarcodeFormat.MAXICODE)
        if (draft.autoFormat) draft.copy(format = format, barcodeInputMode = BarcodeInputMode.MANUAL,
            value = normalizeBarcodeValue(draft.value).takeIf {
                (validateBarcode(format, draft.value) != null || (!matrix && draft.value.any { c -> c > '~' })) &&
                    validateBarcode(format, it) == null
            } ?: draft.value, encoding = null)
        else draft.copy(format = format, encoding = null)
    }

    fun back() {
        val current = state.value
        if (current.busy) return
        if (current.choices.isNotEmpty()) { mutable.update { it.copy(choices = emptyList()) }; return }
        if (current.page == Page.CAMERA || current.page == Page.LINK_STORE) { form(); return }
        current.draft?.prepared?.values?.forEach { it.discard() }
        mutable.update { it.copy(page = if (current.page == Page.FORM && current.draft?.original != null) Page.DETAIL else Page.GRID,
            draft = null, error = null, invalidCode = null, fieldError = null) }
    }

    /** Caller holds CardStorage from target lookup through publication. */
    private fun openActive(id: Uuid): List<StoreCard> {
        repo.markCardUsed(id, allowReadAtSyncLimit = true)
        CardStorage.changed()
        return rows()
    }

    fun open(id: Uuid) = action {
        val refreshed = io { openActive(id) }
        mutable.update { it.copy(rows = refreshed, selected = id, page = Page.DETAIL) }
    }

    private fun leaveForExternal() {
        pendingCapture?.file?.delete()
        pendingCapture = null
        state.value.draft?.prepared?.values?.forEach { it.discard() }
        mutable.update { it.copy(draft = null, choices = emptyList(), cameraSlot = null,
            error = null, invalidCode = null, fieldError = null, selected = null, page = Page.GRID) }
    }

    internal fun requestTarget(target: AppTarget.CardTarget, showCards: () -> Unit) {
        if (target == AppTarget.AddCard && state.value.draft != null) return
        if (state.value.busy) {
            pendingTarget = { requestTarget(target, showCards) }
            return
        }
        if (target == AppTarget.AddCard) {
            leaveForExternal()
            begin()
            showCards()
            return
        }
        action(external = true) {
            val opened = io {
                val id = when (target) {
                    is AppTarget.Card -> target.id?.takeIf { id -> repo.cards().any { it.id == id } }
                    AppTarget.QuickCard -> quickCard(repo.cards())
                    AppTarget.AddCard -> null
                }
                id?.let { it to openActive(it) }
            }
            if (opened != null) {
                leaveForExternal()
                mutable.update { it.copy(selected = opened.first, rows = opened.second, page = Page.DETAIL) }
            } else if (state.value.draft == null) {
                leaveForExternal()
            } else return@action
            showCards()
        }
    }
    fun favorite(id: Uuid) = action {
        val refreshed = io { repo.toggleFavorite(id); CardStorage.changed(); rows() }
        mutable.update { it.copy(rows = refreshed) }
    }
    fun move(id: Uuid, offset: Int) = action {
        val refreshed = io { repo.moveCard(id, offset); CardStorage.changed(); rows() }
        mutable.update { it.copy(rows = refreshed) }
    }
    fun edit(row: StoreCard) {
        if (state.value.busy) return
        val (card, store) = row
        val paths = buildMap {
            card.frontPhotoPath?.let { put(PhotoSlot.FRONT, it) }
            card.backPhotoPath?.let { put(PhotoSlot.BACK, it) }
            card.customImagePath?.let { put(PhotoSlot.CUSTOM, it) }
        }
        // A saved code that differs from the number stays an explicit, visible value. Guessing that it was
        // derived from a grouped number could silently rewrite an imported card's separate code.
        val draft = Draft(
            id = card.id, original = card, originalStore = store, chain = store.chainId,
            name = store.name, color = store.colorArgb, number = card.number, customerNumber = card.customerNumber.orEmpty(),
            value = card.barcodeValue.takeUnless { it == card.number }.orEmpty(),
            format = BarcodeFormat.entries.find { it.name == card.barcodeFormat } ?: BarcodeFormat.NONE,
            encoding = card.barcodeEncoding, note = card.note.orEmpty(), date = card.validUntil.orEmpty(),
            tile = TileStyle.entries.find { it.name == card.tileStyle } ?: TileStyle.AUTO, paths = paths,
        )
        mutable.update { it.copy(page = Page.FORM, draft = draft, error = null, invalidCode = null, fieldError = null) }
    }

    fun save() = action {
        val draft = requireNotNull(state.value.draft)
        val oversized = if (draft.name.length > FieldLimits.NAME) CardField.NAME else
            FieldLimits.oversizedCardField(draft.number, draft.value, draft.note, draft.encoding, draft.date)
        val issue = when {
            oversized != null -> CardFieldError(oversized, R.string.card_field_limit)
            !FieldLimits.validCustomerNumber(draft.customerNumber) ->
                CardFieldError(CardField.CUSTOMER_NUMBER, R.string.customer_number_invalid)
            draft.name.isBlank() -> CardFieldError(CardField.NAME, R.string.card_required)
            draft.number.isBlank() -> CardFieldError(CardField.NUMBER, R.string.card_required)
            draft.date.isNotBlank() && runCatching { LocalDate.parse(draft.date).toString() }.getOrNull() != draft.date ->
                CardFieldError(CardField.DATE, R.string.card_date_invalid)
            else -> null
        }
        if (issue != null) {
            mutable.update { it.copy(fieldError = issue, validationAttempt = it.validationAttempt + 1) }
            return@action
        }
        val value = draft.effectiveBarcodeValue
        val error = io { barcodeEditError(draft.original, draft.format, value, draft.encoding) }
        if (error != null) {
            mutable.update { it.copy(invalidCode = error, validationAttempt = it.validationAttempt + 1) }
            return@action
        }
        val cleanupFailed = try {
            io {
                writeDraft(draft, value)
                draft.prepared.values.forEach { it.discard() }
                CardStorage.changed()
                runCatching { cleanPhotos() }.isFailure
            }
        } catch (failure: CatalogLinkFailure) {
            mutable.update { it.copy(error = linkError(failure.result)) }
            return@action
        } catch (_: StaleCardDraft) {
            val refreshed = io {
                draft.prepared.values.forEach { it.discard() }
                rows()
            }
            val selected = refreshed.firstOrNull { it.card.id == draft.id }?.card?.id
            mutable.update { it.copy(rows = refreshed, selected = selected, draft = null,
                page = if (selected == null) Page.GRID else Page.DETAIL, error = R.string.card_draft_conflict) }
            return@action
        }
        val refreshed = io { rows() }
        mutable.update { it.copy(rows = refreshed, page = if (draft.original == null) Page.GRID else Page.DETAIL,
            draft = null, selected = draft.id, error = if (cleanupFailed) R.string.photo_cleanup else null) }
    }

    private fun writeDraft(draft: Draft, value: String) {
        try {
            val paths = draft.paths.toMutableMap()
            draft.prepared.forEach { (slot, photo) ->
                paths[slot] = files.publish(PhotoGroup.CARD, draft.id, slot, photo.image, photo.thumb)
            }
            repo.saveCard(draft.id, draft.original, draft.originalStore?.id, draft.chain, draft.name.trim(),
                draft.color, draft.number, draft.format.name, value, draft.originalStore) { card ->
                draft.writeFields(card, paths)
            }
        } catch (failure: Exception) {
            try { cleanPhotos() } catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    fun delete(id: Uuid) = action {
        val (refreshed, undoId, cleanupFailed) = io {
            val deleted = repo.deleteCardForUndo(id)
            deletion = deleted
            deletionGeneration = CardStorage.restoreGeneration
            if (deleted == null) CardStorage.releaseUndoPhotos(this)
            else CardStorage.retainUndoPhotos(this, with(deleted.card) { listOfNotNull(frontPhotoPath, backPhotoPath, customImagePath) })
            val cleanupFailed = deleted == null && runCatching { cleanPhotos() }.isFailure
            CardStorage.changed()
            Triple(rows(), deleted?.card?.id, cleanupFailed)
        }
        mutable.update { it.copy(rows = refreshed, selected = null, page = Page.GRID, undoId = undoId,
            error = if (cleanupFailed) R.string.photo_cleanup else null) }
    }

    fun finishDeletion(id: Uuid, undo: Boolean) {
        viewModelScope.launch {
            try {
                io {
                    val deleted = deletion?.takeIf { it.card.id == id } ?: return@io
                    try {
                        if (undo) {
                            if (deletionGeneration != CardStorage.restoreGeneration) throw StaleCardDraft()
                            repo.undoCardDeletion(deleted)
                            CardStorage.changed()
                        }
                    } finally {
                        CardStorage.releaseUndoPhotos(this@CardsViewModel)
                        deletion = null
                        cleanPhotos()
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { mutable.update { it.copy(error = R.string.card_failed) } }
            finally { mutable.update { if (it.undoId == id) it.copy(undoId = null) else it } }
        }
    }

    fun removePhoto(slot: PhotoSlot) {
        state.value.draft?.prepared?.get(slot)?.discard()
        field { d -> d.copy(paths = d.paths - slot, prepared = d.prepared - slot) }
    }
    fun photo(uri: Uri, slot: PhotoSlot) = prepare(slot) { ImageDecoder.createSource(app.contentResolver, uri) }
    private fun drainPendingCapture() {
        val capture = pendingCapture ?: return
        pendingCapture = null
        if (capture.draftId == state.value.draft?.id) captured(capture.file, capture.slot)
        else capture.file.delete()
    }

    fun captured(file: File, slot: PhotoSlot) {
        val current = state.value
        if (current.resolvingTarget && current.page == Page.CAMERA && current.draft != null) {
            pendingCapture?.file?.delete()
            pendingCapture = Capture(file, slot, current.draft.id)
            return
        }
        if (current.busy || current.page != Page.CAMERA || current.draft == null) {
            file.delete()
            return
        }
        prepare(slot, file) { ImageDecoder.createSource(file) }
    }
    private fun prepare(slot: PhotoSlot, temporary: File? = null, source: () -> ImageDecoder.Source) = action {
        form()
        val photo = io {
            try { PhotoCodec.prepare(source(), CardStorage.photoScratch(app)) } finally { temporary?.delete() }
        }
        val d = state.value.draft
        if (d == null) photo.discard() else {
            d.prepared[slot]?.discard()
            field { it.copy(prepared = it.prepared + (slot to photo)) }
        }
    }

    fun scanImage(uri: Uri) = action {
        form()
        val read = io {
            val bitmap = PhotoCodec.read(ImageDecoder.createSource(app.contentResolver, uri), 3200)
            try { scanner.scan(bitmap) } finally { bitmap.recycle() }
        }
        scanned(read)
    }
    fun scanned(found: List<Scan>) {
        if (state.value.draft == null) return
        form()
        when (found.size) {
            0 -> mutable.update { it.copy(error = R.string.card_no_code) }
            1 -> select(found.single())
            else -> mutable.update { it.copy(choices = found) }
        }
    }
    fun select(scan: Scan) {
        val format = scan.format
        mutable.update { state ->
            state.copy(page = Page.FORM, choices = emptyList(),
                draft = state.draft?.copy(number = scan.value, value = "", format = format ?: BarcodeFormat.NONE,
                    encoding = scan.encoding, barcodeInputMode = BarcodeInputMode.VERBATIM),
                fieldError = null, invalidCode = format?.let { validateBarcode(it, scan.value) },
                error = if (format == null) R.string.card_number_only_scan else null)
        }
    }
    override fun onCleared() {
        CardStorage.releaseUndoPhotos(this)
        pendingCapture?.file?.delete()
        state.value.draft?.prepared?.values?.forEach { it.discard() }
        super.onCleared()
    }
}
