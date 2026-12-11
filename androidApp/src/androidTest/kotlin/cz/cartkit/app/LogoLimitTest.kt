package cz.cartkit.app

import android.graphics.ImageDecoder
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.cartkit.app.media.PhotoCodec
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LogoLimitTest {
    // A one-bit PNG needs one scanline of working memory even at the full input limit.
    private fun source(width: Int, height: Int): ImageDecoder.Source {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { png ->
            png.writeLong(-8552249625308161526L)
            fun chunk(type: String, data: ByteArray) {
                val name = type.toByteArray(Charsets.US_ASCII)
                png.writeInt(data.size)
                png.write(name)
                png.write(data)
                png.writeInt(CRC32().apply { update(name); update(data) }.value.toInt())
            }
            val header = ByteBuffer.allocate(13).putInt(width).putInt(height)
                .put(byteArrayOf(1, 0, 0, 0, 0))
            chunk("IHDR", header.array())
            val compressed = ByteArrayOutputStream()
            DeflaterOutputStream(compressed).use { deflater ->
                val row = ByteArray(1 + (width + 7) / 8)
                repeat(height) { deflater.write(row) }
            }
            chunk("IDAT", compressed.toByteArray())
            chunk("IEND", byteArrayOf())
        }
        return ImageDecoder.createSource(ByteBuffer.wrap(bytes.toByteArray()))
    }

    @Test fun exactEdgeAndPixelLimitsAreAccepted() {
        for ((width, height) in listOf(1024 to 976, 1024 to 1024)) {
            val bitmap = PhotoCodec.readLogo(source(width, height), 512)
            try {
                assertEquals(512, bitmap.width)
                assertEquals(if (width == height) 512 else 488, bitmap.height)
            } finally { bitmap.recycle() }
        }
    }

    @Test fun excessPixelsOrEdgeRejectedByHeaderListener() {
        for ((width, height) in listOf(100 to 1025, 1025 to 100)) {
            val input = source(width, height)
            try {
                PhotoCodec.readLogo(input, 512).recycle()
                fail("Accepted ${width}x$height")
            } catch (_: IllegalArgumentException) { /* Input dimensions rejected. */ }
        }
    }
}
