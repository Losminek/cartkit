package cz.cartkit.shared.flyer

data class FlyerMeta(
    val id: String, val name: String, val from: String, val to: String, val region: String?,
    val detail: String? = null, val token: String? = null, val count: Int? = null, val cover: String? = null
)
data class PageRef(val number: Int, val images: Map<String, String>, val text: String?, val overlay: String? = null,
                   val blocks: List<PennyTextBlock> = emptyList(), val searchChecked: Boolean = false, val cropVariant: String? = null,
    val cropItems: List<FlyerItem> = emptyList())
@kotlinx.serialization.Serializable
data class NormPoint(val x: Double, val y: Double)
@kotlinx.serialization.Serializable
data class NormRect(val left: Double, val top: Double, val width: Double, val height: Double)
@kotlinx.serialization.Serializable
data class FlyerItem(
    val name: String, val price: Double?, val originalPrice: Double?, val unit: String?,
    val area: NormRect?, val page: Int?, val point: NormPoint? = null
)
interface FlyerSource {
    /** Kontakt přes všechny požadavky této instance obnovení. */
    val contacted: Boolean get() = false
    val diagnostics: FlyerDiagnostics get() = FlyerDiagnostics()
    val chainId: String
    suspend fun listCurrent(): List<FlyerMeta>
    suspend fun pages(meta: FlyerMeta): List<PageRef>
    suspend fun items(meta: FlyerMeta): List<FlyerItem>
}
