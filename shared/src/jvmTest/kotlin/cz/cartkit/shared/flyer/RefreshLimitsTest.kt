package cz.cartkit.shared.flyer

import kotlinx.coroutines.runBlocking
import kotlin.test.*

class RefreshLimitsTest {
    @Test fun failedTransferReservesOnlyRemainingBytes() = runBlocking {
        val caps = mutableListOf<Int>()
        val refresh = RefreshBudget()
        refresh.receive(REFRESH_BYTES - 77)
        val requests = Requests(HttpPort { _, _, cap -> caps += cap; error("partial response") }, UrlPolicy("globus"), refresh)
        assertEquals(FailureKind.NETWORK, assertFailsWith<RecipeError> { requests.fetch(host, false) }.kind)
        assertEquals(FailureKind.BUDGET, assertFailsWith<RecipeError> { requests.fetch(host, false) }.kind)
        assertEquals(listOf(77), caps)
    }

    @Test fun streamLimitFromRemainingBudgetIsReportedAsBudget() = runBlocking {
        val refresh = RefreshBudget()
        refresh.receive(REFRESH_BYTES - 1)
        val requests = Requests(HttpPort { _, _, cap ->
            assertEquals(1, cap)
            throw RecipeError("limit streamu", FailureKind.LIMIT)
        }, UrlPolicy("globus"), refresh)
        assertEquals(FailureKind.BUDGET, assertFailsWith<RecipeError> { requests.fetch(host, false) }.kind)
    }

    @Test fun collidingRowHashesStillYieldTwoFlyers() = runBlocking {
        assertEquals("Aa".hashCode(), "BB".hashCode())
        val ids = listOf("Aa", "BB").iterator()
        val source = Interpreter(bundledRecipe("globus"), HttpPort { _, _, _ ->
            val row = """{"actionOfferId":"${ids.next()}","actionOfferName":"A","validFrom":"$day","validTo":"$day"}"""
            ok("""{"totalCount":2,"actionOffersDocuments":[$row]}""")
        }, day)
        assertEquals(listOf("Aa", "BB"), source.listCurrent().map { it.id })
    }

    @Test fun reorderedNestedObjectKeysRemainOneBatch() = runBlocking {
        val nested = listOf("""{"a":1,"b":2}""", """{"b":2,"a":1}""").iterator()
        val source = Interpreter(bundledRecipe("globus"), HttpPort { _, _, _ ->
            val row = """{"actionOfferId":"id","actionOfferName":"A","validFrom":"$day","validTo":"$day","extra":[${nested.next()}]}"""
            ok("""{"totalCount":2,"actionOffersDocuments":[$row]}""")
        }, day)
        assertEquals(FailureKind.DATA, assertFailsWith<RecipeError> { source.listCurrent() }.kind)
    }

    @Test fun reorderedBatchIsRepeated() = runBlocking {
        var calls = 0
        val source = Interpreter(bundledRecipe("globus"), HttpPort { _, _, _ ->
            val ids = if (++calls == 1) listOf(1, 2) else listOf(2, 1)
            val rows = ids.joinToString { """{"actionOfferId":"$it","actionOfferName":"A","validFrom":"$day","validTo":"$day"}""" }
            ok("""{"totalCount":4,"actionOffersDocuments":[$rows]}""")
        }, day)
        assertEquals(FailureKind.DATA, assertFailsWith<RecipeError> { source.listCurrent() }.kind)
    }

    @Test fun missingChainProducesTypedFailure() = runBlocking {
        val facade = FlyerFacade("absent", { error("missing chain") }) { error("unreachable") }
        assertEquals(FailureKind.VALIDATION, assertIs<FlyerResult.Failure>(facade.listCurrent()).kind)
    }

    @Test fun pageCountAndPageNumbersAreBounded() = runBlocking {
        val page = """{"op":"emit","number":"{row}","images":{"full":"$host/image"}}"""
        val each = """$getJson,{"op":"each","path":"doc","as":"row"}"""
        for ((rows, expected) in listOf(List(257) { it + 1 } to FailureKind.LIMIT, listOf(1000000000) to FailureKind.DATA)) {
            val source = Interpreter(program(pages = "$each,$page"), HttpPort { _, _, _ -> ok(rows.toString()) }, day)
            assertEquals(expected, assertFailsWith<RecipeError> { source.pages(meta) }.kind)
        }
        val invalidItem = program(items = """{"op":"emit","name":"A","page":"1000000000"}""")
        assertEquals(FailureKind.DATA, assertFailsWith<RecipeError> { Interpreter(invalidItem, FakeHttpPort(), day).items(meta) }.kind)
    }
}
