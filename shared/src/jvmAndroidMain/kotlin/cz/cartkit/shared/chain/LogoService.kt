package cz.cartkit.shared.chain

import cz.cartkit.shared.net.*
import cz.cartkit.shared.flyer.logoPathAllowed
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ProxySelector
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private const val LOGO_TIMEOUT_MS = 15_000L
class LogoConnectionFailure(val contacted: Boolean, cause: IOException) : IOException(cause)

/** One HTTP exchange. The body belongs to the callback and closes when it returns. */
fun interface LogoTransport {
    suspend fun get(url: String, consume: (Int, String?, InputStream) -> Unit)
}

internal class PublicDns(private val delegate: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        delegate.lookup(hostname).filter { publicAddress(it.address) }
            .ifEmpty { throw UnknownHostException() }
}

class OkLogoTransport(private val http: GuardedHttp) : LogoTransport {
    constructor() : this(GuardedHttp(timeoutMs = LOGO_TIMEOUT_MS))
    internal constructor(dns: Dns, proxySelector: () -> ProxySelector? = { ProxySelector.getDefault() },
                         onEvent: (String) -> Unit = {}) :
        this(GuardedHttp(dns, proxySelector, onEvent, LOGO_TIMEOUT_MS))

    internal val client get() = http.client
    internal fun request(url: String) = http.request(url)
    override suspend fun get(url: String, consume: (Int, String?, InputStream) -> Unit) {
        try {
            val response = http.get(url, LOGO_TIMEOUT_MS) { status ->
                if (status in 200..299) LogoPolicy.MAX_BYTES else null
            }
            consume(response.status, response.location, response.body.inputStream())
        } catch (e: BodyTooLarge) {
            throw LogoConnectionFailure(true, e)
        } catch (e: ConnectionFailure) {
            throw LogoConnectionFailure(e.contacted, e)
        }
    }
}

interface LogoCache {
    fun attempt(chain: String): LogoAttempt
    fun record(chain: String, attempt: LogoAttempt)
    fun store(chain: String, bytes: ByteArray)
    fun remove(chain: String)
    fun clear()
}

/** Volá se pod zámkem cache před obnovou loga. Obrázek zůstane do přijetí nové bitmapy. */
fun resetChangedLogo(chain: String, previousUrl: String?, activeUrl: String?, cache: LogoCache) {
    if (previousUrl != activeUrl) cache.record(chain, LogoAttempt())
}

class LogoService(
    private val chains: Set<String>, private val source: LogoUrlSource, private val hosts: (String) -> Set<String>,
    private val transport: LogoTransport, private val cache: LogoCache, private val clock: Clock,
) {
    private val gate = Mutex()
    @Volatile private var enabled = true

    suspend fun configure(value: Boolean) {
        enabled = value
        if (!value) gate.withLock { cache.clear() }
    }

    suspend fun refresh(chain: String) = gate.withLock {
        if (!enabled || chain !in chains) return@withLock
        val prior = cache.attempt(chain)
        val now = clock.now().toEpochMilliseconds()
        if (now < prior.next) return@withLock
        val initial = source.url(chain) ?: return@withLock
        val allowedHosts = hosts(chain)
        val url = checked(chain, initial, allowedHosts) ?: return@withLock
        cache.record(chain, prior.copy(next = now + 30 * LogoPolicy.DAY))
        val result = fetch(chain, url, allowedHosts)
        currentCoroutineContext().ensureActive()
        val outcome = LogoPolicy.outcome(clock.now().toEpochMilliseconds(), prior, result)
        if (outcome.remove) cache.remove(chain)
        cache.record(chain, outcome.attempt)
    }

    suspend fun refreshAll(chains: Collection<String>): List<String> = buildList {
        for (chain in chains) {
            currentCoroutineContext().ensureActive()
            try { refresh(chain) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { add(chain) }
        }
    }

    private suspend fun fetch(chain: String, initial: HttpUrl, hosts: Set<String>): LogoResult {
        var url = initial
        var contacted = false
        val started = System.nanoTime()
        for (hop in 0..3) {
            var status = 0
            var location: String? = null
            var image: ByteArray? = null
            val consume: (Int, String?, InputStream) -> Unit = { code, target, body ->
                contacted = true
                status = code
                location = target
                if (code in 200..299) image = boundedLogo(body)
            }
            try {
                if (hop == 0) transport.get(url.toString(), consume) else {
                    val remaining = LOGO_TIMEOUT_MS - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                    withTimeoutOrNull(remaining) { transport.get(url.toString(), consume) }
                        ?: return LogoResult.OTHER_RESPONSE
                }
            } catch (e: LogoConnectionFailure) {
                return when {
                    contacted -> LogoResult.OTHER_RESPONSE
                    e.contacted -> LogoResult.CONTACTED_FAILURE
                    else -> LogoResult.OFFLINE
                }
            } catch (_: IOException) {
                return if (contacted) LogoResult.OTHER_RESPONSE else LogoResult.OFFLINE
            }
            currentCoroutineContext().ensureActive()
            when (status) {
                404, 410 -> return LogoResult.NOT_FOUND
                301, 302, 303, 307, 308 -> {
                    val target = location ?: return LogoResult.OTHER_RESPONSE
                    val resolved = try { URI(url.toString()).resolve(target).toString() }
                        catch (_: IllegalArgumentException) { return LogoResult.OTHER_RESPONSE }
                    url = checked(chain, resolved, hosts) ?: return LogoResult.OTHER_RESPONSE
                }
                in 200..299 -> {
                    val bytes = image ?: return LogoResult.OTHER_RESPONSE
                    if (LogoPolicy.type(bytes) == null) return LogoResult.OTHER_RESPONSE
                    try { cache.store(chain, bytes) }
                    catch (_: IllegalArgumentException) { return LogoResult.OTHER_RESPONSE }
                    return LogoResult.SUCCESS
                }
                else -> return LogoResult.OTHER_RESPONSE
            }
        }
        return LogoResult.OTHER_RESPONSE
    }

    private fun checked(chain: String, raw: String, hosts: Set<String>): HttpUrl? {
        val uri = try { URI(raw) } catch (_: java.net.URISyntaxException) { return null }
        val url = raw.toHttpUrlOrNull() ?: return null
        return url.takeIf { uri.host?.equals(it.host, ignoreCase = true) == true &&
            LogoPolicy.allowed(it.scheme, it.host, it.port, uri.rawUserInfo != null, hosts) &&
            logoPathAllowed(chain, uri.rawPath) }
    }

    private fun boundedLogo(body: InputStream): ByteArray? = try {
        readLimited(body, LogoPolicy.MAX_BYTES)
    } catch (_: BodyTooLarge) { null }
}
