package cz.cartkit.shared.flyer

import kotlinx.serialization.json.*

private const val MAX_LIST_REQUESTS = 16

private val identifier = Regex("[A-Za-z][A-Za-z0-9_]{0,31}")
internal val placeholder = Regex("""\{([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)*)(?:\|(query|base|pad4|day|slug|pageBase))?\}""")
internal val capturePatterns = listOf("""[^"]+""", "[^<]+").associateWith(::Regex)
private val tagName = Regex("[a-z]{1,16}")
private val pathPattern = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)*""")
private val builtins = setOf("doc", "index", "variant", "offset", "pageNumber", "dayFrom", "dayTo", "id", "detail", "token", "count")

private fun JsonObject.keysOnly(allowed: Set<String>) =
    checkRecipe(keys.all { it in allowed }, "Neznámé pole schématu")

private fun names(obj: JsonObject, key: String) =
    obj[key]?.array()?.map { it.string() }?.toSet().orEmpty()

/**
 * Načítá jeden program nebo vazbu s discover. Deklarace a kontext operací se ověřují před přístupem k síti.
 * Volitelné kořenové listRequests zpřísní počet HTTP kontaktů fáze list (1–16, výchozí 16).
 * Platí i pro discover a každý skok přesměrování. Parametry prodejny jej nemohou přepsat.
 * K6 dovolí get.optional s celočíselnou hodnotou 404 jen v list po prvním get uvnitř větve each/find.
 * Obyčejná 404 zvýší omittedFlyers. Bez výsledků pak list skončí HTTP_STATUS 404.
 * Výzva serveru i u 404 ukončí fázi ihned. Ostatní HTTP a přenosové chyby fázi ukončí.
 */
class Recipe private constructor(
    val chain: String, internal val params: Map<String, JsonElement>,
    internal val programs: Map<String, List<JsonObject>>, internal val platform: String?,
    internal val listRequests: Int
) {
    companion object {
        fun load(bytes: ByteArray, templates: Map<String, ByteArray> = emptyMap()): Recipe {
            return try {
                read(bytes, templates)
            } catch (e: RecipeError) {
                if (e.kind != FailureKind.DATA) throw e
                throw RecipeError(e.message.orEmpty(), FailureKind.VALIDATION)
            }
        }

        private fun read(bytes: ByteArray, templates: Map<String, ByteArray>): Recipe {
            val root = versioned(bytes)
            val template = root["template"]?.string()
            val program = if (template == null) root else {
                root.keysOnly(setOf("schemaVersion", "chain", "template", "params", "discover", "listRequests"))
                val data = templates[template] ?: reject("Neznámá šablona")
                limit(data.size <= RECIPE_BYTES - bytes.size, "Složený recept nad 256 KiB")
                versioned(data)
            }
            val programKeys = setOf("schemaVersion", "vars", "list", "pages", "items")
            program.keysOnly(programKeys + if (template == null) setOf("params", "chain", "listRequests") else emptySet())
            val locals = names(program, "vars")
            val params = root["params"].obj()
            val chain = root["chain"].string()
            checkRecipe(identifier.matches(chain), "Chybné ID řetězce")
            checkRecipe((locals + params.keys).all { identifier.matches(it) && it !in builtins }
                && locals.intersect(params.keys).isEmpty() && locals.size + params.size <= MAX_NAMES, "Kolize nebo limit jmen")
            params.values.forEach { checkRecipe(it.string().length <= MAX_EXPR, "Dlouhý parametr") }
            val urls = UrlPolicy(chain)
            params.values.filter { "://" in it.string() }.forEach { urls.safeUrl(it.string()) }
            val known = locals + params.keys + builtins
            var total = 0
            val programs = listOf("list", "pages", "items").associateWith { phase ->
                val prefix = if (phase == "list") root["discover"]?.array().orEmpty() else emptyList()
                checkRecipe(prefix.none { it.obj()["op"].string() == "emit" }, "discover nesmí emitovat")
                val steps = (prefix + program[phase].array()).map { it.obj() }
                total += steps.size
                limit(total <= MAX_STEPS, "Více než 64 kroků")
                val grouped = steps.firstOrNull()?.containsKey("groupBy") == true
                val inputs = if (grouped) known - setOf("id", "detail", "token", "count") else known
                var sawGet = false
                var insideRow = false
                steps.forEachIndexed { index, step ->
                    validateStep(step, phase, inputs, locals, urls)
                    if ("optional" in step) validate(phase == "list" && sawGet && insideRow,
                        "Volitelný get vyžaduje předchozí get a řádek each/find v list")
                    when (step["op"].string()) {
                        "get" -> sawGet = true
                        "each", "find" -> insideRow = true
                    }
                    if ("groupBy" in step) {
                        validate(chain == "globus" && phase == "items" && index == 0 && steps.size == 2 &&
                            step["groupBy"].string().startsWith(step["as"].string() + "."),
                            "Seskupení vyžaduje produktovou dávku Globusu a jediný emit")
                    }
                    checkRecipe((step["op"].string() == "emit") == (index == steps.lastIndex), "emit musí uzavírat větev")
                }
                steps
            }
            val listRequests = root["listRequests"]?.let { value ->
                val count = (value as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toIntOrNull()
                    ?: reject("Limit požadavků seznamu musí být celé číslo")
                checkRecipe(count in 1..MAX_LIST_REQUESTS, "Limit požadavků seznamu musí být 1 až 16")
                count
            } ?: MAX_LIST_REQUESTS
            return Recipe(chain, params, programs, template, listRequests)
        }

        private fun versioned(bytes: ByteArray): JsonObject {
            // Preserve the existing size, depth and token categories before strict key validation.
            parseJson(decode(bytes, RECIPE_BYTES), RECIPE_DEPTH)
            val obj = try { strictJson(bytes).obj() }
                catch (_: BundleException) { reject("Neplatný recept nebo duplicitní klíč") }
            checkRecipe(obj["schemaVersion"] == JsonPrimitive(1), "Neznámá verze schématu")
            return obj
        }
    }
}

private fun validateValue(text: String, known: Set<String>) {
    checkRecipe(text.length <= MAX_EXPR, "Dlouhá šablona")
    val rest = placeholder.replace(text) { match ->
        checkRecipe(match.groupValues[1].substringBefore('.') in known, "Neznámá proměnná ve čtení")
        ""
    }
    checkRecipe('{' !in rest && '}' !in rest, "Neplatná šablona")
}

private fun validateStep(s: JsonObject, phase: String, known: Set<String>, locals: Set<String>, urls: UrlPolicy) {
    val op = s["op"].string()
    val fields = when (op) {
        "get" -> "url format optional?"
        "set" -> "as value"
        "each", "parse" -> "as path"
        "find" -> "as path field equals"
        "where" -> "value equals? prefix?"
        "lookup" -> "as path key"
        "capture" -> "as after pattern tag?"
        "dates" -> "value"
        "range" -> "value"
        "paginate" -> "url rows total as groupBy?"
        "emit" -> when (phase) {
            "list" -> "id name from to region? detail? token? count? cover?"
            "pages" -> "number images? variants? cropVariant? text? overlay? searchLayer?"
            else -> "name price? fallbackPrice? originalPrice? unit? rect? scale? page?"
        }
        else -> reject("Neznámá operace")
    }.split(' ')
    if (op == "where") checkRecipe(("equals" in s) xor ("prefix" in s), "Zvol jednu podmínku")
    if (op == "capture" && s["pattern"] == JsonPrimitive("json"))
        checkRecipe("tag" !in s, "JSON záchyt čte celý doc")
    if (op == "emit" && phase == "pages") checkRecipe(("images" in s) xor ("variants" in s), "Zvol jeden zdroj obrázků")
    s.keysOnly(fields.map { it.trimEnd('?') }.toSet() + "op")
    for (field in fields) {
        val key = field.trimEnd('?')
        val value = s[key] ?: if (key == field) reject("Chybí pole " + key) else continue
        when (key) {
            "url" -> validateUrl(value.string(), known, urls)
            "cover" -> alternatives(value).forEach { validateUrl(it, known, urls) }
            "cropVariant" -> checkRecipe(s["images"]?.obj()?.containsKey(value.string()) == true,
                "Varianta výřezu musí být klíčem images")
            "images" -> {
                val images = value.obj()
                checkRecipe(images.size in 1..MAX_IMAGES, "Počet rozlišení")
                checkRecipe(images.keys.all(imageLabel::matches), "Neplatné označení rozlišení")
                images.values.forEach { validateUrl(it.string(), known, urls) }
            }
            "searchLayer" -> {
                val spec = value.obj()
                checkRecipe(urls.chain == "penny" && "overlay" in s && s["overlay"].obj()["value"] != null &&
                    spec["format"].string() == "flippingbook-search", "Neplatná textová vrstva")
                spec.keysOnly(setOf("format", "url", "width", "height"))
                validateUrl(spec["url"].string(), known, urls)
                validateValue(spec["width"].string(), known)
                validateValue(spec["height"].string(), known)
            }
            "overlay" -> {
                val spec = value.obj()
                spec.keysOnly(setOf("url", "value", "equals"))
                validateUrl(spec["url"].string(), known, urls)
                checkRecipe(("value" in spec) == ("equals" in spec), "Neúplná podmínka překryvu")
                if ("value" in spec) {
                    validateValue(spec["value"].string(), known)
                    val expected = spec["equals"].string()
                    validateLiteral(expected)
                    checkRecipe(expected.isNotEmpty(), "Prázdný literál překryvu")
                }
            }
            "variants" -> {
                val spec = value.obj()
                spec.keysOnly(setOf("sizes", "default", "url"))
                for (field in listOf("sizes", "default")) validatePath(spec[field].string(), known)
                validateUrl(spec["url"].string(), known, urls)
            }
            "optional" -> checkRecipe(value == JsonPrimitive(404), "Volitelný je jen stav 404")
            "field" -> checkRecipe(identifier.matches(value.string()), "Chybné jméno pole")
            "equals" -> if (op == "find") validateLiteral(value.string()) else validateValue(value.string(), known)
            "prefix" -> for (prefix in alternatives(value)) {
                validateLiteral(prefix)
                checkRecipe(prefix.isNotEmpty(), "Prázdná předpona")
            }
            "value" -> if (op == "set") alternatives(value).forEach { validateValue(it, known) }
                else validateValue(value.string(), known)
            "format" -> checkRecipe(value.string() in setOf("text", "json"), "Neznámý formát")
            "as" -> checkRecipe(value.string() in locals, "Nedeklarovaný cíl zápisu")
            "tag" -> checkRecipe(tagName.matches(value.string()), "Chybný tag")
            "after" -> checkRecipe(value.string().length in 1..MAX_MARKER, "Chybná značka")
            "pattern" -> checkRecipe(value.string() == "json" || value.string() in capturePatterns, "Nepovolený regex")
            "path", "rows", "total", "rect", "groupBy" -> validatePath(value.string(), known)
            "scale" -> checkRecipe(value.string() in setOf("1", "100"), "Chybné měřítko")
            else -> validateValue(value.string(), known)
        }
    }
}

private fun validateLiteral(text: String) {
    checkRecipe(text.length <= MAX_EXPR && '{' !in text && '}' !in text, "Očekáván literál")
}

/** set.value, where.prefix a emit.cover přijímají jeden řetězec nebo pole 1–2 řetězců.
 * Jediná šablona set vyžaduje hodnotu (DATA). Dvojice vybere první neprázdnou nebo vrátí "". */
internal fun alternatives(value: JsonElement): List<String> {
    if (value !is JsonArray) return listOf(value.string())
    checkRecipe(value.size in 1..2, "Očekávána jedna až dvě možnosti")
    return value.map { it.string() }
}

private fun validatePath(path: String, known: Set<String>) {
    checkRecipe(path.length <= MAX_PATH && pathPattern.matches(path)
        && path.substringBefore('.') in known, "Chybná cesta")
}

private fun validateUrl(text: String, known: Set<String>, urls: UrlPolicy) {
    validateValue(text, known)
    for (field in placeholder.findAll(text)) {
        val mode = field.groupValues[2]
        val leading = field.range.first == 0 && mode in listOf("", "base", "pageBase")
        validate(leading || mode == "query", "Nezakódovaná část URL")
        if (leading) validate(text.getOrNull(field.range.last + 1) in listOf(null, '/', '?'), "Neúplný základ URL")
    }
    if (!text.startsWith('{')) urls.safeUrl(placeholder.replace(text, "x"))
}
