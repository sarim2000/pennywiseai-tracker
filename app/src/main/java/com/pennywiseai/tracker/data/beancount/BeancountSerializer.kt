package com.pennywiseai.tracker.data.beancount

import com.pennywiseai.shared.data.bootstrap.DefaultCategoryData
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.GoalEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TagEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionLinkEntity
import com.pennywiseai.tracker.data.database.entity.TransactionLocationEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import java.math.BigDecimal
import java.time.format.DateTimeFormatter

/**
 * Serializes PennyWise-AI domain entities into standard Beancount ledger format.
 */
class BeancountSerializer {

    companion object {
        private val DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        private val TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss")
    }

    data class ExportContext(
        val transactions: List<TransactionEntity>,
        val balances: List<AccountBalanceEntity> = emptyList(),
        val links: List<TransactionLinkEntity> = emptyList(),
        val splits: Map<Long, List<TransactionSplitEntity>> = emptyMap(),
        val tags: Map<Long, List<TagEntity>> = emptyMap(),
        val locations: Map<Long, TransactionLocationEntity> = emptyMap(),
        val groups: Map<Long, String> = emptyMap(),
        val goals: List<GoalEntity> = emptyList(),
        val categoryDefaultTags: Map<String, String> = emptyMap(),
        val operatingCurrency: String = "INR"
    )

    fun serialize(context: ExportContext): String {
        val sb = StringBuilder()

        // Standard Beancount headers with dynamic commodities & operating currencies
        val distinctCurrencies = (
            listOf(context.operatingCurrency) +
            context.transactions.map { it.currency } +
            context.balances.map { it.currency }
        ).map { it.trim() }.filter { it.isNotBlank() }.distinct()

        val primaryCurrency = context.operatingCurrency.ifBlank { "INR" }
        val orderedCurrencies = listOf(primaryCurrency) + distinctCurrencies.filter { it != primaryCurrency }

        sb.appendLine("plugin \"beancount.plugins.auto_accounts\"")
        sb.appendLine("option \"documents\" \"receipts\"")
        for (c in orderedCurrencies) {
            sb.appendLine("option \"operating_currency\" \"$c\"")
        }
        for (c in orderedCurrencies) {
            sb.appendLine("1970-01-01 commodity $c")
        }
        sb.appendLine("1970-01-01 custom \"fava-option\" \"invert-income-liabilities-equity\" \"false\"")
        sb.appendLine("1970-01-01 custom \"fava-option\" \"invert-gains-losses-colors\" \"false\"")
        sb.appendLine()

        // Export active goals as Fava budget directives
        for (goal in context.goals) {
            val dateStr = goal.createdAt.toLocalDate().format(DATE_FORMATTER)
            val safeName = sanitizeAccountSegment(goal.name.ifBlank { "Savings" })
            val goalCurr = goal.currency.ifBlank { primaryCurrency }
            sb.appendLine("$dateStr custom \"budget\" Assets:Savings:$safeName \"${formatAmount(goal.targetAmount)} $goalCurr\"")
        }
        if (context.goals.isNotEmpty()) sb.appendLine()

        // Export Account Balance Assertions
        val sortedBalances = context.balances.sortedBy { it.timestamp }
        for (balance in sortedBalances) {
            val dateStr = balance.timestamp.format(DATE_FORMATTER)
            val accountPath = formatAccountPath(balance.bankName, balance.accountLast4, balance.isCreditCard, balance.isLoan)
            val amtStr = formatAmount(balance.balance)
            sb.appendLine("$dateStr balance $accountPath  $amtStr ${balance.currency}")
        }
        if (sortedBalances.isNotEmpty()) sb.appendLine()

        // Precompute link groupings
        val expenseToLinks = context.links.groupBy { it.expenseId }
        val incomeToLinks = context.links.groupBy { it.incomeId }

        // Sort transactions chronologically
        val sortedTransactions = context.transactions.sortedWith(
            compareBy<TransactionEntity> { it.dateTime }.thenBy { it.id }
        )
        val txById = context.transactions.associateBy { it.id }

        for (tx in sortedTransactions) {
            val dateStr = tx.dateTime.format(DATE_FORMATTER)
            val safePayee = escapeString(tx.merchantName.ifBlank { "Unknown Payee" })
            val safeNarration = escapeString(tx.category.ifBlank { "General" })
            val amountStr = formatAmount(tx.amount)

            val txTags = context.tags[tx.id].orEmpty()
            val tagNames = txTags.map { it.name }.toMutableList()
            if (tx.groupId != null && context.groups.containsKey(tx.groupId)) {
                val groupName = context.groups[tx.groupId]!!
                val cleanGroup = sanitizeAccountSegment(groupName)
                tagNames.add("group:$cleanGroup")
            }
            val categoryDefault = context.categoryDefaultTags[tx.category]
                ?: DefaultCategoryData.ALL.firstOrNull { it.name.equals(tx.category, ignoreCase = true) }?.defaultTag
            val hasNeedsTag = tagNames.any { it.equals("Needs", ignoreCase = true) } ||
                (!tagNames.any { it.equals("Wants", ignoreCase = true) } && categoryDefault.equals("Needs", ignoreCase = true))
            val hasWantsTag = tagNames.any { it.equals("Wants", ignoreCase = true) } ||
                (!hasNeedsTag && categoryDefault.equals("Wants", ignoreCase = true))

            // Needs / Wants is encoded directly in the account path (Expenses:Needs:... or Expenses:Wants:...).
            // Filter out #Needs and #Wants from the directive tags to avoid redundant tag markers.
            val tagDirectives = mutableListOf<String>()
            for (t in tagNames) {
                if (!t.equals("Needs", ignoreCase = true) && !t.equals("Wants", ignoreCase = true)) {
                    tagDirectives.add(t)
                }
            }
            val tagsSuffix = if (tagDirectives.isNotEmpty()) " " + tagDirectives.joinToString(" ") { "#${sanitizeTag(it)}" } else ""

            // Link tags with strict deterministic order matching postings
            val linkTags = mutableListOf<String>()
            val expLinks = expenseToLinks[tx.id].orEmpty().sortedBy { it.id }
            for (l in expLinks) {
                val expHash = tx.transactionHash.take(8).ifBlank { tx.id.toString() }
                linkTags.add("^pw-$expHash")
            }
            val incLinks = incomeToLinks[tx.id].orEmpty().sortedBy { it.id }
            val incLinkPairs = mutableListOf<Pair<String, BigDecimal>>()
            for (l in incLinks) {
                val expTx = sortedTransactions.firstOrNull { it.id == l.expenseId }
                val expHash = expTx?.transactionHash?.take(8)?.ifBlank { l.expenseId.toString() } ?: l.expenseId.toString()
                linkTags.add("^pw-$expHash")
                incLinkPairs.add("pw-$expHash" to l.incomeAmount)
            }
            val linkTag = if (linkTags.isNotEmpty()) " " + linkTags.joinToString(" ") else ""

            val bankAccount = formatAccountPath(
                tx.bankName ?: tx.fromBankName ?: "Cash",
                tx.accountNumber ?: tx.fromAccount,
                isCreditCard = (tx.transactionType == TransactionType.CREDIT),
                isLoan = false
            )
            val currency = tx.currency.ifBlank { context.operatingCurrency }
            val txSplits = context.splits[tx.id]

            val isDuplicate = tx.duplicateOfId != null
            val duplicateWinnerHash = tx.duplicateOfId?.let { winnerId ->
                txById[winnerId]?.transactionHash
            }
            val omitPostings = tx.excludedFromAnalytics || isDuplicate

            if (isDuplicate) {
                // Linked duplicates export as custom directives so Fava/Beancount dashboards leave all counts and balances untouched.
                sb.appendLine("$dateStr custom \"${com.pennywiseai.tracker.core.Constants.Brand.BEANCOUNT_DUPLICATE_DIRECTIVE}\" \"$safePayee\" \"$safeNarration\"$tagsSuffix$linkTag")
                sb.appendLine("    bank_account: \"$bankAccount\"")
                val categoryAccount = formatCategoryAccount(tx.category, tx.transactionType, hasNeedsTag, hasWantsTag)
                sb.appendLine("    category_account: \"$categoryAccount\"")
                sb.appendLine("    amount: \"$amountStr\"")
                sb.appendLine("    currency: \"$currency\"")
                sb.appendLine("    transaction_type: \"${tx.transactionType.name}\"")
                sb.appendLine("    is_duplicate: \"true\"")
                if (!duplicateWinnerHash.isNullOrBlank()) {
                    sb.appendLine("    duplicate_of_hash: \"$duplicateWinnerHash\"")
                }
                if (tagDirectives.isNotEmpty()) {
                    sb.appendLine("    tags: \"${tagDirectives.joinToString(", ")}\"")
                }
                if (txSplits != null && txSplits.isNotEmpty()) {
                    val splitsStr = txSplits.joinToString(" | ") { "${it.category}:${formatAmount(it.amount)}" }
                    sb.appendLine("    splits: \"$splitsStr\"")
                }
            } else if (tx.excludedFromAnalytics) {
                // Kept as a custom directive so Fava calculations/reports are 100% unaffected.
                sb.appendLine("$dateStr custom \"${com.pennywiseai.tracker.core.Constants.Brand.BEANCOUNT_EXCLUDED_DIRECTIVE}\" \"$safePayee\" \"$safeNarration\"$tagsSuffix$linkTag")
                sb.appendLine("    bank_account: \"$bankAccount\"")
                val categoryAccount = formatCategoryAccount(tx.category, tx.transactionType, hasNeedsTag, hasWantsTag)
                sb.appendLine("    category_account: \"$categoryAccount\"")
                sb.appendLine("    amount: \"$amountStr\"")
                sb.appendLine("    currency: \"$currency\"")
                sb.appendLine("    transaction_type: \"${tx.transactionType.name}\"")
                if (tagDirectives.isNotEmpty()) {
                    sb.appendLine("    tags: \"${tagDirectives.joinToString(", ")}\"")
                }
                if (txSplits != null && txSplits.isNotEmpty()) {
                    val splitsStr = txSplits.joinToString(" | ") { "${it.category}:${formatAmount(it.amount)}" }
                    sb.appendLine("    splits: \"$splitsStr\"")
                }
            } else {
                sb.appendLine("$dateStr * \"$safePayee\" \"$safeNarration\"$tagsSuffix$linkTag")
            }

            // Directive metadata
            if (tx.excludedFromAnalytics) {
                sb.appendLine("    excluded_from_analytics: \"true\"")
            }
            if (tx.transactionHash.isNotBlank()) {
                sb.appendLine("    hash: \"${tx.transactionHash}\"")
            }
            sb.appendLine("    time: \"${tx.dateTime.format(TIME_FORMATTER)}\"")
            if (tx.isRecurring) {
                sb.appendLine("    status: \"recurring\"")
            }
            if (tx.profileId == ProfileEntity.BUSINESS_ID) {
                sb.appendLine("    classification: \"business\"")
            }
            if (!omitPostings && txSplits != null && txSplits.isNotEmpty()) {
                val splitsStr = txSplits.joinToString(" | ") { "${it.category}:${formatAmount(it.amount)}" }
                sb.appendLine("    splits: \"$splitsStr\"")
            }
            if (incLinkPairs.size > 1) {
                val linksMetaStr = incLinkPairs.joinToString(" | ") { "${it.first}:${formatAmount(it.second)}" }
                sb.appendLine("    links: \"$linksMetaStr\"")
            }

            if (!tx.reference.isNullOrBlank()) {
                sb.appendLine("    networkReferenceId: \"${tx.reference}\"")
            }
            if (!tx.description.isNullOrBlank()) {
                sb.appendLine("    note: \"${escapeString(tx.description)}\"")
            }
            if (!tx.smsSender.isNullOrBlank()) {
                sb.appendLine("    sender: \"${tx.smsSender}\"")
            }
            if (!tx.smsBody.isNullOrBlank()) {
                sb.appendLine("    body: \"${escapeString(tx.smsBody)}\"")
            }

            val location = context.locations[tx.id]
            if (location != null) {
                sb.appendLine("    placeLat: \"${location.latitude}\"")
                sb.appendLine("    placeLon: \"${location.longitude}\"")
            }

            // Postings generation (omitted for excluded or duplicate transactions so Fava leaves all accounts and balances completely untouched)
            if (!omitPostings) {
                val expenseLinks = expenseToLinks[tx.id]
                val incomeLinks = incomeToLinks[tx.id]

                if (incomeLinks != null && incomeLinks.isNotEmpty()) {
                    // This transaction is a refund / reimbursement credit
                    val totalIncomeOffset = incomeLinks.fold(BigDecimal.ZERO) { acc, l -> acc + l.incomeAmount }
                    val netIncome = (tx.amount - totalIncomeOffset).coerceAtLeast(BigDecimal.ZERO)

                    sb.appendLine("    $bankAccount  $amountStr $currency")
                    for (link in incomeLinks) {
                        if (link.incomeAmount > BigDecimal.ZERO) {
                            sb.appendLine("    Assets:Receivables:Pending  -${formatAmount(link.incomeAmount)} $currency")
                        }
                    }
                    if (netIncome > BigDecimal.ZERO) {
                        if (txSplits != null && txSplits.isNotEmpty()) {
                            val totalSplitAmt = txSplits.fold(BigDecimal.ZERO) { acc, s -> acc + s.amount }
                            val scale = if (totalSplitAmt > BigDecimal.ZERO && netIncome < totalSplitAmt) {
                                netIncome.divide(totalSplitAmt, 8, java.math.RoundingMode.HALF_UP)
                            } else {
                                BigDecimal.ONE
                            }
                            for (split in txSplits) {
                                val splitCat = "Income:${sanitizeAccountSegment(split.category)}"
                                val scaledAmt = (split.amount * scale).setScale(2, java.math.RoundingMode.HALF_UP)
                                if (scaledAmt > BigDecimal.ZERO) {
                                    sb.appendLine("    $splitCat  -${formatAmount(scaledAmt)} $currency")
                                }
                            }
                        } else {
                            val incomeCat = formatCategoryAccount(tx.category, tx.transactionType, hasNeedsTag, hasWantsTag)
                            sb.appendLine("    $incomeCat  -${formatAmount(netIncome)} $currency")
                        }
                    }
                } else if (expenseLinks != null && expenseLinks.isNotEmpty()) {
                    // This transaction is a parent expense with refund offsets
                    val totalOffset = expenseLinks.fold(BigDecimal.ZERO) { acc, l -> acc + l.expenseAmount }
                    val netExpense = (tx.amount - totalOffset).coerceAtLeast(BigDecimal.ZERO)
                    val receivableAmt = totalOffset.min(tx.amount)
                    val excessIncome = (totalOffset - tx.amount).coerceAtLeast(BigDecimal.ZERO)

                    val categoryAccount = formatCategoryAccount(tx.category, tx.transactionType, hasNeedsTag, hasWantsTag)

                    if (txSplits != null && txSplits.isNotEmpty()) {
                        for (split in txSplits) {
                            val splitDefault = context.categoryDefaultTags[split.category]
                                ?: DefaultCategoryData.ALL.firstOrNull { it.name.equals(split.category, ignoreCase = true) }?.defaultTag
                            val splitHasNeeds = tagNames.any { it.equals("Needs", ignoreCase = true) } ||
                                (!tagNames.any { it.equals("Wants", ignoreCase = true) } && splitDefault.equals("Needs", ignoreCase = true))
                            val splitHasWants = tagNames.any { it.equals("Wants", ignoreCase = true) } ||
                                (!splitHasNeeds && splitDefault.equals("Wants", ignoreCase = true))
                            val splitCat = formatCategoryAccount(split.category, tx.transactionType, splitHasNeeds, splitHasWants)
                            sb.appendLine("    $splitCat  ${formatAmount(split.amount)} $currency")
                        }
                    } else if (netExpense > BigDecimal.ZERO) {
                        sb.appendLine("    $categoryAccount  ${formatAmount(netExpense)} $currency")
                    }
                    if (receivableAmt > BigDecimal.ZERO) {
                        sb.appendLine("    Assets:Receivables:Pending  ${formatAmount(receivableAmt)} $currency")
                    }
                    if (excessIncome > BigDecimal.ZERO) {
                        sb.appendLine("    Income:Reimbursements  -${formatAmount(excessIncome)} $currency")
                    }
                    sb.appendLine("    $bankAccount  -$amountStr $currency")
                } else {
                    // Standard transaction (Expense, Income, Investment, Transfer, or Splits)
                    if (txSplits != null && txSplits.isNotEmpty()) {
                        if (tx.transactionType == TransactionType.INCOME) {
                            sb.appendLine("    $bankAccount  $amountStr $currency")
                            for (split in txSplits) {
                                val splitCat = "Income:${sanitizeAccountSegment(split.category)}"
                                sb.appendLine("    $splitCat  -${formatAmount(split.amount)} $currency")
                            }
                        } else {
                            for (split in txSplits) {
                                val splitDefault = context.categoryDefaultTags[split.category]
                                    ?: DefaultCategoryData.ALL.firstOrNull { it.name.equals(split.category, ignoreCase = true) }?.defaultTag
                                val splitHasNeeds = tagNames.any { it.equals("Needs", ignoreCase = true) } ||
                                    (!tagNames.any { it.equals("Wants", ignoreCase = true) } && splitDefault.equals("Needs", ignoreCase = true))
                                val splitHasWants = tagNames.any { it.equals("Wants", ignoreCase = true) } ||
                                    (!splitHasNeeds && splitDefault.equals("Wants", ignoreCase = true))
                                val splitCat = formatCategoryAccount(split.category, tx.transactionType, splitHasNeeds, splitHasWants)
                                sb.appendLine("    $splitCat  ${formatAmount(split.amount)} $currency")
                            }
                            sb.appendLine("    $bankAccount  -$amountStr $currency")
                        }
                    } else {
                        when (tx.transactionType) {
                            TransactionType.INCOME -> {
                                val incomeCat = "Income:${sanitizeAccountSegment(tx.category)}"
                                sb.appendLine("    $bankAccount  $amountStr $currency")
                                sb.appendLine("    $incomeCat  -$amountStr $currency")
                            }
                            TransactionType.INVESTMENT -> {
                                val invCat = "Assets:Investments:${sanitizeAccountSegment(tx.category)}"
                                sb.appendLine("    $invCat  $amountStr $currency")
                                sb.appendLine("    $bankAccount  -$amountStr $currency")
                            }
                            TransactionType.TRANSFER -> {
                                val toAccount = formatAccountPath(
                                    tx.toBankName ?: "Transfers",
                                    tx.toAccount,
                                    isCreditCard = false,
                                    isLoan = false
                                )
                                sb.appendLine("    $toAccount  $amountStr $currency")
                                sb.appendLine("    $bankAccount  -$amountStr $currency")
                            }
                            else -> {
                                // Standard EXPENSE or CREDIT
                                val catAccount = formatCategoryAccount(tx.category, tx.transactionType, hasNeedsTag, hasWantsTag)
                                sb.appendLine("    $catAccount  $amountStr $currency")
                                sb.appendLine("    $bankAccount  -$amountStr $currency")
                            }
                        }
                    }
                }
            }

            if (!tx.receiptPath.isNullOrBlank()) {
                sb.appendLine("$dateStr document $bankAccount \"${tx.receiptPath}\"")
            }

            sb.appendLine()
        }

        return sb.toString()
    }

    private fun formatCategoryAccount(
        category: String,
        type: TransactionType,
        hasNeedsTag: Boolean,
        hasWantsTag: Boolean
    ): String {
        val safeCat = sanitizeAccountSegment(category.ifBlank { "General" })
        return when {
            type == TransactionType.INCOME -> "Income:$safeCat"
            type == TransactionType.INVESTMENT -> "Assets:Investments:$safeCat"
            hasNeedsTag -> "Expenses:Needs:$safeCat"
            else -> "Expenses:Wants:$safeCat"
        }
    }

    private fun formatAccountPath(
        bankName: String,
        accountLast4: String?,
        isCreditCard: Boolean,
        isLoan: Boolean
    ): String {
        val root = when {
            isCreditCard -> "Liabilities:CreditCard"
            isLoan -> "Liabilities:Loan"
            else -> "Assets:Bank"
        }
        val safeBank = sanitizeAccountSegment(bankName.ifBlank { "General" })
        val cleanLast4 = accountLast4?.trim()?.takeIf { it.isNotEmpty() && it != "WALLET" }

        return if (cleanLast4 != null) {
            "$root:$safeBank:$cleanLast4"
        } else {
            "$root:$safeBank"
        }
    }

    private fun sanitizeAccountSegment(name: String): String {
        val withAnd = name.replace("&", "And")
        val words = withAnd.split(Regex("""[^a-zA-Z0-9_-]+""")).filter { it.isNotBlank() }
        val pascal = words.joinToString("") { word ->
            word.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }
        return pascal.ifBlank { "General" }
    }

    private fun sanitizeTag(tag: String): String {
        return tag.replace(Regex("""[^a-zA-Z0-9_:-]"""), "")
    }

    private fun formatAmount(amount: BigDecimal): String {
        val scaled = if (amount.scale() < 2) {
            amount.setScale(2, java.math.RoundingMode.HALF_UP)
        } else {
            val stripped = amount.stripTrailingZeros()
            if (stripped.scale() < 2) stripped.setScale(2, java.math.RoundingMode.HALF_UP) else stripped
        }
        return scaled.toPlainString()
    }

    private fun escapeString(text: String): String {
        return text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ").trim()
    }
}
