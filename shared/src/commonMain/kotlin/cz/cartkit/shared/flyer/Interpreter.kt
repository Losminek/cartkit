package cz.cartkit.shared.flyer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

data class ItemSample(val hotspotPages: Int, val productBatches: Int) {
    init { checkRecipe(hotspotPages in 1..MAX_PAGES && productBatches in 1..MAX_BATCHES, "Neplatný vzorek") }
}

data class FlyerDiagnostics(val omittedFlyers: Int = 0, val invalidItems: Int = 0)

/** Jedna instance = jedno obnovení jednoho řetězce a jedné pobočky. */
class Interpreter(
    private val recipe: Recipe, private val port: HttpPort, today: String,
    private val crypto: RecipeCrypto, parameters: Map<String, String> = emptyMap(),
    private val includeUpcoming: Boolean = false
) : FlyerSource {
    private val today = iso(today)
    private val globals = recipe.params + parameters.mapValues { (key, value) ->
        validate(key in recipe.params && value.length <= MAX_EXPR, "Neznámý nebo dlouhý parametr")
        JsonPrimitive(value)
    }
    override val chainId = recipe.chain
    private val urls = UrlPolicy(chainId)
    private val refresh = RefreshBudget()
    override val contacted get() = refresh.contacted
    private val lock = Mutex()
    private var currentFlyers: List<FlyerMeta>? = null
    private var productGroups: ProductIndex? = null
    override var diagnostics = FlyerDiagnostics()
        private set

    override suspend fun listCurrent(): List<FlyerMeta> = lock.withLock {
        currentFlyers?.let {
            diagnostics = diagnostics.copy(invalidItems = 0)
            return@withLock it.toList()
        }
        val flyers = mutableListOf<FlyerMeta>()
        var omitted = 0
        val requests = execute("list", onBadRow = { omitted++ }) { step, env, account ->
            val out = Output(step, env, urls)
            val from = iso(out.required("from"))
            val to = iso(out.required("to"))
            checkRecipe(from <= to, "Obrácená platnost")
            if (today in from..to || (includeUpcoming && today < from)) {
                // Multiple discovery teasers may point to the same publication.
                val id = out.required("id")
                if (recipe.platform != null && flyers.any { it.id == id }) return@execute
                if (flyers.size == REFRESH_FLYERS) omitted++
                else {
                    val flyer = FlyerMeta(id, out.required("name"), from, to,
                        out.value("region"), out.value("detail"), out.value("token"), out.integer("count"), env.coverUrl(step, urls))
                    account()
                    flyers += flyer
                }
            }
        }
        diagnostics = FlyerDiagnostics(omittedFlyers = omitted)
        if (flyers.isEmpty() && requests.missedOptional) {
            throw RecipeError("Publikace nenalezena", FailureKind.HTTP_STATUS, 404, diagnostics, contacted = true)
        }
        currentFlyers = flyers
        flyers.toList()
    }

    override suspend fun pages(meta: FlyerMeta): List<PageRef> = lock.withLock {
        diagnostics = diagnostics.copy(invalidItems = 0)
        val numbers = mutableSetOf<Int>()
        val reader = kotlinx.coroutines.currentCoroutineContext()[ReadPennyText]
        val pages = mutableListOf<PageRef>()
        data class Layer(val index: Int, val url: String, val width: Int, val height: Int)
        val layers = mutableListOf<Layer>()
        // Some recipes read the very same document for pages and positioned products.
        // Reuse its parsed JSON once, with a transport that cannot issue further requests.
        val pageSteps = recipe.programs.getValue("pages")
        val itemSteps = recipe.programs.getValue("items")
        val inlineItems = chainId in PRODUCT_CHAINS && itemSteps.isNotEmpty() &&
            itemSteps.first() == pageSteps.firstOrNull() && itemSteps.first()["op"].string() == "get" &&
            pageSteps.drop(1).all { it["op"].string() in setOf("each", "emit") } &&
            itemSteps.drop(1).none { it["op"].string() in setOf("get", "paginate") }
        var document: JsonElement? = null
        val requests = execute("pages", meta) { step, env, account ->
            val out = Output(step, env, urls)
            if (inlineItems && document == null) document = env["doc"]
            limit(pages.size < MAX_PAGES, "Příliš mnoho stránek")
            val origin = globals["imageOrigin"].scalar()
            val images = imageUrls(step, env, urls, origin)
            val overlay = pageOverlay(step, env, urls, origin)
            val page = PageRef(out.page("number") ?: reject("Chybí číslo stránky"), images, out.value("text"), overlay,
                cropVariant = step["cropVariant"]?.string())
            checkRecipe(numbers.add(page.number), "Duplicitní číslo stránky")
            account()
            val spec = step["searchLayer"]?.obj()
            val checked = reader?.checked?.get(page.number)
            if (spec != null && checked != null && checked.images == images && checked.overlay == overlay) {
                pages += page.copy(text = checked.text, blocks = checked.blocks, searchChecked = true)
                return@execute
            }
            if (reader != null && spec != null && overlay != null) {
                val width = env.render(spec["width"].string(), urls)?.toIntOrNull()
                val height = env.render(spec["height"].string(), urls)?.toIntOrNull()
                if (width != null && height != null)
                    layers += Layer(pages.size, env.url(spec["url"].string(), urls), width, height)
            }
            pages += page.copy(searchChecked = spec != null && reader != null && overlay == null)
        }
        // Publish the validated manifest independently of optional text. A restriction or
        // disconnect during enrichment still leaves the first viewer with usable page references.
        if (layers.isNotEmpty()) reader?.manifest?.invoke(pages.toList())
        var transient: RecipeError? = null
        for (layer in layers) {
            val body = try {
                kotlinx.coroutines.withContext(PennyLayerRequest()) { requests.fetch(layer.url, optional = true) }
            } catch (e: RecipeError) {
                if (e.kind == FailureKind.HTTP_STATUS && e.status in 500..599 && e.status != 503 && e.retryAfter == null) {
                    transient = e
                    continue
                }
                if (e.kind == FailureKind.NETWORK || e.status in setOf(429, 503)) reader?.partial?.invoke(pages.toList())
                val optionalFailure = e.kind in setOf(FailureKind.DATA, FailureKind.LIMIT) ||
                    (e.kind == FailureKind.HTTP_STATUS && e.status == 410)
                if (!optionalFailure || e.retryAfter != null) throw e
                null
            }
            val blocks = pennyBlocks(body.orEmpty(), layer.width, layer.height)
            val page = pages[layer.index]
            pages[layer.index] = page.copy(blocks = blocks, searchChecked = true,
                text = if (blocks.isEmpty()) page.text else blocks.joinToString(" ") { it.text })
        }
        transient?.let {
            reader?.partial?.invoke(pages.toList())
            throw it
        }
        val attached = document?.let { inlineProducts(meta, it) }.orEmpty()
        if (attached.isEmpty()) pages.toList() else pages.map { it.copy(cropItems = attached[it.number].orEmpty()) }
    }

    internal suspend fun inlineProducts(meta: FlyerMeta, doc: JsonElement): Map<Int?, List<FlyerItem>> {
        val rows = ItemRows()
        return try {
            execute("items", meta, document = doc, onBadRow = { rows.invalid++ }) { step, env, account ->
                rows.append { item(step, env).also { account() } }
            }
            packItems(checkedRows(rows, null).filter { it.page != null && (it.area != null || it.point != null) })
                .actions.items.groupBy { it.page }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyMap() // Optional suggestions cannot make a readable page fail.
        }
    }

    override suspend fun items(meta: FlyerMeta): List<FlyerItem> = items(meta, null)
    suspend fun items(meta: FlyerMeta, sample: ItemSample?): List<FlyerItem> = lock.withLock {
        diagnostics = diagnostics.copy(invalidItems = 0)
        val groupBy = recipe.programs.getValue("items").firstOrNull()?.get("groupBy")?.string()
        val rows = if (groupBy == null) {
            val result = ItemRows()
            execute("items", meta, sample, onBadRow = { result.invalid++ }) { step, env, account ->
                result.append { item(step, env).also { account() } }
            }
            result
        } else {
            // Publish only after all pages succeed. A smoke sample never fills the full index.
            val groups = if (sample != null) loadGroups(groupBy, sample)
                else productGroups ?: loadGroups(groupBy, null).also { productGroups = it }
            return@withLock checkedRows(groups.byFlyer[meta.id] ?: ItemRows(), groups)
        }
        checkedRows(rows, null)
    }

    private fun checkedRows(rows: ItemRows, index: ProductIndex?): List<FlyerItem> {
        diagnostics = diagnostics.copy(invalidItems = (index?.unassigned ?: 0) + rows.invalid)
        if (index != null && index.unassigned * 100 > BAD_PERCENT * index.total) {
            throw RecipeError("Příliš mnoho produktů bez ID", FailureKind.DATA, diagnostics = diagnostics, contacted = refresh.contacted)
        }
        if (rows.invalid * 100 > BAD_PERCENT * (rows.invalid + rows.values.size)) {
            throw RecipeError("Příliš mnoho vadných položek", FailureKind.DATA, diagnostics = diagnostics, contacted = refresh.contacted)
        }
        return rows.values.toList()
    }

    internal suspend fun sampleGroups(candidates: List<FlyerMeta>): Pair<FlyerMeta, List<FlyerItem>> = lock.withLock {
        val groupBy = recipe.programs.getValue("items").firstOrNull()?.get("groupBy")?.string()
            ?: reject("Chybí seskupení produktů")
        val ids = candidates.mapTo(mutableSetOf()) { it.id }
        checkRecipe(ids.isNotEmpty(), "Chybí hlavní leták")
        val index = loadGroups(groupBy, null) { groups -> ids.any { groups[it]?.values?.isNotEmpty() == true } }
        val chosen = candidates.firstOrNull { index.byFlyer[it.id]?.values?.isNotEmpty() == true }
            ?: reject("Ve vzorku chybí slíbené položky")
        chosen to checkedRows(index.byFlyer.getValue(chosen.id), index)
    }

    private suspend fun loadGroups(groupBy: String, sample: ItemSample?,
                                   stop: (Map<String, ItemRows>) -> Boolean = { false }): ProductIndex {
        val groups = mutableMapOf<String, ItemRows>()
        var unassigned = 0
        execute("items", sample = sample, onBadRow = { unassigned++ }, stopBatch = { stop(groups) }) { step, env, account ->
            val id = env.at(groupBy).scalar()?.takeIf { it.isNotBlank() } ?: reject("Chybí ID letáku produktu")
            groups.getOrPut(baseFlyerId(id)) { ItemRows() }.append { item(step, env).also { account() } }
        }
        return ProductIndex(groups, unassigned, unassigned + groups.values.sumOf { it.values.size + it.invalid })
    }

    private fun item(step: JsonObject, env: Env): FlyerItem {
        val out = Output(step, env, urls)
        val rect = step["rect"]?.string()
        val position = rect?.let { env.at(it).obj() }
        val scale = step["scale"].scalar()?.toDouble() ?: 1.0
        val point = recipe.platform == "publitas" && rect?.substringAfterLast('.') == "position"
        val price = out.money("price") ?: out.money("fallbackPrice")
        return FlyerItem(out.required("name"), price, out.money("originalPrice")?.takeIf { it > 0 && it != price },
            out.value("unit"), position?.takeUnless { point }?.let { normRect(it, scale) }, out.page("page"),
            position?.takeIf { point }?.let { normPoint(it, scale) })
    }

    private suspend fun execute(
        phase: String, meta: FlyerMeta? = null, sample: ItemSample? = null, onBadRow: (() -> Unit)? = null,
        stopBatch: () -> Boolean = { false }, document: JsonElement? = null, emit: suspend Requests.(JsonObject, Env, () -> Unit) -> Unit
    ): Requests {
        val cap = if (phase == "list") recipe.listRequests else PHASE_REQUESTS
        val input = when {
            document != null -> HttpPort { _, _, _ -> reject("Položky výřezu vyžadují další dokument") }
            chainId == "penny" && phase == "pages" -> PennyLayerPort(port)
            else -> port
        }
        val requests = Requests(input, urls, refresh, cap)
        val env = globals.toMutableMap()
        if (document != null) env["doc"] = document
        if (meta != null) {
            env["id"] = JsonPrimitive(meta.id)
            env["detail"] = JsonPrimitive(meta.detail)
            env["token"] = JsonPrimitive(meta.token)
            env["count"] = JsonPrimitive(meta.count)
        }
        try {
            Run(recipe.programs.getValue(phase), requests, urls, phase == "items", crypto, today,
                sample, onBadRow, stopBatch, distinctPublications = phase == "list" && recipe.platform != null,
                emit = emit).step(if (document == null) 0 else 1, env)
            return requests
        } catch (e: RecipeError) {
            if (!refresh.contacted || e.contacted) throw e
            throw RecipeError(e.message.orEmpty(), e.kind, e.status, e.diagnostics, true, e.retryAfter)
        }
    }
}

private val insertSuffix = Regex("-[2-9][0-9]*$|-1[0-9]+$")
internal fun baseFlyerId(id: String) = id.replace(insertSuffix, "")

private data class ProductIndex(val byFlyer: Map<String, ItemRows>, val unassigned: Int, val total: Int)

private class ItemRows {
    val values = mutableListOf<FlyerItem>()
    var invalid = 0
    fun append(read: () -> FlyerItem) {
        try {
            values += read()
        } catch (e: RecipeError) {
            if (e.kind != FailureKind.DATA) throw e
            invalid++
        }
    }
}

private class Output(private val step: JsonObject, private val env: Env, private val urls: UrlPolicy) {
    fun value(key: String) = step[key]?.let { env.render(it.string(), urls) }
    fun required(key: String) = value(key)?.takeIf { it.isNotBlank() } ?: reject("Chybí " + key)
    fun integer(key: String) = value(key)?.let { it.toIntOrNull()?.takeIf { n -> n >= 1 } ?: reject("Neplatné číslo stránky") }
    fun page(key: String) = integer(key)?.also { checkRecipe(it <= MAX_PAGES, "Číslo stránky mimo rozsah") }
    fun money(key: String) = value(key)?.let { it.toDoubleOrNull()?.takeIf { n -> n.isFinite() && n >= 0 } ?: reject("Neplatná cena") }
}
