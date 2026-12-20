package cz.cartkit.app

import android.app.Application
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.cards.CardsViewModel
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.app.lists.widget.ItemTap
import cz.cartkit.app.lists.widget.applyTap
import cz.cartkit.shared.card.PhotoSlot
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CardPhotoPreparationTest {
    @get:Rule internal val storage = ListStorageRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private class PhotoProvider(val file: File) : ContentProvider() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?, signal: CancellationSignal?) =
            openAssetFile(uri, "r", signal)

        override fun openAssetFile(uri: Uri, mode: String, signal: CancellationSignal?): AssetFileDescriptor {
            entered.countDown()
            check(release.await(15, TimeUnit.SECONDS))
            return AssetFileDescriptor(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), 0, file.length())
        }

        override fun onCreate() = true
        override fun getType(uri: Uri) = "image/png"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = error("read only")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = error("read only")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("read only")
    }

    private fun duringRead(block: (ViewModelStore) -> Unit): CardsViewModel {
        val image = storage.root.resolve("input.png")
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        try { image.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
        finally { bitmap.recycle() }
        val provider = PhotoProvider(image)
        val resolver = ContentResolver.wrap(provider)
        val app = object : Application() {
            init { attachBaseContext(instrumentation.targetContext.applicationContext) }
            override fun getContentResolver() = resolver
        }
        val store = ViewModelStore()
        val model = CardsViewModel(app, null)
        try {
            instrumentation.runOnMainSync {
                ViewModelProvider.create(store, viewModelFactory { initializer { model } })[CardsViewModel::class]
                model.begin()
                model.photo(Uri.parse("content://cartkit.test/photo"), PhotoSlot.FRONT)
            }
            assertTrue(provider.entered.await(5, TimeUnit.SECONDS))
            assertTrue(model.state.value.busy)
            block(store)
        } finally {
            provider.release.countDown()
            runBlocking { withTimeout(10_000) { model.state.first { !it.busy } } }
            instrumentation.runOnMainSync { store.clear() }
        }
        return model
    }

    @Test fun widgetTapCommitsWhilePhotoReaderIsBlocked() {
        val list = storage.repo.createShoppingList("Výlet")
        val item = storage.repo.createListItem(list.id, "Čaj")
        val executor = Executors.newSingleThreadExecutor()
        try {
            val model = duringRead {
                val tap = executor.submit<Boolean> {
                    synchronized(CardStorage) { applyTap(storage.repo, ItemTap(1, list.id, item.id, true), list.id) }
                }
                assertTrue(tap.get(3, TimeUnit.SECONDS))
                assertTrue(storage.repo.listItem(item.id)!!.checked)
            }
            assertNull(model.state.value.error)
            assertNotNull(model.state.value.draft?.prepared?.get(PhotoSlot.FRONT))
        } finally { executor.shutdownNow() }
    }

    @Test fun clearingViewModelDuringPhotoReadDiscardsPreparedFiles() {
        duringRead { store -> instrumentation.runOnMainSync { store.clear() } }
        assertArrayEquals(emptyArray<String>(), storage.root.resolve("card-drafts").list())
    }
}
