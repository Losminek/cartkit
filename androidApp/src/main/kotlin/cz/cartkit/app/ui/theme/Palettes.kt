package cz.cartkit.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import cz.cartkit.app.Palette

// Fixed palette values are shared by all Material and CartKit roles.
private data class Layers(
    val background: Color, val surface: Color, val surface2: Color, val surface3: Color,
    val text: Color, val muted: Color, val accent: Color, val accentInk: Color,
    val accentSoft: Color, val nav: Color,
)

private val netkitLight = Layers(
    background = Color(0xFFEEF3F6), surface = Color(0xFFFFFFFF), surface2 = Color(0xFFF1F5F8),
    surface3 = Color(0xFFE3EAEF), text = Color(0xFF0B1A24), muted = Color(0xFF4E6372),
    accent = Color(0xFF0A7166), accentInk = Color(0xFFFFFFFF), accentSoft = Color(0x1A0A7166),
    nav = Color(0xFFFFFFFF),
)
private val netkitDark = Layers(
    background = Color(0xFF0C131A), surface = Color(0xFF141E28), surface2 = Color(0xFF1A2633),
    surface3 = Color(0xFF22303E), text = Color(0xFFE8F1F5), muted = Color(0xFF93A6B3),
    accent = Color(0xFF2DD4BF), accentInk = Color(0xFF04201C), accentSoft = Color(0x1F2DD4BF),
    nav = Color(0xFF101922),
)
private val oceanLight = Layers(
    background = Color(0xFFEDF3F9), surface = Color(0xFFFFFFFF), surface2 = Color(0xFFF0F5FA),
    surface3 = Color(0xFFE0E9F2), text = Color(0xFF0A1828), muted = Color(0xFF4A6178),
    accent = Color(0xFF0C6982), accentInk = Color(0xFFFFFFFF), accentSoft = Color(0x1A0C6982),
    nav = Color(0xFFFFFFFF),
)
private val oceanDark = Layers(
    background = Color(0xFF07111F), surface = Color(0xFF0D1B2C), surface2 = Color(0xFF132438),
    surface3 = Color(0xFF1B2E45), text = Color(0xFFE6F0FA), muted = Color(0xFF93A9C0),
    accent = Color(0xFF22D3EE), accentInk = Color(0xFF02232B), accentSoft = Color(0x1F22D3EE),
    nav = Color(0xFF0A1626),
)
private val orchidLight = Layers(
    background = Color(0xFFF6F0F5), surface = Color(0xFFFFFFFF), surface2 = Color(0xFFF7F2F6),
    surface3 = Color(0xFFECE2EA), text = Color(0xFF1E1020), muted = Color(0xFF64506A),
    accent = Color(0xFFA12F7C), accentInk = Color(0xFFFFFFFF), accentSoft = Color(0x1AA12F7C),
    nav = Color(0xFFFFFFFF),
)
private val orchidDark = Layers(
    background = Color(0xFF120D14), surface = Color(0xFF1C1520), surface2 = Color(0xFF241B29),
    surface3 = Color(0xFF2E2334), text = Color(0xFFF3EAF5), muted = Color(0xFFB09CB6),
    accent = Color(0xFFF27FD3), accentInk = Color(0xFF2A0620), accentSoft = Color(0x1FF27FD3),
    nav = Color(0xFF171119),
)
private val graphiteLight = Layers(
    background = Color(0xFFF1F1F3), surface = Color(0xFFFFFFFF), surface2 = Color(0xFFF4F4F5),
    surface3 = Color(0xFFE4E4E7), text = Color(0xFF18181B), muted = Color(0xFF52525B),
    accent = Color(0xFF27272A), accentInk = Color(0xFFFFFFFF), accentSoft = Color(0x1A27272A),
    nav = Color(0xFFFFFFFF),
)
private val graphiteDark = Layers(
    background = Color(0xFF0E0E10), surface = Color(0xFF18181B), surface2 = Color(0xFF1F1F23),
    surface3 = Color(0xFF27272B), text = Color(0xFFEDEDEF), muted = Color(0xFFA1A1AA),
    accent = Color(0xFFE4E4E7), accentInk = Color(0xFF18181B), accentSoft = Color(0x1FE4E4E7),
    nav = Color(0xFF131315),
)

internal fun ColorScheme.withBlackSurfaces(enabled: Boolean): ColorScheme = if (enabled) copy(
    background = Color.Black, surface = Color.Black, surfaceContainerLow = Color.Black, surfaceContainerLowest = Color.Black,
) else this

internal fun fixedScheme(palette: Palette, dark: Boolean): ColorScheme {
    fun layers(darkMode: Boolean) = when (palette) {
        Palette.OCEAN -> if (darkMode) oceanDark else oceanLight
        Palette.ORCHID -> if (darkMode) orchidDark else orchidLight
        Palette.GRAPHITE -> if (darkMode) graphiteDark else graphiteLight
        Palette.NETKIT, Palette.DYNAMIC -> if (darkMode) netkitDark else netkitLight
    }
    val inverse = layers(!dark)
    return with(layers(dark)) {
        val base = if (dark) darkColorScheme() else lightColorScheme()
        val soft = accentSoft.compositeOver(if (dark) surface2 else surface)
        base.copy(
            primary = accent, onPrimary = accentInk, primaryContainer = soft, onPrimaryContainer = accent,
            secondary = accent, onSecondary = accentInk, secondaryContainer = soft, onSecondaryContainer = accent,
            tertiary = accent, onTertiary = accentInk, tertiaryContainer = soft, onTertiaryContainer = accent,
            outline = muted, outlineVariant = surface3,
            inverseSurface = if (dark) text else inverse.surface,
            inverseOnSurface = inverse.text, inversePrimary = inverse.accent,
            background = background, onBackground = text, surface = background, onSurface = text,
            surfaceBright = if (dark) surface3 else surface, surfaceDim = if (dark) background else surface3,
            surfaceVariant = surface3, onSurfaceVariant = muted, surfaceContainerLowest = background,
            surfaceContainer = surface, surfaceContainerLow = nav, surfaceContainerHigh = surface2,
            surfaceContainerHighest = surface3, surfaceTint = Color.Transparent,
        )
    }
}
