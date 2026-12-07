package cz.cartkit.shared.flyer

import cz.cartkit.shared.net.GuardedHttp
import cz.cartkit.shared.net.HTTP_USER_AGENT
import cz.cartkit.shared.net.BodyTooLarge
import cz.cartkit.shared.net.readLimited
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.*
import kotlinx.coroutines.*
import okhttp3.*
import okio.buffer
import okio.source

class OkFlyerHttpPortTest {
    private val url = "https://example.test/x"

    @Test fun literalsAndProxyNeverStartConnection() = runBlocking {
        val ip = listOf(127, 0, 0, 1).joinToString(".")
        val hosts = listOf(ip, listOf(127, 1).joinToString("."), "[::1]", "[::ffff:$ip]", "$ip.", "localhost.")
        val events = mutableListOf<String>()
        val proxy = object : ProxySelector() {
            override fun select(uri: URI) = listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("proxy.test", 80)))
            override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) = Unit
        }
        val port = OkFlyerHttpPort(GuardedHttp(proxySelector = { proxy }, onEvent = events::add))
        val direct = OkFlyerHttpPort(GuardedHttp(dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = error("Neočekávaný dotaz DNS")
        }, proxySelector = { null }, onEvent = events::add))
        for (host in hosts + "example.test") {
            val transport = if (host in hosts) direct else port
            val error = assertFailsWith<RecipeError> { transport.get("https://$host/x", emptyMap(), 30) }
            assertEquals(FailureKind.NETWORK, error.kind)
            assertFalse(error.contacted)
            assertTrue(events.isEmpty())
        }
    }

    @Test fun tlsDisconnectCountsAsContactButConnectionRefusedDoesNot() = runBlocking {
        val local = InetAddress.getLoopbackAddress()
        val server = ServerSocket(0, 1, local)
        val address = InetSocketAddress(local, server.localPort)
        val factory = object : javax.net.SocketFactory() {
            override fun createSocket() = object : Socket() {
                override fun connect(endpoint: SocketAddress, timeout: Int) = super.connect(address, timeout)
            }
            override fun createSocket(host: String, port: Int): Socket = error("unexpected")
            override fun createSocket(host: String, port: Int, addr: InetAddress, localPort: Int): Socket = error("unexpected")
            override fun createSocket(host: InetAddress, port: Int): Socket = error("unexpected")
            override fun createSocket(host: InetAddress, port: Int, addr: InetAddress, localPort: Int): Socket = error("unexpected")
        }
        val port = OkFlyerHttpPort(GuardedHttp(dns = object : Dns {
            override fun lookup(hostname: String) = listOf(local)
        }, proxySelector = { null }, socketFactory = factory), timeoutMs = 5000)
        server.use {
            it.soTimeout = 5000
            val accepted = async(Dispatchers.IO) { server.accept().use { } }
            val error = assertFailsWith<RecipeError> { port.get(url, emptyMap(), 30) }
            accepted.await()
            assertEquals(FailureKind.NETWORK, error.kind)
            assertTrue(error.contacted)
        }
        val refused = assertFailsWith<RecipeError> { port.get(url, emptyMap(), 30) }
        assertEquals(FailureKind.NETWORK, refused.kind)
        assertFalse(refused.contacted)
    }

    private fun port(status: Int = 200, body: (Call) -> InputStream) = OkFlyerHttpPort(GuardedHttp(proxySelector = { null },
        interceptor = Interceptor { chain ->
            val request = chain.request()
            check(request.headers.names() == setOf("User-Agent") && request.header("User-Agent") == HTTP_USER_AGENT)
            val stream = body(chain.call()).source().buffer()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("test")
                .body(object : ResponseBody() {
                    override fun contentType(): MediaType? = null
                    override fun contentLength() = -1L
                    override fun source() = stream
                }).build()
        }))

    @Test fun optionalNotFoundInspectsBoundedBodyBeforeNextRequest() = runBlocking {
        val host = "https://www.globus.cz"
        val calls = mutableListOf<String>()
        val transport = port(404) { call ->
            calls += call.request().url.toString()
            ByteArrayInputStream("<title>Just a moment</title>".encodeToByteArray())
        }
        val requests = Requests(transport, UrlPolicy("globus"), RefreshBudget())
        val error = assertFailsWith<RecipeError> {
            for (path in listOf("first", "next")) requests.fetch("$host/$path", optional = true)
        }
        assertEquals(FailureKind.HTTP_STATUS, error.kind)
        assertEquals(404, error.status)
        assertEquals(listOf("$host/first"), calls)
        assertFalse(requests.missedOptional)
        val ordinary = Requests(port(404) { ByteArrayInputStream(ByteArray(65_536) { 32 }) },
            UrlPolicy("globus"), RefreshBudget())
        assertNull(ordinary.fetch(host, true))
        assertTrue(ordinary.missedOptional)
        val required = Requests(port(404) { ByteArrayInputStream(ByteArray(65_537)) },
            UrlPolicy("globus"), RefreshBudget())
        assertEquals(404, assertFailsWith<RecipeError> { required.fetch(host, false) }.status)
        val oversized = Requests(port(404) { ByteArrayInputStream(ByteArray(65_537)) },
            UrlPolicy("globus"), RefreshBudget())
        assertEquals(FailureKind.LIMIT, assertFailsWith<RecipeError> { oversized.fetch(host, true) }.kind)
    }

    @Test fun unknownLengthHasHardLimit() = runBlocking {
        val input = ByteArrayInputStream(ByteArray(1032))
        assertFailsWith<BodyTooLarge> { readLimited(input, 32) }
        assertEquals(999, input.available())
        val result = assertFailsWith<RecipeError> {
            port { ByteArrayInputStream(ByteArray(1032)) }.get(url, mapOf("Cookie" to "ignored"), 32)
        }
        assertEquals(FailureKind.LIMIT, result.kind)
        assertTrue(result.contacted)
    }

    @Test fun failedContactReceiptClosesResponseAndAbortsTransfer() = runBlocking {
        var closed = false
        val read = CountDownLatch(1)
        val transport = port {
            object : InputStream() {
                override fun read(): Int { read.countDown(); return -1 }
                override fun close() { super.close(); closed = true }
            }
        }
        val error = assertFailsWith<RecipeError> {
            transport.get(FlyerHttpRequest(url, emptyMap(), 30, onContact = {
                read.await(200, TimeUnit.MILLISECONDS)
                throw IllegalStateException("receipt")
            }))
        }
        assertEquals(FailureKind.NETWORK, error.kind)
        assertTrue(error.contacted)
        assertEquals("Zápis kontaktu selhal", error.message)
        assertTrue(closed)
        assertEquals(1L, read.count, "Failed receipt must prevent the first body read")
    }

    @Test fun successfulContactReceiptPrecedesFirstBodyRead() = runBlocking {
        val read = CountDownLatch(1)
        val recorded = java.util.concurrent.atomic.AtomicBoolean()
        val transport = port {
            object : ByteArrayInputStream(byteArrayOf(42)) {
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    read.countDown()
                    check(recorded.get()) { "Body read before contact was recorded" }
                    return super.read(bytes, offset, length)
                }
            }
        }
        val result = transport.get(FlyerHttpRequest(url, emptyMap(), 30, onContact = {
            read.await(200, TimeUnit.MILLISECONDS)
            recorded.set(true)
        }))
        assertContentEquals(byteArrayOf(42), result.body)
    }

    private class CancelProbe {
        @Volatile var entered = CompletableDeferred<Unit>()
        @Volatile var closed = CompletableDeferred<Boolean>()
    }

    // One port per test: its OkHttp dispatcher and threads are shared by all iterations.
    private fun cancellingPort(probe: CancelProbe) = port { call ->
        val entered = probe.entered
        val closed = probe.closed
        object : InputStream() {
            override fun read(): Int {
                entered.complete(Unit)
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (!call.isCanceled() && System.nanoTime() < deadline) Thread.sleep(1)
                throw IOException("end")
            }
            override fun close() { closed.complete(call.isCanceled()) }
        }
    }

    private suspend fun CoroutineScope.cancelOnce(transport: OkFlyerHttpPort, probe: CancelProbe) {
        val entered = CompletableDeferred<Unit>().also { probe.entered = it }
        val closed = CompletableDeferred<Boolean>().also { probe.closed = it }
        val job = async { transport.get(url, emptyMap(), 8) }
        withTimeout(5000) { entered.await() }
        job.cancel()
        assertFailsWith<CancellationException> { job.await() }
        assertTrue(withTimeout(5000) { closed.await() })
    }

    @Test fun cancellationClosesResponseAndCancelsCall() = runBlocking {
        val probe = CancelProbe()
        cancelOnce(cancellingPort(probe), probe)
    }

    // Cancelling the call fails its body read concurrently with the cancelled await. Before the fix
    // the transport failure won within ~10 iterations on two cores (CI of tag v1.0.0).
    @Test fun cancellationWinsRaceWithInducedTransportFailure() = runBlocking {
        val probe = CancelProbe()
        val transport = cancellingPort(probe)
        repeat(500) { i ->
            try { cancelOnce(transport, probe) } catch (e: Throwable) { throw AssertionError("iteration $i", e) }
        }
    }
}
