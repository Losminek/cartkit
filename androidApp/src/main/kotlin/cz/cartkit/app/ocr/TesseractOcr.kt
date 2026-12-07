package cz.cartkit.app.ocr

import android.content.Context
import com.googlecode.tesseract.android.TessBaseAPI
import cz.cartkit.shared.flyer.NormRect
import cz.cartkit.shared.ocr.*
import kotlin.math.roundToInt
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
        try {
            engine.setImage(pixels.gray, pixels.width, pixels.height, 1, pixels.width)
            if (!call.register(engine::stop)) return cancelled
            // This call runs recognition. A blank page has no line to position an iterator on.
            val hasText = !engine.getUTF8Text().isNullOrBlank()
            if (call.cancelled) return cancelled
            val lines = OcrLineCollector()
            if (!hasText) return OcrOutcome.Success(lines.result(start.elapsedNow().inWholeMilliseconds))
            val iterator = engine.getResultIterator()
            if (iterator != null) {
                val level = TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE
                try {
                    iterator.begin()
                    do {
                        if (call.cancelled) return cancelled
                        val text = iterator.getUTF8Text(level)?.trim().orEmpty()
                        if (text.isEmpty()) continue
                        val rect = iterator.getBoundingRect(level) ?: continue
                        val x = rect.left.coerceIn(0, pixels.width)
                        val y = rect.top.coerceIn(0, pixels.height)
                        val right = rect.right.coerceIn(x, pixels.width)
                        val bottom = rect.bottom.coerceIn(y, pixels.height)
                        val box = NormRect(x.toDouble() / pixels.width, y.toDouble() / pixels.height,
                            (right - x).toDouble() / pixels.width, (bottom - y).toDouble() / pixels.height)
                        lines.add(text, box, iterator.confidence(level).roundToInt())
                    } while (!lines.full && iterator.next(level))
                } finally {
                    iterator.delete()
                }
            }
            return OcrOutcome.Success(lines.result(start.elapsedNow().inWholeMilliseconds))
        } finally {
            call.unregister()
            engine.clear()
        }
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
