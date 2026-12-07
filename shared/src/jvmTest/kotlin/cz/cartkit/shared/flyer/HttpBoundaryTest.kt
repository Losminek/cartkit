package cz.cartkit.shared.flyer

import kotlinx.coroutines.runBlocking
import kotlin.test.*

class HttpBoundaryTest {
    private val host = "https://www.globus.cz"
    private fun source(url: String, port: HttpPort) = Interpreter(Recipe.load(binding(
        """{"op":"get","url":"$url","format":"json"},$emitMeta""")), port, "2026-12-04")

    @Test fun disallowedDestinationNeverReachesPort() = runBlocking {
        for (url in listOf("https://example.org/a", "http://www.globus.cz/a",
            "https://www.globus.cz.example.org/a", "https://www.globus.cz@example.org/a", "$host/%zz")) {
            val port = FakeHttpPort()
            assertEquals(FailureKind.VALIDATION, assertFailsWith<RecipeError> { source(url, port).listCurrent() }.kind)
            assertTrue(port.visited.isEmpty())
        }
    }

    @Test fun everyRedirectIsChecked() = runBlocking {
        for (bad in listOf("https://example.org/a", "//example.org/a", "http://www.globus.cz/a")) {
            val port = FakeHttpPort(replies = mapOf("$host/a" to HttpResult(302, location = bad)))
            assertEquals(FailureKind.VALIDATION, assertFailsWith<RecipeError> { source("$host/a", port).listCurrent() }.kind)
            assertEquals(listOf("$host/a"), port.visited)
        }
    }

    @Test fun atMostThreeRedirects() = runBlocking {
        val hops = (0..3).associate { "$host/$it" to HttpResult(307, location = "/" + (it + 1)) }
        val good = FakeHttpPort(replies = hops + ("$host/3" to ok("{}")))
        assertEquals(1, source("$host/0", good).listCurrent().size)
        val bad = FakeHttpPort(replies = hops)
        assertEquals(FailureKind.LIMIT, assertFailsWith<RecipeError> { source("$host/0", bad).listCurrent() }.kind)
        assertEquals((0..3).map { "$host/$it" }, bad.visited)
    }

    @Test fun resolvesRelativeRedirectWithoutLosingQuery() = runBlocking {
        val port = FakeHttpPort(replies = mapOf(
            "$host/a/start" to HttpResult(302, location = "../v2/end?q=A%2FB"),
            "$host/v2/end?q=A%2FB" to ok("{}")))
        assertEquals(1, source("$host/a/start", port).listCurrent().size)
        assertEquals(listOf("$host/a/start", "$host/v2/end?q=A%2FB"), port.visited)
    }

    @Test fun oversizedResponseAndDeepSourceJson() = runBlocking {
        for (response in listOf(HttpResult(200, ByteArray(RESPONSE_BYTES + 1)), ok("[".repeat(65) + "]".repeat(65)))) {
            val port = FakeHttpPort(replies = mapOf(host to response))
            assertEquals(FailureKind.LIMIT, assertFailsWith<RecipeError> { source(host, port).listCurrent() }.kind)
        }
    }

    @Test fun missingRequiredResponseIsAnError() = runBlocking {
        val error = assertFailsWith<RecipeError> { source(host, FakeHttpPort()).listCurrent() }
        assertEquals(FailureKind.HTTP_STATUS, error.kind)
        assertEquals(404, error.status)
    }
}
