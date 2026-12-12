package cz.cartkit.app.ui.theme

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import cz.cartkit.app.Palette
import cz.cartkit.shared.card.contrastRatio
import cz.cartkit.shared.card.storeInk

object CartShapes {
    val material = Shapes(RoundedCornerShape(8.dp), RoundedCornerShape(12.dp), RoundedCornerShape(16.dp),
        RoundedCornerShape(20.dp), RoundedCornerShape(28.dp))
    const val cardRatio = 1.586f
    fun plastic(width: Dp) = RoundedCornerShape(maxOf(4.dp, width * .037f))
    val paper = RoundedCornerShape(3.dp)
    val flyerPage = RoundedCornerShape(2.dp)
    val target = RoundedCornerShape(18.dp)
    val innerRow = RoundedCornerShape(6.dp)
}

object CartSpacing {
    val unit = 4.dp
    val screen = 16.dp
    val heading = 20.dp
    val section = 28.dp
    val afterHeading = 10.dp
    val columnGap = 12.dp
    val cardRow = 16.dp
    val flyerRow = 18.dp
    val listGap = 10.dp
    val listFabClearance = 88.dp
    val listSummaryHorizontalPadding = PaddingValues(start = 14.dp, end = 16.dp)
    val listSummaryVerticalPadding = PaddingValues(top = 14.dp, bottom = 13.dp)
    val settingsGap = 2.dp
}

object CartElevation {
    val plastic = 4.dp
    val lifted = 12.dp
    val mini = 2.dp
    val paper = 3.dp
}

object CartPaper {
    val background = Color.White
    val ink = Color(0xFF141414)
    val secondary = Color(0xFF4A4A4A)
    val receiptLabel = Color(0xFF46525C)
    val receiptDivider = Color(0xFFE2E6E9)
    val copyBackground = Color(0xFFEDF1F3)
    val copyInk = Color(0xFF0B1A24)
    val stickerInk = Color(0xFF0A7166)
}

@Immutable
data class CartColors(
    val ok: Color, val okSoft: Color, val info: Color, val infoSoft: Color,
    val warn: Color, val warnSoft: Color, val danger: Color, val dim: Color,
    val ring: Color, val line: Color, val menu: Color, val sheet: Color, val field: Color,
    val shadow: Color, val plasticRing: Color, val upperEdge: Color, val lowerEdge: Color,
    val lining: Color,
)

val LocalCartColors = staticCompositionLocalOf {
    cartColors(fixedScheme(Palette.NETKIT, dark = false), dark = false, pureBlack = false, netkit = true)
}

internal fun contrastingInk(background: Color) = Color(storeInk(background.toArgb().toLong()))

private fun readable(ink: Color, background: Color): Color =
    if (contrastRatio(ink.toArgb().toLong(), background.toArgb().toLong()) >= 4.5) ink else contrastingInk(background)

internal fun cartColors(scheme: ColorScheme, dark: Boolean, pureBlack: Boolean, netkit: Boolean): CartColors {
    val menu = if (dark) scheme.surfaceContainerHighest else scheme.surfaceContainer
    val sheet = if (dark) scheme.surfaceContainerHigh else scheme.surfaceContainer
    val field = if (dark) menu else scheme.surfaceContainerHigh
    val ok = if (dark) Color(0xFF3DDC97) else Color(0xFF0E6B4B)
    val info = if (dark) Color(0xFF4C9DFF) else Color(0xFF1A5EA6)
    val warn = if (dark) Color(0xFFF2B84B) else Color(0xFF8A5300)
    val okSoft = (if (dark) ok.copy(alpha = .14f) else Color(0xFF117C57).copy(alpha = .11f)).compositeOver(sheet)
    val infoSoft = (if (dark) info else Color(0xFF1F6EBF)).copy(alpha = .11f).compositeOver(sheet)
    val warnSoft = (if (dark) warn.copy(alpha = .15f) else Color(0xFFB06A00).copy(alpha = .13f)).compositeOver(sheet)
    val shadow = when {
        dark -> Color.Black
        netkit -> Color(0xFF0C2D41)
        else -> scheme.onSurface
    }
    val dim = if (dark) Color(0xFF5F7380) else Color(0xFF7C8E9A)
    return CartColors(
        ok = readable(ok, okSoft), okSoft = okSoft, info = readable(info, infoSoft), infoSoft = infoSoft,
        warn = readable(warn, warnSoft), warnSoft = warnSoft,
        danger = readable(if (dark) Color(0xFFFF8A80) else Color(0xFFB3261E), menu),
        dim = if (contrastRatio(dim.toArgb().toLong(), scheme.surfaceContainerHigh.toArgb().toLong()) >= 3) dim else scheme.outline,
        ring = if (dark) Color.White.copy(alpha = .10f) else Color.Black.copy(alpha = .06f),
        line = if (dark) Color.White.copy(alpha = .06f) else shadow.copy(alpha = .09f),
        menu = menu, sheet = sheet, field = field, shadow = shadow,
        plasticRing = if (dark) Color.White.copy(alpha = .06f) else shadow.copy(alpha = .10f),
        upperEdge = Color.White.copy(alpha = if (dark) .20f else .34f),
        lowerEdge = Color.Black.copy(alpha = if (dark) .24f else .18f),
        lining = if (dark && !pureBlack) scheme.surfaceContainerHigh else Color.Transparent,
    )
}

internal fun Modifier.cartLining(color: Color): Modifier = if (color == Color.Transparent) this else drawWithCache {
    val radius = size.width * 1.3f
    val brush = Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), Offset(size.width / 2, 0f),
        radius = radius.coerceAtLeast(1f))
    onDrawBehind {
        if (radius > 0) scale(1f, size.height * .4f / radius, pivot = Offset.Zero) { drawCircle(brush, radius, Offset(size.width / 2, 0f)) }
    }
}
