package cz.cartkit.app.ui.theme

import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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

object CartType {
    val section = type(18, 23, 700)
}

object NakupyType {
    // D16 a D22: číslo karty je strojová hodnota, proto JetBrains Mono (OFL, licence v assets/licenses).
    val cardNumber = jetbrainsMono
    val receiptNumber = TextStyle(fontFamily = jetbrainsMono, fontWeight = FontWeight.Medium,
        fontSize = 18.sp, lineHeight = 24.sp, letterSpacing = 0.06.em, fontFeatureSettings = "tnum")
    val customerNumber = receiptNumber.copy(fontSize = 16.sp, letterSpacing = 0.04.em)
    val remaining = type(22, 24, 800)
    val remainingLabel = type(11, 16, 600)
    val listDetail = type(13, 16, 600)
}

@OptIn(ExperimentalTextApi::class)
private val jetbrainsMono = FontFamily(listOf(400, 500, 600, 700).map { weight ->
    Font(R.font.jetbrains_mono, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))
})

@OptIn(ExperimentalTextApi::class)
private val manrope = FontFamily(listOf(400, 500, 600, 700, 800).map { weight ->
    Font(R.font.manrope, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))
})

private fun type(size: Int, line: Int, weight: Int) = TextStyle(
    fontFeatureSettings = "tnum", fontFamily = manrope, fontSize = size.sp, lineHeight = line.sp, fontWeight = FontWeight(weight),
)

private val defaults = Typography()

@OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
private val typography = Typography(
    displayLarge = defaults.displayLarge.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    displayMedium = defaults.displayMedium.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    displaySmall = defaults.displaySmall.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    headlineLarge = defaults.headlineLarge.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    headlineSmall = type(22, 28, 700),
    titleLarge = type(20, 26, 700),
    titleSmall = defaults.titleSmall.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    bodySmall = defaults.bodySmall.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    labelLarge = type(15, 20, 700),
    labelSmall = defaults.labelSmall.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    displayLargeEmphasized = defaults.displayLargeEmphasized.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    displayMediumEmphasized = defaults.displayMediumEmphasized.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    displaySmallEmphasized = defaults.displaySmallEmphasized.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    headlineLargeEmphasized = defaults.headlineLargeEmphasized.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    headlineMediumEmphasized = defaults.headlineMediumEmphasized.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    headlineSmallEmphasized = defaults.headlineSmallEmphasized.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    titleLargeEmphasized = defaults.titleLargeEmphasized.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    titleMediumEmphasized = defaults.titleMediumEmphasized.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    titleSmallEmphasized = defaults.titleSmallEmphasized.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    bodyLargeEmphasized = defaults.bodyLargeEmphasized.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    bodyMediumEmphasized = defaults.bodyMediumEmphasized.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    bodySmallEmphasized = defaults.bodySmallEmphasized.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    labelLargeEmphasized = defaults.labelLargeEmphasized.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    labelMediumEmphasized = defaults.labelMediumEmphasized.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    labelSmallEmphasized = defaults.labelSmallEmphasized.copy(fontFamily = manrope, fontFeatureSettings = "tnum"),
    headlineMedium = type(28, 34, 700).copy(letterSpacing = (-0.02).em),
    titleMedium = type(16, 22, 700),
    bodyLarge = type(16, 24, 500),
    bodyMedium = type(14, 20, 600),
    labelMedium = type(12, 16, 600),
)

@Composable
fun NakupyTheme(appearance: Appearance, dark: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme = remember(context, appearance.palette, appearance.pureBlack, dark) {
        val colors = if (appearance.palette == Palette.DYNAMIC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val lightColors = dynamicLightColorScheme(context)
            val darkColors = dynamicDarkColorScheme(context)
            val current = if (dark) darkColors else lightColors
            val inverse = if (dark) lightColors else darkColors
            current.copy(outline = current.onSurfaceVariant, outlineVariant = current.surfaceContainerHighest,
                inverseSurface = inverse.surface, inverseOnSurface = inverse.onSurface, inversePrimary = inverse.primary)
        } else fixedScheme(appearance.palette, dark)
        colors.withBlackSurfaces(dark && appearance.pureBlack)
    }
    val colors = remember(scheme, dark, appearance) {
        cartColors(scheme, dark, appearance.pureBlack, appearance.palette == Palette.NETKIT ||
            (appearance.palette == Palette.DYNAMIC && Build.VERSION.SDK_INT < Build.VERSION_CODES.S))
    }
    val material = remember(scheme, colors) {
        scheme.copy(error = colors.danger, onError = contrastingInk(colors.danger))
    }
    CompositionLocalProvider(LocalCartColors provides colors) {
        MaterialTheme(colorScheme = material, shapes = CartShapes.material, typography = typography, content = content)
    }
}
