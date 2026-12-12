package cz.cartkit.app.ocr

import android.content.Context
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.media.MAX_IMAGE_PIXELS
import cz.cartkit.shared.chain.LogoPolicy
import cz.cartkit.shared.ocr.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import android.os.Bundle
import org.junit.AssumptionViolatedException
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.Normalizer
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.time.TimeSource

internal class BenchEngine(val configs: List<OcrConfig>, val open: (Context, OcrConfig) -> OcrPort)
internal val benchEngines = mapOf("tesseract" to BenchEngine(OcrConfig.entries - OcrConfig.PRICE_LINE, ::TesseractOcr))

@RunWith(AndroidJUnit4::class)
class OcrBenchmarkTest {
    @Test fun measure() = measure(InstrumentationRegistry.getArguments())

    private fun measure(arguments: Bundle) {
        assumeTrue(arguments.getString("ocrBench") == "1")
        try {
            runBenchmark(arguments)
        } catch (_: Exception) {
            // JSON/codec exception messages can contain the untrusted input.
            throw AssertionError("OCR benchmark could not read the sample or complete measurement")
        }
    }

    private fun runBenchmark(args: Bundle) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.filesDir.canonicalFile, "ocr-bench")
        require(root == root.canonicalFile)
        val name = args.getString("ocrEngine") ?: "tesseract"
        val engine = benchEngines.getValue(name)
        val samples = JSONArray(input(root, "manifest.json").readText())
        require(samples.length() in 1..200)
        if (args.getString("ocrDump") == "1") {
            require(name == "tesseract")
            val variantId = args.getString("ocrVariant") ?: OcrConfig.production.id
            val config = listOf(OcrConfig.PRE_SPARSE, OcrConfig.PRICE_LINE).single { it.id == variantId }
            TesseractOcr(context, config).use { port ->
                writeOcrDump(root, config, samples.length()) { i ->
                    val sample = samples.getJSONObject(i)
                    val trace = BenchPasses()
                    val image = crop(root, sample)
                    val start = TimeSource.Monotonic.markNow()
                    val outcome = runBlocking { port.recognize(image, trace) }
                    val millis = start.elapsedNow().inWholeMilliseconds
                    trace.row(sampleId(sample), outcome).put("millis", millis)
                }
            }
            return
        }
        val rows = JSONArray()
        for (config in engine.configs) {
            val port = engine.open(context, config)
            try {
                for (i in 0 until samples.length()) {
                    val sample = samples.getJSONObject(i)
                    val id = sampleId(sample)
                    val image = crop(root, sample)
                    val start = TimeSource.Monotonic.markNow()
                    val outcome = runBlocking { port.recognize(image) }
                    val millis = start.elapsedNow().inWholeMilliseconds
                    val lines = (outcome as? OcrOutcome.Success)?.result?.lines.orEmpty()
                    val words = lines.flatMap { tokens(it.text) }.toSet()
                    val truth = sample.getJSONArray("nameTokens")
                    val matches = (0 until truth.length()).flatMap { tokens(truth.getString(it)) }
                        .distinct().count { it.length >= 4 && it in words }
                    rows.put(JSONObject().put("id", id).put("engine", name).put("config", config.id)
                        .put("price", PriceText.parse(lines) ?: JSONObject.NULL)
                        .put("tokens", matches).put("millis", millis))
                }
            } finally {
                (port as? AutoCloseable)?.close()
            }
        }
        val tmp = File.createTempFile("bench-", ".tmp", root)
        try {
            tmp.writeText(rows.toString())
            Files.move(tmp.toPath(), File(root, "results-" + name + ".json").toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            tmp.delete()
        }
    }

    @Test(expected = AssumptionViolatedException::class)
    fun noArgumentSkipsMeasurement() {
        measure(Bundle())
    }

    @Test(expected = AssumptionViolatedException::class)
    fun dumpAloneSkipsMeasurement() {
        measure(Bundle().apply { putString("ocrDump", "1") })
    }

    private fun sampleId(sample: JSONObject) = sample.getString("id").also {
        require(it.matches(Regex("(penny|rossmann|billa)-[0-9]{3}")))
    }

    private fun tokens(text: String) = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").split(Regex("[^\\p{L}\\p{N}]+")).filter(String::isNotEmpty)

    private fun input(root: File, path: String): File {
        val file = File(root, path).canonicalFile
        require(file.toPath().startsWith(root.toPath()) && file.isFile && file.length() in 1..8_388_608L)
        return file
    }

    @Suppress("DEPRECATION")
    private fun crop(root: File, sample: JSONObject): OcrImage {
        val file = input(root, sample.getString("image"))
        val header = ByteArray(16)
        DataInputStream(file.inputStream()).use { it.readFully(header) }
        require(LogoPolicy.type(header) != null)
        val decoder = BitmapRegionDecoder.newInstance(file.absolutePath, false) ?: error("Page decoder")
        try {
            require(decoder.width.toLong() * decoder.height <= MAX_IMAGE_PIXELS)
            val rect = sample.getJSONArray("rect")
            require(rect.length() == 4)
            val coords = DoubleArray(4) { rect.getDouble(it) }
            require(coords.all { it.isFinite() && it in 0.0..1.0 })
            val (x, y, width, height) = coords
            require(width > 0 && height > 0 && x + width <= 1.0000001 && y + height <= 1.0000001)
            val px = Rect(floor(x * decoder.width).toInt(), floor(y * decoder.height).toInt(),
                ceil((x + width) * decoder.width).toInt().coerceAtMost(decoder.width),
                ceil((y + height) * decoder.height).toInt().coerceAtMost(decoder.height))
            require(px.width().toLong() * px.height() in 1..16_000_000L)
            val bitmap = decoder.decodeRegion(px, null) ?: error("Crop decoder")
            return try { bitmap.toOcrImage() } finally { bitmap.recycle() }
        } finally {
            decoder.recycle()
        }
    }
}
