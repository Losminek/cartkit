package cz.cartkit.shared.net

import java.net.InetAddress
import java.net.UnknownHostException
import cz.cartkit.shared.chain.LogoPolicy
import cz.cartkit.shared.chain.publicAddress
import cz.cartkit.shared.flyer.HttpResult
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal class ConnectionFailure(val contacted: Boolean, cause: IOException) : IOException(cause)
internal class BodyTooLarge : IOException()

internal fun readLimited(body: InputStream, limit: Int): ByteArray {
    require(limit in 0 until Int.MAX_VALUE)
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val remaining = limit - result.size()
        val count = body.read(buffer, 0, minOf(buffer.size, remaining + 1))
        if (count < 0) return result.toByteArray()
        if (count > remaining) throw BodyTooLarge()
        result.write(buffer, 0, count)
    }
}

/** Single-assignment signals. OkHttp never invokes a caller or writes to storage. */
internal class HttpReceipts(private val contactWrite: CompletableFuture<Boolean>? = null) {
    val contact = CompletableDeferred<Boolean>()
    val headers = CompletableDeferred<Pair<Int, String?>?>()

    @Synchronized fun received(response: Response) {
        contact.complete(true)
        headers.complete(response.code to response.header("Retry-After"))
    }

    @Synchronized fun finish() {
        contact.complete(false)
        headers.complete(null)
    }

    fun mayReadBody(remaining: Duration): Boolean = try {
        contactWrite?.get(remaining.inWholeNanoseconds, TimeUnit.NANOSECONDS) ?: true
    } catch (e: TimeoutException) {
        throw IOException("Contact receipt timed out", e)
    }
}

private class Exchange(
    private val receipts: HttpReceipts,
    private val bodyLimit: (Int) -> Int?,
    private val remaining: () -> Duration,
) : Callback {
    val end = CompletableDeferred<HttpResult>()
    val contacted get() = receipts.contact.isCompleted
    private var serverRetry: String? = null

    // Both callbacks run on the OkHttp call thread. Preserve the header OkHttp hides for 503.
    fun restriction(response: Response) {
        if (response.code == 429 || response.code == 503) {
            serverRetry = response.header("Retry-After")
            receipts.received(response)
        }
    }

    override fun onFailure(call: Call, e: IOException) {
        end.completeExceptionally(ConnectionFailure(contacted, e))
    }

    override fun onResponse(call: Call, response: Response) {
        try {
            val result = response.use {
                receipts.received(it)
                if (call.isCanceled()) throw IOException("Cancelled")
                val bytes = if (receipts.mayReadBody(remaining())) {
                    if (call.isCanceled() || remaining() <= Duration.ZERO) throw IOException("Transfer expired")
                    bodyLimit(it.code)?.let { limit -> readLimited(it.body.byteStream(), limit) }
                } else {
                    // Abort on the OkHttp thread before close can drain an unread HTTP/1 body for reuse.
                    call.cancel()
                    null
                }
                HttpResult(it.code, bytes ?: byteArrayOf(), it.header("Location"), serverRetry ?: it.header("Retry-After"))
            }
            // Completion includes closing the stream, even when close itself blocks.
            end.complete(result)
        } catch (e: Exception) {
            val failure = if (e is IOException && e !is BodyTooLarge) ConnectionFailure(true, e) else e
            end.completeExceptionally(failure)
        }
    }
}

/** One HTTPS hop. Only bounded in-memory results leave the OkHttp dispatcher. */
class GuardedHttp internal constructor(
    dns: Dns = PublicDns(),
    private val proxySelector: () -> ProxySelector? = { ProxySelector.getDefault() },
    private val onEvent: (String) -> Unit = {},
    timeoutMs: Long = 20_000,
    socketFactory: javax.net.SocketFactory? = null,
    interceptor: Interceptor? = null, // Syntetická odpověď v transportních testech.
) {
    constructor() : this(dns = PublicDns())

    internal val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .apply { if (socketFactory != null) socketFactory(socketFactory) }
        .addInterceptor { chain ->
            val direct = try {
                val selector = proxySelector()
                selector == null || selector.select(chain.request().url.toUri()).all { it.type() == Proxy.Type.DIRECT }
            } catch (_: Exception) { false }
            if (!direct) throw IOException("Proxy policy")
            chain.proceed(chain.request())
        }
        .apply { if (interceptor != null) addInterceptor(interceptor) }
        .dns(dns).proxy(Proxy.NO_PROXY)
        .retryOnConnectionFailure(false).cookieJar(CookieJar.NO_COOKIES).cache(null)
        .callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()

    internal fun request(url: String) = Request.Builder().url(url).header("User-Agent", HTTP_USER_AGENT).build()

    internal suspend fun get(url: String, timeoutMs: Long, receipts: HttpReceipts = HttpReceipts(),
                             bodyLimit: (Int) -> Int?): HttpResult {
        require(timeoutMs > 0)
        val hop = HttpDeadline(timeoutMs)
        val source = currentCoroutineContext()[HttpDeadline]
        fun remaining() = source?.let { minOf(it.remaining(), hop.remaining()) } ?: hop.remaining()
        val target = url.toHttpUrlOrNull()
        if (target == null || !target.isHttps || target.port != 443 || target.encodedUsername.isNotEmpty() ||
            target.encodedPassword.isNotEmpty() || target.host == "localhost" || !LogoPolicy.isDnsName(target.host))
            throw ConnectionFailure(false, IOException("Invalid target"))

        val exchange = Exchange(receipts, bodyLimit, ::remaining)
        val listener = object : EventListener() {
            override fun dnsStart(call: Call, domainName: String) = onEvent("dnsStart")
            override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) =
                onEvent("connectStart")
            override fun connectionAcquired(call: Call, connection: Connection) {
                receipts.contact.complete(true)
                onEvent("connectionAcquired")
            }
            override fun secureConnectStart(call: Call) { receipts.contact.complete(true) }
            override fun responseHeadersEnd(call: Call, response: Response) = exchange.restriction(response)
        }
        val request = request(url)
        val sent = AtomicBoolean()
        val call = client.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).eventListener(listener).addNetworkInterceptor { chain ->
            // OkHttp may internally retry e.g. a 503 with Retry-After: 0.
            if (!sent.compareAndSet(false, true)) throw IOException("Repeated exchange")
            val response = chain.proceed(chain.request())
            val retry = response.header("Retry-After")
            if (response.code == 503 && retry != null) {
                // OkHttp retries 503/0 internally. Hide this header only from its retry interceptor.
                response.newBuilder().removeHeader("Retry-After").build()
            } else response
        }.build().newCall(request)
        currentCoroutineContext().ensureActive()
        val lifetime = Job(currentCoroutineContext()[Job])
        // Socket.close() may outlive this hop. Both cancellation paths start the same IO job.
        val cancelCall = CoroutineScope(Dispatchers.IO).launch(start = CoroutineStart.LAZY) { call.cancel() }
        lifetime.invokeOnCompletion { if (it != null) cancelCall.start() }
        try {
            call.enqueue(exchange)
            val result = try {
                withTimeoutOrNull(remaining()) { exchange.end.await() }
            } catch (e: IOException) {
                // Cancellation itself cancels the call. The transport failure it causes can win the race
                // against the cancelled await and must not turn a cancelled caller into a network error.
                currentCoroutineContext().ensureActive()
                throw e
            }
            return result ?: throw ConnectionFailure(exchange.contacted, IOException("Transport timed out"))
        } finally {
            lifetime.complete()
            if (!exchange.end.isCompleted || lifetime.isCancelled) {
                cancelCall.start()
                withContext(NonCancellable) {
                    withTimeoutOrNull(remaining()) {
                        cancelCall.join()
                        exchange.end.join()
                    }
                }
            }
        }
    }
}

internal class PublicDns(private val delegate: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        delegate.lookup(hostname).filter { publicAddress(it.address) }
            .ifEmpty { throw UnknownHostException() }
}
