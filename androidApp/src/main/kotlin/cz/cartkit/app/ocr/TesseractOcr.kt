package cz.cartkit.app.ocr

import android.content.Context
import com.googlecode.tesseract.android.TessBaseAPI
import cz.cartkit.shared.flyer.NormRect
import cz.cartkit.shared.ocr.*
import kotlin.math.roundToInt
import kotlin.time.TimeMark
import kotlin.time.TimeSource

class TesseractOcr(context: Context, config: OcrConfig = OcrConfig.PRE_SPARSE) : OcrPort, AutoCloseable {
    private val serial = context.applicationContext.let { app ->
        val directory = app.noBackupFilesDir
        val assets = app.assets
        SerialOcr(TesseractEngine(directory, TessdataInstaller(directory) { assets.open(it) }, config))
    }
    override suspend fun recognize(image: OcrImage) = serial.recognize(image)
    override fun close() = serial.close()
}

private class TesseractEngine(private val directory: java.io.File, private val models: TessdataInstaller,
                              private val config: OcrConfig) : BlockingOcr {
    // Accessed only on the process-wide OCR worker.
    private companion object { var owner: TesseractEngine? = null }
    private var api: TessBaseAPI? = null
    private val cancelled = OcrOutcome.Failure(OcrFailure.CANCELLED)

    override fun recognize(image: OcrImage, call: OcrCall): OcrOutcome {
        val start = TimeSource.Monotonic.markNow()
        val pixels = Preprocessing.apply(image, config)
        if (call.cancelled) return cancelled
        val engine = api ?: initialize() ?: return OcrOutcome.Failure(OcrFailure.ENGINE)
        if (call.cancelled) return cancelled
        engine.setPageSegMode(if (config == OcrConfig.PRE_SPARSE) TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT
            else TessBaseAPI.PageSegMode.PSM_AUTO)
        val passes = if (config == OcrConfig.RAW) listOf(false) else Preprocessing.polarities(image)
        return recognizePasses(passes, call, start) { invert ->
            recognizePass(engine, if (invert) Preprocessing.inverted(pixels) else pixels, call)
        }
    }

    private fun recognizePass(engine: TessBaseAPI, pixels: OcrImage, call: OcrCall): OcrResult? {
        try {
            engine.setImage(pixels.gray, pixels.width, pixels.height, 1, pixels.width)
            if (!call.register(engine::stop)) return null
            // This call runs recognition. A blank page has no line to position an iterator on.
            val hasText = !engine.getUTF8Text().isNullOrBlank()
            if (call.cancelled) return null
            val lines = OcrLineCollector()
            if (!hasText) return lines.result(0)
            val iterator = engine.getResultIterator()
            if (iterator != null) {
                val level = TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE
                try {
                    iterator.begin()
                    do {
                        if (call.cancelled) return null
                        val text = iterator.getUTF8Text(level)?.trim().orEmpty()
                        if (text.isEmpty()) continue
                        val rect = iterator.getBoundingRect(level) ?: continue
                        val x = rect.left.coerceIn(0, pixels.width)
                        val y = rect.top.coerceIn(0, pixels.height)
                        val right = rect.right.coerceIn(x, pixels.width)
                        val bottom = rect.bottom.coerceIn(y, pixels.height)
                        val box = NormRect(x.toDouble() / pixels.width, y.toDouble() / pixels.height,
                            (right - x).toDouble() / pixels.width, (bottom - y).toDouble() / pixels.height)
                        val confidence = iterator.confidence(level).roundToInt()
                        val price = if (compactDigits.matches(text)) raisedPrice(iterator, text) else null
                        lines.add(price ?: text, box, confidence)
                    } while (!lines.full && iterator.next(level))
                } finally {
                    iterator.delete()
                }
            }
            return lines.result(0)
        } finally {
            call.unregister()
            engine.clear()
        }
    }

    // A single text-line box gives no evidence about superscripts. Inspect the glyphs within it.
    private val compactDigits = Regex("[0-9⁰¹²³⁴⁵⁶⁷⁸⁹]{1,5} ?[0-9⁰¹²³⁴⁵⁶⁷⁸⁹]{2}")

    private fun raisedPrice(iterator: com.googlecode.tesseract.android.ResultIterator, text: String): String? {
        val digits = text.filterNot { it == ' ' }.map {
            val raised = "⁰¹²³⁴⁵⁶⁷⁸⁹".indexOf(it)
            if (raised < 0) it else '0' + raised
        }.joinToString("")
        val symbol = TessBaseAPI.PageIteratorLevel.RIL_SYMBOL
        val line = TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE
        val boxes = mutableListOf<android.graphics.Rect>()
        do {
            boxes += iterator.getBoundingRect(symbol) ?: return null
            if (iterator.isAtFinalElement(line, symbol)) break
        } while (boxes.size < digits.length && iterator.next(symbol))
        if (boxes.size != digits.length) return null
        val crowns = boxes.dropLast(2)
        val height = crowns.minOf { it.height() }
        val baseline = crowns.minOf { it.bottom }
        if (boxes.takeLast(2).any { it.height() > height * .68 || it.bottom > baseline - height * .15 }) return null
        return digits.dropLast(2) + "," + digits.takeLast(2)
    }

    private fun initialize(): TessBaseAPI? {
        owner?.close()
        if (models.install() != null) return null
        val created = TessBaseAPI()
        try {
            if (created.init(directory.absolutePath, "ces+eng", TessBaseAPI.OEM_LSTM_ONLY)) {
                api = created
                owner = this
                return created
            }
        } finally {
            if (api == null) created.recycle()
        }
        return null
    }

    override fun close() {
        api?.recycle()
        api = null
        if (owner === this) owner = null
    }
}

internal fun recognizePasses(passes: List<Boolean>, call: OcrCall, start: TimeMark,
                             read: (invert: Boolean) -> OcrResult?): OcrOutcome {
    val cancelled = OcrOutcome.Failure(OcrFailure.CANCELLED)
    var bestScore = -1.0
    for (invert in passes) {
        if (call.cancelled) return cancelled
        val before = start.elapsedNow()
        val result = read(invert) ?: return cancelled
        val score = if (result.lines.isEmpty()) 0.0 else result.lines.map { it.confidence }.average() *
            result.lines.sumOf { it.text.count(Char::isLetter) }
        if (score > bestScore) {
            call.completedPass(result.copy(millis = start.elapsedNow().inWholeMilliseconds))
            bestScore = score
        }
        if (!call.canRepeat(start.elapsedNow() - before)) break
    }
    return OcrOutcome.Success(requireNotNull(call.best).copy(millis = start.elapsedNow().inWholeMilliseconds))
}
