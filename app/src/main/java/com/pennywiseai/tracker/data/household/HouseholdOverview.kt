package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdBudgetEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import com.pennywiseai.tracker.utils.Money
import com.pennywiseai.tracker.utils.sumByCurrency
import java.math.BigDecimal
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/** Household category and budget uids derived from what they name, so two phones creating one write one row. */
object HouseholdCategories {
    /** The household category a local category of this name feeds by default: "Groceries" and "groceries" are one. */
    fun uidFor(name: String): String = derived("category/${name.trim().lowercase(Locale.ROOT)}")

    /** The one budget line for a household category in a currency. */
    fun budgetUid(categoryUid: String, currency: String): String = derived("budget/$categoryUid/$currency")

    private fun derived(key: String) = UUID.nameUUIDFromBytes("pennywise-household/$key".toByteArray(Charsets.UTF_8)).toString()
}

/** One line of the household month: spending in one category and currency, with its limit when one is set. */
data class HouseholdLine(
    /** Null for entries without a household category. */
    val categoryUid: String?,
    val currency: String,
    /** What counts: suggested duplicates are left out until someone settles them. */
    val spent: BigDecimal,
    val budget: HouseholdBudgetEntity?,
    /** Every live entry behind the line this month, newest first, suggested duplicates included. */
    val entries: List<HouseholdEntryEntity>
) {
    val left: BigDecimal? get() = budget?.amount?.subtract(spent)
}

data class HouseholdMonth(
    /** Per currency, over budgeted lines only; never one blended figure. */
    val left: Map<String, Money>,
    val spent: Map<String, Money>,
    val lines: List<HouseholdLine>,
    /** Entries not counted because they look like another member's report of the same debit. */
    val suggestedDuplicates: Set<String>
)

/**
 * "Ours left this month" from the household tables alone (never personal ones),
 * so it reads the same on every phone. Months follow the household time zone.
 * My [unsent] entries (held for a tap, or waiting out a delay) aren't counted:
 * the partner doesn't have them yet, and "Mine" can still take them back.
 */
object HouseholdOverview {

    fun month(
        entries: List<HouseholdEntryEntity>,
        budgets: List<HouseholdBudgetEntity>,
        zone: ZoneId,
        now: Long,
        unsent: Set<String> = emptySet()
    ): HouseholdMonth {
        val month = YearMonth.from(Instant.ofEpochMilli(now).atZone(zone))
        val start = month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val live = entries.filter { !it.tombstone && it.uid !in unsent }
        val waiting = waiting(live)
        val thisMonth = live.filter { it.occurredAt in start until end }
        val counted = thisMonth.filter { it.uid !in waiting }
        val liveBudgets = budgets.filter { !it.tombstone }.associateBy { it.categoryUid to it.currency }
        val byLine = thisMonth.groupBy { it.householdCategoryUid to it.currency }
        val lines = (liveBudgets.keys + byLine.keys).map { key ->
            val behind = byLine[key].orEmpty()
            HouseholdLine(
                categoryUid = key.first,
                currency = key.second,
                spent = behind.filter { it.uid !in waiting }.fold(BigDecimal.ZERO) { sum, e -> sum + e.amount },
                budget = liveBudgets[key],
                entries = behind.sortedByDescending { it.occurredAt }
            )
        }.sortedWith(compareBy<HouseholdLine> { it.budget == null }.thenByDescending { it.spent })
        return HouseholdMonth(
            left = lines.filter { it.budget != null }.sumByCurrency({ it.currency }, { it.left!! }),
            spent = counted.sumByCurrency({ it.currency }, { it.amount }),
            lines = lines,
            suggestedDuplicates = waiting.filterTo(HashSet()) { uid -> thisMonth.any { it.uid == uid } }
        )
    }

    /** Of each suggested duplicate pair among [live] entries, the later report, which waits; both phones pick the same one. */
    fun waiting(live: List<HouseholdEntryEntity>): Set<String> = JointFingerprint.suggestedDuplicates(live).mapTo(HashSet()) { (a, b) ->
        val (x, y) = live.first { it.uid == a } to live.first { it.uid == b }
        maxOf(x, y, compareBy<HouseholdEntryEntity> { it.occurredAt }.thenBy { it.uid }).uid
    }
}
