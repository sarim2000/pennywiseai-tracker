package com.pennywiseai.tracker.widget

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pennywiseai.tracker.data.preferences.blankOnCorruption
import com.pennywiseai.tracker.domain.spending.SafeToSpendState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.time.LocalDate

/** Home's Safe to spend headline as the widget draws it, all in [currency]. The default is a snapshot not built yet. */
@Serializable
data class SafeToSpendSnapshot(
    /** The day it was worked out; it changes the snapshot each day even when the figures don't. */
    val asOfEpochDay: Long = 0,
    /** False when there is no account with a balance to count. */
    val hasAccounts: Boolean = false,
    /** Plain decimals, e.g. "820". [perDay] is null when nothing is left. */
    val amount: String = "0",
    val perDay: String? = null,
    val currency: String = "",
    /** The budget, not the balance, sets [amount]. */
    val isCapped: Boolean = false,
    val periodEndEpochDay: Long = 0,
    /** Cards whose bill isn't set aside yet, so the figure may be too high. */
    val cardsNeedingBill: Int = 0,
) {
    val isBuilt: Boolean get() = asOfEpochDay != 0L
    val amountValue: BigDecimal get() = amount.toBigDecimalOrNull() ?: BigDecimal.ZERO
    val perDayValue: BigDecimal? get() = perDay?.toBigDecimalOrNull()
}

/** [state] (null: no account to count) as the widget keeps it. Other currencies stay on Home's sheet, never added in. */
internal fun safeToSpendSnapshot(state: SafeToSpendState?, today: LocalDate): SafeToSpendSnapshot =
    if (state == null) SafeToSpendSnapshot(asOfEpochDay = today.toEpochDay())
    else SafeToSpendSnapshot(
        asOfEpochDay = today.toEpochDay(),
        hasAccounts = true,
        amount = state.primary.amount.toPlainString(),
        perDay = state.primary.perDay?.toPlainString(),
        currency = state.primary.currency,
        isCapped = state.primary.isCapped,
        periodEndEpochDay = state.periodEnd.toEpochDay(),
        cardsNeedingBill = state.cardsNeedingBill.size,
    )

private val Context.safeToSpendWidgetDataStore by preferencesDataStore(name = "widget_safe_to_spend", corruptionHandler = blankOnCorruption)

object SafeToSpendWidgetDataStore {
    private val DATA = stringPreferencesKey("safe_to_spend_json")
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(snapshot: SafeToSpendSnapshot): String = json.encodeToString(SafeToSpendSnapshot.serializer(), snapshot)

    /** A missing or unreadable snapshot reads as not built yet. */
    fun decode(raw: String?): SafeToSpendSnapshot =
        raw?.let { runCatching { json.decodeFromString(SafeToSpendSnapshot.serializer(), it) }.getOrNull() } ?: SafeToSpendSnapshot()

    fun getData(context: Context): Flow<SafeToSpendSnapshot> =
        context.safeToSpendWidgetDataStore.data.map { decode(it[DATA]) }

    suspend fun update(context: Context, snapshot: SafeToSpendSnapshot) {
        context.safeToSpendWidgetDataStore.edit { it[DATA] = encode(snapshot) }
    }
}
