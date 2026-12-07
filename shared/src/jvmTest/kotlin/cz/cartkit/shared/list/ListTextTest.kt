package cz.cartkit.shared.list

import kotlin.test.*
import org.testng.annotations.DataProvider
import org.testng.annotations.Test

class ListTextTest : ListDb() {
    @DataProvider(name = "inputs")
    fun inputs(): Array<Array<Any>> {
        val cases = mutableListOf<Array<Any>>()
        fun ready(item: SharedItem, vararg inputs: String) {
            for (input in inputs) cases += arrayOf<Any>(input, ItemInput.Ready(item))
        }
        ready(SharedItem("mléko", "2"), "2x mléko", "2 x mléko", "2× mléko", "2X mléko", "2 × mléko",
            "mléko 2x", "mléko 2×", "mléko 2 x", "mléko 2 ×")
        ready(SharedItem("mléko", "2", "ks"), "2 ks mléko", "2 kusy mléko", "2ks mléko", "mléko 2 ks")
        ready(SharedItem("mléko", "3", "ks"), "mléko 3 kusů")
        ready(SharedItem("mouka", "1", "kg"), "1 kg mouka", "1kg mouka")
        ready(SharedItem("brambory", "1.5", "kg"), "1,5 kg brambory", "1.5 kg brambory", "1,5kg brambory")
        ready(SharedItem("těstoviny", "2", "bal"), "2 bal. těstoviny", "těstoviny 2 balení")
        ready(SharedItem("šunky", "20", "dkg"), "20 dkg šunky", "20 dag šunky")
        ready(SharedItem("Kofola 0,5 l", "2", "ks"), "2 ks Kofola 0,5 l")
        ready(SharedItem("máslo 3 ks", "2"), "2x máslo 3 ks")
        ready(SharedItem("čaj", "0.001", "l"), "0,001 L čaj")
        ready(SharedItem("sůl", "9999"), "9999x sůl")
        ready(SharedItem("mléko polotučné"), "  mléko   polotučné  ")
        for (text in listOf("2 mléko", "7 obilnin", "3 bit", "100 rohlíků", "Kofola 0,5 l", "brambory 1,5 kg",
            "Activia 4", "mléko 2", "pivo 12°", "100% džus", "7up", "2xl tričko", "x mléko", "0x mléko",
            "10000 ks mléko", "1,2345 kg sýr", "-2x mléko", "9999,1 kg sůl")) ready(SharedItem(text), text)
        for (text in listOf("2 ks", "3x", "2 ×", "", "    ")) cases += arrayOf<Any>(text, ItemInput.MissingName)
        cases += arrayOf<Any>("č".repeat(513), ItemInput.TooLong)
        return cases.toTypedArray()
    }

    @Test(dataProvider = "inputs") fun parsesClearAmounts(input: String, expected: ItemInput) {
        assertEquals(expected, parseItem(input))
    }

    @Test fun textRoundTripBothLocales() {
        val first = repo.createListItem(list.id, "brambory") { it.copy(quantity = "1.5", unit = "kg", checked = true) }
        val second = repo.createListItem(list.id, "mléko") { it.copy(quantity = "2", note = "Poznámka") }
        val third = repo.createListItem(list.id, "čaj") { it.copy(quantity = "2", unit = "ks") }
        val deleted = repo.deleteListItem(repo.createListItem(list.id, "sůl").id)!!
        for (comma in listOf(true, false)) {
            val text = assertIs<TextExport.Ready>(exportText(list.name, listOf(third, deleted, second, first), comma)).text
            val decimal = if (comma) "1,5" else "1.5"
            assertEquals("Nákup\n- [ ] 2× mléko\n- [ ] 2 ks čaj\n- [x] $decimal kg brambory", text)
            assertEquals(ListPreview(list.name, listOf(SharedItem("mléko", "2"), SharedItem("čaj", "2", "ks"),
                SharedItem("brambory", "1.5", "kg", true))), assertIs<TextImport.Ready>(importText(text)).preview)
        }
    }

    @Test fun normalizesEditedMultilineTextAndTitle() {
        val row = repo.createListItem(list.id, "2x \nbaterie\t AA")
        val text = assertIs<TextExport.Ready>(exportText("Moje\r\n  nákupy", listOf(row), false)).text
        assertEquals("Moje nákupy\n- [ ] 2x baterie AA", text)
        assertEquals(SharedItem("baterie AA", "2"), assertIs<TextImport.Ready>(importText(text)).preview.items.single())
    }

    @Test fun plainLinesBulletsAndControls() {
        val body = "\ufeffNákup\r\n• a\r* b\n– c\u20281. d\u20292) e\n- [X] f\u202e\u0000\tg\n\n- h\n"
        val preview = assertIs<TextImport.Ready>(importText(body)).preview
        assertEquals("Nákup", preview.name)
        assertEquals(listOf("a","b","c","d","e","f g","h"), preview.items.map { it.text })
        assertTrue(preview.items[5].checked)
        assertEquals(ListPreview(null, listOf(SharedItem("A"), SharedItem("B"))),
            assertIs<TextImport.Ready>(importText("A\rB")).preview)
        assertEquals(ListPreview(null, listOf(SharedItem("Název"))), assertIs<TextImport.Ready>(importText("Název")).preview)
    }

    @Test fun emptyAndOversizedInput() {
        assertEquals(TextExport.Empty, exportText("A", emptyList(), true))
        for (value in listOf("", " \r\n ", "Nákup\n- [ ]")) assertEquals(TextImport.Empty, importText(value))
        assertEquals(TextImport.TooLong, importText("x".repeat(65_537)))
        assertEquals(TextImport.TooMany, importText("x\n".repeat(501)))
        assertEquals(500, assertIs<TextImport.Ready>(importText("x\n".repeat(500))).preview.items.size)
        val mixed = importText("Nákup\n- čaj\n- " + "x".repeat(1025))
        assertEquals(ListPreview("Nákup", listOf(SharedItem("čaj")), 1), assertIs<TextImport.Ready>(mixed).preview)
    }
}
