package cz.cartkit.shared.net

import cz.cartkit.shared.chain.OkLogoTransport
import cz.cartkit.shared.flyer.GitHubRecipeSource
import cz.cartkit.shared.flyer.OkFlyerHttpPort
import cz.cartkit.shared.flyer.pageImage
import cz.cartkit.shared.update.PortUpdateHttp
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.*
import kotlinx.coroutines.*
import okhttp3.*
import okio.buffer
import okio.source

class GuardedHttpCancellationTest {
    private val url = "https://imgproxy.leaflets.schwarz/test"

    // Model a body read which observes socket cancellation before its close callback returns.
    private fun cancellingConsumer(request: suspend (GuardedHttp) -> Unit) = runBlocking {
        val reading = CompletableDeferred<Call>()
        val release = CountDownLatch(1)
        val closed = CompletableDeferred<Unit>()
        val http = GuardedHttp(proxySelector = { null }, interceptor = Interceptor { chain ->
            val stream = object : InputStream() {
                override fun read(): Int {
                    reading.complete(chain.call())
                    check(release.await(5, TimeUnit.SECONDS))
                    throw IOException("cancelled read")
                }
                override fun close() { closed.complete(Unit) }
            }.source().buffer()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(object : ResponseBody() {
                    override fun contentType(): MediaType? = null
                    override fun contentLength() = -1L
                    override fun source() = stream
                }).build()
        })
        val job = launch { request(http) }
        try {
            val call = withTimeout(5_000) { reading.await() }
            job.cancel()
            withTimeout(1_000) { while (!call.isCanceled()) delay(1) }
            assertNull(withTimeoutOrNull(100) { job.join() })
            release.countDown()
            withTimeout(2_000) { job.join() }
            assertTrue(closed.isCompleted, "Body must be closed before its consumer returns")
        } finally {
            release.countDown()
            job.cancelAndJoin()
        }
    }

    @Test fun updateCancellation() = cancellingConsumer { PortUpdateHttp(OkFlyerHttpPort(it)).get(url) }
    @Test fun recipeCancellation() = cancellingConsumer { GitHubRecipeSource(it).envelope() }
    @Test fun imageCancellation() = cancellingConsumer { pageImage(OkFlyerHttpPort(it), "lidl", url) }
    @Test fun logoCancellation() = cancellingConsumer {
        OkLogoTransport(it).get(url) { _, _, body -> body.read() }
    }

    @Test fun repeatedCancellationBoundsBlockedReadsAndCloses() = runBlocking {
        for (blockClose in listOf(false, true)) {
            val release = CountDownLatch(1)
            val entered = kotlinx.coroutines.channels.Channel<Call>(capacity = 3)
            val idle = CompletableDeferred<Unit>()
            val http = GuardedHttp(proxySelector = { null }, interceptor = Interceptor { chain ->
                fun block() {
                    check(entered.trySend(chain.call()).isSuccess)
                    check(release.await(5, TimeUnit.SECONDS))
                }
                val stream = object : InputStream() {
                    override fun read(): Int {
                        if (!blockClose) block()
                        return -1
                    }
                    override fun close() { if (blockClose) block() }
                }.source().buffer()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(object : ResponseBody() {
                        override fun contentType(): MediaType? = null
                        override fun contentLength() = -1L
                        override fun source() = stream
                    }).build()
            })
            http.client.dispatcher.idleCallback = Runnable { idle.complete(Unit) }
            val port = OkFlyerHttpPort(http, timeoutMs = 400)
            try {
                repeat(3) {
                    val started = kotlin.time.TimeSource.Monotonic.markNow()
                    val job = launch { port.get(url, emptyMap(), 1024) }
                    val call = withTimeout(1_000) { entered.receive() }
                    job.cancel()
                    withTimeout(750) { job.join() }
                    assertTrue(call.isCanceled())
                    assertTrue(started.elapsedNow().inWholeMilliseconds < 750)
                }
                assertEquals(3, http.client.dispatcher.runningCallsCount())
            } finally { release.countDown() }
            withTimeout(2_000) { idle.await() }
            assertEquals(0, http.client.dispatcher.runningCallsCount())
        }
    }

    @Test fun delayedFailureIsDrainedOnlyUpToTransportTimeout() = runBlocking {
        val entered = CompletableDeferred<Call>()
        val release = CountDownLatch(1)
        val idle = CompletableDeferred<Unit>()
        val http = GuardedHttp(proxySelector = { null }, interceptor = Interceptor { chain ->
            entered.complete(chain.call())
            check(release.await(5, TimeUnit.SECONDS))
            throw IOException("delayed failure")
        })
        http.client.dispatcher.idleCallback = Runnable { idle.complete(Unit) }
        var receipts = 0
        val port = OkFlyerHttpPort(http, timeoutMs = 250, onContact = { receipts++ })
        val job = launch { port.get(cz.cartkit.shared.flyer.FlyerHttpRequest(url, emptyMap(), 1024,
            onHeaders = { _, _ -> receipts++ })) }
        try {
            val call = withTimeout(5_000) { entered.await() }
            job.cancel()
            withTimeout(1_000) { while (!call.isCanceled()) delay(1) }
            assertNull(withTimeoutOrNull(50) { job.join() })
            withTimeout(2_000) { job.join() }
            assertEquals(0, receipts)
            release.countDown()
            withTimeout(2_000) { idle.await() }
            assertEquals(0, receipts)
        } finally {
            release.countDown()
            job.cancelAndJoin()
        }
    }
}
