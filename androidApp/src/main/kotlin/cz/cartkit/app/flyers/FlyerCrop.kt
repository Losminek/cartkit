package cz.cartkit.app.flyers

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Rect
import cz.cartkit.app.media.MAX_IMAGE_PIXELS
import cz.cartkit.shared.chain.LogoPolicy
import cz.cartkit.shared.flyer.NormRect
import cz.cartkit.shared.flyer.PAGE_IMAGE_BYTES
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.floor

internal fun requirePageDimensions(width: Int, height: Int) {
    require(width in 1..8192 && height in 1..8192 && width.toLong() * height <= MAX_IMAGE_PIXELS)
}

internal fun cropSample(width: Int, height: Int): Int {
    requirePageDimensions(width, height)
    var sample = 1
    while (((width.toLong() + sample - 1) / sample) * ((height.toLong() + sample - 1) / sample) > 4_000_000)
        sample *= 2
    return sample
}

private fun cropRect(area: NormRect, width: Int, height: Int): Rect = Rect(
    floor(area.left.toFloat() * width).toInt().coerceIn(0, width),
    floor(area.top.toFloat() * height).toInt().coerceIn(0, height),
    ceil((area.left + area.width).toFloat() * width).toInt().coerceIn(0, width),
    ceil((area.top + area.height).toFloat() * height).toInt().coerceIn(0, height),
).also { require(!it.isEmpty) }

/** The cache port supplies the bounded, encoded page file. */
@Suppress("DEPRECATION")
internal fun decodeCrop(bytes: ByteArray, area: NormRect): Bitmap {
    require(bytes.size <= PAGE_IMAGE_BYTES)
    val format = requireNotNull(LogoPolicy.type(bytes))
    if (useDisplayDecoder(bytes, format)) {
        // ImageDecoder supplies the displayed dimensions and applies the platform's
        // orientation before cropping, including formats where it ignores the EXIF tag.
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            requirePageDimensions(w, h)
            var targetWidth = w
            var targetHeight = h
            var rect = cropRect(area, w, h)
            var sample = cropSample(rect.width(), rect.height())
            while (sample > 1) {
                targetWidth = (targetWidth + sample - 1) / sample
                targetHeight = (targetHeight + sample - 1) / sample
                rect = cropRect(area, targetWidth, targetHeight)
                sample = cropSample(rect.width(), rect.height())
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(targetWidth, targetHeight)
            decoder.crop = rect
        }
    }

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    requirePageDimensions(bounds.outWidth, bounds.outHeight)
    val rect = cropRect(area, bounds.outWidth, bounds.outHeight)
    val options = BitmapFactory.Options().apply {
        inSampleSize = cropSample(rect.width(), rect.height())
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val decoder = requireNotNull(BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false))
    return try { requireNotNull(decoder.decodeRegion(rect, options)) } finally { decoder.recycle() }
}

/** A cancelled viewer transfer can fall back while the editor is still active.
 * Cancellation of the editor itself must propagate, so a dismissed draft stays dismissed. */
internal suspend fun <T> optionalHd(read: suspend () -> T?): T? = try { read() }
catch (e: kotlinx.coroutines.CancellationException) { kotlinx.coroutines.currentCoroutineContext().ensureActive(); null }
catch (_: Exception) { null }
