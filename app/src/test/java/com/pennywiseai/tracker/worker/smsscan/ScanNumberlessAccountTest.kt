package com.pennywiseai.tracker.worker.smsscan

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.preferences.BankAccountMergeStore
import io.mockk.coEvery
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** #801: a scan puts a message that names no account on the one the user chose for its bank. */
class ScanNumberlessAccountTest {
    @After
    fun tearDown() = unmockkStatic(ROOM_COMPAT)

    @Test
    fun `a linked card's leftover row met during a rebuild isn't a second account`() {
        val account = BANK to "1234"
        val leftover = BANK to "9999"
        val h = ScanHarness(
            ScanRunContext(
                merchantCategories = emptyMap(),
                categoryIsIncome = emptyMap(),
                rulesByType = emptyMap(),
                accountsBeforeRebuild = emptyMap(),
                rebuildStartedAt = null,
                trackedAccounts = setOf(account, leftover),
                listedAccounts = setOf(account),
            )
        )
        coEvery { h.balances.getAllLatestBalancesOnce() } returns listOf(leftover).map { (bank, last4) ->
            AccountBalanceEntity(bankName = bank, accountLast4 = last4, balance = BigDecimal.ZERO, timestamp = LocalDateTime.of(2025, 10, 20, 9, 0))
        }
        coEvery { h.merges.withNumberlessAccount(any(), any()) } coAnswers {
            val accounts = secondArg<suspend () -> Collection<Pair<String, String>>>().invoke()
            BankAccountMergeStore.withNumberlessAccount(firstArg<ParsedTransaction>(), mapOf("$BANK|INR" to "1234@0"), accounts)
        }

        runBlocking {
            h.scan(listOf(scannedSms("VM-SBIUPI", "Dear UPI user A/C debited by 30.0 on date 20Oct25 trf to Sample Books Refno 636100000001. -SBI")))
        }

        assertEquals("1234", h.store.all.single().accountNumber)
    }

    private companion object {
        const val BANK = "State Bank of India"
    }
}
