package cz.cartkit.app.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import cz.cartkit.shared.backup.*
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

object TransferPhotoCodec : TransferImages {
    private const val CATIMA_EDGE = 1024
    override fun inspect(file: File, maxEdge: Int) {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        val w = options.outWidth
        val h = options.outHeight
        if (w <= 0 || h <= 0 || w.toLong() * h > ImportLimits.PIXELS || maxOf(w, h) > maxEdge)
            throw ImportFailure(ImportIssue.IMAGE)
        try { PhotoCodec.read(ImageDecoder.createSource(file), THUMB_EDGE).recycle() }
        catch (_: IOException) { throw ImportFailure(ImportIssue.IMAGE) }
    }

    override fun prepare(source: File, image: File, thumbnail: File) {
        inspect(source, Int.MAX_VALUE)
        val photo = PhotoCodec.prepare(ImageDecoder.createSource(source), requireNotNull(image.parentFile))
        try {
            photo.image.copyTo(image, overwrite = true)
            photo.thumb.copyTo(thumbnail, overwrite = true)
        } finally { photo.discard() }
    }

    override fun png(source: File, output: File) {
        val bitmap = PhotoCodec.read(ImageDecoder.createSource(source), CATIMA_EDGE)
        try { writePng(bitmap, output) } finally { bitmap.recycle() }
    }

    fun logo(bytes: ByteArray, output: File) {
        val image = PhotoCodec.readLogo(ImageDecoder.createSource(ByteBuffer.wrap(bytes)))
        try {
            writePng(image, output)
            var current = image
            try {
                while (output.length() > cz.cartkit.shared.chain.LogoPolicy.MAX_BYTES) {
                    val smaller = Bitmap.createScaledBitmap(current, maxOf(1, current.width / 2), maxOf(1, current.height / 2), true)
                    if (current !== image) current.recycle()
                    current = smaller
                    writePng(current, output)
                }
            } finally { if (current !== image) current.recycle() }
        } finally { image.recycle() }
    }

    private fun writePng(bitmap: Bitmap, output: File) = output.outputStream().use {
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("PNG")
    }
}
