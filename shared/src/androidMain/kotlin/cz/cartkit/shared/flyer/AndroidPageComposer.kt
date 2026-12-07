package cz.cartkit.shared.flyer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val COMPOSITE_JPEG_QUALITY = 90

object AndroidPageComposer : PageComposer {
    private val lock = Mutex()

    override suspend fun compose(base: ByteArray, overlay: ByteArray): ByteArray = withContext(Dispatchers.Default) {
        lock.withLock {
            var background: Bitmap? = null
            try {
                val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(base))) { d, info, _ ->
                    val size = info.size
                    checkLayers(size.width, size.height, size.width, size.height)
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    d.isMutableRequired = true
                }
                background = bitmap
                currentCoroutineContext().ensureActive()
                val layer = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(overlay))) { d, info, _ ->
                    checkLayers(bitmap.width, bitmap.height, info.size.width, info.size.height)
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
                try {
                    checkRecipe(layer.hasAlpha(), "Překryv vyžaduje alfa kanál")
                    Canvas(bitmap).drawBitmap(layer, null, Rect(0, 0, bitmap.width, bitmap.height), Paint(Paint.FILTER_BITMAP_FLAG))
                } finally {
                    layer.recycle()
                }
                currentCoroutineContext().ensureActive()
                val output = PageJpegOutput()
                checkRecipe(bitmap.compress(Bitmap.CompressFormat.JPEG, COMPOSITE_JPEG_QUALITY, output) &&
                    !output.overflowed, "Nelze uložit složenou stránku")
                output.toByteArray()
            } catch (e: CancellationException) {
                throw e
            } catch (e: RecipeError) {
                throw e
            } catch (_: IOException) {
                reject("Stránku nelze dekódovat")
            } catch (_: IllegalArgumentException) {
                reject("Chybná obrazová data")
            } catch (e: Exception) {
                throw IllegalStateException("Složená stránka není dostupná", e)
            } catch (_: OutOfMemoryError) {
                reject("Nedostatek paměti pro stránku")
            } finally {
                background?.recycle()
            }
        }
    }
}
