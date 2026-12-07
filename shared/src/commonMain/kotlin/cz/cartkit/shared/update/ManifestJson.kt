package cz.cartkit.shared.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Hloubku kontrolujeme před rekurzí. Syntaxe platí i pro budoucí, dosud neznámá pole. */
internal class ManifestJson(private val input: String) {
    private var offset = 0

    fun root(): JsonObject {
        val result = value(0)
        whitespace()
        require(offset == input.length && result is JsonObject)
        return result
    }

    private fun whitespace() {
        while (offset < input.length && input[offset] in " \t\r\n") offset++
    }

    private fun take(c: Char): Boolean {
        whitespace()
        if (input.getOrNull(offset) != c) return false
        offset++
        return true
    }

    private fun string(): String {
        whitespace()
        val start = offset
        require(take('"'))
        while (offset < input.length) {
            when (val c = input[offset++]) {
                '"' -> return Json.decodeFromString<String>(input.substring(start, offset))
                '\\' -> {
                    val escape = input.getOrNull(offset++)
                    if (escape == 'u') repeat(4) {
                        require(input.getOrNull(offset++)?.let { it in "0123456789abcdefABCDEF" } == true)
                    } else require(escape != null && escape in "\"\\/bfnrt")
                }
                else -> require(c >= ' ')
            }
        }
        throw IllegalArgumentException()
    }

    private fun value(depth: Int): JsonElement {
        whitespace()
        return when (input.getOrNull(offset)) {
            '{' -> {
                require(depth < 16)
                offset++
                JsonObject(buildMap {
                    if (!take('}')) {
                        do {
                            val key = string()
                            require(take(':') && key !in this)
                            put(key, value(depth + 1))
                        } while (take(','))
                        require(take('}'))
                    }
                })
            }
            '[' -> {
                require(depth < 16)
                offset++
                JsonArray(buildList {
                    if (!take(']')) {
                        do { add(value(depth + 1)) } while (take(','))
                        require(take(']'))
                    }
                })
            }
            '"' -> JsonPrimitive(string())
            else -> {
                val match = literal.matchAt(input, offset) ?: throw IllegalArgumentException()
                offset += match.value.length
                Json.parseToJsonElement(match.value)
            }
        }
    }

    private companion object {
        val literal = Regex("""null|true|false|-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")
    }
}
