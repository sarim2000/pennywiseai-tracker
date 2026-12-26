package com.pennywiseai.tracker.data.preferences

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.preferences.AccountOrderStore.Companion.decode
import com.pennywiseai.tracker.data.preferences.AccountOrderStore.Companion.sorted
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore.Companion.keyFor
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** #1395: the user's account order, shared by Home and Accounts. */
class AccountOrderStoreTest {

    private fun account(bank: String, digits: String) = AccountBalanceEntity(
        bankName = bank, accountLast4 = digits, balance = BigDecimal.ONE, timestamp = LocalDateTime.MIN,
    )

    private val a = account("Zqt Bank", "1111")
    private val b = account("Zqt Bank", "2222")
    private val c = account("Qrx Bank", "3333")
    private val d = account("Qrx Bank", "4444")
    private val defaultOrder = listOf(a, b, c, d)

    @Test
    fun `no saved order keeps the default order`() {
        assertEquals(defaultOrder, sorted(defaultOrder, emptyList()))
    }

    @Test
    fun `ordered accounts come first, the rest keep their default order after`() {
        val order = listOf(keyFor(d.bankName, d.accountLast4), keyFor(b.bankName, b.accountLast4))
        assertEquals(listOf(d, b, a, c), sorted(defaultOrder, order))
    }

    @Test
    fun `keys of accounts that no longer exist are ignored`() {
        val order = listOf(keyFor("Gone Bank", "9999"), keyFor(c.bankName, c.accountLast4))
        assertEquals(listOf(c, a, b, d), sorted(defaultOrder, order))
    }

    @Test
    fun `an unreadable saved value reads as no order`() {
        assertEquals(emptyList<String>(), decode(null))
        assertEquals(emptyList<String>(), decode("not json"))
        assertEquals(listOf("Zqt Bank_1111"), decode("""["Zqt Bank_1111"]"""))
    }
}
