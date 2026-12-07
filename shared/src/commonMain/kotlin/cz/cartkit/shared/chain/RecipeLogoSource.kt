package cz.cartkit.shared.chain

import cz.cartkit.shared.flyer.RecipeSet
import kotlinx.coroutines.CancellationException

class RecipeLogoSource(private val active: () -> RecipeSet?) : LogoUrlSource {
    override fun url(chainId: String): String? = try {
        active()?.chain(chainId)?.logoUrl
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
