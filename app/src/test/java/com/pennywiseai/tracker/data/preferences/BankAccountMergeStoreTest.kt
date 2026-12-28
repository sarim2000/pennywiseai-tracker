package com.pennywiseai.tracker.data.preferences

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.bank.PNBBankParser
import com.pennywiseai.tracker.data.backup.AppPreferences
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class BankAccountMergeStoreTest {
    private fun account(bank: String, suffix: String, currency: String = "INR", card: Boolean = false) =
        AccountBalanceEntity(bankName = bank, accountLast4 = suffix, currency = currency,
            isCreditCard = card, balance = BigDecimal.ZERO, timestamp = LocalDateTime.of(2026, 1, 1, 0, 0))

    @Test fun `confirmed mappings work for multiple banks without crossing bank or currency`() {
        val mappings = mapOf(BankAccountMergeStore.mappingKey("Example Bank", "INR", "000") to "1000",
            BankAccountMergeStore.mappingKey("Another Bank", "INR", "000") to "2000")
        assertEquals("1000", BankAccountMergeStore.resolveSuffix("Example Bank", "INR", "000", mappings))
        assertEquals("2000", BankAccountMergeStore.resolveSuffix("Another Bank", "INR", "000", mappings))
        assertEquals("000", BankAccountMergeStore.resolveSuffix("Other Bank", "INR", "000", mappings))
        assertEquals("000", BankAccountMergeStore.resolveSuffix("Example Bank", "USD", "000", mappings))
        assertEquals("000", BankAccountMergeStore.resolveSuffix("Example Bank", "INR", "000", emptyMap()))
    }

    @Test fun `candidate matching excludes cards ambiguous suffixes and different profiles`() {
        val short = account("Example Bank", "000")
        val full = account("Example Bank", "1000")
        assertEquals(listOf(short to full), BankAccountMergeStore.duplicatePairs(listOf(short, full)))
        assertTrue(BankAccountMergeStore.duplicatePairs(listOf(short, full, account("Example Bank", "2000"))).isEmpty())
        assertTrue(BankAccountMergeStore.duplicatePairs(listOf(short, full.copy(profileId = 2))).isEmpty())
        assertTrue(BankAccountMergeStore.duplicatePairs(listOf(short, full.copy(isCreditCard = true))).isEmpty())
        assertTrue(BankAccountMergeStore.duplicatePairs(listOf(short, full.copy(currency = "USD"))).isEmpty())
        assertTrue(BankAccountMergeStore.duplicatePairs(listOf(short, full.copy(bankName = "Another Bank"))).isEmpty())
    }

    @Test fun `invalid mapping and card identifiers remain unchanged`() {
        val parsed = PNBBankParser().parse("A/c X000 debited INR 125.00 to Example Shop thru UPI:000000000001-PNB", "PNB", 0)!!
        val key = BankAccountMergeStore.mappingKey(parsed.bankName, parsed.currency, "000")
        assertEquals("1000", BankAccountMergeStore.resolve(parsed, mapOf(key to "1000")).accountLast4)
        assertEquals("000", BankAccountMergeStore.resolve(parsed.copy(isFromCard = true), mapOf(key to "1000")).accountLast4)
        assertEquals("000", BankAccountMergeStore.resolve(parsed, mapOf(key to "1999")).accountLast4)
        assertEquals("000", BankAccountMergeStore.resolve(parsed.copy(type = TransactionType.CREDIT), mapOf(key to "1000")).accountLast4)
    }

    @Test fun `a merged short mask is resolved on the transfer sides too (#1688)`() {
        val parsed = PNBBankParser().parse("A/c X000 debited INR 125.00 to Example Shop thru UPI:000000000001-PNB", "PNB", 0)!!
            .copy(type = TransactionType.TRANSFER, fromAccount = "000", toAccount = "999")
        val key = BankAccountMergeStore.mappingKey(parsed.bankName, parsed.currency, "000")
        val resolved = BankAccountMergeStore.resolve(parsed, mapOf(key to "1000"))
        assertEquals("1000", resolved.accountLast4)
        assertEquals("1000", resolved.fromAccount)
        assertEquals("999", resolved.toAccount)
        assertEquals("000", BankAccountMergeStore.resolve(parsed, emptyMap()).fromAccount)
        // A side that is not this account may be another bank's: it keeps its digits.
        val other = parsed.copy(accountLast4 = "555", fromAccount = "555", toAccount = "000")
        assertEquals("000", BankAccountMergeStore.resolve(other, mapOf(key to "1000")).toAccount)
    }

    @Test fun `later merges retarget compatible aliases and invalidate incompatible targets`() {
        val source = account("Example Bank", "1000")
        val key = BankAccountMergeStore.mappingKey("Example Bank", "INR", "000")
        val otherKey = BankAccountMergeStore.mappingKey("Another Bank", "INR", "000")
        val mappings = mapOf(key to "1000", otherKey to "1000")
        val compatible = BankAccountMergeStore.mappingsAfterMerge(mappings, source, account("Example Bank", "2000"))
        assertEquals("2000", compatible[key])
        assertEquals("2000", BankAccountMergeStore.resolveSuffix("Example Bank", "INR", "000", compatible))
        assertEquals("1000", compatible[otherKey])
        for (target in listOf(account("Example Bank", "1999"), account("Another Bank", "2000"),
            account("Example Bank", "2000", currency = "USD"), account("Example Bank", "2000", card = true))) {
            val invalidated = BankAccountMergeStore.mappingsAfterMerge(mappings, source, target)
            assertFalse(invalidated.containsKey(key))
            assertEquals("1000", invalidated[otherKey])
            assertEquals("000", BankAccountMergeStore.resolveSuffix("Example Bank", "INR", "000", invalidated))
        }
    }

    @Test fun `two digit merge is remembered and redirects later two digit SMS`() {
        val short = account("Example Bank", "00")
        val full = account("Example Bank", "1000")
        val mappings = BankAccountMergeStore.mappingsAfterMerge(emptyMap(), short, full)
        val key = BankAccountMergeStore.mappingKey("Example Bank", "INR", "00")
        assertEquals(mapOf(key to "1000"), mappings)
        assertEquals("1000", BankAccountMergeStore.resolveSuffix("Example Bank", "INR", "00", mappings))
        assertEquals("00", BankAccountMergeStore.resolveSuffix("Another Bank", "INR", "00", mappings))
        assertEquals("00", BankAccountMergeStore.resolveSuffix("Example Bank", "USD", "00", mappings))
        assertEquals("10", BankAccountMergeStore.resolveSuffix("Example Bank", "INR", "10", mappings))
        // 3-digit behaviour is unchanged alongside it.
        val withThree = BankAccountMergeStore.mappingsAfterMerge(mappings, account("Example Bank", "000"), full)
        assertEquals("1000", BankAccountMergeStore.resolveSuffix("Example Bank", "INR", "000", withThree))
        assertEquals("1000", BankAccountMergeStore.resolveSuffix("Example Bank", "INR", "00", withThree))
    }

    @Test fun `two digit merge is not remembered across bank currency or non matching suffix`() {
        val short = account("Example Bank", "00")
        for (target in listOf(account("Another Bank", "1000"), account("Example Bank", "1000", currency = "USD"),
            account("Example Bank", "1001"), account("Example Bank", "1000", card = true))) {
            assertTrue(BankAccountMergeStore.mappingsAfterMerge(emptyMap(), short, target).isEmpty())
        }
        assertTrue(BankAccountMergeStore.mappingsAfterMerge(emptyMap(), account("Example Bank", "0"),
            account("Example Bank", "1000")).isEmpty())
        // Stored entries that do not end-match are ignored rather than redirected.
        val bad = mapOf(BankAccountMergeStore.mappingKey("Example Bank", "INR", "00") to "1001")
        assertEquals("00", BankAccountMergeStore.resolveSuffix("Example Bank", "INR", "00", bad))
    }

    @Test fun `two digit duplicate suggestion requires exactly one matching account`() {
        val short = account("Example Bank", "00")
        val full = account("Example Bank", "1000")
        assertEquals(listOf(short to full), BankAccountMergeStore.duplicatePairs(listOf(short, full)))
        assertTrue(BankAccountMergeStore.duplicatePairs(listOf(short, full, account("Example Bank", "2000"))).isEmpty())
    }

    @Test fun `merge mappings roundtrip in backup and older backups have no mappings`() {
        val preferences = AppPreferences(bankAccountMerges = mapOf("Example Bank|INR|000" to "1000"))
        assertEquals(preferences, Json.decodeFromString<AppPreferences>(Json.encodeToString(preferences)))
        assertTrue(Json.decodeFromString<AppPreferences>("{}").bankAccountMerges.isEmpty())
    }

    @Test fun `a message with no number goes to the chosen account only while it is the bank's only one`() {
        val parsed = PNBBankParser().parse("A/c X000 debited INR 125.00 to Example Shop thru UPI:000000000001-PNB", "PNB", 0)!!
            .copy(accountLast4 = null, isFromCard = true, timestamp = 50)
        val bank = parsed.bankName
        val chosen = mapOf("$bank|INR" to "1000@50")
        fun on(message: ParsedTransaction, vararg accounts: Pair<String, String>, picks: Map<String, String> = chosen) =
            BankAccountMergeStore.withNumberlessAccount(message, picks, accounts.toList())

        val placed = on(parsed, bank to "1000", "Another Bank" to "2000", bank to "WALLET", bank to "")
        assertEquals("1000", placed.accountLast4)
        assertEquals(false, placed.isFromCard)
        assertEquals(parsed, on(parsed, bank to "1000", bank to "2000"))
        assertEquals(parsed, on(parsed, bank to "2000"))
        assertEquals(parsed, on(parsed, bank to "1000", picks = emptyMap()))
        val unchanged = listOf(
            parsed.copy(timestamp = 49), parsed.copy(accountLast4 = "555"), parsed.copy(currency = "USD"), parsed.copy(isMobileWallet = true),
            parsed.copy(type = TransactionType.TRANSFER), parsed.copy(type = TransactionType.CREDIT)
        )
        unchanged.forEach { assertEquals(it, on(it, bank to "1000")) }
    }

    @Test fun `numberless choices roundtrip in backup and older backups have none`() {
        val preferences = AppPreferences(numberlessAccounts = mapOf("Example Bank|INR" to "1000@50"))
        assertEquals(preferences, Json.decodeFromString<AppPreferences>(Json.encodeToString(preferences)))
        assertTrue(Json.decodeFromString<AppPreferences>("{}").numberlessAccounts.isEmpty())
    }
}
