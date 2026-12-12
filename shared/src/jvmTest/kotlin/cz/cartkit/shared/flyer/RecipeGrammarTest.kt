package cz.cartkit.shared.flyer

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import kotlin.test.*

class RecipeGrammarTest {
    private val find = """{"op":"find","path":"doc","field":"type","equals":"leaflet","as":"row"}"""
    private val parse = """{"op":"parse","path":"doc.content","as":"saved"}"""
    private val capture = """{"op":"capture","after":"const data = ","pattern":"json","as":"saved"}"""
    private val each = """{"op":"each","path":"doc","as":"row"}"""
    private val named = emitMeta.replace("Leták", "{row.name}")
    private val optionalGet = """{"op":"get","url":"$host/{row|query}","format":"json","optional":404}"""

    private fun source(steps: String, body: String) = Interpreter(program(list = steps),
        HttpPort { url, _, _ -> assertEquals(host, url); ok(body) }, day)

    @Test fun coverChecksStaticAndResolvedUrlsWithoutLosingAValidFlyer() = runBlocking {
        fun emit(cover: String) = emitMeta.dropLast(1) + ""","cover":"$cover"}"""
        for (invalid in listOf("https://example.org/art", "http://example.org/art", "$host/%zz")) {
            assertFailsWith<RecipeError> { program(list = emit(invalid)) }
            val runtime = source("$getJson," + emit("{doc.cover}"), """{"cover":"$invalid"}""")
            assertNull(runtime.listCurrent().single().cover)
            assertEquals(0, runtime.diagnostics.omittedFlyers)
        }
        val alternatives = emitMeta.dropLast(1) + ""","cover":["{doc.small}","{doc.other}"]}"""
        val fallback = source("$getJson,$alternatives", """{"small":"https://example.org/bad","other":"$host/art"}""")
        assertEquals("$host/art", fallback.listCurrent().single().cover)
        assertEquals("$host/art", source("$getJson," + emit("{doc.cover}"), """{"cover":"$host/art"}""")
            .listCurrent().single().cover)
    }

    @Test fun findPreservesOrderSkipsMatchedChildrenAndIsolatesRows() = runBlocking {
        val body = """{"first":[{"type":"leaflet","name":"B","child":{"type":"leaflet","name":"nested"}},
            {"type":"leaflet"}],"last":{"x":{"type":"leaflet","name":"A"}}}"""
        val runtime = source("$getJson,$find,$named", body)
        assertEquals(listOf("B", "A"), runtime.listCurrent().map { it.name })
        assertEquals(1, runtime.diagnostics.omittedFlyers)
    }

    @Test fun findChecksRootMatchCountDepthAndVisitedNodes() = runBlocking {
        suspend fun failure(body: String, kind: FailureKind, step: String = find) {
            assertEquals(kind, assertFailsWith<RecipeError> { source("$getJson,$step,$emitMeta", body).listCurrent() }.kind)
        }
        failure("{}", FailureKind.DATA, find.replace("\"doc\"", "\"doc.absent\""))
        failure(List(MAX_ROWS + 1) { """{"type":"leaflet"}""" }.toString(), FailureKind.LIMIT)
        failure("[".repeat(RESPONSE_DEPTH + 1) + "]".repeat(RESPONSE_DEPTH + 1), FailureKind.LIMIT)
        failure(List(MAX_WORK + 1) { 0 }.toString(), FailureKind.BUDGET)
    }

    @Test fun embeddedJsonAndInlineLiteralUseTheResponseBounds() = runBlocking {
        val inner = buildJsonObject { put("name", "a".repeat(MAX_RENDER + 1)); put("other", "ok") }
        val outer = buildJsonObject { put("content", inner.toString()) }
        val steps = "$getJson,$parse," + emitMeta.replace("Leták", "{saved.other}")
        assertEquals("ok", source(steps, outer.toString()).listCurrent().single().name)

        val deep = "[".repeat(RESPONSE_DEPTH + 1) + "]".repeat(RESPONSE_DEPTH + 1)
        val many = "[" + "0,".repeat(MAX_JSON_TOKENS) + "0]"
        for ((json, kind) in listOf(deep to FailureKind.LIMIT, many to FailureKind.LIMIT,
            "[\"x\u0001y\"]" to FailureKind.DATA, "[invalid]" to FailureKind.DATA, "[1" to FailureKind.DATA, "[1e]" to FailureKind.DATA)) {
            val doc = buildJsonObject { put("content", json) }
            val parsing = source("$getJson,$parse,$emitMeta", doc.toString())
            assertEquals(kind, assertFailsWith<RecipeError> { parsing.listCurrent() }.kind)
            val inline = source("$getText,$capture,$emitMeta", "const data = " + json)
            assertEquals(kind, assertFailsWith<RecipeError> { inline.listCurrent() }.kind)
        }
    }

    @Test fun captureReadsOneLiteralAndResumesAfterIt() = runBlocking {
        val value = "]};\"</script>\\"
        val json = buildJsonArray { add(buildJsonObject { put("name", value) }) }
        val html = "<script>const data = \n$json; const data = {\"name\":\"next\"};</script>"
        val steps = "$getText,$capture," + """{"op":"set","as":"row","value":"{saved.0.name}"},""" +
            "$capture," + emitMeta.replace("Leták", "{row}/{saved.name}")
        assertEquals("$value/next", source(steps, html).listCurrent().single().name)
        val stepsOnce = "$getText,$capture,$emitMeta"
        for (bad in listOf("var data = []", "const data = true", "const data =  ", "const data = [}")) {
            assertEquals(FailureKind.DATA, assertFailsWith<RecipeError> { source(stepsOnce, bad).listCurrent() }.kind)
        }
        val oversized = "const data = [\"" + "x".repeat(RESPONSE_BYTES) + "\"]"
        assertEquals(FailureKind.LIMIT, assertFailsWith<RecipeError> { source(stepsOnce, oversized).listCurrent() }.kind)
    }

    @Test fun parseAndCaptureSpendTheSharedScanBudget() = runBlocking {
        // Každý průchod range čte tentýž dokument. Záchyt na začátku má levný výsledek,
        // ale rezervuje celé okno. parse účtuje celou hodnotu cesty i mimo MAX_RENDER.
        val chars = SCAN_CHARS / 64
        val repeat = """{"op":"range","value":"65"}"""
        val html = "const data = []".padEnd(chars)
        val nested = buildJsonObject { put("content", "{}".padEnd(chars)) }
        for (runtime in listOf(
            source("$getText,$repeat,$capture,$emitMeta", html),
            source("$getJson,$repeat,$parse,$emitMeta", nested.toString())
        )) {
            assertEquals(FailureKind.BUDGET, assertFailsWith<RecipeError> { runtime.listCurrent() }.kind)
        }
    }

    @Test fun repeatedInlineAndParsedValuesChargeOnePhase() = runBlocking {
        val html = """const data = {"nested":"{}"}""".padEnd(SCAN_CHARS / 64 - 1)
        val inner = parse.replace("doc.content", "saved.nested")
        val steps = """$getText,{"op":"range","value":"64"},$capture,$inner,$emitMeta"""
        assertEquals(FailureKind.BUDGET, assertFailsWith<RecipeError> { source(steps, html).listCurrent() }.kind)
    }

    @Test fun labelledDateRangeRequiresOneCompleteShortInterval() {
        assertEquals("2026-12-02" to "2026-12-08", dateRange("Velký leták od 2. 12. do 8. 12. 2026", day))
        assertEquals("2026-12-02" to "2026-12-15", dateRange("od 2. 12. do 15. 12.", day))
        assertEquals("2026-12-29" to "2027-01-04", dateRange("od 29. 12. do 4. 1.", "2027-01-02"))
        for (text in listOf("Leták 2 od 2. 12. do 8. 12.", "Leták ٢ od 2. 12. do 8. 12.", "od 2. 12. do 8. 12. od 9. 12. do 15. 12.",
            "od 2. 12.", "od 1. 1. do 4. 3. 2026", "x".repeat(MAX_DATE_TEXT) + " od 2. 12. do 8. 12.")) {
            errorKind(FailureKind.DATA) { dateRange(text, day) }
        }
    }

    @Test fun prefixFallbackAndSlugUseRawPath() = runBlocking {
        val select = """{"op":"set","as":"saved","value":["{row.first}","{row.second}"]}"""
        val filter = """{"op":"where","value":"{saved}","prefix":["/akcni-letaky/","/letaky-billa"]}"""
        val steps = "$getJson,$each,$select,$filter," + emitMeta.replace("Leták", "{saved|slug}")
        val body = """[{"first":"","second":"/akcni-letaky/velky-letak?x=1"},
            {"second":"/letaky-billa?tab=x/y"},{"first":"/akcni-letaky/z","second":"/letaky-billa"},
            {"first":"/akcni-letaky%2Fz"},{"first":"/x/akcni-letaky/y"},{"first":"/akcni-letaky/a/"},{"first":"/Akcni-letaky/z"},{"first":"/gusto"}]"""
        val runtime = source(steps, body)
        assertEquals(listOf("velky-letak", "letaky-billa", "z"), runtime.listCurrent().map { it.name })
        assertEquals(1, runtime.diagnostics.omittedFlyers)
        val single = """{"op":"set","as":"saved","value":["{doc.missing}"]}"""
        assertEquals(FailureKind.DATA, assertFailsWith<RecipeError> {
            source("$getJson,$single,$emitMeta", "{}").listCurrent()
        }.kind)
    }

    @Test fun urlModesValidateTheWholePathBeforeRemovingSegments() {
        val urls = UrlPolicy("billa")
        val publication = "https://view.publitas.com/shop/a"
        fun render(raw: String, mode: String) = mapOf("saved" to JsonPrimitive(raw)).render("{saved|$mode}", urls)
        assertEquals(publication, render("$publication/page/19", "pageBase"))
        assertEquals(publication, render("$publication/", "pageBase"))
        errorKind(FailureKind.VALIDATION) { render("https://view.publitas.com/page/1", "pageBase") }
        for (bad in listOf("/a/../end", "//a/end", "/a//end", "/a/%2e/end", "/a/<x>")) {
            errorKind(FailureKind.DATA) { render(bad, "slug") }
            errorKind(FailureKind.VALIDATION) { render("https://view.publitas.com$bad/page/1", "pageBase") }
        }
        errorKind(FailureKind.VALIDATION) { render("https://example.org/a/page/1", "pageBase") }
    }

    @Test fun optional404SkipsExactlyOneRowAndOtherFailuresAbort() = runBlocking {
        val requiredGet = optionalGet.replace(",\"optional\":404", "")
        for ((get, status) in listOf(optionalGet to 404, optionalGet to 403, optionalGet to 429,
            optionalGet to 503, optionalGet to 0, requiredGet to 404)) {
            val seen = mutableListOf<String>()
            val port = HttpPort { url, _, _ ->
                seen += url
                when (url) {
                    host -> ok("""["a","b"]""")
                    "$host/a" -> if (status == 0) throw IllegalStateException("offline") else HttpResult(status)
                    "$host/b" -> ok("{}")
                    else -> fail("Neznámá URL")
                }
            }
            val runtime = Interpreter(program(list = "$getJson,$each,$get,$emitMeta"), port, day)
            if (get == optionalGet && status == 404) {
                assertEquals(1, runtime.listCurrent().size)
                assertEquals(1, runtime.diagnostics.omittedFlyers)
                assertEquals(listOf(host, "$host/a", "$host/b"), seen)
            } else {
                val failure = assertFailsWith<RecipeError> { runtime.listCurrent() }
                assertEquals(if (status == 0) FailureKind.NETWORK else FailureKind.HTTP_STATUS, failure.kind)
                if (status != 0) assertEquals(status, failure.status)
                assertEquals(listOf(host, "$host/a"), seen)
            }
        }
    }

    @Test fun missingPublicationsFailAndChallengeStopsAtFirstRow() = runBlocking {
        for (challenge in listOf(false, true)) {
            val seen = mutableListOf<String>()
            val port = HttpPort { url, _, _ ->
                seen += url
                when (url) {
                    host -> ok("""["a","b"]""")
                    "$host/a", "$host/b" -> HttpResult(404,
                        (if (challenge) "<title>Just a moment</title>" else "").encodeToByteArray())
                    else -> fail("Neznámá URL")
                }
            }
            val runtime = Interpreter(program(list = "$getJson,$each,$optionalGet,$emitMeta"), port, day)
            val error = assertFailsWith<RecipeError> { runtime.listCurrent() }
            assertEquals(FailureKind.HTTP_STATUS, error.kind)
            assertEquals(404, error.status)
            assertTrue(error.contacted)
            assertEquals(if (challenge) 2 else 3, seen.size)
            assertEquals(if (challenge) 0 else 2, error.diagnostics.omittedFlyers)
        }
    }

    @Test fun optionalDiscoveryAtSameUrlPreservesDistinctRowInputs() = runBlocking {
        val template = """{"schemaVersion":1,"vars":["row","marker"],"list":[
            {"op":"emit","id":"{row}","name":"{row}","from":"$day","to":"$day"}],"pages":[],"items":[]}"""
        val binding = """{"schemaVersion":1,"chain":"globus","template":"test","params":{},"discover":[
            $getJson,{"op":"each","path":"doc.rows","as":"row"},{"op":"each","path":"doc.once","as":"marker"},
            {"op":"get","url":"$host/detail","format":"json","optional":404}]}"""
        val port = M3cPort(mapOf(host to ok("""{"rows":["a","b","a"],"once":[1]}"""), "$host/detail" to ok("{}")))
        val recipe = Recipe.load(binding.encodeToByteArray(), mapOf("test" to template.encodeToByteArray()))
        assertEquals(listOf("a", "b"), Interpreter(recipe, port, day).listCurrent().map { it.id })
        assertEquals(listOf(host, "$host/detail", "$host/detail"), port.visited)
    }

    @Test fun listRequestLimitIsAnOptionalBoundedInteger() = runBlocking {
        fun recipe(limit: String?): Recipe {
            val field = limit?.let { "\"listRequests\":$it," }.orEmpty()
            val steps = """$getJson,$each,$getText,$emitMeta"""
            return Recipe.load("""{"schemaVersion":1,${field}"chain":"globus","params":{},"vars":["row"],
                "list":[$steps],"pages":[],"items":[]}""".encodeToByteArray())
        }
        for (invalid in listOf("0", "-1", "17", "1.5", "\"6\"", "null", "true", "[]"))
            errorKind(FailureKind.VALIDATION) { recipe(invalid) }
        for ((field, expected) in listOf(null to 16, "16" to 16, "1" to 1)) {
            var calls = 0
            val port = HttpPort { url, _, _ ->
                assertEquals(host, url)
                if (++calls == 1) ok((1..16).toList().toString()) else ok("detail")
            }
            val source = Interpreter(recipe(field), port, day)
            assertEquals(FailureKind.BUDGET, assertFailsWith<RecipeError> { source.listCurrent() }.kind)
            assertEquals(expected, calls)
        }
    }

    @Test fun loadRejectsUnknownValuesAndMisplacedFields() {
        for (invalid in listOf(
            find.replace("\"type\"", "\"a.b\""), find.replace("\"leaflet\"", "\"{row}\""),
            parse.replace("doc.content", "{doc.content}"), capture.replace("\"as\"", "\"path\":\"row\",\"as\""),
            capture.replace("\"as\"", "\"tag\":\"div\",\"as\""), capture.replace("\"json\"", "\"other\""),
            """{"op":"set","as":"row","value":["a","b","c"]}""",
            """{"op":"where","value":"x","prefix":"{row}"}""",
            """{"op":"where","value":"x","prefix":""}""", """{"op":"where","value":"x","prefix":"x","equals":"x"}""",
            """{"op":"set","value":"{doc|other}","as":"row"}""", """{"op":"parse","as":"row","path":"doc","pattern":"json"}""",
            optionalGet, "$each,$optionalGet", "$getJson,$optionalGet", "$getJson,$find," + optionalGet.replace("404", "403")
        )) errorKind(FailureKind.VALIDATION) { program(list = "$invalid,$emitMeta") }
        fun get(url: String) = """{"op":"get","url":"$url","format":"json"}"""
        for (url in listOf("$host/{row|slug}", "$host/a?x={row|slug}", "$host/a?u={row|pageBase}", "{row|pageBase}.x")) {
            errorKind(FailureKind.VALIDATION) { program(list = get(url) + ",$emitMeta") }
        }
        program(list = get("{row|pageBase}/data.json") + ",$emitMeta")
        val prefix = "$getJson,$find,$optionalGet"
        errorKind(FailureKind.VALIDATION) { program(items = """$prefix,{"op":"emit","name":"x"}""") }
        errorKind(FailureKind.VALIDATION) {
            program(pages = """$prefix,{"op":"emit","number":"1","images":{"1":"$host/p"}}""")
        }
        program(list = "$prefix,$emitMeta")
    }
}
