package com.pennywiseai.tracker.ui.theme

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontListFontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.ResourceFont
import com.pennywiseai.core.designsystem.R
import android.graphics.fonts.FontStyle as PlatformFontStyle

/**
 * The Saudi riyal (U+20C1) and UAE dirham (U+20C3) signs (#1764). They are new to Unicode and
 * no shipping Android font has them, so `res/font/currency_signs.ttf` carries just these two
 * (sources and licences: `assets/licenses/fonts-OFL.txt`). Every theme font gets it as a
 * fallback right behind itself and ahead of the system's, so only these glyphs come from it.
 *
 * That needs `Typeface.CustomFallbackBuilder`, API 29. Below it the families are unchanged and
 * the currency formatter spells these currencies in letters.
 */
object CurrencySigns {
    /** The signs the bundled font draws. */
    val SIGNS: Set<String> = setOf("\u20C1", "\u20C3")

    /** Whether the theme's text draws [SIGNS] on this phone. */
    @get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.Q)
    val inTheme: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /**
     * The system font at [weight] with the signs behind it, for text drawn outside Compose
     * (a widget's amount drawn to a bitmap). Null below API 29.
     */
    fun systemTypeface(context: Context, weight: Int): Typeface? =
        if (inTheme) typeface(context, main = null, weight = weight, italic = false) else null

    @RequiresApi(Build.VERSION_CODES.Q)
    internal fun typeface(context: Context, main: Font?, weight: Int, italic: Boolean): Typeface {
        val signs = android.graphics.fonts.FontFamily.Builder(Font.Builder(context.resources, R.font.currency_signs).build()).build()
        // With no main font the signs font comes first, and the first family's metrics are the
        // line's; they copy Roboto's, so lines keep their height.
        val builder = if (main == null) {
            Typeface.CustomFallbackBuilder(signs)
        } else {
            Typeface.CustomFallbackBuilder(android.graphics.fonts.FontFamily.Builder(main).build()).addCustomFallback(signs)
        }
        val slant = if (italic) PlatformFontStyle.FONT_SLANT_ITALIC else PlatformFontStyle.FONT_SLANT_UPRIGHT
        // The style picks each family's closest weight, so the system's digits come in bold for
        // a bold style, and the signs (one weight) are emboldened as any one-weight font is.
        return builder.setSystemFallback("sans-serif").setStyle(PlatformFontStyle(weight, slant)).build()
    }
}

/**
 * This family with the signs behind it: the system font as nine weights, or each of a
 * resource family's fonts. Unchanged below API 29, and for Google Sans Flex, whose own
 * loader adds them.
 */
internal fun FontFamily.withCurrencySigns(): FontFamily = when {
    !CurrencySigns.inTheme -> this
    this == FontFamily.Default -> FontFamily((100..900 step 100).map { SignsFont(null, FontWeight(it), FontStyle.Normal) })
    this is FontListFontFamily -> FontFamily(fonts.map { if (it is ResourceFont) SignsFont(it.resId, it.weight, it.style) else it })
    else -> this
}

/** [resId] (null: the system font) at [weight] and [style], with the signs behind it. */
private data class SignsFont(
    val resId: Int?,
    override val weight: FontWeight,
    override val style: FontStyle,
) : AndroidFont(FontLoadingStrategy.Blocking, SignsTypefaceLoader, FontVariation.Settings())

private object SignsTypefaceLoader : AndroidFont.TypefaceLoader {
    // One per font of a family: the system's nine weights and SN Pro's sixteen files.
    private val typefaces = BoundedCache<SignsFont, Typeface>(32)

    override fun loadBlocking(context: Context, font: AndroidFont): Typeface {
        val f = font as SignsFont
        return typefaces.getOrPut(f) {
            if (!CurrencySigns.inTheme) error("SignsFont is only made from API 29")
            CurrencySigns.typeface(
                context,
                main = f.resId?.let { Font.Builder(context.resources, it).build() },
                weight = f.weight.weight,
                italic = f.style == FontStyle.Italic,
            )
        }
    }

    override suspend fun awaitLoad(context: Context, font: AndroidFont): Typeface = loadBlocking(context, font)
}
