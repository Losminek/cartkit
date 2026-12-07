package cz.cartkit.shared.flyer

data class TrustedRecipeKey(val keyId: String, val publicKeyHex: String)

/** Veřejné klíče Ed25519 z cartkit-recepty/keys (D15, D42). */
object RecipeKeys {
    val trusted = listOf(
        TrustedRecipeKey("6a7c61c9d75ed506", "6bd5d984a47b1f661498b76cc6feb1600581ba369e70bb5ebc6b8e2e5f67ff54"),
    )
    val revoked: Set<String> = emptySet()
}

fun RecipeCrypto.validateRecipeKeys(trusted: List<TrustedRecipeKey>, revoked: Set<String>): BundleResult<List<ByteArray>> =
    checked {
        need(trusted.size <= TRUSTED_KEYS, BundleError.CONFIGURATION)
        val seen = mutableSetOf<String>()
        trusted.map { entry ->
            need(digestPattern.matches(entry.publicKeyHex), BundleError.CONFIGURATION)
            val key = entry.publicKeyHex.hexToByteArray()
            need(key.any { it != 0.toByte() } && keyId(key) == entry.keyId &&
                seen.add(entry.keyId) && entry.keyId !in revoked, BundleError.CONFIGURATION)
            key
        }
    }
