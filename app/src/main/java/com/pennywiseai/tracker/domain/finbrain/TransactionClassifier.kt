package com.pennywiseai.tracker.domain.finbrain

import java.time.YearMonth

/**
 * Classifies currency-normalized, analytics-counted transactions into monthly buckets
 * (`Income`, `Needs`, `Wants`, `Investments`) plus Hard Ceiling sub-buckets (`Food`,
 * `Housing`, `DebtEmi`).
 */
object TransactionClassifier {

    private val FOOD_BUILTIN_KEYS = setOf("food & dining", "groceries")

    private val HOUSING_KEYWORDS = listOf(
        "rent", "housing", "landlord", "maintenance", "society", "hoa",
        "electricity", "water bill", "water", "gas", "broadband", "wifi",
        "internet", "home emi", "home loan", "mortgage", "property tax"
    )

    private val DEBT_EMI_KEYWORDS = listOf(
        "emi", "loan", "mortgage", "instalment", "installment", "repayment"
    )

    private val HOUSING_BUILTIN_KEYS = setOf("bills & utilities")
    private val CC_PAYMENT_KEYS = setOf("credit card payment")

    private data class MonthAccumulator(
        var income: Double = 0.0,
        var needs: Double = 0.0,
        var wants: Double = 0.0,
        var recurringNeeds: Double = 0.0,
        var recurringWants: Double = 0.0,
        val nonRecurringNeedAmounts: MutableList<Double> = mutableListOf(),
        val nonRecurringWantAmounts: MutableList<Double> = mutableListOf(),
        var investments: Double = 0.0,
        var food: Double = 0.0,
        var housing: Double = 0.0,
        var debtEmi: Double = 0.0,
        var unlinkedDeductSpent: Double = 0.0,
        val wantsDrivers: MutableList<WantDriver> = mutableListOf()
    )

    fun aggregateByMonth(
        transactions: List<NormalizedTransaction>,
        countCreditCardAsExpense: Boolean,
        ceilingMapping: CeilingCategoryMapping
    ): Map<YearMonth, MonthlyAggregate> {
        val byMonth = sortedMapOf<YearMonth, MonthAccumulator>()
        fun acc(month: YearMonth): MonthAccumulator = byMonth.getOrPut(month) { MonthAccumulator() }

        for (tx in transactions) {
            if (tx.amount <= 0.0) continue
            val month = YearMonth.from(tx.date)
            val m = acc(month)

            when (tx.type) {
                NormalizedTxnType.TRANSFER -> Unit
                NormalizedTxnType.INVESTMENT -> {
                    m.investments += tx.amount
                }
                NormalizedTxnType.INCOME -> {
                    val unlinkedIncome = (tx.amount - tx.linkedIncomeOffset).coerceAtLeast(0.0)
                    if (tx.deductSpent) {
                        m.unlinkedDeductSpent += unlinkedIncome
                    } else {
                        m.income += unlinkedIncome
                    }
                }
                NormalizedTxnType.EXPENSE, NormalizedTxnType.CREDIT -> {
                    if (tx.isInvestmentCategory) {
                        m.investments += tx.amount
                        continue
                    }

                    val isCcSettlement = isCreditCardPayment(tx)
                    if (countCreditCardAsExpense) {
                        if (isCcSettlement) continue
                    } else {
                        if (tx.type == NormalizedTxnType.CREDIT) continue
                    }

                    val reimbursementEarnings = (tx.linkedExpenseOffset - tx.amount).coerceAtLeast(0.0)
                    if (reimbursementEarnings > 0.0) {
                        m.income += reimbursementEarnings
                    }

                    val netExpense = (tx.amount - tx.linkedExpenseOffset).coerceAtLeast(0.0)
                    if (netExpense <= 0.0) continue

                    val bucket = resolveExpenseBucket(tx)
                    when (bucket) {
                        ExpenseBucket.NEEDS -> {
                            m.needs += netExpense
                            if (tx.isRecurring) {
                                m.recurringNeeds += netExpense
                            } else {
                                m.nonRecurringNeedAmounts += netExpense
                            }
                        }
                        ExpenseBucket.WANTS -> {
                            m.wants += netExpense
                            if (tx.isRecurring) {
                                m.recurringWants += netExpense
                            } else {
                                m.nonRecurringWantAmounts += netExpense
                            }
                            m.wantsDrivers += WantDriver(
                                transactionId = tx.id,
                                merchantName = tx.merchantName,
                                category = tx.category,
                                date = tx.date,
                                amount = netExpense
                            )
                        }
                    }

                    accumulateSubBuckets(tx, netExpense, ceilingMapping, m)
                }
            }
        }

        return byMonth.mapValues { (month, m) ->
            // Unlinked DEDUCT_SPENT income reduces that month's spending proportionally across Needs/Wants.
            var finalNeeds = m.needs
            var finalWants = m.wants
            var finalRecNeeds = m.recurringNeeds
            var finalRecWants = m.recurringWants
            var finalNonRecNeeds = m.nonRecurringNeedAmounts.toList()
            var finalNonRecWants = m.nonRecurringWantAmounts.toList()

            val spendTotal = finalNeeds + finalWants
            if (m.unlinkedDeductSpent > 0.0 && spendTotal > 0.0) {
                val deduction = minOf(m.unlinkedDeductSpent, spendTotal)
                val needsShare = finalNeeds / spendTotal
                val newNeeds = (finalNeeds - deduction * needsShare).coerceAtLeast(0.0)
                val newWants = (finalWants - deduction * (1.0 - needsShare)).coerceAtLeast(0.0)
                val needsScale = if (finalNeeds > 0.0) newNeeds / finalNeeds else 1.0
                val wantsScale = if (finalWants > 0.0) newWants / finalWants else 1.0
                finalNeeds = newNeeds
                finalWants = newWants
                finalRecNeeds *= needsScale
                finalRecWants *= wantsScale
                finalNonRecNeeds = finalNonRecNeeds.map { it * needsScale }
                finalNonRecWants = finalNonRecWants.map { it * wantsScale }
            }
            MonthlyAggregate(
                month = month,
                income = m.income,
                needs = finalNeeds,
                wants = finalWants,
                investments = m.investments,
                food = m.food,
                housing = m.housing,
                debtEmi = m.debtEmi,
                wantsTransactions = m.wantsDrivers.sortedByDescending { it.amount },
                recurringNeeds = finalRecNeeds,
                recurringWants = finalRecWants,
                nonRecurringNeedAmounts = finalNonRecNeeds,
                nonRecurringWantAmounts = finalNonRecWants
            )
        }
    }

    /**
     * Resolves an expense to NEEDS or WANTS.
     * Primary source of truth is the mandatory single tag (`NEEDS` / `WANTS`).
     * If a raw input ever carries both tags, `NEEDS` takes precedence (matching `TagRepository`).
     * Falls back defensively to `categoryDefaultTag`, then `Tax` -> NEEDS, else WANTS.
     */
    fun resolveExpenseBucket(tx: NormalizedTransaction): ExpenseBucket {
        val normalizedTags = tx.tags.mapTo(HashSet()) { it.trim().uppercase() }
        if ("NEEDS" in normalizedTags) return ExpenseBucket.NEEDS
        if ("WANTS" in normalizedTags) return ExpenseBucket.WANTS

        val defTag = tx.categoryDefaultTag?.trim()?.uppercase()
        if (defTag == "NEEDS") return ExpenseBucket.NEEDS
        if (defTag == "WANTS") return ExpenseBucket.WANTS

        val catKey = (tx.categoryBuiltinKey ?: tx.category).trim().lowercase()
        if (catKey == "tax" || catKey == "income tax" || catKey == "obligations") return ExpenseBucket.NEEDS
        return ExpenseBucket.WANTS
    }

    private fun accumulateSubBuckets(
        tx: NormalizedTransaction,
        netExpense: Double,
        ceilingMapping: CeilingCategoryMapping,
        m: MonthAccumulator
    ) {
        val textContext = buildString {
            append(tx.merchantName.lowercase())
            tx.description?.let { append(' ').append(it.lowercase()) }
        }

        val items = if (tx.splits.isNotEmpty() && tx.amount > 0.0) {
            val scale = netExpense / tx.amount
            tx.splits.map { split ->
                SubBucketCategory(
                    name = split.category,
                    builtinKey = split.builtinKey,
                    parentName = split.parentCategory,
                    parentBuiltinKey = split.parentBuiltinKey,
                    amount = (split.amount * scale).coerceAtLeast(0.0)
                )
            }
        } else {
            listOf(
                SubBucketCategory(
                    name = tx.category,
                    builtinKey = tx.categoryBuiltinKey,
                    parentName = tx.parentCategory,
                    parentBuiltinKey = tx.parentBuiltinKey,
                    amount = netExpense
                )
            )
        }

        val housingUserSet = ceilingMapping.housingCategories.mapTo(HashSet()) { it.lowercase() }
        val debtUserSet = ceilingMapping.debtEmiCategories.mapTo(HashSet()) { it.lowercase() }

        for (item in items) {
            if (item.amount <= 0.0) continue
            val names = listOfNotNull(
                item.name,
                item.builtinKey,
                item.parentName,
                item.parentBuiltinKey
            ).map { it.trim().lowercase() }

            if (names.any { it in FOOD_BUILTIN_KEYS }) {
                m.food += item.amount
            }

            val isHousing = names.any { it in housingUserSet || it in HOUSING_BUILTIN_KEYS } ||
                containsAnyKeyword(names, textContext, HOUSING_KEYWORDS)
            if (isHousing) {
                m.housing += item.amount
            }

            val isDebt = tx.isLoanAccount ||
                names.any { it in debtUserSet } ||
                containsAnyKeyword(names, textContext, DEBT_EMI_KEYWORDS)
            if (isDebt) {
                m.debtEmi += item.amount
            }
        }
    }

    private fun isCreditCardPayment(tx: NormalizedTransaction): Boolean {
        val keys = listOfNotNull(tx.category, tx.categoryBuiltinKey, tx.parentCategory, tx.parentBuiltinKey)
            .map { it.trim().lowercase() }
        if (keys.any { it in CC_PAYMENT_KEYS }) return true
        val m = tx.merchantName.lowercase()
        return m.contains("credit card payment") || m.contains("cc payment") || m.contains("statement payment")
    }

    private fun containsAnyKeyword(
        categoryNames: List<String>,
        textContext: String,
        keywords: List<String>
    ): Boolean {
        return keywords.any { kw ->
            categoryNames.any { it.contains(kw) } || textContext.contains(kw)
        }
    }

    private data class SubBucketCategory(
        val name: String,
        val builtinKey: String?,
        val parentName: String?,
        val parentBuiltinKey: String?,
        val amount: Double
    )
}
