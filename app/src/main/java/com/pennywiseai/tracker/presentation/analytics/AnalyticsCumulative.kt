package com.pennywiseai.tracker.presentation.analytics

import androidx.compose.ui.graphics.Color
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.data.database.entity.expandWithChildren
import com.pennywiseai.tracker.data.repository.LinkedTransactionSummary
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.presentation.common.TransactionTypeFilter
import com.pennywiseai.tracker.presentation.common.buildProfileAccountKeys
import com.pennywiseai.tracker.presentation.common.filterTransactionsByProfile
import com.pennywiseai.tracker.ui.components.BalancePoint
import com.pennywiseai.tracker.utils.countingTransferPairsOnce
import com.pennywiseai.tracker.utils.forTotals
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

data class CumulativeSeriesState(
    val series: List<MultiSeriesLine> = emptyList(),
    val singleType: TransactionTypeFilter? = null,
    val isLoading: Boolean = true,
    val isPrivacyLocked: Boolean = false
)

private val CUMULATIVE_SERIES_ORDER = listOf(
    TransactionTypeFilter.EXPENSE,
    TransactionTypeFilter.INCOME,
    TransactionTypeFilter.INVESTMENT,
    TransactionTypeFilter.CREDIT,
    TransactionTypeFilter.SPENDING,
    TransactionTypeFilter.TRANSFER
)

internal fun cumulativeSeriesLabel(type: TransactionTypeFilter): String = when (type) {
    TransactionTypeFilter.EXPENSE -> "Expense"
    TransactionTypeFilter.INCOME -> "Income"
    TransactionTypeFilter.INVESTMENT -> "Investments"
    TransactionTypeFilter.CREDIT -> "Credit"
    TransactionTypeFilter.SPENDING -> "Spending"
    TransactionTypeFilter.TRANSFER -> "Transfer"
    TransactionTypeFilter.ALL -> "Expense"
}

internal fun cumulativeSeriesColor(type: TransactionTypeFilter): Color = when (type) {
    TransactionTypeFilter.ALL, TransactionTypeFilter.EXPENSE -> Color(0xFF6750A4)
    TransactionTypeFilter.INCOME -> Color(0xFF4CAF50)
    TransactionTypeFilter.INVESTMENT -> Color(0xFF9E9E9E)
    TransactionTypeFilter.CREDIT -> Color(0xFF009688)
    TransactionTypeFilter.SPENDING -> Color(0xFFFF9800)
    TransactionTypeFilter.TRANSFER -> Color(0xFFB0BEC5)
}

internal suspend fun buildCumulativeSeries(
    rows: List<TransactionWithSplits>,
    period: TimePeriod,
    activeRange: Pair<LocalDate, LocalDate>,
    typesFilter: Set<TransactionTypeFilter>,
    selectedCurrency: String,
    isUnified: Boolean,
    accountsFilter: Set<String>?,
    tagsFilter: Set<String>?,
    categoriesFilter: Set<String>?,
    profileId: Long?,
    balances: List<AccountBalanceEntity>,
    linkMap: Map<Long, LinkedTransactionSummary>,
    tagMap: Map<Long, List<String>>,
    allCategories: List<CategoryEntity>,
    hiddenAccountKeys: Set<String>,
    isIncomeMasked: Boolean,
    convertAmountOrNull: suspend (BigDecimal, String, String) -> BigDecimal?,
    today: LocalDateTime = LocalDateTime.now()
): CumulativeSeriesState {
    val categoryFilterSet = categoriesFilter?.let { allCategories.expandWithChildren(it.toList()) }

    val selectedTypesAreSensitiveOnly = typesFilter.isNotEmpty() && typesFilter.all {
        it == TransactionTypeFilter.INCOME || it == TransactionTypeFilter.INVESTMENT
    }
    val selectedCategoriesAreSensitiveOnly = !categoriesFilter.isNullOrEmpty() && categoriesFilter.all { name ->
        allCategories.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?.let { it.isIncome || it.isInvestment } == true
    }
    if (isIncomeMasked && (selectedTypesAreSensitiveOnly || selectedCategoriesAreSensitiveOnly)) {
        return CumulativeSeriesState(
            series = emptyList(),
            singleType = typesFilter.singleOrNull(),
            isLoading = false,
            isPrivacyLocked = true
        )
    }

    val effectiveEndDate = minOf(activeRange.second, today.toLocalDate())
    val windowStart = activeRange.first.atStartOfDay()
    val windowEnd = if (effectiveEndDate == today.toLocalDate()) {
        today
    } else {
        effectiveEndDate.atTime(23, 59, 59)
    }

    val profileKeys = buildProfileAccountKeys(balances)
    val keptIds = filterTransactionsByProfile(
        rows.map { it.transaction },
        profileId,
        profileKeys
    ).mapTo(HashSet()) { it.id }

    val scopedRows = rows.filter { tw ->
        val tx = tw.transaction
        val txDate = tx.dateTime.toLocalDate()
        if (txDate.isAfter(effectiveEndDate)) return@filter false
        val txAccountKey = "${tx.bankName}_${tx.accountNumber}"
        val matchesAccount = accountsFilter.isNullOrEmpty() || txAccountKey in accountsFilter
        val matchesTag = tagsFilter.isNullOrEmpty() || (tagMap[tx.id]?.any { it in tagsFilter } == true)
        val matchesCat = categoryFilterSet == null || tw.getAmountByCategory().keys
            .map { it.ifEmpty { "Others" } }
            .any { it in categoryFilterSet }
        tx.id in keptIds &&
            txAccountKey !in hiddenAccountKeys &&
            matchesAccount &&
            matchesTag &&
            matchesCat
    }

    val isAll = typesFilter.isEmpty() || TransactionTypeFilter.ALL in typesFilter
    val targetTypes = if (isAll) {
        CUMULATIVE_SERIES_ORDER
    } else {
        CUMULATIVE_SERIES_ORDER.filter { it in typesFilter }
    }.filterNot {
        isIncomeMasked && (it == TransactionTypeFilter.INCOME || it == TransactionTypeFilter.INVESTMENT)
    }

    if (targetTypes.isEmpty()) {
        return CumulativeSeriesState(
            series = emptyList(),
            singleType = null,
            isLoading = false,
            isPrivacyLocked = isIncomeMasked
        )
    }

    val singleType = if (!isAll && typesFilter.size == 1) targetTypes.singleOrNull() else null

    val currency = selectedCurrency.ifEmpty { "INR" }

    val resultLines = mutableListOf<MultiSeriesLine>()

    for (seriesType in targetTypes) {
        val points = buildSingleCumulativeSeries(
            scopedRows = scopedRows,
            seriesType = seriesType,
            period = period,
            windowStart = windowStart,
            windowEnd = windowEnd,
            categoryFilterSet = categoryFilterSet,
            selectedCurrency = currency,
            isUnified = isUnified,
            linkMap = linkMap,
            allCategories = allCategories,
            isIncomeMasked = isIncomeMasked,
            convertAmountOrNull = convertAmountOrNull
        )
        if (points.isNotEmpty()) {
            resultLines.add(
                MultiSeriesLine(
                    label = cumulativeSeriesLabel(seriesType),
                    points = points,
                    color = cumulativeSeriesColor(seriesType)
                )
            )
        }
    }

    return CumulativeSeriesState(
        series = resultLines,
        singleType = singleType,
        isLoading = false,
        isPrivacyLocked = false
    )
}

private suspend fun buildSingleCumulativeSeries(
    scopedRows: List<TransactionWithSplits>,
    seriesType: TransactionTypeFilter,
    period: TimePeriod,
    windowStart: LocalDateTime,
    windowEnd: LocalDateTime,
    categoryFilterSet: Set<String>?,
    selectedCurrency: String,
    isUnified: Boolean,
    linkMap: Map<Long, LinkedTransactionSummary>,
    allCategories: List<CategoryEntity>,
    isIncomeMasked: Boolean,
    convertAmountOrNull: suspend (BigDecimal, String, String) -> BigDecimal?
): List<BalancePoint> {
    val allowedTypes = seriesType.transactionTypes ?: emptySet()
    val netsRefunds = seriesType.netsRefunds
    val sensitiveCatNames = if (isIncomeMasked) {
        allCategories.filter { it.isIncome || it.isInvestment }.map { it.name }.toSet()
    } else emptySet()

    val signedEntries = mutableListOf<Pair<TransactionEntity, BigDecimal>>()

    // Keep transfer pair deduplication consistent with analyticsRowsFor.
    val candidateRows = scopedRows.countingTransferPairsOnce { it.transaction }

    for (tw in candidateRows) {
        val rawTx = tw.transaction
        if (rawTx.excludedFromAnalytics) continue
        if (!isUnified && !rawTx.currency.equals(selectedCurrency, ignoreCase = true)) continue

        val isRefund = rawTx.transactionType == TransactionType.INCOME &&
            rawTx.budgetImpactType == BudgetImpactType.DEDUCT_SPENT

        val matchesType = rawTx.transactionType in allowedTypes
        val includeAsRefund = netsRefunds && isRefund
        val excludeRefundFromIncome = seriesType == TransactionTypeFilter.INCOME && isRefund

        if ((!matchesType && !includeAsRefund) || excludeRefundFromIncome) continue

        if (isIncomeMasked) {
            if (rawTx.transactionType == TransactionType.INCOME || rawTx.transactionType == TransactionType.INVESTMENT) {
                continue
            }
            if (rawTx.category in sensitiveCatNames) continue
        }

        // Compute effective amount before category-split extraction.
        val effectiveTxWithSplits: TransactionWithSplits? = if (rawTx.amount < BigDecimal.ZERO) {
            // Preserve explicit negative adjustments (e.g. negative investment reversal)
            tw
        } else {
            tw.forTotals()
        }
        if (effectiveTxWithSplits == null) continue

        val tx = effectiveTxWithSplits.transaction
        val summary = linkMap[tx.id]

        val baseAmount: BigDecimal = if (includeAsRefund) {
            val refundAmt = if (summary != null) summary.netIncome(tx.amount) else tx.amount
            if (categoryFilterSet != null) {
                val refundCat = (tx.budgetCategory ?: "").ifEmpty { "Others" }
                if (refundCat !in categoryFilterSet) continue
            }
            refundAmt.negate()
        } else {
            if (categoryFilterSet != null) {
                val byCat = effectiveTxWithSplits.getAmountByCategory(summary)
                byCat.entries
                    .filter { (cat, _) -> cat.ifEmpty { "Others" } in categoryFilterSet }
                    .fold(BigDecimal.ZERO) { acc, (_, amt) -> acc + amt }
            } else if (summary != null) {
                when (tx.transactionType) {
                    TransactionType.INCOME -> summary.netIncome(tx.amount)
                    TransactionType.EXPENSE, TransactionType.CREDIT ->
                        summary.netExpense(tx.amount).coerceAtLeast(BigDecimal.ZERO)
                    else -> tx.amount
                }
            } else {
                tx.amount
            }
        }

        if (baseAmount.compareTo(BigDecimal.ZERO) == 0) continue

        val finalAmount = if (isUnified) {
            convertAmountOrNull(baseAmount, tx.currency, selectedCurrency) ?: continue
        } else {
            baseAmount
        }

        if (finalAmount.compareTo(BigDecimal.ZERO) == 0) continue
        signedEntries.add(tx to finalAmount)
    }

    if (signedEntries.isEmpty()) return emptyList()

    signedEntries.sortWith(compareBy<Pair<TransactionEntity, BigDecimal>> { it.first.dateTime }.thenBy { it.first.id })

    if (period == TimePeriod.ALL) {
        val firstTxTime = signedEntries.first().first.dateTime
        val dayStart = firstTxTime.toLocalDate().atStartOfDay()
        val anchorStart = if (firstTxTime.isAfter(dayStart)) dayStart else firstTxTime.minusMinutes(1)

        val points = ArrayList<BalancePoint>(signedEntries.size + 2)
        points.add(BalancePoint(timestamp = anchorStart, balance = BigDecimal.ZERO, currency = selectedCurrency))

        var runningTotal = BigDecimal.ZERO
        for ((tx, delta) in signedEntries) {
            runningTotal += delta
            points.add(BalancePoint(timestamp = tx.dateTime, balance = runningTotal, currency = selectedCurrency))
        }

        val endAnchor = if (windowEnd.isAfter(signedEntries.last().first.dateTime)) windowEnd else signedEntries.last().first.dateTime
        if (endAnchor.isAfter(points.last().timestamp)) {
            points.add(BalancePoint(timestamp = endAnchor, balance = runningTotal, currency = selectedCurrency))
        }
        return points
    }

    var baseline = BigDecimal.ZERO
    val inWindow = mutableListOf<Pair<TransactionEntity, BigDecimal>>()
    for (entry in signedEntries) {
        val ts = entry.first.dateTime
        if (ts.isBefore(windowStart)) {
            baseline += entry.second
        } else if (!ts.isAfter(windowEnd)) {
            inWindow.add(entry)
        }
    }

    if (baseline.compareTo(BigDecimal.ZERO) == 0 && inWindow.isEmpty()) {
        return emptyList()
    }

    val points = ArrayList<BalancePoint>(inWindow.size + 2)
    points.add(BalancePoint(timestamp = windowStart, balance = baseline, currency = selectedCurrency))

    var runningTotal = baseline
    for ((tx, delta) in inWindow) {
        runningTotal += delta
        points.add(BalancePoint(timestamp = tx.dateTime, balance = runningTotal, currency = selectedCurrency))
    }

    if (windowEnd.isAfter(points.last().timestamp)) {
        points.add(BalancePoint(timestamp = windowEnd, balance = runningTotal, currency = selectedCurrency))
    }
    return points
}
