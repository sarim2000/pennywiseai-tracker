package com.pennywiseai.tracker.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.provideContent
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.TextStyle
import com.pennywiseai.tracker.MainActivity
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.Typography
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate

/**
 * "Can I spend today?": Home's Safe to spend as an even share per day, with the whole
 * amount left beside it when wide. Tapping it opens Home, where the breakdown is.
 */
class SafeToSpendWidget : GlanceAppWidget() {

    // Exact, so the figure can shrink to the width it's given.
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val initial = try {
            withTimeoutOrNull(5000L) { SafeToSpendWidgetDataStore.getData(context).first() } ?: SafeToSpendSnapshot()
        } catch (e: Exception) {
            android.util.Log.e("SafeToSpendWidget", "Failed to load widget data", e)
            SafeToSpendSnapshot()
        }
        val privacy = WidgetPrivacy.load(context)
        provideContent {
            // A session still alive when the worker writes recomposes from here.
            val data by remember { SafeToSpendWidgetDataStore.getData(context) }.collectAsState(initial)
            WidgetRoot(privacy) { Content(data) }
        }
    }

    @Composable
    private fun Content(data: SafeToSpendSnapshot) {
        val context = LocalContext.current
        val size = LocalSize.current
        val title = context.getString(R.string.safe_to_spend_title)
        val hidden = amountsHidden()
        val perDay = data.perDayValue
        val end = LocalDate.ofEpochDay(data.periodEndEpochDay)
        fun date(day: LocalDate) = day.format(AppDates.dayMonthFormatter(context.appLocale))
        val room = size.width - WidgetDefaults.padding * 2
        WidgetRow(
            modifier = GlanceModifier
                .fillMaxSize()
                .widgetSurface()
                .padding(horizontal = WidgetDefaults.padding, vertical = Spacing.xs)
                .clickable(openHome(context)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                !data.isBuilt -> item { Figure(title, "—", room, GlanceModifier.defaultWeight()) }
                !data.hasAccounts -> item { Message(title, context.getString(R.string.afford_no_accounts)) }
                hidden -> item { Figure(title, AmountPrivacy.MASK, room, GlanceModifier.defaultWeight()) }
                perDay != null -> {
                    val wide = size.width >= WIDE
                    val main = if (wide) (room - Spacing.md) * MAIN_SHARE else room
                    item {
                        Column(GlanceModifier.defaultWeight(), horizontalAlignment = startAlignment()) {
                            Figure(title, context.getString(R.string.safe_to_spend_per_day_headline, totalText(perDay, data.currency)), main)
                            // The figure may be too high: say so, as Home does, where it fits whole.
                            val lines = if (wide) 1 else 2
                            if (data.cardsNeedingBill > 0 && size.height >= (if (wide) THREE_LINES else FOUR_LINES) * textGrowth()) {
                                WidgetLabel(
                                    context.latinQuantityString(R.plurals.safe_to_spend_incomplete, data.cardsNeedingBill, data.cardsNeedingBill),
                                    maxLines = lines,
                                )
                            }
                        }
                    }
                    if (wide) {
                        item { Spacer(GlanceModifier.width(Spacing.md)) }
                        item {
                            Figure(
                                context.getString(R.string.widget_safe_to_spend_until, date(end)),
                                totalText(data.amountValue, data.currency),
                                room - Spacing.md - main,
                                max = Typography.titleMedium.fontSize,
                            )
                        }
                    }
                }
                // Budget used up: the cap, not "nothing left after bills", sets it.
                data.isCapped -> item {
                    Message(title, context.getString(R.string.safe_to_spend_capped, totalText(data.amountValue, data.currency)))
                }
                else -> item {
                    val short = data.amountValue.signum() < 0
                    Message(
                        title,
                        context.getString(if (short) R.string.safe_to_spend_short else R.string.safe_to_spend_none_left, date(end.plusDays(1))),
                        isWarning = short,
                    )
                }
            }
        }
    }

    /** A label over one bold figure, shrunk to [width] rather than cut. */
    @Composable
    private fun Figure(
        label: String,
        value: String,
        width: Dp,
        modifier: GlanceModifier = GlanceModifier,
        max: TextUnit = Typography.headlineSmall.fontSize,
    ) {
        Column(modifier = modifier, horizontalAlignment = startAlignment()) {
            WidgetLabel(label)
            WidgetText(
                text = inAppDirection(value),
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = fitFontSize(value, width, max),
                    fontWeight = FontWeight.Bold,
                    textAlign = startTextAlign(),
                ),
            )
        }
    }

    /** The title over a sentence, when there is no figure to give. */
    @Composable
    private fun Message(title: String, text: String, isWarning: Boolean = false) {
        Column(modifier = GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically, horizontalAlignment = startAlignment()) {
            // Both lines of the sentence come before the title: it says what the widget is about on its own.
            if (LocalSize.current.height >= TITLED_MESSAGE * textGrowth()) WidgetTitle(title)
            WidgetLabel(text, color = if (isWarning) PennyWiseWidgetTheme.savingsColor(false) else null, maxLines = 2)
        }
    }

    private companion object {
        /** From here the whole amount left sits beside the daily one. */
        val WIDE = 250.dp
        val THREE_LINES = 76.dp
        val FOUR_LINES = 92.dp
        val TITLED_MESSAGE = 68.dp
        const val MAIN_SHARE = 0.6f
    }
}

/** Home, whatever tab the app was left on. The data URI keeps this PendingIntent apart from the other widgets'. */
private fun openHome(context: Context): Action = actionStartActivity(
    Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        data = "pennywise-widget://safe-to-spend".toUri()
        putExtra(MainActivity.EXTRA_OPEN_HOME, true)
    }
)

class SafeToSpendWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = SafeToSpendWidget()

    /** The first one added: the app starts watching for changes to the figure. */
    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        SafeToSpendWidgetLoader.placed.value = true
    }

    /** On each update period and when first added: a new day has its own share. */
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        SafeToSpendWidgetUpdateWorker.enqueueOneShot(context)
    }
}
