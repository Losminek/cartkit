package cz.cartkit.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import cz.cartkit.app.Palette
import cz.cartkit.shared.card.contrastRatio
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.testng.annotations.Test

class PaletteContrastTest {
    @Test fun fixedPalettesMeetWcagOnTheirIntendedSurfaces() {
        for (palette in listOf(Palette.NETKIT, Palette.OCEAN, Palette.ORCHID, Palette.GRAPHITE)) {
            for ((dark, black) in listOf(false to false, true to false, true to true)) {
                val scheme = fixedScheme(palette, dark).withBlackSurfaces(black)
                val cart = cartColors(scheme, dark, black, palette == Palette.NETKIT)
                assertEquals(if (dark && !black) scheme.surfaceContainerHigh else Color.Transparent, cart.lining)
                if (black) {
                    for (surface in listOf(scheme.background, scheme.surface, scheme.surfaceContainerLow, scheme.surfaceContainerLowest)) {
                        assertEquals(Color.Black, surface)
                    }
                }
                checkRoles("$palette dark=$dark black=$black", scheme, cart)
            }
        }
    }

    @Test fun flyerPageAndCoverUseTheirOwnCorners() {
        assertEquals(RoundedCornerShape(2.dp), CartShapes.flyerPage)
        assertEquals(RoundedCornerShape(3.dp), CartShapes.paper)
    }

    private fun checkRoles(label: String, scheme: ColorScheme, cart: CartColors) {
        var count = 0
        var minText = Double.POSITIVE_INFINITY
        var minIcon = Double.POSITIVE_INFINITY
        fun checkPair(role: String, ink: Color, surface: Color, threshold: Double = 4.5) {
            val ratio = contrastRatio(ink.toArgb().toLong(), surface.toArgb().toLong())
            assertTrue(ratio >= threshold, "$label $role = $ratio (minimum $threshold)")
            if (threshold == 3.0) minIcon = minOf(minIcon, ratio) else minText = minOf(minText, ratio)
            count++
        }
        val surfaces = mapOf("bg" to scheme.background, "s1" to scheme.surfaceContainer,
            "s2" to scheme.surfaceContainerHigh, "s3" to scheme.surfaceContainerHighest,
            "nav" to scheme.surfaceContainerLow)
        for ((name, surface) in surfaces) {
            checkPair("text/$name", scheme.onSurface, surface)
            checkPair("muted/$name", scheme.onSurfaceVariant, surface)
            checkPair("acc/$name", scheme.primary, surface)
            checkPair("danger/$name", cart.danger, surface)
        }
        for ((name, surface) in surfaces.filterKeys { it != "s3" }) {
            checkPair("dim/$name", cart.dim, surface, 3.0)
        }
        if (cart.lining != Color.Transparent) {
            checkPair("text/lining", scheme.onSurface, cart.lining)
            checkPair("muted/lining", scheme.onSurfaceVariant, cart.lining)
            checkPair("acc/lining", scheme.primary, cart.lining)
            checkPair("dim/lining", cart.dim, cart.lining, 3.0)
        }
        checkPair("accInk/acc", scheme.onPrimary, scheme.primary)
        checkPair("acc/accSoft", scheme.onPrimaryContainer, scheme.primaryContainer)
        checkPair("inverseInk/inverse", scheme.inverseOnSurface, scheme.inverseSurface)
        checkPair("inverseAcc/inverse", scheme.inversePrimary, scheme.inverseSurface)
        checkPair("ok/okSoft", cart.ok, cart.okSoft)
        checkPair("info/infoSoft", cart.info, cart.infoSoft)
        checkPair("warn/warnSoft", cart.warn, cart.warnSoft)
        checkPair("onError/danger", contrastingInk(cart.danger), cart.danger)
        checkPair("onErrorContainer/errorContainer", scheme.onErrorContainer, scheme.errorContainer)
        checkPair("barcode", Color.Black, Color.White)
        checkPair("paper", CartPaper.ink, CartPaper.background)
        checkPair("paper secondary", CartPaper.secondary, CartPaper.background)
        checkPair("receipt label", CartPaper.receiptLabel, Color.White)
        checkPair("receipt copy", CartPaper.copyInk, CartPaper.copyBackground)
        checkPair("sticker", CartPaper.stickerInk, Color.White, 3.0)
        println(String.format(Locale.ROOT, "%s  pairs=%d  minText=%.3f  minIcon=%.3f", label, count, minText, minIcon))
    }
}
