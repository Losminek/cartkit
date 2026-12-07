package cz.cartkit.shared.flyer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class FailureKind { NETWORK, HTTP_STATUS, LIMIT, VALIDATION, DATA, BUDGET }

class RecipeError(
    message: String,
    val kind: FailureKind = FailureKind.DATA,
    val status: Int? = null,
    val diagnostics: FlyerDiagnostics = FlyerDiagnostics(),
    val contacted: Boolean = false,
    val retryAfter: String? = null
) : Exception(message)

internal fun reject(message: String): Nothing = throw RecipeError(message)
internal fun checkRecipe(ok: Boolean, message: String) { if (!ok) reject(message) }
internal fun limit(ok: Boolean, message: String) { if (!ok) throw RecipeError(message, FailureKind.LIMIT) }
internal fun budget(ok: Boolean, message: String) { if (!ok) throw RecipeError(message, FailureKind.BUDGET) }
internal fun validate(ok: Boolean, message: String) { if (!ok) throw RecipeError(message, FailureKind.VALIDATION) }

fun interface FlyerWebLinks {
    fun webUrl(chainId: String): String
}

sealed interface FlyerResult<out T> {
    val chainId: String
    val webUrl: String
    data class Success<T>(override val chainId: String, override val webUrl: String, val value: T, val diagnostics: FlyerDiagnostics) : FlyerResult<T>
    /** UI vybírá lokalizovaný text podle kind; message slouží lokální diagnostice. */
    data class Failure(override val chainId: String, override val webUrl: String, val kind: FailureKind,
                       val message: String, val status: Int? = null,
                       val diagnostics: FlyerDiagnostics = FlyerDiagnostics(), val contacted: Boolean = false,
                       val retryAfter: String? = null) : FlyerResult<Nothing>
}

/** Jedna instance obsluhuje jedno obnovení. Factory zahrnuje i validaci receptu. */
class FlyerFacade(private val chainId: String, private val links: FlyerWebLinks, create: () -> FlyerSource) {
    private val lock = Mutex()
    private val source = lazy {
        create().also { validate(it.chainId == chainId, "Recept jiného řetězce") }
    }

    private val contacted get() = source.isInitialized() && source.value.contacted

    private suspend fun <T> read(operation: suspend FlyerSource.() -> T): FlyerResult<T> = lock.withLock {
        val webUrl = try {
            links.webUrl(chainId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@withLock FlyerResult.Failure(chainId, "", FailureKind.VALIDATION, "Chybí odkaz řetězce")
        }
        try {
            val current = source.value
            FlyerResult.Success(chainId, webUrl, current.operation(), current.diagnostics)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RecipeError) {
            FlyerResult.Failure(chainId, webUrl, e.kind, e.message.orEmpty(), e.status, e.diagnostics, e.contacted || contacted, e.retryAfter)
        } catch (_: Exception) {
            FlyerResult.Failure(chainId, webUrl, FailureKind.DATA, "Zdroj letáků selhal", contacted = contacted)
        }
    }

    suspend fun listCurrent() = read { listCurrent() }
    suspend fun pages(meta: FlyerMeta) = read { pages(meta) }
    suspend fun items(meta: FlyerMeta) = read {
        validate(chainId !in NO_STRUCTURED_ITEMS, "Strukturované položky nejsou povoleny")
        items(meta)
    }
}
