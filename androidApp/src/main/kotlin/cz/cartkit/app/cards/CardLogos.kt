package cz.cartkit.app.cards

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.LruCache
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import cz.cartkit.app.media.PhotoCodec
import cz.cartkit.shared.card.StoreCard
import cz.cartkit.shared.chain.ChainCatalog
import cz.cartkit.shared.flyer.BundleResult
import cz.cartkit.shared.flyer.RecipeBundles
import cz.cartkit.shared.flyer.RecipeSet
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal class CardLogos(
    bundles: RecipeBundles?,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val logosEnabled: Flow<Boolean> = flowOf(true),
    private val checkRecipes: suspend () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val chainIds = ChainCatalog.entries.map { it.id }.toSet()
    private var checkJob: Job? = null
    val edition = bundles?.activations?.map {
        (bundles.state() as? BundleResult.Ok)?.value?.content?.let(::LogoEdition)
    }?.stateIn(scope, SharingStarted.Eagerly, null) ?: MutableStateFlow<LogoEdition?>(null)

    suspend fun checkWhileCardsOpen(rows: Flow<List<StoreCard>>) {
        rows.distinctUntilChanged().map { cards -> cards.any { it.store.chainId in chainIds } }
            .distinctUntilChanged()
            .collect { hasKnownCard -> if (hasKnownCard) requestCheck() }
    }

    // Při zapnutých logách sleduje karty obrazovka. Běžící kontrolu drží CardStorage i po odchodu.
    // Volbu čteme před předáním plánovači, aby mohl zaznamenat skutečný výsledek pokusu.
    @Synchronized private fun requestCheck() {
        if (checkJob?.isActive == true) return
        checkJob = scope.launch {
            try {
                if (logosEnabled.first()) checkRecipes()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Dlaždice dál používají aktivní sadu. */ }
        }
    }

    fun close() = scope.cancel()
}

/** One bounded bitmap cache per active edition. Old entries disappear with their edition. */
internal class LogoEdition(private val set: RecipeSet) {
    private data class Key(val chain: String, val pixels: Int)
    private val cache = object : LruCache<Key, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: Key, value: Bitmap) = value.allocationByteCount
    }

    fun hasLogo(chain: String) = set.chain(chain)?.logo != null

    @Synchronized fun bitmap(chain: String, pixels: Int): Bitmap? {
        val key = Key(chain, pixels)
        cache.get(key)?.let { return it }
        val bytes = set.logoBytes(chain) ?: return null
        return try {
            PhotoCodec.readLogo(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), pixels).also { cache.put(key, it) }
        } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null }
    }

}

@Composable
internal fun bundleLogo(logos: CardLogos?, chain: String?, enabled: Boolean, edge: Dp): ImageBitmap? {
    if (!enabled || logos == null || chain == null) return null
    val edition = logos.edition.collectAsState().value ?: return null
    if (!edition.hasLogo(chain)) return null
    val pixels = with(LocalDensity.current) { edge.roundToPx().coerceIn(1, 1024) }
    return key(edition, chain, pixels) {
        produceState<ImageBitmap?>(null) {
            value = withContext(Dispatchers.IO) { edition.bitmap(chain, pixels)?.asImageBitmap() }
        }.value
    }
}
