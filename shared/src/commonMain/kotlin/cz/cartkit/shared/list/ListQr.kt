package cz.cartkit.shared.list

import cz.cartkit.shared.FieldLimits
import cz.cartkit.shared.model.ListItem
import kotlinx.serialization.json.*

sealed interface QrExport {
    data class Ready(val payload: String) : QrExport
    data object Empty : QrExport
    data object TooLarge : QrExport
}

fun encodeListQr(name: String, rows: List<ListItem>, onlyUnchecked: Boolean = false): QrExport {
    val items = detailOrder(rows).filter { !onlyUnchecked || !it.checked }
    if (items.isEmpty()) return QrExport.Empty
    if (items.size > ShareLimits.QR_ITEMS) return QrExport.TooLarge
    val payload = buildJsonObject {
        put("f", "nakupy-seznam")
        put("v", 1)
        put("n", cleanValue(name))
        putJsonArray("i") {
            for (item in items) addJsonObject {
                put("t", cleanValue(item.text))
                item.quantity?.let { put("q", it) }
                item.unit?.let { put("u", it) }
                if (item.checked) put("c", 1)
            }
        }
    }.toString()
    return if (payload.encodeToByteArray().size <= ShareLimits.QR_BYTES) QrExport.Ready(payload) else QrExport.TooLarge
}

sealed interface QrImport {
    data class Ready(val preview: ListPreview) : QrImport
    data object Invalid : QrImport
    data object NewerVersion : QrImport
    data object Limit : QrImport
}

private class DepthLimit : Exception()

/** Inspect object members before JsonObject collapses equal keys. Validate unknown values too. */
private class JsonShape(private val input: String) {
    private var pos = 0

    fun check() {
        value(0)
        space()
        require(pos == input.length)
    }

    private fun space() {
        while (pos < input.length && input[pos] in " \t\r\n") pos++
    }

    private fun take(c: Char): Boolean {
        space()
        if (input.getOrNull(pos) != c) return false
        pos++
        return true
    }

    private fun string(): String {
        space()
        val start = pos
        require(input.getOrNull(pos++) == '"')
        while (pos < input.length) {
            when (val c = input[pos++]) {
                '"' -> return Json.decodeFromString<String>(input.substring(start, pos))
                '\\' -> {
                    val escape = input.getOrNull(pos++) ?: throw IllegalArgumentException()
                    if (escape == 'u') repeat(4) {
                        require(input.getOrNull(pos++)?.let { it in "0123456789abcdefABCDEF" } == true)
                    } else require(escape in "\"\\/bfnrt")
                }
                else -> require(c.code >= 32)
            }
        }
        throw IllegalArgumentException()
    }

    private fun value(depth: Int) {
        space()
        when (input.getOrNull(pos)) {
            '{', '[' -> {
                if (depth >= ShareLimits.QR_DEPTH) throw DepthLimit()
                val objectValue = input[pos++] == '{'
                val close = if (objectValue) '}' else ']'
                if (take(close)) return
                val keys = mutableSetOf<String>()
                do {
                    if (objectValue) {
                        require(keys.add(string()))
                        require(take(':'))
                    }
                    value(depth + 1)
                } while (take(','))
                require(take(close))
            }
            '"' -> string()
            else -> {
                val match = primitive.matchAt(input, pos) ?: throw IllegalArgumentException()
                pos = match.range.last + 1
            }
        }
    }

    companion object {
        private val primitive = Regex("""true|false|null|-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?""")
    }
}

private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.also { require(it.isString) }.content
private fun JsonElement.isInteger(value: String) = this is JsonPrimitive && !isString && content == value

fun decodeListQr(payload: String): QrImport {
    if (payload.length > ShareLimits.QR_CHARS) return QrImport.Limit
    return try {
        JsonShape(payload).check()
        val root = Json.parseToJsonElement(payload).jsonObject
        require(root.string("f") == "nakupy-seznam")
        val version = root.getValue("v").jsonPrimitive
        require(!version.isString && version.intOrNull != null)
        if (!version.isInteger("1")) return QrImport.NewerVersion
        val rawName = root.string("n")
        if (rawName.length > FieldLimits.NAME) return QrImport.Limit
        val entries = root.getValue("i").jsonArray
        require(entries.isNotEmpty())
        if (entries.size > ShareLimits.QR_ITEMS) return QrImport.Limit
        val items = entries.map { element ->
            val obj = element.jsonObject
            val rawText = obj.string("t")
            if (!FieldLimits.itemText(rawText)) return QrImport.Limit
            val text = cleanValue(rawText)
            require(text.isNotEmpty())
            val q = if ("q" in obj) obj.string("q") else null
            val u = if ("u" in obj) obj.string("u") else null
            require(validAmount(q, u))
            require("c" !in obj || obj.getValue("c").isInteger("1"))
            SharedItem(text, q, u, "c" in obj)
        }
        QrImport.Ready(ListPreview(cleanValue(rawName), items))
    } catch (_: DepthLimit) {
        QrImport.Limit
    } catch (_: IllegalArgumentException) {
        QrImport.Invalid
    } catch (_: IllegalStateException) {
        QrImport.Invalid
    } catch (_: NoSuchElementException) {
        QrImport.Invalid
    }
}
