package cz.cartkit.app.cards

import cz.cartkit.shared.chain.LogoConnectionFailure
import cz.cartkit.shared.chain.LogoTransport
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

internal class IsolatedLogoTransport : LogoTransport {
    private val attempts = AtomicInteger()
    val calls: Int get() = attempts.get()

    override suspend fun get(url: String, consume: (Int, String?, InputStream) -> Unit) {
        attempts.incrementAndGet()
        throw LogoConnectionFailure(contacted = false, cause = IOException("Isolated storage"))
    }
}
