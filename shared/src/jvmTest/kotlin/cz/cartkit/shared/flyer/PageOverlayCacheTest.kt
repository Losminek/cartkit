package cz.cartkit.shared.flyer

import cz.cartkit.shared.list.ListDb
import kotlin.test.*

internal const val testBase = "https://files.rewe.co.at/testov/base.jpg"
internal const val testLayer = "https://files.rewe.co.at/testov/layer.png"
internal val testPage = PageRef(1, mapOf("320" to testBase), "Test", testLayer)
internal val testKey = FlyerKey("penny", "", "testov")
internal val baseBytes = "ffd8ff01".hexToByteArray()
internal val layerBytes = "89504e470d0a1a0a".hexToByteArray()
internal val composedBytes = "ffd8ff02".hexToByteArray()

internal fun FlyerCache.seedPages(refs: List<PageRef>, files: FlyerImageFiles, now: Long) {
    success(testKey.chain, "", listOf(FlyerMeta(testKey.source, "Testov", day, day, null)), now)
    startPages(testKey, now)
    publishPages(testKey, refs, files)
}

class PageOverlayCacheTest : ListDb() {
    @Test fun roundTripAndLegacyRows() = tempDir { dir ->
        val cache = repo.flyers
        cache.seedPages(listOf(testPage), DiskFlyerImages(dir), millis)
        assertEquals(testPage, cache.refs(testKey).single())
        val row = requireNotNull(cache.page(testKey, 1))
        assertContains(row.images, "\"_overlay\"")
        for (images in listOf("""{"320":"$testBase"}""", """{"320":"$testBase","a/b":"bad"}""")) {
            cache.setPage(row.copy(images = images))
            assertEquals(testPage.copy(overlay = null), cache.refs(testKey).single())
        }
    }

    @Test fun newBaseCannotAdoptLegacyCompositeFromPriorManifest() = tempDir { dir ->
        val cache = repo.flyers
        val files = DiskFlyerImages(dir)
        cache.seedPages(listOf(testPage), files, millis)
        val old = files.path("penny", testLayer)
        files.write(old, composedBytes)
        val row = requireNotNull(cache.page(testKey, 1))
        cache.setPage(row.copy(imagePath = old, byteSize = composedBytes.size.toLong()))
        cache.publishPages(testKey, listOf(testPage.copy(images = mapOf("320" to testLayer), overlay = null)), files)
        assertNull(cache.page(testKey, 1)?.imagePath)
    }

    @Test fun keepAndCleanBaseAndComposite() = tempDir { dir ->
        val cache = repo.flyers
        val files = DiskFlyerImages(dir)
        val base = files.path("penny", testBase)
        val layer = requireNotNull(files.compositePath("penny", testBase, testLayer))
        fun stored() = requireNotNull(cache.page(testKey, 1))
        fun publish(page: PageRef) = cache.publishPages(testKey, listOf(page), files)
        cache.seedPages(listOf(testPage.copy(overlay = null)), files, millis)
        files.write(base, baseBytes)
        cache.setPage(stored().copy(imagePath = base, byteSize = baseBytes.size.toLong()))
        publish(testPage)
        assertEquals(base, stored().imagePath)
        files.write(layer, composedBytes)
        cache.setPage(stored().copy(imagePath = layer, byteSize = composedBytes.size.toLong()))
        publish(testPage)
        assertEquals(layer, stored().imagePath)
        cache.clean(files, day, null, null)
        assertEquals(setOf(layer), files.sizes().keys)
        publish(testPage.copy(overlay = "$testLayer?v=2"))
        assertNull(stored().imagePath)
        cache.clean(files, day, null, null)
        assertTrue(files.sizes().isEmpty())
    }
}

class PageJpegOutputTest {
    @Test fun oversizedEncoderWritesNeverGrowOutputPastThePageLimit() {
        val bytes = ByteArray(PAGE_IMAGE_BYTES)
        val out = PageJpegOutput()
        out.write(bytes, 0, bytes.size - 1)
        assertFailsWith<java.io.IOException> { out.write(bytes, 0, 2) }
        assertEquals(PAGE_IMAGE_BYTES - 1, out.size())
        assertTrue(out.overflowed)
        out.write(42)
        assertFailsWith<java.io.IOException> { out.write(43) }
        assertEquals(PAGE_IMAGE_BYTES, out.size())
    }
}
