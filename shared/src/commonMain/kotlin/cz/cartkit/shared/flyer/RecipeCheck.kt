package cz.cartkit.shared.flyer

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlin.time.Instant

private const val DAY_MS = 86_400_000L
private const val OFFLINE_MS = 300_000L

@Serializable
enum class CheckStatus { NEVER, NOT_CONFIGURED, SUCCESS, NO_RELEASE, FAILED }

@Serializable
data class EndpointCheck(
    val lastContact: Long? = null,
    val lastAttempt: Long? = null,
    val contacted: Boolean = false,
    val status: CheckStatus = CheckStatus.NEVER,
    val error: BundleError? = null,
) {
    fun next(now: Long, role: EndpointRole): Long {
        fun end(time: Long?, window: Long): Long {
            if (time == null) return now
            val elapsed = Instant.fromEpochMilliseconds(now) - Instant.fromEpochMilliseconds(time)
            if (elapsed.inWholeMilliseconds < -DAY_MS || elapsed.inWholeMilliseconds >= window) return now
            return if (time > Long.MAX_VALUE - window) Long.MAX_VALUE else time + window
        }
        val contactWindow = if (role == EndpointRole.PRIMARY) DAY_MS else 7 * DAY_MS
        return maxOf(now, end(lastContact, contactWindow), if (contacted) now else end(lastAttempt, OFFLINE_MS))
    }
}

@Serializable
data class RecipeCheckState(val primary: EndpointCheck = EndpointCheck(), val mirror: EndpointCheck = EndpointCheck()) {
    fun get(role: EndpointRole) = if (role == EndpointRole.PRIMARY) primary else mirror
    fun with(role: EndpointRole, record: EndpointCheck) =
        if (role == EndpointRole.PRIMARY) copy(primary = record) else copy(mirror = record)
}

/** Bez vedlejších účinků. Přednost má splatný primární zdroj. */
fun nextRecipeEndpoint(now: Long, keys: List<ByteArray>, state: RecipeCheckState,
                       endpoints: List<RecipeEndpoint>): RecipeEndpoint? {
    if (keys.isEmpty()) return null
    if (state.primary.next(now, EndpointRole.PRIMARY) == now)
        return endpoints.firstOrNull { it.role == EndpointRole.PRIMARY }
    if (state.primary.status == CheckStatus.FAILED && state.primary.contacted &&
        state.mirror.next(now, EndpointRole.MIRROR) == now)
        return endpoints.firstOrNull { it.role == EndpointRole.MIRROR }
    return null
}

internal class DamagedCheckState : Exception()

interface RecipeCheckStore {
    fun read(): RecipeCheckState
    fun write(state: RecipeCheckState)
}

interface RecipeCheckAttempt {
    /** Přechází na true už po navázání TCP, i když ještě není přečtena odpověď. */
    val contacted: Boolean
    suspend fun run(): CheckResult
}

data class CheckResult(val status: CheckStatus, val error: BundleError? = null)

/** Stejný gate používají listCurrent i pages. Obrázky mají samostatný limit. */
class RecipeCheckScheduler(
    private val keys: BundleResult<List<ByteArray>>, private val endpoints: List<RecipeEndpoint>,
    private val store: RecipeCheckStore, private val now: () -> Long, private val gate: Mutex,
    private val open: (RecipeEndpoint) -> RecipeCheckAttempt,
) {
    private val trusted = (keys as? BundleResult.Ok)?.value.orEmpty()

    fun state(): RecipeCheckState {
        if (trusted.isEmpty()) return RecipeCheckState(primary = EndpointCheck(status = CheckStatus.NOT_CONFIGURED,
            error = (keys as? BundleResult.Rejected)?.reason))
        return try { store.read() } catch (_: DamagedCheckState) { damagedState() }
    }

    private fun damagedState(): RecipeCheckState {
        val time = now()
        val failure = EndpointCheck(time, time, true, CheckStatus.FAILED, BundleError.STORAGE)
        return RecipeCheckState(failure, failure)
    }

    suspend fun check(): RecipeCheckState {
        val caller = currentCoroutineContext()
        return try {
            withTimeoutOrNull(60_000) {
                gate.withLock {
                    if (trusted.isEmpty()) return@withLock state()
                    val previous = try { store.read() } catch (_: DamagedCheckState) {
                        return@withLock damagedState().also(store::write)
                    }
                    val first = nextRecipeEndpoint(now(), trusted, previous, endpoints) ?: return@withLock previous
                    val updated = attempt(first, previous, caller)
                    val next = nextRecipeEndpoint(now(), trusted, updated, endpoints)
                    if (first.role == EndpointRole.PRIMARY && next?.role == EndpointRole.MIRROR)
                        attempt(next, updated, caller)
                    else updated
                }
            } ?: state()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            // Bez trvalého zápisu nelze bezpečně zahájit přenos. Letáky mohou použít aktivní sadu.
            RecipeCheckState(primary = EndpointCheck(status = CheckStatus.FAILED, error = BundleError.STORAGE))
        }
    }

    private suspend fun attempt(endpoint: RecipeEndpoint, previous: RecipeCheckState,
                                caller: CoroutineContext): RecipeCheckState {
        val started = now()
        val role = endpoint.role
        val transfer = open(endpoint)
        val failed = CheckResult(CheckStatus.FAILED, BundleError.NETWORK)
        store.write(previous.with(role, EndpointCheck(started, started, true, failed.status, failed.error)))
        fun finish(result: CheckResult): RecipeCheckState {
            val time = now()
            val contact = transfer.contacted
            val lastContact = if (contact) time else previous.get(role).lastContact
            return previous.with(role, EndpointCheck(lastContact, time, contact, result.status, result.error))
                .also(store::write)
        }
        val result = try { transfer.run() }
        catch (e: CancellationException) {
            // Zrušení volajícím nebo zánik procesu ponechá pesimistický záznam.
            caller.ensureActive()
            val stopped = finish(failed)
            currentCoroutineContext().ensureActive() // vlastní 60s timeout
            return stopped
        }
        catch (_: Exception) { failed }
        caller.ensureActive()
        return finish(result)
    }
}
