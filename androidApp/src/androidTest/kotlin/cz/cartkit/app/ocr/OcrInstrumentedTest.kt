package cz.cartkit.app.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.shared.ocr.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OcrInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun recognizesAllThreeSizesAndBlankPage() = runBlocking {
        TesseractOcr(context, OcrConfig.PRE).use { port ->
            for (size in listOf(24, 36, 48)) {
                val bitmap = Bitmap.createBitmap(650, 200, Bitmap.Config.ARGB_8888)
                val image = try {
                    val canvas = Canvas(bitmap)
                    canvas.drawColor(Color.rgb(255, 246, 202))
                    val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size.toFloat(); color = Color.BLACK }
                    canvas.drawText("Testovací rohlík", 30f, 70f, ink)
                    canvas.drawText("12,90", 30f, 150f, ink)
                    bitmap.toOcrImage()
                } finally {
                    bitmap.recycle()
                }
                val lines = (port.recognize(image) as OcrOutcome.Success).result.lines
                assertTrue("size=" + size, lines.any { it.text.contains("rohlík", ignoreCase = true) })
                assertEquals(1290L, PriceText.parse(lines))
            }
            val blank = OcrImage(600, 400, ByteArray(240000) { -1 })
            assertTrue((port.recognize(blank) as OcrOutcome.Success).result.lines.isEmpty())
        }
    }

    @Test fun cancellationReturnsWithinOneSecond() = runBlocking {
        val bitmap = Bitmap.createBitmap(2400, 2000, Bitmap.Config.ARGB_8888)
        val image = try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 32f }
            for (y in 40..1980 step 40) for (x in 10..2150 step 300)
                canvas.drawText("Testovací rohlík", x.toFloat(), y.toFloat(), paint)
            bitmap.toOcrImage()
        } finally {
            bitmap.recycle()
        }
        TesseractOcr(context, OcrConfig.RAW).use { port ->
            val observed = CompletableDeferred<OcrOutcome>()
            val job = launch(start = CoroutineStart.UNDISPATCHED) { observed.complete(port.recognize(image)) }
            delay(100)
            job.cancel()
            assertEquals(OcrOutcome.Failure(OcrFailure.CANCELLED), withTimeout(1_000) { observed.await() })
        }
    }
}
