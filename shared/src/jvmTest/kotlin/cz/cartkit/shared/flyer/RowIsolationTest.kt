package cz.cartkit.shared.flyer

import kotlinx.coroutines.runBlocking
import kotlin.test.*

class RowIsolationTest {
    private suspend fun checkRows(chain: String, meta: FlyerMeta, body: (Int) -> String) {
        for (invalid in listOf(1, 3)) {
            val source = Interpreter(bundledRecipe(chain), HttpPort { _, _, _ -> ok(body(invalid)) }, day)
            if (invalid == 1) assertEquals(9, source.items(meta).size)
            else assertEquals(FailureKind.DATA, assertFailsWith<RecipeError> { source.items(meta) }.kind)
            assertEquals(invalid, source.diagnostics.invalidItems)
        }
    }

    @Test fun globusUnassignedProducts() = runBlocking {
        checkRows("globus", meta) { bad ->
            val rows = List(10) { if (it < bad) "{}" else """{"actionOfferId":"main","name":"A"}""" }
            """{"totalCount":10,"actionProducts":[${rows.joinToString()}]}"""
        }
    }

    @Test fun publitasMissingProductsArray() = runBlocking {
        checkRows("rossmann", meta.copy(count = 1, detail = "https://view.publitas.com/x", token = "v")) { bad ->
            List(10) { if (it < bad) """{"type":"product"}""" else
                """{"type":"product","products":[{"title":"A"}],"position":{"left":0,"top":0}}""" }.joinToString(",", "[", "]")
        }
    }

    @Test fun lidlMissingLinks() = runBlocking {
        checkRows("lidl", meta.copy(detail = "https://endpoints.leaflets.schwarz/x")) { bad ->
            val rows = List(10) { if (it < bad) "{}" else
                """{"number":1,"links":[{"id":"a","displayType":"product","left":1,"top":1,"width":1,"height":1}]}""" }
            """{"flyer":{"pages":[${rows.joinToString()}],"products":{"a":{"title":"A"}}}}"""
        }
    }

    @Test fun pennySkipsBadDateTile() = runBlocking {
        val tile = """{"content":[{"kontentId":"id","linkDescription":"A","linkUrl":"https://files.rewe.co.at/a"},{"text":"2. 12. - 5. 12."}]}"""
        val response = ok("""{"content":{"content":[{"content":[{},{"content":[$tile,{},$tile]}]}]}}""")
        val source = Interpreter(bundledRecipe("penny"), HttpPort { _, _, _ -> response }, day)
        assertEquals(2, source.listCurrent().size)
        assertEquals(1, source.diagnostics.omittedFlyers)
    }
}
