package com.pennywiseai.tracker.presentation.transactions

import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.data.repository.aggregateBudgetCategorySpending
import com.pennywiseai.tracker.domain.model.TransactionTypeFilter
import com.pennywiseai.tracker.domain.model.filterTrackedByProfile
import com.pennywiseai.tracker.presentation.common.filterTrackedTransactionsByAccount
import com.pennywiseai.tracker.presentation.common.filterTransactionsByAccount
import com.pennywiseai.tracker.presentation.common.withoutAccounts
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class TransactionListFiltersTest {

    private fun tx(
        id: Long,
        category: String = "Food",
        type: TransactionType = TransactionType.EXPENSE,
        bank: String? = "Test Bank",
        last4: String? = "1234",
        profileId: Long? = null,
    ) = TransactionEntity(
        id = id,
        amount = BigDecimal.TEN,
        merchantName = "Synthetic Shop",
        category = category,
        transactionType = type,
        dateTime = LocalDateTime.of(2026, 1, 1, 12, 0),
        transactionHash = "filters-$id",
        bankName = bank,
        accountNumber = last4,
        profileId = profileId,
    )

    private fun split(transactionId: Long, category: String) =
        TransactionSplitEntity(transactionId = transactionId, category = category, amount = BigDecimal.ONE)

    private fun ids(rows: List<TransactionEntity>) = rows.map { it.id }

    // ─── Type ────────────────────────────────────────────────────────────────

    private val oneOfEachType = TransactionType.entries.mapIndexed { i, type -> tx(i.toLong(), type = type) }

    private fun typesLeftBy(filter: TransactionTypeFilter) =
        filterByType(oneOfEachType, filter).map { it.transactionType }.toSet()

    @Test
    fun `a loan EMI is filtered as an expense, not a transfer`() {
        val emi = tx(99, type = TransactionType.TRANSFER).copy(countsAsSpending = true)
        assertEquals(listOf(emi), filterByType(listOf(emi), TransactionTypeFilter.EXPENSE))
        assertEquals(emptyList<TransactionEntity>(), filterByType(listOf(emi), TransactionTypeFilter.TRANSFER))
    }

    @Test
    fun `the All type filter keeps every row`() {
        assertEquals(oneOfEachType, filterByType(oneOfEachType, TransactionTypeFilter.ALL))
    }

    @Test
    fun `each type filter keeps only its type`() {
        assertEquals(setOf(TransactionType.INCOME), typesLeftBy(TransactionTypeFilter.INCOME))
        assertEquals(setOf(TransactionType.EXPENSE), typesLeftBy(TransactionTypeFilter.EXPENSE))
        assertEquals(setOf(TransactionType.CREDIT), typesLeftBy(TransactionTypeFilter.CREDIT))
        assertEquals(setOf(TransactionType.TRANSFER), typesLeftBy(TransactionTypeFilter.TRANSFER))
        assertEquals(setOf(TransactionType.INVESTMENT), typesLeftBy(TransactionTypeFilter.INVESTMENT))
    }

    @Test
    fun `the Spending type filter keeps expenses and credit`() {
        assertEquals(setOf(TransactionType.EXPENSE, TransactionType.CREDIT), typesLeftBy(TransactionTypeFilter.SPENDING))
    }

    // ─── Categories ──────────────────────────────────────────────────────────

    @Test
    fun `a row's own category matches`() {
        val rows = listOf(tx(1, "Food"), tx(2, "Travel"))
        assertEquals(listOf(1L), ids(filterByCategories(rows, setOf("Food"), emptyList())))
    }

    @Test
    fun `a category matches in any case, as a chat figure counts it`() {
        val rows = listOf(tx(1, "food"), tx(2, "Others"), tx(3, "Others"))
        assertEquals(listOf(1L, 2L), ids(filterByCategories(rows, setOf("Food"), listOf(split(2, "FOOD")))))
    }

    @Test
    fun `a category found only in a split matches`() {
        val rows = listOf(tx(1, "Others"), tx(2, "Others"))
        assertEquals(listOf(1L), ids(filterByCategories(rows, setOf("Groceries"), listOf(split(1, "Groceries")))))
    }

    @Test
    fun `another transaction's split does not match`() {
        assertEquals(emptyList<Long>(), ids(filterByCategories(listOf(tx(1, "Others")), setOf("Groceries"), listOf(split(9, "Groceries")))))
    }

    @Test
    fun `a split row matches on its splits, not its own category`() {
        // Analytics counts nothing of it under Others, so the list must not list it there.
        assertEquals(emptyList<Long>(), ids(filterByCategories(listOf(tx(1, "Others")), setOf("Others"), listOf(split(1, "Groceries")))))
    }

    // ─── Split shares under a category filter (#1192) ────────────────────────

    private val splitTx = tx(1, "Others").copy(amount = BigDecimal("10000"))
    private val splitRows = listOf(
        TransactionSplitEntity(transactionId = 1, category = "Others", amount = BigDecimal("7000")),
        TransactionSplitEntity(transactionId = 1, category = "Shopping", amount = BigDecimal("3000")),
    )

    @Test
    fun `a split row shows and totals only its share in the filtered category`() {
        val shopping = CategorySplitShares(setOf("Shopping"), splitRows)
        assertEquals(0, BigDecimal("3000").compareTo(shopping.shareOf(splitTx)))
        val totals = calculateCurrencyGroupedTotals(listOfNotNull(shopping.forTotals(splitTx)))
        assertEquals(0, BigDecimal("3000").compareTo(totals.getTotalsForCurrency("INR").expenses))

        val others = CategorySplitShares(setOf("Others"), splitRows)
        assertEquals(0, BigDecimal("7000").compareTo(others.forTotals(splitTx)!!.amount))
    }

    @Test
    fun `sort and search use the split share the row shows`() {
        val shopping = CategorySplitShares(setOf("Shopping"), splitRows)
        val plain = tx(2, "Shopping").copy(amount = BigDecimal("5000"))
        val rows = listOf(splitTx, plain)
        assertEquals(listOf(2L, 1L), ids(sortTransactions(rows, SortOption.AMOUNT_HIGHEST, shopping::shownAmount)))
        assertEquals(listOf(1L), ids(filterBySearch(rows, "3000", emptyMap(), emptyMap(), shopping::shownAmount)))
        assertEquals(emptyList<Long>(), ids(filterBySearch(rows, "10000", emptyMap(), emptyMap(), shopping::shownAmount)))
    }

    @Test
    fun `an unsplit row keeps its full amount`() {
        val shares = CategorySplitShares(setOf("Food"), splitRows)
        val plain = tx(2, "Food")
        assertEquals(null, shares.shareOf(plain))
        assertEquals(plain, shares.forTotals(plain))
    }

    @Test
    fun `a split row's share is cut like the rest of the totals`() {
        // ₹4,000 of the ₹10,000 is other people's share (#346): Shopping's ₹3,000 counts ₹1,800.
        val lent = splitTx.copy(lentSharesTotal = BigDecimal("4000"))
        val shopping = CategorySplitShares(setOf("Shopping"), splitRows)
        assertEquals(0, BigDecimal("1800").compareTo(shopping.forTotals(lent)!!.amount))
        assertEquals(null, shopping.forTotals(splitTx.copy(excludedFromAnalytics = true)))
    }

    // ─── A blank category is Others, as a budget counts it ───────────────────

    // ₹3,000 with no category, ₹49 under Others, and ₹500 split ₹200 with no category + ₹300 Food.
    private val othersRows = listOf(
        tx(1, "").copy(amount = BigDecimal("3000")),
        tx(2, "Others").copy(amount = BigDecimal("49")),
        tx(3, "Food").copy(amount = BigDecimal("500")),
    )
    private val othersSplits = listOf(
        TransactionSplitEntity(transactionId = 3, category = "", amount = BigDecimal("200")),
        TransactionSplitEntity(transactionId = 3, category = "Food", amount = BigDecimal("300")),
    )

    @Test
    fun `a budget's Others line opens a list holding every row it counted`() {
        val listed = filterByCategories(othersRows, setOf("Others"), othersSplits)
        assertEquals(listOf(1L, 2L, 3L), ids(listed))
        val shares = CategorySplitShares(setOf("Others"), othersSplits)
        val listExpenses = calculateCurrencyGroupedTotals(listed.mapNotNull(shares::forTotals)).getTotalsForCurrency("INR").expenses
        val budgetLine = runBlocking {
            aggregateBudgetCategorySpending(
                othersRows.map { tx -> TransactionWithSplits(tx, othersSplits.filter { it.transactionId == tx.id }) },
                convertSplit = { _, amount -> amount },
                convertIncome = { it.amount },
            ).categoryAmounts.getValue("Others")
        }
        assertEquals(0, BigDecimal("3249").compareTo(budgetLine))
        assertEquals(0, budgetLine.compareTo(listExpenses))
    }

    @Test
    fun `a blank category is filterable as Others`() {
        // Else an Others filter whose only rows have no category is auto-cleared to every row.
        assertEquals(listOf("Others"), filterableCategories(listOf(tx(1, "")), listOf(split(1, "")), emptyMap()))
    }

    // ─── Ignored accounts and profile ────────────────────────────────────────

    private val ignoredKey = "Test Bank_0000"

    @Test
    fun `an ignored account's rows drop out even for All profiles`() {
        val rows = listOf(tx(1, last4 = "0000"), tx(2))
        assertEquals(listOf(2L), ids(filterTrackedByProfile(rows, null, setOf(ignoredKey), emptyMap())))
    }

    @Test
    fun `an ignored account's rows drop out even for their own profile`() {
        val rows = listOf(tx(1, last4 = "0000", profileId = 2))
        assertEquals(emptyList<Long>(), ids(filterTrackedByProfile(rows, 2, setOf(ignoredKey), emptyMap())))
    }

    @Test
    fun `no ignored accounts and All profiles keeps every row`() {
        val rows = listOf(tx(1), tx(2, bank = null, last4 = null))
        assertEquals(rows, filterTrackedByProfile(rows, null, emptySet(), emptyMap()))
    }

    @Test
    fun `a row's own profile wins over its account's`() {
        val rows = listOf(tx(1, profileId = 2))
        val accountInThree = mapOf(3L to setOf("Test Bank_1234"))
        assertEquals(listOf(1L), ids(filterTrackedByProfile(rows, 2, emptySet(), accountInThree)))
        assertEquals(emptyList<Long>(), ids(filterTrackedByProfile(rows, 3, emptySet(), accountInThree)))
    }

    @Test
    fun `a row inherits its account's profile`() {
        val accountInFive = mapOf(5L to setOf("Test Bank_1234"))
        assertEquals(listOf(1L), ids(filterTrackedByProfile(listOf(tx(1)), 5, emptySet(), accountInFive)))
    }

    @Test
    fun `a row with no profile or known account counts as Personal`() {
        val rows = listOf(tx(1, bank = null, last4 = null))
        assertEquals(listOf(1L), ids(filterTrackedByProfile(rows, ProfileEntity.PERSONAL_ID, emptySet(), emptyMap())))
        assertEquals(emptyList<Long>(), ids(filterTrackedByProfile(rows, 5, emptySet(), emptyMap())))
    }

    // ─── Account ─────────────────────────────────────────────────────────────

    @Test
    fun `the account filter matches the exact bank and last four`() {
        val rows = listOf(tx(1), tx(2, last4 = "5678"), tx(3, bank = "Other Bank"))
        assertEquals(listOf(1L), ids(filterTransactionsByAccount(rows, "Test Bank_1234")))
    }

    @Test
    fun `a wallet account includes its bank's transactions with no account suffix`() {
        val rows = listOf(tx(1, bank = "eMola", last4 = null), tx(2, bank = "eMola"), tx(3, bank = "M-Pesa", last4 = null))
        assertEquals(listOf(1L), ids(filterTransactionsByAccount(rows, "eMola_WALLET")))
    }

    @Test
    fun `no account filter keeps every row`() {
        val rows = listOf(tx(1), tx(2, last4 = "5678"))
        assertEquals(rows, filterTransactionsByAccount(rows, null))
    }

    @Test
    fun `leaving accounts out drops their rows, their cards' and a wallet's, and keeps the rest`() {
        val rows = listOf(
            tx(1), tx(2, last4 = "7777"), tx(3, last4 = "5678"), tx(4, bank = "eMola", last4 = null), tx(5, bank = null, last4 = null)
        )
        val cards = mapOf("Test Bank_7777" to "Test Bank_1234")
        fun left(vararg keys: String) = ids(withoutAccounts(rows, keys.toSet(), cards) { it })
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), left())
        assertEquals(listOf(3L, 4L, 5L), left("Test Bank_1234"))
        assertEquals(listOf(3L, 5L), left("Test Bank_1234", "eMola_WALLET"))
    }

    @Test
    fun `leaving an account out keeps another account's transfer into it`() {
        val rows = listOf(transfer(1, from = "5678", to = "1234"), transfer(2, from = "1234", to = "5678"))
        assertEquals(listOf(1L), ids(withoutAccounts(rows, setOf("Test Bank_1234"), emptyMap()) { it }))
    }

    // ─── Tracked rows of one account ─────────────────────────────────────────

    /** A manual transfer filed under its source "Test Bank ••[from]" into "Test Bank ••[to]". */
    private fun transfer(id: Long, from: String, to: String, profileId: Long? = null) =
        tx(id, type = TransactionType.TRANSFER, last4 = from, profileId = profileId).copy(
            fromBankName = "Test Bank",
            fromAccount = from,
            toBankName = "Test Bank",
            toAccount = to,
        )

    private val target = "Test Bank_1234"

    @Test
    fun `a transfer from an ignored account still shows under its tracked target`() {
        val rows = listOf(transfer(1, from = "0000", to = "1234"))
        assertEquals(listOf(1L), ids(filterTrackedTransactionsByAccount(rows, target, null, setOf(ignoredKey), emptyMap())))
    }

    @Test
    fun `an ignored account shows none of its transfers, either way`() {
        val rows = listOf(transfer(1, from = "0000", to = "1234"), transfer(2, from = "1234", to = "0000"))
        assertEquals(emptyList<Long>(), ids(filterTrackedTransactionsByAccount(rows, ignoredKey, null, setOf(ignoredKey), emptyMap())))
    }

    @Test
    fun `a transfer from another profile's account shows under the target in the target's profile`() {
        val rows = listOf(transfer(1, from = "0000", to = "1234"))
        val profiles = mapOf(3L to setOf(ignoredKey), ProfileEntity.PERSONAL_ID to setOf(target))
        assertEquals(listOf(1L), ids(filterTrackedTransactionsByAccount(rows, target, ProfileEntity.PERSONAL_ID, emptySet(), profiles)))
        assertEquals(emptyList<Long>(), ids(filterTrackedTransactionsByAccount(rows, target, 3, emptySet(), profiles)))
    }

    @Test
    fun `a profile set on the transfer itself wins over the target account's`() {
        val rows = listOf(transfer(1, from = "0000", to = "1234", profileId = 3))
        val profiles = mapOf(ProfileEntity.PERSONAL_ID to setOf(target))
        assertEquals(emptyList<Long>(), ids(filterTrackedTransactionsByAccount(rows, target, ProfileEntity.PERSONAL_ID, emptySet(), profiles)))
        assertEquals(listOf(1L), ids(filterTrackedTransactionsByAccount(rows, target, 3, emptySet(), profiles)))
    }

    @Test
    fun `the account's own rows are still judged by the account`() {
        val rows = listOf(tx(1), transfer(2, from = "1234", to = "0000"))
        val profiles = mapOf(3L to setOf(target))
        assertEquals(listOf(1L, 2L), ids(filterTrackedTransactionsByAccount(rows, target, 3, emptySet(), profiles)))
        assertEquals(emptyList<Long>(), ids(filterTrackedTransactionsByAccount(rows, target, ProfileEntity.PERSONAL_ID, emptySet(), profiles)))
    }

    @Test
    fun `a linked card's purchases show under its account, another card's do not`() {
        val rows = listOf(tx(1), tx(2, last4 = "7777"), tx(3, last4 = "8888"), tx(4, last4 = "7777", bank = "Other Bank"))
        val cards = mapOf("Test Bank_7777" to target)
        assertEquals(listOf(1L, 2L), ids(filterTrackedTransactionsByAccount(rows, target, null, emptySet(), emptyMap(), cards)))
        assertEquals(emptyList<Long>(), ids(filterTrackedTransactionsByAccount(rows, target, null, setOf(target, "Test Bank_7777"), emptyMap(), cards)))
        // A card with an account of its own isn't ignored with the one it's linked to; its rows still don't show there.
        assertEquals(emptyList<Long>(), ids(filterTrackedTransactionsByAccount(rows, target, null, setOf(target), emptyMap(), cards)))
    }

    @Test
    fun `with no account filter only tracked rows are kept`() {
        val rows = listOf(transfer(1, from = "0000", to = "1234"), tx(2))
        assertEquals(listOf(2L), ids(filterTrackedTransactionsByAccount(rows, null, null, setOf(ignoredKey), emptyMap())))
    }

    @Test
    fun `a wallet's own rows are judged like the unfiltered list, not by the other-side rule`() {
        val wallet = "eMola_WALLET"
        val rows = listOf(tx(1, bank = "eMola", last4 = null))
        val profiles = mapOf(3L to setOf(wallet))
        // Unfiltered, a row with no account number counts as Personal (hidden under Business).
        assertEquals(ids(filterTrackedByProfile(rows, 3, emptySet(), profiles)), ids(filterTrackedTransactionsByAccount(rows, wallet, 3, emptySet(), profiles)))
        assertEquals(ids(filterTrackedByProfile(rows, ProfileEntity.PERSONAL_ID, emptySet(), profiles)), ids(filterTrackedTransactionsByAccount(rows, wallet, ProfileEntity.PERSONAL_ID, emptySet(), profiles)))
    }

    @Test
    fun `an own row the profile drops does not hide the transfer`() {
        val savings = "Test Bank_5678"
        val income = tx(1, type = TransactionType.INCOME, last4 = "5678", profileId = 3)
        val rows = listOf(income, transfer(2, from = "1234", to = "5678"))
        assertEquals(listOf(2L), ids(filterTrackedTransactionsByAccount(rows, savings, ProfileEntity.PERSONAL_ID, emptySet(), emptyMap())))
        // In the profile that tracks the income, the income still hides the transfer.
        assertEquals(listOf(1L), ids(filterTrackedTransactionsByAccount(rows, savings, 3, emptySet(), emptyMap())))
    }

    @Test
    fun `with no account filter the result is the tracked rows`() {
        val rows = listOf(transfer(1, from = "0000", to = "1234"), tx(2), tx(3, profileId = 3))
        val profiles = mapOf(3L to setOf(target))
        assertEquals(
            filterTrackedByProfile(rows, 3, setOf(ignoredKey), profiles),
            filterTrackedTransactionsByAccount(rows, "", 3, setOf(ignoredKey), profiles),
        )
    }

    // ─── Tag ─────────────────────────────────────────────────────────────────

    private val tagged = mapOf(1L to listOf("Home", "Work Trip"), 2L to listOf("Work"))

    @Test
    fun `the tag filter matches the whole tag and ignores case`() {
        val rows = listOf(tx(1), tx(2))
        assertEquals(listOf(1L), ids(filterByTag(rows, "work trip", tagged)))
    }

    @Test
    fun `a partial tag does not match`() {
        assertEquals(emptyList<Long>(), ids(filterByTag(listOf(tx(1)), "Trip", tagged)))
    }

    @Test
    fun `an untagged row is excluded`() {
        assertEquals(emptyList<Long>(), ids(filterByTag(listOf(tx(3)), "Home", tagged)))
    }

    @Test
    fun `no tag filter keeps every row`() {
        val rows = listOf(tx(1), tx(3))
        assertEquals(rows, filterByTag(rows, null, tagged))
    }

    @Test
    fun `a second required tag keeps only rows carrying both`() {
        val tags = mapOf(1L to listOf("Work", "Trip"), 2L to listOf("Work"), 3L to listOf("Trip"))
        val rows = listOf(tx(1), tx(2), tx(3))
        assertEquals(listOf(1L), ids(filterByTag(rows, "Work", tags, "trip")))
        assertEquals(listOf(1L, 2L), ids(filterByTag(rows, "Work", tags)))
    }

    @Test
    fun `a removed or deleted first tag promotes the second`() {
        assertEquals("Trip" to null, normalizeTags(null, "Trip")) // first chip removed
        assertEquals("Trip" to null, normalizeTags("Work", "Trip") { it == "Trip" }) // first deleted
        assertEquals("Work" to null, normalizeTags("Work", "Trip") { it == "Work" }) // second deleted
        assertEquals(null to null, normalizeTags("Work", "Trip") { false })
        assertEquals("Work" to "Trip", normalizeTags("Work", "Trip"))
    }

    // ─── Filterable categories ───────────────────────────────────────────────

    @Test
    fun `a split's category is filterable`() {
        assertEquals(listOf("Food", "Groceries"), filterableCategories(listOf(tx(1)), listOf(split(1, "Groceries")), emptyMap()))
    }

    @Test
    fun `the parent of a present sub-category is filterable`() {
        assertEquals(listOf("Living", "Rent"), filterableCategories(listOf(tx(1, "Rent")), emptyList(), mapOf("Rent" to "Living")))
    }

    @Test
    fun `splits of rows outside the list do not count`() {
        assertEquals(listOf("Food"), filterableCategories(listOf(tx(1)), listOf(split(9, "Groceries")), emptyMap()))
    }

    @Test
    fun `filterable categories are distinct and sorted`() {
        val rows = listOf(tx(1, "Travel"), tx(2, "Food"), tx(3, "Travel"))
        assertEquals(listOf("Food", "Travel"), filterableCategories(rows, listOf(split(2, "Food")), emptyMap()))
    }

    // ─── Refunds under a category filter (#1376) ─────────────────────────────

    private fun refund(
        id: Long,
        budgetCategory: String?,
        category: String = "Refunds",
        impact: BudgetImpactType = BudgetImpactType.DEDUCT_SPENT,
    ) = tx(id, category = category, type = TransactionType.INCOME)
        .copy(budgetImpactType = impact, budgetCategory = budgetCategory)

    private fun listed(vararg rows: TransactionEntity, filter: Set<String>, splits: List<TransactionSplitEntity> = emptyList()) =
        ids(filterByCategories(rows.toList(), filter, splits))

    @Test
    fun `a split refund comes off its budget category whole`() {
        val row = refund(1, "Food").copy(amount = BigDecimal("100"))
        val shares = CategorySplitShares(setOf("Food"), listOf(split(1, "Travel")))
        assertEquals(BigDecimal("100"), shares.shownAmount(row))
        assertEquals(BigDecimal("100"), shares.forTotals(row)?.amount)
    }

    @Test
    fun `a refund's budget category and its parent are filterable`() {
        assertEquals(listOf("Food", "Living", "Refunds"), filterableCategories(listOf(refund(1, "Food")), emptyList(), mapOf("Food" to "Living")))
    }

    @Test
    fun `a refund is listed under the budget category it came off`() {
        assertEquals(listOf(1L), listed(refund(1, "Food"), filter = setOf("Food")))
    }

    @Test
    fun `a refund off another category is not listed`() {
        assertEquals(emptyList<Long>(), listed(refund(1, "Shopping"), filter = setOf("Food")))
    }

    @Test
    fun `a refund with no budget category counts under Others`() {
        assertEquals(listOf(1L, 2L), listed(refund(1, null), refund(2, " ".trim()), filter = setOf("Others")))
        assertEquals(emptyList<Long>(), listed(refund(1, null), filter = setOf("Food")))
    }

    @Test
    fun `the refund match ignores case`() {
        assertEquals(listOf(1L), listed(refund(1, "food"), filter = setOf("Food")))
    }

    @Test
    fun `income that is not a refund is not pulled in by its budget category`() {
        assertEquals(emptyList<Long>(), listed(refund(1, "Food", impact = BudgetImpactType.ADD_TO_LIMIT), filter = setOf("Food")))
    }

    @Test
    fun `a spending figure qualifies a split refund only by its budget category`() {
        val childRefund = refund(1, "Coffee")
        val split = split(1, "Food")

        assertEquals(listOf(1L), listed(childRefund, filter = setOf("Food"), splits = listOf(split)))
        val scoped = filterByCategories(listOf(childRefund), setOf("Food"), listOf(split), refundsByBudgetCategory = true)
        assertEquals(emptyList<Long>(), ids(scoped))
    }

    @Test
    fun `a refund still shows under its own category`() {
        assertEquals(listOf(1L), listed(refund(1, "Food"), filter = setOf("Refunds")))
    }

    @Test
    fun `split rows still match by their splits`() {
        val splitRow = tx(1, category = "Shopping")
        assertEquals(listOf(1L), listed(splitRow, filter = setOf("Food"), splits = listOf(split(1, "Food"))))
        assertEquals(emptyList<Long>(), listed(splitRow, filter = setOf("Shopping"), splits = listOf(split(1, "Food"))))
    }

    @Test
    fun `a listed refund nets the expenses once and is not income`() {
        val rows = listOf(tx(1).copy(amount = BigDecimal("100")), refund(2, "Food").copy(amount = BigDecimal("30")))
        val totals = calculateCurrencyGroupedTotals(rows).getTotalsForCurrency(rows[0].currency)
        assertEquals(0, BigDecimal("70").compareTo(totals.expenses))
        assertEquals(0, BigDecimal.ZERO.compareTo(totals.income))
    }
}
