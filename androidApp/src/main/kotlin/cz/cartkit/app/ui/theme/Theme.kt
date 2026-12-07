package cz.cartkit.app.ui.theme

import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import cz.cartkit.app.Appearance
import cz.cartkit.app.Palette
import cz.cartkit.app.R

object NakupyType {
    // D16 a D22: číslo karty je strojová hodnota, proto JetBrains Mono (OFL, licence v assets/licenses).
    val cardNumber = jetbrainsMono
}

// D16: the layers and ink used by M0 follow NetKit's light and dark schemes.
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

private fun Layers.material(dark: Boolean, inverse: Layers): ColorScheme {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = accent, onPrimary = accentInk, primaryContainer = accentSoft, onPrimaryContainer = accent,
        outline = muted, outlineVariant = surface3,
        inverseSurface = inverse.surface, inverseOnSurface = inverse.text, inversePrimary = inverse.accent,
        secondary = accent, onSecondary = accentInk, secondaryContainer = accentSoft, onSecondaryContainer = accent,
        background = background, onBackground = text, surface = background, onSurface = text,
        onSurfaceVariant = muted, surfaceContainer = surface, surfaceContainerLow = nav,
        surfaceContainerHigh = surface2, surfaceContainerHighest = surface3, surfaceTint = Color.Transparent,
    )
}

@OptIn(ExperimentalTextApi::class)
private val jetbrainsMono = FontFamily(listOf(400, 500, 600, 700).map { weight ->
    Font(R.font.jetbrains_mono, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))
})

@OptIn(ExperimentalTextApi::class)
private val manrope = FontFamily(listOf(400, 500, 600, 700).map { weight ->
    Font(R.font.manrope, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))
})

private fun type(size: Int, line: Int, weight: Int) = TextStyle(
    fontFamily = manrope, fontSize = size.sp, lineHeight = line.sp, fontWeight = FontWeight(weight),
)

private val defaults = Typography()

@OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
private val typography = Typography(
    displayLarge = defaults.displayLarge.copy(fontFamily = manrope),
    displayMedium = defaults.displayMedium.copy(fontFamily = manrope),
    displaySmall = defaults.displaySmall.copy(fontFamily = manrope),
    headlineLarge = defaults.headlineLarge.copy(fontFamily = manrope),
    headlineSmall = defaults.headlineSmall.copy(fontFamily = manrope),
    titleLarge = defaults.titleLarge.copy(fontFamily = manrope),
    titleSmall = defaults.titleSmall.copy(fontFamily = manrope),
    bodySmall = defaults.bodySmall.copy(fontFamily = manrope),
    labelLarge = defaults.labelLarge.copy(fontFamily = manrope),
    labelSmall = defaults.labelSmall.copy(fontFamily = manrope),
    displayLargeEmphasized = defaults.displayLargeEmphasized.copy(fontFamily = manrope),
    displayMediumEmphasized = defaults.displayMediumEmphasized.copy(fontFamily = manrope),
    displaySmallEmphasized = defaults.displaySmallEmphasized.copy(fontFamily = manrope),
    headlineLargeEmphasized = defaults.headlineLargeEmphasized.copy(fontFamily = manrope),
    headlineMediumEmphasized = defaults.headlineMediumEmphasized.copy(fontFamily = manrope),
    headlineSmallEmphasized = defaults.headlineSmallEmphasized.copy(fontFamily = manrope),
    titleLargeEmphasized = defaults.titleLargeEmphasized.copy(fontFamily = manrope),
    titleMediumEmphasized = defaults.titleMediumEmphasized.copy(fontFamily = manrope),
    titleSmallEmphasized = defaults.titleSmallEmphasized.copy(fontFamily = manrope),
    bodyLargeEmphasized = defaults.bodyLargeEmphasized.copy(fontFamily = manrope),
    bodyMediumEmphasized = defaults.bodyMediumEmphasized.copy(fontFamily = manrope),
    bodySmallEmphasized = defaults.bodySmallEmphasized.copy(fontFamily = manrope),
    labelLargeEmphasized = defaults.labelLargeEmphasized.copy(fontFamily = manrope),
    labelMediumEmphasized = defaults.labelMediumEmphasized.copy(fontFamily = manrope),
    labelSmallEmphasized = defaults.labelSmallEmphasized.copy(fontFamily = manrope),
    headlineMedium = type(26, 30, 700).copy(letterSpacing = (-0.02).em),
    titleMedium = type(16, 22, 700),
    bodyLarge = type(16, 24, 500),
    bodyMedium = type(14, 20, 500),
    labelMedium = type(12, 16, 600),
)

@Composable
fun NakupyTheme(appearance: Appearance, dark: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme = remember(context, appearance.palette, appearance.pureBlack, dark) {
        fun fixed(dark: Boolean) = when (appearance.palette) {
            Palette.OCEAN -> if (dark) oceanDark else oceanLight
            Palette.ORCHID -> if (dark) orchidDark else orchidLight
            Palette.GRAPHITE -> if (dark) graphiteDark else graphiteLight
            Palette.NETKIT, Palette.DYNAMIC -> if (dark) netkitDark else netkitLight
        }
        val colors = if (appearance.palette == Palette.DYNAMIC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val lightColors = dynamicLightColorScheme(context)
            val darkColors = dynamicDarkColorScheme(context)
            val current = if (dark) darkColors else lightColors
            val inverse = if (dark) lightColors else darkColors
            current.copy(outline = current.onSurfaceVariant, outlineVariant = current.surfaceContainerHighest,
                inverseSurface = inverse.surface, inverseOnSurface = inverse.onSurface, inversePrimary = inverse.primary)
        } else fixed(dark).material(dark, fixed(!dark))
        if (dark && appearance.pureBlack) colors.copy(
            background = Color.Black, surface = Color.Black, surfaceContainerLow = Color.Black,
        ) else colors
    }
    MaterialTheme(colorScheme = scheme, typography = typography, content = content)
}
