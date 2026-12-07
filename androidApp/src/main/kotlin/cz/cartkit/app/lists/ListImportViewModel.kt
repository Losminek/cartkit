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
    data object Camera : ImportPage
    data class Preview(val list: ListPreview, val generation: Long) : ImportPage
    data object Saving : ImportPage
    data class Notice(val message: Int) : ImportPage
    data class Opened(val id: Uuid) : ImportPage
}

internal class ListImportViewModel(private val app: Application) : AndroidViewModel(app) {
    private val mutable = MutableStateFlow<ImportPage?>(null)
    val page = mutable.asStateFlow()
    private var returnTo = ReturnTo.APP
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
        if (input !is IncomingList.Text) {
            mutable.value = ImportPage.Notice(R.string.list_text_too_long)
            return
        }
        mutable.value = ImportPage.Reading
        val generation = CardStorage.restoreGeneration
        reading = viewModelScope.launch {
            val result = withContext(Dispatchers.Default) { importText(input.value) }
            if (request == id) mutable.value = when (result) {
                is TextImport.Ready -> ImportPage.Preview(result.preview, generation)
                TextImport.Empty -> ImportPage.Notice(R.string.list_nothing_to_import)
                TextImport.TooMany -> ImportPage.Notice(R.string.list_too_many_items)
                TextImport.TooLong -> ImportPage.Notice(R.string.list_text_too_long)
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
                is QrImport.Ready -> ImportPage.Preview(result.preview, generation)
                QrImport.NewerVersion -> ImportPage.Notice(R.string.list_qr_newer)
                QrImport.Invalid -> ImportPage.Notice(R.string.list_qr_invalid)
                QrImport.Limit -> ImportPage.Notice(R.string.list_qr_limit)
            }
        }
    }

    fun confirm(preview: ImportPage.Preview, target: Uuid?) {
        if (page.value !== preview) return
        val id = request
        mutable.value = ImportPage.Saving
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                synchronized(CardStorage) {
                    if (preview.generation != CardStorage.restoreGeneration) ImportPage.Notice(R.string.import_stale)
                    else try {
                        val repo = CardStorage.repository(app)
                        val list = repo.importList(preview.list, target, app.getString(R.string.list_imported))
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
        mutable.value = null
        return returnTo.also { returnTo = ReturnTo.APP }
    }
}
