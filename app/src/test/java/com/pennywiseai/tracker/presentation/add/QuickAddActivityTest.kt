package com.pennywiseai.tracker.presentation.add

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

/** The quick cash add: the order of its category chips and where a voice entry goes. */
class QuickAddActivityTest {

    @Test
    fun `most-used categories lead and Others trails`() {
        val categories = listOf("Food", "Others", "Transport", "Groceries", "Bills")
            .map { CategoryEntity(name = it, color = "#000000") }
        val ranked = QuickAddActivity.rankCategories(categories, listOf("Others", "Groceries", "Food"), others = "Others")
        assertEquals(listOf("Groceries", "Food", "Transport", "Bills", "Others"), ranked.map { it.name })
    }

    @Test
    fun `a spoken transfer goes to the one account that fits, or none`() {
        fun account(bank: String, last4: String, card: Boolean = false, currency: String = "INR", profile: Long = 1) = AccountBalanceEntity(
            bankName = bank, accountLast4 = last4, balance = BigDecimal.TEN, timestamp = LocalDateTime.of(2026, 1, 10, 9, 0),
            currency = currency, sourceType = "MANUAL", isCreditCard = card, profileId = profile
        )
        val hdfc = account("HDFC Bank", "1111")
        val icici = account("ICICI Bank", "2222")
        val iciciCard = account("ICICI Bank", "3333", card = true)
        fun target(words: String, vararg accounts: AccountBalanceEntity, from: AccountBalanceEntity? = hdfc) =
            QuickAddActivity.transferTarget(words, accounts.toList(), "INR", 1, from)?.accountLast4

        assertEquals("2222", target("Transferred from HDFC bank to ICICI Bank", hdfc, icici, iciciCard))
        assertEquals("3333", target("Transferred from HDFC bank to ICICI credit card", hdfc, icici, iciciCard))
        assertEquals("3333", target("Transferred from HDFC to ICICI", hdfc, iciciCard))
        // "Card" said of the account it leaves doesn't pick a card to go to.
        assertEquals("2222", target("Transferred to ICICI Bank from my HDFC card", hdfc, icici, iciciCard))
        // Another profile's account is neither picked nor in the way.
        assertEquals("2222", target("Transferred from HDFC to ICICI", hdfc, icici, account("ICICI Bank", "6666", profile = 2)))
        // A card asked for that isn't there, two that fit, the account it leaves, or another currency: the user picks.
        assertEquals(null, target("Transferred from HDFC to ICICI", hdfc, icici, account("ICICI Bank", "4444")))
        assertEquals(null, target("Transferred from HDFC to HDFC", hdfc))
        assertEquals(null, target("Transferred from HDFC to my ICICI card", hdfc, icici))
        assertEquals(null, target("Transferred from HDFC to ICICI", hdfc, account("ICICI Bank", "5555", currency = "USD")))
    }

    @Test
    fun `accounts come from the selected profile and currency, cash first, last used first`() {
        val day = LocalDateTime.of(2026, 1, 10, 9, 0)
        fun account(
            name: String,
            balance: Int,
            usedDaysAgo: Long,
            profile: Long = 1,
            currency: String = "JOD",
            type: String = "CASH",
            source: String = "MANUAL"
        ) = AccountBalanceEntity(
            bankName = name, accountLast4 = "0000", balance = BigDecimal(balance),
            timestamp = day.minusDays(usedDaysAgo), accountType = type, currency = currency, profileId = profile,
            sourceType = source, isCreditCard = type == "CREDIT"
        )
        // Sorted by balance, as the DAO returns them: the biggest isn't the one in use.
        val accounts = listOf(
            account("Business cash", 900, 0, profile = 2),
            account("Home box", 300, 5, type = "cash"),
            account("Wallet", 40, 1),
            account("Travel", 200, 0, currency = "USD"),
            account("Bank", 1000, 0, type = "SAVINGS"),
            account("Card", 0, 3, type = "CREDIT"),
            // Never a loan: a quick spend would raise what's owed.
            account("Home loan", 50000, 0, type = "LOAN"),
            // An SMS account stored with the old INR default is in its bank's currency.
            account("Jordan Islamic Bank", 500, 2, currency = "INR", type = "SAVINGS", source = "SMS_BALANCE"),
            // A currency the SMS named is kept: Arab Bank's parser defaults to EGP, this account is JOD.
            account("Arab Bank", 700, 4, type = "SAVINGS", source = "TRANSACTION")
        )
        val mine = QuickAddActivity.accounts(accounts, "JOD", profileId = 1)
        assertEquals(listOf("Wallet", "Home box", "Bank", "Jordan Islamic Bank", "Card", "Arab Bank"), mine.map { it.bankName })
        // A bank account is listed but never the default: its SMS would record the spend again.
        assertEquals("Wallet", QuickAddActivity.defaultAccount(mine)?.bankName)
        assertEquals(listOf("Business cash"), QuickAddActivity.accounts(accounts, "JOD", profileId = 2).map { it.bankName })
        // All profiles: any profile's accounts, cash first, still last used first.
        assertEquals(
            listOf("Business cash", "Wallet", "Home box", "Bank", "Jordan Islamic Bank", "Card", "Arab Bank"),
            QuickAddActivity.accounts(accounts, "JOD", profileId = null).map { it.bankName }
        )
        // No cash account: bank accounts to pick from, none charged by default.
        val noCash = QuickAddActivity.accounts(accounts.filter { !it.accountType.equals("CASH", ignoreCase = true) }, "JOD", profileId = 1)
        assertEquals(listOf("Bank", "Jordan Islamic Bank", "Card", "Arab Bank"), noCash.map { it.bankName })
        assertEquals(emptyList<String>(), QuickAddActivity.accounts(accounts, "INR", profileId = 1).map { it.bankName })
        assertEquals(emptyList<String>(), QuickAddActivity.accounts(accounts, "EGP", profileId = 1).map { it.bankName })
        assertEquals(null, QuickAddActivity.defaultAccount(noCash))
    }

    private val voiceCategories = listOf(
        CategoryEntity(name = "Food & Dining", color = "#000000"),
        CategoryEntity(name = "Others", color = "#000000"),
        CategoryEntity(name = "Salary", color = "#000000", isIncome = true),
    )

    private fun route(text: String, chatOpen: Boolean = true, modelReady: Boolean = true) =
        QuickAddActivity.voiceRoute(text, voiceCategories, "JOD", chatOpen, modelReady, today = LocalDate.of(2026, 3, 10))

    @Test
    fun `a spend said fills the sheet, type and currency included`() {
        val spend = route("200 lunch cash") as QuickAddActivity.VoiceRoute.Fill
        assertEquals(TransactionType.EXPENSE, spend.entry.type)
        assertEquals("JOD", spend.entry.currency)
        assertEquals("Food & Dining", spend.entry.category)

        val income = route("received 50 dollars salary") as QuickAddActivity.VoiceRoute.Fill
        assertEquals(TransactionType.INCOME, income.entry.type)
        assertEquals("USD", income.entry.currency)
        assertEquals("Salary", income.entry.category)
    }

    @Test
    fun `a question or two amounts go to Chat`() {
        assertEquals(QuickAddActivity.VoiceRoute.Chat, route("how much did I spend on food this month"))
        assertEquals(QuickAddActivity.VoiceRoute.Chat, route("كم صرفت هذا الشهر"))
        assertEquals(QuickAddActivity.VoiceRoute.Chat, route("lunch 200 and taxi 50"))
    }

    @Test
    fun `with no model two amounts stay here, a question still goes to Chat`() {
        // Chat could only keep these, not record them.
        assertEquals(QuickAddActivity.VoiceRoute.Unclear, route("2 coffees 10", modelReady = false))
        assertEquals(QuickAddActivity.VoiceRoute.Unclear, route("taxi 30 last monday", modelReady = false))
        assertEquals(QuickAddActivity.VoiceRoute.Chat, route("how much did I spend on food", modelReady = false))
        assertEquals(QuickAddActivity.VoiceRoute.Chat, route("I will pay 500 rent tomorrow", modelReady = false))
    }

    @Test
    fun `a spend whose amount wasn't heard stays here, not Chat`() {
        // The recognizer dropped the digits, or said the number in words.
        assertEquals(QuickAddActivity.VoiceRoute.Unclear, route("lunch cash"))
        assertEquals(QuickAddActivity.VoiceRoute.Unclear, route("دفعت خمسين ريال قهوة"))
        assertEquals(QuickAddActivity.VoiceRoute.Unclear, route("0 lunch"))
    }

    @Test
    fun `with Chat hidden a question has nowhere to go`() {
        assertEquals(QuickAddActivity.VoiceRoute.ChatHidden, route("how much did I spend on food", chatOpen = false))
        assertEquals(QuickAddActivity.VoiceRoute.Unclear, route("lunch 200 and taxi 50", chatOpen = false))
        assertTrue(route("200 lunch", chatOpen = false) is QuickAddActivity.VoiceRoute.Fill)
        assertEquals(QuickAddActivity.VoiceRoute.Unclear, route("  "))
    }
}
