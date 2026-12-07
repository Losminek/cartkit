// Test doubles used by the exported JVM suite. Real retailer responses stay outside the export.
package cz.cartkit.shared.flyer

import kotlin.test.assertEquals

internal fun synthetic(path: String): ByteArray =
    requireNotNull(FakeHttpPort::class.java.getResourceAsStream("/flyer/synthetic/$path")).use { it.readBytes() }

internal fun ok(text: String) = HttpResult(200, text.encodeToByteArray())

internal class FakeHttpPort(private val replies: Map<String, HttpResult> = emptyMap()) : HttpPort {
    val visited = mutableListOf<String>()
    override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): HttpResult {
        assertEquals(RESPONSE_BYTES, maxBytes)
        assertEquals("Mozilla/5.0", headers["User-Agent"])
        visited += url
        return replies[url] ?: HttpResult(404)
    }
}

internal class M3cPort(private val routes: Map<String, HttpResult>) : HttpPort {
    val visited = mutableListOf<String>()
    override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): HttpResult {
        assertEquals(mapOf("User-Agent" to cz.cartkit.shared.net.HTTP_USER_AGENT), headers)
        visited += url
        return routes.getValue(url)
    }
}
