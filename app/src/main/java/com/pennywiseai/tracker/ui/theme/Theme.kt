package com.pennywiseai.tracker.ui.theme

import android.app.Activity
import android.icu.util.ULocale
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.core.view.WindowCompat
import com.pennywiseai.tracker.data.preferences.AccentColor
import com.pennywiseai.tracker.data.preferences.AppFont
import com.pennywiseai.tracker.data.preferences.ThemeStyle
import com.pennywiseai.tracker.data.preferences.UiDensity
import com.pennywiseai.tracker.ui.animations.LocalOdometerAnimations
import com.pennywiseai.tracker.ui.effects.LocalBlurEffects

internal val LightColorScheme = lightColorScheme(
    primary = md_theme_light_primary,
    onPrimary = md_theme_light_onPrimary,
    primaryContainer = md_theme_light_primaryContainer,
    onPrimaryContainer = md_theme_light_onPrimaryContainer,
    secondary = md_theme_light_secondary,
    onSecondary = md_theme_light_onSecondary,
    secondaryContainer = md_theme_light_secondaryContainer,
    onSecondaryContainer = md_theme_light_onSecondaryContainer,
    tertiary = md_theme_light_tertiary,
    onTertiary = md_theme_light_onTertiary,
    tertiaryContainer = md_theme_light_tertiaryContainer,
    onTertiaryContainer = md_theme_light_onTertiaryContainer,
    error = md_theme_light_error,
    onError = md_theme_light_onError,
    errorContainer = md_theme_light_errorContainer,
    onErrorContainer = md_theme_light_onErrorContainer,
    outline = md_theme_light_outline,
    background = md_theme_light_background,
    onBackground = md_theme_light_onBackground,
    surface = md_theme_light_surface,
    onSurface = md_theme_light_onSurface,
    surfaceVariant = md_theme_light_surfaceVariant,
    onSurfaceVariant = md_theme_light_onSurfaceVariant,
    surfaceContainerLowest = md_theme_light_surfaceContainerLowest,
    surfaceContainerLow = md_theme_light_surfaceContainerLow,
    surfaceContainer = md_theme_light_surfaceContainer,
    surfaceContainerHigh = md_theme_light_surfaceContainerHigh,
    surfaceContainerHighest = md_theme_light_surfaceContainerHighest,
    inverseSurface = md_theme_light_inverseSurface,
    inverseOnSurface = md_theme_light_inverseOnSurface,
    inversePrimary = md_theme_light_inversePrimary,
    surfaceTint = md_theme_light_surfaceTint,
    outlineVariant = md_theme_light_outlineVariant,
    scrim = md_theme_light_scrim,
)

internal val DarkColorScheme = darkColorScheme(
    primary = md_theme_dark_primary,
    onPrimary = md_theme_dark_onPrimary,
    primaryContainer = md_theme_dark_primaryContainer,
    onPrimaryContainer = md_theme_dark_onPrimaryContainer,
    secondary = md_theme_dark_secondary,
    onSecondary = md_theme_dark_onSecondary,
    secondaryContainer = md_theme_dark_secondaryContainer,
    onSecondaryContainer = md_theme_dark_onSecondaryContainer,
    tertiary = md_theme_dark_tertiary,
    onTertiary = md_theme_dark_onTertiary,
    tertiaryContainer = md_theme_dark_tertiaryContainer,
    onTertiaryContainer = md_theme_dark_onTertiaryContainer,
    error = md_theme_dark_error,
    onError = md_theme_dark_onError,
    errorContainer = md_theme_dark_errorContainer,
    onErrorContainer = md_theme_dark_onErrorContainer,
    outline = md_theme_dark_outline,
    background = md_theme_dark_background,
    onBackground = md_theme_dark_onBackground,
    surface = md_theme_dark_surface,
    onSurface = md_theme_dark_onSurface,
    surfaceVariant = md_theme_dark_surfaceVariant,
    onSurfaceVariant = md_theme_dark_onSurfaceVariant,
    inverseSurface = md_theme_dark_inverseSurface,
    inverseOnSurface = md_theme_dark_inverseOnSurface,
    inversePrimary = md_theme_dark_inversePrimary,
    surfaceTint = md_theme_dark_surfaceTint,
    outlineVariant = md_theme_dark_outlineVariant,
    scrim = md_theme_dark_scrim,
)

// Centralized app-level dark theme CompositionLocal
val LocalDarkTheme = compositionLocalOf { false }

@Composable
fun isDarkTheme(): Boolean = LocalDarkTheme.current

// Custom color extensions
val ColorScheme.success: Color
    @Composable
    get() = if (isDarkTheme()) success_dark else success_light

val ColorScheme.warning: Color
    @Composable
    get() = if (isDarkTheme()) warning_dark else warning_light

val ColorScheme.income: Color
    @Composable
    get() = if (isDarkTheme()) income_dark else income_light

val ColorScheme.expense: Color
    @Composable
    get() = if (isDarkTheme()) expense_dark else expense_light

val ColorScheme.credit: Color
    @Composable
    get() = if (isDarkTheme()) credit_dark else credit_light

val ColorScheme.transfer: Color
    @Composable
    get() = if (isDarkTheme()) transfer_dark else transfer_light

val ColorScheme.investment: Color
    @Composable
    get() = if (isDarkTheme()) investment_dark else investment_light

val LocalUiDensity = staticCompositionLocalOf { UiDensity.COMPACT }

/**
 * Resolves typography for [appFont]. Bundled fonts only ship Latin glyphs, so
 * non-Latin locales automatically fall back to the system family.
 */
internal fun typographyFor(appFont: AppFont, latinScript: Boolean, darkTheme: Boolean = false): Typography =
    if (!latinScript) {
        getTypography(FontFamily.Default.withCurrencySigns())
    } else {
        when (appFont) {
            AppFont.SYSTEM -> getTypography(FontFamily.Default.withCurrencySigns())
            AppFont.SN_PRO -> getTypography(SNProFontFamily.withCurrencySigns())
            AppFont.GOOGLE_SANS_FLEX -> googleSansFlexTypography(
                if (darkTheme) GoogleSansFlexAxes.DARK_GRADE else GoogleSansFlexAxes.LIGHT_GRADE
            )
        }
    }

@Composable
fun PennyWiseTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    themeStyle: ThemeStyle = ThemeStyle.DYNAMIC,
    accentColor: AccentColor = AccentColor.SURFACE,
    isAmoledMode: Boolean = false,
    appFont: AppFont = AppFont.SYSTEM,
    blurEffects: Boolean = true,
    uiDensity: UiDensity = UiDensity.COMPACT,
    odometerAnimations: Boolean = true,
    darkStatusBars: Boolean = darkTheme,
    darkNavigationBars: Boolean = darkTheme,
    content: @Composable () -> Unit
) {
    var colorScheme = when {
        themeStyle == ThemeStyle.DYNAMIC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        themeStyle == ThemeStyle.BRANDED -> {
            if (darkTheme) getCustomDarkColorScheme(accentColor) else getCustomLightColorScheme(accentColor)
        }
        // Fallback for older Android without dynamic color support
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    // Apply AMOLED black if enabled in dark mode
    if (darkTheme && isAmoledMode) {
        colorScheme = colorScheme.copy(
            background = amoled_background,
            surface = amoled_surface,
            surfaceVariant = amoled_surfaceVariant,
            surfaceBright = amoled_surfaceBright,
            surfaceDim = amoled_surfaceDim,
            surfaceContainerLowest = amoled_surfaceContainerLowest,
            surfaceContainerLow = amoled_surfaceContainerLow,
            surfaceContainer = amoled_surfaceContainer,
            surfaceContainerHigh = amoled_surfaceContainerHigh,
            surfaceContainerHighest = amoled_surfaceContainerHighest,
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        val window = (view.context as Activity).window

        SideEffect {
            // Enable edge-to-edge display
            WindowCompat.setDecorFitsSystemWindows(window, false)

            // Control whether status bar icons should be dark or light
            val windowInsetsController = WindowCompat.getInsetsController(window, view)
            windowInsetsController.isAppearanceLightStatusBars = !darkStatusBars
            windowInsetsController.isAppearanceLightNavigationBars = !darkNavigationBars
        }
    }

    val locale = LocalConfiguration.current.locales[0]
    val latinScript = remember(locale) { ULocale.addLikelySubtags(ULocale.forLocale(locale)).script == "Latn" }
    val typography = remember(appFont, latinScript, darkTheme) { typographyFor(appFont, latinScript, darkTheme) }
    val baseDensity = LocalDensity.current
    val effectiveDensity = remember(baseDensity, uiDensity) {
        when (uiDensity) {
            UiDensity.COMPACT -> baseDensity
            UiDensity.RELAXED -> Density(baseDensity.density * 1.06f, baseDensity.fontScale)
        }
    }

    CompositionLocalProvider(
        LocalBlurEffects provides blurEffects,
        LocalDarkTheme provides darkTheme,
        LocalGoogleSansFlexActive provides (latinScript && appFont == AppFont.GOOGLE_SANS_FLEX),
        LocalUiDensity provides uiDensity,
        LocalOdometerAnimations provides odometerAnimations,
        LocalDensity provides effectiveDensity,
    ) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            // Springy, overshooting spatial motion for every M3 component.
            motionScheme = MotionScheme.expressive(),
            typography = typography,
            shapes = Shapes,
            content = content
        )
    }
}

private fun relativeLuminance(color: Color): Double {
    fun linearize(c: Float): Double {
        return if (c <= 0.03928f) (c / 12.92)
        else Math.pow(((c + 0.055) / 1.055), 2.4)
    }
    val r = linearize(color.red)
    val g = linearize(color.green)
    val b = linearize(color.blue)
    return 0.2126 * r + 0.7152 * g + 0.0722 * b
}

private fun contrastRatio(l1: Double, l2: Double): Double {
    val lighter = maxOf(l1, l2)
    val darker = minOf(l1, l2)
    return (lighter + 0.05) / (darker + 0.05)
}

private fun onColorFor(bg: Color, darkOnColor: Color, lightOnColor: Color = Color.White): Color {
    val bgLum = relativeLuminance(bg)
    val lightLum = relativeLuminance(lightOnColor)
    val darkLum = relativeLuminance(darkOnColor)
    val lightContrast = contrastRatio(bgLum, lightLum)
    val darkContrast = contrastRatio(bgLum, darkLum)
    return if (lightContrast >= darkContrast) lightOnColor else darkOnColor
}

fun getCustomLightColorScheme(accent: AccentColor): ColorScheme {
    val primaryColor = when (accent) {
        AccentColor.ROSE -> Dawn_Rose
        AccentColor.IRIS -> Dawn_Iris
        AccentColor.PINE -> Dawn_Pine
        AccentColor.GOLD -> Dawn_Gold
        AccentColor.LOVE -> Dawn_Love
        AccentColor.FOAM -> Dawn_Foam
        AccentColor.MUTED -> Dawn_Muted
        AccentColor.SUBTLE -> Dawn_Subtle
        AccentColor.TEXT -> Dawn_Text
        AccentColor.HIGHLIGHT -> Dawn_Highlight
        AccentColor.SURFACE -> Dawn_Surface
        AccentColor.OVERLAY -> Dawn_Overlay
    }
    val secondaryColor = when (accent) {
        AccentColor.ROSE -> Dawn_Rose_secondary
        AccentColor.IRIS -> Dawn_Iris_secondary
        AccentColor.PINE -> Dawn_Pine_secondary
        AccentColor.GOLD -> Dawn_Gold_secondary
        AccentColor.LOVE -> Dawn_Love_secondary
        AccentColor.FOAM -> Dawn_Foam_secondary
        AccentColor.MUTED -> Dawn_Muted_secondary
        AccentColor.SUBTLE -> Dawn_Subtle_secondary
        AccentColor.TEXT -> Dawn_Text_secondary
        AccentColor.HIGHLIGHT -> Dawn_Highlight_secondary
        AccentColor.SURFACE -> Dawn_Surface_secondary
        AccentColor.OVERLAY -> Dawn_Overlay_secondary
    }
    val tertiaryColor = when (accent) {
        AccentColor.ROSE -> Dawn_Rose_tertiary
        AccentColor.IRIS -> Dawn_Iris_tertiary
        AccentColor.PINE -> Dawn_Pine_tertiary
        AccentColor.GOLD -> Dawn_Gold_tertiary
        AccentColor.LOVE -> Dawn_Love_tertiary
        AccentColor.FOAM -> Dawn_Foam_tertiary
        AccentColor.MUTED -> Dawn_Muted_tertiary
        AccentColor.SUBTLE -> Dawn_Subtle_tertiary
        AccentColor.TEXT -> Dawn_Text_tertiary
        AccentColor.HIGHLIGHT -> Dawn_Highlight_tertiary
        AccentColor.SURFACE -> Dawn_Surface_tertiary
        AccentColor.OVERLAY -> Dawn_Overlay_tertiary
    }

    val dawnDarkOnColor = Dawn_Text

    return lightColorScheme(
        primary = primaryColor,
        onPrimary = onColorFor(primaryColor, dawnDarkOnColor),
        primaryContainer = primaryColor,
        onPrimaryContainer = onColorFor(primaryColor, dawnDarkOnColor),
        inversePrimary = Color(0xFF000000),
        secondary = secondaryColor,
        onSecondary = onColorFor(secondaryColor, dawnDarkOnColor),
        secondaryContainer = secondaryColor,
        onSecondaryContainer = onColorFor(secondaryColor, dawnDarkOnColor),
        tertiary = tertiaryColor,
        onTertiary = onColorFor(tertiaryColor, dawnDarkOnColor),
        tertiaryContainer = tertiaryColor,
        onTertiaryContainer = onColorFor(tertiaryColor, dawnDarkOnColor),
        background = Color(0xFFFAF4ED),
        onBackground = Color(0xFF575279),
        surface = Color(0xFFFFFAF3),
        onSurface = Color(0xFF575279),
        surfaceVariant = Color(0xFFF2E9E1),
        onSurfaceVariant = Color(0xFF6E6A86),
        inverseSurface = Color(0xFF26233A),
        inverseOnSurface = Color(0xFFE0DEF4),
        error = Dawn_Love,
        onError = onColorFor(Dawn_Love, dawnDarkOnColor),
        errorContainer = Dawn_Love,
        onErrorContainer = onColorFor(Dawn_Love, dawnDarkOnColor),
        surfaceBright = Color(0xFFFFFAF3),
        surfaceDim = Color(0xFFF2E9E1),
        surfaceContainer = Color(0xFFFAF4ED),
        surfaceContainerHigh = Color(0xFFF2E9E1),
        surfaceContainerHighest = Color(0xFFE6DDD5),
        surfaceContainerLow = Color(0xFFFFFAF3),
        surfaceContainerLowest = Color(0xFFFFFFFF)
    )
}

fun getCustomDarkColorScheme(accent: AccentColor): ColorScheme {
    val primaryColor = when (accent) {
        AccentColor.ROSE -> RosePine_Rose
        AccentColor.IRIS -> RosePine_Iris
        AccentColor.PINE -> RosePine_Pine
        AccentColor.GOLD -> RosePine_Gold
        AccentColor.LOVE -> RosePine_Love
        AccentColor.FOAM -> RosePine_Foam
        AccentColor.MUTED -> RosePine_Muted
        AccentColor.SUBTLE -> RosePine_Subtle
        AccentColor.TEXT -> RosePine_Text
        AccentColor.HIGHLIGHT -> RosePine_Highlight
        AccentColor.SURFACE -> RosePine_Surface
        AccentColor.OVERLAY -> RosePine_Overlay
    }
    val secondaryColor = when (accent) {
        AccentColor.ROSE -> RosePine_Rose_secondary
        AccentColor.IRIS -> RosePine_Iris_secondary
        AccentColor.PINE -> RosePine_Pine_secondary
        AccentColor.GOLD -> RosePine_Gold_secondary
        AccentColor.LOVE -> RosePine_Love_secondary
        AccentColor.FOAM -> RosePine_Foam_secondary
        AccentColor.MUTED -> RosePine_Muted_secondary
        AccentColor.SUBTLE -> RosePine_Subtle_secondary
        AccentColor.TEXT -> RosePine_Text_secondary
        AccentColor.HIGHLIGHT -> RosePine_Highlight_secondary
        AccentColor.SURFACE -> RosePine_Surface_secondary
        AccentColor.OVERLAY -> RosePine_Overlay_secondary
    }
    val tertiaryColor = when (accent) {
        AccentColor.ROSE -> RosePine_Rose_tertiary
        AccentColor.IRIS -> RosePine_Iris_tertiary
        AccentColor.PINE -> RosePine_Pine_tertiary
        AccentColor.GOLD -> RosePine_Gold_tertiary
        AccentColor.LOVE -> RosePine_Love_tertiary
        AccentColor.FOAM -> RosePine_Foam_tertiary
        AccentColor.MUTED -> RosePine_Muted_tertiary
        AccentColor.SUBTLE -> RosePine_Subtle_tertiary
        AccentColor.TEXT -> RosePine_Text_tertiary
        AccentColor.HIGHLIGHT -> RosePine_Highlight_tertiary
        AccentColor.SURFACE -> RosePine_Surface_tertiary
        AccentColor.OVERLAY -> RosePine_Overlay_tertiary
    }

    val rosePineDarkOnColor = Color(0xFF191724)

    return darkColorScheme(
        primary = primaryColor,
        onPrimary = onColorFor(primaryColor, rosePineDarkOnColor),
        primaryContainer = primaryColor,
        onPrimaryContainer = onColorFor(primaryColor, rosePineDarkOnColor),
        inversePrimary = Color(0xFFFFFFFF),
        secondary = secondaryColor,
        onSecondary = onColorFor(secondaryColor, rosePineDarkOnColor),
        secondaryContainer = secondaryColor,
        onSecondaryContainer = onColorFor(secondaryColor, rosePineDarkOnColor),
        tertiary = tertiaryColor,
        onTertiary = onColorFor(tertiaryColor, rosePineDarkOnColor),
        tertiaryContainer = tertiaryColor,
        onTertiaryContainer = onColorFor(tertiaryColor, rosePineDarkOnColor),
        background = Color(0xFF191724),
        onBackground = Color(0xFFE0DEF4),
        surface = Color(0xFF1F1D2E),
        onSurface = Color(0xFFE0DEF4),
        surfaceVariant = Color(0xFF26233A),
        onSurfaceVariant = Color(0xFF908CAA),
        inverseSurface = Color(0xFFE0DEF4),
        inverseOnSurface = Color(0xFF26233A),
        error = RosePine_Love,
        onError = onColorFor(RosePine_Love, rosePineDarkOnColor),
        errorContainer = RosePine_Love,
        onErrorContainer = onColorFor(RosePine_Love, rosePineDarkOnColor),
        surfaceBright = Color(0xFF26233A),
        surfaceDim = Color(0xFF191724),
        surfaceContainer = Color(0xFF1F1D2E),
        surfaceContainerHigh = Color(0xFF26233A),
        surfaceContainerHighest = Color(0xFF403D52),
        surfaceContainerLow = Color(0xFF1F1D2E),
        surfaceContainerLowest = Color(0xFF191724)
    )
}
