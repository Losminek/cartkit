package cz.cartkit.shared.flyer

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

// Zadání 04, P4. Limity obálky se uplatňují před parsováním a alokací obsahu.
internal const val MANIFEST_BYTES = 64 * 1024
internal const val SIGNATURE_BYTES = 64 // RFC 8032 §5.1
internal const val PUBLIC_KEY_BYTES = 32
internal const val BUNDLE_FILES = 64
internal const val BUNDLE_BYTES = 2 * 1024 * 1024
internal const val TRUSTED_KEYS = 4
internal const val STALE_DAYS = 60 // podklad O4 §5

interface RecipeCrypto {
    fun sha256(bytes: ByteArray): ByteArray
    fun verifyEd25519(pub32: ByteArray, msg: ByteArray, sig64: ByteArray): Boolean
}

fun RecipeCrypto.keyId(publicKey: ByteArray) = sha256(publicKey).copyOfRange(0, 8).toHexString()

enum class BundleError {
    LIMIT, SIGNATURE, REVOKED, KEY_MISMATCH, CONFIGURATION, SCHEMA, NEWER_APP, OLDER,
    EQUIVOCATION, PATH, HASH, COMPLETENESS, VALIDATION, STORAGE, NETWORK
}

sealed interface BundleResult<out T> {
    data class Ok<T>(val value: T) : BundleResult<T>
    data class Rejected(val reason: BundleError, val detail: String? = null) : BundleResult<Nothing>
}

internal class BundleException(val reason: BundleError, val detail: String? = null) : Exception(detail ?: reason.name)
internal fun need(ok: Boolean, reason: BundleError) { if (!ok) throw BundleException(reason) }
internal inline fun <T> checked(f: () -> T): BundleResult<T> = try {
    BundleResult.Ok(f())
} catch (e: CancellationException) {
    throw e
} catch (e: BundleException) {
    BundleResult.Rejected(e.reason, e.detail)
} catch (_: Exception) {
    BundleResult.Rejected(BundleError.STORAGE)
}

data class BundleFile(val path: String, val size: Int, val sha256: String)
data class ReleaseBoundary(val sequence: Long, val manifestSha256: String, val issuedAt: String)
data class Envelope(val manifest: ByteArray, val signature: ByteArray, val tag: Long? = null)
data class BundleBytes(val envelope: Envelope, val files: Map<String, ByteArray>)

interface RecipeUpdateSource {
    /** null znamená, že primární adresa dosud nemá vydání. */
    suspend fun envelope(): Envelope?
    suspend fun file(path: String, expectedSize: Int): ByteArray
}
fun interface BundledRecipeSource { fun read(): BundleBytes }

internal val fileName = Regex("[a-z0-9-]{1,48}\\.json")
internal val logoName = Regex("""logo-[a-z0-9-]{1,40}\.(png|webp)""")
internal const val LOGO_BYTES = 64 * 1024
private const val LOGO_FILES = 48
private const val LOGO_TOTAL = 3 * 1024 * 1024

internal fun fileLimit(path: String) = if (logoName.matches(path)) LOGO_BYTES else RECIPE_BYTES

/** Check count and remaining bytes before allocating the next file. */
internal class BundleBudget {
    private var logos = 0
    private var logoBytes = 0
    private var jsonFiles = 0
    private var jsonBytes = 0

    fun remaining(path: String): Int = if (logoName.matches(path)) {
        need(logos < LOGO_FILES, BundleError.LIMIT)
        minOf(LOGO_BYTES, LOGO_TOTAL - logoBytes)
    } else {
        need(jsonFiles < BUNDLE_FILES, BundleError.LIMIT)
        minOf(RECIPE_BYTES, BUNDLE_BYTES - jsonBytes)
    }

    fun add(path: String, size: Long) {
        need(size in 0..remaining(path).toLong(), BundleError.LIMIT)
        if (logoName.matches(path)) {
            logos++
            logoBytes += size.toInt()
        } else {
            jsonFiles++
            jsonBytes += size.toInt()
        }
    }
}

internal val digestPattern = Regex("[0-9a-f]{64}")
internal fun checkPath(path: String, schema: Int = SUPPORTED_RECIPE_SCHEMA) =
    need((fileName.matches(path) && path != "manifest.json") || (schema == 2 && logoName.matches(path)), BundleError.PATH)

// Úzká gramatika manifestu a chains.json. Stromový parser může duplicitní klíče přepsat.
// Povolené skaláry jsou řetězec, celé číslo a null. Porovnáváme dekódovaná jména.
internal class BundleJson(private val input: String) {
    private var pos = 0
    private fun syntax(ok: Boolean) = need(ok, BundleError.SCHEMA)
    private fun space() { while (pos < input.length && input[pos] in " \t\r\n") pos++ }
    private fun take(c: Char): Boolean {
        space()
        if (input.getOrNull(pos) != c) return false
        pos++
        return true
    }

    fun parse(): JsonElement {
        val root = value(0)
        space()
        syntax(pos == input.length)
        return root
    }

    private fun value(depth: Int): JsonElement {
        syntax(depth < RECIPE_DEPTH)
        if (take('{')) return buildJsonObject {
            if (!take('}')) {
                do {
                    val key = string()
                    syntax(take(':'))
                    syntax(put(key, value(depth + 1)) == null)
                } while (take(','))
                syntax(take('}'))
            }
        }
        if (take('[')) return buildJsonArray {
            if (!take(']')) {
                do { add(value(depth + 1)) } while (take(','))
                syntax(take(']'))
            }
        }
        if (input.getOrNull(pos) == '"') return JsonPrimitive(string())
        if (input.startsWith("null", pos)) { pos += 4; return JsonNull }
        val start = pos
        if (input.getOrNull(pos) == '-') pos++
        if (input.getOrNull(pos) == '0') pos++
        else while (input.getOrNull(pos) in '0'..'9') pos++
        val number = input.substring(start, pos).toLongOrNull() ?: throw BundleException(BundleError.SCHEMA)
        return JsonPrimitive(number)
    }

    private fun string(): String {
        syntax(take('"'))
        val result = StringBuilder()
        while (pos < input.length) {
            val c = input[pos++]
            if (c == '"') return result.toString()
            syntax(c >= ' ')
            if (c != '\\') result.append(c) else {
                val escape = input.getOrNull(pos++) ?: throw BundleException(BundleError.SCHEMA)
                result.append(when (escape) {
                    '"', '\\', '/' -> escape
                    'b' -> '\b'
                    'f' -> '\u000c'
                    'n' -> '\n'
                    'r' -> '\r'
                    't' -> '\t'
                    'u' -> {
                        syntax(pos + 4 <= input.length)
                        val hex = input.substring(pos, pos + 4)
                        syntax(hex.all { it in "0123456789abcdefABCDEF" })
                        pos += 4
                        hex.toInt(16).toChar()
                    }
                    else -> throw BundleException(BundleError.SCHEMA)
                })
            }
        }
        throw BundleException(BundleError.SCHEMA)
    }
}

internal fun strictJson(bytes: ByteArray): JsonElement {
    val text = try { bytes.decodeToString(throwOnInvalidSequence = true) }
    catch (_: CharacterCodingException) { throw BundleException(BundleError.SCHEMA) }
    return BundleJson(text).parse()
}

internal fun JsonElement?.fields(required: Set<String>, optional: Set<String> = emptySet()): JsonObject {
    val obj = this as? JsonObject ?: throw BundleException(BundleError.SCHEMA)
    need(obj.keys.containsAll(required) && obj.keys.all { it in required || it in optional }, BundleError.SCHEMA)
    return obj
}
internal fun JsonElement?.text() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    ?: throw BundleException(BundleError.SCHEMA)
internal fun JsonElement?.number() = (this as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
    ?: throw BundleException(BundleError.SCHEMA)
