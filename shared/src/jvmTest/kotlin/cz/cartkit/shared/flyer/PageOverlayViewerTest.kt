package cz.cartkit.shared.flyer

import cz.cartkit.shared.list.ListDb
import cz.cartkit.shared.net.HTTP_USER_AGENT
import java.nio.file.Path
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex

class PageOverlayViewerTest : ListDb() {
    private inner class Session(dir: Path, pages: List<PageRef>, compose: Boolean = true) {
        val files = DiskFlyerImages(dir)
        val requests = mutableListOf<String>()
        val routes = mutableMapOf(testBase to HttpResult(200, baseBytes), testLayer to HttpResult(200, layerBytes))
        var afterBase: suspend () -> Unit = {}
        var afterLayer: suspend () -> Unit = {}
        var beforeResponse: (String) -> Unit = {}
        var failCompositeWrite = false
        var compositions = 0
        var output: () -> ByteArray = { composedBytes }
        val cache = repo.flyers
        val service: FlyerRefresher

        init {
            millis = Instant.parse(issueTime).toEpochMilliseconds()
            cache.seedPages(pages, files, millis)
            val port = HttpPort { url, headers, max ->
                assertEquals(mapOf("User-Agent" to HTTP_USER_AGENT), headers)
                assertEquals(PAGE_IMAGE_BYTES, max)
                requests += url
                val response = routes[url] ?: throw AssertionError("Unexpected image URL: $url")
                beforeResponse(url)
                if (url == testBase) afterBase()
                if (url == testLayer) afterLayer()
                response
            }
            val composer = PageComposer { base, overlay ->
                assertContentEquals(baseBytes, base)
                assertContentEquals(layerBytes, overlay)
                compositions++
                output()
            }
            val store = object : FlyerImageFiles by files {
                override fun write(path: String, bytes: ByteArray) {
                    if (failCompositeWrite && path == compositePath()) throw java.io.IOException("Test write")
                    files.write(path, bytes)
                }
            }
            val set = validateContents(apkBytes().files, BcRecipeCrypto)
            service = FlyerRefresher(repo, { set }, {}, Mutex(),
                { HttpPort { url, _, _ -> throw AssertionError("Unexpected metadata request: $url") } },
                port, store, { millis }, if (compose) composer else null)
        }

        suspend fun view(block: suspend FlyerRefresher.Viewer.() -> Unit) = service.withViewer(testKey) {
            assertIs<FlyerResult.Success<List<PageRef>>>(it)
            block()
        }

        fun row(n: Int = 1) = requireNotNull(cache.page(testKey, n))
        fun compositePath() = requireNotNull(files.compositePath(testKey.chain, testBase, testLayer))
        fun path(url: String) = files.path(testKey.chain, url)
    }

    private suspend fun FlyerRefresher.Viewer.bytes(n: Int = 1) =
        assertIs<FlyerResult.Success<ByteArray>>(image(n, 720)).value

    @Test fun cancelledImageAndLayerRetainServerHeaders() = tempDir { dir -> runBlocking {
        for (url in listOf(testBase, testLayer)) {
            val s = Session(dir, listOf(testPage))
            s.routes[url] = HttpResult(503, retryAfter = "7200")
            val cancel: suspend () -> Unit = { currentCoroutineContext().cancel() }
            if (url == testBase) s.afterBase = cancel else s.afterLayer = cancel
            s.view { assertFailsWith<CancellationException> { image(1, 720) } }
            assertEquals(503L, s.cache.state("penny").status)
            assertEquals(millis + 120 * MINUTE, s.cache.state("penny").retryUntil)
            assertEquals(1L, s.cache.state("penny").failures)
            assertNull(s.row().imagePath)
            s.service.clearCache()
        }
    } }

    @Test fun supplementAndRedirectCountAsChainContacts() = tempDir { dir -> runBlocking {
        val s = Session(dir, listOf(testPage))
        val base = s.path(testBase)
        s.files.write(base, baseBytes)
        s.cache.setPage(s.row().copy(imagePath = base, byteSize = baseBytes.size.toLong()))
        millis += CONTACT_INTERVAL
        val redirected = "$testLayer?v=2"
        s.routes[testLayer] = HttpResult(302, location = redirected)
        s.routes[redirected] = HttpResult(200, layerBytes)
        s.afterLayer = { millis += MINUTE }
        s.beforeResponse = { url ->
            if (url == redirected) {
                assertEquals(millis, s.cache.state("penny").lastContact)
                millis += MINUTE
            }
        }
        s.view { assertContentEquals(composedBytes, bytes()) }
        assertEquals(listOf(testLayer, redirected), s.requests)
        assertEquals(millis, s.cache.state("penny").lastContact)
        val deferred = assertIs<RefreshOutcome.Deferred>(s.service.refresh("penny", setOf("penny"), true))
        assertEquals(RefreshDecision(RefreshReason.CONTACT, millis + CONTACT_INTERVAL), deferred.decision)
    } }

    @Test fun inFlightBaseContactPreservesLongerServerDeadline() = tempDir { dir -> runBlocking {
        val s = Session(dir, listOf(testPage.copy(overlay = null)))
        val until = millis + 120 * MINUTE
        s.afterBase = {
            s.cache.mediaFailure(testKey, FlyerResult.Failure("penny", "", FailureKind.HTTP_STATUS, "",
                status = 429, contacted = true, retryAfter = "7200"), millis, image = true)
            millis += MINUTE
        }
        s.view { assertContentEquals(baseBytes, bytes()) }
        assertEquals(millis, s.cache.state("penny").lastContact)
        assertEquals(RefreshDecision(RefreshReason.RETRY_AFTER, until), s.service.decision("penny", setOf("penny"), true))
    } }

    @Test fun sharedLayerKeepsTwoIndependentComposites() = tempDir { dir -> runBlocking {
        val other = "$testBase?v=2"
        val s = Session(dir, listOf(testPage, testPage.copy(number = 2, images = mapOf("320" to other))))
        s.routes[other] = HttpResult(200, baseBytes)
        val second = composedBytes + byteArrayOf(42)
        s.view {
            assertContentEquals(composedBytes, bytes(1))
            s.output = { second }
            assertContentEquals(second, bytes(2))
            assertNotEquals(s.row(1).imagePath, s.row(2).imagePath)
            assertContentEquals(composedBytes, cachedPage(1))
            assertContentEquals(second, cachedPage(2))
        }
        s.cache.publishPages(testKey, listOf(testPage.copy(images = mapOf("320" to other))), s.files)
        assertNull(s.row(1).imagePath)
    } }

    @Test fun compositeIsFetchedInOrderAndReused() = tempDir { dir -> runBlocking {
        val s = Session(dir, listOf(testPage))
        s.view {
            assertContentEquals(composedBytes, bytes())
            assertContentEquals(composedBytes, s.files.read(s.compositePath()))
            assertNull(s.files.read(s.path(testBase)))
            assertContentEquals(composedBytes, bytes())
        }
        assertEquals(listOf(testBase, testLayer), s.requests)
        assertEquals(1, s.compositions)
    } }

    @Test fun storedCompositeIsNotACachedPageWithoutComposer() = tempDir { dir -> runBlocking {
        val s = Session(dir, listOf(testPage), compose = false)
        val layer = s.compositePath()
        s.files.write(layer, composedBytes)
        s.cache.setPage(s.row().copy(imagePath = layer, byteSize = composedBytes.size.toLong()))
        assertEquals(CachedFlyerPlace.MissingPage, s.service.locate(testKey, 1))
        s.view { assertNull(cachedPage(1)) }
        assertTrue(s.requests.isEmpty())
    } }

    @Test fun legacyOverlayKeyIsMissingEvenWithComposer() = tempDir { dir -> runBlocking {
        val s = Session(dir, listOf(testPage))
        val legacy = s.path(testLayer)
        s.files.write(legacy, composedBytes)
        s.cache.setPage(s.row().copy(imagePath = legacy, byteSize = composedBytes.size.toLong()))
        assertEquals(CachedFlyerPlace.MissingPage, s.service.locate(testKey, 1))
        s.cache.publishPages(testKey, listOf(testPage), s.files)
        assertNull(s.row().imagePath)
        assertTrue(s.requests.isEmpty())
    } }

    @Test fun baseOnlyWhenEitherLayerOrComposerIsAbsent() = tempDir { dir -> runBlocking {
        for (compose in listOf(false, true)) {
            val page = if (compose) testPage.copy(overlay = null) else testPage
            val s = Session(dir, listOf(page), compose)
            s.cache.setPage(s.row().copy(imagePath = null, attemptedAt = null))
            s.view { assertContentEquals(baseBytes, bytes()) }
            assertEquals(listOf(testBase), s.requests)
            assertEquals(0, s.compositions)
        }
    } }

    @Test fun failedLayerUsesBaseAndRetriesOnlyLayerAfterInterval() = tempDir { dir -> runBlocking {
        val s = Session(dir, listOf(testPage))
        s.routes[testLayer] = HttpResult(404)
        s.view {
            assertContentEquals(baseBytes, bytes())
            assertContentEquals(baseBytes, s.files.read(s.path(testBase)))
            assertEquals(s.path(testBase), s.row().imagePath)
            assertEquals(404L, s.cache.branchState("penny", "")?.status)
            assertTrue(serverRestriction(s.cache.state("penny"), millis).allowed)
            assertEquals(0L, s.cache.flyer(testKey)?.renewPages)
            s.routes[testLayer] = HttpResult(200, layerBytes)
            assertContentEquals(baseBytes, bytes())
            millis += CONTACT_INTERVAL - 1
            assertContentEquals(baseBytes, bytes())
            assertEquals(listOf(testBase, testLayer), s.requests)
            millis++
            assertContentEquals(composedBytes, bytes())
            assertEquals(s.compositePath(), s.row().imagePath)
        }
        assertEquals(listOf(testBase, testLayer, testLayer), s.requests)
        assertEquals(1, s.compositions)
    } }

    @Test fun upgradesLegacyBaseWithoutDownloadingItAgain() = tempDir { dir -> runBlocking {
        for (attempt in listOf(null, 0L)) {
            val s = Session(dir, listOf(testPage.copy(overlay = null)))
            val base = s.path(testBase)
            s.files.write(base, baseBytes)
            s.cache.setPage(s.row().copy(images = """{"320":"$testBase"}""", imagePath = base,
                byteSize = baseBytes.size.toLong(), attemptedAt = attempt))
            s.cache.publishPages(testKey, listOf(testPage), s.files)
            s.view { assertContentEquals(composedBytes, bytes()) }
            assertEquals(listOf(testLayer), s.requests)
            assertEquals(s.compositePath(), s.row().imagePath)
            assertNull(s.files.read(base))
        }
    } }

    @Test fun throttledLayerBlocksOtherPages() = tempDir { dir -> runBlocking {
        val s = Session(dir, listOf(testPage, testPage.copy(number = 2)))
        s.routes[testLayer] = HttpResult(429, retryAfter = "3600")
        s.view {
            assertContentEquals(baseBytes, bytes())
            assertEquals(millis + 3_600_000, s.cache.state("penny").retryUntil)
            assertIs<FlyerResult.Failure>(image(2, 720))
            millis += CONTACT_INTERVAL
            assertContentEquals(baseBytes, bytes())
            assertEquals(listOf(testBase, testLayer), s.requests)
        }
    } }

    @Test fun badLayerAndBadCompositionPreserveTheBase() = tempDir { dir -> runBlocking {
        val cases = listOf("jpeg", "large layer", "decode", "large result", "invalid result", "challenge", "redirect")
        val s = Session(dir, cases.indices.map { testPage.copy(number = it + 1) })
        s.view {
            for ((i, case) in cases.withIndex()) {
                s.routes[testLayer] = when (case) {
                    "jpeg" -> HttpResult(200, baseBytes)
                    "large layer" -> HttpResult(200, layerBytes.copyOf(PAGE_IMAGE_BYTES + 1))
                    "challenge" -> ok("<html><title>Just a moment</title>")
                    "redirect" -> HttpResult(302, location = "https://outside.invalid/image")
                    else -> HttpResult(200, layerBytes)
                }
                s.output = {
                    when (case) {
                        "decode" -> reject("Test decode")
                        "large result" -> composedBytes.copyOf(PAGE_IMAGE_BYTES + 1)
                        "invalid result" -> byteArrayOf(0)
                        else -> fail("Unexpected composition for $case")
                    }
                }
                val prior = s.cache.branchState("penny", "")
                assertContentEquals(baseBytes, bytes(i + 1))
                assertEquals(s.path(testBase), s.row(i + 1).imagePath)
                assertContentEquals(baseBytes, s.files.read(s.path(testBase)))
                assertEquals(listOf(testBase, testLayer), s.requests.takeLast(2))
                val error = s.cache.branchState("penny", "")
                when (case) {
                    "challenge" -> assertEquals(FailureKind.HTTP_STATUS.name, error?.failure)
                    "redirect" -> assertEquals(FailureKind.VALIDATION.name, error?.failure)
                    "large layer" -> assertEquals(FailureKind.LIMIT.name, error?.failure)
                    else -> assertEquals(prior, error)
                }
            }
        }
        assertEquals(2 * cases.size, s.requests.size)
    } }

    @Test fun unexpectedComposerErrorRecordsAnUnavailablePage() = tempDir { dir -> runBlocking {
        val s = Session(dir, listOf(testPage))
        s.output = { throw IllegalStateException("Test decoder") }
        s.view { assertEquals(FailureKind.DATA, assertIs<FlyerResult.Failure>(image(1, 720)).kind) }
        assertEquals(FailureKind.DATA.name, s.cache.branchState("penny", "")?.failure)
        assertNull(s.row().imagePath)
        assertEquals(listOf(testBase, testLayer), s.requests)
    } }

    @Test fun cancellationInsideComposerDoesNotPublishOrReportAnError() = tempDir { dir -> runBlocking {
        val s = Session(dir, listOf(testPage))
        s.output = { throw CancellationException() }
        val prior = s.cache.branchState("penny", "")
        s.view { assertFailsWith<CancellationException> { image(1, 720) } }
        assertNull(s.row().imagePath)
        assertEquals(prior?.failure, s.cache.branchState("penny", "")?.failure)
    } }

    @Test fun newCompositeIsPublishedAsImageAndPreviousTmpNameStillWorksOffline() = tempDir { dir -> runBlocking {
        val s = Session(dir, listOf(testPage))
        s.view { assertContentEquals(composedBytes, bytes()) }
        val path = requireNotNull(s.row().imagePath)
        assertTrue(path.endsWith(".img"))
        val legacy = path.removeSuffix(".img") + ".tmp"
        s.files.write(legacy, composedBytes)
        s.cache.setPage(s.row().copy(imagePath = legacy))
        s.cache.publishPages(testKey, listOf(testPage), s.files)
        s.view { assertContentEquals(composedBytes, bytes()) }
        assertEquals(legacy, s.row().imagePath)
        assertEquals(listOf(testBase, testLayer), s.requests)
    } }

    @Test fun failedCompositeWriteLeavesBaseUsable() = tempDir { dir -> runBlocking {
        val s = Session(dir, listOf(testPage))
        s.failCompositeWrite = true
        s.view {
            assertContentEquals(baseBytes, bytes())
            millis += CONTACT_INTERVAL
            assertContentEquals(baseBytes, bytes())
            assertEquals(s.path(testBase), s.row().imagePath)
            assertContentEquals(baseBytes, s.files.read(s.path(testBase)))
        }
        assertEquals(listOf(testBase, testLayer, testLayer), s.requests)
    } }

    @Test fun invalidStoredOverlayNeverReachesPort() = tempDir { dir -> runBlocking {
        val s = Session(dir, listOf(testPage.copy(overlay = "https://outside.invalid/layer")))
        s.view { assertContentEquals(baseBytes, bytes()) }
        assertEquals(listOf(testBase), s.requests)
    } }

    @Test fun cancellationAfterBaseDoesNotPublishAnImage() = tempDir { dir -> runBlocking {
        val s = Session(dir, listOf(testPage))
        s.afterBase = { currentCoroutineContext().cancel() }
        s.view { assertFailsWith<CancellationException> { image(1, 720) } }
        assertEquals(listOf(testBase), s.requests)
        assertNull(s.row().imagePath)
        assertTrue(s.files.sizes().isEmpty())
    } }

    @Test fun missingBaseStillMarksPagesForRenewal() = tempDir { dir -> runBlocking {
        val s = Session(dir, listOf(testPage))
        s.routes[testBase] = HttpResult(404)
        s.view { assertEquals(404, assertIs<FlyerResult.Failure>(image(1, 720)).status) }
        assertEquals(1L, s.cache.flyer(testKey)?.renewPages)
        assertEquals(listOf(testBase), s.requests)
    } }
}
