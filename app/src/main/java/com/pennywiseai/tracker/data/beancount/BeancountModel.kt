package com.pennywiseai.tracker.data.beancount

import java.math.BigDecimal
import java.time.LocalDate

/**
 * Common interface for all Beancount ledger directives.
 */
sealed interface BeancountDirective {
    val date: LocalDate
    val metadata: Map<String, String>
}

/**
 * A standard Beancount posting line within a transaction:
 * e.g. `Expenses:Needs:Groceries  450.00 INR`
 */
data class BeancountPosting(
    val account: String,
    val amount: BigDecimal?,
    val currency: String?,
    val cost: String? = null,
    val price: String? = null,
    val flag: String? = null,
    val metadata: Map<String, String> = emptyMap()
)

/**
 * A Beancount transaction directive:
 * e.g. `2026-11-20 * "Merchant" "Narration" #tag1 ^link1`
 */
data class BeancountTransaction(
    override val date: LocalDate,
    val flag: String = "*",
    val payee: String = "",
    val narration: String = "",
    val tags: Set<String> = emptySet(),
    val links: Set<String> = emptySet(),
    override val metadata: Map<String, String> = emptyMap(),
    val postings: List<BeancountPosting> = emptyList()
) : BeancountDirective

/**
 * An account balance assertion directive:
 * e.g. `2026-11-20 balance Assets:Bank:HDFC:1234  15000.00 INR`
 */
data class BeancountBalance(
    override val date: LocalDate,
    val account: String,
    val amount: BigDecimal,
    val currency: String,
    override val metadata: Map<String, String> = emptyMap()
) : BeancountDirective

/**
 * An account open directive:
 * e.g. `2026-01-01 open Assets:Bank:HDFC:1234 INR`
 */
data class BeancountOpen(
    override val date: LocalDate,
    val account: String,
    val currencies: List<String> = emptyList(),
    val bookingMethod: String? = null,
    override val metadata: Map<String, String> = emptyMap()
) : BeancountDirective

/**
 * A commodity declaration:
 * e.g. `2026-01-01 commodity INR`
 */
data class BeancountCommodity(
    override val date: LocalDate,
    val currency: String,
    override val metadata: Map<String, String> = emptyMap()
) : BeancountDirective

/**
 * A custom or event directive:
 * e.g. `2026-11-20 event "comment" "User note"`
 */
data class BeancountCustom(
    override val date: LocalDate,
    val type: String,
    val values: List<String>,
    val tags: Set<String> = emptySet(),
    val links: Set<String> = emptySet(),
    override val metadata: Map<String, String> = emptyMap()
) : BeancountDirective

/**
 * Represents lines or directives ignored by the core ingestion (plugins, options, notes, comments).
 */
data class BeancountIgnored(
    val rawLine: String
)

/**
 * Represents a parsed Beancount ledger file.
 */
data class BeancountLedger(
    val directives: List<BeancountDirective>,
    val ignoredLinesCount: Int = 0
) {
    val transactions: List<BeancountTransaction>
        get() {
            val txns = directives.filterIsInstance<BeancountTransaction>().toMutableList()
            for (c in directives.filterIsInstance<BeancountCustom>()) {
                val customType = c.values.firstOrNull()
                if (
                    customType == com.pennywiseai.tracker.core.Constants.Brand.BEANCOUNT_EXCLUDED_DIRECTIVE ||
                    customType == com.pennywiseai.tracker.core.Constants.Brand.BEANCOUNT_DUPLICATE_DIRECTIVE ||
                    customType == com.pennywiseai.tracker.core.Constants.Brand.LEGACY_BEANCOUNT_EXCLUDED_DIRECTIVE ||
                    customType == com.pennywiseai.tracker.core.Constants.Brand.LEGACY_BEANCOUNT_DUPLICATE_DIRECTIVE
                ) {
                    val payee = c.values.getOrNull(1) ?: ""
                    val narration = c.values.getOrNull(2) ?: ""
                    val amountStr = c.metadata["amount"]
                    val amount = amountStr?.let {
                        try { BigDecimal(it) } catch (e: Exception) { BigDecimal.ZERO }
                    } ?: BigDecimal.ZERO
                    val currency = c.metadata["currency"] ?: "INR"
                    val bankAcc = c.metadata["bank_account"] ?: "Assets:Bank:General"
                    val catAcc = c.metadata["category_account"] ?: "Expenses:Wants:General"
                    val txTypeStr = c.metadata["transaction_type"]
                    val isIncome = txTypeStr == "INCOME"

                    val combinedTags = mutableSetOf<String>()
                    combinedTags.addAll(c.tags)
                    c.metadata["tags"]?.split(",")?.forEach {
                        val t = it.trim()
                        if (t.isNotEmpty()) combinedTags.add(t)
                    }

                    val meta = c.metadata.toMutableMap()
                    if (
                        customType == com.pennywiseai.tracker.core.Constants.Brand.BEANCOUNT_EXCLUDED_DIRECTIVE ||
                        customType == com.pennywiseai.tracker.core.Constants.Brand.LEGACY_BEANCOUNT_EXCLUDED_DIRECTIVE
                    ) {
                        meta["excluded_from_analytics"] = "true"
                    } else {
                        meta["is_duplicate"] = "true"
                    }

                    val splitsMeta = c.metadata["splits"]
                    val postings = if (!splitsMeta.isNullOrBlank()) {
                        val splitPostings = mutableListOf<BeancountPosting>()
                        val parts = splitsMeta.split("|")
                        for (part in parts) {
                            val colonIdx = part.lastIndexOf(':')
                            if (colonIdx != -1) {
                                val catName = part.substring(0, colonIdx).trim()
                                val amtPart = part.substring(colonIdx + 1).trim()
                                val amt = try { BigDecimal(amtPart) } catch (e: Exception) { BigDecimal.ZERO }
                                splitPostings.add(
                                    BeancountPosting(account = catName, amount = amt, currency = currency)
                                )
                            }
                        }
                        splitPostings.add(
                            BeancountPosting(account = bankAcc, amount = -amount, currency = currency)
                        )
                        splitPostings
                    } else if (isIncome) {
                        listOf(
                            BeancountPosting(account = bankAcc, amount = amount, currency = currency),
                            BeancountPosting(account = catAcc, amount = -amount, currency = currency)
                        )
                    } else {
                        listOf(
                            BeancountPosting(account = catAcc, amount = amount, currency = currency),
                            BeancountPosting(account = bankAcc, amount = -amount, currency = currency)
                        )
                    }

                    txns.add(
                        BeancountTransaction(
                            date = c.date,
                            flag = "*",
                            payee = payee,
                            narration = narration,
                            tags = combinedTags,
                            links = c.links,
                            metadata = meta,
                            postings = postings
                        )
                    )
                }
            }
            return txns.sortedBy { it.date }
        }

    val balances: List<BeancountBalance>
        get() = directives.filterIsInstance<BeancountBalance>()

    val opens: List<BeancountOpen>
        get() = directives.filterIsInstance<BeancountOpen>()

    val customs: List<BeancountCustom>
        get() = directives.filterIsInstance<BeancountCustom>()
}
