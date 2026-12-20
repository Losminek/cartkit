package cz.cartkit.app.ui.components

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.cartkit.app.Appearance
import cz.cartkit.app.Palette
import cz.cartkit.app.R
import cz.cartkit.app.ui.theme.CartPaper
import cz.cartkit.app.ui.theme.LocalCartColors
import cz.cartkit.app.ui.theme.NakupyTheme
import cz.cartkit.app.ui.theme.cartColors
import cz.cartkit.app.ui.theme.fixedScheme
import cz.cartkit.shared.card.contrastRatio
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class DesignComponentsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "dark={0}")
        fun modes() = listOf(false, true)
    }

    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val store = "Žitný dvůr"
    private val green = Color(0xFF176846)

    private fun sample(content: @Composable () -> Unit) {
        ui.setContent { NakupyTheme(Appearance(), dark) { Surface { Box(Modifier.fillMaxSize()) { content() } } } }
    }

    private fun SemanticsNodeInteraction.touchTarget() = assertHasClickAction()
        .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)

    private fun textStyle(text: String): TextStyle {
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(text, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            assertTrue(it(layouts))
        }
        return layouts.single().layoutInput.style
    }

    private fun redLogo() = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.Red.toArgb())
    }.asImageBitmap()

    @Test fun sectionStyleKeepsSmallTitlesBelowMediumTitles() {
        sample {
            Column {
                SectionHeader("Sekce")
                Text("Menší", style = MaterialTheme.typography.titleSmall)
                Text("Střední", style = MaterialTheme.typography.titleMedium)
            }
        }
        val section = textStyle("Sekce")
        assertEquals(18.sp, section.fontSize)
        assertEquals(23.sp, section.lineHeight)
        assertEquals(FontWeight.Bold, section.fontWeight)
        assertTrue(textStyle("Menší").fontSize < textStyle("Střední").fontSize)
    }

    @Test fun materialThemeAloneProvidesLightNetkitTokens() {
        ui.setContent {
            MaterialTheme {
                val tokens = LocalCartColors.current
                assertEquals(cartColors(fixedScheme(Palette.NETKIT, false), dark = false, pureBlack = false,
                    netkit = true), tokens)
                ValidityChip(FlyerValidity.EndsToday)
            }
        }
        ui.onNodeWithText(ui.activity.getString(R.string.validity_ends_today)).assertIsDisplayed()
    }

    @Test fun tileResizesItsInitialWithItsMeasuredWidth() {
        val width = mutableStateOf(160.dp)
        sample {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1f)) {
                StoreTile(store, green, null, false, {}, Modifier.width(width.value))
            }
        }
        val large = textStyle("Ž").fontSize.value
        ui.runOnIdle { width.value = 80.dp }
        val small = textStyle("Ž").fontSize.value
        assertEquals(large / 2, small, 0.5f)
    }

    @Test fun tilePaintsLogoOverStoreColor() {
        sample { StoreTile(store, green, remember { redLogo() }, favorite = false, onClick = {}) }
        val pixels = ui.onNodeWithText(store).touchTarget().captureToImage().toPixelMap()
        val center = pixels[pixels.width / 2, (pixels.width * .31f).toInt()]
        // The laminate overlays the logo, so its RGB value depends on the sheen.
        assertTrue(center.red > .75f && center.green < .25f && center.blue < .25f)
        ui.onNodeWithText("Ž", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun coverWithoutPreviewPaintsStoreBandWithInitialOrLogo() {
        val initialTitle = "Týdenní nabídka"
        val logoTitle = "Víkendová nabídka"
        sample {
            Row {
                FlyerCover(initialTitle, store, green, null, FlyerValidity.EndsToday, {})
                FlyerCover(logoTitle, "Květinový sad", green, null, FlyerValidity.EndsToday, {}, logo = remember { redLogo() })
            }
        }
        for (title in listOf(initialTitle, logoTitle)) {
            val pixels = ui.onNodeWithText(title).touchTarget().captureToImage().toPixelMap()
            val bandY = (pixels.width * .18f).toInt()
            assertEquals(green.toArgb(), pixels[pixels.width / 5, bandY].toArgb())
            assertEquals(Color.White.toArgb(), pixels[pixels.width / 2, pixels.width].toArgb())
            if (title == logoTitle) assertEquals(Color.Red.toArgb(), pixels[pixels.width / 2, bandY].toArgb())
        }
        ui.onNodeWithText("Ž", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("Ž").assertDoesNotExist()
        ui.onNodeWithText("K", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun favoriteStickerAndLastDayTriangleKeepTheirMarks() {
        sample {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column {
                    StoreTile(store, green, null, favorite = true, onClick = {})
                    ValidityChip(FlyerValidity.EndsToday, Modifier.testTag("validity"))
                }
            }
        }
        val tile = ui.onNodeWithText(store).captureToImage().toPixelMap()
        val inset = with(ui.density) { 20.dp.roundToPx() }
        assertEquals(CartPaper.stickerInk.toArgb(), tile[tile.width - inset, inset].toArgb())

        val chip = ui.onNodeWithTag("validity").captureToImage().toPixelMap()
        val x = with(ui.density) { 15.dp.roundToPx() }
        val dy = with(ui.density) { 3.dp.roundToPx() }
        val background = chip[with(ui.density) { 6.dp.roundToPx() }, chip.height / 2]
        assertEquals(background, chip[x, chip.height / 2 - dy])
        assertNotEquals(background, chip[x, chip.height / 2 + dy])
    }

    @Test fun tileKeepsItsFullAccessibleNameAtDoubleFontSize() {
        val name = "$store u Kamenného mostu"
        var clicked = false
        sample {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                StoreTile(name, green, null, favorite = true, onClick = { clicked = true }, modifier = Modifier.width(128.dp))
            }
        }
        val tile = ui.onNodeWithText(name)
        tile.touchTarget().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
            ui.activity.getString(R.string.card_favorite))).performClick()
        ui.runOnIdle { assertTrue(clicked) }
        ui.onNodeWithText("Ž", useUnmergedTree = true).assertExists()
        ui.onNodeWithText("Ž").assertDoesNotExist()
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(name, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            assertTrue(it(layouts))
        }
        assertEquals(1, layouts.single().lineCount)
        assertTrue(layouts.single().isLineEllipsized(0))
    }

    @Test fun avatarAndThumbnailFitLogosAndUseTheStoreName() {
        var clicked = false
        sample {
            val wide = remember { ImageBitmap(30, 10) }
            val square = remember { ImageBitmap(10, 10) }
            Column {
                StoreAvatar(store, green, wide, onClick = { clicked = true })
                PlasticCardThumb("Pekárna U Mostu", green, square)
            }
        }
        ui.onNodeWithContentDescription(store).touchTarget().assertWidthIsEqualTo(56.dp).assertHeightIsEqualTo(56.dp).performClick()
        ui.runOnIdle { assertTrue(clicked) }
        ui.onNodeWithText("Ž", useUnmergedTree = true).assertExists()
        ui.onNodeWithContentDescription("Pekárna U Mostu").assertWidthIsEqualTo(64.dp).assertHeightIsEqualTo(40.dp).assertHasNoClickAction()
        ui.onNodeWithText("P", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun coverAnnouncesTitleAndValidityTogether() {
        var opened = false
        sample {
            Column {
                FlyerCover("Víkendový leták", store, green, remember { ImageBitmap(40, 56) }, FlyerValidity.Current("12. 12."),
                    onClick = { opened = true })
                ValidityChip(FlyerValidity.Upcoming("15. 12."))
                ValidityChip(FlyerValidity.EndsToday)
            }
        }
        val current = ui.activity.getString(R.string.valid_until, "12. 12.")
        val cover = ui.onNode(hasText("Víkendový leták") and hasText(current))
        assertEquals(ui.activity.getString(R.string.flyer_open_for_store, store),
            cover.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        cover.touchTarget().performClick()
        ui.runOnIdle { assertTrue(opened) }
        ui.onNodeWithText(ui.activity.getString(R.string.validity_starts, "15. 12.")).assertHasNoClickAction()
        ui.onNodeWithText(ui.activity.getString(R.string.validity_ends_today)).assertHasNoClickAction()
    }

    @Test fun shortenedValidityAnnouncesTheYearForCurrentAndUpcomingFlyers() {
        sample {
            Column {
                FlyerCover("Víkendový leták", store, green, null, FlyerValidity.Current("20. 12.", "20. 12. 2026"), {})
                ValidityChip(FlyerValidity.Upcoming("22. 12.", "22. 12. 2026"))
            }
        }
        val until = ui.activity.getString(R.string.valid_until, "20. 12. 2026")
        ui.onNode(hasText("Víkendový leták") and hasText(until)).assertHasClickAction()
        ui.onNodeWithText(ui.activity.getString(R.string.validity_starts, "22. 12. 2026")).assertExists()
    }

    @Test fun headingAndListPickerExposeSeparateActions() {
        val sort = ui.activity.getString(R.string.card_order)
        val list = "Sobotní nákup"
        var sorted = false
        var picked = false
        sample {
            Column {
                SectionHeader(store, actionLabel = sort, onAction = { sorted = true })
                TargetListChip(store, list, green, null, onClick = { picked = true })
            }
        }
        ui.onNodeWithText(store).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        ui.onNodeWithText(sort).touchTarget().performClick()
        val picker = ui.onNodeWithText(ui.activity.getString(R.string.fl_chain_store, store, list))
        assertEquals(ui.activity.getString(R.string.fs_choose_target),
            picker.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        picker.touchTarget().performClick()
        ui.runOnIdle { assertTrue(sorted && picked) }
    }

    @Test fun dynamicPaletteUsesReadableColorsFromTheDevice() {
        ui.setContent {
            NakupyTheme(Appearance(palette = Palette.DYNAMIC), dark) {
                val m3 = MaterialTheme.colorScheme
                val cart = LocalCartColors.current
                androidx.compose.runtime.SideEffect {
                    val textPairs = listOf(
                        cart.ok to cart.okSoft, cart.info to cart.infoSoft, cart.warn to cart.warnSoft,
                        cart.danger to cart.menu, m3.onPrimary to m3.primary, m3.onPrimaryContainer to m3.primaryContainer,
                        m3.onSurfaceVariant to cart.field, m3.onSurface to m3.surface,
                        m3.inverseOnSurface to m3.inverseSurface, m3.inversePrimary to m3.inverseSurface,
                    )
                    for ((ink, bg) in textPairs) {
                        assertTrue(contrastRatio(ink.toArgb().toLong(), bg.toArgb().toLong()) >= 4.5)
                    }
                    if (dark) {
                        assertEquals(m3.surfaceContainerHigh, cart.lining)
                        for (ink in listOf(m3.onSurface, m3.onSurfaceVariant, m3.primary)) {
                            assertTrue(contrastRatio(ink.toArgb().toLong(), cart.lining.toArgb().toLong()) >= 4.5)
                        }
                    }
                    assertTrue(contrastRatio(cart.dim.toArgb().toLong(), m3.surfaceContainerHigh.toArgb().toLong()) >= 3)
                }
                Surface { ValidityChip(FlyerValidity.EndsToday) }
            }
        }
        ui.onNodeWithText(ui.activity.getString(R.string.validity_ends_today)).assertIsDisplayed()
    }

    @Test fun emptyWalletOffersAddAndRestore() {
        var added = false
        var restored = false
        sample {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SectionHeader(store)
                EmptyState(onAdd = { added = true }, onRestore = { restored = true })
            }
        }
        ui.onNodeWithText(ui.activity.getString(R.string.cards_empty)).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        ui.onNodeWithText(ui.activity.getString(R.string.card_add)).performScrollTo().touchTarget().performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.restore_backup)).performScrollTo().touchTarget().performClick()
        ui.runOnIdle { assertTrue(added && restored) }
    }
}
