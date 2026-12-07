package cz.cartkit.app.cards

import android.app.Application
import android.content.Context
import cz.cartkit.app.appearanceStore
import cz.cartkit.app.readAppearance
import cz.cartkit.app.media.TransferPhotoCodec
import cz.cartkit.shared.chain.*
import cz.cartkit.shared.flyer.BundleResult
import cz.cartkit.shared.flyer.RecipeSet
import cz.cartkit.shared.flyer.logoHosts
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.time.Clock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal fun removeLogoFile(file: File, clearPath: () -> Unit) {
    Files.deleteIfExists(file.toPath())
    clearPath()
}

internal suspend fun collectLogoChanges(activations: Flow<Boolean>, process: suspend (Boolean) -> Unit) {
    // Jeden collector řadí invalidaci termínu až za případný probíhající přenos.
    merge(CardStorage.version.map { true }, activations).collect { refresh ->
        try {
            process(refresh)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Další změna karet nebo aktivace sady zkusí zápis znovu.
        }
    }
}

internal class CardLogos(
    private val app: Application,
    internal val transport: LogoTransport,
    private val isolatedRepo: cz.cartkit.shared.ShoppingRepository?,
) {
    private val cacheDir = File(CardStorage.mediaRoot(app), "logos")
    private val repo get() = isolatedRepo ?: CardStorage.repository(app)
    private val changes = MutableStateFlow(0L)
    val version = changes.asStateFlow()
    fun file(chain: String?) = if (ChainCatalog.entries.any { it.id == chain }) File(cacheDir, "$chain.png") else null

    private inline fun <T> withCacheLock(action: () -> T): T = synchronized(CardStorage) {
        try { action() }
        catch (e: android.database.SQLException) { throw java.io.IOException("Logo storage", e) }
    }

    private val cache = object : LogoCache {
        override fun attempt(chain: String) = withCacheLock {
            repo.logoRecord(chain)?.let { LogoAttempt(it.nextAttemptAt, it.connectionFailures, it.notFoundStreak) } ?: LogoAttempt()
        }
        override fun record(chain: String, attempt: LogoAttempt) = withCacheLock {
            repo.recordLogo(chain, repo.logoRecord(chain)?.path, attempt.next, attempt.failures, attempt.notFound)
        }
        override fun store(chain: String, bytes: ByteArray) = withCacheLock {
            Files.createDirectories(cacheDir.toPath())
            val temporary = File.createTempFile("download-", ".tmp", cacheDir)
            try {
                try { TransferPhotoCodec.logo(bytes, temporary) }
                catch (e: android.graphics.ImageDecoder.DecodeException) { throw IllegalArgumentException("Invalid logo", e) }
                Files.move(temporary.toPath(), requireNotNull(file(chain)).toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING)
                updatePath(chain, "logos/$chain.png")
            } finally { temporary.delete() }
            Unit
        }
        override fun remove(chain: String) = withCacheLock {
            removeLogoFile(requireNotNull(file(chain))) { updatePath(chain, null) }
        }
        private fun updatePath(chain: String, path: String?) {
            val prior = attempt(chain)
            repo.recordLogo(chain, path, prior.next, prior.failures, prior.notFound)
            changes.update { it + 1 }
        }
        override fun clear() = withCacheLock {
            val database = repo
            check(cacheDir.deleteRecursively())
            database.clearLogoPaths()
            changes.update { it + 1 }
        }
    }

    private val recipes = CardStorage.recipes(app)
    private val logoSources = if (isolatedRepo == null)
        app.getSharedPreferences("recipe-logo-sources", Context.MODE_PRIVATE) else null
    private val sessionSources = mutableMapOf<String, String>()

    private var currentRecipes: RecipeSet? = null

    private fun updateLogoSources(chains: List<String>) {
        currentRecipes = null
        if (chains.isEmpty()) return
        val bundles = recipes.bundles() ?: return
        val active = (bundles.state() as? BundleResult.Ok)?.value?.content ?: return
        currentRecipes = active
        withCacheLock {
            val edit = logoSources?.edit()
            for (chain in chains) {
                val url = active.chain(chain)?.logoUrl.orEmpty()
                val previous = logoSources?.getString(chain, null) ?: sessionSources[chain]
                    ?: bundles.bundledContent.chain(chain)?.logoUrl.orEmpty()
                resetChangedLogo(chain, previous, url, cache)
                if (edit == null) sessionSources[chain] = url
                else if (previous != url || !logoSources.contains(chain)) edit.putString(chain, url)
            }
            if (edit != null) check(edit.commit())
        }
    }

    private val service = LogoService(
        chains = ChainCatalog.entries.map { it.id }.toSet(),
        source = RecipeLogoSource { currentRecipes },
        hosts = ::logoHosts, transport = transport, cache = cache, clock = Clock.System
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    fun close() = scope.cancel()

    init {
        scope.launch {
            app.appearanceStore.data.map { readAppearance(it).logos }
                .catch { if (it is java.io.IOException) emit(false) else throw it }
                .distinctUntilChanged().collectLatest { enabled ->
                try {
                    service.configure(enabled)
                    if (enabled) {
                        val activations = recipes.bundles()?.activations?.filterNotNull()?.map { false } ?: emptyFlow()
                        collectLogoChanges(activations) { refresh ->
                            val chains = if (refresh) synchronized(CardStorage) {
                                val active = repo.cards().map { it.storeId }.toSet()
                                repo.stores().filter { it.id in active }.mapNotNull { it.chainId }.distinct()
                            } else ChainCatalog.entries.map { it.id }
                            updateLogoSources(chains)
                            if (refresh) {
                                service.refreshAll(chains)
                                changes.update { it + 1 }
                            }
                        }
                    }
                    changes.update { it + 1 }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Storage or decode failure. Tiles retain the color fallback. */ }
            }
        }
    }
}
