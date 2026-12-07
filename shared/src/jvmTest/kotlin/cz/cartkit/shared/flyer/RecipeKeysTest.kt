package cz.cartkit.shared.flyer

import kotlin.test.*

class RecipeKeysTest {
    private fun entry() = TestSigner().let { TrustedRecipeKey(it.id, it.pub.toHexString()) }

    @Test fun invalidKeysFailClosed() {
        val key = generateSequence(::entry).first { it.publicKeyHex.any { c -> c in 'a'..'f' } }
        fun reject(keys: List<TrustedRecipeKey>, revoked: Set<String> = emptySet()) =
            BcRecipeCrypto.validateRecipeKeys(keys, revoked).refused(BundleError.CONFIGURATION)
        val zero = ByteArray(32)
        reject(listOf(TrustedRecipeKey(BcRecipeCrypto.keyId(zero), zero.toHexString())))
        for (hex in listOf(key.publicKeyHex.take(63), key.publicKeyHex + "00", key.publicKeyHex.uppercase())) {
            reject(listOf(key.copy(publicKeyHex = hex)))
        }
        reject(listOf(key.copy(keyId = "wrong")))
        reject(listOf(key, key))
        reject(listOf(key, entry().copy(keyId = key.keyId)))
        reject(List(5) { entry() })
        reject(listOf(key), setOf(key.keyId))
        assertContentEquals(key.publicKeyHex.hexToByteArray(),
            BcRecipeCrypto.validateRecipeKeys(listOf(key), emptySet()).ok().single())
    }

    @Test fun productionConfigurationAndApkAreValid() {
        val raw = "6bd5d984a47b1f661498b76cc6feb1600581ba369e70bb5ebc6b8e2e5f67ff54".hexToByteArray()
        val key = RecipeKeys.trusted.single { it.keyId == "6a7c61c9d75ed506" }
        assertEquals(java.security.MessageDigest.getInstance("SHA-256").digest(raw).toHexString(0, 8), key.keyId)
        assertContentEquals(raw, key.publicKeyHex.hexToByteArray())
        val validated = BcRecipeCrypto.validateRecipeKeys(RecipeKeys.trusted, RecipeKeys.revoked).ok()
        assertTrue(validated.any { it.contentEquals(raw) })
        val h = BundleHarness()
        val client = h.client(keys = emptyList(), storage = MemoryStore())
        assertEquals(RecipeOrigin.APK, client.state().ok().origin)
        client.activate(bundle(h.a)).refused(BundleError.CONFIGURATION)
    }
}
