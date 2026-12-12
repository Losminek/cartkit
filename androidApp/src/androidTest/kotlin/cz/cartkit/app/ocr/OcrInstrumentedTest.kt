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
                val trace = if (size == 36) BenchPasses() else null
                val outcome = if (trace == null) port.recognize(image) else port.recognize(image, trace)
                val lines = (outcome as OcrOutcome.Success).result.lines
                if (trace != null) {
                    val row = trace.row("billa-001", outcome)
                    assertFalse(row.getBoolean("inverted"))
                    val scaled = Preprocessing.apply(image, OcrConfig.PRE)
                    assertEquals(scaled.width, row.getInt("width"))
                    assertEquals(scaled.height, row.getInt("height"))
                    val saved = row.getJSONArray("lines")
                    assertEquals(lines.map { it.text }, (0 until saved.length()).map { saved.getJSONObject(it).getString("text") })
                    val words = row.getJSONArray("words")
                    assertTrue(words.length() > 0)
                    for (i in 0 until words.length()) {
                        val word = words.getJSONObject(i)
                        assertTrue(word.getInt("lineHeight") > 0)
                        assertTrue(word.getDouble("confidence") in 0.0..100.0)
                        assertEquals(4, word.getJSONArray("box").length())
                        val symbols = word.getJSONArray("symbols")
                        assertTrue(symbols.length() > 0)
                        for (j in 0 until symbols.length()) {
                            val symbol = symbols.getJSONObject(j)
                            assertTrue(symbol.getString("text").isNotEmpty())
                            assertEquals(4, symbol.getJSONArray("box").length())
                        }
                    }
                }
                assertTrue("size=" + size, lines.any { it.text.contains("rohlík", ignoreCase = true) })
                assertEquals(1290L, PriceText.parse(lines))
            }
            val blank = OcrImage(600, 400, ByteArray(240000) { -1 })
            assertTrue((port.recognize(blank) as OcrOutcome.Success).result.lines.isEmpty())
        }
    }

    @Test fun samePortReadsLettersAfterNumericRegion() = runBlocking {
        fun image(text: String): OcrImage {
            val bitmap = Bitmap.createBitmap(560, 180, Bitmap.Config.ARGB_8888)
            return try {
                val canvas = Canvas(bitmap)
                canvas.drawColor(Color.WHITE)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 64f }
                canvas.drawText(text, 40f, 115f, paint)
                bitmap.toOcrImage()
            } finally {
                bitmap.recycle()
            }
        }
        TesseractOcr(context).use { port ->
            val passes = BenchPasses()
            val first = port.recognize(image("52"), passes)
            assertTrue(first is OcrOutcome.Success)
            assertTrue("Expected a completed numeric reread", passes.row("billa-001", first).has("priceRegion"))
            val next = port.recognize(image("Produkt")) as OcrOutcome.Success
            assertTrue(next.result.lines.any { it.text.contains("Produkt", ignoreCase = true) })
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
