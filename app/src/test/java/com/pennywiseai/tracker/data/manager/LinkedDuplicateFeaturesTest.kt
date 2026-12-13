package com.pennywiseai.tracker.data.manager

import com.pennywiseai.parser.core.email.EmailParserRegistry
import com.pennywiseai.shared.data.bootstrap.DefaultCategoryData
import com.pennywiseai.tracker.aiaccess.AiToolLogic
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.demo.DemoDataStore
import com.pennywiseai.tracker.receiver.BankNotificationConfig
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class LinkedDuplicateFeaturesTest {

    @Test
    fun `supported email bank list includes HDFC Bank with alert types`() {
        val infos = EmailParserRegistry.getSupportedBankInfos()
        assertTrue(infos.isNotEmpty())
        val hdfc = infos.firstOrNull { it.bankName.contains("HDFC", ignoreCase = true) }
        assertTrue("HDFC Bank should be listed in EmailParserRegistry", hdfc != null)
        assertTrue("HDFC Bank should expose supported alert types", hdfc!!.alertTypes.isNotEmpty())
    }

    @Test
    fun `notificationHash is deterministic per message and distinct across timestamps`() {
        val h1 = BankNotificationConfig.notificationHash("slice", "Spent Rs 500 at Coffee", 1000L)
        val h1Same = BankNotificationConfig.notificationHash("slice", "Spent Rs 500 at Coffee", 1000L)
        val h2 = BankNotificationConfig.notificationHash("slice", "Spent Rs 500 at Coffee", 2000L)

        assertTrue(h1.startsWith("notif:"))
        assertEquals(h1, h1Same)
        assertNotEquals(h1, h2)
    }

    @Test
    fun `demoDataStore covers all transaction types, built-in categories, duplicates, and plan entities`() {
        val store = DemoDataStore()
        val all = store.transactions.value
        val activeWinners = all.filter { !it.isDeleted && it.duplicateOfId == null }
        val duplicates = all.filter { !it.isDeleted && it.duplicateOfId != null }

        // Every TransactionType is demonstrated
        val presentTypes = activeWinners.map { it.transactionType }.toSet()
        assertTrue(TransactionType.entries.all { it in presentTypes })

        // Every built-in category from DefaultCategoryData is demonstrated
        val presentCategories = activeWinners.map { it.category }.toSet()
        val missingCategories = DefaultCategoryData.ALL.map { it.name }.filterNot { it in presentCategories }
        assertTrue("Missing built-in categories in DemoDataStore: $missingCategories", missingCategories.isEmpty())

        // Duplicates, links, splits, loans, groups, goals, budgets, locations, cards, recurring, excluded all present
        assertTrue("Demo mode should include linked duplicates", duplicates.isNotEmpty())
        assertTrue(store.links.value.isNotEmpty())
        assertTrue(store.splits.value.isNotEmpty())
        assertTrue(store.loans.value.isNotEmpty())
        assertTrue(store.loanShares.value.isNotEmpty())
        assertTrue(store.groups.value.isNotEmpty())
        assertTrue(store.goals.value.isNotEmpty())
        assertTrue(store.goalContributions.value.isNotEmpty())
        assertTrue(store.budgets.value.isNotEmpty())
        assertTrue(store.budgetCategories.value.isNotEmpty())
        assertTrue(store.locations.value.isNotEmpty())
        assertTrue(store.cards.value.isNotEmpty())
        assertTrue(store.recurringTransactions.value.isNotEmpty())
        assertTrue(activeWinners.any { it.excludedFromAnalytics })
        assertTrue(activeWinners.any { !it.isTagReviewed })
    }

    @Test
    fun `AiToolLogic excludes linked duplicates from search and spendingSummary even when includeExcluded is true`() {
        val winner = TransactionEntity(
            id = 1L,
            amount = BigDecimal("100.00"),
            merchantName = "Coffee Shop",
            category = "Food & Dining",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.of(2026, 12, 10, 10, 0),
            currency = "USD",
            transactionHash = "w1"
        )
        val duplicate = TransactionEntity(
            id = 2L,
            amount = BigDecimal("100.00"),
            merchantName = "Coffee Shop Email",
            category = "Food & Dining",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.of(2026, 12, 10, 10, 1),
            currency = "USD",
            duplicateOfId = 1L,
            excludedFromAnalytics = false,
            transactionHash = "d2"
        )

        val searchOut = AiToolLogic.searchTransactions(
            all = listOf(winner, duplicate),
            query = null,
            category = null,
            type = null,
            limit = 50,
            includeExcluded = true
        )
        assertEquals(1, searchOut["total_matches"]!!.jsonPrimitive.content.toInt())
        assertEquals(1, searchOut["transactions"]!!.jsonArray.size)

        val summaryOut = AiToolLogic.spendingSummary(
            all = listOf(winner, duplicate),
            groupBy = "category",
            type = "EXPENSE"
        )
        val groups = summaryOut["groups"]!!.jsonArray
        assertEquals(1, groups.size)
        assertEquals(1, groups[0].jsonObject["count"]!!.jsonPrimitive.content.toInt())
        val grandTotal = summaryOut["grand_total"]!!.jsonArray
        assertEquals(0, BigDecimal("100.00").compareTo(BigDecimal(grandTotal[0].jsonObject["amount"]!!.jsonPrimitive.content)))
    }
}
