package cz.cartkit.shared.flyer

import cz.cartkit.shared.crypto.sha256 as digest256
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer

object BcRecipeCrypto : RecipeCrypto {
    override fun sha256(bytes: ByteArray): ByteArray = digest256(bytes)

    override fun verifyEd25519(pub32: ByteArray, msg: ByteArray, sig64: ByteArray): Boolean {
        if (pub32.size != PUBLIC_KEY_BYTES || sig64.size != SIGNATURE_BYTES) return false
        return try {
            val signer = Ed25519Signer()
            signer.init(false, Ed25519PublicKeyParameters(pub32, 0))
            signer.update(msg, 0, msg.size)
            signer.verifySignature(sig64)
        } catch (_: IllegalArgumentException) { false }
    }
}

/** Výchozí továrna pro JVM i Android. Společný konstruktor přijímá krypto port explicitně. */
fun Interpreter(recipe: Recipe, port: HttpPort, today: String, parameters: Map<String, String> = emptyMap()): Interpreter =
    Interpreter(recipe, port, today, BcRecipeCrypto, parameters)
