package cz.cartkit.shared.flyer

import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class FacadeTest {
    private val url = "$host/letaky"

    @Test fun categoriesReachWebFallback() = runBlocking {
        data class Case(val kind: FailureKind, val steps: String, val reply: () -> HttpResult)
        val steps = "$getJson,$emitMeta"
        val cases = listOf(
            Case(FailureKind.NETWORK, steps) { throw IOException() },
            Case(FailureKind.HTTP_STATUS, steps) { HttpResult(503) },
            Case(FailureKind.LIMIT, steps) { HttpResult(200, ByteArray(RESPONSE_BYTES + 1)) },
            Case(FailureKind.VALIDATION, """{"op":"unknown"},$emitMeta""") { error("Port se neměl volat") },
            Case(FailureKind.DATA, steps) { ok("{") },
            Case(FailureKind.BUDGET, """$getJson,{"op":"each","path":"doc","as":"row"},$emitMeta""") {
                ok(List(8193) { 0 }.joinToString(",", "[", "]"))
            }
        )
        for (case in cases) {
            val facade = FlyerFacade("globus", { url }) {
                Interpreter(program(list = case.steps), HttpPort { _, _, _ -> case.reply() }, day)
            }
            val result = assertIs<FlyerResult.Failure>(facade.listCurrent())
            assertEquals(case.kind, result.kind)
            assertEquals(case.kind !in setOf(FailureKind.NETWORK, FailureKind.VALIDATION), result.contacted)
            assertEquals(if (case.kind == FailureKind.HTTP_STATUS) 503 else null, result.status)
            assertEquals("globus", result.chainId)
            assertEquals(url, result.webUrl)
        }
    }

    @Test fun priorResponseCountsWhenNextHopIsOffline() = runBlocking {
        var calls = 0
        val facade = FlyerFacade("globus", { url }) {
            Interpreter(program(list = "$getJson,$emitMeta"), HttpPort { _, _, _ ->
                if (++calls == 1) HttpResult(302, location = "/next")
                else throw RecipeError("offline", FailureKind.NETWORK, contacted = false)
            }, day)
        }
        val failure = assertIs<FlyerResult.Failure>(facade.listCurrent())
        assertEquals(2, calls)
        assertTrue(failure.contacted)
        assertEquals(FailureKind.NETWORK, failure.kind)
    }

    @Test fun challengeAndRetryAfterReachFacadeWithoutRetry() = runBlocking {
        for (response in listOf(ok("<html><title>Just a moment...</title></html>"),
            ok("<html>" + " ".repeat(8192) + "Please complete the CAPTCHA</html>"),
            HttpResult(429, retryAfter = "7200"), HttpResult(503, retryAfter = "0"))) {
            var calls = 0
            val facade = FlyerFacade("globus", { url }) {
                Interpreter(program(list = "$getText,$emitMeta"), HttpPort { _, _, _ -> calls++; response }, day)
            }
            val failure = assertIs<FlyerResult.Failure>(facade.listCurrent())
            assertEquals(FailureKind.HTTP_STATUS, failure.kind)
            assertTrue(failure.contacted)
            assertEquals(response.status, failure.status)
            assertEquals(response.retryAfter, failure.retryAfter)
            assertEquals(1, calls)
        }
    }

    @Test fun ordinaryHtmlCanContainCaptchaAttribute() = runBlocking {
        val facade = FlyerFacade("globus", { url }) {
            Interpreter(program(list = "$getText,$emitMeta"), HttpPort { _, _, _ ->
                ok("""<html><form data-captcha="optional"></form></html>""")
            }, day)
        }
        assertIs<FlyerResult.Success<*>>(facade.listCurrent())
    }

    @Test fun unexpectedPortFailureIsContained() = runBlocking {
        val facade = FlyerFacade("globus", { url }) {
            Interpreter(program(list = "$getJson,$emitMeta"), HttpPort { _, _, _ -> error("port") }, day)
        }
        val result = assertIs<FlyerResult.Failure>(facade.listCurrent())
        assertEquals(FailureKind.NETWORK, result.kind)
        assertEquals(url, result.webUrl)
    }

    @Test fun successExposesLinkAndDiagnostics() = runBlocking<Unit> {
        val facade = FlyerFacade("globus", { url }) {
            Interpreter(program(list = emitMeta), FakeHttpPort(), day)
        }
        val result = assertIs<FlyerResult.Success<*>>(facade.listCurrent())
        assertEquals(url, result.webUrl)
        assertEquals(FlyerDiagnostics(), result.diagnostics)
        assertEquals(1, (result.value as List<*>).size)
        assertIs<FlyerResult.Success<*>>(facade.pages(meta))
        assertIs<FlyerResult.Success<*>>(facade.items(meta))
    }
}
