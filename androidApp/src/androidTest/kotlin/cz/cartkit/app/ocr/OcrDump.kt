package cz.cartkit.app.ocr

import android.graphics.Rect
import com.googlecode.tesseract.android.ResultIterator
import com.googlecode.tesseract.android.TessBaseAPI.PageIteratorLevel as Level
import cz.cartkit.shared.ocr.OcrConfig
import cz.cartkit.shared.ocr.PriceRegion
import cz.cartkit.shared.ocr.OcrResult
import cz.cartkit.shared.ocr.OcrOutcome
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

private fun Rect.edges() = JSONArray().put(left).put(top).put(right).put(bottom)

/** One instance per crop. A timed-out second pass may still be unwinding on the worker. */
internal class BenchPasses : OcrPassObserver {
    private val passes = ConcurrentHashMap<Boolean, JSONObject>()
    @Volatile private var captureFailed = false
    @Volatile private var region: Pair<OcrResult, JSONObject>? = null

    private var regionGeometry: JSONObject? = null

    override fun capture(width: Int, height: Int, inverted: Boolean, iterator: ResultIterator?, region: PriceRegion?) {
        val geometry = readGeometry(width, height, inverted, iterator)
        if (region == null) passes[inverted] = geometry
        else regionGeometry = geometry.put("box", JSONArray().put(region.left).put(region.top).put(region.right).put(region.bottom))
    }

    override fun completedRegion(result: OcrResult, used: Boolean) {
        region = result to requireNotNull(regionGeometry).put("used", used)
    }

    private fun readGeometry(width: Int, height: Int, inverted: Boolean, iterator: ResultIterator?): JSONObject {
        try {
            val words = if (iterator == null) JSONArray() else readWords(iterator)
            return JSONObject().put("width", width).put("height", height)
                .put("inverted", inverted).put("words", words)
        } catch (e: Exception) {
            captureFailed = true
            throw e
        }
    }

    private fun readWords(it: ResultIterator): JSONArray {
        val words = JSONArray()
        var line = -1
        var symbols: JSONArray? = null
        var count = 0
        it.begin()
        do {
            if (it.isAtBeginningOf(Level.RIL_TEXTLINE)) line++
            if (it.isAtBeginningOf(Level.RIL_WORD)) {
                symbols = null
                val word = it.getUTF8Text(Level.RIL_WORD) ?: continue // Non-text block.
                require(words.length() < 1024 && word.length <= 512)
                symbols = JSONArray()
                words.put(JSONObject().put("text", word).put("box", it.getBoundingRect(Level.RIL_WORD).edges())
                    .put("confidence", it.confidence(Level.RIL_WORD).toDouble())
                    .put("line", line).put("lineHeight", it.getBoundingRect(Level.RIL_TEXTLINE).height())
                    .put("symbols", symbols))
            }
            val text = it.getUTF8Text(Level.RIL_SYMBOL) ?: continue
            require(++count <= 4096 && text.length <= 32)
            requireNotNull(symbols).put(JSONObject().put("text", text).put("box", it.getBoundingRect(Level.RIL_SYMBOL).edges()))
        } while (it.next(Level.RIL_SYMBOL))
        return words
    }

    fun row(id: String, outcome: OcrOutcome): JSONObject {
        if (captureFailed) throw AssertionError("Could not capture complete OCR geometry for $id")
        if (outcome is OcrOutcome.Failure) return JSONObject().put("id", id).put("failure", outcome.kind.name)
        val result = (outcome as OcrOutcome.Success).result
        val row = passes.getValue(result.inverted)
        // The deadline may return the saved first pass while a region read finishes on the worker.
        region?.takeIf { it.first === result }?.let { row.put("priceRegion", it.second) }
        val lines = JSONArray()
        for (line in result.lines) {
            val box = line.box
            lines.put(JSONObject().put("text", line.text).put("confidence", line.confidence)
                .put("box", JSONArray().put(box.left).put(box.top).put(box.width).put(box.height)))
        }
        return row.put("id", id).put("lines", lines)
    }
}

/** Encode one crop at a time. Publish only after every crop fits, including JSON framing. */
internal fun writeOcrDump(root: File, variant: OcrConfig, count: Int, row: (Int) -> JSONObject) {
    val tmp = File.createTempFile("dump-", ".tmp", root)
    try {
        tmp.outputStream().buffered().use { out ->
            out.write('['.code)
            var bytes = 2L // brackets
            repeat(count) { i ->
                val data = row(i).toString().toByteArray(Charsets.UTF_8)
                bytes += data.size + if (i == 0) 0 else 1
                if (bytes > 16L * 1024 * 1024) throw AssertionError("OCR dump exceeds 16 MiB")
                if (i != 0) out.write(','.code)
                out.write(data)
            }
            out.write(']'.code)
        }
        Files.move(tmp.toPath(), File(root, "dump-${variant.id}.json").toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
        tmp.delete()
    }
}
