package cz.cartkit.shared.flyer

import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

class ChainStoresTest {
    private val filename = "globus-prodejny.json"
    private val row = """{"id":"9001","name":"Sever","city":"Testov"}"""
    private fun document(rows: String = row, param: String = "house", chain: String = "globus") =
        """{"schemaVersion":1,"chain":"$chain","param":"$param","stores":[$rows]}"""

    @Test fun bundledLocationsAndFileDigests() {
        val apk = apkBytes()
        val h = BundleHarness()
        val set = h.client(storage = MemoryStore()).state().ok().content
        val list = assertNotNull(set.stores("globus"))
        assertEquals("house", list.param)
        assertEquals(21, list.stores.size)
        assertEquals("Praha-Čakovice", list.stores.single { it.id == "4005" }.name)
        assertTrue(list.stores.none { it.id == "4000" || listOf(it.name, it.city).any { label ->
            label.contains('\u00a0') || label.contains('\u202f')
        } })
        assertNull(set.stores("lidl"))
        val entries = Json.parseToJsonElement(apk.envelope.manifest.decodeToString()).jsonObject.getValue("files").jsonArray
        assertEquals(apk.files.keys, entries.map { it.jsonObject.getValue("path").jsonPrimitive.content }.toSet())
        for (entry in entries.map { it.jsonObject }) {
            val bytes = apk.files.getValue(entry.getValue("path").jsonPrimitive.content)
            assertEquals(bytes.size, entry.getValue("size").jsonPrimitive.int)
            assertEquals(BcRecipeCrypto.sha256(bytes).toHexString(), entry.getValue("sha256").jsonPrimitive.content)
        }
    }

    @Test fun invalidStoreDocumentsRejectWholeSignedRelease() {
        val h = BundleHarness()
        val invalid = buildList {
            add(document(param = "missing"))
            add(document(chain = "lidl"))
            add(document(""))
            add(document("$row,$row"))
            add(document((1..501).joinToString(",") { row.replace("9001", "s$it") }))
            for (id in listOf("two words", "a/b", "a%b", "a?b", "x".repeat(33))) add(document(row.replace("9001", id)))
            for (label in listOf("", "a\u0001b", "A\u00a0B", "A\u202fB", "A\tB", " A", "A ", "a\u202eb", "x".repeat(81))) {
                val escaped = JsonPrimitive(label).toString()
                add(document(row.replace("\"Sever\"", escaped)))
                add(document(row.replace("\"Testov\"", escaped)))
            }
            add(document().replace("\"stores\":", "\"other\":1,\"stores\":"))
            add(document(row.replace("\"id\":", "\"id\":\"9000\",\"id\":")))
            add(document(row.replace("\"city\":", "\"other\":1,\"city\":")))
        }
        for (text in invalid) {
            val files = apkBytes().files + (filename to text.encodeToByteArray())
            h.reject(bundle(h.a, 3, files), BundleError.VALIDATION)
        }
    }

    @Test fun storeFileMustBeUsedByChainWithRecipe() {
        val h = BundleHarness()
        val files = apkBytes().files
        val catalog = Json.parseToJsonElement(files.getValue("chains.json").decodeToString()).jsonArray
        fun catalogWith(chain: String, edit: (JsonObject) -> JsonObject) = JsonArray(catalog.map {
            if (it.jsonObject["chainId"] == JsonPrimitive(chain)) edit(it.jsonObject) else it
        }).toString().encodeToByteArray()
        for (bad in listOf(
            catalogWith("globus") { JsonObject(it - "stores") },
            catalogWith("globus") { JsonObject(it + ("stores" to JsonPrimitive("../$filename"))) },
            catalogWith("dm") { JsonObject(it + ("stores" to JsonPrimitive(filename))) }
        )) h.reject(bundle(h.a, 3, files + ("chains.json" to bad)), BundleError.VALIDATION)
        val withoutStores = files - filename + ("chains.json" to catalogWith("globus") { JsonObject(it + ("stores" to JsonNull)) })
        assertNull(h.manager.activate(bundle(h.a, 3, withoutStores)).ok().content.stores("globus"))
    }

    @Test fun globusParameterIsEncodedInRequestPath() = runBlocking {
        var seen = ""
        val source = Interpreter(bundledRecipe("globus"), HttpPort { url, _, _ ->
            seen = url
            ok("""{"actionOffersDocuments":[],"totalCount":0}""")
        }, day, mapOf("house" to "a%?b"))
        source.listCurrent()
        assertContains(seen, "/houses/a%25%3Fb/documents?")
    }
}
