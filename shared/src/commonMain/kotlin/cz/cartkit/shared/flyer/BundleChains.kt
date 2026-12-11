package cz.cartkit.shared.flyer

import kotlinx.serialization.json.*
import cz.cartkit.shared.chain.ChainCatalog

data class ChainInfo(val chainId: String, val webUrl: String?, val logo: String?, val recipe: String?,
                     val stores: String? = null, val kupiUrl: String? = null)
private val webHosts = mapOf(
    "lidl" to "www.lidl.cz", "kaufland" to "prodejny.kaufland.cz", "penny" to "www.penny.cz",
    "albert" to "www.albert.cz", "billa" to "www.billa.cz", "tesco" to "www.itesco.cz",
    "globus" to "www.globus.cz", "dm" to "www.dm.cz", "rossmann" to "www.rossmann.cz",
    "teta" to "www.tetadrogerie.cz", "makro" to "letaky.makro.cz", "obi" to "www.obi.cz",
    "bauhaus" to "www.bauhaus.cz", "datart" to "www.datart.cz", "superzoo" to "www.superzoo.cz"
)
private val legacyIds = setOf("lidl", "kaufland", "penny", "albert", "billa", "tesco", "globus", "dm", "rossmann", "teta")
// The schema-1 URL is checked during parsing and discarded. There is no runtime logo URL source.
private const val OLD_ALBERT_CDN = "static.albert.cz"
private const val OLD_BILLA_CDN = "assets-eu-01.kc-usercontent.com"
private fun legacyIconDomain(id: String): String? = when (id) {
    "albert" -> OLD_ALBERT_CDN
    "billa" -> OLD_BILLA_CDN
    "lidl", "globus", "dm", "rossmann", "teta" -> webHosts[id]
    else -> null
}

private const val BILLA_LOGO_PREFIX = "/0463a531-feb4-01ea-1c62-2927429dcf8a/"
private val cdnSegment = Regex("[A-Za-z0-9._~-]*")

private fun legacyIconPath(chainId: String, rawPath: String): Boolean {
    if (chainId != "billa") return true
    // Keep the tenant boundary independent of URL decoding or dot-segment normalization on the CDN.
    return rawPath.startsWith(BILLA_LOGO_PREFIX) && rawPath.split('/').all {
        it != "." && it != ".." && cdnSegment.matches(it)
    }
}

private val kupiLink = Regex("""https://www\.kupi\.cz/slevy/[a-z0-9-]{1,40}""")
private val webOnly = ChainCatalog.entries.map { it.id }.toSet() - IN_APP_FLYER_CHAINS
private val forbiddenUrlChars = "\\\"<>#{}|^`[]"
private val dnsName = Regex("""(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?""")

private fun allowedUrl(url: String, hosts: Set<String>, pathAllowed: (String) -> Boolean = { true }): Boolean {
    if (url.length > MAX_URL || !url.startsWith("https://") || url.any { it !in '!'..'~' || it in forbiddenUrlChars }) return false
    val target = url.substring(8).substringBefore('?')
    val authority = target.substringBefore('/')
    return authority.removeSuffix(":443") in hosts && pathAllowed(target.substring(authority.length)) && url.indices.all { i ->
        url[i] != '%' || i + 2 < url.length && url.substring(i + 1, i + 3).all { it in "0123456789abcdefABCDEF" }
    }
}

enum class EndpointRole { PRIMARY, MIRROR }
data class RecipeEndpoint(val baseUrl: String, val role: EndpointRole)
class RecipeEndpointPolicy(hosts: Set<String> = emptySet()) {
    private val hosts = hosts.toSet()
    fun check(endpoint: RecipeEndpoint): BundleResult<RecipeEndpoint> = checked {
        val chainDomains = setOf("www.kupi.cz", "kupi.cz", OLD_ALBERT_CDN, OLD_BILLA_CDN) + webHosts.values + chainHosts.values.flatten()
        need(hosts.all { dnsName.matches(it) && it !in chainDomains }, BundleError.CONFIGURATION)
        need(allowedUrl(endpoint.baseUrl, hosts), BundleError.VALIDATION)
        endpoint
    }
}

class RecipeSet internal constructor(
    private val links: Map<String, ChainInfo>, private val programs: Map<String, Recipe>, val recipeFileCount: Int,
    private val crypto: RecipeCrypto, private val branches: Map<String, ChainStores> = emptyMap(),
    private val logos: Map<String, ByteArray> = emptyMap()
) : FlyerWebLinks {
    val logoCount get() = logos.size
    fun logoBytes(id: String): ByteArray? = links[id]?.logo?.let { logos[it]?.copyOf() }
    fun chain(id: String) = links[id]
    fun stores(chainId: String) = branches[chainId]?.let { it.copy(stores = it.stores.toList()) }
    fun recipe(id: String) = programs[id]
    fun facade(chainId: String, port: HttpPort, today: String, parameters: Map<String, String> = emptyMap(),
               includeUpcoming: Boolean = false) =
        FlyerFacade(chainId, this) {
            val program = programs[chainId] ?: throw RecipeError("Řetězec má jen webový odkaz", FailureKind.VALIDATION)
            Interpreter(program, port, today, crypto, parameters, includeUpcoming)
        }
    override fun webUrl(chainId: String) = links[chainId]?.webUrl.orEmpty()
}

internal fun validateContents(files: Map<String, ByteArray>, crypto: RecipeCrypto, schema: Int = SUPPORTED_RECIPE_SCHEMA): RecipeSet {
    val catalog = files["chains.json"] ?: throw BundleException(BundleError.COMPLETENESS)
    val chains = try { readCatalog(catalog, schema) }
    catch (_: BundleException) { throw BundleException(BundleError.VALIDATION) }
    return compileCatalog(chains, files, crypto)
}

private fun readCatalog(bytes: ByteArray, schema: Int): Map<String, ChainInfo> {
    val rows = strictJson(bytes) as? JsonArray ?: throw BundleException(BundleError.VALIDATION)
    val chains = mutableMapOf<String, ChainInfo>()
    val optionalFields = setOf("recipe", "stores", "kupiUrl")
    for (row in rows) {
        val obj = if (schema == 1) row.fields(setOf("chainId", "webUrl"), optionalFields + "logoUrl")
            else row.fields(setOf("chainId"), optionalFields + setOf("webUrl", "logo"))
        fun optional(key: String) = obj[key]?.takeUnless { it == JsonNull }?.text()
        val id = obj["chainId"].text()
        val info = ChainInfo(id, if (schema == 1) obj["webUrl"].text() else optional("webUrl"), optional("logo"), optional("recipe"), optional("stores"), obj["kupiUrl"]?.text())
        need(info.kupiUrl == null || kupiLink.matches(info.kupiUrl), BundleError.VALIDATION)
        need(info.stores == null || (info.recipe != null && fileName.matches(info.stores)), BundleError.VALIDATION)
        need(ChainCatalog.entries.any { it.id == id } && chains.put(id, info) == null, BundleError.VALIDATION)
        info.webUrl?.let { need(allowedUrl(it, setOfNotNull(webHosts[id])), BundleError.VALIDATION) }
        optional("logoUrl")?.let { url ->
            need(allowedUrl(url, setOfNotNull(legacyIconDomain(id))) { legacyIconPath(id, it) }, BundleError.VALIDATION)
        }
        need(info.recipe == null || id !in webOnly, BundleError.VALIDATION)
    }
    if (schema == 1) need(chains.keys == legacyIds, BundleError.VALIDATION)
    return chains
}

private fun compileCatalog(chains: Map<String, ChainInfo>, files: Map<String, ByteArray>, crypto: RecipeCrypto): RecipeSet {
    val logos = files.filterKeys(logoName::matches)
    for ((name, data) in logos) need(validBundleLogo(name, data), BundleError.VALIDATION)
    need(chains.values.mapNotNull { it.logo }.toSet() == logos.keys, BundleError.VALIDATION)
    val recipes = files - logos.keys - "chains.json"
    val storeFiles = chains.values.mapNotNull { it.stores }.toSet()
    val templates = (recipes - storeFiles).mapKeys { it.key.removeSuffix(".json") }
    val used = mutableSetOf<String>()
    val programs = mutableMapOf<String, Recipe>()
    val branches = mutableMapOf<String, ChainStores>()
    for ((id, chain) in chains) {
        val name = chain.recipe ?: continue
        val bytes = recipes[name] ?: throw BundleException(BundleError.VALIDATION)
        val recipe = try { Recipe.load(bytes, templates) }
        catch (_: RecipeError) { throw BundleException(BundleError.VALIDATION) }
        need(recipe.chain == id, BundleError.VALIDATION)
        used += name
        recipe.platform?.let { used += "$it.json" }
        chain.stores?.let { path ->
            branches[id] = readStores(recipes[path] ?: throw BundleException(BundleError.VALIDATION), recipe)
            used += path
        }
        programs[id] = recipe
    }
    // Každá šablona musí projít validací v kontextu skutečného řetězce.
    need(used == recipes.keys, BundleError.VALIDATION)
    return RecipeSet(chains, programs, recipes.size - storeFiles.size, crypto, branches, logos.mapValues { it.value.copyOf() })
}
