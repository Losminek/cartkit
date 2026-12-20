package cz.cartkit.app.lists

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.media.MAX_IMAGE_PIXELS
import cz.cartkit.app.media.PhotoCodec
import cz.cartkit.app.media.PhotoProfile
import cz.cartkit.app.ocr.TesseractOcr
import cz.cartkit.app.ocr.toOcrImage
import cz.cartkit.shared.chain.LogoPolicy
import cz.cartkit.shared.chain.RasterType
import cz.cartkit.shared.flyer.NormRect
import cz.cartkit.shared.model.ShoppingList
import cz.cartkit.shared.ocr.OcrOutcome
import cz.cartkit.shared.ocr.OcrSuggestion
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive

// Limit the encoded input before passing it to the native decoder (which also caps pixels).
internal const val MAX_SHARED_IMAGE = 20 * 1024 * 1024
internal data class SharedItemForm(val image: Bitmap?, val lists: List<ShoppingList>, val stores: List<StoreOption>,
    val target: Uuid?, val store: StoreOption?, val name: String, val generation: Long, val price: String = "",
    val area: NormRect = NormRect(0.0, 0.0, 1.0, 1.0), val recognizing: Boolean = false, val manualHint: Boolean = false,
    val automaticName: Boolean = false, val automaticPrice: Boolean = false,
    val saveFailed: Boolean = false, val needsTarget: Boolean = false)

private fun Application.listUsage() = getSharedPreferences("list-usage", android.content.Context.MODE_PRIVATE)
internal fun rememberUsedList(app: Application, id: Uuid) {
    // The preference is a UI hint; a committed purchase-list edit must still report success.
    try { app.listUsage().edit().putString("last", id.toString()).apply() }
    catch (_: RuntimeException) { }
}
internal fun lastUsedList(app: Application) = app.listUsage().getString("last", null)

private fun sharedImageType(mime: String?) = when (mime) {
    "image/png" -> RasterType.PNG
    "image/jpeg" -> RasterType.JPEG
    "image/webp" -> RasterType.WEBP
    else -> throw IllegalArgumentException()
}

internal fun sharedImageBytes(stream: InputStream, mime: String?, limit: Int = MAX_SHARED_IMAGE,
                              checkActive: () -> Unit = {}): ByteArray {
    val type = sharedImageType(mime)
    val buffer = ByteArray(8192)
    val bytes = ByteArrayOutputStream()
    var checked = false
    while (true) {
        checkActive()
        val left = limit - bytes.size()
        val count = stream.read(buffer, 0, minOf(buffer.size, left + 1))
        if (count < 0) break
        require(count in 1..left)
        bytes.write(buffer, 0, count)
        if (!checked && bytes.size() >= 12) {
            require(LogoPolicy.type(bytes.toByteArray()) == type)
            checked = true
        }
    }
    return bytes.toByteArray().also { require(LogoPolicy.type(it) == type) }
}

internal suspend fun readSharedImage(app: Application, uri: Uri): Bitmap {
    require(uri.isExternalImage(app.packageName))
    val context = currentCoroutineContext()
    val resolver = app.contentResolver
    val mime = resolver.getType(uri)
    sharedImageType(mime)
    var opened: InputStream? = null
    val bytes = try {
        runInterruptible(Dispatchers.IO) { opened = requireNotNull(resolver.openInputStream(uri)) }
        val stream = requireNotNull(opened)
        coroutineScope {
            val reader = async(Dispatchers.IO) { sharedImageBytes(stream, mime, checkActive = context::ensureActive) }
            try { reader.await() } finally { if (!isActive) stream.close() }
        }
    } finally { opened?.close() }
    context.ensureActive()
    return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        val width = info.size.width
        val height = info.size.height
        val pixels = width.toLong() * height
        require(width > 0 && height > 0 && pixels <= MAX_IMAGE_PIXELS)
        val maxPixels = 4_000_000
        if (pixels > maxPixels) {
            val scale = sqrt(maxPixels.toDouble() / pixels)
            val w = (width * scale).toInt().coerceIn(1, maxPixels)
            val h = (height * scale).toInt().coerceIn(1, maxPixels / w)
            decoder.setTargetSize(w, h)
        }
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
}

private inline fun <T> withCrop(bitmap: Bitmap, area: NormRect, block: (Bitmap) -> T): T {
    val x = floor(area.left * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
    val y = floor(area.top * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
    val right = ceil((area.left + area.width) * bitmap.width).toInt().coerceIn(x + 1, bitmap.width)
    val bottom = ceil((area.top + area.height) * bitmap.height).toInt().coerceIn(y + 1, bitmap.height)
    val region = Bitmap.createBitmap(bitmap, x, y, right - x, bottom - y)
    return try { block(region) } finally { if (region !== bitmap) region.recycle() }
}

internal suspend fun suggestSharedItem(app: Application, image: Bitmap, area: NormRect): OcrSuggestion? {
    val pixels = withCrop(image, area) { it.toOcrImage() }
    TesseractOcr(app).use { engine ->
        return (engine.recognize(pixels) as? OcrOutcome.Success)?.let { OcrSuggestion.from(it.result) }
    }
}

internal fun prepareSharedPhoto(app: Application, image: Bitmap, area: NormRect) = withCrop(image, area) {
    PhotoCodec.prepare(it, CardStorage.photoScratch(app), PhotoProfile.ITEM)
}
