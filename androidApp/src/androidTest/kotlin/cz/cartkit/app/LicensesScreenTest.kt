package cz.cartkit.app

import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.licenses.LicenseCatalog
import cz.cartkit.app.licenses.LicensesHost
import cz.cartkit.app.lists.ListStorageRule
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.Locale
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LicensesScreenTest {
    private val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: TestRule = RuleChain.outerRule(ListStorageRule()).around(ui)

    private val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
    private fun awaitNode(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.waitUntil(10_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return ui.onNode(matcher)
    }

    private fun showLine(scroll: SemanticsNodeInteraction, text: String, last: Boolean) {
        val matcher = hasText(text, substring = true) and hasAnyAncestor(hasScrollAction())
        scroll.performScrollToNode(matcher)
        val paragraph = ui.onAllNodes(matcher).onFirst()
        val layouts = mutableListOf<TextLayoutResult>()
        paragraph.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            check(action(layouts))
        }
        val layout = layouts.single()
        val offset = if (last) layout.layoutInput.text.text.lastIndexOf(text) + text.lastIndex
            else layout.layoutInput.text.text.indexOf(text)
        val line = layout.getLineForOffset(offset)
        assertTrue("Target omitted by text layout: $text", offset in layout.getLineStart(line) until
            layout.getLineEnd(line, visibleEnd = true))
        val viewport = scroll.fetchSemanticsNode().boundsInRoot
        fun origin() = paragraph.fetchSemanticsNode().positionInRoot.y
        val top = origin() + layout.getLineTop(line)
        val bottom = origin() + layout.getLineBottom(line)
        val delta = when {
            bottom > viewport.bottom -> bottom - viewport.bottom
            top < viewport.top -> top - viewport.top
            else -> 0f
        }
        if (delta != 0f) scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, delta) }
        val node = paragraph.fetchSemanticsNode()
        val visible = node.boundsInRoot.intersect(viewport)
        val y = node.positionInRoot.y
        assertTrue("Target line is clipped: $text", y + layout.getLineTop(line) >= visible.top - 1f &&
            y + layout.getLineBottom(line) <= visible.bottom + 1f)
    }

    private fun systemBack() = InstrumentationRegistry.getInstrumentation()
        .sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)

    @Test fun settingsListsEveryAssetAndShowsTheBundledNotices() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val files = requireNotNull(assets.list("licenses")).filter { it.endsWith(".txt") }
        val required = setOf("Manrope", "JetBrainsMono", "libjpeg", "libpng", "Leptonica",
            "Tesseract", "Tesseract4Android", "tessdata_fast")
        assertTrue("libjpeg-IJG.txt", "libjpeg-IJG.txt" in files)
        assertTrue("Missing required licenses", files.map { it.substringBefore('-') }.containsAll(required))

        val title = ui.activity.getString(R.string.licenses_title)
        awaitNode(hasText(ui.activity.getString(R.string.settings)) and hasClickAction()).performClick()
        awaitNode(hasText(title) and button).performScrollTo().performClick()
        awaitNode(hasText(title) and heading).assertIsDisplayed()
        val row = button and hasAnyAncestor(hasScrollAction()) and !hasText(ui.activity.getString(R.string.licenses_back))
        for (file in files) {
            val stem = file.removeSuffix(".txt")
            val component = stem.substringBefore('-')
            val type = stem.substringAfter('-', "")
            var matcher = row and hasText(component)
            if (type.isNotEmpty()) matcher = matcher and hasText(ui.activity.getString(R.string.licenses_type, type))
            val item = awaitNode(matcher).performScrollTo().assertIsDisplayed()
            ui.onAllNodes(row).assertCountEquals(files.size)
            if (component !in required) continue

            item.performClick()
            awaitNode(heading and hasText(component)).assertIsDisplayed()
            val lines = assets.open("licenses/$file").bufferedReader().use { it.readLines() }.filter { it.isNotBlank() }
            val scroll = awaitNode(hasScrollToIndexAction())
            showLine(scroll, lines.first().trim(), last = false)
            showLine(scroll, lines.last().trim(), last = true)
            if (file == "libjpeg-IJG.txt") {
                val attribution = hasText("based in part on the work of the Independent JPEG Group", substring = true)
                scroll.performScrollToNode(attribution)
                ui.onAllNodes(attribution).onFirst().assertIsDisplayed()
                val wrapped = hasText("ninth public release of the Independent JPEG Group's free JPEG software.", substring = true)
                scroll.performScrollToNode(wrapped)
                ui.onNode(wrapped).assertIsDisplayed()
            }
            systemBack()
            awaitNode(matcher).assertExists()
            ui.onNode(heading and hasText(title)).performScrollTo().assertIsDisplayed()
        }
        systemBack()
        awaitNode(hasText(title) and button).performScrollTo().assertIsDisplayed()
    }

    @Test fun shortViewportWithLargeTextScrollsToTheIjgNotice() {
        val title = ui.activity.getString(R.string.licenses_title)
        ui.runOnIdle {
            ui.activity.setContent {
                val density = Density(LocalDensity.current.density, fontScale = 2f)
                CompositionLocalProvider(LocalDensity provides density) {
                    Box(Modifier.height(96.dp)) {
                        LicensesHost { open -> TextButton(onClick = open) { Text(title) } }
                    }
                }
            }
        }
        awaitNode(button and hasText(title)).performClick()
        val jpeg = awaitNode(button and hasText("libjpeg"))
        val scrollingHeading = heading and hasAnyAncestor(hasScrollAction())
        ui.onNode(scrollingHeading and hasText(title)).assertExists()
        jpeg.performScrollTo().performClick()
        val notice = hasText("This software is based in part on the work of the Independent JPEG Group.")
        val document = awaitNode(hasScrollToIndexAction())
        ui.onNode(scrollingHeading and hasText("libjpeg")).assertExists()
        document.performScrollToNode(notice)
        ui.onNode(notice).assertIsDisplayed()
    }

    @Test fun recreationKeepsLibjpegOpenAndBothBackStepsWork() {
        val title = ui.activity.getString(R.string.licenses_title)
        awaitNode(hasText(ui.activity.getString(R.string.settings)) and hasClickAction()).performClick()
        awaitNode(button and hasText(title)).performScrollTo().performClick()
        awaitNode(button and hasText("libjpeg")).performScrollTo().performClick()
        val lastParagraph = hasText("assumed by the product vendor.", substring = true)
        awaitNode(hasScrollToIndexAction()).performScrollToNode(lastParagraph)
        ui.onNode(lastParagraph).assertIsDisplayed()

        ui.activityRule.scenario.recreate()

        awaitNode(hasScrollToIndexAction()).performScrollToIndex(0)
        awaitNode(heading and hasText("libjpeg")).assertIsDisplayed()
        systemBack()
        awaitNode(button and hasText("libjpeg")).performScrollTo().assertIsDisplayed()
        systemBack()
        awaitNode(button and hasText(title)).performScrollTo().assertIsDisplayed()
    }

    @Test fun readErrorsShowLocalizedMessagesWithoutPartialText() {
        val title = ui.activity.getString(R.string.licenses_title)
        val marker = "Partial license content"
        val diagnostic = "Private diagnostic"
        val catalog = LicenseCatalog(
            { arrayOf("Oversize-MIT.txt", "Unreadable-MIT.txt") },
            { file ->
                val rest = if (file == "Oversize-MIT.txt") {
                    ByteArray(256 * 1024).inputStream()
                } else {
                    object : InputStream() {
                        override fun read(): Int = throw IOException(diagnostic)
                    }
                }
                SequenceInputStream("$marker\n\n".byteInputStream(), rest)
            },
        )
        ui.runOnIdle {
            ui.activity.setContent {
                LicensesHost(catalog) { open -> TextButton(onClick = open) { Text(title) } }
            }
        }
        awaitNode(button and hasText(title)).performClick()
        for ((component, messageId) in listOf(
            "Oversize" to R.string.licenses_too_large, "Unreadable" to R.string.licenses_read_error,
        )) {
            awaitNode(button and hasText(component)).performScrollTo().performClick()
            awaitNode(hasText(ui.activity.getString(messageId))).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText(marker, substring = true).assertDoesNotExist()
            ui.onNodeWithText(diagnostic, substring = true).assertDoesNotExist()
            systemBack()
        }
        awaitNode(button and hasText("Unreadable")).assertExists()
    }

    @Test fun englishResourcesLabelTheHeadingAndLicenseRow() {
        val config = Configuration(ui.activity.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        val context = ui.activity.createConfigurationContext(config)
        ui.runOnIdle {
            ui.activity.setContent {
                CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides config,
                    LocalResources provides context.resources) {
                    LicensesHost { open ->
                        TextButton(onClick = open) { Text(stringResource(R.string.licenses_title)) }
                    }
                }
            }
        }
        awaitNode(hasText("Open source licenses") and button).performClick()
        awaitNode(hasText("Open source licenses") and heading).assertIsDisplayed()
        awaitNode(hasText("Leptonica") and hasText("License: BSD-2-Clause") and button)
            .performScrollTo().assertIsDisplayed().performClick()
        awaitNode(hasScrollToIndexAction()).assertExists()
        ui.onNode(hasText("Back") and button).performClick()
        awaitNode(hasText("Leptonica") and button).assertExists()
        ui.onNode(hasText("Open source licenses") and heading).performScrollTo().assertIsDisplayed()
    }
}
