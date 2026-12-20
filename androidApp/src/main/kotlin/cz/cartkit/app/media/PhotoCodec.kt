package cz.cartkit.app.media

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Build
import androidx.core.graphics.scale
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

const val MAX_IMAGE_PIXELS = 40_000_000L
const val PHOTO_EDGE = 1600
const val THUMB_EDGE = 512
enum class PhotoProfile(val edge: Int, val quality: Int, val thumbEdge: Int, val thumbBytes: Long) {
    CARD(PHOTO_EDGE, 90, THUMB_EDGE, Long.MAX_VALUE),
    ITEM(1600, 80, 256, 50_000),
}

/** ImageDecoder applies EXIF orientation. Re-encoding pixels drops source metadata. */
object PhotoCodec {
    fun read(source: ImageDecoder.Source, edge: Int): Bitmap =
        decode(source, edge, Int.MAX_VALUE, MAX_IMAGE_PIXELS)

    internal fun readLogo(source: ImageDecoder.Source, edge: Int): Bitmap =
        decode(source, edge, 1024, 1024L * 1024)

    private fun decode(source: ImageDecoder.Source, edge: Int, maxInputEdge: Int, maxPixels: Long): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            require(w in 1..maxInputEdge && h in 1..maxInputEdge && w.toLong() * h <= maxPixels)
            val scale = minOf(1.0, edge.toDouble() / maxOf(w, h))
            decoder.setTargetSize((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }

    fun prepare(source: ImageDecoder.Source, directory: File, profile: PhotoProfile = PhotoProfile.CARD): PreparedPhoto {
        val folder = java.nio.file.Files.createTempDirectory(directory.toPath(), "photo-").toFile()
        val photo = PreparedPhoto(folder)
        try {
            val bitmap = read(source, profile.edge)
            try {
                writeJpeg(bitmap, photo.image, profile.quality)
                writeThumbnail(bitmap, photo.thumb, profile)
            } finally { bitmap.recycle() }
            return photo
        } catch (failure: Exception) {
            photo.discard()
            throw failure
        }
    }

    fun prepare(bitmap: Bitmap, directory: File, profile: PhotoProfile): PreparedPhoto {
        val photo = PreparedPhoto(java.nio.file.Files.createTempDirectory(directory.toPath(), "photo-").toFile())
        try {
            val scale = minOf(1.0, profile.edge.toDouble() / maxOf(bitmap.width, bitmap.height))
            val main = bitmap.scale((bitmap.width * scale).roundToInt().coerceAtLeast(1),
                (bitmap.height * scale).roundToInt().coerceAtLeast(1), true)
            try {
                writeJpeg(main, photo.image, profile.quality)
                writeThumbnail(main, photo.thumb, profile)
            } finally { if (main !== bitmap) main.recycle() }
            return photo
        } catch (failure: Exception) {
            photo.discard()
            throw failure
        }
    }

    private fun writeThumbnail(bitmap: Bitmap, file: File, profile: PhotoProfile) {
        var edge = profile.thumbEdge
        while (edge > 0) {
            val scale = minOf(1.0, edge.toDouble() / maxOf(bitmap.width, bitmap.height))
            val small = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).roundToInt().coerceAtLeast(1),
                (bitmap.height * scale).roundToInt().coerceAtLeast(1), true)
            try {
                for (quality in profile.quality downTo 50 step 5) {
                    writeJpeg(small, file, quality)
                    if (file.length() <= profile.thumbBytes) return
                }
            } finally { if (small !== bitmap) small.recycle() }
            edge /= 2
        }
        throw IOException("JPEG thumbnail")
    }

    private fun writeJpeg(bitmap: Bitmap, file: File, quality: Int) = file.outputStream().use {
        // A gainmap makes the JPEG encoder emit an additional HDR image and metadata.
        if (Build.VERSION.SDK_INT >= 34) bitmap.gainmap = null
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it)) throw IOException("JPEG")
    }
}

data class PreparedPhoto(private val folder: File) {
    val image get() = File(folder, "image.jpg")
    val thumb get() = File(folder, "thumb.jpg")
    fun discard() = folder.deleteRecursively()
    internal fun movedTo(directory: File) = PreparedPhoto(directory.resolve(folder.name))
    internal fun move(target: PreparedPhoto) {
        java.nio.file.Files.move(folder.toPath(), target.folder.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    }
    internal fun nameIn(directory: File) = folder.name.takeIf { folder.parentFile == directory }
}
