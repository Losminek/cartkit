package cz.cartkit.app.lists

import android.app.Application
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.media.PhotoCodec
import cz.cartkit.app.media.PhotoProfile
import cz.cartkit.app.media.PreparedPhoto
import cz.cartkit.app.media.THUMB_EDGE
import cz.cartkit.app.media.TransferPhotoCodec
import cz.cartkit.app.ui.components.UndoOffer
import cz.cartkit.app.ui.components.UndoVisits
import cz.cartkit.app.ui.components.undoMessage
import cz.cartkit.shared.backup.ImportFailure
import cz.cartkit.shared.DeletionUndo
import cz.cartkit.shared.FieldLimits
import cz.cartkit.shared.ListDeletion
import cz.cartkit.shared.card.searchKey
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.PhotoSource
import cz.cartkit.shared.card.PhotoFiles
import cz.cartkit.shared.card.PhotoGroup
import cz.cartkit.shared.list.*
import cz.cartkit.shared.model.ListItem
import cz.cartkit.shared.model.ShoppingList
import cz.cartkit.shared.model.Store
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

internal data class StoreOption(val name: String, val color: Long, val id: Uuid?, val chain: String?)
internal fun storeOptions(stores: List<Store>) =
    stores.map { StoreOption(it.name, it.colorArgb, it.id, it.chainId) } +
        cz.cartkit.shared.chain.ChainCatalog.entries.filter { chain -> stores.none { it.chainId == chain.id } }
            .map { StoreOption(it.name, it.color, null, it.id) }

internal data class DraftPhoto(val files: PreparedPhoto, val source: PhotoSource)
internal data class ItemDraft(val text: String = "", val category: String? = null, val photo: DraftPhoto? = null)

internal class DraftSubmission(val draft: ItemDraft, val item: SharedItem, val list: Uuid, val generation: Long)
private data class ItemWrite(val submission: DraftSubmission, val allowDuplicate: Boolean)

internal sealed interface ListDialog {
    data class New(val store: Store? = null) : ListDialog
    data class Rename(val original: ShoppingList) : ListDialog
    data class Archive(val original: ShoppingList, val chooseTarget: Boolean = false) : ListDialog
    data class Reuse(val original: ShoppingList) : ListDialog
    data class SaveTemplate(val original: ShoppingList) : ListDialog
    data class TemplateActions(val original: ShoppingList) : ListDialog
    data class Budget(val original: ShoppingList) : ListDialog
    data class Actions(val original: ListItem) : ListDialog
    data class Edit(val original: ListItem) : ListDialog
    data class Move(val original: ListItem) : ListDialog
    data class Photo(val original: ListItem?, val stage: PhotoStage = PhotoStage.MENU) : ListDialog
    data class Share(val attach: Boolean) : ListDialog
    data class Qr(val onlyUnchecked: Boolean = false) : ListDialog
    data class Zoom(val original: ListItem) : ListDialog
}
internal enum class PhotoStage { MENU, CAMERA, PICKER, PREPARING }

internal fun localListDay(instant: Instant, zone: ZoneId): String = instant.atZone(zone).toLocalDate().toString()

internal data class ListsState(
    val overview: List<ListSummary> = emptyList(),
    val templates: List<ListSummary> = emptyList(),
    val templateResult: TemplateResult? = null,
    val stores: List<Store> = emptyList(),
    val history: List<ListItem> = emptyList(),
    val storeHistory: List<ListItem> = emptyList(),
    val items: List<ListItem> = emptyList(),
    val aisleSessions: Long = 0,
    val aisleEnabled: Boolean = true,
    val selected: Uuid? = null,
    val dialog: ListDialog? = null,
    val draft: ItemDraft = ItemDraft(),
    val duplicates: List<DraftSubmission> = emptyList(),
    val pendingWrites: Int = 0,
    /** A deleted [ListItem] or [ListDeletion]. */
    val undo: UndoOffer<Any>? = null,
    val message: Int? = null,
    val busy: Boolean = false,
    val focusEntry: Boolean = false,
    val browsingFlyers: Boolean = false,
    val generation: Long = CardStorage.restoreGeneration,
) {
    val duplicate get() = duplicates.firstOrNull()
    val submitting get() = pendingWrites > 0

    // Editing an inline duplicate retires its confirmation. Detached purchases keep their own photos.
    fun withDraft(value: ItemDraft) = copy(draft = value, duplicates = duplicates.filterNot { it.draft === draft })

    fun discardDraftPhotos() {
        draft.photo?.files?.discard()
        duplicates.filterNot { it.draft === draft }.forEach { it.draft.photo?.files?.discard() }
    }

    val current get() = overview.firstOrNull { it.list.id == selected }
}

internal class ListsViewModel(private val app: Application) : AndroidViewModel(app) {
    private val repo by lazy { CardStorage.repository(app) }
    private val photos by lazy { ItemPhotos(CardStorage.mediaRoot(app)) }
    private val files by lazy { PhotoFiles(CardStorage.mediaRoot(app)) }
    private val mutable = MutableStateFlow(ListsState())
    val state = mutable.asStateFlow()
    // All reads, mutations and scratch-file ownership changes are ordered on this lane.
    private val worker = Dispatchers.IO.limitedParallelism(1)
    internal val undoVisits = UndoVisits()

    private val itemWrites = Channel<ItemWrite>(Channel.UNLIMITED, onUndeliveredElement = {
        discardLater(it.submission.draft.photo)
    })

    private fun discardLater(photo: DraftPhoto?) {
        if (photo != null) CoroutineScope(worker).launch { synchronized(CardStorage) { photo.files.discard() } }
    }

    private var additionStores = emptySet<String>()

    init {
        viewModelScope.launch(worker) {
            for (write in itemWrites) saveSubmission(write)
        }
        viewModelScope.launch(worker) {
            val preferences = app.additionOrderStores.retryWhen { cause, _ ->
                if (cause !is java.io.IOException) return@retryWhen false
                message(R.string.list_aisle_failed)
                emit(emptySet())
                kotlinx.coroutines.delay(1000)
                true
            }
            combine(CardStorage.version, preferences) { _, stores -> stores }.collect { stores ->
                guarded {
                    additionStores = stores
                    refresh()
                }
            }
        }
    }

    private fun guarded(conflict: Int = R.string.list_conflict, prepare: () -> Unit = {}, block: () -> Unit) {
        try {
            prepare()
            synchronized(CardStorage) { block() }
        } catch (e: CancellationException) { throw e }
        catch (_: StaleListDraft) { message(conflict) }
        catch (_: Exception) { message(R.string.list_failed) }
    }

    private fun refresh() {
        val stores = repo.stores()
        val selectable = repo.selectableStores(stores)
        val (templates, overview) = repo.overview(localListDay(Instant.now(), ZoneId.systemDefault()), stores,
            includeTemplates = true).partition { it.list.template }
        val orderedTemplates = templates.sortedWith(compareBy<ListSummary> { searchKey(it.list.name) }.thenBy { it.list.id })
        val previous = state.value
        val current = overview.find { it.list.id == previous.selected }
        val restored = previous.generation != CardStorage.restoreGeneration
        val reset = restored || current == null || current.list.archived
        val order = OpenAisleOrders.detail(app, this, repo, current?.list)
        val enabled = current?.list?.storeId?.toString() !in additionStores
        val rows = current?.let { displayItems(it.list, order, enabled) }.orEmpty()
        val history = if (current != null && !current.list.archived) repo.itemHistory() else emptyList()
        val storeHistory = current?.list?.takeUnless { it.archived }?.storeId?.let(repo::storePurchaseHistory).orEmpty()
        if (reset) clearDrafts()
        mutable.update {
            val target = templateTarget(it.dialog)
            it.copy(overview = overview, templates = orderedTemplates, stores = selectable,
                history = history, storeHistory = storeHistory, items = rows, selected = current?.list?.id,
                aisleSessions = order?.sessions ?: 0, aisleEnabled = enabled,
                draft = if (reset) ItemDraft() else it.draft,
                duplicates = if (reset) emptyList() else it.duplicates,
                browsingFlyers = !reset && it.browsingFlyers,
                templateResult = it.templateResult?.takeIf { result -> !restored && result.list.id == current?.list?.id },
                undo = if (restored) null else it.undo,
                dialog = when {
                    it.dialog is ListDialog.Archive && (reset || current?.list != it.dialog.original) -> null
                    restored && (target != null || it.dialog is ListDialog.SaveTemplate || it.dialog is ListDialog.Budget ||
                        it.dialog is ListDialog.New || it.dialog is ListDialog.Share || it.dialog is ListDialog.Qr) -> null
                    (restored || current?.list?.archived == true) && it.dialog is ListDialog.Photo -> null
                    current == null && it.dialog !is ListDialog.New &&
                        (target == null || templates.none { template -> template.list.id == target.id }) -> null
                    else -> it.dialog
                },
                generation = CardStorage.restoreGeneration)
        }
    }

    private fun templateTarget(dialog: ListDialog?): ShoppingList? = when (dialog) {
        is ListDialog.TemplateActions -> dialog.original
        is ListDialog.Rename -> dialog.original.takeIf { it.template }
        else -> null
    }

    fun enterTab() {
        viewModelScope.launch(worker) { guarded {
            try { CardStorage.collectItemPhotosIfDue(app, System.currentTimeMillis()) }
            catch (_: java.io.IOException) { message(R.string.photo_cleanup) }
            refresh()
        } }
    }

    private val pendingNavigation = MutableStateFlow<IncomingList.Open?>(null)
    val widgetNavigation = pendingNavigation.asStateFlow()

    fun requestWidgetNavigation(open: IncomingList.Open) { pendingNavigation.value = open }

    fun openFromWidget(open: IncomingList.Open) {
        if (!pendingNavigation.compareAndSet(open, null)) return
        viewModelScope.launch(worker) { guarded {
            val list = open.id?.let(repo::shoppingList)?.takeIf { it.deletedAt == null }
            if (state.value.selected != list?.id) navigate(list?.id)
            refresh()
            mutable.update { it.copy(browsingFlyers = false, focusEntry = open.quickAdd && list != null && !list.archived) }
        } }
    }

    fun browseFlyers(open: Boolean) { mutable.update { it.copy(browsingFlyers = open && it.current?.list?.archived == false) } }

    fun focusedEntry() { mutable.update { it.copy(focusEntry = false) } }

    private fun clearDrafts() {
        // Detach before touching files. A write which already acquired its snapshot owns its own pair.
        mutable.getAndUpdate { it.copy(draft = ItemDraft(), duplicates = emptyList()) }.discardDraftPhotos()
    }

    private fun navigate(id: Uuid?, dialog: ListDialog? = null) {
        clearDrafts()
        val list = id?.let(repo::shoppingList)?.takeIf { it.deletedAt == null }
        if (list != null && !list.archived) rememberUsedList(app, list.id)
        val order = OpenAisleOrders.detail(app, this, repo, list)
        val enabled = list?.storeId?.toString() !in additionStores
        val rows = list?.let { displayItems(it, order, enabled) }.orEmpty()
        val history = if (id == null) emptyList() else repo.itemHistory()
        val storeHistory = list?.takeUnless { it.archived }?.storeId?.let(repo::storePurchaseHistory).orEmpty()
        mutable.update { it.copy(selected = id, items = rows, history = history, storeHistory = storeHistory, duplicates = emptyList(), dialog = dialog, draft = ItemDraft(),
            aisleSessions = order?.sessions ?: 0, aisleEnabled = enabled,
            undo = null, message = null, templateResult = null, focusEntry = false, browsingFlyers = false) }
    }

    private fun displayItems(list: ShoppingList, order: AisleOrder?, enabled: Boolean): List<ListItem> {
        val rows = repo.itemsForList(list.id)
        return if (enabled && order?.available == true) order.sorted(rows) else rows
    }

    fun setAisleEnabled(store: Uuid, enabled: Boolean) {
        viewModelScope.launch(worker) {
            try { app.setAisleOrderEnabled(store, enabled) }
            catch (_: java.io.IOException) { message(R.string.list_aisle_failed) }
        }
    }

    fun forgetAisles(store: Store) = write {
        val stores = repo.stores()
        if (store !in stores) throw StaleListDraft()
        repo.resetAisleOrder(store.id)
        val affected = stores.filter { it.id == store.id || (store.chainId != null && it.chainId == store.chainId) }
        OpenAisleOrders.reset(app, affected.mapTo(mutableSetOf()) { it.id })
        changed()
    }

    fun open(id: Uuid?) { viewModelScope.launch(worker) { guarded { navigate(id) } } }
    fun newFromShortcut() { viewModelScope.launch(worker) { guarded { navigate(null, ListDialog.New()) } } }
    fun newForStore(store: Store) { viewModelScope.launch(worker) { guarded { navigate(null, ListDialog.New(store)) } } }
    fun dialog(value: ListDialog?) { mutable.update { it.copy(dialog = value, message = null) } }
    fun shareFinished(message: Int? = null) {
        mutable.update { if (it.dialog is ListDialog.Share) it.copy(dialog = null, message = message) else it }
    }

    private fun message(id: Int) { mutable.update { it.copy(message = id) } }
    fun type(text: String, category: String? = null) { mutable.update { it.withDraft(it.draft.copy(text = text, category = category)) } }

    private fun write(conflict: Int = R.string.list_conflict, prepare: () -> Unit = {}, block: () -> Unit) {
        if (state.value.busy) return
        val generation = state.value.generation
        mutable.update { it.copy(busy = true, message = null) }
        viewModelScope.launch(worker) {
            try { guarded(conflict, prepare) {
                if (generation != CardStorage.restoreGeneration) throw StaleListDraft()
                block()
            } } finally { mutable.update { it.copy(busy = false) } }
        }
    }

    /**
     * Deletions have no confirmation, so two can come quickly. Unlike [write] each one runs, in the order of the taps.
     * The dialog closes at once. It must not close the one that the user opens for the next deletion.
     */
    private fun deleting(conflict: Int, block: (visit: Int) -> UndoOffer<Any>?) {
        val generation = state.value.generation
        val visit = undoVisits.current
        mutable.update { it.copy(dialog = null, message = null) }
        viewModelScope.launch(worker) { guarded(conflict) {
            if (generation != CardStorage.restoreGeneration) throw StaleListDraft()
            // The second tap on the same action comes before its menu closes.
            val offer = block(visit) ?: return@guarded
            CardStorage.changed()
            mutable.update { it.copy(undo = offer) }
        } }
    }

    private fun changed() {
        CardStorage.changed()
        mutable.update { it.copy(dialog = null) }
    }

    fun create(name: String, kind: ListKind, date: String?, store: StoreOption?) = write {
        require(name.isNotBlank())
        val list = if (kind == ListKind.STORE) {
            requireNotNull(store)
            repo.createStoreList(name.trim(), store.id, store.chain, store.name, store.color)
        } else repo.createShoppingList(name.trim(), kind, date = date)
        changed()
        navigate(list.id)
    }

    fun rename(original: ShoppingList, name: String) = write(R.string.list_changed) {
        require(name.isNotBlank())
        repo.editShoppingList(original.id, original) { it.copy(name = name.trim()) }
        changed()
    }
    fun archive(original: ShoppingList, choice: ArchiveChoice = ArchiveChoice.Ask) = write(R.string.list_changed) {
        if (original.archived) {
            repo.setArchived(original, false)
        } else if (!repo.archiveList(original, choice)) {
            dialog(ListDialog.Archive(original))
            return@write
        }
        changed()
    }
    fun delete(original: ShoppingList) = deleting(R.string.list_changed) { visit ->
        val stored = repo.shoppingList(original.id)
        if (stored?.deletedAt != null) return@deleting null
        if (stored != original) throw StaleListDraft()
        val deletion = repo.deleteShoppingListForUndo(original.id)
        // Navigation clears the previous offer.
        if (state.value.selected == original.id) navigate(null)
        UndoOffer(if (original.template) R.string.template_deleted else R.string.list_deleted, deletion, visit)
    }
    fun reuse(original: ShoppingList, name: String, date: String?) {
        copyWithPhotos(original) { readable, missing ->
            val copy = photos.reuse(repo, original, name, date, readable, missing)
            changed()
            navigate(copy.id)
        }
    }

    fun saveTemplate(original: ShoppingList, name: String, replace: ShoppingList?) {
        copyWithPhotos(original) { readable, missing ->
            if (replace == null && repo.templates().size >= FieldLimits.TEMPLATES) {
                message(R.string.template_limit)
            } else {
                photos.saveAsTemplate(repo, original, name.trim(), replace, readable, missing)
                changed()
            }
        }
    }

    fun createFromTemplate(original: ShoppingList) {
        if (state.value.selected != null) return
        copyWithPhotos(original) { readable, missing ->
            val result = photos.createFromTemplate(repo, original, readable, missing)
            changed()
            navigate(result.list.id)
            mutable.update { it.copy(templateResult = result) }
        }
    }

    fun templateResultShown(result: TemplateResult) {
        mutable.update { if (it.templateResult === result) it.copy(templateResult = null) else it }
    }

    fun budget(original: ShoppingList, amount: Long?) = write(R.string.list_changed) {
        repo.editShoppingList(original.id, original) { it.copy(budgetMinor = amount) }
        changed()
    }

    private fun copyWithPhotos(original: ShoppingList, copy: ((File) -> Boolean, () -> Unit) -> Unit) {
        val readable = mutableSetOf<File>()
        write(R.string.list_changed, prepare = {
            val rows = synchronized(CardStorage) { repo.itemsForList(original.id) }
            for (row in rows) {
                val thumb = photoFile(row, true) ?: continue
                try {
                    TransferPhotoCodec.inspect(thumb, THUMB_EDGE)
                    readable += thumb
                } catch (_: ImportFailure) { }
                catch (_: java.io.IOException) { }
            }
        }) {
            var missingPhoto = false
            copy(readable::contains) { missingPhoto = true }
            if (missingPhoto) message(R.string.list_reused_without_photo)
        }
    }

    private var lastSubmission: Pair<Uuid, Long>? = null

    fun submit() {
        val before = state.value
        val list = before.selected ?: return
        if (before.dialog != null || before.current?.list?.archived != false) return
        val draft = before.draft
        val input = parseItem(draft.text)
        if (input !is ItemInput.Ready) {
            val last = lastSubmission
            if (draft == ItemDraft() && (before.submitting || (last != null && last.first == list &&
                    android.os.SystemClock.elapsedRealtime() - last.second < 500))) return
            message(if (input == ItemInput.MissingName) R.string.item_required else R.string.item_too_long)
            return
        }
        val submission = DraftSubmission(draft, input.item, list, before.generation)
        while (true) {
            val current = state.value
            if (current.draft !== draft || current.selected != list || current.generation != before.generation ||
                current.dialog != null || current.current?.list?.archived != false) return
            val next = current.withDraft(ItemDraft()).copy(pendingWrites = current.pendingWrites + 1, message = null)
            if (mutable.compareAndSet(current, next)) break
        }
        lastSubmission = list to android.os.SystemClock.elapsedRealtime()
        enqueue(ItemWrite(submission, allowDuplicate = false))
    }

    fun finishDuplicate(submission: DraftSubmission, add: Boolean) {
        while (true) {
            val current = state.value
            if (current.duplicate !== submission || current.selected != submission.list ||
                current.generation != submission.generation) return
            val inline = current.draft === submission.draft
            val next = current.copy(duplicates = current.duplicates.drop(1),
                draft = if (add && inline) ItemDraft() else current.draft,
                pendingWrites = current.pendingWrites + if (add) 1 else 0)
            if (!mutable.compareAndSet(current, next)) continue
            if (add) enqueue(ItemWrite(submission, allowDuplicate = true))
            else if (!inline) discardLater(submission.draft.photo)
            return
        }
    }

    private fun enqueue(write: ItemWrite) {
        // trySend leaves ownership with the caller if the ViewModel's queue is already closed.
        if (itemWrites.trySend(write).isFailure) {
            discardLater(write.submission.draft.photo)
            mutable.update { it.copy(pendingWrites = it.pendingWrites - 1) }
        }
    }

    private fun saveSubmission(write: ItemWrite) {
        val submission = write.submission
        val photo = submission.draft.photo
        var retained = false
        try {
            guarded {
                if (submission.generation != CardStorage.restoreGeneration || state.value.selected != submission.list) return@guarded
                try {
                    val item = submission.item
                    if (photo == null) repo.addListItem(submission.list, item.text, write.allowDuplicate) {
                        it.copy(quantity = item.quantity, unit = item.unit, category = submission.draft.category)
                    } else photos.add(repo, submission.list, item, submission.draft.category, photo.files.image,
                        photo.files.thumb, photo.source, allowDuplicate = write.allowDuplicate)
                } catch (_: DuplicateListItem) {
                    retained = returnSubmission(submission, duplicate = true)
                    return@guarded
                } catch (failure: Exception) {
                    retained = returnSubmission(submission, duplicate = false)
                    throw failure
                }
                CardStorage.changed()
            }
        } finally {
            if (!retained) photo?.files?.discard()
            mutable.update { it.copy(pendingWrites = it.pendingWrites - 1) }
        }
    }

    // The failed write owns the snapshot until the editor or a queued snackbar accepts it.
    private fun returnSubmission(submission: DraftSubmission, duplicate: Boolean): Boolean {
        while (true) {
            val current = state.value
            if (current.selected != submission.list || current.generation != submission.generation ||
                current.current?.list?.archived != false) return false
            val empty = current.draft == ItemDraft()
            if (!empty && !duplicate) return false
            val next = current.copy(draft = if (empty) submission.draft else current.draft,
                duplicates = if (duplicate) current.duplicates + submission else current.duplicates)
            if (mutable.compareAndSet(current, next)) return true
        }
    }

    fun check(row: ListItem) {
        val generation = state.value.generation
        viewModelScope.launch(worker) { guarded {
            if (generation == CardStorage.restoreGeneration && repo.setItemChecked(row.listId, row.id, !row.checked)) {
                CardStorage.changed()
            }
        } }
    }
    fun edit(original: ListItem, text: String, quantity: String?, unit: String?, category: String?, note: String?,
             priceMinor: Long? = original.offerPriceMinor) = write {
        repo.editListItem(original.id, original) {
            it.copy(text = text.trim(), quantity = quantity, unit = unit, category = category, note = note, offerPriceMinor = priceMinor)
        }
        changed()
    }
    fun move(original: ListItem, target: Uuid) = write {
        repo.moveItem(original, target)
        changed()
    }
    fun delete(row: ListItem) = deleting(R.string.list_conflict) { visit ->
        if (repo.listItem(row.id)?.deletedAt != null) return@deleting null
        if (repo.itemsForList(row.listId).find { it.id == row.id } != row) throw StaleListDraft()
        UndoOffer(R.string.item_deleted, repo.deleteListItem(row.id), visit)
    }
    fun finishUndo(offer: UndoOffer<Any>, restore: Boolean) {
        // Given up at once, so that a quick return to the screen does not show it again.
        if (mutable.getAndUpdate { if (it.undo === offer) it.copy(undo = null) else it }.undo !== offer || !restore) return
        viewModelScope.launch(worker) { guarded {
            if (!offer.current) return@guarded message(R.string.undo_changed)
            when (val deleted = offer.token) {
                is ListItem -> restore(deleted)
                is ListDeletion -> {
                    val result = repo.undoListDeletion(deleted, photos::exists)
                    if (result == DeletionUndo.RESTORED || result == DeletionUndo.RESTORED_WITHOUT_PHOTO) CardStorage.changed()
                    undoMessage(result)?.let(::message)
                }
            }
        } }
    }
    private fun restore(row: ListItem) {
        when (repo.undoDelete(row, photos::exists)) {
            UndoResult.UNAVAILABLE -> message(R.string.item_cannot_restore)
            UndoResult.RESTORED_WITHOUT_PHOTO -> {
                CardStorage.changed()
                message(R.string.item_restored_without_photo)
            }
            UndoResult.RESTORED -> CardStorage.changed()
        }
    }

    fun removePhoto(row: ListItem?) {
        if (row == null) {
            val before = mutable.getAndUpdate { it.withDraft(it.draft.copy(photo = null)).copy(dialog = null) }
            discardLater(before.draft.photo)
        } else write {
            photos.remove(repo, row)
            changed()
        }
    }

    fun gallery(target: ListDialog.Photo, uri: Uri) =
        prepare(target, PhotoSource.GALLERY, null) { ImageDecoder.createSource(app.contentResolver, uri) }

    fun captured(target: ListDialog.Photo, file: File) =
        prepare(target, PhotoSource.CAMERA, file) { ImageDecoder.createSource(file) }

    private fun prepare(target: ListDialog.Photo, source: PhotoSource, temporary: File?, input: () -> ImageDecoder.Source) {
        val loading = target.copy(stage = PhotoStage.PREPARING)
        val before = mutable.getAndUpdate { if (it.dialog == target) it.copy(dialog = loading) else it }
        if (before.dialog != target) {
            temporary?.delete()
            return
        }
        var started = false
        viewModelScope.launch(worker) {
            started = true
            var failure: Int? = null
            try {
                val prepared = try {
                    PhotoCodec.prepare(input(), CardStorage.photoScratch(app), PhotoProfile.ITEM)
                } finally { temporary?.delete() }
                var retained = false
                try { synchronized(CardStorage) {
                    if (loading !== state.value.dialog || before.generation != CardStorage.restoreGeneration ||
                        before.selected == null || before.selected != state.value.selected) return@synchronized
                    if (repo.shoppingLists().none { it.id == before.selected && !it.archived }) return@synchronized
                    val original = target.original
                    if (original == null) {
                        val previous = mutable.getAndUpdate {
                            if (it.dialog !== loading) it
                            else it.withDraft(it.draft.copy(photo = DraftPhoto(prepared, source)))
                        }
                        retained = previous.dialog === loading
                        if (retained) previous.draft.photo?.files?.discard()
                    } else {
                        photos.replace(repo, original, prepared.image, prepared.thumb, source)
                        CardStorage.changed()
                    }
                } } finally { if (!retained) prepared.discard() }
            } catch (e: CancellationException) { throw e }
            catch (_: StaleListDraft) { failure = R.string.list_conflict }
            catch (_: Exception) { failure = R.string.list_failed }
            finally {
                mutable.update {
                    if (it.dialog === loading) it.copy(dialog = null, message = failure ?: it.message) else it
                }
            }
        }.invokeOnCompletion { if (!started) temporary?.delete() }
    }

    fun photoFile(row: ListItem, thumbnail: Boolean): File? = row.photoPath?.let { path ->
        runCatching {
            val main = files.resolve(PhotoGroup.ITEM, row.id, path)
            if (thumbnail) files.thumbnail(main).takeIf { it == it.canonicalFile } else main
        }.getOrNull()
    }

    override fun onCleared() {
        itemWrites.cancel()
        // The ViewModel scope is already cancelled. Finish behind any in-flight camera write
        // on its IO lane, without waiting for the global media lock on the activity thread.
        CoroutineScope(worker).launch { synchronized(CardStorage) {
            OpenAisleOrders.close(app, this@ListsViewModel)
            clearDrafts()
        } }
        super.onCleared()
    }
}
