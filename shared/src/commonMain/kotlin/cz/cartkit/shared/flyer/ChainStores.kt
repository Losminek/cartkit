package cz.cartkit.shared.flyer

import kotlinx.serialization.json.JsonArray

val IN_APP_FLYER_CHAINS = setOf("lidl", "kaufland", "penny", "billa", "globus", "rossmann", "teta")
val PRODUCT_CHAINS = setOf("lidl", "globus", "rossmann")
val NO_STRUCTURED_ITEMS = setOf("billa", "penny")

data class ChainStore(val id: String, val name: String, val city: String)
data class ChainStores(val param: String, val stores: List<ChainStore>)

internal val storeId = Regex("[A-Za-z0-9_-]{1,32}")
private val controls = Regex("""[\p{Cc}\p{Cf}\p{Cs}]""")

internal fun validStoreLabel(value: String): Boolean {
    val length = value.length - value.count { it.isLowSurrogate() }
    return length in 1..80 && !value.startsWith(' ') && !value.endsWith(' ') &&
        !controls.containsMatchIn(value) && value.none { it != ' ' && it.isWhitespace() }
}

internal fun readStores(bytes: ByteArray, recipe: Recipe): ChainStores = try {
    val root = strictJson(bytes).fields(setOf("schemaVersion", "chain", "param", "stores"))
    val param = root["param"].text()
    need(root["schemaVersion"].number() == 1L && root["chain"].text() == recipe.chain &&
        param in recipe.params, BundleError.VALIDATION)
    val rows = root["stores"] as? JsonArray ?: throw BundleException(BundleError.VALIDATION)
    need(rows.size in 1..500, BundleError.VALIDATION)
    val seen = mutableSetOf<String>()
    ChainStores(param, rows.map {
        val fields = it.fields(setOf("id", "name", "city"))
        val id = fields["id"].text()
        need(storeId.matches(id) && seen.add(id), BundleError.VALIDATION)
        val store = ChainStore(id, fields["name"].text(), fields["city"].text())
        need(validStoreLabel(store.name) && validStoreLabel(store.city), BundleError.VALIDATION)
        store
    })
} catch (_: BundleException) {
    throw BundleException(BundleError.VALIDATION)
}
