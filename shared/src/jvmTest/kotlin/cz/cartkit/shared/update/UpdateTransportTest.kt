package cz.cartkit.shared.update

import cz.cartkit.shared.flyer.OkFlyerHttpPort
import cz.cartkit.shared.net.GuardedHttp
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import javax.net.SocketFactory
import kotlin.test.*
import kotlin.time.TimeSource
import kotlinx.coroutines.*
import okhttp3.Response
import okhttp3.Dns
import okhttp3.Interceptor

/** Vstup na úrovni HTTP/1.1 na paměťovém socketu. Dekompresi provádí skutečný OkHttp. */
class UpdateTransportTest {
    @Test fun smallCompressedResponseExceedingDecodedLimitIsRejected() = runBlocking {
        val packed = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(ByteArray(UPDATE_MAX_BYTES + 1)) }
        }.toByteArray()
        assertTrue(packed.size < 100)
        val wire = ("HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nContent-Length: ${packed.size}\r\n" +
            "Connection: close\r\n\r\n").encodeToByteArray() + packed
        val requests = mutableListOf<ByteArrayOutputStream>()
        val transport = memoryTransport(wire, requests)
        val result = checkForUpdate(urls, PortUpdateHttp(OkFlyerHttpPort(transport)))
        assertEquals(CheckResult.Failed(UpdateError.TOO_LARGE), result)
        assertEquals(2, requests.size)
        assertTrue(requests.all { it.toString("US-ASCII").contains("Accept-Encoding: gzip", ignoreCase = true) })
    }

    @Test fun receivedRetryAfterSurvivesFailureCallbackOnCancellation() = runBlocking {
        for (code in listOf(429, 503)) {
            val wire = ("HTTP/1.1 $code Later\r\nRetry-After: 7200\r\nContent-Length: 0\r\n" +
                "Connection: close\r\n\r\n").encodeToByteArray()
            val received = CompletableDeferred<Unit>()
            val release = java.util.concurrent.CountDownLatch(1)
            val receipts = mutableListOf<Pair<Int, String?>>()
            val transport = memoryTransport(wire, mutableListOf()) {
                received.complete(Unit)
                check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
            }
            val job = launch {
                OkFlyerHttpPort(transport).get(cz.cartkit.shared.flyer.FlyerHttpRequest(urls.webManifest,
                    emptyMap(), 1024, onHeaders = { status, retry -> receipts += status to retry }))
            }
            try {
                withTimeout(5_000) { received.await() }
                job.cancel()
                // OkHttp has read the headers. Cancellation discards this response before onResponse.
                assertNull(withTimeoutOrNull(100) { job.join() })
                release.countDown()
                withTimeout(2_000) { job.join() }
                assertEquals<List<Pair<Int, String?>>>(listOf(code to "7200"), receipts)
            } finally {
                release.countDown()
                job.cancelAndJoin()
            }
        }
    }

    @Test fun blockedDnsUsesOneDeadlinePerSourceIncludingDrain() = runBlocking {
        val budget = 400L
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        val lookups = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Long>>()
        val release = java.util.concurrent.CountDownLatch(1)
        val http = GuardedHttp(proxySelector = { null }, dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                lookups += hostname to started.elapsedNow().inWholeMilliseconds
                release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                throw java.net.UnknownHostException()
            }
        })
        try {
            val result = checkForUpdate(urls, PortUpdateHttp(OkFlyerHttpPort(http, 2_000)), budget)
            assertEquals(CheckResult.Failed(UpdateError.TIMEOUT), result)
            assertTrue(started.elapsedNow().inWholeMilliseconds < 2 * budget + 350, "Extra drain after deadline")
            assertEquals(listOf(java.net.URI(urls.webManifest).host, java.net.URI(urls.githubManifest).host),
                lookups.map { it.first })
            val fallbackStart = lookups.last().second
            assertTrue(fallbackStart < budget + 250)
            assertTrue(started.elapsedNow().inWholeMilliseconds - fallbackStart < budget + 250)
            assertEquals(2, http.client.dispatcher.runningCallsCount())
        } finally { release.countDown() }
    }

    @Test fun blockedSocketCloseRespectsBothSourceDeadlines() = runBlocking {
        val budget = 400L
        val wire = "HTTP/1.1 200 OK\r\nContent-Length: 1\r\n\r\nx".encodeToByteArray()
        val release = CountDownLatch(1)
        val closing = CountDownLatch(2)
        val responses = CopyOnWriteArrayList<Pair<String, TimeSource.Monotonic.ValueTimeMark>>()
        val http = memoryTransport(wire, mutableListOf(), onClose = {
            closing.countDown()
            release.await(3, TimeUnit.SECONDS)
        }) { response ->
            responses += response.request.url.host to TimeSource.Monotonic.markNow()
            release.await(4, TimeUnit.SECONDS)
        }
        try {
            val started = TimeSource.Monotonic.markNow()
            val result = checkForUpdate(urls, PortUpdateHttp(OkFlyerHttpPort(http, 10_000)), budget)
            val finished = TimeSource.Monotonic.markNow()
            assertEquals(CheckResult.Failed(UpdateError.TIMEOUT), result)
            assertEquals(listOf(java.net.URI(urls.webManifest).host, java.net.URI(urls.githubManifest).host),
                responses.map { it.first })
            val fallback = responses.last().second
            val primaryMs = (fallback - started).inWholeMilliseconds
            val fallbackMs = (finished - fallback).inWholeMilliseconds
            assertTrue(primaryMs < budget + 250, "Fallback started after ${primaryMs}ms")
            assertTrue(fallbackMs < budget + 250, "Fallback returned after ${fallbackMs}ms")
            assertTrue(closing.await(1, TimeUnit.SECONDS), "Both sockets must receive cancellation")
        } finally { release.countDown() }
    }

    private fun memoryTransport(wire: ByteArray, requests: MutableList<ByteArrayOutputStream>,
                                onClose: () -> Unit = {},
                                afterHeaders: (Response) -> Unit = {}): GuardedHttp {
        val sockets = object : SocketFactory() {
            override fun createSocket(): Socket {
                val sent = ByteArrayOutputStream()
                requests.add(sent)
                return object : Socket() {
                    override fun close() { onClose(); super.close() }
                    override fun connect(endpoint: SocketAddress, timeout: Int) = Unit
                    override fun getOutputStream() = sent
                    override fun getInputStream() = wire.inputStream()
                    override fun setSoTimeout(timeout: Int) = Unit
                    override fun getSoTimeout() = 0
                    override fun setTcpNoDelay(on: Boolean) = Unit
                }
            }
            override fun createSocket(host: String, port: Int): Socket = error("unexpected")
            override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = error("unexpected")
            override fun createSocket(host: InetAddress, port: Int): Socket = error("unexpected")
            override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = error("unexpected")
        }
        // TLS se netestuje. Po validaci HTTPS předáme testovací plaintext do stejného řetězu OkHttp.
        return GuardedHttp(socketFactory = sockets, proxySelector = { null }, dns = object : Dns {
            override fun lookup(hostname: String) = listOf(InetAddress.getLoopbackAddress())
        }, interceptor = Interceptor { chain ->
            val request = chain.request()
            chain.proceed(request.newBuilder().url(request.url.newBuilder().scheme("http").build()).build()).also(afterHeaders)
        })
    }
}
