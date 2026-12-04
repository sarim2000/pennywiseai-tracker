// S1 spike code: a trimmed copy of :core:designsystem's PennyWiseTheme (Blue Owl
// palette, Google Sans Flex). Replaced by the shared core/designsystem in M6.
package com.pennywiseai.ios.spike

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.pennywiseai.ios.resources.Res
import com.pennywiseai.ios.resources.google_sans_flex
import org.jetbrains.compose.resources.Font

/** [Amoled] is Android's Dark with "AMOLED black" on: pure black surfaces. */
enum class ThemeMode { System, Light, Dark, Amoled }

internal val BlueOwlLight = lightColorScheme(
    primary = Color(0xFF1565C0),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD1E4FF),
    onPrimaryContainer = Color(0xFF001D36),
    secondary = Color(0xFFF57C00),
    onSecondary = Color(0xFF000000),
    secondaryContainer = Color(0xFFFFE0B2),
    onSecondaryContainer = Color(0xFF2C1600),
    tertiary = Color(0xFF0277BD),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFCAE6FF),
    onTertiaryContainer = Color(0xFF001E30),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF79747E),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF1C1B1F),
    surface = Color(0xFFFAFAFA),
    onSurface = Color(0xFF1C1B1F),
    surfaceVariant = Color(0xFFF5F5F5),
    onSurfaceVariant = Color(0xFF49454F),
    inverseSurface = Color(0xFF313033),
    inverseOnSurface = Color(0xFFF4EFF4),
    inversePrimary = Color(0xFF90CAF9),
    surfaceTint = Color(0xFF1565C0),
    outlineVariant = Color(0xFFCAC4D0),
    scrim = Color(0xFF000000),
)

internal val BlueOwlDark = darkColorScheme(
    primary = Color(0xFF90CAF9),
    onPrimary = Color(0xFF003258),
    primaryContainer = Color(0xFF1E3A5F),
    onPrimaryContainer = Color(0xFFD1E4FF),
    secondary = Color(0xFFFFB74D),
    onSecondary = Color(0xFF4A2800),
    secondaryContainer = Color(0xFF5D3200),
    onSecondaryContainer = Color(0xFFFFDDB3),
    tertiary = Color(0xFF5DD4FC),
    onTertiary = Color(0xFF00344F),
    tertiaryContainer = Color(0xFF004C6F),
    onTertiaryContainer = Color(0xFFCAE6FF),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF938F99),
    background = Color(0xFF000000),
    onBackground = Color(0xFFE6E1E5),
    surface = Color(0xFF1E1E1E),
    onSurface = Color(0xFFE6E1E5),
    surfaceVariant = Color(0xFF252525),
    onSurfaceVariant = Color(0xFFCAC4D0),
    inverseSurface = Color(0xFFE6E1E5),
    inverseOnSurface = Color(0xFF313033),
    inversePrimary = Color(0xFF1565C0),
    surfaceTint = Color(0xFF90CAF9),
    outlineVariant = Color(0xFF49454F),
    scrim = Color(0xFF000000),
)

/** Android's withAmoledSurfaces() (core/designsystem Theme.kt): black and near-black surfaces. */
internal fun ColorScheme.withAmoledSurfaces(): ColorScheme = copy(
    background = Color(0xFF000000),
    surface = Color(0xFF1A1A1A),
    surfaceVariant = Color(0xFF242424),
    surfaceBright = Color(0xFF2A2A2A),
    surfaceDim = Color(0xFF0A0A0A),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF141414),
    surfaceContainer = Color(0xFF1C1C1C),
    surfaceContainerHigh = Color(0xFF272727),
    surfaceContainerHighest = Color(0xFF323232),
)

internal val ColorScheme.income: Color get() = if (isDark) Color(0xFF80CBC4) else Color(0xFF006E61)
internal val ColorScheme.expense: Color get() = if (isDark) Color(0xFFF1A19E) else Color(0xFFBB2525)
internal val ColorScheme.isDark: Boolean get() = background.luminance() < 0.5f

/** Google Sans Flex's axes as :core:designsystem uses them (GoogleSansFlexAxes.kt). */
internal object FlexAxes {
    const val BODY_ROUNDNESS = 0f
    const val HEADING_ROUNDNESS = 100f
    const val LIGHT_GRADE = 20f
    const val DARK_GRADE = 0f
}

/**
 * Google Sans Flex from compose resources, pinned at these axes. Each weight is
 * its own instance, as on Android, because Compose resolves a style by weight only.
 */
@Composable
internal fun googleSansFlex(roundness: Float, opticalSize: Float, grade: Float): FontFamily {
    val weights = listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold)
    val fonts = weights.map { weight ->
        Font(
            resource = Res.font.google_sans_flex,
            weight = weight,
            variationSettings = FontVariation.Settings(
                FontVariation.weight(weight.weight),
                FontVariation.Setting("ROND", roundness),
                FontVariation.Setting("opsz", opticalSize),
                FontVariation.Setting("GRAD", grade),
            ),
        )
    }
    return remember(fonts) { FontFamily(fonts) }
}

@Composable
private fun spikeTypography(dark: Boolean): Typography {
    val grade = if (dark) FlexAxes.DARK_GRADE else FlexAxes.LIGHT_GRADE
    val body = googleSansFlex(FlexAxes.BODY_ROUNDNESS, 18f, grade)
    val heading = googleSansFlex(FlexAxes.HEADING_ROUNDNESS, 28f, grade)
    val display = googleSansFlex(FlexAxes.BODY_ROUNDNESS, 45f, grade)
    val base = Typography()
    fun TextStyle.with(family: FontFamily) = copy(fontFamily = family)
    return Typography(
        displayLarge = base.displayLarge.with(display),
        displayMedium = base.displayMedium.with(display),
        displaySmall = base.displaySmall.with(display),
        headlineLarge = base.headlineLarge.with(heading),
        headlineMedium = base.headlineMedium.with(heading),
        headlineSmall = base.headlineSmall.with(heading),
        titleLarge = base.titleLarge.with(heading),
        titleMedium = base.titleMedium.with(heading),
        titleSmall = base.titleSmall.with(heading),
        bodyLarge = base.bodyLarge.with(body),
        bodyMedium = base.bodyMedium.with(body),
        bodySmall = base.bodySmall.with(body),
        labelLarge = base.labelLarge.with(body),
        labelMedium = base.labelMedium.with(body),
        labelSmall = base.labelSmall.with(body),
    )
}

/** The hero figure: display size, square figures, tabular digits. */
internal val heroAmountStyle: TextStyle
    @Composable get() = MaterialTheme.typography.displaySmall.copy(
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
        fontSize = 40.sp,
    )

@Composable
internal fun resolveDark(mode: ThemeMode): Boolean = when (mode) {
    ThemeMode.System -> isSystemInDarkTheme()
    ThemeMode.Light -> false
    ThemeMode.Dark, ThemeMode.Amoled -> true
}

@Composable
internal fun SpikeTheme(dark: Boolean, amoled: Boolean, content: @Composable () -> Unit) {
    MaterialExpressiveTheme(
        colorScheme = when {
            !dark -> BlueOwlLight
            amoled -> BlueOwlDark.withAmoledSurfaces()
            else -> BlueOwlDark
        },
        typography = spikeTypography(dark),
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}
