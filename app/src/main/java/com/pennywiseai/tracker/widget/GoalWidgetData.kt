package com.pennywiseai.tracker.widget

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pennywiseai.tracker.data.preferences.blankOnCorruption
import com.pennywiseai.tracker.data.repository.GoalProgress
import com.pennywiseai.tracker.domain.goals.GoalTone
import com.pennywiseai.tracker.domain.goals.fraction
import com.pennywiseai.tracker.domain.goals.percent
import com.pennywiseai.tracker.domain.goals.tone
import com.pennywiseai.tracker.ui.components.shortLine
import com.pennywiseai.tracker.ui.components.statusLine
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.inAppLanguage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.math.BigDecimal

/**
 * One goal as the goal widgets draw it (#914). Text is pre-built by the worker
 * (currency-tagged, translated) so the widgets never touch money math.
 */
@Serializable
data class GoalWidgetItem(
    val id: Long,
    val name: String,
    /** The goal's `#RRGGBB`; the widget falls back to the theme primary if malformed. */
    val color: String,
    val percent: Int,
    val fraction: Float,
    /** List row: "JD 1,920/mo · 5 months left", "Behind JD 2,000", "Reached", "Missed by JD X". */
    val line: String,
    /** 2×2: "JD 9,600 left · 5 mo", or Reached / Missed by. */
    val shortLine: String,
    val tone: GoalTone = GoalTone.NEUTRAL,
)

/**
 * [GoalWidgetItem.line] (or [short]: its shortLine) as a widget shows it: [AmountPrivacy.MASK] while
 * amounts are hidden, since "Reached", "Behind" or "Missed" gives the hidden progress away.
 */
fun GoalWidgetItem.shownLine(short: Boolean, hidden: Boolean): String = when {
    hidden -> AmountPrivacy.MASK
    short -> shortLine
    else -> line
}

/** [GoalWidgetItem.tone], neutral while amounts are hidden, for the same reason as [shownLine]. */
fun GoalWidgetItem.shownTone(hidden: Boolean): GoalTone = if (hidden) GoalTone.NEUTRAL else tone

/**
 * [context] is in the app's language ([inAppLanguage]): amounts are isolated
 * for Arabic and digits Latin, so "JD 40/شهر · تبقى 12 شهرًا" reads in order.
 */
fun GoalProgress.toWidgetItem(context: Context): GoalWidgetItem {
    val money = { amount: BigDecimal, currency: String -> widgetMoney(context, amount, currency) }
    return GoalWidgetItem(
        id = goal.id,
        name = goal.name,
        color = goal.color,
        percent = percent(),
        fraction = fraction(),
        line = statusLine(context, money, latinDigits = true),
        shortLine = shortLine(context, money, latinDigits = true),
        tone = tone(),
    )
}

/** What the 2×2 single-goal widget shows. */
sealed interface SingleGoalState {
    data class Shown(val item: GoalWidgetItem) : SingleGoalState
    /** The chosen goal was deleted or archived. */
    data object Removed : SingleGoalState
    data object NoGoals : SingleGoalState
    /** Nothing written yet, or it can't be read. */
    data object NotBuilt : SingleGoalState
}

/** Goals the 4×2 widget lists: the snapshot is already soonest due first, Reached last. */
const val GOALS_WIDGET_MAX = 3

/**
 * [items] are the non-archived goals in display order; [chosenId] is the goal
 * picked when the widget was added (null if it never was: show the first).
 */
fun singleGoalState(items: List<GoalWidgetItem>?, chosenId: Long?): SingleGoalState = when {
    items == null -> SingleGoalState.NotBuilt
    chosenId != null -> items.firstOrNull { it.id == chosenId }?.let { SingleGoalState.Shown(it) } ?: SingleGoalState.Removed
    items.isEmpty() -> SingleGoalState.NoGoals
    else -> SingleGoalState.Shown(items.first())
}

private val Context.goalWidgetDataStore by preferencesDataStore(name = "widget_goals_data", corruptionHandler = blankOnCorruption)

/** Snapshot of every non-archived goal, shared by both goal widgets. */
object GoalWidgetDataStore {
    private val DATA = stringPreferencesKey("goals_json")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(GoalWidgetItem.serializer())

    fun encode(items: List<GoalWidgetItem>): String = json.encodeToString(serializer, items)

    /** Null until the worker has written a snapshot, or when it can't be read: not the same as no goals. */
    fun decode(raw: String?): List<GoalWidgetItem>? =
        raw?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }

    fun getData(context: Context): Flow<List<GoalWidgetItem>?> =
        context.goalWidgetDataStore.data.map { decode(it[DATA]) }
            // A failed read shows the unbuilt widget instead of killing the Glance session.
            .catch { emit(null) }

    suspend fun update(context: Context, items: List<GoalWidgetItem>) {
        context.goalWidgetDataStore.edit { it[DATA] = encode(items) }
    }
}
