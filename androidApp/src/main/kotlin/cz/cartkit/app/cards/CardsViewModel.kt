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
import cz.cartkit.app.media.THUMB_EDGE
import cz.cartkit.app.nav.AppTarget
import cz.cartkit.app.nav.quickCard
import cz.cartkit.shared.card.*
import cz.cartkit.shared.FieldLimits
import cz.cartkit.app.ui.components.UndoOffer
import cz.cartkit.app.ui.components.UndoVisits
import cz.cartkit.shared.CardDeletion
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.getAndUpdate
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
        customerNumber = customerNumber, note = note.ifBlank { null }, validUntil = date.ifEmpty { null },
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
    val openings: Map<String, Long> = emptyMap(), val undo: UndoOffer<CardDeletion>? = null,
    val selected: Uuid? = null, val draft: Draft? = null, val error: Int? = null,
    val invalidCode: BarcodeError? = null, val fieldError: CardFieldError? = null, val validationAttempt: Long = 0,
    val busy: Boolean = false,
    val cameraSlot: PhotoSlot? = null, val choices: List<Scan> = emptyList(),
    val resolvingTarget: Boolean = false,
    val previousUse: Long? = null,
    val restoreGeneration: Long = CardStorage.restoreGeneration,
    /** The draft as it was before the first change. */
    val initial: Draft? = null,
    /** A changed draft in the store. It can belong to this editor. */
    val storedDraft: Draft? = null,
    /** Names [storedDraft] in a decision made on the screen that shows it. */
    val storedLineage: Long = 0,
    val resuming: Boolean = false,
    val confirmDiscard: Boolean = false,
) {
    internal val unsaved get() = draft != null && initial != null && !draft.sameContent(initial)
    val offeredDraft get() = storedDraft.takeIf { draft == null && !resuming }
    internal fun toSaved(): SavedDraft? {
        val place = when (page) {
            Page.METHOD -> Page.METHOD
            Page.FORM, Page.CAMERA, Page.LINK_STORE -> Page.FORM
            else -> return null
        }
        return SavedDraft(draft ?: return null, initial ?: return null, place)
    }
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
    /** Deletions that came during another action. They have no confirmation, so none may get lost. */
    private val deletions = ArrayDeque<Pair<Uuid, Int>>()
    internal val undoVisits = UndoVisits()
    /** Keeps deletions and their undo in the order of the taps. */
    private val deletionOrder = Dispatchers.IO.limitedParallelism(1)
    private suspend fun <T> inOrder(block: () -> T) = withContext(deletionOrder) { synchronized(CardStorage) { block() } }
    private var pendingTarget: (() -> Unit)? = null
    private data class Capture(val file: File, val slot: PhotoSlot, val draftId: Uuid)
    private var pendingCapture: Capture? = null
    /** Every edit of a card has the same ID, so only [lineage] tells a waiting photo that its edit was discarded. */
    private data class Pick(val uri: Uri, val slot: PhotoSlot?, val draftId: Uuid, val lineage: Long?)
    private var pendingPick: Pick? = null
    /** Standalone models without storage keep the draft in memory only. */
    private val drafts = if (changes == null) null else CardStorage.drafts(app)
    private var afterDiscard: (() -> Unit)? = null
    /** Counts drafts started by the user, so an older queued request cannot take them over. */
    private var starts = 0L
    private var resumingId: Uuid? = null
    /** Continuing a draft changes its lineage, and a detached one gets a new ID. A result requested before that still belongs to it. */
    private data class Resumed(val from: Uuid, val to: Uuid, val over: Long, val lineage: Long)
    private var resumed: Resumed? = null
    internal val openDraftId get() = state.value.draft?.id ?: resumingId

    init {
        drafts?.let { store ->
            viewModelScope.launch {
                withContext(Dispatchers.IO) { store.load() }
                store.stored.collect { (saved, lineage) ->
                    mutable.update { it.copy(storedDraft = saved?.takeIf(SavedDraft::changed)?.draft, storedLineage = lineage) }
                }
            }
            viewModelScope.launch {
                state.map { it.toSaved() }.distinctUntilChanged().collect { it?.let { saved -> store.publish(this@CardsViewModel, saved) } }
            }
            viewModelScope.launch {
                combine(store.owner, state.map { it.busy }.distinctUntilChanged()) { _, _ -> }.collect { closeDisplaced() }
            }
        }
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
        val candidates: List<CatalogCandidate>, val generation: Long,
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
                    val (latest, openings, stores, candidates, generation) = io {
                        WalletRows(rows(), repo.usageCounts(), repo.stores(), repo.catalogCandidates(), CardStorage.restoreGeneration)
                    }
                    val favorites = stores.filter { it.favorite }.mapNotNull { it.chainId }.toSet()
                    val claimed = stores.mapNotNullTo(mutableSetOf()) { it.chainId }
                    mutable.update { state ->
                        val wallet = state.copy(rows = latest, restoreGeneration = generation, openings = openings, favoriteChains = favorites,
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
                if (isActive && deletions.isNotEmpty()) deleteWaiting()
                else if (isActive) {
                    val next = pendingTarget
                    pendingTarget = null
                    next?.invoke()
                    if (!state.value.busy) drainPendingCapture()
                    if (!state.value.busy) drainPendingPick()
                }
            }
        }
    }

    /** Another activity continued or replaced the draft. Its older copy here must not stay editable. */
    private fun closeDisplaced() {
        val current = state.value
        if (current.busy || current.draft == null || !displaced) return
        dismissQuestion()
        mutable.update { it.copy(page = Page.GRID, selected = null, draft = null, initial = null, cameraSlot = null,
            choices = emptyList(), error = null, invalidCode = null, fieldError = null) }
        drafts?.leave(this)
    }
    private val displaced get() = drafts != null && drafts.owner.value !== this

    private fun ask(next: () -> Unit) {
        afterDiscard = next
        mutable.update { it.copy(confirmDiscard = true) }
    }
    /**
     * Starting another draft also replaces the stored one, even when no editor shows it. [take] gets the draft that the
     * user decided about. If another activity has saved or replaced it since, [request] is decided again.
     */
    private fun replacingDraft(request: () -> Unit, take: (Long) -> Boolean) {
        if (drafts?.loaded == false) return whenReady(request)
        val current = state.value
        val stored = drafts?.stored?.value
        val over = stored?.lineage ?: 0
        val atRisk = if (current.draft != null && !displaced) current.unsaved else stored?.saved?.changed == true
        fun next() { if (!take(over)) whenReady(request) }
        if (atRisk) ask(::next) else next()
    }
    /** Repeats [request] after the first read of the stored draft and after a save in another activity. */
    private fun whenReady(request: () -> Unit) {
        val store = drafts ?: return
        if (state.value.busy) {
            pendingTarget = request
            return
        }
        action {
            withContext(Dispatchers.IO) { store.load() }
            store.awaitSave()
            if (pendingTarget == null) pendingTarget = request
        }
    }
    fun dismissQuestion() {
        afterDiscard = null
        mutable.update { it.copy(confirmDiscard = false) }
    }
    fun keepEditing() {
        dismissQuestion()
        if (state.value.draft == null) continueDraft()
    }
    fun discardChanges() {
        val next = afterDiscard
        dismissQuestion()
        next?.invoke()
    }

    /** The draft store removes files after its next write, so the file never refers to a deleted photo. */
    private fun discardPhotos(draft: Draft?) {
        if (drafts == null) draft?.prepared?.values?.forEach { it.discard() }
    }

    fun begin() {
        val current = state.value
        if (current.busy && !current.resolvingTarget) return
        replacingDraft(::begin) { over -> startNew(over, asked = true) }
    }
    private fun startNew(over: Long, asked: Boolean): Boolean {
        // A state change publishes the draft at once, so it has to belong to this editor before it.
        if (drafts?.start(this, over, asked = asked) == false) return false
        starts++
        resumed = null
        discardPhotos(state.value.draft)
        val draft = Draft()
        mutable.update { it.copy(page = Page.STORES, draft = draft, initial = draft, error = null) }
        return true
    }
    fun choose(chain: Chain?, customName: String = "") = action {
        val existing = chain?.let { c -> io { repo.stores().firstOrNull { it.chainId == c.id } } }
        val draft = Draft(originalStore = existing, chain = chain?.id,
            name = existing?.name ?: chain?.name ?: customName, color = existing?.colorArgb ?: chain?.color ?: DEFAULT_CUSTOM_STORE_COLOR)
        show(draft, draft, Page.METHOD) { drafts?.publish(this, it) }
    }
    /** Shows a draft this editor did not have before, unless the store refuses to [take] it. */
    private fun show(draft: Draft, initial: Draft, page: Page, cameraSlot: PhotoSlot? = null, error: Int? = null,
                     take: (SavedDraft) -> Boolean?): Boolean {
        fun next(current: CardsState) = current.copy(page = page, draft = draft, initial = initial, cameraSlot = cameraSlot,
            choices = emptyList(), error = error, invalidCode = null, fieldError = null)
        val saved = next(state.value).toSaved()
        if (saved != null && take(saved) == false) return false
        mutable.update(::next)
        return true
    }

    fun continueDraft() = action { reopen() }
    /** [offered] is the [CardsState.storedLineage] of the offer on the screen. A newer draft may already be stored. */
    fun discardStoredDraft(offered: Long) {
        if (state.value.busy || drafts == null || drafts.drop(offered)) return
        // Another activity is saving the card. The offer is removed only if that fails and the draft is still the same.
        action {
            drafts.awaitSave()
            drafts.drop(offered)
        }
    }
    /** Returns to the editor that was open when the process ended. */
    internal fun resume(id: Uuid) {
        if (state.value.busy || state.value.draft != null) return
        resumingId = id
        mutable.update { it.copy(resuming = true) }
        action {
            try { reopen(id) } finally {
                resumingId = null
                mutable.update { it.copy(resuming = false) }
            }
        }
    }
    internal fun flushDraft() {
        state.value.toSaved()?.let { drafts?.publish(this, it) }
        drafts?.hurry()
    }

    private data class Reattached(val draft: Draft, val initial: Draft, val notice: Int?)

    /** Rows may have changed since the draft was written, in this process or another one. */
    private suspend fun reattach(saved: SavedDraft): Reattached? {
        val (cards, stores) = io { repo.cards() to repo.stores() }
        // The card was saved, but the process ended before the draft was removed.
        if (saved.card == null && cards.any { it.id == saved.draft.id }) return null
        val store = stores.find { it.id == saved.store?.id }
        val sameStore = store?.let(::RowVersion) == saved.store
        val card = cards.find { RowVersion(it) == saved.card }?.takeIf { sameStore }
        val detached = saved.card != null && card == null
        val relinked = saved.draft.chain != saved.initial.chain
        val touchedStore = relinked || saved.draft.name != saved.initial.name || saved.draft.color != saved.initial.color
        val intact = withContext(Dispatchers.IO) { saved.draft.prepared.filterValues(::readable) }
        var draft = saved.draft.copy(original = card, prepared = intact)
        draft = when {
            sameStore && !(detached && touchedStore) -> draft.copy(originalStore = store)
            // Saving finds a custom store by name again. Keeping its current fields prevents a draft from recoloring
            // a store that changed in the meantime.
            store != null && (!touchedStore || (!sameStore && !relinked && searchKey(draft.name.trim()) == searchKey(store.name.trim()))) ->
                draft.copy(originalStore = store, name = store.name, color = store.colorArgb, chain = store.chainId)
            else -> draft.copy(originalStore = null)
        }
        if (saved.store != null && !sameStore && draft.originalStore == null && draft.chain == null) {
            // The store of the draft is gone or differs. Saving would use another one of the same name, and nobody agreed
            // to recolor that one.
            val withCard = cards.mapTo(mutableSetOf()) { it.storeId }
            val other = stores.find { it.chainId == null && it.id !in withCard && searchKey(it.name.trim()) == searchKey(draft.name.trim()) }
            if (other != null) draft = draft.copy(originalStore = other, name = other.name, color = other.colorArgb)
        }
        if (detached) draft = draft.copy(id = Uuid.random(), paths = emptyMap())
        val lost = intact.size < saved.draft.prepared.size
        val notice = when {
            detached && lost -> R.string.card_draft_detached_photo
            detached -> R.string.card_draft_detached
            lost -> R.string.card_draft_photo_missing
            else -> null
        }
        return Reattached(draft, if (detached) Draft(date = saved.initial.date) else saved.initial, notice)
    }

    private fun readable(photo: PreparedPhoto) = listOf(photo.image, photo.thumb).all { file ->
        try {
            PhotoCodec.read(ImageDecoder.createSource(file), THUMB_EDGE).recycle()
            true
        } catch (_: java.io.IOException) { false } catch (_: IllegalArgumentException) { false }
    }

    /** The only way back to a stored draft. False means that none was shown. */
    private suspend fun reopen(expected: Uuid? = null): Boolean {
        val store = drafts ?: return false
        while (true) {
            store.awaitSave()
            val (found, lineage) = withContext(Dispatchers.IO) {
                store.load()
                store.stored.value
            }
            val saved = found ?: return false
            if (expected != null && saved.draft.id != expected) return false
            val attached = reattach(saved)
            if (state.value.draft != null) return false
            if (store.saved != saved) continue
            if (attached == null) {
                if (!store.drop(lineage)) continue
                return false
            }
            if (!show(attached.draft, attached.initial, saved.page, error = attached.notice) { store.adopt(this, it, saved) }) continue
            resumed = Resumed(saved.draft.id, attached.draft.id, lineage, store.stored.value.lineage)
            mutable.update { it.copy(selected = attached.draft.original?.id) }
            return true
        }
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
        if (current.unsaved) ask(::leaveEditor) else leaveEditor()
    }
    private fun leaveEditor() {
        val current = state.value
        if (current.busy) return
        discardPhotos(current.draft)
        mutable.update { it.copy(page = if (current.page == Page.FORM && current.draft?.original != null) Page.DETAIL else Page.GRID,
            draft = null, initial = null, error = null, invalidCode = null, fieldError = null) }
        if (current.draft != null) drafts?.finish(this)
    }

    private data class OpenedCard(val id: Uuid, val previousUse: Long?, val rows: List<StoreCard>) {
        fun detailState(current: CardsState) = current.copy(rows = rows, selected = id, previousUse = previousUse, page = Page.DETAIL,
            draft = null, initial = null, cameraSlot = null, choices = emptyList())
    }

    /** A changed draft may be left for a card only after the user agrees, and is removed only once the card is open. */
    private fun leavingDraft(next: () -> Unit) {
        val current = state.value
        if (current.busy) return
        if (current.unsaved) ask(next) else next()
    }
    private fun enter(detail: CardsState) {
        val left = state.value.draft
        mutable.value = detail
        if (left != null) {
            discardPhotos(left)
            drafts?.finish(this)
        }
    }

    private fun recordUse(id: Uuid) {
        repo.markCardUsed(id)
        CardStorage.changed()
    }

    /** Unconditional opens select the card and record its use under the same storage lock. */
    private fun openActive(card: Card): OpenedCard {
        recordUse(card.id)
        return OpenedCard(card.id, card.lastUsedAt, rows())
    }

    fun open(id: Uuid, onOpened: () -> Unit = {}) = leavingDraft { action {
        val opened = io { openActive(repo.cards().first { it.id == id }) }
        enter(opened.detailState(state.value))
        onOpened()
    } }

    internal fun openIfCurrent(id: Uuid, isCurrent: (CardsState) -> Boolean, onOpened: () -> Unit) =
        leavingDraft { openAccepted(id, isCurrent, onOpened) }

    private fun openAccepted(id: Uuid, isCurrent: (CardsState) -> Boolean, onOpened: () -> Unit) = action {
        val generation = CardStorage.restoreGeneration
        val candidate = readOpenCandidate(id)
        val detail = candidate.detailState(state.value)
        if (generation != CardStorage.restoreGeneration || !isCurrent(detail)) return@action
        // Accept on Main without suspending between selection and navigation.
        enter(detail)
        onOpened()
        io {
            if (generation == CardStorage.restoreGeneration) recordUse(id)
        }
    }

    private suspend fun readOpenCandidate(id: Uuid): OpenedCard {
        while (true) {
            val (version, candidate) = io {
                val active = rows()
                val card = active.first { it.card.id == id }.card
                CardStorage.version.value to OpenedCard(id, card.lastUsedAt, active)
            }
            // A deletion or another change may have reached Main before this read returned.
            if (version == CardStorage.version.value) return candidate
        }
    }

    /** An external open never asks. A changed draft stays in the store and the wallet offers it (D59). */
    private fun leaveForExternal() {
        pendingCapture?.file?.delete()
        pendingCapture = null
        dismissQuestion()
        val current = state.value
        val kept = drafts != null && current.unsaved
        // A picked photo waits with its draft, also when an earlier external card has already sent that draft to the store.
        val waiting = if (current.draft == null) drafts?.saved?.draft?.id else current.draft.id.takeIf { kept }
        pendingPick = pendingPick?.afterResume()?.takeIf { it.draftId == waiting && it.lineage == draftLineage }
        current.toSaved()?.let { drafts?.publish(this, it) }
        mutable.update { it.copy(draft = null, initial = null, choices = emptyList(), cameraSlot = null,
            error = null, invalidCode = null, fieldError = null, selected = null, page = Page.GRID) }
        if (current.draft == null) return
        if (kept) drafts.leave(this)
        else {
            discardPhotos(current.draft)
            drafts?.finish(this)
        }
    }

    internal fun requestTarget(target: AppTarget.CardTarget, showCards: () -> Unit) = requestTarget(target, starts, showCards)

    private fun requestTarget(target: AppTarget.CardTarget, requestedAt: Long, showCards: () -> Unit) {
        // An earlier external card that is still being opened goes first. It would otherwise cover the draft shown here.
        if (target == AppTarget.AddCard && state.value.draft != null && !state.value.resolvingTarget) {
            // A draft started while the request waited already answers it.
            if (requestedAt == starts) {
                // The latest request wins, as it does between two waiting ones.
                pendingTarget = null
                dismissQuestion()
                showCards()
            }
            return
        }
        if (state.value.busy) {
            pendingTarget = { requestTarget(target, requestedAt, showCards) }
            return
        }
        if (target == AppTarget.AddCard) {
            action(external = true) {
                showCards()
                while (true) {
                    val stored = withContext(Dispatchers.IO) {
                        drafts?.load()
                        drafts?.stored?.value
                    }
                    if (stored?.saved?.changed == true && reopen()) break
                    if (state.value.draft != null) break
                    leaveForExternal()
                    // False when another activity has changed the store since it was read. Nobody was asked here.
                    if (startNew(stored?.lineage ?: 0, asked = false)) break
                    drafts?.awaitSave()
                }
            }
            return
        }
        action(external = true) {
            val opened = io {
                val active = repo.cards()
                val id = when (target) {
                    is AppTarget.Card -> target.id
                    AppTarget.QuickCard -> quickCard(active)
                    AppTarget.AddCard -> null
                }
                active.find { it.id == id }?.let(::openActive)
            }
            if (opened != null) {
                leaveForExternal()
                enter(opened.detailState(state.value))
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
    /** The camera opens only with the accepted edit, never over a draft the user decided to keep. */
    fun edit(row: StoreCard, cameraSlot: PhotoSlot? = null) {
        if (!state.value.busy) replacingDraft({ edit(row, cameraSlot) }) { over -> startEdit(row, cameraSlot, over) }
    }
    private fun startEdit(row: StoreCard, cameraSlot: PhotoSlot?, over: Long): Boolean {
        if (state.value.busy) return true
        val previous = state.value.draft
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
        if (!show(draft, draft, if (cameraSlot == null) Page.FORM else Page.CAMERA, cameraSlot) { drafts?.start(this, over, it) }) return false
        starts++
        resumed = null
        discardPhotos(previous)
        return true
    }

    fun save() = action {
        val draft = state.value.draft ?: return@action
        val initialDate = state.value.initial?.date
        val oversized = if (draft.name.length > FieldLimits.NAME) CardField.NAME else
            FieldLimits.oversizedCardField(draft.number, draft.value, draft.note, draft.encoding, draft.date)
        val issue = when {
            oversized != null -> CardFieldError(oversized, R.string.card_field_limit)
            !FieldLimits.validCustomerNumber(draft.customerNumber) ->
                CardFieldError(CardField.CUSTOMER_NUMBER, R.string.customer_number_invalid)
            draft.name.isBlank() -> CardFieldError(CardField.NAME, R.string.card_required)
            draft.number.isBlank() -> CardFieldError(CardField.NUMBER, R.string.card_required)
            // An unreadable date that came with the card, for example from an import, stays until it is replaced or cleared.
            draft.date.isNotEmpty() && draft.date != initialDate && runCatching { LocalDate.parse(draft.date).toString() }.getOrNull() != draft.date ->
                CardFieldError(CardField.DATE, R.string.card_date_invalid)
            else -> null
        }
        if (issue != null) {
            mutable.update { it.copy(fieldError = issue, validationAttempt = it.validationAttempt + 1) }
            return@action
        }
        val value = draft.effectiveBarcodeValue
        // False when another activity has taken the draft over. This editor closes as soon as it is not busy.
        if (drafts?.reserve(this) == false) return@action
        try { saveReserved(draft, value) } finally { drafts?.release(this) }
    }
    private suspend fun saveReserved(draft: Draft, value: String) {
        val error = io { barcodeEditError(draft.original, draft.format, value, draft.encoding) }
        if (error != null) {
            mutable.update { it.copy(invalidCode = error, validationAttempt = it.validationAttempt + 1) }
            return
        }
        val cleanupFailed = try {
            io {
                writeDraft(withCurrentUse(draft), value)
                CardStorage.changed()
                runCatching { cleanPhotos() }.isFailure
            }
        } catch (failure: CatalogLinkFailure) {
            mutable.update { it.copy(error = linkError(failure.result)) }
            return
        } catch (_: StaleCardDraft) {
            val refreshed = io { rows() }
            val selected = refreshed.firstOrNull { it.card.id == draft.id }?.card?.id
            val kept = drafts != null && state.value.unsaved
            mutable.update { it.copy(rows = refreshed, selected = selected, draft = null, initial = null,
                page = if (selected == null) Page.GRID else Page.DETAIL, error = if (kept) R.string.card_draft_conflict_kept else R.string.card_draft_conflict) }
            // The current card stays as it is and the wallet offers the refused text as a new one (D59).
            if (kept) drafts.leave(this) else closeDraft(draft)
            return
        }
        val refreshed = io { rows() }
        mutable.update { it.copy(rows = refreshed, page = if (draft.original == null) Page.GRID else Page.DETAIL,
            draft = null, initial = null, selected = draft.id, error = if (cleanupFailed) R.string.photo_cleanup else null) }
        closeDraft(draft)
    }
    private suspend fun closeDraft(draft: Draft) {
        discardPhotos(draft)
        drafts?.run {
            finish(this@CardsViewModel)
            flush()
        }
    }

    /** Using the card, for example from a widget, is not a new version of its content (D56). */
    private fun withCurrentUse(draft: Draft): Draft {
        val original = draft.original ?: return draft
        val current = repo.cards().find { it.id == original.id }
        return if (current?.copy(lastUsedAt = original.lastUsedAt) == original) draft.copy(original = current) else draft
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

    fun delete(id: Uuid) {
        deletions += id to undoVisits.current
        if (!state.value.busy) deleteWaiting()
    }
    private fun deleteWaiting() = action {
        val (id, visit) = deletions.removeFirst()
        val (refreshed, offer, cleanupFailed) = inOrder {
            // The second tap on the same action comes before its menu closes.
            if (repo.cards().none { it.id == id }) return@inOrder null
            val deleted = repo.deleteCardForUndo(id)
            // Replaces the photos kept for the previous offer.
            if (deleted == null) CardStorage.releaseUndoPhotos(this)
            else CardStorage.retainUndoPhotos(this, deleted)
            val cleanupFailed = runCatching { cleanPhotos() }.isFailure
            CardStorage.changed()
            Triple(rows(), UndoOffer(R.string.card_deleted_message, deleted, visit), cleanupFailed)
        } ?: return@action
        mutable.update {
            val shown = it.copy(rows = refreshed, undo = offer, error = if (cleanupFailed) R.string.photo_cleanup else null)
            if (it.page == Page.DETAIL && it.selected == id) shown.copy(selected = null, page = Page.GRID) else shown
        }
        // Nobody sees the offer any more, so it must not hold the photos.
        if (visit != undoVisits.current) finishDeletion(offer, false)
    }

    fun finishDeletion(offer: UndoOffer<CardDeletion>, undo: Boolean) {
        // Given up at once, so that a quick return to the screen does not show it again.
        if (mutable.getAndUpdate { if (it.undo === offer) it.copy(undo = null) else it }.undo !== offer) return
        val deleted = offer.token ?: return
        viewModelScope.launch {
            try {
                val refused = inOrder {
                    // A newer deletion has already taken over the only place that keeps photos.
                    val refused = undo && (!offer.current || !CardStorage.retainsUndoPhotos(this@CardsViewModel, deleted))
                    try {
                        if (undo && !refused) {
                            repo.undoCardDeletion(deleted)
                            CardStorage.changed()
                        }
                    } finally {
                        CardStorage.releaseUndoPhotos(this@CardsViewModel, deleted)
                        cleanPhotos()
                    }
                    refused
                }
                if (refused) mutable.update { it.copy(error = R.string.undo_changed) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { mutable.update { it.copy(error = R.string.card_failed) } }
        }
    }

    fun removePhoto(slot: PhotoSlot) {
        if (drafts == null) state.value.draft?.prepared?.get(slot)?.discard()
        field { d -> d.copy(paths = d.paths - slot, prepared = d.prepared - slot) }
    }
    fun photo(uri: Uri, slot: PhotoSlot) = prepare(slot) { ImageDecoder.createSource(app.contentResolver, uri) }

    /**
     * A picker result can arrive while the draft is still being loaded, or after an external card has sent it to the
     * store. It is used once, and only for its own draft.
     */
    internal fun picked(uri: Uri, slot: PhotoSlot?, draftId: Uuid) {
        val id = currentId(draftId)
        val draft = state.value.draft
        if (state.value.busy || (draft == null && drafts?.saved?.draft?.id == id)) {
            pendingPick = Pick(uri, slot, id, draftLineage)
            return
        }
        if (draft?.id != id) return
        if (slot == null) scanImage(uri) else photo(uri, slot)
    }
    private fun currentId(draftId: Uuid) = resumed?.takeIf { it.from == draftId }?.to ?: draftId
    private val draftLineage get() = drafts?.stored?.value?.lineage
    private fun Pick.afterResume() = resumed?.takeIf { it.over == lineage }?.let { copy(draftId = it.to, lineage = it.lineage) } ?: this
    private fun drainPendingPick() {
        if (state.value.draft == null) return
        val pick = pendingPick?.afterResume() ?: return
        pendingPick = null
        if (pick.lineage == draftLineage) picked(pick.uri, pick.slot, pick.draftId)
    }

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
        var pending: PreparedPhoto? = null
        try {
            // Keep ownership even when cancellation drops the result on return to Main.
            val photo = withContext(Dispatchers.IO) {
                val scratch = PhotoCodec.prepare(source(), CardStorage.photoScratch(app)).also { pending = it }
                drafts?.keep(scratch)?.also { pending = it } ?: scratch
            }
            val draft = state.value.draft ?: return@action
            if (drafts == null) draft.prepared[slot]?.discard()
            field { it.copy(prepared = it.prepared + (slot to photo)) }
            pending = null
        } finally {
            pending?.let { drafts?.discard(it) ?: it.discard() }
            temporary?.delete()
        }
    }

    fun scanImage(uri: Uri) = action {
        form()
        val read = withContext(Dispatchers.IO) {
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
        discardPhotos(state.value.draft)
        drafts?.run {
            state.value.toSaved()?.let { publish(this@CardsViewModel, it) }
            leave(this@CardsViewModel)
        }
        super.onCleared()
    }
}
