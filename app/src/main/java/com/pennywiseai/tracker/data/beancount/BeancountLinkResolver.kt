package com.pennywiseai.tracker.data.beancount

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionLinkEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import java.math.BigDecimal
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BeancountLinkResolver @Inject constructor(
    private val categoryResolver: BeancountCategoryResolver
) {

    data class ResolvedLinkData(
        val linksToInsert: List<TransactionLinkEntity>,
        val splitsToInsert: List<TransactionSplitEntity>
    )

    data class TransactionContext(
        val beancountTx: BeancountTransaction,
        val localEntity: TransactionEntity
    )

    /**
     * Resolves and reconstructs `transaction_links` and `transaction_splits`
     * from parsed Beancount transactions and their assigned local database entities.
     */
    suspend fun resolveLinks(
        transactions: List<TransactionContext>
    ): ResolvedLinkData {
        val linksToInsert = mutableListOf<TransactionLinkEntity>()
        val splitsToInsert = mutableListOf<TransactionSplitEntity>()

        // Group transactions by their link tags (^link)
        val linkMap = mutableMapOf<String, MutableList<TransactionContext>>()
        for (ctx in transactions) {
            for (link in ctx.beancountTx.links) {
                linkMap.getOrPut(link) { mutableListOf() }.add(ctx)
            }
        }

        for ((linkTag, group) in linkMap) {
            if (group.size < 2) continue

            // 1. Check for double-entry receivable pattern (Assets:Receivables:Pending)
            val parentCandidates = group.filter { ctx ->
                ctx.beancountTx.postings.any { p ->
                    p.account.startsWith("Assets:Receivables", ignoreCase = true) &&
                        (p.amount ?: BigDecimal.ZERO) > BigDecimal.ZERO
                }
            }

            val refundCandidates = group.filter { ctx ->
                ctx.beancountTx.postings.any { p ->
                    p.account.startsWith("Assets:Receivables", ignoreCase = true) &&
                        (p.amount ?: BigDecimal.ZERO) < BigDecimal.ZERO
                }
            }

            if (parentCandidates.isNotEmpty() && refundCandidates.isNotEmpty()) {
                for (parentCandidate in parentCandidates) {
                    val expenseTx = parentCandidate.localEntity
                    val parentRecPosting = parentCandidate.beancountTx.postings.firstOrNull {
                        it.account.startsWith("Assets:Receivables", ignoreCase = true) &&
                            (it.amount ?: BigDecimal.ZERO) > BigDecimal.ZERO
                    }
                    val excessPosting = parentCandidate.beancountTx.postings.firstOrNull {
                        it.account.startsWith("Income:Reimbursements", ignoreCase = true) ||
                            it.account.startsWith("Income:Refunds:Excess", ignoreCase = true)
                    }
                    val parentRecAmt = (parentRecPosting?.amount?.abs() ?: expenseTx.amount) +
                        (excessPosting?.amount?.abs() ?: BigDecimal.ZERO)

                    for (refundCtx in refundCandidates) {
                        val refundTx = refundCtx.localEntity

                        // Parse explicit links metadata if present on refund transaction
                        // e.g. links: "pw-58523129:62.00 | pw-3cdcf0ba:3333.00"
                        val refundLinksMeta = refundCtx.beancountTx.metadata["links"]?.split("|")?.associate { entry ->
                            val parts = entry.trim().split(":")
                            if (parts.size >= 2) parts[0].trim().removePrefix("^") to (parts[1].trim().toBigDecimalOrNull() ?: BigDecimal.ZERO)
                            else "" to BigDecimal.ZERO
                        } ?: emptyMap()

                        val cleanTag = linkTag.removePrefix("^")
                        val explicitAmount = refundLinksMeta[cleanTag] ?: refundLinksMeta["pw-$cleanTag"]

                        val refundRecAmt = if (explicitAmount != null && explicitAmount > BigDecimal.ZERO) {
                            explicitAmount
                        } else {
                            val linkIndex = refundCtx.beancountTx.links.indexOf(linkTag).takeIf { it >= 0 }
                                ?: refundCtx.beancountTx.links.indexOf(cleanTag).takeIf { it >= 0 }
                                ?: 0
                            val recPostings = refundCtx.beancountTx.postings.filter {
                                it.account.startsWith("Assets:Receivables", ignoreCase = true) &&
                                    (it.amount ?: BigDecimal.ZERO) < BigDecimal.ZERO
                            }
                            if (linkIndex in recPostings.indices) {
                                recPostings[linkIndex].amount?.abs() ?: refundTx.amount
                            } else {
                                recPostings.firstOrNull()?.amount?.abs() ?: refundTx.amount
                            }
                        }

                        val offsetAmount = parentRecAmt.min(refundRecAmt)

                        if (linksToInsert.none { it.expenseId == expenseTx.id && it.incomeId == refundTx.id }) {
                            linksToInsert.add(
                                TransactionLinkEntity(
                                    id = 0,
                                    expenseId = expenseTx.id,
                                    incomeId = refundTx.id,
                                    expenseAmount = offsetAmount,
                                    incomeAmount = offsetAmount,
                                    createdAt = refundTx.dateTime
                                )
                            )
                        }
                    }
                }
                continue
            }

            // 2. Generic expense-income link pairing (e.g. ^link without explicit clearing account)
            val expenses = group.filter {
                it.localEntity.transactionType == TransactionType.EXPENSE ||
                    it.localEntity.transactionType == TransactionType.CREDIT ||
                    it.localEntity.transactionType == TransactionType.INVESTMENT
            }
            val incomes = group.filter {
                it.localEntity.transactionType == TransactionType.INCOME
            }

            if (expenses.isNotEmpty() && incomes.isNotEmpty()) {
                for (exp in expenses) {
                    val primaryExpense = exp.localEntity
                    for (inc in incomes) {
                        val incomeTx = inc.localEntity
                        val cleanTag = linkTag.removePrefix("^")
                        val explicitAmount = inc.beancountTx.metadata["links"]?.split("|")?.firstNotNullOfOrNull { entry ->
                            val parts = entry.trim().split(":")
                            if (parts.size >= 2 && (parts[0].trim().removePrefix("^") == cleanTag || parts[0].trim().removePrefix("^") == "pw-$cleanTag")) {
                                parts[1].trim().toBigDecimalOrNull()
                            } else null
                        }
                        val offset = explicitAmount ?: incomeTx.amount.min(primaryExpense.amount)
                        if (linksToInsert.none { it.expenseId == primaryExpense.id && it.incomeId == incomeTx.id }) {
                            linksToInsert.add(
                                TransactionLinkEntity(
                                    id = 0,
                                    expenseId = primaryExpense.id,
                                    incomeId = incomeTx.id,
                                    expenseAmount = offset,
                                    incomeAmount = offset,
                                    createdAt = incomeTx.dateTime
                                )
                            )
                        }
                    }
                }
                continue
            }
        }

        // 3. Resolve multi-leg splits (e.g. multiple Expenses postings or multiple Income postings)
        for (ctx in transactions) {
            if (!ctx.beancountTx.metadata["splits"].isNullOrBlank()) {
                // Handled directly via metadata in ImportBeancountUseCase
                continue
            }
            val postings = ctx.beancountTx.postings
            val expensePostings = postings.filter {
                it.account.startsWith("Expenses:", ignoreCase = true) &&
                    (it.amount ?: BigDecimal.ZERO) > BigDecimal.ZERO
            }
            val incomePostings = postings.filter {
                it.account.startsWith("Income:", ignoreCase = true) &&
                    (it.amount ?: BigDecimal.ZERO) < BigDecimal.ZERO &&
                    !it.account.startsWith("Income:Refunds:Excess", ignoreCase = true)
            }

            if (expensePostings.size > 1) {
                for (ep in expensePostings) {
                    val catName = categoryResolver.resolveCategory(
                        beancountAccount = ep.account,
                        narrationHint = null,
                        defaultIsIncome = false,
                        createIfMissing = true
                    )
                    splitsToInsert.add(
                        TransactionSplitEntity(
                            id = 0,
                            transactionId = ctx.localEntity.id,
                            category = catName,
                            amount = ep.amount?.abs() ?: BigDecimal.ZERO,
                            createdAt = ctx.localEntity.dateTime
                        )
                    )
                }
            } else if (incomePostings.size > 1) {
                for (ip in incomePostings) {
                    val catName = categoryResolver.resolveCategory(
                        beancountAccount = ip.account,
                        narrationHint = null,
                        defaultIsIncome = true,
                        createIfMissing = true
                    )
                    splitsToInsert.add(
                        TransactionSplitEntity(
                            id = 0,
                            transactionId = ctx.localEntity.id,
                            category = catName,
                            amount = ip.amount?.abs() ?: BigDecimal.ZERO,
                            createdAt = ctx.localEntity.dateTime
                        )
                    )
                }
            }
        }

        return ResolvedLinkData(
            linksToInsert = linksToInsert,
            splitsToInsert = splitsToInsert
        )
    }
}
