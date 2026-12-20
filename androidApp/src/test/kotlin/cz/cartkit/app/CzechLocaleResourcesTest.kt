package cz.cartkit.app

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.testng.annotations.Test

class CzechLocaleResourcesTest {
    private fun entries(files: List<File>): Map<Pair<String,String>, Element> {
        val builder = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder()
        val result = mutableMapOf<Pair<String,String>, Element>()
        for (file in files) {
            val nodes = builder.parse(file).documentElement.childNodes
            for (i in 0 until nodes.length) {
                val element = nodes.item(i) as? Element ?: continue
                if (element.tagName !in setOf("string", "string-array", "plurals")) continue
                val key = element.tagName to element.getAttribute("name")
                assertTrue(result.put(key, element) == null, "Duplicate $key")
            }
        }
        return result
    }

    private fun source(path: String) = entries(File("src/$path").listFiles { f -> f.extension == "xml" }!!.toList())

    @Test fun remainingAgreementMatchesTheRemainingCount() {
        val cs = source("main/res/values")
        val items = cs.getValue("plurals" to "list_remaining").getElementsByTagName("item")
        val forms = (0 until items.length).map { items.item(it) as Element }
            .associate { it.getAttribute("quantity") to it.textContent }
        assertEquals(setOf("one", "few", "many", "other"), forms.keys)
        assertEquals("Zbývají 3 z 5", forms.getValue("few").format(3, 5))
        assertEquals("Zbývá 1 z 5", forms.getValue("one").format(1, 5))
    }

    @Test fun cardDisplayTranslationsKeepFormatArgumentsAndPluralForms() {
        for ((folder, quantities) in listOf("values" to setOf("one", "few", "many", "other"),
                "values-en" to setOf("one", "other"))) {
            val resources = entries(listOf(File("src/main/res/$folder/cards_display.xml")))
            val argument = Regex("""%[0-9]+\$[a-z]""")
            fun arguments(text: String) = argument.findAll(text).map { it.value }.toList()
            val strings = resources.filterKeys { it.first == "string" }.mapKeys { it.key.second }
            assertEquals(setOf("card_manual_checkout", "list_open_store_card", "card_expired", "card_used_today",
                "card_used_yesterday"), strings.keys)
            strings.forEach { (name, value) ->
                assertEquals(if (name == "list_open_store_card") listOf("%1\$s") else emptyList(), arguments(value.textContent))
            }
            for (name in listOf("card_expires_in", "card_used_days")) {
                val items = resources.getValue("plurals" to name).getElementsByTagName("item")
                val forms = (0 until items.length).map { items.item(it) as Element }
                assertEquals(quantities, forms.map { it.getAttribute("quantity") }.toSet())
                forms.forEach { assertEquals(listOf("%1\$d"), arguments(it.textContent)) }
            }
        }
    }

    @Test fun cardFormTranslationsShareKeysAndArguments() {
        val argument = Regex("""%[0-9]+\$[a-z]""")
        val arguments = listOf("values", "values-en").map { folder ->
            entries(listOf(File("src/main/res/$folder/cards_form.xml"))).mapValues { (_, value) ->
                argument.findAll(value.textContent).map { it.value }.toList()
            }
        }
        assertEquals(arguments[0], arguments[1])
        assertEquals(listOf("%1\$s"), arguments[0].getValue("string" to "card_draft_banner"))
        for (folder in listOf("values", "values-en")) {
            val label = source("main/res/$folder").getValue("string" to "card_date").textContent
            assertTrue("-MM-" !in label, label)
        }
    }

    @Test fun flyerLabelsUseSentenceCaseAndConsistentRetailerTerminology() {
        assertEquals("zatím nikdy", source("main/res/values").getValue("string" to "fl_never").textContent)
        val english = source("main/res/values-en")
        assertEquals("never", english.getValue("string" to "fl_never").textContent)
        val labels = english.filterKeys { (_, name) -> name.startsWith("fl_") || name.startsWith("watch_") }
        val chain = Regex("""\bchains?\b""", RegexOption.IGNORE_CASE)
        assertTrue(labels.values.none { chain.containsMatchIn(it.textContent) })
    }

    @Test fun watchPromptDescribesPeriodicChecksOnUnmeteredNetworks() {
        val cs = source("main/res/values")
        val en = source("main/res/values-en")
        assertTrue("neměřené" in cs.getValue("string" to "watch_prompt").textContent)
        assertTrue("unmetered" in en.getValue("string" to "watch_prompt").textContent)
        assertTrue("denně" !in cs.getValue("string" to "watch_prompt").textContent)
        assertTrue("once a day" !in en.getValue("string" to "watch_prompt").textContent)
    }

    @Test fun generatedCzechAndEnglishCoverAllTranslatableResources() {
        val expected = source("main/res/values").filterValues { it.getAttribute("translatable") != "false" }
        val generated = entries(listOf(File("build/generated/res/generateDebugCzechLocaleStrings/values-cs/strings.xml")))
        assertEquals(expected.keys, generated.keys)
        expected.forEach { (key, value) -> assertTrue(value.isEqualNode(generated.getValue(key)), "Different $key") }
        assertTrue(generated.keys.none { it.second == "app_name" || it in source("dev/res/values") })
        assertEquals(expected.keys, source("main/res/values-en").filterValues { it.getAttribute("translatable") != "false" }.keys)
    }
}
