package cz.cartkit.shared.flyer

import cz.cartkit.shared.net.HTTP_USER_AGENT
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*

internal fun decode(bytes: ByteArray, limit: Int): String {
    limit(bytes.size <= limit, "Překročena velikost vstupu")
    return try { bytes.decodeToString(throwOnInvalidSequence = true) }
    catch (_: CharacterCodingException) { reject("Chybný UTF-8") }
}

// Omezíme zásobník i počet uzlů ještě před alokací stromu parserem.
internal fun parseJson(text: String, depthLimit: Int): JsonElement =
    parseJson(text, 0, depthLimit, embedded = false, prefix = false).value

/** K2: dekóduje celý řetězec z cesty včetně skalárů. Volající rezervuje délku ve SCAN_CHARS. */
internal fun embeddedJson(text: String) =
    parseJson(text, 0, RESPONSE_DEPTH, embedded = true, prefix = false).value

/** K3: dekóduje jediný objekt nebo pole za značkou, vrací také kurzor za literálem. */
internal fun jsonLiteral(text: String, from: Int): CaptureHit {
    var start = from
    while (start < text.length && text[start] in jsonSpaces) start++
    checkRecipe(text.getOrNull(start) == '[' || text.getOrNull(start) == '{', "Očekáváno pole nebo objekt")
    return parseJson(text, start, RESPONSE_DEPTH, embedded = true, prefix = true)
}

private const val jsonSpaces = " \t\r\n"

private fun parseJson(text: String, start: Int, depthLimit: Int, embedded: Boolean, prefix: Boolean): CaptureHit {
    var depth = 0
    var tokens = 0
    var quoted = false
    var escaped = false
    var pos = start
    while (pos < text.length) {
        val c = text[pos++]
        if (quoted) {
            if (embedded) checkRecipe(c >= ' ', "Řídicí znak v JSON řetězci")
            if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') quoted = false
        } else when (c) {
            '"' -> quoted = true
            '[', '{' -> { depth++; tokens++ }
            ']', '}' -> {
                depth--
                if (prefix && depth == 0) break
            }
            ',', ':' -> tokens++
            else -> if (embedded && c !in jsonSpaces) pos = primitiveEnd(text, pos - 1)
        }
        checkRecipe(depth >= 0, "Neplatný JSON")
        limit(depth <= depthLimit && tokens <= MAX_JSON_TOKENS, "Překročen limit struktury JSON")
    }
    checkRecipe(depth == 0 && !quoted, "Neukončený JSON")
    val value = try { Json.parseToJsonElement(if (!prefix) text else text.substring(start, pos)) }
    catch (_: SerializationException) { reject("Neplatný JSON") }
    return CaptureHit(value, pos)
}

// Stromový parser dokáže uchovat i neznámý necitovaný skalár. Vložená data mají gramatiku JSON.
private fun primitiveEnd(text: String, start: Int): Int {
    var i = start
    when (text[i]) {
        't', 'f', 'n' -> {
            val word = when (text[i]) { 't' -> "true"; 'f' -> "false"; else -> "null" }
            checkRecipe(text.startsWith(word, i), "Neplatný JSON literál")
            i += word.length
        }
        else -> {
            fun digits() {
                val begin = i
                while (text.getOrNull(i) in '0'..'9') i++
                checkRecipe(i > begin, "Očekávána číslice JSON")
            }
            if (text[i] == '-') i++
            if (text.getOrNull(i) == '0') i++ else digits()
            if (text.getOrNull(i) == '.') { i++; digits() }
            if (text.getOrNull(i) == 'e' || text.getOrNull(i) == 'E') {
                i++
                if (text.getOrNull(i) == '+' || text.getOrNull(i) == '-') i++
                digits()
            }
        }
    }
    checkRecipe(i == text.length || text[i] in jsonSpaces || text[i] in ",]}", "Neplatný konec JSON hodnoty")
    return i
}

internal fun JsonElement?.obj() = this as? JsonObject ?: reject("Očekáván objekt")
internal fun JsonElement?.array() = this as? JsonArray ?: reject("Očekáváno pole")
internal fun JsonElement?.scalar() = (this as? JsonPrimitive)?.contentOrNull
internal fun JsonElement?.string() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    ?: reject("Očekáván řetězec")

internal val chainHosts = mapOf(
    "lidl" to setOf("endpoints.leaflets.schwarz", "imgproxy.leaflets.schwarz"),
    "kaufland" to setOf("endpoints.leaflets.schwarz", "imgproxy.leaflets.schwarz"),
    "teta" to setOf("be.tetadrogerie.cz", "letak.tetadrogerie.cz", "liveecpaperdmp.blob.core.windows.net"),
    "billa" to setOf("www.billa.cz", "view.publitas.com"),
    "rossmann" to setOf("www.rossmann.cz", "publikace.rossmann.cz", "view.publitas.com"),
    "globus" to setOf("www.globus.cz", "action-offers.globus.cz", "gapi.globus.cz"),
    "penny" to setOf("www.penny.cz", "files.rewe.co.at")
)

internal class UrlPolicy(val chain: String) {
    fun safeUrl(url: String): String {
        validate(url.length in 9..MAX_URL && url.startsWith("https://"), "Vyžadováno HTTPS")
        val authority = url.substring(8).takeWhile { it != '/' && it != '?' }
        validate(authority in chainHosts[chain].orEmpty(), "Host mimo allowlist")
        validate(url.all { it in '!'..'~' && it !in "\\\"<>#{}|^\u0060[]" }, "Neplatné znaky URL")
        for (i in url.indices) if (url[i] == '%') {
            validate(i + 2 < url.length && url.substring(i + 1, i + 3).all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }, "Chybný percent-encoding")
        }
        return url
    }

    fun redirect(base: String, location: String): String {
        validate(location.isNotEmpty() && location.length <= MAX_URL, "Neplatná Location")
        if (location.startsWith("//")) return safeUrl("https:" + location)
        if (':' in location.substringBefore('/').substringBefore('?')) return safeUrl(location)
        val origin = "https://" + base.substring(8).takeWhile { it != '/' && it != '?' }
        val path = base.substringBefore('?').removePrefix(origin).ifEmpty { "/" }
        if (location.startsWith("?")) return safeUrl(origin + path + location)
        val relativePath = location.substringBefore('?')
        val merged = if (relativePath.startsWith('/')) relativePath else path.substringBeforeLast('/') + "/" + relativePath
        val segments = mutableListOf<String>()
        for (segment in merged.drop(1).split('/')) when (segment) {
            "." -> Unit
            ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
            else -> segments.add(segment)
        }
        if (merged.endsWith("/.") || merged.endsWith("/..")) segments.add("")
        return safeUrl(origin + "/" + segments.joinToString("/") + location.removePrefix(relativePath))
    }
}

data class HttpResult(val status: Int, val body: ByteArray = byteArrayOf(), val location: String? = null,
                      val retryAfter: String? = null)
data class FlyerHttpRequest(
    val url: String,
    val headers: Map<String, String>,
    val maxBytes: Int,
    val optional404: Boolean = false,
    val onContact: () -> Unit = {},
    val onHeaders: (Int, String?) -> Unit = { _, _ -> },
)

fun interface HttpPort {
    suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): HttpResult

    /** In-memory ports deliver headers and body together. A cancellable transport calls
     * the observers on its response thread before handing the result back to its caller. */
    suspend fun get(request: FlyerHttpRequest): HttpResult {
        val result = try { get(request.url, request.headers, request.maxBytes) }
        catch (e: RecipeError) {
            if (e.contacted) {
                request.onContact()
                e.status?.let { request.onHeaders(it, e.retryAfter) }
            }
            throw e
        }
        request.onContact()
        request.onHeaders(result.status, result.retryAfter)
        return result
    }
}

internal class RefreshBudget {
    var contacted = false
    private var count = 0
    private var bytes = 0L
    fun request(): Int {
        budget(bytes < REFRESH_BYTES, "Rozpočet bajtů obnovení")
        budget(count < REFRESH_REQUESTS, "Rozpočet požadavků obnovení")
        count++
        return (REFRESH_BYTES - bytes).toInt()
    }
    fun receive(size: Int) {
        bytes += size
        budget(bytes <= REFRESH_BYTES, "Rozpočet bajtů obnovení")
    }
}

internal const val CHALLENGE_PREFIX = 64 * 1024
private val challengeMarkup = Regex(
    """cf-chl-|/cdn-cgi/challenge-platform/|<title[^<>]{0,256}>[^<]{0,512}\bcaptcha\b|(?:complete|solve|enter) (?:the |a )?captcha\b|<title>\s*just a moment|verify (?:that )?you are human""",
    RegexOption.IGNORE_CASE,
)

private val htmlTag = Regex("<[^>]*>")
private val captchaWord = Regex("""\bcaptcha\b""", RegexOption.IGNORE_CASE)

internal fun isChallenge(text: CharSequence): Boolean {
    val end = minOf(text.length, CHALLENGE_PREFIX)
    val start = (0 until end).firstOrNull { !text[it].isWhitespace() } ?: return false
    if (text[start] != '<') return false
    val head = text.subSequence(start, end)
    return challengeMarkup.containsMatchIn(head) ||
        (text.length <= 2048 && captchaWord.containsMatchIn(head.replace(htmlTag, " ")))
}

internal class Requests(private val port: HttpPort, private val urls: UrlPolicy, private val refresh: RefreshBudget,
                        private val requestLimit: Int = PHASE_REQUESTS) {
    private var count = 0
    private var bytes = 0L
    var missedOptional = false
        private set

    suspend fun fetch(url: String, optional: Boolean): String? {
        var target = urls.safeUrl(url)
        repeat(MAX_REDIRECTS + 1) { hop ->
            currentCoroutineContext().ensureActive()
            budget(++count <= requestLimit, "Počet požadavků fáze")
            budget(bytes < PHASE_BYTES, "Rozpočet bajtů fáze")
            val cap = minOf(RESPONSE_BYTES, refresh.request(), (PHASE_BYTES - bytes).toInt())
            val result = try {
                port.get(FlyerHttpRequest(target, mapOf("User-Agent" to HTTP_USER_AGENT), cap, optional404 = optional))
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e is RecipeError && e.contacted) refresh.contacted = true
                bytes += cap
                refresh.receive(cap)
                when (e) {
                    is RecipeError -> {
                        val kind = if (e.kind == FailureKind.LIMIT && cap < RESPONSE_BYTES) FailureKind.BUDGET else e.kind
                        throw RecipeError("Přenos HTTP selhal", kind, e.status, contacted = refresh.contacted, retryAfter = e.retryAfter)
                    }
                    else -> throw RecipeError("Přenos HTTP selhal", FailureKind.NETWORK, contacted = refresh.contacted)
                }
            }
            refresh.contacted = true
            refresh.receive(result.body.size)
            currentCoroutineContext().ensureActive()
            limit(result.body.size <= RESPONSE_BYTES, "Odpověď nad 2 MiB")
            bytes += result.body.size
            budget(bytes <= PHASE_BYTES, "Překročen součet odpovědí fáze")
            when {
                result.status in 200..299 || (result.status == 404 && optional) -> {
                    // An error page may have invalid UTF-8. Still inspect it for a challenge
                    // and count its 404 instead of turning a decoding error into row DATA.
                    val text = if (result.status == 404) result.body.decodeToString() else decode(result.body, RESPONSE_BYTES)
                    if (isChallenge(text))
                        throw RecipeError("Výzva serveru", FailureKind.HTTP_STATUS, result.status, contacted = true)
                    if (result.status == 404) {
                        missedOptional = true
                        return null
                    }
                    return text
                }
                result.status in redirectStatuses -> {
                    limit(hop < MAX_REDIRECTS, "Limit přesměrování")
                    target = urls.redirect(target, result.location ?: reject("Chybí Location"))
                }
                else -> throw RecipeError("HTTP ${result.status}", FailureKind.HTTP_STATUS, result.status,
                    contacted = true, retryAfter = result.retryAfter)
            }
        }
        error("Nedosažitelný stav po přesměrování")
    }
}

private val redirectStatuses = setOf(301, 302, 303, 307, 308)
