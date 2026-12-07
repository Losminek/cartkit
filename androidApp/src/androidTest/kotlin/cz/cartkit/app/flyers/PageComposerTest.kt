package cz.cartkit.app.flyers

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.cartkit.shared.chain.LogoPolicy
import cz.cartkit.shared.chain.RasterType
import cz.cartkit.shared.flyer.AndroidPageComposer
import cz.cartkit.shared.flyer.FailureKind
import cz.cartkit.shared.flyer.RecipeError
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PageComposerTest {
    private val color = Color.rgb(215, 160, 100)
    private fun bitmapBytes(w: Int, h: Int, overlay: Boolean, opaque: Boolean = false): ByteArray {
        val config = if (opaque) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        val bitmap = Bitmap.createBitmap(w, h, config)
        try {
            bitmap.eraseColor(if (overlay) Color.TRANSPARENT else color)
            if (overlay) Canvas(bitmap).drawRect(w * 0.4f, h * 0.4f, w * 0.6f, h * 0.6f, Paint().apply { this.color = Color.BLACK })
            val out = ByteArrayOutputStream()
            assertTrue(bitmap.compress(if (overlay) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 95, out))
            return out.toByteArray()
        } finally { bitmap.recycle() }
    }

    @Test fun composesScaledAndEqualLayersIntoViewerJpeg() = runBlocking {
        val base = bitmapBytes(200, 354, false)
        for ((w, h) in listOf(132 to 234, 200 to 354)) {
            val result = AndroidPageComposer.compose(base, bitmapBytes(w, h, true))
            assertEquals(RasterType.JPEG, LogoPolicy.type(result))
            val viewed = decodePage(result, 200)
            try {
                assertEquals(200, viewed.width)
                assertEquals(354, viewed.height)
            } finally { viewed.recycle() }
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(result, 0, result.size))
            try {
                val center = decoded.getPixel(100, 177)
                assertTrue(listOf(Color.red(center), Color.green(center), Color.blue(center)).all { it < 20 })
                val outside = decoded.getPixel(20, 20)
                assertTrue(abs(Color.red(color) - Color.red(outside)) <= 10)
                assertTrue(abs(Color.green(color) - Color.green(outside)) <= 10)
                assertTrue(abs(Color.blue(color) - Color.blue(outside)) <= 10)
            } finally { decoded.recycle() }
        }
    }

    private fun oversizedHeader(): ByteArray {
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        data.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
        fun chunk(name: String, payload: ByteArray) {
            val type = name.toByteArray(Charsets.US_ASCII)
            data.writeInt(payload.size)
            data.write(type)
            data.write(payload)
            data.writeInt(CRC32().apply { update(type); update(payload) }.value.toInt())
        }
        val header = ByteArrayOutputStream()
        DataOutputStream(header).use {
            it.writeInt(5000)
            it.writeInt(5000)
            it.write(byteArrayOf(8, 6, 0, 0, 0))
        }
        chunk("IHDR", header.toByteArray())
        val compressed = ByteArrayOutputStream()
        DeflaterOutputStream(compressed).use { it.write(0) }
        chunk("IDAT", compressed.toByteArray())
        chunk("IEND", byteArrayOf())
        return out.toByteArray()
    }

    @Test fun invalidLayersFailWithData() = runBlocking {
        val base = bitmapBytes(200, 354, false)
        val large = oversizedHeader()
        assertTrue(large.size < 512)
        val layers = listOf(bitmapBytes(132, 180, true), bitmapBytes(200, 354, true, opaque = true),
            byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), large)
        for (layer in layers) {
            try {
                AndroidPageComposer.compose(base, layer)
                fail("Expected DATA")
            } catch (e: RecipeError) {
                assertEquals(FailureKind.DATA, e.kind)
                // Odmítnutí v OnHeaderDecodedListener, ne až chyba dekódování po alokaci pixelů.
                if (layer === large) assertEquals("Rozměry stránky mimo meze", e.message)
            }
        }
    }
}
