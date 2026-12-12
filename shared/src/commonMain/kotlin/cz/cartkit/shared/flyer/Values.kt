package cz.cartkit.shared.flyer

import kotlinx.serialization.json.*

internal typealias Env = Map<String, JsonElement>

internal fun Env.at(path: String): JsonElement? {
    val parts = path.split('.')
    var node = this[parts.first()]
    for (key in parts.drop(1)) node = when (val parent = node) {
        is JsonObject -> parent[key]
        is JsonArray -> key.toIntOrNull()?.let { parent.getOrNull(it) }
        else -> null
    }
    return node
}

private fun encodeQuery(value: String): String = buildString {
    val hex = "0123456789ABCDEF"
    for (byte in value.encodeToByteArray()) {
        val n = byte.toInt() and 255
        val c = n.toChar()
        if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "-._~") append(c)
        else { append('%'); append(hex[n / 16]); append(hex[n % 16]) }
    }
}

internal fun Env.render(template: String, urls: UrlPolicy): String? {
    var cursor = 0
    val out = StringBuilder()
    for (m in placeholder.findAll(template)) {
        out.append(template, cursor, m.range.first)
        val raw = at(m.groupValues[1]).scalar() ?: return null
        checkRecipe(raw.length <= MAX_RENDER, "Příliš dlouhá hodnota")
        val value = when (m.groupValues[2]) {
            "query" -> encodeQuery(raw)
            "base" -> urls.safeUrl(raw).substringBefore('?').trimEnd('/')
            "slug" -> if (raw.isEmpty()) return null else linkSlug(raw)
            "pageBase" -> publicationBase(raw, urls)
            "pad4" -> raw.toIntOrNull()?.takeIf { it in 1..9999 }?.toString()?.padStart(4, '0') ?: reject("Číslo stránky")
            "day" -> businessDay(raw)
            else -> raw
        }
        checkRecipe(out.length + value.length <= MAX_RENDER, "Příliš dlouhý výsledek")
        out.append(value)
        cursor = m.range.last + 1
    }
    checkRecipe(out.length + template.length - cursor <= MAX_RENDER, "Příliš dlouhý výsledek")
    return out.append(template, cursor, template.length).toString()
}

// A fetched href or image path is a single URL reference. Only a complete field
// may supply a root-relative reference, resolved against its approved origin.
internal fun Env.url(template: String, urls: UrlPolicy, origin: String? = null): String {
    val first = placeholder.matchAt(template, 0)
    if (first != null) {
        val raw = at(first.groupValues[1]).scalar() ?: reject("Chybí URL")
        validate(raw.length <= MAX_URL, "Neplatná délka URL")
        if (first.value == template && first.groupValues[2] != "pageBase" && origin != null && raw.startsWith('/')) {
            checkRelativePath(raw)
            return urls.safeUrl(urls.safeUrl(origin).trimEnd('/') + raw)
        }
        urls.safeUrl(raw)
    }
    return urls.safeUrl(render(template, urls) ?: reject("Chybí URL"))
}

/** Resolve only the first usable thumbnail. Rejected optional data costs no output bytes. */
internal fun Env.coverUrl(step: JsonObject, urls: UrlPolicy): String? =
    step["cover"]?.let(::alternatives)?.firstNotNullOfOrNull { expression ->
        try { url(expression, urls, this["imageOrigin"].scalar()) }
        catch (_: RecipeError) { null }
    }

private val relativePath = Regex("/[A-Za-z0-9._~/-]+")

private fun validRelativePath(path: String) = relativePath.matches(path) &&
    path.drop(1).split('/').all { it.isNotEmpty() && it != "." && it != ".." }

private fun checkRelativePath(path: String) = validate(validRelativePath(path), "Neplatná cesta odkazu")

/** K5: z kořenové cesty s volitelným query vrátí poslední bezpečný segment. Neplatný slug je chyba dat řádku. */
private fun linkSlug(raw: String): String {
    val path = raw.substringBefore('?')
    checkRecipe(raw.length <= MAX_URL && '#' !in raw && validRelativePath(path), "Neplatný odkaz pro slug")
    return path.substringAfterLast('/')
}

/** K5: ověří HTTPS i segmenty cesty a odstraní koncové /page/N, pokud je přítomné. */
private fun publicationBase(raw: String, urls: UrlPolicy): String {
    val base = urls.safeUrl(raw).substringBefore('?')
    val origin = "https://" + base.removePrefix("https://").substringBefore('/')
    val path = base.removePrefix(origin).removeSuffix("/")
    checkRelativePath(path)
    val page = path.substringAfterLast('/')
    val parent = path.substringBeforeLast('/')
    val result = if (parent.endsWith("/page") && page.all { it in '0'..'9' }) parent.removeSuffix("/page") else path
    checkRelativePath(result)
    return urls.safeUrl(origin + result)
}

private fun JsonObject.coordinate(name: String, scale: Double): Double {
    val number = this[name].scalar()?.toDoubleOrNull()?.div(scale) ?: reject("Chybí souřadnice")
    checkRecipe(number.isFinite(), "Neplatná souřadnice")
    return number.coerceIn(0.0, 1.0)
}

internal fun normPoint(obj: JsonObject, scale: Double) = NormPoint(obj.coordinate("left", scale), obj.coordinate("top", scale))

internal fun normRect(obj: JsonObject, scale: Double): NormRect {
    val left = obj.coordinate("left", scale)
    val top = obj.coordinate("top", scale)
    return NormRect(left, top, obj.coordinate("width", scale).coerceAtMost(1 - left), obj.coordinate("height", scale).coerceAtMost(1 - top))
}

internal fun imageUrls(step: JsonObject, env: Env, urls: UrlPolicy, origin: String?): Map<String, String> {
    val spec = step["variants"]?.obj() ?: return step["images"].obj().mapValues { (_, expr) ->
        env.url(expr.string(), urls, origin)
    }
    val sizes = (env.at(spec["sizes"].string()) ?: env.at(spec["default"].string())).array()
    checkRecipe(sizes.size in 1..MAX_IMAGES, "Počet rozlišení")
    return sizes.withIndex().associate { (index, size) ->
        val pixels = size.scalar()?.toIntOrNull()?.takeIf { it > 0 } ?: reject("Neplatné rozlišení")
        val variant = env + ("variant" to JsonPrimitive(index + 1))
        pixels.toString() to variant.url(spec["url"].string(), urls, origin)
    }
}
