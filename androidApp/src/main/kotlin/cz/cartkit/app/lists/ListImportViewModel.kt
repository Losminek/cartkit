package cz.cartkit.app.lists

import android.app.Application
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.cards.NativeScanner
import cz.cartkit.app.cards.Scan
import cz.cartkit.app.media.PhotoCodec
import cz.cartkit.shared.card.BarcodeFormat
import cz.cartkit.shared.list.*
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class ReturnTo { APP, CALLER, BACKGROUND }

internal sealed interface ImportPage {
    data object Reading : ImportPage
    data class TextChoice(val text: String) : ImportPage
    data class Item(val form: SharedItemForm, val duplicate: Boolean = false) : ImportPage
    data object Camera : ImportPage
    data class Preview(val list: ListPreview, val generation: Long, val requestId: Long) : ImportPage
    data object Saving : ImportPage
    data class Notice(val message: Int) : ImportPage
    data class Opened(val id: Uuid, val addition: ItemAddition? = null) : ImportPage
}

internal class ListImportViewModel(private val app: Application) : AndroidViewModel(app) {
    private val mutable = MutableStateFlow<ImportPage?>(null)
    val page = mutable.asStateFlow()
    private var returnTo = ReturnTo.APP
    private var previousList: ImportPage.Opened? = null
    private var request = 0L
    private var reading: kotlinx.coroutines.Job? = null
    private var deferredShare: Pair<IncomingList, ReturnTo>? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            try { ShareFiles.start(app) } catch (_: java.io.IOException) { }
            catch (_: IllegalStateException) { } // Retried before the next share.
        }
    }

    private fun begin(origin: ReturnTo): Long {
        previousList = null
        deferredShare = null
        reading?.cancel()
        returnTo = origin
        return ++request
    }

    fun receive(input: IncomingList, origin: ReturnTo) {
        if (input == IncomingList.None) return
        if (page.value == ImportPage.Saving) {
            deferredShare = input to origin
            return
        }
        val id = begin(origin)
        when (input) {
            is IncomingList.Image -> { readItem(id, input.uri, null, null, ""); return }
            is IncomingList.Text -> if (input.offerItem) { mutable.value = ImportPage.TextChoice(input.value); return }
            IncomingList.InvalidImage -> { mutable.value = ImportPage.Notice(R.string.shared_image_error); return }
            else -> Unit
        }
        if (input !is IncomingList.Text) {
            mutable.value = ImportPage.Notice(R.string.list_text_too_long)
            return
        }
        mutable.value = ImportPage.Reading
        val generation = CardStorage.restoreGeneration
        reading = viewModelScope.launch {
            val result = withContext(Dispatchers.Default) { importText(input.value) }
            if (request == id) mutable.value = when (result) {
                is TextImport.Ready -> ImportPage.Preview(result.preview, generation, id)
                TextImport.Empty -> ImportPage.Notice(R.string.list_nothing_to_import)
                TextImport.TooMany -> ImportPage.Notice(R.string.list_too_many_items)
                TextImport.TooLong -> ImportPage.Notice(R.string.list_text_too_long)
            }
        }
    }

    fun textChoice(asItem: Boolean) {
        val text = (page.value as? ImportPage.TextChoice)?.text ?: return
        if (asItem) readItem(begin(returnTo), null, null, null, text)
        else receive(IncomingList.Text(text), returnTo)
    }

    fun screenshot(uri: Uri, store: Uuid?, list: Uuid?) {
        if (page.value == ImportPage.Saving) return
        val opened = page.value as? ImportPage.Opened
        val id = begin(if (opened != null) returnTo else ReturnTo.APP)
        previousList = opened
        readItem(id, uri, store, list, "")
    }

    private fun readItem(id: Long, uri: Uri?, store: Uuid?, list: Uuid?, text: String) {
        mutable.value = ImportPage.Reading
        reading = viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    val generation = CardStorage.restoreGeneration
                    val image = uri?.let { readSharedImage(app, it) }
                    val repo = CardStorage.repository(app)
                    val lists = repo.shoppingLists().filterNot { it.archived }
                    val recent = lastUsedList(app)
                    val initial = when {
                        list != null -> lists.find { it.id == list }
                        store != null -> lists.filter { it.storeId == store }.maxByOrNull { it.updatedAt }
                        else -> lists.find { it.id.toString() == recent }
                    }
                    val stores = storeOptions(repo.stores())
                    val storeId = store ?: initial?.storeId
                    ImportPage.Item(SharedItemForm(image, lists, stores, initial?.id, stores.find { storeId != null && it.id == storeId },
                        name = text, generation = generation))
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { ImportPage.Notice(R.string.shared_image_error) }
            if (request == id) mutable.value = result
        }
    }

    fun editItem(change: (SharedItemForm) -> SharedItemForm) {
        val current = (page.value as? ImportPage.Item)?.form ?: return
        mutable.value = ImportPage.Item(change(current))
    }

    fun selectArea(area: cz.cartkit.shared.flyer.NormRect) {
        reading?.cancel()
        editItem { it.copy(area = area, recognizing = false, manualHint = false,
            name = if (it.automaticName) "" else it.name, price = if (it.automaticPrice) "" else it.price,
            automaticName = false, automaticPrice = false) }
    }

    fun recognizeItem(locale: java.util.Locale) {
        val current = (page.value as? ImportPage.Item)?.form ?: return
        val image = current.image ?: return
        if (current.recognizing) return
        val id = request
        editItem { it.copy(recognizing = true) }
        reading = viewModelScope.launch {
            val suggestion = try {
                withContext(Dispatchers.Default) { suggestSharedItem(app, image, current.area) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            if (id == request) editItem {
                val name = suggestion?.name.orEmpty()
                val price = suggestion?.priceMinor?.let { minor -> cz.cartkit.app.flyers.editPrice(minor, locale) }.orEmpty()
                val useName = it.name.isBlank() || it.automaticName
                val usePrice = it.price.isBlank() || it.automaticPrice
                it.copy(recognizing = false, manualHint = name.isBlank(),
                    name = if (useName) name else it.name, price = if (usePrice) price else it.price,
                    automaticName = useName, automaticPrice = usePrice)
            }
        }
    }

    fun saveItem() = saveItem(null)

    fun finishDuplicate(item: ImportPage.Item, add: Boolean) {
        if (page.value !== item || !item.duplicate) return
        if (add) saveItem(item) else mutable.value = item.copy(duplicate = false)
    }

    fun additionShown(result: ItemAddition) {
        val opened = page.value as? ImportPage.Opened ?: return
        if (opened.addition === result) mutable.value = opened.copy(addition = null)
    }

    private fun saveItem(confirmation: ImportPage.Item?) {
        val item = page.value as? ImportPage.Item ?: return
        if (confirmation != null && item !== confirmation) return
        val form = item.form
        val price = cz.cartkit.app.flyers.manualPrice(form.price)
        if (form.needsTarget || form.name.isBlank() || (form.price.isNotEmpty() && price == null)) return
        reading?.cancel()
        val id = request
        mutable.value = ImportPage.Saving
        viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    val photo = form.image?.let { prepareSharedPhoto(app, it, form.area) }
                    try {
                        synchronized(CardStorage) {
                            if (CardStorage.restoreGeneration != form.generation) ImportPage.Notice(R.string.import_stale)
                            else {
                                val repo = CardStorage.repository(app)
                                val result = ItemPhotos(CardStorage.mediaRoot(app)).addManual(repo, form.target,
                                    form.name.trim(), price, photo?.image, photo?.thumb, allowDuplicate = photo != null || confirmation != null) {
                                    val store = form.store
                                    if (store == null) repo.createShoppingList(app.getString(R.string.list_new))
                                    else repo.createStoreList(store.name, store.id, store.chain, store.name, store.color)
                                }
                                rememberUsedList(app, result.addition.listId)
                                CardStorage.changed()
                                ImportPage.Opened(result.addition.listId, result.addition.takeIf { form.image != null })
                            }
                        }
                    } finally { photo?.discard() }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: DuplicateListItem) { ImportPage.Item(form.copy(recognizing = false), duplicate = true) }
            catch (_: Exception) {
                withContext(Dispatchers.IO) {
                    synchronized(CardStorage) {
                        if (CardStorage.restoreGeneration != form.generation) ImportPage.Notice(R.string.import_stale)
                        else {
                            val lists = try {
                                CardStorage.repository(app).shoppingLists().filterNot { it.archived }
                            } catch (_: Exception) { form.lists }
                            ImportPage.Item(form.copy(lists = lists, recognizing = false, saveFailed = true,
                                needsTarget = form.target != null && lists.none { it.id == form.target }))
                        }
                    }
                }
            }
            if (request == id) {
                if (result is ImportPage.Opened) previousList = null
                mutable.value = result
            }
        }
    }

    fun camera() {
        begin(ReturnTo.APP)
        mutable.value = ImportPage.Camera
    }

    fun scanned(scans: List<Scan>) {
        if (page.value != ImportPage.Camera) return
        val code = scans.firstOrNull { it.format == BarcodeFormat.QR_CODE } ?: return
        readQr { code.value }
    }

    fun fromPicture(uri: Uri) {
        if (page.value != ImportPage.Camera) return
        readQr {
            val bitmap = PhotoCodec.read(ImageDecoder.createSource(app.contentResolver, uri), 3200)
            try { NativeScanner().scan(bitmap).firstOrNull { it.format == BarcodeFormat.QR_CODE }?.value }
            finally { bitmap.recycle() }
        }
    }

    private fun readQr(read: () -> String?) {
        val id = request
        val generation = CardStorage.restoreGeneration
        mutable.value = ImportPage.Reading
        reading = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    read()?.let(::decodeListQr) ?: QrImport.Invalid
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { QrImport.Invalid }
            }
            if (request == id) mutable.value = when (result) {
                is QrImport.Ready -> ImportPage.Preview(result.preview, generation, id)
                QrImport.NewerVersion -> ImportPage.Notice(R.string.list_qr_newer)
                QrImport.Invalid -> ImportPage.Notice(R.string.list_qr_invalid)
                QrImport.Limit -> ImportPage.Notice(R.string.list_qr_limit)
            }
        }
    }

    suspend fun matches(preview: ImportPage.Preview, target: Uuid?): Int = withContext(Dispatchers.IO) {
        synchronized(CardStorage) { CardStorage.repository(app).importMatches(preview.list, target) }
    }

    fun confirm(preview: ImportPage.Preview, target: Uuid?, skipMatches: Boolean = true) {
        if (page.value !== preview) return
        val id = request
        mutable.value = ImportPage.Saving
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                synchronized(CardStorage) {
                    if (preview.generation != CardStorage.restoreGeneration) ImportPage.Notice(R.string.import_stale)
                    else try {
                        val repo = CardStorage.repository(app)
                        val list = repo.importList(preview.list, target, app.getString(R.string.list_imported), skipMatches)
                        CardStorage.changed()
                        ImportPage.Opened(list.id)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { ImportPage.Notice(R.string.list_failed) }
                }
            }
            if (request == id) mutable.value = result
        }
    }

    fun leaveForWidget() {
        begin(ReturnTo.APP)
        mutable.value = null
    }

    fun resumeDeferredShare(): Boolean {
        if (page.value == ImportPage.Saving) return false
        val (input, origin) = deferredShare ?: return false
        receive(input, origin)
        return true
    }

    fun close(): ReturnTo {
        if (page.value == ImportPage.Saving || resumeDeferredShare()) return ReturnTo.APP
        reading?.cancel()
        request++
        previousList?.let {
            mutable.value = it
            previousList = null
            return ReturnTo.APP
        }
        mutable.value = null
        return returnTo.also { returnTo = ReturnTo.APP }
    }
}
