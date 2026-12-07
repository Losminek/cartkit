package cz.cartkit.shared.crypto

import java.io.InputStream
import java.security.MessageDigest

internal fun sha256(bytes: ByteArray): ByteArray = sha256(bytes.inputStream())

internal fun sha256(input: InputStream): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(8192)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) return digest.digest()
        digest.update(buffer, 0, count)
    }
}
