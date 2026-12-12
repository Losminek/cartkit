package cz.cartkit.shared.flyer

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

// Klíč neobsahuje tělo odpovědi. Nový get přepíše doc a nastaví kurzor záchytu na začátek.
private data class DiscoveryBranch(val step: Int, val url: String, val inputs: Env)

internal class Run(
    private val steps: List<JsonObject>, private val requests: Requests, private val urls: UrlPolicy, private val items: Boolean,
    private val crypto: RecipeCrypto, private val today: String, private val sample: ItemSample?, private val onBadRow: (() -> Unit)?,
    private val stopBatch: () -> Boolean = { false }, private val distinctPublications: Boolean = false,
    private val emit: suspend Requests.(JsonObject, Env, () -> Unit) -> Unit
) {
    private var work = 0
    private var results = 0
    private var outputChars = 0L

    private val captures = CaptureScanner()
    private val completedBranches = mutableSetOf<DiscoveryBranch>()
    private var badRows = 0

    // U vazeb list deduplikuje publikace podle ID. Opakování celé úspěšné větve se stejnými
    // vstupy proto nemůže přidat publikaci. Pamatovat lze nejvýš tolik klíčů, kolik povolí
    // listRequests. Složité nebo dlouhé hodnoty se neukládají ani neporovnávají.
    private fun discoveryBranch(i: Int, url: String, env: Env): DiscoveryBranch? {
        val inputs = env - "doc"
        if (inputs.values.any { it !is JsonPrimitive || it.content.length > MAX_EXPR }) return null
        return DiscoveryBranch(i, url, inputs)
    }

    suspend fun step(i: Int, env: Env, scanFrom: Int = 0) {
        currentCoroutineContext().ensureActive()
        if (i == steps.size) return
        spendWork()
        val s = steps[i]
        fun key(k: String) = s[k].string()
        fun value(k: String) = env.render(key(k), urls) ?: reject("Chybí hodnota " + k)
        suspend fun next(name: String, node: JsonElement) = step(i + 1, env + (name to node), scanFrom)
        when (key("op")) {
            "get" -> {
                val origin = if (urls.chain == "rossmann") "https://www.rossmann.cz" else null
                val optional = "optional" in s
                val url = env.url(key("url"), urls, origin)
                val branch = if (optional && distinctPublications) discoveryBranch(i, url, env) else null
                if (branch != null && branch in completedBranches) return
                val previousResults = results
                val previousBadRows = badRows
                val text = requests.fetch(url, items || optional)
                if (text == null) {
                    if (optional) {
                        badRows++
                        onBadRow?.invoke()
                    }
                    return
                }
                val document = if (key("format") == "json") parseJson(text, RESPONSE_DEPTH)
                    else JsonPrimitive(text.replace("\r\n", "\n").replace('\r', '\n'))
                step(i + 1, env + ("doc" to document))
                // Přeskočit smíme jen větev, která přidala výsledek a nic nevynechala.
                if (branch != null && results > previousResults && results < REFRESH_FLYERS && badRows == previousBadRows) {
                    completedBranches.add(branch)
                }
            }
            "set" -> {
                val expression = s.getValue("value")
                val choices = alternatives(expression)
                val selected = if (choices.size == 1) env.render(choices.single(), urls) ?: reject("Chybí hodnota value")
                else choices.firstNotNullOfOrNull { env.render(it, urls)?.takeIf(String::isNotEmpty) }.orEmpty()
                next(key("as"), JsonPrimitive(selected))
            }
            "where" -> {
                val actual = env.render(key("value"), urls)
                val prefix = s["prefix"]
                val matches = if (prefix == null) actual == value("equals")
                    else actual != null && alternatives(prefix).any { actual.startsWith(it) }
                if (matches) step(i + 1, env, scanFrom)
            }
            "find" -> find(i, s, env, scanFrom)
            "parse" -> {
                val text = env.at(key("path")).string()
                captures.charge(text.length)
                next(key("as"), embeddedJson(text))
            }
            "each" -> {
                val rows = env.at(key("path")).array()
                budget(rows.size <= MAX_ROWS, "Příliš mnoho řádků")
                for ((n, row) in rows.withIndex()) {
                    row { step(i + 1, env + mapOf(key("as") to row, "index" to JsonPrimitive(n + 1)), scanFrom) }
                }
            }
            "lookup" -> {
                val node = env.at(key("path")).obj()[env.render(key("key"), urls)]
                if (node == null) reject("Nenalezený klíč spojení")
                next(key("as"), node)
            }
            "capture" -> {
                val text = env["doc"].string()
                val inMainCard = urls.chain == "rossmann" && scanFrom > 0 &&
                    steps.getOrNull(i - 1)?.get("after")?.string()?.contains("box-leaflet--main") == true
                val hit = captures.read(text, i, s, scanFrom, inMainCard)
                step(i + 1, env + (key("as") to hit.value), hit.nextOffset)
            }
            "dates" -> {
                val (from, to) = dateRange(value("value"), today)
                step(i + 1, env + mapOf("dayFrom" to JsonPrimitive(from), "dayTo" to JsonPrimitive(to)), scanFrom)
            }
            "range" -> {
                val count = value("value").toIntOrNull() ?: reject("Chybný počet stránek")
                checkRecipe(count in 0..MAX_PAGES, "Překročen počet stránek")
                for (page in 1..minOf(count, sample?.hotspotPages ?: count)) next("pageNumber", JsonPrimitive(page))
            }
            "paginate" -> paginate(i, s, env)
            "emit" -> {
                requests.emit(s, env) {
                    accountOutput(s, env)
                    budget(++results <= MAX_ROWS, "Překročen počet výsledků")
                }
            }
        }
    }

    private fun spendWork() = budget(++work <= MAX_WORK, "Překročen počet kroků a navštívených uzlů")

    /** K1: DFS v pořadí dokumentu. Na shodě přeskočí podstrom a spustí zbytek programu
     * v izolaci řádku each. Zásobník drží jen iterátory předků, každý uzel čerpá MAX_WORK. */
    private suspend fun find(i: Int, s: JsonObject, env: Env, scanFrom: Int) {
        val root = env.at(s["path"].string()) ?: reject("Chybí cesta pro find")
        val field = s["field"].string()
        val expected = JsonPrimitive(s["equals"].string())
        val target = s["as"].string()
        val pending = ArrayDeque<Iterator<JsonElement>>()
        pending.addLast(listOf(root).iterator())
        var matches = 0
        while (pending.isNotEmpty()) {
            val children = pending.last()
            if (!children.hasNext()) {
                pending.removeLast()
                continue
            }
            spendWork()
            when (val node = children.next()) {
                is JsonObject -> if (node[field] == expected) {
                    limit(++matches <= MAX_ROWS, "Příliš mnoho shod find")
                    row { step(i + 1, env + mapOf(target to node, "index" to JsonPrimitive(matches)), scanFrom) }
                } else pending.addLast(node.values.iterator())
                is JsonArray -> pending.addLast(node.iterator())
                is JsonPrimitive -> Unit
            }
        }
    }

    private fun accountOutput(step: JsonObject, env: Env) {
        var length = 0L
        for ((key, expr) in step) {
            length += when (key) {
                "images", "variants" -> imageUrls(step, env, urls, env["imageOrigin"].scalar()).values.sumOf { it.length }
                "cover" -> env.coverUrl(step, urls)?.length ?: 0
                "searchLayer" -> 0 // D40. Fetched text has independent per-page and phase limits.
                "overlay" -> pageOverlay(step, env, urls, env["imageOrigin"].scalar())?.length ?: 0
                else -> env.render(expr.string(), urls)?.length ?: 0
            }
        }
        outputChars += length
        budget(outputChars <= MAX_OUTPUT, "Překročena velikost výstupu")
    }

    private inline fun row(read: () -> Unit) {
        try {
            read()
        } catch (e: RecipeError) {
            if (e.kind != FailureKind.DATA || onBadRow == null) throw e
            badRows++
            onBadRow.invoke()
        }
    }

    private suspend fun paginate(i: Int, s: JsonObject, env: Env) {
        var seen = 0
        val batches = mutableSetOf<List<String>>()
        for (page in 0 until MAX_BATCHES) {
            val cursor = env + ("offset" to JsonPrimitive(page))
            val url = cursor.url(s["url"].string(), urls)
            val text = requests.fetch(url, optional = false) ?: reject("Chybí dávka")
            val doc = cursor + ("doc" to parseJson(text, RESPONSE_DEPTH))
            val rows = doc.at(s["rows"].string()).array()
            val total = doc.at(s["total"].string()).scalar()?.toIntOrNull() ?: reject("Chybí totalCount")
            budget(total <= MAX_ROWS && seen + rows.size <= MAX_ROWS, "Limit stránkování")
            val fingerprints = rows.map { row ->
                crypto.sha256(row.canonicalJson().toString().encodeToByteArray()).toHexString()
            }.sorted()
            checkRecipe(batches.add(fingerprints), "Opakovaná dávka")
            checkRecipe(total >= seen + rows.size, "Nesouhlasí totalCount")
            for ((n, row) in rows.withIndex()) {
                row { step(i + 1, doc + mapOf(s["as"].string() to row, "index" to JsonPrimitive(seen + n + 1))) }
            }
            seen += rows.size
            if (seen >= total || page + 1 == sample?.productBatches || stopBatch()) return
            checkRecipe(rows.isNotEmpty(), "Prázdná stránka před totalCount")
        }
        throw RecipeError("Stránkování nad limit", FailureKind.BUDGET)
    }
}

// Klíče objektu nemají pořadí. Pořadí uvnitř polí a typ každého skaláru jsou součástí řádku.
private fun JsonElement.canonicalJson(): JsonElement = when (this) {
    is JsonObject -> JsonObject(keys.sorted().associateWith { key -> getValue(key).canonicalJson() })
    is JsonArray -> JsonArray(map { it.canonicalJson() })
    is JsonPrimitive -> this
}
