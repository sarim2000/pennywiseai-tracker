package com.pennywiseai.tracker.data.database

import androidx.room3.executeSQL
import androidx.room3.useWriterConnection
import com.pennywiseai.tracker.data.database.entity.CardEntity
import com.pennywiseai.tracker.data.database.entity.CardType
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.ExchangeRateEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TagEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * The iOS profile model (ADR-0010) on the canonical schema: one complete [PennyWiseDatabase]
 * file per local profile, its rows tagged with that file's profile ID. Two profiles that
 * overlap on every global unique key (row ID and transaction hash, category and tag name,
 * card bank + last four, exchange-rate pair) each fit in their own file, and the same two
 * fixtures merged into one file collide. Synthetic data only.
 */
class IosProfileFileIsolationTest {
    @get:Rule val folder = TemporaryFolder()

    private val ledgers = Ledgers()

    @After
    fun close() = ledgers.closeAll()

    @Test
    fun `each profile's file takes the whole overlapping fixture`() = runBlocking {
        val personal = ledgers.of(PERSONAL).write(PERSONAL)
        val travel = ledgers.of(TRAVEL).write(TRAVEL)

        listOf(personal, travel).forEach { assertTrue("every row inserted: $it", it.ids.all { id -> id > 0 }) }
        assertEquals(personal.ids.take(1), travel.ids.take(1))
        for (profile in listOf(PERSONAL, TRAVEL)) assertSees(profile)
    }

    @Test
    fun `merged into one file, the second profile's rows are dropped or overwrite the first's`() = runBlocking {
        val db = ledgers.of(PERSONAL)
        val personal = db.write(PERSONAL)
        val travel = db.write(TRAVEL)

        // IGNORE: Travel's transaction, category and tag are silently dropped.
        assertEquals(listOf(-1L, -1L, -1L), travel.ids.take(3))
        assertEquals(-1L, db.transactionDao().insertTransaction(transaction(TRAVEL).copy(id = 0)))
        assertEquals(PERSONAL.merchant, db.transactionDao().getTransactionByHash(HASH)!!.merchantName)
        // REPLACE: Travel's card and rate delete Personal's.
        assertNull(db.cardDao().getCardById(personal.cardId))
        assertEquals(TRAVEL.name, db.cardDao().getCard(BANK, LAST4)!!.nickname)
        assertEquals(BigDecimal(TRAVEL.rate), db.exchangeRateDao().getExchangeRateIgnoringExpiry("USD", "INR")!!.rate)
    }

    @Test
    fun `merged into one file, each overlapping row breaks a global unique key`() = runBlocking {
        val db = ledgers.of(PERSONAL)
        db.write(PERSONAL)

        assertEquals(
            mapOf(
                "transactions" to listOf("transaction_hash"),
                "categories" to listOf("name"),
                "tags" to listOf("name"),
                "cards" to listOf("bank_name, card_last4"),
                "exchange_rates" to listOf("from_currency, to_currency"),
            ),
            listOf("transactions", "categories", "tags", "cards", "exchange_rates").associateWith { db.uniqueKeys(it) },
        )
        // Each overlapping row, inserted plainly (no conflict strategy), is rejected.
        assertEquals(
            List(6) { true },
            listOf(
                db.rejects("INSERT INTO transactions SELECT * FROM transactions WHERE id = 1"),
                db.rejectsCopy("transactions", "transaction_hash = '$HASH'"),
                db.rejectsCopy("categories", "name = '$CATEGORY'"),
                db.rejectsCopy("tags", "name = '$TAG'"),
                db.rejectsCopy("cards", "card_last4 = '$LAST4'"),
                db.rejectsCopy("exchange_rates", "from_currency = 'USD'"),
            ),
        )
    }

    @Test
    fun `a pending erasure removes only that profile's file`() = runBlocking {
        ledgers.of(PERSONAL).write(PERSONAL)
        ledgers.of(TRAVEL).write(TRAVEL)
        val pendingErasure = setOf(TRAVEL)

        pendingErasure.forEach(ledgers::erase)

        assertFalse(ledgers.file(TRAVEL).exists())
        assertTrue(folder.root.list()!!.all { it.startsWith(ledgers.file(PERSONAL).name) })
        ledgers.closeAll()
        assertSees(PERSONAL)
        val reopened = ledgers.of(TRAVEL)
        assertNull(reopened.transactionDao().getTransactionByHash(HASH))
        assertNull(reopened.cardDao().getCard(BANK, LAST4))
    }

    @Test
    fun `a Shortcut writes to its destination profile, not the active one`() = runBlocking {
        val active = PERSONAL
        val destination = TRAVEL
        ledgers.of(active).write(active)
        ledgers.of(destination).write(destination)

        val shortcut = transaction(destination).copy(id = 0, transactionHash = "shortcut-0001", merchantName = "Sample Taxi")
        assertNotEquals(-1L, ledgers.of(destination).transactionDao().insertTransaction(shortcut))

        assertEquals(destination.id, ledgers.of(destination).transactionDao().getTransactionByHash("shortcut-0001")!!.profileId)
        assertNull(ledgers.of(active).transactionDao().getTransactionByHash("shortcut-0001"))
        assertSees(active)
    }

    /** [profile]'s fixture, and nothing of the other profile's, in its own file. */
    private suspend fun assertSees(profile: Profile) {
        val db = ledgers.of(profile)
        val tx = db.transactionDao().getTransactionByHash(HASH)!!
        assertEquals(profile.merchant, tx.merchantName)
        assertEquals(profile.id, tx.profileId)
        assertEquals(1L, tx.id)
        assertEquals(profile.name, db.cardDao().getCard(BANK, LAST4)!!.nickname)
        val rate = db.exchangeRateDao().getExchangeRateIgnoringExpiry("USD", "INR")!!
        assertEquals(BigDecimal(profile.rate), rate.rate)
        assertEquals(profile.name, rate.provider)
        assertEquals(profile.color, db.categoryDao().getCategoryByName(CATEGORY)!!.color)
        assertEquals(TAG, db.tagDao().getTagByName(TAG)!!.name)
        assertEquals(1, db.cardDao().getCardsByLast4(LAST4).size)
    }

    /** Writes [profile]'s fixture; the insert results, in transaction, category, tag order, then the card. */
    private suspend fun PennyWiseDatabase.write(profile: Profile): Written {
        profileDao().insert(ProfileEntity(profile.id, profile.name, profile.color))
        val ids = listOf(
            transactionDao().insertTransaction(transaction(profile)),
            categoryDao().insertCategory(CategoryEntity(name = CATEGORY, color = profile.color, createdAt = DAY, updatedAt = DAY)),
            tagDao().insertTag(TagEntity(name = TAG, createdAt = DAY)),
        )
        val cardId = cardDao().insertCard(
            CardEntity(
                cardLast4 = LAST4, cardType = CardType.CREDIT, bankName = BANK, nickname = profile.name,
                createdAt = DAY, updatedAt = DAY,
            )
        )
        exchangeRateDao().insertExchangeRate(
            ExchangeRateEntity(
                fromCurrency = "USD", toCurrency = "INR", rate = BigDecimal(profile.rate), provider = profile.name,
                updatedAt = DAY, expiresAt = DAY.plusDays(1),
            )
        )
        return Written(ids + cardId, cardId)
    }

    /**
     * The columns of each unique index on [table]. (SQLite's error text would name them, but in
     * JVM tests androidx.sqlite throws the android.jar stub of SQLException, which drops it.)
     */
    private suspend fun PennyWiseDatabase.uniqueKeys(table: String): List<String> = useWriterConnection { c ->
        val indexes = c.usePrepared("PRAGMA index_list($table)") { s ->
            buildList { while (s.step()) if (s.getLong(2) == 1L) add(s.getText(1)) }
        }
        indexes.map { index ->
            c.usePrepared("PRAGMA index_info($index)") { s -> buildList { while (s.step()) add(s.getText(2)) } }.joinToString()
        }
    }

    /** Whether a copy of [table]'s row matching [where], all but its ID, is rejected. */
    private suspend fun PennyWiseDatabase.rejectsCopy(table: String, where: String): Boolean {
        val columns = useWriterConnection { c ->
            c.usePrepared("PRAGMA table_info($table)") { s -> buildList { while (s.step()) add(s.getText(1)) } }
        }
            .filter { it != "id" }
            .joinToString { "`$it`" }
        return rejects("INSERT INTO $table ($columns) SELECT $columns FROM $table WHERE $where")
    }

    private suspend fun PennyWiseDatabase.rejects(sql: String): Boolean =
        runCatching { useWriterConnection { it.executeSQL(sql) } }.isFailure

    private fun transaction(profile: Profile) = TransactionEntity(
        id = 1,
        amount = BigDecimal("42.00"),
        merchantName = profile.merchant,
        category = CATEGORY,
        transactionType = TransactionType.EXPENSE,
        dateTime = DAY,
        transactionHash = HASH,
        bankName = BANK,
        profileId = profile.id,
        createdAt = DAY,
        updatedAt = DAY,
    )

    private data class Profile(val id: Long, val name: String, val merchant: String, val rate: String, val color: String)

    private data class Written(val ids: List<Long>, val cardId: Long)

    /** One database file per profile, as the iOS app would keep them. */
    private inner class Ledgers {
        private val open = mutableMapOf<Profile, PennyWiseDatabase>()

        fun file(profile: Profile) = File(folder.root, "ledger-${profile.id}.db")

        fun of(profile: Profile): PennyWiseDatabase = open.getOrPut(profile) { openByPath(file(profile)) }

        fun erase(profile: Profile) {
            open.remove(profile)?.close()
            listOf("", "-wal", "-shm", "-journal", ".lck").forEach { File(file(profile).path + it).delete() }
        }

        fun closeAll() {
            open.values.forEach { it.close() }
            open.clear()
        }
    }

    private companion object {
        val PERSONAL = Profile(1, "Personal", "Sample Grocer", "83.10", "#4CAF50")
        val TRAVEL = Profile(3, "Travel", "Sample Airline", "84.00", "#FF9800")
        const val HASH = "sms-0001"
        const val CATEGORY = "Trips"
        const val TAG = "work"
        const val BANK = "Example Bank"
        const val LAST4 = "1234"
        val DAY: LocalDateTime = LocalDateTime.of(2026, 1, 15, 12, 0)
    }
}
