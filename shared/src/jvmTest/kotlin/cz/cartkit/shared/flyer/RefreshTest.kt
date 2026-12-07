package cz.cartkit.shared.flyer

import kotlinx.coroutines.*
import kotlin.test.*

internal const val day = "2026-12-04"
internal const val host = "https://www.globus.cz"
internal val meta = FlyerMeta("main", "Hlavní", day, day, "4005")

internal fun program(list: String = "", pages: String = "", items: String = "") = Recipe.load(
    """{"schemaVersion":1,"chain":"globus","vars":["row","saved"],"params":{},
       "list":[$list],"pages":[$pages],"items":[$items]}""".encodeToByteArray()
)
internal val getJson = """{"op":"get","url":"$host","format":"json"}"""
internal val getText = """{"op":"get","url":"$host","format":"text"}"""
internal fun errorKind(kind: FailureKind, action: () -> Unit) =
    assertEquals(kind, assertFailsWith<RecipeError>(block = action).kind)

class RefreshTest {
    @Test fun groupedProductsFetchedOncePerRefresh() = runBlocking {
        val port = FakeHttpPort(replies = (0..1).associate {
            "$host/api/v1/gsoa/actionOffers/houses/4005/actionProducts?page=$it&pageSize=100" to
                HttpResult(200, synthetic("globus-products-$it.json"))
        })
        fun refresh() = Interpreter(bundledRecipe("globus"), port, day)
        val source = refresh()
        val a = async { source.items(meta).map { it.name } }
        val b = async { source.items(meta.copy(id = "other")).map { it.name } }
        assertEquals(listOf("A", "B"), a.await())
        assertEquals(listOf("C"), b.await())
        assertTrue(source.items(meta.copy(id = "main-2")).isEmpty())
        assertEquals(2, port.visited.size)
        refresh().items(meta)
        assertEquals(4, port.visited.size)
    }

    private fun products(invalid: Int): Interpreter {
        val links = (1..10).joinToString(",") {
            """{"id":"$it","displayType":"product","left":-5,"top":80,"width":120,"height":40}"""
        }
        // First bad row has no matching product. Remaining bad rows have an invalid price.
        val entries = (1..10).filter { invalid == 0 || it != 1 }.joinToString(",") {
            val price = if (it <= invalid) "vadná" else "10"
            """"$it":{"title":"Produkt","price":"$price"}"""
        }
        val body = ok("""{"flyer":{"pages":[{"number":1,"links":[$links]}],"products":{$entries}}}""")
        return Interpreter(bundledRecipe("lidl"), HttpPort { _, _, _ -> body }, day)
    }

    private val lidl = meta.copy(detail = "https://endpoints.leaflets.schwarz/flyer")

    @Test fun oneMissingProductIsDiagnosed() = runBlocking {
        val source = products(1)
        assertEquals(9, source.items(lidl).size)
        assertEquals(1, source.diagnostics.invalidItems)
        assertEquals(8, products(2).items(lidl).size)
    }

    @Test fun threeBadProductsFailFlyer() = runBlocking {
        val source = products(3)
        assertEquals(FailureKind.DATA, assertFailsWith<RecipeError> { source.items(lidl) }.kind)
        assertEquals(3, source.diagnostics.invalidItems)
    }

    @Test fun rectClipsToPage() = runBlocking {
        val area = products(0).items(lidl).first().area!!
        assertEquals(0.0, area.left)
        assertEquals(0.8, area.top)
        assertEquals(1.0, area.width)
        assertEquals(0.2, area.height, 1e-12)
    }

    @Test fun repeatedBatchRejectedBeforeDuplicatesEscape() = runBlocking {
        val batch = ok("""{"totalCount":3,"actionOffersDocuments":[{"actionOfferId":"1",
            "actionOfferName":"A","validFrom":"$day","validTo":"$day"}]}""")
        var count = 0
        val source = Interpreter(bundledRecipe("globus"), HttpPort { _, _, _ -> count++; batch }, day)
        assertEquals(FailureKind.DATA, assertFailsWith<RecipeError> { source.listCurrent() }.kind)
        assertEquals(2, count)
    }

    @Test fun rowAndBatchCeilings() = runBlocking {
        for ((total, expectedCalls) in listOf(8193 to 1, 129 to 16)) {
            var calls = 0
            val port = HttpPort { _, _, _ ->
                calls++
                ok("""{"totalCount":$total,"actionOffersDocuments":[{"actionOfferId":"$calls",
                    "actionOfferName":"A","validFrom":"$day","validTo":"$day"}]}""")
            }
            val source = Interpreter(bundledRecipe("globus"), port, day)
            assertEquals(FailureKind.BUDGET, assertFailsWith<RecipeError> { source.listCurrent() }.kind)
            assertEquals(expectedCalls, calls)
        }
    }

    @Test fun productPaginationStillHasItsOwnBatchCeiling() = runBlocking {
        var calls = 0
        val source = Interpreter(bundledRecipe("globus"), HttpPort { _, _, _ ->
            calls++
            ok("""{"totalCount":129,"actionProducts":[{"actionOfferId":"main","name":"Produkt $calls"}]}""")
        }, day)
        assertEquals(FailureKind.BUDGET, assertFailsWith<RecipeError> { source.items(meta) }.kind)
        assertEquals(128, calls)
    }

    @Test fun listKeepsFirst32InSourceOrder() = runBlocking {
        val steps = """$getJson,{"op":"each","path":"doc","as":"row"},""" + emitMeta.replace("\"1\"", "\"{row}\"")
        val source = Interpreter(program(list = steps),
            HttpPort { _, _, _ -> ok((1..8192).joinToString(",", "[", "]")) }, day)
        assertEquals((1..32).map(Int::toString), source.listCurrent().map { it.id })
        assertEquals(8160, source.diagnostics.omittedFlyers)
        assertEquals((1..32).map(Int::toString), source.listCurrent().map { it.id })
    }

    private val page = """{"op":"emit","number":"1","images":{"full":"$host/page"}}"""

    @Test fun sharedRequestCeiling() = runBlocking {
        var calls = 0
        val source = Interpreter(program(list = "$getText,$emitMeta", pages = "$getText,$page"),
            HttpPort { _, _, _ -> calls++; ok("") }, day)
        source.listCurrent()
        repeat(199) { source.pages(meta) }
        assertEquals(FailureKind.BUDGET, assertFailsWith<RecipeError> { source.pages(meta) }.kind)
        assertEquals(200, calls)
    }

    @Test fun sharedByteCeiling() = runBlocking {
        val response = HttpResult(200, ByteArray(RESPONSE_BYTES) { 32 })
        var calls = 0
        val source = Interpreter(program(list = "$getText,$emitMeta", pages = "$getText,$page"),
            HttpPort { _, _, _ -> calls++; response }, day)
        source.listCurrent()
        repeat(31) { source.pages(meta) }
        assertEquals(FailureKind.BUDGET, assertFailsWith<RecipeError> { source.pages(meta) }.kind)
        assertEquals(FailureKind.BUDGET, assertFailsWith<RecipeError> { source.pages(meta) }.kind)
        assertEquals(32, calls)
    }

    @Test fun captureWindowBudget() = runBlocking {
        val capture = """{"op":"capture","after":"mark","as":"saved","pattern":"[^<]+"}"""
        val steps = (listOf(getText) + List(40) { capture } + emitMeta).joinToString(",")
        val body = ok("markx<".repeat(40).padEnd(RESPONSE_BYTES, ' '))
        val source = Interpreter(program(list = steps), HttpPort { _, _, _ -> body }, day)
        assertEquals(FailureKind.BUDGET, assertFailsWith<RecipeError> { source.listCurrent() }.kind)
    }

    @Test fun cancelledStepStopsLocalIteration() = runBlocking {
        var emitted = 0
        val program = program(list = """{"op":"range","value":"3"},$emitMeta""")
        val job = async {
            val context = currentCoroutineContext()
            val urls = UrlPolicy("globus")
            val requests = Requests(FakeHttpPort(), urls, RefreshBudget())
            Run(program.programs.getValue("list"), requests, urls, false, BcRecipeCrypto, day, null, null) { _, _, _ ->
                emitted++
                context.cancel()
            }.step(0, emptyMap())
        }
        assertFailsWith<CancellationException> { job.await() }
        assertEquals(1, emitted)
    }

    @Test fun interruptedIndexIsRebuiltFromFirstBatch() = runBlocking {
        var fail = true
        val visited = mutableListOf<String>()
        val source = Interpreter(bundledRecipe("globus"), HttpPort { url, _, _ ->
            visited += url
            val first = "page=0" in url
            if (fail && !first) HttpResult(503)
            else ok("""{"totalCount":2,"actionProducts":[{"actionOfferId":"main","name":"$first"}]}""")
        }, day)
        assertEquals(FailureKind.HTTP_STATUS, assertFailsWith<RecipeError> { source.items(meta) }.kind)
        fail = false
        assertEquals(listOf("true", "false"), source.items(meta).map { it.name })
        assertEquals(4, visited.size)
        assertEquals(visited.take(2), visited.drop(2))
    }

    @Test fun cancellationStopsFurtherRequests() = runBlocking {
        var calls = 0
        val port = HttpPort { _, _, _ ->
            calls++
            currentCoroutineContext().cancel()
            ok("{}")
        }
        val facade = FlyerFacade("globus", { host }) {
            Interpreter(program(list = "$getJson,$getJson,$emitMeta"), port, day)
        }
        val job = async { facade.listCurrent() }
        assertFailsWith<CancellationException> { job.await() }
        assertEquals(1, calls)
    }
}
