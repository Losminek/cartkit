package cz.cartkit.app

import android.app.Application
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.backup.BackupViewModel
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.app.media.TransferPhotoCodec
import cz.cartkit.shared.backup.NativeZipFormat
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BackupDocumentReadTest {
    @get:Rule internal val storage = ListStorageRule { it.createShoppingList("Výlet") }
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as Application

    private fun archive(): ByteArray {
        val zip = storage.root.resolve("backup.zip")
        NativeZipFormat(TransferPhotoCodec, Clock.System).export(storage.repo.snapshot(), storage.root,
            storage.root, zip, "test", false)
        return zip.readBytes()
    }

    private fun awaitIdle(model: BackupViewModel) = runBlocking {
        withTimeout(5_000) { model.state.first { !it.busy } }
    }

    @Test fun cancelDuringProviderOpenReleasesScratchAndAllowsImmediateRestore() {
        val before = storage.repo.snapshot()
        val bytes = archive()
        val document = storage.root.resolve("container")
        document.writeBytes(byteArrayOf(1) + bytes + byteArrayOf(2))
        val provider = DocumentProvider(document)
        val resolver = ContentResolver.wrap(provider)
        val application = object : Application() {
            init { attachBaseContext(app) }
            override fun getContentResolver() = resolver
        }
        val model = BackupViewModel(application)
        val scratch = CardStorage.photoScratch(application)
        val uri = Uri.parse("content://cartkit.test/blocked")
        try {
            instrumentation.runOnMainSync { model.read(uri, false) }
            assertTrue(provider.entered.await(5, TimeUnit.SECONDS))
            assertTrue(model.state.value.reading)
            assertTrue(scratch.listFiles()!!.single().isDirectory)
            val idle = runBlocking {
                withTimeout(1_000) {
                    withContext(Dispatchers.Main) { model.cancelRead() }
                    model.state.first { !it.busy }
                }
            }
            assertEquals(0L, provider.cancelled.count)
            assertFalse(idle.reading)
            assertNull(idle.message)
            assertNull(idle.preview)
            assertArrayEquals(emptyArray<String>(), scratch.list())
            assertEquals(before, storage.repo.snapshot())

            instrumentation.runOnMainSync { model.read(uri.buildUpon().path("/slice").build(), false) }
            val preview = checkNotNull(awaitIdle(model).preview)
            assertArrayEquals(bytes, preview.scratch.resolve("input").readBytes())
            assertEquals(before, storage.repo.snapshot())
        } finally {
            provider.release.countDown()
            awaitIdle(model)
        }
    }

    @Test fun previewPreparationIsBusyAfterReadingHasFinished() {
        val model = BackupViewModel(app)
        val closed = CountDownLatch(1)
        val input = object : ByteArrayInputStream(archive()) {
            override fun close() { closed.countDown() }
        }
        try {
            // Hold the preview at its DB snapshot so the end of reading is observable.
            synchronized(CardStorage) {
                instrumentation.runOnMainSync { model.read(fromCatima = false) { input } }
                assertTrue(closed.await(5, TimeUnit.SECONDS))
                runBlocking { withTimeout(1_000) { model.state.first { it.busy && !it.reading } } }
                instrumentation.runOnMainSync { model.cancelRead() } // Stale UI click during preparation.
            }
            val idle = awaitIdle(model)
            assertNull(idle.message)
            assertNotNull(idle.preview)
        } finally {
            awaitIdle(model)
        }
    }

    private class DocumentProvider(private val document: File) : ContentProvider() {
        val entered = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val release = CountDownLatch(1)

        override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?, signal: CancellationSignal?) =
            openAssetFile(uri, "r", signal)

        override fun openAssetFile(uri: Uri, mode: String, signal: CancellationSignal?): AssetFileDescriptor {
            if (uri.lastPathSegment == "blocked") {
                signal?.setOnCancelListener {
                    cancelled.countDown()
                    release.countDown()
                }
                entered.countDown()
                release.await()
                signal?.throwIfCanceled()
                throw IOException()
            }
            return AssetFileDescriptor(ParcelFileDescriptor.open(document, ParcelFileDescriptor.MODE_READ_ONLY),
                1L, document.length() - 2)
        }

        override fun onCreate() = true
        override fun getType(uri: Uri) = "application/zip"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = error("read only")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = error("read only")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("read only")
    }
}
