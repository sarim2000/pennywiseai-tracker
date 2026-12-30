package com.pennywiseai.tracker.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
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
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import com.pennywiseai.tracker.MainActivity
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.components.toColorOr
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.Typography
import com.pennywiseai.tracker.utils.AmountPrivacy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/** Glance state key: the goal a 2×2 widget shows, set by [GoalWidgetConfigActivity]. */
internal val GOAL_WIDGET_GOAL_ID = longPreferencesKey("goal_id")

/**
 * Points the 2×2 widget [appWidgetId] at [goalId] (null: the first goal, until one
 * is chosen) and redraws it.
 */
internal suspend fun setGoalWidgetGoal(context: Context, appWidgetId: Int, goalId: Long?) {
    val glanceId = GlanceAppWidgetManager(context).getGlanceIdBy(appWidgetId)
    updateAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId) { prefs ->
        prefs.toMutablePreferences().apply {
            if (goalId != null) this[GOAL_WIDGET_GOAL_ID] = goalId else remove(GOAL_WIDGET_GOAL_ID)
        }
    }
    GoalWidget().update(context, glanceId)
    GoalWidgetUpdateWorker.enqueueOneShot(context)
}

private suspend fun loadGoals(context: Context): List<GoalWidgetItem>? = try {
    withTimeoutOrNull(5000L) { GoalWidgetDataStore.getData(context).first() }
} catch (e: Exception) {
    android.util.Log.e("GoalWidget", "Failed to load widget data", e)
    null
}

/**
 * The snapshot as state: a Glance session that is still alive when the worker
 * writes a new one recomposes from here; provideGlance doesn't run again for it.
 */
@Composable
private fun observeGoals(context: Context, initial: List<GoalWidgetItem>?): State<List<GoalWidgetItem>?> =
    remember { GoalWidgetDataStore.getData(context) }.collectAsState(initial)

/**
 * Opens the app on a goal, the Budgets screen or "New goal" (see
 * [MainActivity.EXTRA_OPEN_GOAL_ID]). The data URI only keeps each row's
 * PendingIntent distinct; extras alone don't.
 */
private fun openApp(context: Context, key: String, extras: Intent.() -> Unit): Action = actionStartActivity(
    Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        data = "pennywise-widget://$key".toUri()
        extras()
    }
)

private fun openGoal(context: Context, goalId: Long) =
    openApp(context, "goal/$goalId") { putExtra(MainActivity.EXTRA_OPEN_GOAL_ID, goalId) }

private fun openGoals(context: Context, createGoal: Boolean = false) =
    openApp(context, if (createGoal) "goals/new" else "goals") {
        putExtra(MainActivity.EXTRA_OPEN_GOALS, true)
        putExtra(MainActivity.EXTRA_CREATE_GOAL, createGoal)
    }

/**
 * The goal's ring, like the in-app [com.pennywiseai.tracker.ui.components.GoalRing]:
 * round ends, with a gap between the saved arc and the track. Glance can't draw
 * arcs, so both layers are bitmaps; the track is drawn white and tinted by the
 * launcher, so it follows day/night even when this process hasn't.
 */
@Composable
private fun GoalRingImage(item: GoalWidgetItem, size: Dp, stroke: Dp) {
    val context = LocalContext.current
    // While amounts are hidden the ring is only its track: how full it is gives the figure away.
    val hidden = everyAmountHidden()
    val color = item.color.toColorOr(GlanceTheme.colors.primary.getColor(context)).toArgb()
    val fraction = shownFraction(item.fraction, hidden).coerceIn(0f, 1f)
    // The gap, as an angle: a stroke's width (the two round caps) plus half of it as air.
    val gap = if (fraction in 0.001f..0.999f) Math.toDegrees(1.5 * stroke.value / ((size.value - stroke.value) / 2)).toFloat() / 360f else 0f
    Box(modifier = GlanceModifier.size(size)) {
        Image(
            provider = ImageProvider(renderArc(context, fraction + gap, 1f - gap, android.graphics.Color.WHITE, size, stroke)),
            contentDescription = null,
            colorFilter = ColorFilter.tint(GlanceTheme.colors.surfaceVariant),
            modifier = GlanceModifier.size(size),
        )
        Image(
            provider = ImageProvider(renderArc(context, 0f, fraction, color, size, stroke)),
            contentDescription = if (hidden) {
                context.getString(R.string.widget_goal_progress_hidden)
            } else {
                context.latinString(R.string.goals_ring_description, item.percent)
            },
            modifier = GlanceModifier.size(size),
        )
    }
}

/** The goal's "40%", or [AmountPrivacy.MASK] while amounts are hidden. */
@Composable
private fun goalPercent(item: GoalWidgetItem): String =
    if (everyAmountHidden()) AmountPrivacy.MASK else LocalContext.current.latinString(R.string.budgets_percent, item.percent)

/** An arc of a ring from [from] to [to] (fractions of a turn from 12 o'clock), on a transparent bitmap. */
private fun renderArc(context: Context, from: Float, to: Float, color: Int, size: Dp, stroke: Dp): Bitmap {
    val density = context.resources.displayMetrics.density
    val px = (size.value * density).roundToInt().coerceAtLeast(1)
    val strokePx = stroke.value * density
    val bitmap = createBitmap(px, px)
    if (to <= from) return bitmap
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
        strokeCap = Paint.Cap.ROUND
        this.color = color
    }
    val inset = strokePx / 2f
    Canvas(bitmap).drawArc(RectF(inset, inset, px - inset, px - inset), -90f + 360f * from, 360f * (to - from), false, paint)
    return bitmap
}

/** 2×2: one chosen goal — ring with %, name, and "JD 9,600 left · 5 mo". */
class GoalWidget : GlanceAppWidget() {

    // The ring takes whatever the two lines under it leave.
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val initial = loadGoals(context)
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val privacy = WidgetPrivacy.load(context)
        provideContent {
            val items by observeGoals(context, initial)
            val chosenId = currentState<Preferences>()[GOAL_WIDGET_GOAL_ID]
            WidgetRoot(privacy) { Content(singleGoalState(items, chosenId), appWidgetId) }
        }
    }

    @Composable
    private fun Content(state: SingleGoalState, appWidgetId: Int) {
        val context = LocalContext.current
        val tap = when (state) {
            is SingleGoalState.Shown -> openGoal(context, state.item.id)
            SingleGoalState.Removed -> actionStartActivity(
                Intent(context, GoalWidgetConfigActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    data = "pennywise-widget://configure/$appWidgetId".toUri()
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                }
            )
            SingleGoalState.NoGoals -> openGoals(context, createGoal = true)
            SingleGoalState.NotBuilt -> openGoals(context)
        }
        Box(
            modifier = GlanceModifier
                .fillMaxSize()
                .widgetSurface()
                .padding(WidgetDefaults.padding)
                .clickable(tap),
            contentAlignment = Alignment.Center,
        ) {
            when (state) {
                is SingleGoalState.Shown -> Goal(state.item)
                SingleGoalState.Removed -> WidgetEmptyState(
                    context.getString(R.string.widget_goal_removed), context.getString(R.string.widget_goal_removed_hint)
                )
                SingleGoalState.NoGoals -> GoalsEmpty()
                SingleGoalState.NotBuilt -> WidgetTitle(context.getString(R.string.goals_section_title))
            }
        }
    }

    @Composable
    private fun Goal(item: GoalWidgetItem) {
        val size = LocalSize.current
        val ring = minOf(size.width, size.height - GOAL_TEXT * textGrowth()) - WidgetDefaults.padding * 2
        val big = ring >= BIG_RING
        // Centred, so it reads the same both ways; only the text inside needs the app's language.
        Column(
            modifier = GlanceModifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val ringSize = ring.coerceIn(Dimensions.Component.goalRing, Dimensions.Component.goalRingLarge)
            Box(contentAlignment = Alignment.Center) {
                GoalRingImage(item, ringSize, if (big) Dimensions.Component.goalRingLargeStroke else Dimensions.Component.goalRingStroke)
                Text(
                    text = goalPercent(item),
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = if (big) Typography.headlineSmall.fontSize else Typography.labelMedium.fontSize,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
            Spacer(GlanceModifier.height(Spacing.sm))
            Text(
                text = item.name,
                maxLines = 1,
                style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = Typography.titleMedium.fontSize, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
            )
            WidgetText(
                text = inAppDirection(item.shownLine(short = true, hidden = everyAmountHidden())),
                maxLines = 1,
                style = TextStyle(color = PennyWiseWidgetTheme.goalToneColor(item.shownTone(everyAmountHidden())), fontSize = Typography.bodySmall.fontSize, textAlign = TextAlign.Center),
            )
        }
    }

    private companion object {
        /** The name and the status line under the ring, with the gap above them. */
        val GOAL_TEXT = 52.dp
        /** From here the ring is a hero: the large stroke and a headline percent. */
        val BIG_RING = 88.dp
    }
}

/** No goals yet: say so, with a button straight to "New goal". */
@Composable
private fun GoalsEmpty() {
    val context = LocalContext.current
    WidgetEmptyState(
        title = context.getString(R.string.widget_goals_empty),
        hint = context.getString(R.string.widget_goals_empty_hint_target),
        button = context.getString(R.string.goals_empty_action),
        onButton = openGoals(context, createGoal = true),
    )
}

/** 4×2: up to three goals, soonest due first (Reached last), with a "+" for "New goal". */
class GoalsListWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val initial = loadGoals(context)
        val privacy = WidgetPrivacy.load(context)
        provideContent {
            val items by observeGoals(context, initial)
            WidgetRoot(privacy) { Content(items) }
        }
    }

    @Composable
    private fun Content(items: List<GoalWidgetItem>?) {
        val context = LocalContext.current
        // The 48dp header and rows carry their own air, so the frame is only tight vertically.
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .widgetSurface()
                .padding(horizontal = WidgetDefaults.padding, vertical = Spacing.xs)
                .clickable(openGoals(context)),
        ) {
            WidgetHeader(
                title = context.getString(R.string.goals_section_title),
                add = openGoals(context, createGoal = true),
                addDescription = context.getString(R.string.goals_new),
            )
            if (items == null) {
                // The header alone, not a "No goals yet" that may be false.
            } else if (items.isEmpty()) {
                GoalsEmpty()
            } else {
                // Only as many 48dp rows as fit under the 48dp header, so a short
                // widget never cuts one in half (a standard 4×2 fits all three).
                // What's left over goes to the rows, so one or two goals fill the
                // widget with bigger rings rather than sitting on top of a gap.
                val room = LocalSize.current.height - Dimensions.Component.minTouchTarget - Spacing.xs * 2
                val rows = (room.value / Dimensions.Component.minTouchTarget.value).toInt().coerceIn(1, GOALS_WIDGET_MAX)
                val shown = items.take(rows)
                val rowHeight = maxOf(room / shown.size, Dimensions.Component.minTouchTarget)
                shown.forEach { GoalRow(it, rowHeight, LocalSize.current.width) }
            }
        }
    }

    @Composable
    private fun GoalRow(item: GoalWidgetItem, height: Dp, width: Dp) {
        val context = LocalContext.current
        // The ring grows into the row's height, but never at the cost of the name and status.
        val roomyRing = minOf(height - Spacing.md, ROOMY_RING_MAX, width - WidgetDefaults.padding * 2 - Spacing.md - ROW_TEXT_MIN)
        val roomy = height >= ROOMY_ROW && roomyRing >= ROOMY_RING_MIN
        val ring = if (roomy) roomyRing else ROW_RING
        // One goal alone on a 4×2 reads as the 2×2 does: a hero ring and a title-size name.
        val hero = ring >= HERO_RING
        WidgetRow(
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(height)
                .clickable(openGoal(context, item.id)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            item {
                // A roomy ring carries its own percent, as the 2×2 does.
                Box(contentAlignment = Alignment.Center) {
                    GoalRingImage(
                        item,
                        ring,
                        when {
                            hero -> Dimensions.Component.goalRingLargeStroke
                            roomy -> Dimensions.Component.goalRingStroke
                            else -> ROW_RING_STROKE
                        }
                    )
                    if (roomy) {
                        Text(
                            text = goalPercent(item),
                            style = TextStyle(
                                color = GlanceTheme.colors.onSurface,
                                fontSize = if (hero) Typography.headlineSmall.fontSize else Typography.labelLarge.fontSize,
                                fontWeight = FontWeight.Bold,
                            ),
                        )
                    }
                }
            }
            item { Spacer(GlanceModifier.width(if (roomy) Spacing.md else Spacing.smd)) }
            item {
                Column(modifier = GlanceModifier.defaultWeight(), horizontalAlignment = startAlignment()) {
                    Text(
                        text = item.name,
                        maxLines = 1,
                        style = TextStyle(
                            color = GlanceTheme.colors.onSurface,
                            fontSize = when {
                                hero -> Typography.titleLarge.fontSize
                                roomy -> Typography.titleMedium.fontSize
                                else -> Typography.bodyMedium.fontSize
                            },
                            fontWeight = if (roomy) FontWeight.Bold else FontWeight.Medium,
                            textAlign = startTextAlign(),
                        ),
                    )
                    WidgetLabel(
                        item.shownLine(short = false, hidden = everyAmountHidden()),
                        color = PennyWiseWidgetTheme.goalToneColor(item.shownTone(everyAmountHidden()))
                    )
                }
            }
            if (!roomy) {
                item { Spacer(GlanceModifier.width(Spacing.sm)) }
                item {
                    Text(
                        text = goalPercent(item),
                        style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = Typography.labelLarge.fontSize, fontWeight = FontWeight.Bold),
                    )
                }
            }
        }
    }

    private companion object {
        val ROW_RING = Dimensions.Icon.large
        val ROW_RING_STROKE = Dimensions.Component.goalRingSmallStroke
        /** A row this tall (one or two goals on a 4×2) gets the big ring and title. */
        val ROOMY_ROW = 64.dp
        val ROOMY_RING_MAX = Dimensions.Component.goalRingLarge * 3 / 4
        /** Smallest ring that still holds its percent; narrower rows keep the compact layout. */
        val ROOMY_RING_MIN = 56.dp
        /** Width kept for the goal's name and status line beside a roomy ring. */
        val ROW_TEXT_MIN = 120.dp
        val HERO_RING = 96.dp
    }
}

/** Both goal widgets refresh their shared snapshot on each update period and when first added. */
private fun refreshGoalWidgets(context: Context) = GoalWidgetUpdateWorker.enqueueOneShot(context)

class GoalWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = GoalWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        refreshGoalWidgets(context)
    }
}

class GoalsListWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = GoalsListWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        refreshGoalWidgets(context)
    }
}
