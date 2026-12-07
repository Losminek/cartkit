package cz.cartkit.shared.flyer

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.Serializable

/** Extra requests belong to the viewer and watch index. Recipe smoke reads only the page manifest. */
internal class ReadPennyText(
    cached: List<PageRef> = emptyList(),
    val partial: (List<PageRef>) -> Unit = {},
    val manifest: (List<PageRef>) -> Unit = {},
) : AbstractCoroutineContextElement(Key) {
    val checked = cached.filter { it.searchChecked }.associateBy { it.number }
    companion object Key : CoroutineContext.Key<ReadPennyText>
}

@Serializable
data class PennyTextBlock(val text: String, val area: NormRect)

internal class PennyLayerRequest : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PennyLayerRequest>
}

internal class PennyLayerPort(private val upstream: HttpPort) : HttpPort by upstream {
    override suspend fun get(request: FlyerHttpRequest): HttpResult {
        if (kotlinx.coroutines.currentCoroutineContext()[PennyLayerRequest] == null) return upstream.get(request)
        return upstream.get(request.copy(maxBytes = minOf(request.maxBytes, MAX_LAYER_BYTES)))
    }
}

internal const val MAX_LAYER_BYTES = 64 * 1024
private const val MAX_BLOCKS = 1024

/** FlippingBook search files are delimited text, despite their .xml extension. */
internal fun pennyBlocks(body: String, width: Int, height: Int): List<PennyTextBlock> {
    if (width !in 1..8192 || height !in 1..8192 || body.length > MAX_LAYER_BYTES ||
        body.encodeToByteArray().size > MAX_LAYER_BYTES) return emptyList()
    val lines = body.removePrefix("\uFEFF").lineSequence().iterator()
    val count = lines.next().toIntOrNull()?.takeIf { it in 0..MAX_BLOCKS } ?: return emptyList()
    val blocks = ArrayList<PennyTextBlock>(count)
    repeat(count) {
        if (!lines.hasNext()) return emptyList()
        val line = lines.next()
        val split = line.indexOf('\u0002')
        if (split !in 1..256) return emptyList()
        val word = line.substring(0, split)
        if (word.any { it.isISOControl() }) return emptyList()
        var left = 1.0
        var top = 1.0
        var right = 0.0
        var bottom = 0.0
        var glyphs = 0
        for (part in line.substring(split + 1).split('\u0004')) {
            val fields = part.split('\u0002')
            if (fields.size != 5) return emptyList()
            val x = fields[0].toIntOrNull() ?: return emptyList()
            val y = fields[1].toIntOrNull() ?: return emptyList()
            val angle = fields[2].toIntOrNull() ?: return emptyList()
            val h = fields[3].toIntOrNull()?.takeIf { it > 0 } ?: return emptyList()
            val advances = fields[4].split('\u0003')
            var w = 0
            for (advance in advances) {
                val n = advance.toIntOrNull() ?: return emptyList()
                if (n < w) return emptyList()
                w = n
            }
            glyphs += advances.size
            val cos = kotlin.math.cos(angle / 1000.0)
            val sin = kotlin.math.sin(angle / 1000.0)
            for (dx in listOf(0, w)) for (dy in listOf(0, h)) {
                val px = ((x + dx * cos - dy * sin) / (10.0 * width)).coerceIn(0.0, 1.0)
                val py = ((y + dx * sin + dy * cos) / (10.0 * height)).coerceIn(0.0, 1.0)
                left = minOf(left, px)
                top = minOf(top, py)
                right = maxOf(right, px)
                bottom = maxOf(bottom, py)
            }
        }
        if (glyphs != word.length) return emptyList()
        if (right > left && bottom > top) blocks += PennyTextBlock(word, NormRect(left, top, right - left, bottom - top))
    }
    if (lines.asSequence().any(String::isNotBlank)) return emptyList()
    return blocks
}
