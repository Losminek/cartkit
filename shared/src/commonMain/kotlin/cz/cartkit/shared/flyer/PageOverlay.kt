package cz.cartkit.shared.flyer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.math.abs

internal val imageLabel = Regex("[A-Za-z0-9]{1,16}")
private const val OVERLAY_KEY = "_overlay"

/** K7 in pages.emit: an absent condition always matches. A missing value or a mismatch
 * omits the layer. Only a matching URL is resolved, validated and charged to MAX_OUTPUT. */
internal fun pageOverlay(step: JsonObject, env: Env, urls: UrlPolicy, origin: String?): String? {
    val spec = step["overlay"]?.obj() ?: return null
    val value = spec["value"]
    if (value != null && env.render(value.string(), urls) != spec["equals"].string()) return null
    return env.url(spec["url"].string(), urls, origin)
}

internal data class PageImages(val images: Map<String, String>, val overlay: String?,
                               val blocks: List<PennyTextBlock> = emptyList(), val searchChecked: Boolean = false, val cropVariant: String? = null,
    val cropItems: List<FlyerItem> = emptyList())

internal fun encodePageImages(ref: PageRef): String {
    val entries = ref.images.filterKeys(imageLabel::matches).toMutableMap()
    ref.cropVariant?.let { entries["_cropVariant"] = it }
    if (ref.cropItems.isNotEmpty()) entries["_cropItems"] = Json.encodeToString(ref.cropItems)
    ref.overlay?.let { entries[OVERLAY_KEY] = it }
    if (ref.searchChecked || ref.blocks.isNotEmpty()) entries["_search"] = Json.encodeToString(ref.blocks)
    return Json.encodeToString(entries)
}

internal fun decodePageImages(json: String): PageImages = decodePageImages(json, includeText = true)

internal fun decodePageImages(json: String, includeText: Boolean): PageImages {
    val entries = Json.decodeFromString<Map<String, String>>(json)
    return PageImages(entries.filterKeys(imageLabel::matches), entries[OVERLAY_KEY],
        entries["_search"]?.takeIf { includeText }?.let { Json.decodeFromString<List<PennyTextBlock>>(it) }.orEmpty(), "_search" in entries, entries["_cropVariant"],
        entries["_cropItems"]?.takeIf { includeText }?.let { Json.decodeFromString<List<FlyerItem>>(it) }.orEmpty())
}

/** The page-composite prefix names a published pair of URL digests (including queries). */
internal fun FlyerImageFiles.compositePath(chain: String, base: String, overlay: String?): String? {
    if (overlay == null) return null
    val policy = UrlPolicy(chain)
    fun digest(url: String) = path(chain, policy.safeUrl(url)).substringAfterLast('/').removeSuffix(".img")
    return try { "$chain/page-composite-${digest(base)}-${digest(overlay)}.img" }
    catch (_: RecipeError) { null }
}

// An old row keyed only by its overlay cannot identify a raw base, even if the URLs coincide.
internal fun FlyerImageFiles.storedBase(chain: String, stored: String, options: PageImages) =
    options.images.values.firstOrNull { it != options.overlay && path(chain, it) == stored }

internal fun FlyerImageFiles.isComposite(chain: String, stored: String, options: PageImages) =
    options.overlay != null && options.images.values.any { base ->
        val path = compositePath(chain, base, options.overlay)
        path != null && (stored == path || stored == path.removeSuffix(".img") + ".tmp")
    }

fun interface PageComposer {
    /** Returns the composed JPEG or throws RecipeError(DATA) for invalid input. */
    suspend fun compose(base: ByteArray, overlay: ByteArray): ByteArray
}

private const val MAX_LAYER_EDGE = 4096
private const val MAX_LAYER_PIXELS = 8_388_608

internal fun checkLayers(baseW: Int, baseH: Int, overlayW: Int, overlayH: Int) {
    fun fits(w: Int, h: Int) = w in 1..MAX_LAYER_EDGE && h in 1..MAX_LAYER_EDGE &&
        w.toLong() * h <= MAX_LAYER_PIXELS
    checkRecipe(fits(baseW, baseH) && fits(overlayW, overlayH), "Rozměry stránky mimo meze")
    val product = baseW.toLong() * overlayH
    checkRecipe(abs(product - overlayW.toLong() * baseH) * 100 <= product, "Odlišný poměr stran")
    checkRecipe(baseW * 4 >= overlayW && baseW <= overlayW * 4, "Měřítko mimo meze")
}
