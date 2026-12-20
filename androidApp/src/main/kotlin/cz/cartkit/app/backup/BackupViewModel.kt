package cz.cartkit.app.backup

import android.app.Application
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cz.cartkit.app.*
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.media.TransferPhotoCodec
import cz.cartkit.shared.backup.*
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.nio.file.Files
import java.time.ZoneId
import kotlin.time.Clock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal data class Preview(val merged: RestorePlan?, val replacement: RestorePlan?, val data: ImportedData, val scratch: File,
    val mergeIssue: ImportIssue? = null)
internal data class TransferState(val busy: Boolean = false, val preview: Preview? = null,
    val message: Int? = null, val omittedPhotos: Int = 0, val reading: Boolean = false)

internal fun exportMessage(issue: ExportIssue) = when (issue) {
    ExportIssue.ENTRY_COUNT -> R.string.export_too_many_files
    ExportIssue.PHOTO_SIZE -> R.string.export_photo_size
    ExportIssue.ARCHIVE_SIZE -> R.string.export_archive_size
    ExportIssue.DATA_SIZE -> R.string.export_data_size
    ExportIssue.ENTITY_COUNT -> R.string.export_entity_count
    ExportIssue.MISSING_ITEM_PHOTO -> R.string.export_missing_item_photo
}

class BackupViewModel(private val app: Application) : AndroidViewModel(app) {
    private val repo get() = CardStorage.repository(app)
    internal val history = combine(app.backupHistory.data, CardStorage.version) { prefs, _ ->
        prefs[lastFullBackup] to (repo.cards().isNotEmpty() || repo.shoppingLists().isNotEmpty())
    }.flowOn(Dispatchers.IO).catch { if (it !is IOException) throw it }

    private val own = NativeZipFormat(TransferPhotoCodec, Clock.System)
    private fun format(catima: Boolean): BackupFormat<File, ImportedData> =
        if (catima) CatimaFormat(TransferPhotoCodec, Clock.System, ZoneId.systemDefault()) else own
    private val mutable = MutableStateFlow(TransferState())
    internal val state = mutable.asStateFlow()
    private fun scratch() = Files.createTempDirectory(CardStorage.photoScratch(app).toPath(), "saf-").toFile()

    private var transferJob: Job? = null

    private fun launchTransfer(limitMessage: Int = R.string.import_limit, reading: Boolean = false, block: suspend () -> Unit) {
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true, reading = reading, message = null, omittedPhotos = 0) }
        transferJob = viewModelScope.launch {
            try { withContext(Dispatchers.IO) { block() } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val message = if (e is ExportFailure) exportMessage(e.reason) else when ((e as? ImportFailure)?.issue) {
                    ImportIssue.ENCRYPTED -> R.string.import_encrypted
                    ImportIssue.VERSION -> R.string.import_version
                    ImportIssue.LIMIT -> limitMessage
                    ImportIssue.SYNC_RANGE -> R.string.import_sync_range
                    ImportIssue.HASH -> R.string.import_hash
                    ImportIssue.PHOTO_METADATA -> R.string.import_photo_metadata
                    ImportIssue.PATH, ImportIssue.RELATION, ImportIssue.FORMAT, ImportIssue.IMAGE -> R.string.import_invalid
                    ImportIssue.STALE -> R.string.import_stale
                    else -> R.string.transfer_failed
                }
                mutable.update { it.copy(message = message) }
            } finally {
                mutable.update { it.copy(busy = false, reading = false) }
            }
        }
    }

    fun export(uri: Uri, forCatima: Boolean) = export(forCatima, writeDocument = { zip ->
        val descriptor = app.contentResolver.openFileDescriptor(uri, "wt") ?: throw IOException()
        ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { out ->
            try {
                zip.inputStream().use { it.copyTo(out) }
                out.flush()
            } catch (e: Exception) {
                runCatching { descriptor.closeWithError("Export failed") }
                throw e
            }
        }
    })

    internal fun export(forCatima: Boolean, writeDocument: (File) -> Unit, now: () -> Long = System::currentTimeMillis,
                        record: suspend (Long) -> Unit = { time -> app.backupHistory.edit { it[lastFullBackup] = time } }) =
        launchTransfer(R.string.export_limit) {
        val dir = scratch()
        try {
            val zip = dir.resolve("export.zip")
            val (stamp, omitted) = synchronized(CardStorage) {
                val time = now()
                val snapshot = repo.snapshot()
                val version = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
                time to format(forCatima).export(snapshot, CardStorage.mediaRoot(app), dir, zip, version)
            }
            writeDocument(zip)
            if (!forCatima) {
                try { withContext(NonCancellable) { record(stamp) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* The output document has already closed successfully. */ }
            }
            mutable.update { it.copy(message = if (omitted == 0) R.string.export_complete else R.string.export_omitted_photos,
                omittedPhotos = omitted) }
        } finally { dir.deleteRecursively() }
    }

    fun cancelRead() {
        if (mutable.value.reading) transferJob?.cancel()
    }

    fun read(uri: Uri, fromCatima: Boolean) = read(fromCatima) { signal ->
        val descriptor = app.contentResolver.openAssetFileDescriptor(uri, "r", signal) ?: throw IOException()
        try {
            descriptor.createInputStream() // The stream owns the descriptor and respects its offset and length.
        } catch (e: IOException) {
            descriptor.close()
            throw e
        }
    }

    internal fun read(fromCatima: Boolean, open: (CancellationSignal) -> InputStream) = launchTransfer(reading = true) {
        val dir = scratch()
        var keep = false
        try {
            val input = dir.resolve("input")
            coroutineScope {
                val signal = CancellationSignal()
                val reader = async { copyInput(open(signal), input) }
                try {
                    reader.await()
                } finally {
                    // This IO coroutine can signal the provider even before a stream exists.
                    if (!isActive) signal.cancel()
                }
            }
            withContext(Dispatchers.Main.immediate) { mutable.update { it.copy(reading = false) } }
            val local = synchronized(CardStorage) { repo.snapshot() }
            val data = format(fromCatima).read(input, dir, local)
            val now = Clock.System.now().toEpochMilliseconds()
            val replacement = if (fromCatima) null else planRestore(local, data.snapshot, true, now)
            var mergeIssue: ImportIssue? = null
            val merged = try { planRestore(local, data.snapshot, false, now) }
            catch (e: ImportFailure) {
                if (replacement == null) throw e
                mergeIssue = e.issue
                null
            }
            val preview = Preview(merged, replacement, data, dir, mergeIssue)
            withContext(Dispatchers.Main.immediate) {
                mutable.update { it.copy(preview = preview) }
                keep = true
            }
        } finally { if (!keep) dir.deleteRecursively() }
    }

    private suspend fun copyInput(stream: InputStream, input: File) = coroutineScope {
        stream.use { source ->
            val reader = launch {
                input.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (isActive) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > ImportLimits.INPUT) throw ImportFailure(ImportIssue.LIMIT)
                        output.write(buffer, 0, count)
                    }
                }
            }
            // Cancellation interrupts join on IO. Closing the source releases a blocked reader
            // before coroutineScope waits for it and the caller removes the scratch directory.
            reader.join()
        }
    }

    fun clearCompletion() {
        mutable.update { if (it.message == R.string.import_complete) it.copy(message = null) else it }
    }

    fun discard() {
        if (mutable.value.busy) return
        val old = mutable.value.preview ?: return
        mutable.update { it.copy(preview = null) }
        viewModelScope.launch(Dispatchers.IO) { old.scratch.deleteRecursively() }
    }

    fun confirm(replace: Boolean) = launchTransfer {
        val preview = mutable.value.preview ?: return@launchTransfer
        try {
            val cleaned = synchronized(CardStorage) {
                // Cache clearing takes this same lock. A toggle cannot clear the cache and then
                // have an older preference snapshot put the images back.
                val plan = requireNotNull(if (replace) preview.replacement else preview.merged)
                RestoreFiles(CardStorage.mediaRoot(app), repo).apply(plan, preview.data, replace).also { CardStorage.restored() }
            }
            mutable.update { it.copy(message = if (cleaned) R.string.import_complete else R.string.import_cleanup) }
        } finally {
            mutable.update { it.copy(preview = null) }
            preview.scratch.deleteRecursively()
        }
    }

    override fun onCleared() {
        // A published preview owns its directory. An in-flight confirmation can still be using it.
        mutable.value.preview?.scratch?.let { dir -> transferJob?.invokeOnCompletion { dir.deleteRecursively() } }
        super.onCleared()
    }
}
