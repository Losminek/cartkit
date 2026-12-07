package cz.cartkit.shared.chain

import cz.cartkit.shared.net.HTTP_USER_AGENT
import cz.cartkit.shared.flyer.logoHosts
import java.io.ByteArrayInputStream
import java.io.IOException
import java.math.BigInteger
import java.net.*
import okhttp3.Dns
import kotlin.test.*
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.*
import org.testng.annotations.Test

class LogoServiceTest {
    private val host = "logo.example.test"
    private val chain = "testmarket"
    private val png = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
    private class Time : Clock {
        var now = 1000L
        override fun now() = Instant.fromEpochMilliseconds(now)
    }
    private open class Cache : LogoCache {
        val attempts = mutableMapOf<String, LogoAttempt>()
        val images = mutableMapOf<String, ByteArray>()
        override fun attempt(chain: String) = attempts[chain] ?: LogoAttempt()
        override fun record(chain: String, attempt: LogoAttempt) { attempts[chain] = attempt }
        override fun store(chain: String, bytes: ByteArray) { images[chain] = bytes }
        override fun remove(chain: String) { images.remove(chain) }
        override fun clear() { images.clear() }
    }
    private val time = Time()
    private fun service(cache: Cache, url: String = "https://$host/logo", transport: LogoTransport) =
        LogoService(setOf(chain, "other"), LogoUrlSource { url }, { setOf(host) }, transport, cache, time)

    @Test fun catalogAndFallback() {
        val ids = listOf("lidl","kaufland","penny","albert","billa","tesco","globus","dm","rossmann","teta")
        assertEquals(ids.sorted(), ChainCatalog.entries.map { it.id }.sorted())
        assertTrue(ids.all { RecipeLogoSource { null }.url(it) == null })
        assertTrue(cz.cartkit.shared.flyer.logoHosts("custom").isEmpty())
        fun tile(style: String, known: Boolean = true, enabled: Boolean = true, file: Boolean = true) =
            tileImage(style, known, enabled, file, file, file)
        assertEquals(TileImage.LOGO, tile("AUTO"))
        assertEquals(TileImage.INITIAL, tile("COLOR"))
        assertEquals(TileImage.FRONT, tile("PHOTO"))
        assertEquals(TileImage.CUSTOM, tile("CUSTOM"))
        for (style in listOf("PHOTO", "CUSTOM", "AUTO")) assertEquals(TileImage.INITIAL, tile(style, file = false))
        assertEquals(TileImage.INITIAL, tile("AUTO", enabled = false))
        assertEquals(TileImage.INITIAL, tile("AUTO", known = false))
    }

    @Test fun invalidTargetsMakeNoRequests() = runBlocking {
        for (url in listOf("http://$host/x","https://$host:8443/x","https://u@$host/x","https://@$host/x",
            "https://127.0.0.1/x","https://$host./x","https://$host.evil.test/x","https://evil$host/x")) {
            service(Cache(), url) { _, _ -> fail("unexpected request") }.refresh(chain)
        }
        service(Cache()) { _, _ -> fail("custom store") }.refresh("custom")
    }
    @Test fun redirectLimitAndValidation() = runBlocking {
        for ((target, count) in listOf("/next" to 4, "https://other.example.test/x" to 1, "http://$host/x" to 1)) {
            var requests = 0
            service(Cache()) { _, consume -> requests++; consume(302, target, byteArrayOf().inputStream()) }.refresh(chain)
            assertEquals(count, requests)
        }
    }
    @Test fun readsAtMostLimitPlusOne() = runBlocking {
        val input = ByteArrayInputStream(png + ByteArray(LogoPolicy.MAX_BYTES * 2))
        val before = input.available()
        val cache = Cache()
        service(cache) { _, consume -> consume(200, null, input) }.refresh(chain)
        assertEquals(LogoPolicy.MAX_BYTES + 1, before - input.available())
        assertTrue(cache.images.isEmpty())
    }
    @Test fun rasterSignaturesBeforeDecoder() = runBlocking {
        for ((bytes, valid) in listOf(png to true, byteArrayOf(-1,-40,-1) to true, "RIFF0000WEBP".encodeToByteArray() to true,
            "<svg/>".encodeToByteArray() to false, byteArrayOf(0,0,1,0) to false, "GIF89a".encodeToByteArray() to false,
            "<html>".encodeToByteArray() to false, ByteArray(0) to false)) {
            val cache = Cache()
            service(cache) { _, consume -> consume(200, null, bytes.inputStream()) }.refresh(chain)
            assertEquals(valid, chain in cache.images)
        }
    }

    @Test fun changedUrlAllowsImmediateRefreshAndSoft404KeepsOldLogo() = runBlocking {
        for (invalid in listOf("<html>missing</html>", "<svg/>")) {
            val cache = Cache()
            var calls = 0
            val s = service(cache) { _, consume ->
                val body = if (++calls == 1) png else invalid.encodeToByteArray()
                consume(200, null, body.inputStream())
            }
            s.refresh(chain)
            resetChangedLogo(chain, "old", "new", cache)
            s.refresh(chain)
            assertEquals(2, calls)
            assertContentEquals(png, cache.images[chain])
        }
    }

    private fun checkContact(code: Int) = runBlocking {
        val cache = Cache()
        var calls = 0
        val s = service(cache) { _, consume -> calls++; consume(code, null, png.inputStream()) }
        s.refresh(chain)
        assertEquals(time.now + 30 * LogoPolicy.DAY, cache.attempt(chain).next)
        s.refresh(chain)
        assertEquals(1, calls)
    }
    @Test fun successWaitsThirtyDays() = checkContact(200)
    @Test fun httpErrorWaitsThirtyDays() = checkContact(404)
    @Test fun connectedTimeoutWaitsThirtyDays() = runBlocking {
        val cache = Cache()
        service(cache) { _, _ -> throw LogoConnectionFailure(true, IOException()) }.refresh(chain)
        assertEquals(time.now + 30 * LogoPolicy.DAY, cache.attempt(chain).next)
    }
    @Test fun offlineRetriesTwiceThenWaitsThirtyDays() = runBlocking {
        val cache = Cache()
        val s = service(cache) { _, _ -> throw LogoConnectionFailure(false, IOException()) }
        for (days in listOf(1, 1, 30, 30)) {
            s.refresh(chain)
            assertEquals(time.now + days * LogoPolicy.DAY, cache.attempt(chain).next)
            time.now = cache.attempt(chain).next
        }
    }
    @Test fun failedStoreLeavesNoImageAndRefreshesNextChain() = runBlocking {
        val cache = object : Cache() {
            override fun store(chain: String, bytes: ByteArray) {
                if (chain == "other") throw IOException("Storage unavailable")
                super.store(chain, bytes)
            }
        }
        val s = service(cache) { _, consume -> consume(200, null, png.inputStream()) }
        assertEquals(listOf("other"), s.refreshAll(listOf("other", chain)))
        assertNull(cache.images["other"])
        assertContentEquals(png, cache.images[chain])
    }

    @Test fun contactAfterOfflineRestoresThirtyDayInterval() = runBlocking {
        val cache = Cache()
        var calls = 0
        val s = service(cache) { _, consume ->
            if (++calls == 1) throw LogoConnectionFailure(false, IOException())
            consume(200, null, png.inputStream())
        }
        s.refresh(chain)
        assertEquals(LogoAttempt(time.now + LogoPolicy.DAY, 1, 0), cache.attempt(chain))
        time.now = cache.attempt(chain).next - 1
        s.refresh(chain)
        assertEquals(1, calls)
        time.now++
        s.refresh(chain)
        assertEquals(2, calls)
        assertEquals(LogoAttempt(time.now + 30 * LogoPolicy.DAY), cache.attempt(chain))
        time.now = cache.attempt(chain).next - 1
        s.refresh(chain)
        assertEquals(2, calls)
        time.now++
        s.refresh(chain)
        assertEquals(3, calls)
    }

    @Test fun serializedAndCoalesced() = runBlocking {
        val cache = Cache()
        var active = 0
        var calls = 0
        val s = service(cache) { _, consume ->
            assertEquals(0, active++)
            calls++
            yield()
            consume(200, null, png.inputStream())
            active--
        }
        listOf(chain, chain, "other").map { launch { s.refresh(it) } }.joinAll()
        assertEquals(2, calls)
    }
    @Test fun disabledClearsImagesAndStopsTraffic() = runBlocking {
        val cache = Cache()
        val s = service(cache) { _, _ -> fail("disabled") }
        val prior = LogoAttempt(next = time.now - 1, failures = 2, notFound = 1)
        cache.record(chain, prior)
        cache.store(chain, png)
        s.configure(false)
        s.refresh(chain)
        assertTrue(cache.images.isEmpty())
        assertEquals(prior, cache.attempt(chain))
    }
    @Test fun canceledCoroutineStopsTransport() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var stopped = false
        val s = service(Cache()) { _, _ ->
            try { started.complete(Unit); awaitCancellation() } finally { stopped = true }
        }
        val job = launch { s.refresh(chain) }
        started.await()
        job.cancelAndJoin()
        assertTrue(stopped)
    }
    @Test fun publicAddressBlockBoundaries() {
        fun v4(a: Int, b: Int = 0, c: Int = 0, d: Int = 0) =
            BigInteger(1, byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte()))
        fun v6(literal: String) = BigInteger(1, InetAddress.getByName(literal).address)
        fun checkRanges(size: Int, blocked: List<Pair<BigInteger, Int>>, outside: (BigInteger) -> Boolean) {
            val max = BigInteger.ONE.shiftLeft(size * 8) - BigInteger.ONE
            val ranges = blocked.map { (first, prefix) ->
                first..(first + BigInteger.ONE.shiftLeft(size * 8 - prefix) - BigInteger.ONE)
            }
            for (range in ranges) {
                for (n in listOf(range.start - BigInteger.ONE, range.start, range.endInclusive, range.endInclusive + BigInteger.ONE)) {
                    if (n.signum() < 0 || n > max) continue
                    val bytes = ByteArray(size) { i -> n.shiftRight(8 * (size - i - 1)).toByte() }
                    assertEquals(!outside(n) && ranges.none { n in it }, publicAddress(bytes), n.toString(16))
                }
            }
        }
        checkRanges(4, listOf(v4(0) to 8, v4(10) to 8, v4(100,64) to 10, v4(127) to 8,
            v4(169,254) to 16, v4(172,16) to 12, v4(192) to 24, v4(192,0,2) to 24,
            v4(192,31,196) to 24, v4(192,52,193) to 24, v4(192,88,99) to 24,
            v4(192,168) to 16, v4(192,175,48) to 24, v4(198,18) to 15, v4(198,51,100) to 24,
            v4(203,0,113) to 24, v4(224) to 4, v4(240) to 4, v4(255,255,255,255) to 32)) { false }

        val global = v6("2000::")..(v6("4000::") - BigInteger.ONE)
        checkRanges(16, listOf(v6("::") to 128, v6("::1") to 128, BigInteger("ffff00000000", 16) to 96,
            v6("64:ff9b:1::") to 48, v6("100::") to 64, v6("100:0:0:1::") to 64,
            v6("5f00::") to 16, v6("fc00::") to 7, v6("fe80::") to 10, v6("fec0::") to 10, v6("ff00::") to 8,
            v6("2001::") to 23, v6("2001:db8::") to 32, v6("2002::") to 16,
            v6("2620:4f:8000::") to 48, v6("3fff::") to 20)) { it !in global }
        fun check(literal: String, allowed: Boolean) =
            assertEquals(allowed, publicAddress(InetAddress.getByName(literal).address), literal)
        listOf("1fff:ffff::", "4000::", "::", "::1", "64:ff9b:1::", "100::", "100:0:0:1::",
            "5f00::", "fc00::", "fe80::", "fec0::", "ff00::", "64:ff9b::a00:1", "64:ff9b::7f00:1")
            .forEach { check(it, false) }
        listOf("2000::", "2001:200::", "3ffe::", "3fff:ffff:ffff:ffff:ffff:ffff:ffff:ffff",
            "64:ff9b::5db8:d822").forEach { check(it, true) }
        val mapped = ByteArray(16).apply { this[10] = -1; this[11] = -1; this[12] = 93 }
        assertFalse(publicAddress(mapped))
        for (size in listOf(0, 3, 5, 15, 17)) assertFalse(publicAddress(ByteArray(size)))
    }

    private fun dns(resolve: (String) -> List<InetAddress>) = object : Dns {
        override fun lookup(hostname: String) = resolve(hostname)
    }

    private fun selector(routes: (URI) -> List<Proxy>) = object : ProxySelector() {
        override fun select(uri: URI) = routes(uri)
        override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) = Unit
    }

    @Test fun filteredDnsDropsEveryNonPublicAnswer() {
        val privateIp = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1))
        val publicIp = InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
        assertEquals(listOf(publicIp), PublicDns(dns { listOf(privateIp, publicIp) }).lookup(host))
        assertNull(assertFailsWith<UnknownHostException> { PublicDns(dns { listOf(privateIp) }).lookup(host) }.message)
    }

    @Test fun rebindingCannotStartConnection() = runBlocking {
        val events = mutableListOf<String>()
        val transport = OkLogoTransport(PublicDns(dns { listOf(InetAddress.getLoopbackAddress()) }),
            proxySelector = { null }, onEvent = events::add)
        assertFalse(assertFailsWith<LogoConnectionFailure> {
            transport.get("https://$host/x") { _, _, _ -> fail() }
        }.contacted)
        assertContains(events, "dnsStart")
        assertFalse("connectStart" in events)
    }

    @Test fun transportRejectsLiteralHostsBeforeDnsOrConnect() = runBlocking {
        val events = mutableListOf<String>()
        val transport = OkLogoTransport(dns { fail("Unexpected DNS lookup") },
            proxySelector = { null }, onEvent = events::add)
        for (host in listOf("127.0.0.1", "127.1", "2130706433", "0x7f.0.0.1", "0x7f000001", "0177.0.0.1", "[::1]")) {
            val failure = assertFailsWith<LogoConnectionFailure> {
                transport.get("https://$host/x") { _, _, _ -> fail("Unexpected response") }
            }
            assertFalse(failure.contacted, host)
            assertTrue(events.isEmpty(), "$host: $events")
        }
    }

    @Test fun eachProxyDecisionPrecedesDns() = runBlocking {
        val address = InetSocketAddress.createUnresolved("proxy.example.test", 8080)
        val http = Proxy(Proxy.Type.HTTP, address)
        val socks = Proxy(Proxy.Type.SOCKS, address)
        for (routes in listOf(emptyList(), listOf(Proxy.NO_PROXY), listOf(http), listOf(socks),
            listOf(Proxy.NO_PROXY, http), null)) {
            val selected = mutableListOf<URI>()
            val events = mutableListOf<String>()
            var lookups = 0
            val transport = OkLogoTransport(dns { lookups++; throw UnknownHostException() }, {
                selector { selected += it; routes ?: error("selector failed") }
            }, events::add)
            val url = "https://$host/x"
            val failure = assertFailsWith<LogoConnectionFailure> { transport.get(url) { _, _, _ -> fail() } }
            val direct = routes != null && routes.all { it == Proxy.NO_PROXY }
            assertEquals(listOf(URI(url)), selected)
            assertFalse(failure.contacted)
            assertEquals(if (direct) 1 else 0, lookups)
            assertEquals(direct, "dnsStart" in events)
            assertFalse("connectStart" in events)
        }
    }

    @Test fun ipLiteralsAreRefusedEvenInTestAllowlist() = runBlocking {
        val publicIp = listOf(93, 184, 216, 34).joinToString(".")
        for (literal in listOf(publicIp, "127.0.0.1", "127.1", "2130706433", "0x7f.0.0.1",
            "0x7f000001", "0177.0.0.1", "[::1]", "[2001:db8::1]")) {
            val cache = Cache()
            LogoService(setOf(chain), LogoUrlSource { "https://$literal/x" },
                { setOf(literal, literal.removeSurrounding("[", "]")) },
                LogoTransport { _, _ -> fail("IP reached transport") }, cache, time).refresh(chain)
            assertTrue(cache.attempts.isEmpty())
        }
    }

    @Test fun firstHopDnsRefusalSchedulesTwoShortRetries() = runBlocking {
        val events = mutableListOf<String>()
        val transport = OkLogoTransport(PublicDns(dns { listOf(InetAddress.getLoopbackAddress()) }),
            proxySelector = { null }, onEvent = events::add)
        val cache = Cache()
        cache.store(chain, png)
        cache.record(chain, LogoAttempt(notFound = 1))
        val s = service(cache, transport = transport)
        for ((index, days) in listOf(1, 1, 30).withIndex()) {
            s.refresh(chain)
            val state = cache.attempt(chain)
            assertEquals(LogoAttempt(time.now + days * LogoPolicy.DAY, index + 1L, 1), state)
            assertContentEquals(png, cache.images[chain])
            time.now = state.next
        }
        assertEquals(3, events.count { it == "dnsStart" })
        assertFalse("connectStart" in events)
    }

    @Test fun priorHttpResponseSurvivesSecondHopDnsOrProxyRefusal() = runBlocking {
        val loopback = InetAddress.getLoopbackAddress()
        val second = "cdn.example.test"
        for (useProxy in listOf(false, true)) {
            val cache = Cache()
            cache.store(chain, png)
            cache.record(chain, LogoAttempt(notFound = 1))
            var lookups = 0
            val events = mutableListOf<String>()
            val uris = mutableListOf<URI>()
            val refusing = OkLogoTransport(PublicDns(dns { lookups++; listOf(loopback) }), {
                selector {
                    uris += it
                    if (useProxy) listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress(loopback, 8888)))
                    else listOf(Proxy.NO_PROXY)
                }
            }, events::add)
            var calls = 0
            val service = LogoService(setOf(chain), LogoUrlSource { "https://$host/x" }, { setOf(host, second) },
                LogoTransport { url, consume ->
                    calls++
                    if (calls == 1) consume(302, "https://$second/x", byteArrayOf().inputStream())
                    else refusing.get(url, consume)
                }, cache, time)
            service.refresh(chain)
            assertEquals(2, calls)
            assertEquals(listOf(URI("https://$second/x")), uris)
            assertEquals(if (useProxy) 0 else 1, lookups)
            assertFalse("connectStart" in events)
            assertContentEquals(png, cache.images[chain])
            assertEquals(LogoAttempt(time.now + 30 * LogoPolicy.DAY, 0, 1), cache.attempt(chain))
        }
    }

    @Test fun secondHopTimeoutClearsOfflineFailuresAndKeepsLogo() = runBlocking {
        val cache = Cache()
        cache.store(chain, png)
        cache.record(chain, LogoAttempt(failures = 2, notFound = 1))
        val calls = mutableListOf<String>()
        service(cache) { url, consume ->
            calls += url
            if (calls.size == 1) consume(302, "/next", png.inputStream())
            else throw LogoConnectionFailure(false, SocketTimeoutException())
        }.refresh(chain)
        assertEquals(listOf("https://$host/logo", "https://$host/next"), calls)
        assertContentEquals(png, cache.images[chain])
        assertEquals(LogoAttempt(time.now + 30 * LogoPolicy.DAY, failures = 0, notFound = 1), cache.attempt(chain))
    }

    @Test fun redirectCannotBorrowAnotherChainsAllowlist() = runBlocking {
        val other = "other.example.test"
        val calls = mutableListOf<String>()
        val cache = Cache()
        val url = "https://$host/x"
        LogoService(setOf(chain, "other"), LogoUrlSource { url }, { if (it == chain) setOf(host) else setOf(other) },
            LogoTransport { target, consume ->
                calls += target
                consume(302, "https://$other/x", byteArrayOf().inputStream())
            }, cache, time).refresh(chain)
        assertEquals(listOf(url), calls)
        assertEquals(time.now + 30 * LogoPolicy.DAY, cache.attempt(chain).next)
    }

    @Test fun billaDirectoryIsCheckedInitiallyAndAfterRedirects() = runBlocking {
        val origin = "https://" + logoHosts("billa").single()
        val allowed = "$origin/0463a531-feb4-01ea-1c62-2927429dcf8a/"
        val initial = allowed + "logo.png"
        val alternate = allowed + "alternate.png"
        val foreign = "$origin/other/logo.png"
        val calls = mutableListOf<String>()
        val cache = Cache()
        var source = foreign
        val service = LogoService(setOf("billa"), LogoUrlSource { source }, ::logoHosts, LogoTransport { url, consume ->
            calls += url
            when (url) {
                initial -> consume(302, "alternate.png", png.inputStream())
                alternate -> consume(302, foreign, png.inputStream())
                else -> fail("Unexpected CDN request")
            }
        }, cache, time)
        service.refresh("billa")
        assertTrue(calls.isEmpty())
        assertTrue(cache.attempts.isEmpty())
        source = initial
        service.refresh("billa")
        assertEquals(listOf(initial, alternate), calls)
        assertEquals(LogoAttempt(next = time.now + 30 * LogoPolicy.DAY), cache.attempt("billa"))
    }

    @Test fun interruptedAttemptIsRecordedBeforeTransport() = runBlocking {
        val cache = Cache()
        var calls = 0
        val s = service(cache) { _, _ ->
            assertEquals(time.now + 30 * LogoPolicy.DAY, cache.attempt(chain).next)
            calls++
            error("unexpected")
        }
        assertFailsWith<IllegalStateException> { s.refresh(chain) }
        s.refresh(chain)
        assertEquals(1, calls)
    }

    @Test fun sourceIsReadOnlyWhenRefreshIsDue() = runBlocking {
        val cache = Cache()
        val due = time.now + LogoPolicy.DAY
        cache.record(chain, LogoAttempt(next = due))
        var reads = 0
        val service = LogoService(setOf(chain), LogoUrlSource { reads++; "https://$host/x" }, { setOf(host) },
            LogoTransport { _, consume -> consume(200, null, png.inputStream()) }, cache, time)
        service.refresh(chain)
        assertEquals(0, reads)
        time.now = due
        service.refresh(chain)
        assertEquals(1, reads)
        assertContentEquals(png, cache.images[chain])
    }

    @Test fun canceledAttemptSurvivesServiceRestart() = runBlocking {
        val cache = Cache()
        val started = CompletableDeferred<Unit>()
        val first = service(cache) { _, _ -> started.complete(Unit); awaitCancellation() }
        val job = launch { first.refresh(chain) }
        started.await()
        job.cancelAndJoin()
        var calls = 0
        val second = service(cache) { _, consume -> calls++; consume(503, null, png.inputStream()) }
        second.refresh(chain)
        assertEquals(0, calls)
        time.now += 30 * LogoPolicy.DAY
        second.refresh(chain)
        assertEquals(1, calls)
    }

    @Test fun failedRecordBlocksRequestAndRefreshAllIsolatesIt() = runBlocking {
        var failRecord = true
        val cache = object : Cache() {
            override fun record(chain: String, attempt: LogoAttempt) {
                if (chain == "testmarket" && failRecord) throw IOException("record")
                super.record(chain, attempt)
            }
        }
        val calls = mutableListOf<String>()
        val s = LogoService(setOf(chain, "other"), LogoUrlSource { "https://$host/$it" }, { setOf(host) },
            LogoTransport { url, consume -> calls += url.substringAfterLast('/'); consume(200, null, png.inputStream()) },
            cache, time)
        assertFailsWith<IOException> { s.refresh(chain) }
        assertTrue(calls.isEmpty())
        assertEquals(listOf(chain), s.refreshAll(listOf(chain, "other")))
        assertEquals(listOf("other"), calls)
        failRecord = false
        assertTrue(s.refreshAll(listOf(chain, "other")).isEmpty())
        assertEquals(listOf("other", chain), calls)
    }

    @Test fun cancellationInterruptsRefreshAll() = runBlocking {
        var calls = 0
        val service = service(Cache()) { _, _ -> calls++; throw CancellationException() }
        assertFailsWith<CancellationException> { service.refreshAll(listOf(chain, "other")) }
        assertEquals(1, calls)
    }

    @Test fun cancellingRefreshAllStopsCurrentTransportAndSkipsNextChain() = runBlocking {
        val cache = Cache()
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val service = service(cache) { _, _ ->
            started.complete(Unit)
            try { awaitCancellation() } finally { stopped.complete(Unit) }
        }
        val job = launch {
            service.refreshAll(listOf(chain, "other"))
            fail("Cancelled batch returned")
        }
        started.await()
        job.cancelAndJoin()
        assertTrue(stopped.isCompleted)
        assertEquals(mapOf(chain to LogoAttempt(next = time.now + 30 * LogoPolicy.DAY)), cache.attempts)
    }

    @Test fun refreshAllContinuesAfterStorageAccessDenied() = runBlocking {
        val cache = object : Cache() {
            override fun attempt(chain: String): LogoAttempt {
                if (chain == "testmarket") throw SecurityException()
                return super.attempt(chain)
            }
        }
        val service = service(cache) { _, consume -> consume(200, null, png.inputStream()) }
        assertEquals(listOf(chain), service.refreshAll(listOf(chain, "other")))
        assertContentEquals(png, cache.images["other"])
    }

    @Test fun missingLogoStreakChangesOnlyAfterRemovalResponseOrSuccessfulStore() = runBlocking {
        suspend fun sequence(vararg steps: Pair<Int, Int>) {
            var removals = 0
            var decodeFails = false
            val cache = object : Cache() {
                override fun store(chain: String, bytes: ByteArray) {
                    require(!decodeFails)
                    super.store(chain, bytes)
                }
                override fun remove(chain: String) {
                    removals++
                    super.remove(chain)
                }
            }
            val original = png + 1.toByte()
            cache.store(chain, original)
            var expectedImage: ByteArray? = original
            var expectedRemovals = 0
            for ((code, expectedStreak) in steps) {
                decodeFails = code == 299
                val result = service(cache) { _, consume ->
                    if (code == 0) throw LogoConnectionFailure(true, java.net.SocketTimeoutException())
                    consume(code, null, png.inputStream())
                }
                result.refresh(chain)
                if (code == 200) expectedImage = png
                if (code in listOf(404, 410) && expectedStreak == 2) {
                    expectedImage = null
                    expectedRemovals++
                }
                assertContentEquals(expectedImage, cache.images[chain])
                assertEquals(expectedRemovals, removals)
                assertEquals(LogoAttempt(time.now + 30 * LogoPolicy.DAY, 0, expectedStreak.toLong()), cache.attempt(chain))
                time.now += 30 * LogoPolicy.DAY
            }
        }
        sequence(404 to 1, 404 to 2, 404 to 2)
        sequence(410 to 1, 410 to 2)
        sequence(404 to 1, 200 to 0, 404 to 1)
        sequence(404 to 1, 299 to 1, 404 to 2)
        sequence(404 to 1, 503 to 1, 404 to 2)
        sequence(503 to 0, 503 to 0)
        sequence(0 to 0, 0 to 0)
    }

    @Test fun finalNotFoundAfterRedirectCountsOnce() = runBlocking {
        val cache = Cache()
        var calls = 0
        service(cache) { _, consume ->
            if (++calls == 1) consume(302, "/new", png.inputStream()) else consume(404, null, png.inputStream())
        }.refresh(chain)
        assertEquals(2, calls)
        assertEquals(LogoAttempt(time.now + 30 * LogoPolicy.DAY, 0, 1), cache.attempt(chain))
    }

    @Test fun failedRemovalKeepsImageAndPriorStreakUntilNextDeadline() = runBlocking {
        var failRemove = true
        val cache = object : Cache() {
            override fun remove(chain: String) {
                if (failRemove) throw IOException("remove")
                super.remove(chain)
            }
        }
        cache.store(chain, png)
        cache.record(chain, LogoAttempt(notFound = 1))
        val s = service(cache) { _, consume -> consume(404, null, png.inputStream()) }
        assertFailsWith<IOException> { s.refresh(chain) }
        assertContentEquals(png, cache.images[chain])
        assertEquals(LogoAttempt(time.now + 30 * LogoPolicy.DAY, 0, 1), cache.attempt(chain))
        time.now = cache.attempt(chain).next
        failRemove = false
        s.refresh(chain)
        assertNull(cache.images[chain])
        assertEquals(LogoAttempt(time.now + 30 * LogoPolicy.DAY, 0, 2), cache.attempt(chain))
    }

    @Test fun anonymousClientSettings() {
        val transport = OkLogoTransport()
        assertEquals(setOf("User-Agent"), transport.request("https://$host/test").headers.names())
        assertEquals(HTTP_USER_AGENT, transport.request("https://$host/test").header("User-Agent"))
        assertEquals(15000, transport.client.callTimeoutMillis)
        assertSame(okhttp3.CookieJar.NO_COOKIES, transport.client.cookieJar)
        assertFalse(transport.client.followRedirects || transport.client.followSslRedirects)
        assertIs<PublicDns>(transport.client.dns)
        assertEquals(java.net.Proxy.NO_PROXY, transport.client.proxy)
        assertNull(transport.client.cache)
    }
}
