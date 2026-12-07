package cz.cartkit.shared.flyer

import cz.cartkit.shared.chain.*
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.*
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

class RecipeLogoSourceTest {
    @Test fun readsOnlyActiveChainAndPropagatesCancellation() {
        val url = "https://logo.example.test/x"
        val chain = ChainInfo("market", "https://logo.example.test", url, null)
        val set = RecipeSet(mapOf("market" to chain), emptyMap(), 0, BcRecipeCrypto)
        val source = RecipeLogoSource { set }
        assertEquals(url, source.url("market"))
        assertNull(source.url("unknown"))
        assertNull(RecipeLogoSource { null }.url("market"))
        assertNull(RecipeLogoSource { error("storage") }.url("market"))
        assertFailsWith<CancellationException> { RecipeLogoSource { throw CancellationException() }.url("market") }
    }

    @Test fun activeApkDownloadsOnlyConfiguredChain() = runBlocking {
        val h = BundleHarness()
        val manager = h.client(storage = MemoryStore())
        val urls = mutableListOf<String>()
        val images = mutableMapOf<String, ByteArray>()
        val attempts = mutableMapOf<String, LogoAttempt>()
        val cache = object : LogoCache {
            override fun attempt(chain: String) = attempts[chain] ?: LogoAttempt()
            override fun record(chain: String, attempt: LogoAttempt) { attempts[chain] = attempt }
            override fun store(chain: String, bytes: ByteArray) { images[chain] = bytes }
            override fun remove(chain: String) { images.remove(chain) }
            override fun clear() { images.clear() }
        }
        val png = ByteArrayOutputStream().use {
            assertTrue(ImageIO.write(BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB), "png", it))
            it.toByteArray()
        }
        val service = LogoService(setOf("globus", "penny"), RecipeLogoSource { manager.state().ok().content },
            ::logoHosts, LogoTransport { url, consume -> urls += url; consume(200, null, png.inputStream()) },
            cache, Clock.System)
        assertEquals(emptyList(), service.refreshAll(listOf("globus", "penny")))
        assertEquals(listOf("https://www.globus.cz/favicon/apple-touch-icon.png?v=202501"), urls)
        assertEquals(setOf("globus"), attempts.keys)
        assertContentEquals(png, images["globus"])

        val old = urls.single()
        val updated = old.substringBefore('?') + "?v=2"
        val files = apkBytes().files
        val catalog = files.getValue("chains.json").decodeToString().replace(old, updated)
        val active = manager.activate(bundle(h.a, 2, files + ("chains.json" to catalog.encodeToByteArray()))).ok()
        assertEquals(active.release, manager.activations.value)
        resetChangedLogo("globus", old, active.content.chain("globus")?.logoUrl, cache)
        assertEquals(0L, cache.attempt("globus").next)
        service.refresh("globus")
        assertEquals(listOf(old, updated), urls)
    }
}
