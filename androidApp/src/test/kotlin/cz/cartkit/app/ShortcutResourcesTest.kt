package cz.cartkit.app

import cz.cartkit.app.nav.ADD_CARD
import cz.cartkit.app.nav.NEW_LIST
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.testng.annotations.Test
import kotlin.test.*

class ShortcutResourcesTest {
    private val android = "http://schemas.android.com/apk/res/android"
    private fun xml(path: String, tag: String): List<Element> {
        val parser = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder()
        val nodes = parser.parse(File(path)).getElementsByTagName(tag)
        return List(nodes.length) { nodes.item(it) as Element }
    }
    private val path = "src/main/res/xml/shortcuts.xml"

    @Test fun onlyTwoExplicitWhitelistedIntents() {
        val shortcuts = xml(path, "shortcut")
        assertEquals(2, shortcuts.size)
        val actions = shortcuts.map {
            val intents = it.getElementsByTagName("intent")
            assertEquals(1, intents.length)
            val intent = intents.item(0) as Element
            assertEquals(0, intent.getElementsByTagName("*").length)
            assertEquals(3, intent.attributes.length)
            assertEquals("cz.cartkit.app", intent.getAttributeNS(android, "targetPackage"))
            assertEquals("cz.cartkit.app.MainActivity", intent.getAttributeNS(android, "targetClass"))
            intent.getAttributeNS(android, "action")
        }
        assertEquals(setOf(ADD_CARD, NEW_LIST), actions.toSet())
    }

    @Test fun devCopyDiffersOnlyInPackage() {
        val expected = File(path).readText().replace("\"cz.cartkit.app\"", "\"cz.cartkit.app.dev\"")
        for (variant in listOf("debug", "dev")) {
            assertEquals(expected, File("src/$variant/res/xml/shortcuts.xml").readText())
        }
    }

    @Test fun bothLanguagesFitLauncherAndTile() {
        for (folder in listOf("values", "values-en")) {
            val strings = xml("src/main/res/$folder/strings_m6.xml", "string").associate {
                it.getAttribute("name") to it.textContent
            }
            fun label(shortcut: Element, attribute: String) =
                strings.getValue(shortcut.getAttributeNS(android, attribute).removePrefix("@string/"))
            for (shortcut in xml(path, "shortcut")) {
                assertTrue(label(shortcut, "shortcutShortLabel").length in 1..10)
                assertTrue(label(shortcut, "shortcutLongLabel").length in 1..25)
            }
            assertTrue(strings.getValue("m6_tile").length in 1..18)
        }
    }
}
