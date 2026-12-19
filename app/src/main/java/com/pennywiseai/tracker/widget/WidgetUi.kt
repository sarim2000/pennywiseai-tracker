package com.pennywiseai.tracker.widget

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import android.view.View
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.createBitmap
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.RowScope
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.SmsScanRunning
import com.pennywiseai.tracker.data.preferences.PrivacyPreferences
import com.pennywiseai.tracker.data.preferences.ScanPreferences
import com.pennywiseai.tracker.ui.theme.CurrencySigns
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.Typography
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.inAppLanguage
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.ceil

/*
 * What every widget shares, so the eight read as one family: the app's own
 * language and reading direction, the in-app eye, how money reads at a
 * glance, and the few parts (header, + button, progress bar, empty state).
 */

/**
 * Whether the app's language reads the other way from the device's (an
 * Arabic app on an English phone). Only API 33+ can tell them apart, and
 * only it has a per-app language. Resources.getSystem() would not do: it
 * carries the app's own language too.
 */
private fun Context.readsAgainstDevice(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    val device = getSystemService(LocaleManager::class.java)?.systemLocales?.takeUnless { it.isEmpty }?.get(0)
        ?: return false
    return isRtlLayout != (TextUtils.getLayoutDirectionFromLocale(device) == View.LAYOUT_DIRECTION_RTL)
}

/** The app language's first locale, for date formats built outside resources. */
val Context.appLocale: Locale get() = resources.configuration.locales[0]

val Context.isRtlLayout: Boolean
    get() = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL

/**
 * getString with Latin digits. Arabic resources format %d as "٤٠", which then
 * sits beside "JD 40"; the app's amounts are Latin, so the widgets' numbers are too.
 */
fun Context.latinString(@StringRes id: Int, vararg args: Any): String =
    String.format(Locale.US, getString(id), *args)

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetEntryPoint {
    fun userPreferences(): PrivacyPreferences
    fun scanPreferences(): ScanPreferences
    fun smsScanRunning(): SmsScanRunning
}

/**
 * What the widgets mask. [totals] follow Home's eye, hidden until the user
 * reveals it; [amounts] (a transaction row, a goal's line) follow the saved
 * choice that masks every other screen, as the app's own lists do. Either
 * way it's the home screen, where anyone near the phone can read them.
 * While App Lock is on, both are masked (unless the user turned that off),
 * so the widgets don't show what the lock keeps out.
 */
data class WidgetMask(val totals: Boolean, val amounts: Boolean) {
    companion object {
        val ALL = WidgetMask(totals = true, amounts = true)
    }
}

/** [WidgetMask]'s rule, as a function so a test can pin it. */
internal fun widgetMask(
    homeHidden: Boolean,
    hiddenEverywhere: Boolean,
    appLockOn: Boolean,
    hideWhileLocked: Boolean
): WidgetMask {
    val locked = appLockOn && hideWhileLocked
    return WidgetMask(totals = homeHidden || locked, amounts = hiddenEverywhere || locked)
}

/**
 * [widgetMask] followed live; [WidgetMask.ALL] once reading the preferences fails,
 * then or later, so a broken read hides the amounts rather than ending the widget.
 */
internal fun widgetMaskFlow(prefs: PrivacyPreferences): Flow<WidgetMask> = combine(
    prefs.isBalanceHidden,
    prefs.isAmountHiddenEverywhere,
    prefs.isAppLockEnabled,
    prefs.hideWidgetAmountsWhileLocked
) { home, everywhere, lockOn, hideWhileLocked ->
    widgetMask(home, everywhere, lockOn, hideWhileLocked)
}.catch { emit(WidgetMask.ALL) }.distinctUntilChanged()

/** The [WidgetMask], read before composing so the first frame is already right, then followed live. */
class WidgetPrivacy(val hidden: Flow<WidgetMask>, val initial: WidgetMask) {
    companion object {
        suspend fun load(context: Context): WidgetPrivacy = try {
            val prefs = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
                .userPreferences()
            val flow = widgetMaskFlow(prefs)
            WidgetPrivacy(flow, flow.first())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            WidgetPrivacy(flowOf(WidgetMask.ALL), WidgetMask.ALL) // can't tell: keep them hidden
        }
    }
}

private val LocalAmountsHidden = staticCompositionLocalOf { false }
private val LocalEveryAmountHidden = staticCompositionLocalOf { false }

/** Whether totals are hidden right now; for a widget that swaps more than the figure. */
@Composable
fun amountsHidden(): Boolean = LocalAmountsHidden.current

/** Whether single amounts (transaction rows, goal lines) are hidden too. */
@Composable
fun everyAmountHidden(): Boolean = LocalEveryAmountHidden.current

private val LocalMirrored = staticCompositionLocalOf { false }

/**
 * Bumped by the app when its language changes. A widget's composition lives
 * on between updates, and an update with unchanged data doesn't recompose
 * its root, so without this it kept drawing the old language.
 */
val WidgetLanguageChanges = MutableStateFlow(0)

/**
 * Every widget's root: theme, the app's language, and the [WidgetMask].
 *
 * Glance's views take their direction from the launcher's language, not the
 * app's, so an Arabic app on an English phone got Arabic text laid out left
 * to right (and no parent direction can override that). When the two
 * disagree the widget mirrors itself: [WidgetRow] reverses its items and
 * [startAlignment] / [endAlignment] swap edges; [startTextAlign] /
 * [endTextAlign] pin text to the app's edges. Glance also turns start/end
 * padding into left/right by its own guess of the direction, so keep
 * padding symmetric (horizontal = …) and space Row items with Spacers.
 */
@Composable
fun WidgetRoot(privacy: WidgetPrivacy, content: @Composable () -> Unit) {
    // Read so a session still alive when the language changes recomposes in the new one.
    WidgetLanguageChanges.collectAsState().value
    val context = LocalContext.current.inAppLanguage()
    val hidden by privacy.hidden.collectAsState(privacy.initial)
    CompositionLocalProvider(
        LocalContext provides context,
        LocalAmountsHidden provides hidden.totals,
        LocalEveryAmountHidden provides hidden.amounts,
        LocalMirrored provides context.readsAgainstDevice()
    ) {
        GlanceTheme(
            colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GlanceTheme.colors else PennyWiseWidgetTheme.colors,
            content = content
        )
    }
}

/**
 * A widget root's fill. On Samsung's One UI 7+ home screen it is see-through, and the launcher
 * draws its own blurred wallpaper behind it (#1763): One UI Home does that for a "colorful"
 * widget (the provider XML's app:widgetStyle / app:widgetSize) whose android.R.id.background
 * view has a fill that is neither clear nor solid. Undocumented by Samsung; everywhere else
 * the fill is solid as before.
 */
@Composable
fun GlanceModifier.widgetSurface(): GlanceModifier {
    val fill = GlanceTheme.colors.widgetBackground
    if (!oneUiBlur) return background(fill)
    val context = LocalContext.current
    // Both themes' fills go to the launcher, so a light/dark switch swaps the fill with the text.
    fun tint(nightMode: Int) = fill.getColor(
        context.createConfigurationContext(
            Configuration(context.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightMode
            }
        )
    ).copy(alpha = ONE_UI_BLUR_TINT)
    return appWidgetBackground().background(
        ColorProvider(day = tint(Configuration.UI_MODE_NIGHT_NO), night = tint(Configuration.UI_MODE_NIGHT_YES))
    )
}

private val oneUiBlur = Build.MANUFACTURER.equals("samsung", ignoreCase = true) && Build.VERSION.SDK_INT >= 35

/**
 * How much of the widget's own colour sits on the blur: readable text first, blur second. At 0.9
 * the status colours keep the design system's 4.5:1 on the fill even over a pure black wallpaper.
 */
private const val ONE_UI_BLUR_TINT = 0.9f

/** The app's start edge, as the launcher lays it out. */
@Composable
fun startAlignment(): Alignment.Horizontal = if (LocalMirrored.current) Alignment.End else Alignment.Start

/** The app's end edge, as the launcher lays it out. */
@Composable
fun endAlignment(): Alignment.Horizontal = if (LocalMirrored.current) Alignment.Start else Alignment.End

/**
 * Text aligned to the app's start edge; set it on any Text wider than its
 * words. A TextView reads Start/End against each line's own direction (an
 * Arabic line's start is its right, a Latin amount's its left), so this is
 * the absolute side, which Glance sets as plain gravity from Android 12.
 * Before 12 there's no per-app language, so Start/End already agree.
 */
@Composable
fun startTextAlign(): TextAlign = when {
    Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> TextAlign.Start
    LocalContext.current.isRtlLayout -> TextAlign.Right
    else -> TextAlign.Left
}

/** Text aligned to the app's end edge (amounts at the row's end); see [startTextAlign]. */
@Composable
fun endTextAlign(): TextAlign = when {
    Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> TextAlign.End
    LocalContext.current.isRtlLayout -> TextAlign.Left
    else -> TextAlign.Right
}

/**
 * [text] laid out in the app's direction. A TextView takes a line's
 * direction from its first letter, so an Arabic line opening with an amount
 * ("JD 45/شهر · …") was read left to right and came out in the wrong order.
 * A leading direction mark settles it.
 */
@Composable
fun inAppDirection(text: String): String =
    (if (LocalContext.current.isRtlLayout) "\u200F" else "\u200E") + text

/** Collects a [WidgetRow]'s items in the app's reading order. */
class WidgetRowItems {
    internal val items = mutableListOf<@Composable RowScope.() -> Unit>()
    fun item(content: @Composable RowScope.() -> Unit) {
        items += content
    }
}

/**
 * A Row whose items run from the app's start edge: first item on the right
 * in Arabic, on the left in English, whatever the launcher's language.
 * Use it for every Row whose items aren't symmetric.
 */
@Composable
fun WidgetRow(
    modifier: GlanceModifier = GlanceModifier,
    verticalAlignment: Alignment.Vertical = Alignment.Top,
    items: WidgetRowItems.() -> Unit
) {
    val list = WidgetRowItems().apply(items).items
    Row(modifier = modifier, verticalAlignment = verticalAlignment) {
        (if (LocalMirrored.current) list.asReversed() else list).forEach { it() }
    }
}

/**
 * A total at a glance: whole units ("JD 241", not "JD241.198"), or
 * [AmountPrivacy.MASK] while the eye is closed.
 */
@Composable
fun totalText(amount: BigDecimal, currency: String): String = when {
    // No snapshot yet: a dash, not a made-up "₹0".
    currency.isEmpty() -> "—"
    amountsHidden() -> AmountPrivacy.MASK
    else -> widgetMoney(LocalContext.current, wholeUnits(amount), currency)
}

/** [amount] as [totalText] shows it; decide "over" or "left" on this, not the exact figure. */
fun wholeUnits(amount: BigDecimal): BigDecimal = amount.setScale(0, RoundingMode.HALF_UP)

/**
 * One transaction's exact amount ("JD 3.2"). Like the app's transaction list,
 * it stays visible while only Home's eye hides the totals, and is
 * [AmountPrivacy.MASK] once amounts are hidden everywhere.
 */
@Composable
fun exactText(amount: BigDecimal, currency: String): String =
    if (everyAmountHidden()) AmountPrivacy.MASK else widgetMoney(LocalContext.current, amount, currency)

/**
 * [CurrencyFormatter.formatCurrency] for a widget: a space after a lettered
 * symbol ("JD 241"), the sign kept on the left, and isolated as left-to-right
 * when the app reads right to left so it sits correctly inside Arabic text.
 * The formatter decides that from the process locale, which in a widget
 * isn't necessarily the app's.
 */
fun widgetMoney(context: Context, amount: BigDecimal, currency: String): String {
    val symbol = CurrencyFormatter.getCurrencySymbol(currency)
    var text = CurrencyFormatter.formatCurrency(amount.abs(), currency, maskIfHidden = false, appFont = true).trim('⁦', '⁩')
    if (symbol.lastOrNull()?.isLetter() == true && text.startsWith(symbol) && text.length > symbol.length) {
        text = "$symbol ${text.removePrefix(symbol)}"
    }
    if (amount.signum() < 0) text = "-$text"
    return if (context.isRtlLayout) "⁦$text⁩" else text
}

/**
 * [Text], unless [text] holds a currency sign the launcher's fonts can't draw (#1764): then
 * one line of it drawn here, in the system font with the app's sign font behind it, white,
 * and shown tinted [style]'s colour as the category glyphs are. TalkBack reads it in letters.
 */
@Composable
fun WidgetText(text: String, style: TextStyle, modifier: GlanceModifier = GlanceModifier, maxLines: Int = 1) {
    val context = LocalContext.current
    val spoken = CurrencyFormatter.plainSigns(text)
    val density = context.resources.displayMetrics.density
    // An image can't wrap or ellipsize, so a line wider than the widget keeps the letters.
    val bitmap = if (spoken == text) null else SignedTextBitmaps.get(context, text, style, LocalSize.current.width.value * density)
    if (bitmap == null) {
        Text(text = spoken, modifier = modifier, style = style, maxLines = maxLines)
        return
    }
    // Text aligns to its absolute side (startTextAlign); a Box aligns by the launcher's direction.
    val launcherRtl = context.isRtlLayout != LocalMirrored.current
    val horizontal = when (style.textAlign) {
        TextAlign.Center -> Alignment.CenterHorizontally
        TextAlign.End -> Alignment.End
        TextAlign.Left -> if (launcherRtl) Alignment.End else Alignment.Start
        TextAlign.Right -> if (launcherRtl) Alignment.Start else Alignment.End
        else -> Alignment.Start
    }
    Box(modifier, contentAlignment = Alignment(horizontal, Alignment.CenterVertically)) {
        Image(
            provider = ImageProvider(bitmap),
            contentDescription = spoken,
            colorFilter = ColorFilter.tint(style.color),
            modifier = GlanceModifier.size((bitmap.width / density).dp, (bitmap.height / density).dp)
        )
    }
}

/** [WidgetText]'s images, white, kept across redraws like [GlyphBitmaps]. */
private object SignedTextBitmaps {
    private val cache = object : LruCache<String, Bitmap>(1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /** [text] at [style]'s size (sp, at the user's font scale, as [fitFontSize] measures) and weight; null below API 29 or when wider than [maxWidth] px. */
    fun get(context: Context, text: String, style: TextStyle, maxWidth: Float): Bitmap? {
        val metrics = context.resources.displayMetrics
        val size = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, (style.fontSize ?: 14.sp).value, metrics)
        val weight = style.fontWeight?.value ?: 400
        val key = "$text:$size:$weight"
        cache.get(key)?.let { return it.takeIf { cached -> cached.width <= maxWidth } }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = CurrencySigns.systemTypeface(context, weight) ?: return null
            textSize = size
            color = android.graphics.Color.WHITE
        }
        val font = paint.fontMetrics
        val width = paint.measureText(text)
        if (width > maxWidth) return null
        val bitmap = createBitmap(
            ceil(width).toInt().coerceAtLeast(1),
            ceil(font.descent - font.ascent).toInt().coerceAtLeast(1)
        )
        Canvas(bitmap).drawText(text, 0f, -font.ascent, paint)
        return bitmap.also { cache.put(key, it) }
    }
}

object WidgetDefaults {
    /** Inside the widget's frame, all sides. */
    val padding = Spacing.md
    /** The + squircle; it sits in a [Dimensions.Component.minTouchTarget] target. */
    val addButton = Dimensions.Icon.list
    /** A data meter: thick, with round ends, as the app's Expressive meters read. */
    val barHeight = Spacing.sm
    /** The hero meter, under a widget's one big figure. */
    val barHeightLarge = Spacing.smd
}

/** The system font scale, at least 1: sp text grows with it, dp reservations don't. */
@Composable
fun textGrowth(): Float = maxOf(1f, LocalContext.current.resources.configuration.fontScale)

/**
 * The in-app `TextAutoSize.StepBased` for a widget figure: the largest size up
 * to [max], in 1sp steps, at which [text] fits [width] on one line. Glance
 * can't auto-size, and a one-line figure that overflows is cut off, so a long
 * amount ("Rp 12.345.678") shrinks instead. The text is measured as the
 * launcher draws it: bold, at the user's font scale (non-linear from Android
 * 14, as TypedValue applies it). It stops at `labelLarge`, the smallest size
 * that still reads at a glance on a home screen; the in-app 8sp floor doesn't.
 */
@Composable
fun fitFontSize(text: String, width: Dp, max: TextUnit): TextUnit =
    fitFontSizeOrNull(text, width, max) ?: Typography.labelLarge.fontSize

/** [fitFontSize], or null when [text] doesn't fit [width] even at the `labelLarge` floor. */
@Composable
fun fitFontSizeOrNull(text: String, width: Dp, max: TextUnit): TextUnit? {
    val metrics = LocalContext.current.resources.displayMetrics
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
    val floor = minOf(max.value, Typography.labelLarge.fontSize.value)
    var size = max.value
    while (size >= floor) {
        paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, metrics)
        if (paint.measureText(text) / metrics.density <= width.value) return size.sp
        size -= 1f
    }
    return null
}

/** Section title: the widget's name, as in its header. */
@Composable
fun WidgetTitle(text: String, modifier: GlanceModifier = GlanceModifier, maxLines: Int = 1) {
    WidgetText(
        text = inAppDirection(text),
        maxLines = maxLines,
        modifier = modifier,
        style = TextStyle(
            color = GlanceTheme.colors.onSurface,
            fontSize = Typography.titleMedium.fontSize,
            fontWeight = FontWeight.Bold,
            textAlign = startTextAlign()
        )
    )
}

/** Small supporting text: a figure's label, a row's meta line. */
@Composable
fun WidgetLabel(
    text: String,
    modifier: GlanceModifier = GlanceModifier,
    color: ColorProvider? = null,
    maxLines: Int = 1
) {
    WidgetText(
        text = inAppDirection(text),
        maxLines = maxLines,
        modifier = modifier,
        style = TextStyle(
            color = color ?: GlanceTheme.colors.onSurfaceVariant,
            fontSize = Typography.bodySmall.fontSize,
            textAlign = startTextAlign()
        )
    )
}

/** A 48dp header row: [title] and, when given, a + at the end. */
@Composable
fun WidgetHeader(title: String, add: Action? = null, addDescription: String = "") {
    WidgetRow(
        modifier = GlanceModifier.fillMaxWidth().height(Dimensions.Component.minTouchTarget),
        verticalAlignment = Alignment.CenterVertically
    ) {
        item { WidgetTitle(title, GlanceModifier.defaultWeight()) }
        if (add != null) item { AddButton(add, addDescription) }
    }
}

/**
 * The family's +: a filled squircle in a 48dp touch target, the shape of the
 * app's own docked + (a third of its side, as `dockedActionCornerRadius` is).
 */
@Composable
fun AddButton(action: Action, contentDescription: String, size: Dp = WidgetDefaults.addButton) {
    Box(
        modifier = GlanceModifier
            .size(maxOf(size, Dimensions.Component.minTouchTarget))
            .clickable(action),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = GlanceModifier
                .size(size)
                .cornerRadius(size / 3)
                .background(GlanceTheme.colors.primary),
            contentAlignment = Alignment.Center
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_widget_add),
                contentDescription = contentDescription,
                colorFilter = ColorFilter.tint(GlanceTheme.colors.onPrimary),
                modifier = GlanceModifier.size(size / 2)
            )
        }
    }
}

/** How much of a bar or ring a widget fills: none while [hidden], since its length gives the figure away. */
internal fun shownFraction(fraction: Float, hidden: Boolean): Float = if (hidden) 0f else fraction

/** The family's progress bar, round-ended on the surface-variant track; an empty track while totals are hidden. */
@Composable
fun WidgetProgressBar(
    fraction: Float,
    color: ColorProvider,
    modifier: GlanceModifier = GlanceModifier,
    height: Dp = WidgetDefaults.barHeight
) {
    LinearProgressIndicator(
        progress = shownFraction(fraction, amountsHidden()).coerceIn(0f, 1f),
        modifier = modifier.fillMaxWidth().height(height).cornerRadius(height / 2),
        color = color,
        backgroundColor = GlanceTheme.colors.surfaceVariant
    )
}

/**
 * Nothing to show yet: what's missing, what to do, and (when it helps) a
 * button that does it, so an empty widget is never a dead end.
 */
@Composable
fun WidgetEmptyState(title: String, hint: String, button: String? = null, onButton: Action? = null) {
    Column(
        modifier = GlanceModifier.fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = title,
            maxLines = 2,
            style = TextStyle(
                color = GlanceTheme.colors.onSurface,
                fontSize = Typography.titleSmall.fontSize,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center
            )
        )
        Spacer(GlanceModifier.height(Spacing.xxs))
        Text(
            text = hint,
            maxLines = 2,
            style = TextStyle(
                color = GlanceTheme.colors.onSurfaceVariant,
                fontSize = Typography.bodySmall.fontSize,
                textAlign = TextAlign.Center
            )
        )
        if (button != null && onButton != null) {
            Spacer(GlanceModifier.height(Spacing.smd))
            Box(
                modifier = GlanceModifier
                    .height(Dimensions.Component.minTouchTarget)
                    .clickable(onButton),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = button,
                    maxLines = 1,
                    modifier = GlanceModifier
                        .cornerRadius(Spacing.lg)
                        .background(GlanceTheme.colors.primary)
                        .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                    style = TextStyle(
                        color = GlanceTheme.colors.onPrimary,
                        fontSize = Typography.labelLarge.fontSize,
                        fontWeight = FontWeight.Medium
                    )
                )
            }
        }
    }
}
