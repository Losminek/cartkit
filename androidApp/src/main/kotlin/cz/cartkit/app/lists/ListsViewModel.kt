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
import cz.cartkit.shared.backup.ImportFailure
import cz.cartkit.shared.FieldLimits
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

internal sealed interface ListDialog {
    data class New(val store: Store? = null) : ListDialog
    data class Rename(val original: ShoppingList) : ListDialog
    data class Delete(val original: ShoppingList) : ListDialog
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
    val items: List<ListItem> = emptyList(),
    val aisleSessions: Long = 0,
    val aisleEnabled: Boolean = true,
    val selected: Uuid? = null,
    val dialog: ListDialog? = null,
    val draft: ItemDraft = ItemDraft(),
    val undo: ListItem? = null,
    val message: Int? = null,
    val busy: Boolean = false,
    val focusEntry: Boolean = false,
    val browsingFlyers: Boolean = false,
    val generation: Long = CardStorage.restoreGeneration,
) {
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

    private var additionStores = emptySet<String>()

    init {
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
        if (reset) previous.draft.photo?.files?.discard()
        val order = OpenAisleOrders.detail(app, this, repo, current?.list)
        val enabled = current?.list?.storeId?.toString() !in additionStores
        val rows = current?.let { displayItems(it.list, order, enabled) }.orEmpty()
        val history = if (current != null && !current.list.archived) repo.itemHistory() else emptyList()
        mutable.update {
            val target = templateTarget(it.dialog)
            it.copy(overview = overview, templates = orderedTemplates, stores = selectable,
                history = history, items = rows, selected = current?.list?.id,
                aisleSessions = order?.sessions ?: 0, aisleEnabled = enabled,
                draft = if (reset) ItemDraft() else it.draft,
                browsingFlyers = !reset && it.browsingFlyers,
                templateResult = it.templateResult?.takeIf { result -> !restored && result.list.id == current?.list?.id },
                undo = if (restored) null else it.undo,
                dialog = when {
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
        is ListDialog.Delete -> dialog.original.takeIf { it.template }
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

    private fun navigate(id: Uuid?, dialog: ListDialog? = null) {
        state.value.draft.photo?.files?.discard()
        val list = id?.let(repo::shoppingList)?.takeIf { it.deletedAt == null }
        if (list != null && !list.archived) rememberUsedList(app, list.id)
        val order = OpenAisleOrders.detail(app, this, repo, list)
        val enabled = list?.storeId?.toString() !in additionStores
        val rows = list?.let { displayItems(it, order, enabled) }.orEmpty()
        val history = if (id == null) emptyList() else repo.itemHistory()
        mutable.update { it.copy(selected = id, items = rows, history = history, dialog = dialog, draft = ItemDraft(),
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
    fun type(text: String, category: String? = null) { mutable.update { it.copy(draft = it.draft.copy(text = text, category = category)) } }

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
    fun archive(original: ShoppingList) = write(R.string.list_changed) {
        repo.setArchived(original, !original.archived)
        changed()
    }
    fun delete(original: ShoppingList) = write(R.string.list_changed) {
        if (repo.shoppingList(original.id) != original) throw StaleListDraft()
        repo.deleteShoppingList(original.id)
        changed()
        navigate(null)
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
        if (before.dialog != null) return
        val list = before.selected ?: return
        val draft = before.draft
        val input = parseItem(draft.text)
        if (input !is ItemInput.Ready) {
            val last = lastSubmission
            if (draft == ItemDraft() && last != null && last.first == list && android.os.SystemClock.elapsedRealtime() - last.second < 500) return
            message(if (input == ItemInput.MissingName) R.string.item_required else R.string.item_too_long)
            return
        }
        // Detach this draft immediately so a second Enter cannot duplicate it. Later typing
        // belongs to the next item even while the preceding database write is in flight.
        while (true) {
            val current = state.value
            if (current.draft != draft || current.selected != list || current.generation != before.generation ||
                current.dialog != null || current.current?.list?.archived != false) return
            if (mutable.compareAndSet(current, current.copy(draft = ItemDraft(), message = null))) break
        }
        lastSubmission = list to android.os.SystemClock.elapsedRealtime()
        viewModelScope.launch(worker) {
            guarded {
                val photo = draft.photo
                try {
                    if (before.generation != CardStorage.restoreGeneration) throw StaleListDraft()
                    val item = input.item
                    if (photo == null) repo.createListItem(list, item.text) {
                        it.copy(quantity = item.quantity, unit = item.unit, category = draft.category)
                    } else photos.add(repo, list, item, draft.category, photo.files.image, photo.files.thumb, photo.source)
                    CardStorage.changed()
                } catch (failure: Exception) {
                    val current = state.value
                    if (current.selected == list && before.generation == CardStorage.restoreGeneration &&
                        current.draft == ItemDraft() && mutable.compareAndSet(current, current.copy(draft = draft))) throw failure
                    photo?.files?.discard()
                    throw failure
                }
                photo?.files?.discard()
            }
        }.invokeOnCompletion { cause ->
            if (cause is CancellationException) synchronized(CardStorage) {
                if (state.value.draft.photo != draft.photo) draft.photo?.files?.discard()
            }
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
    fun delete(row: ListItem) = write {
        if (repo.itemsForList(row.listId).find { it.id == row.id } != row) throw StaleListDraft()
        val tombstone = repo.deleteListItem(row.id)
        changed()
        mutable.update { it.copy(undo = tombstone) }
    }
    fun finishUndo(row: ListItem, restore: Boolean) {
        val generation = state.value.generation
        viewModelScope.launch(worker) { guarded {
            if (state.value.undo != row) return@guarded
            mutable.update { it.copy(undo = null) }
            if (!restore || generation != CardStorage.restoreGeneration) return@guarded
            when (repo.undoDelete(row, photos::exists)) {
                UndoResult.UNAVAILABLE -> message(R.string.item_cannot_restore)
                UndoResult.RESTORED_WITHOUT_PHOTO -> {
                    CardStorage.changed()
                    message(R.string.item_restored_without_photo)
                }
                UndoResult.RESTORED -> CardStorage.changed()
            }
        } }
    }

    fun removePhoto(row: ListItem?) {
        if (row == null) {
            val before = mutable.getAndUpdate { it.copy(draft = it.draft.copy(photo = null), dialog = null) }
            before.draft.photo?.let { photo ->
                CoroutineScope(worker).launch { synchronized(CardStorage) { photo.files.discard() } }
            }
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
                            else it.copy(draft = it.draft.copy(photo = DraftPhoto(prepared, source)))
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
        // The ViewModel scope is already cancelled. Finish behind any in-flight camera write
        // on its IO lane, without waiting for the global media lock on the activity thread.
        CoroutineScope(worker).launch { synchronized(CardStorage) {
            OpenAisleOrders.close(app, this@ListsViewModel)
            state.value.draft.photo?.files?.discard()
        } }
        super.onCleared()
    }
}
