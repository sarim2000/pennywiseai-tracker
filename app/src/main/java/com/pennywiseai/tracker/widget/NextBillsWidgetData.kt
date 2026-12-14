package com.pennywiseai.tracker.widget

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pennywiseai.tracker.domain.spending.Bill
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.time.LocalDate

@Serializable
data class NextBillItem(
    val name: String = "",
    val amount: String = "0",
    val currency: String = "",
    val dueEpochDay: Long = 0,
) {
    val amountValue: BigDecimal get() = amount.toBigDecimalOrNull() ?: BigDecimal.ZERO
}

@Serializable
data class NextBillsSnapshot(
    val asOfEpochDay: Long = 0,
    val items: List<NextBillItem> = emptyList(),
) {
    val isBuilt: Boolean get() = asOfEpochDay != 0L
}

const val NEXT_BILLS_MAX = 3

fun nextBills(bills: List<Bill>, max: Int = NEXT_BILLS_MAX): List<NextBillItem> =
    bills.sortedBy { it.dueDate }
        .distinctBy { it.source to it.seriesId }
        .take(max)
        .map {
            NextBillItem(
                name = it.name,
                amount = it.amount.amount.toPlainString(),
                currency = it.amount.currency,
                dueEpochDay = it.dueDate.toEpochDay(),
            )
        }

private val Context.nextBillsWidgetDataStore by preferencesDataStore(name = "widget_next_bills")

object NextBillsWidgetDataStore {
    private val DATA = stringPreferencesKey("next_bills_json")
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(snapshot: NextBillsSnapshot): String = json.encodeToString(NextBillsSnapshot.serializer(), snapshot)

    fun decode(raw: String?): NextBillsSnapshot =
        raw?.let { runCatching { json.decodeFromString(NextBillsSnapshot.serializer(), it) }.getOrNull() } ?: NextBillsSnapshot()

    fun getData(context: Context): Flow<NextBillsSnapshot> =
        context.nextBillsWidgetDataStore.data.map { decode(it[DATA]) }

    suspend fun update(context: Context, snapshot: NextBillsSnapshot) {
        context.nextBillsWidgetDataStore.edit { it[DATA] = encode(snapshot) }
    }
}
