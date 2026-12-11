package cz.cartkit.shared.flyer

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

class BundleLogoTest {
    private val name = "logo-obi.png"
    private fun png(width: Int = 3) = ByteArrayOutputStream().use {
        assertTrue(ImageIO.write(BufferedImage(width, 2, BufferedImage.TYPE_INT_ARGB), "png", it))
        it.toByteArray()
    }
    private fun files(image: ByteArray = png()) = mapOf(
        "chains.json" to """[{"chainId":"obi","logo":"logo-obi.png"},{"chainId":"jip"}]""".encodeToByteArray(),
        name to image,
    )

    @Test fun acceptsOldApkAndSignedV1WithExactlyTenKeys() {
        val h = BundleHarness()
        val old = legacyApk()
        val client = h.client(storage = MemoryStore(), bundled = ::legacyApk)
        assertEquals(0, client.state().ok().content.logoCount)
        fun signed(files: Map<String, ByteArray>) = bundle(h.a, 5, files) {
            JsonObject((it - "minAppVersionCode") + ("schemaVersion" to JsonPrimitive(1)))
        }
        assertEquals(8, h.manager.activate(signed(old.files)).ok().content.recipeFileCount)
        assertNull(h.manager.state().ok().content.logoBytes("billa"))
        val rows = Json.parseToJsonElement(old.files.getValue("chains.json").decodeToString()).jsonArray
        val partial = JsonArray(rows.filterNot { it.jsonObject["chainId"] == JsonPrimitive("dm") })
        h.reject(bundle(h.a, 6, old.files + ("chains.json" to partial.toString().encodeToByteArray())) {
            JsonObject(it + ("schemaVersion" to JsonPrimitive(1)))
        }, BundleError.VALIDATION)
        val fresh = h.client(storage = MemoryStore())
        fresh.activate(signed(old.files + (name to png()))).refused(BundleError.PATH)
    }

    @Test fun signedImagesValidateBeforeActivation() {
        val h = BundleHarness()
        val valid = files()
        val accepted = h.manager.activate(bundle(h.a, 3, valid)).ok().content
        assertEquals(1, accepted.logoCount)
        assertEquals(0, accepted.recipeFileCount)
        assertContentEquals(valid.getValue(name), accepted.logoBytes("obi"))
        assertNull(accepted.chain("obi")?.webUrl)
        assertNull(accepted.logoBytes("jip"))
        for (bad in listOf(byteArrayOf(1,2), byteArrayOf(-1,-40,-1), png(1025), png().copyOf(23))) {
            h.reject(bundle(h.a, 4, files(bad)), BundleError.VALIDATION)
        }
        h.reject(bundle(h.a, 4, files(ByteArray(LOGO_BYTES + 1))), BundleError.LIMIT)
        val tooMany = (1..49).associate { "logo-$it.png" to png() }
        h.reject(bundle(h.a, 4, valid - name + tooMany), BundleError.LIMIT)
        for (row in listOf("""{"chainId":"obi","logo":"logo-other.png"}""",
            """{"chainId":"obi","logo":"chains.json"}""", """{"chainId":"obi","logoUrl":null}""",
            """{"chainId":"unknown"}""")) {
            h.reject(bundle(h.a, 4, mapOf("chains.json" to "[$row]".encodeToByteArray())), BundleError.VALIDATION)
        }
        h.reject(bundle(h.a, 4, valid) { JsonObject(it - "minAppVersionCode") }, BundleError.SCHEMA)
        h.reject(bundle(h.a, 4, valid) { JsonObject(it + ("minAppVersionCode" to JsonPrimitive(SCHEMA_2_MIN_APP - 1))) }, BundleError.SCHEMA)
        val oldClient = BundleVerifier(BcRecipeCrypto, SCHEMA_2_MIN_APP - 1, 1, listOf(h.a.pub))
        val floor = h.manager.state().ok().release
        oldClient.inspect(bundle(h.a, 4, valid).envelope, 1, floor, floor).refused(BundleError.NEWER_APP)
    }

    @Test fun signedBundleRejectsAnUnreferencedValidLogo() {
        val h = BundleHarness()
        val linked = files()
        h.manager.activate(bundle(h.a, 3, linked)).ok()
        h.reject(bundle(h.a, 4, linked + ("logo-unused.png" to linked.getValue(name))), BundleError.VALIDATION)
    }

    @Test fun logoBudgetIsSeparateFromJsonBudget() {
        val h = BundleHarness()
        val payload = mutableMapOf("chains.json" to "[]".encodeToByteArray())
        repeat(BUNDLE_FILES - 1) { payload["recipe-$it.json"] = byteArrayOf() }
        repeat(48) { payload["logo-$it.png"] = ByteArray(LOGO_BYTES) }
        val release = bundle(h.a, 4, payload)
        val plan = assertIs<ManifestPlan.NeedFiles>(h.manager.inspect(release.envelope).ok())
        assertEquals(BUNDLE_FILES + 48, plan.files.size)
        h.manager.inspect(bundle(h.a, 4, payload + ("one-more.json" to byteArrayOf())).envelope).refused(BundleError.LIMIT)
    }

    @Test fun webpChecksEncodedDimensionsPaddingAndCanvas() {
        fun le(value: Int, count: Int) = ByteArray(count) { (value ushr (8 * it)).toByte() }
        fun chunk(name: String, bytes: ByteArray) = name.encodeToByteArray() + le(bytes.size, 4) + bytes + ByteArray(bytes.size % 2)
        fun riff(vararg chunks: ByteArray): ByteArray {
            val body = chunks.fold("WEBP".encodeToByteArray(), ByteArray::plus)
            return "RIFF".encodeToByteArray() + le(body.size, 4) + body
        }
        fun lossless(width: Int) = chunk("VP8L", byteArrayOf(0x2f) + le(width - 1, 4))
        fun canvas(width: Int) = chunk("VP8X", ByteArray(4) + le(width - 1, 3) + ByteArray(3))
        fun valid(vararg chunks: ByteArray) = validBundleLogo("logo-test.webp", riff(*chunks))
        assertTrue(valid(lossless(1024)))
        assertTrue(valid(canvas(1024), lossless(1024)))
        assertTrue(valid(chunk("VP8 ", byteArrayOf(0, 0, 0, -99, 1, 42, 16, 0, 12, 0))))
        assertFalse(valid(canvas(1), lossless(1025)))
        assertFalse(valid(canvas(1025), lossless(1)))
        assertFalse(valid(lossless(1).dropLast(1).toByteArray()))
        assertFalse(valid(chunk("VP8L", byteArrayOf(0x2f))))
        val anim = chunk("ANIM", ByteArray(6))
        assertTrue(valid(canvas(1), anim, chunk("ANMF", ByteArray(16) + lossless(1))))
        assertFalse(valid(canvas(1), anim, chunk("ANMF", ByteArray(16) + lossless(2))))
        assertFalse(validBundleLogo("logo-test.png", riff(lossless(1))))
    }

    @Test fun unchangedLogoIsReusedChangedOrDamagedLogoIsDownloaded() = runBlocking {
        val h = BundleHarness()
        val store = MemoryStore()
        val client = h.client(storage = store)
        suspend fun update(sequence: Long, input: Map<String, ByteArray>): List<String> {
            val requests = mutableListOf<String>()
            val next = bundle(h.a, sequence, input)
            client.update(object : RecipeUpdateSource {
                override suspend fun envelope() = next.envelope
                override suspend fun file(path: String, expectedSize: Int): ByteArray {
                    requests += path
                    return input.getValue(path)
                }
            }).ok()
            assertContentEquals(input.getValue(name), client.state().ok().content.logoBytes("obi"))
            return requests
        }
        val original = files()
        assertContains(update(2, original), name)
        val onlyRecipe = original + ("chains.json" to original.getValue("chains.json") + 32.toByte())
        assertEquals(listOf("chains.json"), update(3, onlyRecipe))
        val changed = onlyRecipe + (name to png(8))
        assertEquals(listOf(name), update(4, changed))
        store.bytes!!.files.getValue(name)[0] = 0
        assertContains(update(5, changed), name)
    }
}
