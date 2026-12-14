package com.pennywiseai.tracker.widget

import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.icu.text.RelativeDateTimeFormatter
import android.text.format.DateUtils
import android.util.TypedValue
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import com.pennywiseai.tracker.MainActivity
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.Typography
import com.pennywiseai.tracker.utils.canReadSms
import com.pennywiseai.tracker.utils.canReceiveSms
import com.pennywiseai.tracker.utils.isBackgroundRestricted
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Is PennyWise still reading my bank SMS?" at a glance: what stops tracking, or
 * when it last read one. Tapping opens the SMS check-up. No amounts.
 */
class TrackingCheckupWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val entry = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
        val scan = entry.userPreferences()
        val checkups = combine(
            scan.lastScanRecord,
            scan.lastLiveSmsAt,
            entry.smsScanRunning().isScanRunning(),
            accessRecheck,
        ) { record, lastLiveSmsAt, running, _ ->
            trackingCheckup(
                smsGranted = context.canReadSms() && context.canReceiveSms(),
                backgroundRestricted = context.isBackgroundRestricted(),
                record = record,
                scanRunning = running,
                lastLiveSmsAt = lastLiveSmsAt,
            )
        }
        val initial = withTimeoutOrNull(5000L) { checkups.first() }
        val privacy = WidgetPrivacy.load(context)
        val fontScales = accessRecheck.map { context.resources.configuration.fontScale }
        provideContent {
            val checkup by remember { checkups }.collectAsState(initial)
            val fontScale by remember { fontScales }.collectAsState(context.resources.configuration.fontScale)
            WidgetRoot(privacy) {
                Content(checkup, fontScale)
            }
        }
    }

    @Composable
    private fun Content(checkup: TrackingCheckup?, fontScale: Float) {
        val context = LocalContext.current
        val size = LocalSize.current
        val wide = size.width >= WIDE_WIDTH
        val (titleLines, detailLines) = remember(size, fontScale) {
            textLines(context, size.height - VERTICAL_PADDING * 2)
        }
        WidgetRow(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(GlanceTheme.colors.widgetBackground)
                .padding(horizontal = WidgetDefaults.padding, vertical = VERTICAL_PADDING)
                .clickable(openCheckup(context)),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (checkup != null && wide) {
                item { StatusIcon(checkup.health) }
                item { Spacer(GlanceModifier.width(Spacing.smd)) }
            }
            item {
                Column(modifier = GlanceModifier.defaultWeight(), horizontalAlignment = startAlignment()) {
                    if (checkup == null) {
                        WidgetTitle(context.getString(R.string.widget_name_tracking), maxLines = titleLines)
                    } else {
                        WidgetTitle(context.getString(titleRes(checkup.health)), maxLines = titleLines)
                        if (detailLines > 0) WidgetLabel(detail(context, checkup), maxLines = detailLines)
                    }
                }
            }
        }
    }

    @Composable
    private fun StatusIcon(health: TrackingHealth) {
        Image(
            provider = ImageProvider(iconRes(health)),
            contentDescription = null,
            colorFilter = ColorFilter.tint(PennyWiseWidgetTheme.trackingColor(health)),
            modifier = GlanceModifier.size(Dimensions.Icon.medium)
        )
    }

    private companion object {
        val WIDE_WIDTH = 150.dp
        val VERTICAL_PADDING = Spacing.xs
    }
}

private fun textLines(context: Context, height: Dp): Pair<Int, Int> {
    val title = lineHeight(context, Typography.titleMedium.fontSize)
    val detail = lineHeight(context, Typography.bodySmall.fontSize)
    return listOf(2 to 2, 2 to 1, 1 to 1).firstOrNull { (t, d) -> t * title + d * detail <= height.value } ?: (1 to 0)
}

private fun lineHeight(context: Context, size: TextUnit): Float {
    val metrics = context.resources.displayMetrics
    val paint = Paint().apply { textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size.value, metrics) }
    return paint.fontMetrics.let { it.bottom - it.top } / metrics.density
}

private fun titleRes(health: TrackingHealth): Int = when (health) {
    TrackingHealth.SMS_ACCESS_OFF -> R.string.widget_tracking_sms_off
    TrackingHealth.BACKGROUND_RESTRICTED -> R.string.widget_tracking_background_restricted
    TrackingHealth.MESSAGES_MAY_BE_MISSING -> R.string.widget_tracking_may_be_missing
    TrackingHealth.SCANNING -> R.string.widget_tracking_scanning
    TrackingHealth.ON -> R.string.widget_tracking_on
}

@DrawableRes
private fun iconRes(health: TrackingHealth): Int = when (health) {
    TrackingHealth.ON -> R.drawable.ic_widget_check
    TrackingHealth.SCANNING -> R.drawable.ic_widget_sync
    else -> R.drawable.ic_widget_sync_problem
}

private fun detail(context: Context, checkup: TrackingCheckup): String {
    val lastReadAt = checkup.lastReadAt
    return when {
        checkup.health.needsFix -> context.getString(R.string.widget_tracking_tap_to_fix)
        lastReadAt == null -> context.getString(R.string.widget_tracking_nothing_read)
        else -> context.getString(R.string.widget_tracking_last_read, ago(context, lastReadAt, System.currentTimeMillis()))
    }
}

private fun ago(context: Context, millis: Long, now: Long): String {
    val elapsed = (now - millis).coerceAtLeast(0L)
    if (elapsed < DateUtils.MINUTE_IN_MILLIS) return context.getString(R.string.widget_tracking_just_now)
    val (count, unit) = when {
        elapsed < DateUtils.HOUR_IN_MILLIS -> elapsed / DateUtils.MINUTE_IN_MILLIS to RelativeDateTimeFormatter.RelativeUnit.MINUTES
        elapsed < DateUtils.DAY_IN_MILLIS -> elapsed / DateUtils.HOUR_IN_MILLIS to RelativeDateTimeFormatter.RelativeUnit.HOURS
        else -> elapsed / DateUtils.DAY_IN_MILLIS to RelativeDateTimeFormatter.RelativeUnit.DAYS
    }
    return RelativeDateTimeFormatter.getInstance(context.appLocale)
        .format(count.toDouble(), RelativeDateTimeFormatter.Direction.LAST, unit)
}

private fun openCheckup(context: Context): Action = actionStartActivity(
    Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        data = "pennywise-widget://tracking-checkup".toUri()
        putExtra(MainActivity.EXTRA_OPEN_SMS_CHECKUP, true)
    }
)

private val accessRecheck = MutableStateFlow(0L)

internal fun recheckTrackingAccess() {
    accessRecheck.update { it + 1 }
}

class TrackingCheckupWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TrackingCheckupWidget()
}
