package com.pennywiseai.tracker.data.beancount

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TagEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionLinkEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class BeancountSerializerTest {

    private val serializer = BeancountSerializer()

    @Test
    fun testSerializeNeedsAndWantsBuckets() {
        val dt = LocalDateTime.of(2026, 11, 20, 14, 30)

        val txNeeds = TransactionEntity(
            id = 1,
            amount = BigDecimal("500.00"),
            merchantName = "Nature's Basket",
            category = "Groceries",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            bankName = "HDFC",
            accountNumber = "1234",
            transactionHash = "hash1"
        )

        val txWants = TransactionEntity(
            id = 2,
            amount = BigDecimal("1200.00"),
            merchantName = "Zara",
            category = "Shopping",
            transactionType = TransactionType.CREDIT,
            dateTime = dt,
            bankName = "ICICI",
            accountNumber = "5678",
            transactionHash = "hash2"
        )

        val tagsMap = mapOf(
            1L to listOf(TagEntity(id = 10, name = "Needs"), TagEntity(id = 11, name = "Weekly")),
            2L to listOf(TagEntity(id = 12, name = "Wants"))
        )

        val context = BeancountSerializer.ExportContext(
            transactions = listOf(txNeeds, txWants),
            tags = tagsMap,
            operatingCurrency = "INR"
        )

        val output = serializer.serialize(context)

        // Verify Needs bucket
        assertTrue(output.contains("Expenses:Needs:Groceries  500.00 INR"))
        assertTrue(output.contains("Assets:Bank:HDFC:1234  -500.00 INR"))
        assertTrue(output.contains("#Weekly"))
        org.junit.Assert.assertFalse(output.contains("#Needs"))
        org.junit.Assert.assertFalse(output.contains("#Wants"))

        // Verify Wants bucket on credit card
        assertTrue(output.contains("Expenses:Wants:Shopping  1200.00 INR"))
        assertTrue(output.contains("Liabilities:CreditCard:ICICI:5678  -1200.00 INR"))
    }

    @Test
    fun testSerializeNeedsWantsFromCategoryDefaults() {
        val dt = LocalDateTime.of(2026, 11, 20, 14, 30)

        val txGroceries = TransactionEntity(
            id = 1,
            amount = BigDecimal("500.00"),
            merchantName = "Nature's Basket",
            category = "Groceries",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            bankName = "HDFC",
            accountNumber = "1234",
            transactionHash = "hash1"
        )

        val txDining = TransactionEntity(
            id = 2,
            amount = BigDecimal("1200.00"),
            merchantName = "Cafe",
            category = "Food & Dining",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            bankName = "HDFC",
            accountNumber = "1234",
            transactionHash = "hash2"
        )

        val context = BeancountSerializer.ExportContext(
            transactions = listOf(txGroceries, txDining),
            categoryDefaultTags = mapOf("Groceries" to "NEEDS", "Food & Dining" to "WANTS"),
            operatingCurrency = "INR"
        )

        val output = serializer.serialize(context)
        assertTrue(output.contains("Expenses:Needs:Groceries  500.00 INR"))
        assertTrue(output.contains("Expenses:Wants:FoodAndDining  1200.00 INR"))
        org.junit.Assert.assertFalse(output.contains("Expenses:Other:"))
        org.junit.Assert.assertFalse(output.contains("Expenses:Mixed_Tags:"))
    }

    @Test
    fun testSerializeLinkedRefunds() {
        val dt = LocalDateTime.of(2026, 11, 15, 10, 0)
        val parent = TransactionEntity(
            id = 101,
            amount = BigDecimal("1000.00"),
            merchantName = "Amazon",
            category = "Electronics",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            bankName = "HDFC",
            accountNumber = "1234",
            transactionHash = "hashP"
        )

        val refund = TransactionEntity(
            id = 102,
            amount = BigDecimal("300.00"),
            merchantName = "Amazon Refund",
            category = "Refund",
            transactionType = TransactionType.INCOME,
            dateTime = dt.plusDays(3),
            bankName = "HDFC",
            accountNumber = "1234",
            transactionHash = "hashR"
        )

        val link = TransactionLinkEntity(
            id = 1,
            expenseId = 101,
            incomeId = 102,
            expenseAmount = BigDecimal("300.00"),
            incomeAmount = BigDecimal("300.00"),
            createdAt = dt.plusDays(3)
        )

        val context = BeancountSerializer.ExportContext(
            transactions = listOf(parent, refund),
            links = listOf(link),
            operatingCurrency = "INR"
        )

        val output = serializer.serialize(context)

        // Parent should have net expense + receivable offset
        assertTrue(output.contains("hash: \"hashP\""))
        assertTrue(output.contains("^pw-hashP"))
        assertTrue(output.contains("Expenses:Wants:Electronics  700.00 INR"))
        assertTrue(output.contains("Assets:Receivables:Pending  300.00 INR"))
        assertTrue(output.contains("Assets:Bank:HDFC:1234  -1000.00 INR"))

        // Child refund should credit bank and debit receivable
        assertTrue(output.contains("Assets:Bank:HDFC:1234  300.00 INR"))
        assertTrue(output.contains("Assets:Receivables:Pending  -300.00 INR"))
    }

    @Test
    fun testSerializeBalanceAssertion() {
        val dt = LocalDateTime.of(2026, 11, 20, 0, 0)
        val balance = AccountBalanceEntity(
            id = 1,
            bankName = "HDFC",
            accountLast4 = "1234",
            balance = BigDecimal("25000.50"),
            timestamp = dt,
            currency = "INR"
        )

        val context = BeancountSerializer.ExportContext(
            transactions = emptyList(),
            balances = listOf(balance),
            operatingCurrency = "INR"
        )

        val output = serializer.serialize(context)
        assertTrue(output.contains("2026-11-20 balance Assets:Bank:HDFC:1234  25000.50 INR"))
    }

    @Test
    fun testSerializeAmpersandAndMixedTagsAndExcluded() {
        val dt = LocalDateTime.of(2026, 11, 20, 18, 0)

        // 1. Transaction with Food & Dining and both Needs and Wants tags
        val txMixed = TransactionEntity(
            id = 501,
            amount = BigDecimal("450.50"),
            merchantName = "Restaurant",
            category = "Food & Dining",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            bankName = "HDFC",
            accountNumber = "1234",
            transactionHash = "hashMixed",
            excludedFromAnalytics = false
        )

        // 2. Transaction marked as excluded from analytics
        val txExcluded = TransactionEntity(
            id = 502,
            amount = BigDecimal("150.00"),
            merchantName = "Coffee Shop",
            category = "Food & Dining",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            bankName = "HDFC",
            accountNumber = "1234",
            transactionHash = "hashExcluded",
            excludedFromAnalytics = true
        )

        val tagsMap = mapOf(
            501L to listOf(TagEntity(id = 1, name = "Needs"), TagEntity(id = 2, name = "Wants"))
        )

        val context = BeancountSerializer.ExportContext(
            transactions = listOf(txMixed, txExcluded),
            tags = tagsMap,
            operatingCurrency = "INR"
        )

        val output = serializer.serialize(context)

        // Verify & -> And conversion and Needs wins over Wants (mutual exclusivity)
        assertTrue(output.contains("Expenses:Needs:FoodAndDining  450.50 INR"))
        // Needs and Wants are stripped from directive tags
        org.junit.Assert.assertFalse(output.contains("#Needs"))
        org.junit.Assert.assertFalse(output.contains("#Wants"))

        // Verify custom excluded directive and its complete metadata
        assertTrue(output.contains("custom \"pennywise-excluded-transaction\" \"Coffee Shop\" \"Food & Dining\""))
        assertTrue(output.contains("excluded_from_analytics: \"true\""))
        assertTrue(output.contains("bank_account: \"Assets:Bank:HDFC:1234\""))
        assertTrue(output.contains("category_account: \"Expenses:Wants:FoodAndDining\""))
        assertTrue(output.contains("amount: \"150.00\""))
        // Defaults one_time and personal must be omitted from metadata
        org.junit.Assert.assertFalse(output.contains("status: \"one_time\""))
        org.junit.Assert.assertFalse(output.contains("classification: \"personal\""))
        // Postings must be omitted so Fava does not calculate this transaction into expenses or balances
        org.junit.Assert.assertFalse(output.contains("Expenses:Wants:FoodAndDining  150.00 INR"))
    }

    @Test
    fun testSerializePartialLinkedIncomeWithNetIncome() {
        val dt = LocalDateTime.of(2026, 11, 20, 12, 0)
        val expense = TransactionEntity(
            id = 201,
            amount = BigDecimal("66.00"),
            merchantName = "Cafe Coffee Day",
            category = "Food & Dining",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            bankName = "HDFC",
            accountNumber = "1234",
            transactionHash = "hashExp"
        )

        val income = TransactionEntity(
            id = 202,
            amount = BigDecimal("95.00"),
            merchantName = "Friend UPI",
            category = "Salary",
            transactionType = TransactionType.INCOME,
            dateTime = dt.plusHours(1),
            bankName = "HDFC",
            accountNumber = "1234",
            transactionHash = "hashInc"
        )

        val link = TransactionLinkEntity(
            id = 1,
            expenseId = 201,
            incomeId = 202,
            expenseAmount = BigDecimal("66.00"),
            incomeAmount = BigDecimal("66.00"),
            createdAt = dt.plusHours(1)
        )

        val context = BeancountSerializer.ExportContext(
            transactions = listOf(expense, income),
            links = listOf(link),
            operatingCurrency = "INR"
        )

        val output = serializer.serialize(context)

        // Expense should have 66.00 offset to Receivables and -66.00 from Bank
        assertTrue(output.contains("Assets:Receivables:Pending  66.00 INR"))
        assertTrue(output.contains("Assets:Bank:HDFC:1234  -66.00 INR"))

        // Income should have +95.00 to Bank, -66.00 to Receivables, and -29.00 to Income:Salary
        assertTrue(output.contains("Assets:Bank:HDFC:1234  95.00 INR"))
        assertTrue(output.contains("Assets:Receivables:Pending  -66.00 INR"))
        assertTrue(output.contains("Income:Salary  -29.00 INR"))
    }

    @Test
    fun testSerializeIncomeLinkedToMultipleExpensesWithSplits() {
        val dt = LocalDateTime.of(2026, 11, 19, 14, 0)
        val exp1 = TransactionEntity(
            id = 11,
            amount = BigDecimal("105.00"),
            merchantName = "Bharat",
            category = "Bills & Utilities",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            bankName = "IndusindBank",
            accountNumber = "1234",
            transactionHash = "hashExp1"
        )
        val exp2 = TransactionEntity(
            id = 12,
            amount = BigDecimal("80.00"),
            merchantName = "Merchant2",
            category = "Others",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            bankName = "IndusindBank",
            accountNumber = "1234",
            transactionHash = "hashExp2"
        )
        val inc = TransactionEntity(
            id = 13,
            amount = BigDecimal("8010.00"),
            merchantName = "Employer",
            category = "Income",
            transactionType = TransactionType.INCOME,
            dateTime = dt.minusDays(5),
            bankName = "IndusindBank",
            accountNumber = "1234",
            transactionHash = "hashInc",
            isRecurring = true,
            profileId = com.pennywiseai.tracker.data.database.entity.ProfileEntity.BUSINESS_ID
        )

        val link1 = TransactionLinkEntity(id = 1, expenseId = 11, incomeId = 13, expenseAmount = BigDecimal("105.00"), incomeAmount = BigDecimal("105.00"))
        val link2 = TransactionLinkEntity(id = 2, expenseId = 12, incomeId = 13, expenseAmount = BigDecimal("80.00"), incomeAmount = BigDecimal("80.00"))

        val splits = mapOf(
            13L to listOf(
                com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity(id = 1, transactionId = 13, category = "Salary", amount = BigDecimal("4005.00")),
                com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity(id = 2, transactionId = 13, category = "Bonus", amount = BigDecimal("4005.00"))
            )
        )

        val context = BeancountSerializer.ExportContext(
            transactions = listOf(exp1, exp2, inc),
            links = listOf(link1, link2),
            splits = splits,
            operatingCurrency = "INR"
        )

        val output = serializer.serialize(context)

        // Exp 1 has link tag ^pw-hashExp1
        assertTrue(output.contains("^pw-hashExp1"))
        // Exp 2 has link tag ^pw-hashExp2
        assertTrue(output.contains("^pw-hashExp2"))
        // Income must have BOTH link tags!
        assertTrue(output.contains("^pw-hashExp1") && output.contains("^pw-hashExp2"))

        // Income has non-default status recurring and classification business
        assertTrue(output.contains("status: \"recurring\""))
        assertTrue(output.contains("classification: \"business\""))

        // Exp 1 has default status one_time and classification personal -> both omitted
        org.junit.Assert.assertFalse(output.contains("status: \"one_time\""))
        org.junit.Assert.assertFalse(output.contains("classification: \"personal\""))

        // Income has individual receivable postings
        assertTrue(output.contains("Assets:Receivables:Pending  -105.00 INR"))
        assertTrue(output.contains("Assets:Receivables:Pending  -80.00 INR"))

        // Splits metadata is serialized
        assertTrue(output.contains("splits: \"Salary:4005.00 | Bonus:4005.00\""))

        // Double-entry postings for split income
        assertTrue(output.contains("Income:Salary  -3912.50 INR"))
        assertTrue(output.contains("Income:Bonus  -3912.50 INR"))
    }

    @Test
    fun testSerializeGroupsGoalsAndSurplusReimbursement() {
        val dt = LocalDateTime.of(2026, 11, 20, 10, 0)
        val exp = TransactionEntity(
            id = 201,
            amount = BigDecimal("100.00"),
            merchantName = "Hotel",
            category = "Travel",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            bankName = "IndusindBank",
            accountNumber = "1234",
            groupId = 999L,
            transactionHash = "hashExp"
        )

        val refund = TransactionEntity(
            id = 202,
            amount = BigDecimal("150.00"),
            merchantName = "Company Payout",
            category = "Reimbursement",
            transactionType = TransactionType.INCOME,
            dateTime = dt.plusDays(1),
            bankName = "IndusindBank",
            accountNumber = "1234",
            transactionHash = "hashRef"
        )

        val link = TransactionLinkEntity(
            id = 1,
            expenseId = 201,
            incomeId = 202,
            expenseAmount = BigDecimal("150.00"),
            incomeAmount = BigDecimal("150.00"),
            createdAt = dt.plusDays(1)
        )

        val goal = com.pennywiseai.tracker.data.database.entity.GoalEntity(
            id = 1,
            name = "Goa Trip",
            targetAmount = BigDecimal("50000.00"),
            currency = "INR",
            createdAt = dt
        )

        val context = BeancountSerializer.ExportContext(
            transactions = listOf(exp, refund),
            links = listOf(link),
            groups = mapOf(999L to "Trip to Goa"),
            goals = listOf(goal),
            operatingCurrency = "INR"
        )

        val output = serializer.serialize(context)

        // Tag format check: #group:TripToGoa
        assertTrue(output.contains("#group:TripToGoa"))

        // Goal format check: custom "budget"
        assertTrue(output.contains("custom \"budget\" Assets:Savings:GoaTrip \"50000.00 INR\""))

        // Surplus reimbursement should book excess to Income:Reimbursements
        assertTrue(output.contains("Income:Reimbursements  -50.00 INR"))
        assertTrue(output.contains("Assets:Receivables:Pending  100.00 INR"))
    }

    @Test
    fun testSerializeNeedsWants_fallbackToSeedDefaultsWhenCategoryDefaultTagsEmpty() {
        val dt = LocalDateTime.of(2026, 11, 20, 14, 30)

        val txGroceries = TransactionEntity(
            id = 1,
            amount = BigDecimal("450.00"),
            merchantName = "Supermarket",
            category = "Groceries",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            bankName = "HDFC",
            accountNumber = "1234",
            transactionHash = "hash1"
        )

        val txShopping = TransactionEntity(
            id = 2,
            amount = BigDecimal("999.00"),
            merchantName = "Apparel Store",
            category = "Shopping",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            bankName = "HDFC",
            accountNumber = "1234",
            transactionHash = "hash2"
        )

        val context = BeancountSerializer.ExportContext(
            transactions = listOf(txGroceries, txShopping),
            categoryDefaultTags = emptyMap(),
            operatingCurrency = "INR"
        )

        val output = serializer.serialize(context)
        // Groceries is a seed NEED -> Expenses:Needs:Groceries
        assertTrue(output.contains("Expenses:Needs:Groceries  450.00 INR"))
        // Shopping is a seed WANT -> Expenses:Wants:Shopping
        assertTrue(output.contains("Expenses:Wants:Shopping  999.00 INR"))
        org.junit.Assert.assertFalse(output.contains("Expenses:Groceries"))
        org.junit.Assert.assertFalse(output.contains("Expenses:Shopping"))
    }

    @Test
    fun testSerializeSplits_preservesNeedsAndWantsPrefixOnAllSplitLegs() {
        val dt = LocalDateTime.of(2026, 11, 20, 14, 30)

        val tx = TransactionEntity(
            id = 10,
            amount = BigDecimal("1500.00"),
            merchantName = "Department Store",
            category = "Shopping",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            bankName = "HDFC",
            accountNumber = "1234",
            transactionHash = "hashSplit"
        )

        val splits = listOf(
            com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity(id = 1, transactionId = 10, category = "Groceries", amount = BigDecimal("600.00")),
            com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity(id = 2, transactionId = 10, category = "Entertainment", amount = BigDecimal("900.00"))
        )

        val context = BeancountSerializer.ExportContext(
            transactions = listOf(tx),
            splits = mapOf(10L to splits),
            operatingCurrency = "INR"
        )

        val output = serializer.serialize(context)
        // Split legs: Groceries is a NEED, Entertainment is a WANT
        assertTrue(output.contains("Expenses:Needs:Groceries  600.00 INR"))
        assertTrue(output.contains("Expenses:Wants:Entertainment  900.00 INR"))
        assertTrue(output.contains("Assets:Bank:HDFC:1234  -1500.00 INR"))
        org.junit.Assert.assertFalse(output.contains("Expenses:Groceries"))
        org.junit.Assert.assertFalse(output.contains("Expenses:Entertainment"))
    }

    @Test
    fun testSerializeAndRoundTripLinkedDuplicateWithoutFavaPostings() {
        val dt = LocalDateTime.of(2026, 12, 10, 11, 7, 4)
        val winner = TransactionEntity(
            id = 100,
            amount = BigDecimal("500.00"),
            merchantName = "Vendor",
            category = "Food & Dining",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            bankName = "HDFC Bank",
            accountNumber = "1234",
            smsSender = "HDFCBK",
            smsBody = "Spent Rs 500 at Vendor",
            transactionHash = "sms_winner_hash"
        )
        val duplicate = TransactionEntity(
            id = 101,
            amount = BigDecimal("500.00"),
            merchantName = "Vendor",
            category = "Food & Dining",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt.minusMinutes(2),
            bankName = "HDFC Bank",
            accountNumber = "1234",
            smsSender = "EMAIL:alerts@hdfcbank.bank.in",
            smsBody = "Email alert Rs 500 at Vendor",
            transactionHash = "email_dup_hash",
            duplicateOfId = 100L
        )

        val output = serializer.serialize(
            BeancountSerializer.ExportContext(
                transactions = listOf(winner, duplicate),
                operatingCurrency = "INR"
            )
        )

        assertTrue(output.contains("""custom "pennywise-duplicate-transaction""""))
        assertTrue(output.contains("""duplicate_of_hash: "sms_winner_hash""""))
        assertTrue(output.contains("""is_duplicate: "true""""))
        assertTrue(output.contains("""sender: "EMAIL:alerts@hdfcbank.bank.in""""))
        assertTrue(output.contains("""body: "Email alert Rs 500 at Vendor""""))
        org.junit.Assert.assertFalse(output.contains("sms_sender:"))
        org.junit.Assert.assertFalse(output.contains("sms_body:"))

        // Round-trip via BeancountParser + BeancountMetadataMapper
        val ledger = BeancountParser().parse(java.io.StringReader(output))
        assertEquals(2, ledger.transactions.size)
        val dupTx = ledger.transactions.first { it.metadata["hash"] == "email_dup_hash" }
        val norm = BeancountMetadataMapper.normalize(
            metadata = dupTx.metadata,
            directiveDate = dupTx.date,
            isDirectiveDuplicate = dupTx.metadata["is_duplicate"].equals("true", ignoreCase = true)
        )
        assertTrue(norm.isDuplicate)
        assertEquals("sms_winner_hash", norm.duplicateOfHash)
        assertEquals("EMAIL:alerts@hdfcbank.bank.in", norm.smsSender)
        assertEquals("Email alert Rs 500 at Vendor", norm.smsBody)
    }
}
