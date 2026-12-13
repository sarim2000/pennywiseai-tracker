package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.dao.SubscriptionDao
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.dao.TransactionSplitDao
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.data.model.CategorySpending
import com.pennywiseai.tracker.data.model.ChatContext
import com.pennywiseai.tracker.data.model.MonthSummary
import com.pennywiseai.tracker.data.model.QuickStats
import com.pennywiseai.tracker.data.model.SubscriptionSummary
import com.pennywiseai.tracker.data.model.TransactionSummary
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.TrackingOnlyAccountsStore
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.utils.countingTransferPairsOnce
import com.pennywiseai.tracker.utils.forTotals
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Repository for gathering AI chat context from financial data
 */
@Singleton
class AiContextRepository @Inject constructor(
    private val transactionDao: TransactionDao,
    private val subscriptionDao: SubscriptionDao,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val currencyConversionService: CurrencyConversionService,
    private val demoModeManager: com.pennywiseai.tracker.data.demo.DemoModeManager? = null,
    private val demoDataStore: com.pennywiseai.tracker.data.demo.DemoDataStore? = null,
    private val transactionLinkRepository: TransactionLinkRepository? = null,
    private val transactionSplitDao: TransactionSplitDao? = null,
    private val ignoredAccountsStore: IgnoredAccountsStore? = null,
    private val trackingOnlyAccountsStore: TrackingOnlyAccountsStore? = null
) {

    private suspend fun getTransactionsBetween(start: LocalDateTime, end: LocalDateTime): List<TransactionEntity> {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.transactions.value.filter {
                !it.isDeleted && it.duplicateOfId == null && it.dateTime >= start && it.dateTime <= end
            }
        }
        return transactionDao.getTransactionsBetweenDatesList(start, end)
    }

    private suspend fun getCountedTransactionsBetween(start: LocalDateTime, end: LocalDateTime): List<TransactionEntity> {
        val hiddenAccounts = (ignoredAccountsStore?.keys() ?: emptySet()) +
            (trackingOnlyAccountsStore?.keys() ?: emptySet())
        return getTransactionsBetween(start, end)
            .filter { tx ->
                val accountKey = "${tx.bankName}_${tx.accountNumber}"
                accountKey !in hiddenAccounts
            }
            .forTotals()
            .countingTransferPairsOnce { it }
    }

    private suspend fun getLinkedSummaryMap(): Map<Long, LinkedTransactionSummary> {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.observeLinkedSummaryMap().first()
        }
        return transactionLinkRepository?.observeLinkedSummaryMap()?.first() ?: emptyMap()
    }

    private suspend fun getSplitsByTransaction(): Map<Long, List<TransactionSplitEntity>> {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.splits.value
        }
        return transactionSplitDao?.observeSplitsForActiveTransactions()?.first()
            ?.groupBy { it.transactionId }
            ?: emptyMap()
    }

    private suspend fun getActiveSubscriptionsList(): List<SubscriptionEntity> {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.subscriptions.value.filter { it.state == SubscriptionState.ACTIVE }
        }
        return subscriptionDao.getSubscriptionsByStateList(SubscriptionState.ACTIVE)
    }

    /**
     * Gathers all financial context for AI chat in parallel
     */
    suspend fun getChatContext(): ChatContext = coroutineScope {
        val currentDate = LocalDate.now()
        val baseCurrency = userPreferencesRepository.baseCurrency.first()

        val monthSummaryDeferred = async { getMonthSummary(currentDate, baseCurrency) }
        val recentTransactionsDeferred = async { getRecentTransactions(currentDate, baseCurrency) }
        val activeSubscriptionsDeferred = async { getActiveSubscriptions(currentDate, baseCurrency) }
        val topCategoriesDeferred = async { getTopCategories(currentDate, baseCurrency) }
        val quickStatsDeferred = async { getQuickStats(currentDate, baseCurrency) }

        ChatContext(
            currentDate = currentDate,
            monthSummary = monthSummaryDeferred.await(),
            recentTransactions = recentTransactionsDeferred.await(),
            activeSubscriptions = activeSubscriptionsDeferred.await(),
            topCategories = topCategoriesDeferred.await(),
            quickStats = quickStatsDeferred.await()
        )
    }

    private suspend fun getMonthSummary(currentDate: LocalDate, baseCurrency: String): MonthSummary {
        val yearMonth = YearMonth.from(currentDate)
        val startOfMonth = yearMonth.atDay(1)
        val endOfMonth = yearMonth.atEndOfMonth()

        val transactions = getCountedTransactionsBetween(
            startOfMonth.atStartOfDay(),
            endOfMonth.atTime(23, 59, 59)
        )
        val linkMap = getLinkedSummaryMap()
        val countCreditAsExpense = userPreferencesRepository.countCreditCardAsExpense.first()

        var totalIncome = BigDecimal.ZERO
        var grossExpense = BigDecimal.ZERO
        var refundTotal = BigDecimal.ZERO
        var totalCredit = BigDecimal.ZERO
        var totalInvestment = BigDecimal.ZERO

        for (transaction in transactions) {
            val summary = linkMap[transaction.id]
            when (transaction.transactionType) {
                TransactionType.INCOME -> {
                    val net = (summary?.netIncome(transaction.amount) ?: transaction.amount)
                        .coerceAtLeast(BigDecimal.ZERO)
                    val converted = currencyConversionService.convertAmountOrNull(
                        amount = net,
                        fromCurrency = transaction.currency,
                        toCurrency = baseCurrency
                    ) ?: continue
                    if (transaction.budgetImpactType == BudgetImpactType.DEDUCT_SPENT) {
                        refundTotal = refundTotal.add(converted)
                    } else {
                        totalIncome = totalIncome.add(converted)
                    }
                }
                TransactionType.EXPENSE -> {
                    val net = summary?.netExpense(transaction.amount) ?: transaction.amount
                    if (net < BigDecimal.ZERO) {
                        val surplus = summary?.reimbursementEarnings(transaction.amount) ?: net.negate()
                        val converted = currencyConversionService.convertAmountOrNull(
                            amount = surplus,
                            fromCurrency = transaction.currency,
                            toCurrency = baseCurrency
                        ) ?: continue
                        totalIncome = totalIncome.add(converted)
                    } else {
                        val converted = currencyConversionService.convertAmountOrNull(
                            amount = net,
                            fromCurrency = transaction.currency,
                            toCurrency = baseCurrency
                        ) ?: continue
                        grossExpense = grossExpense.add(converted)
                    }
                }
                TransactionType.CREDIT -> {
                    val net = summary?.netExpense(transaction.amount) ?: transaction.amount
                    if (net < BigDecimal.ZERO) {
                        val surplus = summary?.reimbursementEarnings(transaction.amount) ?: net.negate()
                        val converted = currencyConversionService.convertAmountOrNull(
                            amount = surplus,
                            fromCurrency = transaction.currency,
                            toCurrency = baseCurrency
                        ) ?: continue
                        totalIncome = totalIncome.add(converted)
                    } else {
                        val converted = currencyConversionService.convertAmountOrNull(
                            amount = net,
                            fromCurrency = transaction.currency,
                            toCurrency = baseCurrency
                        ) ?: continue
                        totalCredit = totalCredit.add(converted)
                    }
                }
                TransactionType.TRANSFER -> Unit
                TransactionType.INVESTMENT -> {
                    val converted = currencyConversionService.convertAmountOrNull(
                        amount = transaction.amount,
                        fromCurrency = transaction.currency,
                        toCurrency = baseCurrency
                    ) ?: continue
                    totalInvestment = totalInvestment.add(converted)
                }
            }
        }

        val netExpenses = (grossExpense - refundTotal).coerceAtLeast(BigDecimal.ZERO)
        val totalExpense = if (countCreditAsExpense) netExpenses + totalCredit else netExpenses
        val separateCredit = if (countCreditAsExpense) BigDecimal.ZERO else totalCredit

        return MonthSummary(
            totalIncome = totalIncome,
            totalExpense = totalExpense,
            transactionCount = transactions.size,
            daysInMonth = yearMonth.lengthOfMonth(),
            currentDay = currentDate.dayOfMonth,
            totalInvestment = totalInvestment,
            totalCredit = separateCredit,
            countCreditCardAsExpense = countCreditAsExpense
        )
    }

    private suspend fun getRecentTransactions(currentDate: LocalDate, baseCurrency: String, days: Int = 14): List<TransactionSummary> {
        val startDate = currentDate.minusDays(days.toLong())

        val transactions = getTransactionsBetween(
            startDate.atStartOfDay(),
            currentDate.atTime(23, 59, 59)
        )

        return transactions
            .sortedByDescending { it.dateTime }
            .take(20)
            .mapNotNull { transaction ->
                val daysAgo = ChronoUnit.DAYS.between(
                    transaction.dateTime.toLocalDate(),
                    currentDate
                ).toInt()

                val convertedAmount = currencyConversionService.convertAmountOrNull(
                    amount = transaction.amount,
                    fromCurrency = transaction.currency,
                    toCurrency = baseCurrency
                ) ?: return@mapNotNull null

                TransactionSummary(
                    merchantName = transaction.merchantName,
                    amount = convertedAmount,
                    category = transaction.category,
                    daysAgo = daysAgo,
                    dateTime = transaction.dateTime,
                    transactionType = transaction.transactionType
                )
            }
    }

    private suspend fun getActiveSubscriptionsListItems(currentDate: LocalDate, baseCurrency: String): List<SubscriptionSummary> {
        return getActiveSubscriptionsList()
            .mapNotNull { subscription ->
                val daysUntilPayment = ChronoUnit.DAYS.between(
                    currentDate,
                    subscription.nextPaymentDate
                ).toInt()

                val convertedAmount = currencyConversionService.convertAmountOrNull(
                    amount = subscription.amount,
                    fromCurrency = subscription.currency,
                    toCurrency = baseCurrency
                ) ?: return@mapNotNull null

                SubscriptionSummary(
                    merchantName = subscription.merchantName,
                    amount = convertedAmount,
                    nextPaymentDays = daysUntilPayment
                )
            }
            .sortedBy { it.nextPaymentDays }
            .take(10)
    }

    private suspend fun getActiveSubscriptions(currentDate: LocalDate, baseCurrency: String): List<SubscriptionSummary> =
        getActiveSubscriptionsListItems(currentDate, baseCurrency)

    /** This month's spend in one category, for the chat's lookup tool (#170). Null = nothing found. */
    suspend fun getCategorySpending(category: String): CategorySpending? {
        val baseCurrency = userPreferencesRepository.baseCurrency.first()
        return getTopCategories(LocalDate.now(), baseCurrency, limit = Int.MAX_VALUE)
            .firstOrNull { it.category.equals(category, ignoreCase = true) }
    }

    private suspend fun getTopCategories(currentDate: LocalDate, baseCurrency: String, limit: Int = 5): List<CategorySpending> {
        val yearMonth = YearMonth.from(currentDate)
        val startOfMonth = yearMonth.atDay(1)
        val endOfMonth = yearMonth.atEndOfMonth()

        val transactions = getCountedTransactionsBetween(
            startOfMonth.atStartOfDay(),
            endOfMonth.atTime(23, 59, 59)
        )
        val linkMap = getLinkedSummaryMap()
        val splitsMap = getSplitsByTransaction()
        val countCreditAsExpense = userPreferencesRepository.countCreditCardAsExpense.first()

        val categoryTotals = mutableMapOf<String, BigDecimal>()
        val categoryCounts = mutableMapOf<String, Int>()
        var totalExpense = BigDecimal.ZERO

        for (transaction in transactions) {
            val isSpendType = transaction.transactionType == TransactionType.EXPENSE ||
                (countCreditAsExpense && transaction.transactionType == TransactionType.CREDIT)
            val isInvest = transaction.transactionType == TransactionType.INVESTMENT
            val isRefund = transaction.transactionType == TransactionType.INCOME &&
                transaction.budgetImpactType == BudgetImpactType.DEDUCT_SPENT

            if (!isSpendType && !isInvest && !isRefund) continue

            val summary = linkMap[transaction.id]
            if (isRefund) {
                val netRefund = (summary?.netIncome(transaction.amount) ?: transaction.amount)
                    .coerceAtLeast(BigDecimal.ZERO)
                val converted = currencyConversionService.convertAmountOrNull(
                    amount = netRefund,
                    fromCurrency = transaction.currency,
                    toCurrency = baseCurrency
                ) ?: continue
                val refundCat = (transaction.budgetCategory ?: "").ifEmpty { "Others" }
                categoryTotals[refundCat] = ((categoryTotals[refundCat] ?: BigDecimal.ZERO) - converted)
                    .coerceAtLeast(BigDecimal.ZERO)
                totalExpense = (totalExpense - converted).coerceAtLeast(BigDecimal.ZERO)
                continue
            }

            val txWithSplits = TransactionWithSplits(transaction, splitsMap[transaction.id].orEmpty())
            val byCategory = txWithSplits.getAmountByCategory(summary)
            for ((cat, rawAmt) in byCategory) {
                if (rawAmt <= BigDecimal.ZERO) continue
                val converted = currencyConversionService.convertAmountOrNull(
                    amount = rawAmt,
                    fromCurrency = transaction.currency,
                    toCurrency = baseCurrency
                ) ?: continue
                val categoryName = cat.ifEmpty { "Others" }
                categoryTotals[categoryName] = (categoryTotals[categoryName] ?: BigDecimal.ZERO) + converted
                categoryCounts[categoryName] = (categoryCounts[categoryName] ?: 0) + 1
                if (isSpendType) {
                    totalExpense = totalExpense.add(converted)
                }
            }
        }

        return categoryTotals.mapNotNull { (category, categoryTotal) ->
            val count = categoryCounts[category] ?: 0
            if (count == 0 && categoryTotal <= BigDecimal.ZERO) return@mapNotNull null
            val percentage = if (totalExpense > BigDecimal.ZERO) {
                categoryTotal.divide(totalExpense, 4, RoundingMode.HALF_UP)
                    .multiply(BigDecimal(100))
                    .toFloat()
                    .coerceAtMost(100f)
            } else 0f

            CategorySpending(
                category = category,
                amount = categoryTotal,
                percentage = percentage,
                transactionCount = count
            )
        }
            .sortedByDescending { it.amount }
            .take(limit)
    }

    private suspend fun getQuickStats(currentDate: LocalDate, baseCurrency: String): QuickStats {
        val yearMonth = YearMonth.from(currentDate)
        val startOfMonth = yearMonth.atDay(1)
        val endOfMonth = yearMonth.atEndOfMonth()

        val transactions = getCountedTransactionsBetween(
            startOfMonth.atStartOfDay(),
            endOfMonth.atTime(23, 59, 59)
        )
        val linkMap = getLinkedSummaryMap()
        val countCreditAsExpense = userPreferencesRepository.countCreditCardAsExpense.first()

        val expenses = transactions.filter {
            it.transactionType == TransactionType.EXPENSE ||
                (countCreditAsExpense && it.transactionType == TransactionType.CREDIT)
        }
        val refundTotal = transactions
            .filter { it.transactionType == TransactionType.INCOME && it.budgetImpactType == BudgetImpactType.DEDUCT_SPENT }
            .mapNotNull { tx ->
                val net = (linkMap[tx.id]?.netIncome(tx.amount) ?: tx.amount).coerceAtLeast(BigDecimal.ZERO)
                currencyConversionService.convertAmountOrNull(net, tx.currency, baseCurrency)
            }
            .fold(BigDecimal.ZERO, BigDecimal::add)

        val convertedPairs = expenses.mapNotNull { tx ->
            val net = (linkMap[tx.id]?.netExpense(tx.amount) ?: tx.amount).coerceAtLeast(BigDecimal.ZERO)
            val converted = currencyConversionService.convertAmountOrNull(
                amount = net,
                fromCurrency = tx.currency,
                toCurrency = baseCurrency
            ) ?: return@mapNotNull null
            tx to converted
        }
        val totalExpense = (convertedPairs.fold(BigDecimal.ZERO) { acc, (_, amt) -> acc.add(amt) } - refundTotal)
            .coerceAtLeast(BigDecimal.ZERO)
        val daysElapsed = currentDate.dayOfMonth
        val avgDailySpending = if (daysElapsed > 0) {
            totalExpense.divide(BigDecimal(daysElapsed), 2, RoundingMode.HALF_UP)
        } else BigDecimal.ZERO

        var largestExpenseEntity: TransactionEntity? = null
        var largestConvertedAmount: BigDecimal = BigDecimal.ZERO

        convertedPairs.forEach { (transaction, converted) ->
            if (converted > largestConvertedAmount) {
                largestConvertedAmount = converted
                largestExpenseEntity = transaction
            }
        }

        val largestExpense = largestExpenseEntity?.let { transaction ->
            val daysAgo = ChronoUnit.DAYS.between(
                transaction.dateTime.toLocalDate(),
                currentDate
            ).toInt()

            TransactionSummary(
                merchantName = transaction.merchantName,
                amount = largestConvertedAmount,
                category = transaction.category,
                daysAgo = daysAgo
            )
        }

        val merchantCounts = expenses.groupingBy { it.merchantName }.eachCount()
        val mostFrequent = merchantCounts.maxByOrNull { it.value }

        return QuickStats(
            avgDailySpending = avgDailySpending,
            largestExpenseThisMonth = largestExpense,
            mostFrequentMerchant = mostFrequent?.key,
            mostFrequentMerchantCount = mostFrequent?.value ?: 0
        )
    }
}
