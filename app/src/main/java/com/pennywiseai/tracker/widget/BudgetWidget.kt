package com.pennywiseai.tracker.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.pennywiseai.tracker.MainActivity
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.Typography
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.math.BigDecimal

/** The month's budget: what's left (or how far over), the bar, and the limit. */
class BudgetWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Responsive(setOf(COMPACT, COMPACT_WIDE, REGULAR, REGULAR_WIDE, LARGE, TALL, HUGE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val initial = try {
            withTimeoutOrNull(5000L) {
                BudgetWidgetDataStore.getData(context).first()
            } ?: BudgetWidgetData()
        } catch (e: Exception) {
            android.util.Log.e("BudgetWidget", "Failed to load widget data", e)
            BudgetWidgetData()
        }

        val privacy = WidgetPrivacy.load(context)
        provideContent {
            val data by remember { BudgetWidgetDataStore.getData(context) }.collectAsState(initial)
            WidgetRoot(privacy) {
                Content(data)
            }
        }
    }

    @Composable
    private fun Content(data: BudgetWidgetData) {
        val context = LocalContext.current
        val size = LocalSize.current
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(GlanceTheme.colors.widgetBackground)
                .padding(WidgetDefaults.padding)
                .clickable(openBudgets(context)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = startAlignment()
        ) {
            if (!data.hasLimit) {
                val roomy = size.height >= REGULAR.height
                WidgetEmptyState(
                    title = context.getString(R.string.widget_budget_empty_title),
                    hint = context.getString(R.string.widget_budget_empty_hint),
                    button = if (roomy) context.getString(R.string.widget_budget_create) else null,
                    onButton = if (roomy) openBudgets(context) else null
                )
            } else if (size.height >= REGULAR.height * textGrowth()) {
                Hero(
                    data,
                    tall = size.height >= TALL.height * textGrowth(),
                    large = size.width >= LARGE.width,
                    huge = size.width >= HUGE.width && size.height >= HUGE.height * textGrowth()
                )
            } else {
                Overview(data)
            }
        }
    }

    @Composable
    private fun Hero(data: BudgetWidgetData, tall: Boolean, large: Boolean, huge: Boolean) {
        val context = LocalContext.current
        val statusColor = PennyWiseWidgetTheme.budgetStatusColor(data.percentageUsed)
        val over = budgetOver(data.remaining, amountsHidden())
        val showPercent = !amountsHidden()
        Column(modifier = GlanceModifier.fillMaxSize(), horizontalAlignment = startAlignment()) {
            WidgetRow(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                item { WidgetTitle(context.getString(R.string.widget_budget_title), GlanceModifier.defaultWeight()) }
                if (showPercent) {
                    item { Spacer(GlanceModifier.width(Spacing.sm)) }
                    item { PercentUsed(data, statusColor) }
                }
            }
            Spacer(GlanceModifier.defaultWeight())
            if (over != null) {
                WidgetLabel(context.getString(if (over) R.string.widget_budget_over_label else R.string.widget_budget_left_label))
            }
            val figure = totalText(data.remaining.abs(), data.currency)
            Text(
                text = figure,
                maxLines = 1,
                style = TextStyle(
                    color = if (over == true) PennyWiseWidgetTheme.savingsColor(false) else GlanceTheme.colors.onSurface,
                    fontSize = fitFontSize(
                        figure,
                        LocalSize.current.width - WidgetDefaults.padding * 2,
                        when {
                            huge -> Typography.displayMedium.fontSize
                            tall -> Typography.displaySmall.fontSize
                            else -> Typography.headlineSmall.fontSize
                        }
                    ),
                    fontWeight = FontWeight.Bold,
                    textAlign = startTextAlign()
                )
            )
            Spacer(GlanceModifier.defaultWeight())
            WidgetProgressBar(data.percentageUsed / 100f, statusColor, height = WidgetDefaults.barHeightLarge)
            if (!amountsHidden()) {
                Spacer(GlanceModifier.height(Spacing.sm))
                WidgetRow(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    item { WidgetLabel(budgetMeta(data), GlanceModifier.defaultWeight()) }
                    if (large && data.totalIncome > BigDecimal.ZERO) {
                        item { Spacer(GlanceModifier.width(Spacing.sm)) }
                        item { Savings(data) }
                    }
                }
            }
        }
    }

    @Composable
    private fun PercentUsed(data: BudgetWidgetData, color: ColorProvider) {
        Text(
            text = LocalContext.current.latinString(R.string.widget_budget_percent_used, data.percentageUsed.toInt()),
            maxLines = 1,
            style = TextStyle(color = color, fontSize = Typography.labelLarge.fontSize, fontWeight = FontWeight.Bold)
        )
    }

    @Composable
    private fun Overview(data: BudgetWidgetData) {
        val context = LocalContext.current
        val statusColor = PennyWiseWidgetTheme.budgetStatusColor(data.percentageUsed)
        val over = budgetOver(data.remaining, amountsHidden())
        val label = when (over) {
            null -> R.string.widget_budget_title
            true -> R.string.widget_summary_over
            false -> R.string.widget_summary_left
        }
        val showPercent = !amountsHidden()
        WidgetRow(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            item { WidgetLabel(context.getString(label), GlanceModifier.defaultWeight()) }
            if (showPercent) {
                item { Spacer(GlanceModifier.width(Spacing.sm)) }
                item { PercentUsed(data, statusColor) }
            }
        }
        Text(
            text = totalText(data.remaining.abs(), data.currency),
            maxLines = 1,
            style = TextStyle(
                color = if (over == true) PennyWiseWidgetTheme.savingsColor(false) else GlanceTheme.colors.onSurface,
                fontSize = Typography.headlineSmall.fontSize,
                fontWeight = FontWeight.Bold,
                textAlign = startTextAlign()
            )
        )
        Spacer(GlanceModifier.height(Spacing.sm))
        WidgetProgressBar(data.percentageUsed / 100f, statusColor)
    }

    @Composable
    private fun Savings(data: BudgetWidgetData) {
        val context = LocalContext.current
        val saved = data.netSavings >= BigDecimal.ZERO
        val arrow = when (data.savingsDelta?.signum()) {
            1 -> " ↑"
            -1 -> " ↓"
            else -> ""
        }
        val text = context.getString(
            if (saved) R.string.widget_budget_saved else R.string.widget_budget_overspent,
            totalText(data.netSavings.abs(), data.currency)
        ) + arrow
        Text(
            text = text,
            maxLines = 1,
            style = TextStyle(
                color = PennyWiseWidgetTheme.savingsColor(saved),
                fontSize = Typography.bodySmall.fontSize,
                fontWeight = FontWeight.Medium
            )
        )
    }

    private companion object {
        val COMPACT = DpSize(180.dp, 80.dp)
        val COMPACT_WIDE = DpSize(260.dp, 80.dp)
        val REGULAR = DpSize(180.dp, 140.dp)
        val REGULAR_WIDE = DpSize(260.dp, 140.dp)
        val LARGE = DpSize(280.dp, 160.dp)
        val TALL = DpSize(280.dp, 180.dp)
        val HUGE = DpSize(440.dp, 240.dp)
    }
}

internal fun budgetOver(remaining: BigDecimal, hidden: Boolean): Boolean? =
    if (hidden) null else wholeUnits(remaining) < BigDecimal.ZERO

/** "of JD 360 · JD 18/day": the limit and, while there's any left, the per-day pace. */
@Composable
internal fun budgetMeta(data: BudgetWidgetData): String {
    val context = LocalContext.current
    val limit = context.getString(R.string.widget_budget_of_limit, totalText(data.totalLimit, data.currency))
    if (data.dailyAllowance <= BigDecimal.ZERO) return limit
    return limit + " · " + context.getString(R.string.widget_budget_per_day, totalText(data.dailyAllowance, data.currency))
}

/** The app's Budgets screen. The data URI keeps this PendingIntent apart from the goal widgets'. */
private fun openBudgets(context: Context): Action = actionStartActivity(
    Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        data = "pennywise-widget://budget-widget".toUri()
        putExtra(MainActivity.EXTRA_OPEN_BUDGETS, true)
    }
)
