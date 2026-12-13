package com.pennywiseai.tracker.data.beancount

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class BeancountDeduplicatorTest {

    private val deduplicator = BeancountDeduplicator()

    @Test
    fun testTier1MatchByTransactionHash() {
        val dt = LocalDateTime.of(2026, 11, 20, 10, 0)
        val existing = TransactionEntity(
            id = 42,
            amount = BigDecimal("500.00"),
            merchantName = "Swiggy",
            category = "Food & Dining",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            transactionHash = "explicit_hash_123",
            bankName = "HDFC",
            accountNumber = "1234"
        )

        val candidate = BeancountDeduplicator.CandidateData(
            date = LocalDate.of(2026, 11, 20),
            time = LocalTime.of(10, 0),
            payee = "Swiggy",
            category = "Food & Dining",
            transactionType = TransactionType.EXPENSE,
            amount = BigDecimal("500.00"),
            currency = "INR",
            bankName = "HDFC",
            accountNumber = "1234",
            reference = null,
            description = "Dinner with friends",
            smsSender = null,
            smsBody = null,
            metadata = mapOf("transaction_hash" to "explicit_hash_123"),
            tags = emptySet()
        )

        val result = deduplicator.matchCandidate(candidate, listOf(existing))
        assertTrue(result is BeancountDeduplicator.MatchResult.DuplicateToUpdate)
        val update = result as BeancountDeduplicator.MatchResult.DuplicateToUpdate
        assertEquals(42L, update.updated.id)
        assertEquals("Dinner with friends", update.updated.description)
    }

    @Test
    fun testTier2MatchByUpiReferenceWithinWindow() {
        val dt = LocalDateTime.of(2026, 11, 20, 12, 0)
        val existing = TransactionEntity(
            id = 50,
            amount = BigDecimal("250.00"),
            merchantName = "Chai Point",
            category = "Food & Dining",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            transactionHash = "hash50",
            reference = "432109876543",
            bankName = "SBI",
            accountNumber = "9876"
        )

        val candidate = BeancountDeduplicator.CandidateData(
            date = LocalDate.of(2026, 11, 20),
            time = LocalTime.of(14, 30),
            payee = "Chai Point Bangalore",
            category = "Food & Dining",
            transactionType = TransactionType.EXPENSE,
            amount = BigDecimal("250.00"),
            currency = "INR",
            bankName = "SBI",
            accountNumber = "9876",
            reference = "432109876543",
            description = null,
            smsSender = null,
            smsBody = null,
            metadata = emptyMap(),
            tags = emptySet()
        )

        val result = deduplicator.matchCandidate(candidate, listOf(existing))
        assertTrue(result is BeancountDeduplicator.MatchResult.DuplicateToUpdate || result is BeancountDeduplicator.MatchResult.UnchangedDuplicate)
    }

    @Test
    fun testTier3HeuristicFuzzyMatch() {
        val dt = LocalDateTime.of(2026, 11, 19, 23, 45) // Day boundary
        val existing = TransactionEntity(
            id = 60,
            amount = BigDecimal("850.00"),
            merchantName = "Uber",
            category = "Transportation",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            transactionHash = "hash60",
            bankName = "HDFC",
            accountNumber = "1234"
        )

        val candidate = BeancountDeduplicator.CandidateData(
            date = LocalDate.of(2026, 11, 20), // next day (+1 day)
            time = LocalTime.of(0, 15),
            payee = "Uber India",
            category = "Transportation",
            transactionType = TransactionType.EXPENSE,
            amount = BigDecimal("850.00"),
            currency = "INR",
            bankName = "HDFC",
            accountNumber = "1234",
            reference = null,
            description = "Airport ride",
            smsSender = null,
            smsBody = null,
            metadata = emptyMap(),
            tags = emptySet()
        )

        val result = deduplicator.matchCandidate(candidate, listOf(existing))
        assertTrue(result is BeancountDeduplicator.MatchResult.DuplicateToUpdate)
        val update = result as BeancountDeduplicator.MatchResult.DuplicateToUpdate
        assertEquals(60L, update.updated.id)
        assertEquals("Airport ride", update.updated.description)
    }

    @Test
    fun testNoMatchReturnsNew() {
        val candidate = BeancountDeduplicator.CandidateData(
            date = LocalDate.of(2026, 11, 20),
            time = LocalTime.of(10, 0),
            payee = "Brand New Shop",
            category = "Shopping",
            transactionType = TransactionType.EXPENSE,
            amount = BigDecimal("999.00"),
            currency = "INR",
            bankName = "HDFC",
            accountNumber = "1234",
            reference = null,
            description = null,
            smsSender = null,
            smsBody = null,
            metadata = emptyMap(),
            tags = emptySet()
        )

        val result = deduplicator.matchCandidate(candidate, emptyList())
        assertTrue(result is BeancountDeduplicator.MatchResult.New)
        val newTx = (result as BeancountDeduplicator.MatchResult.New).candidate
        assertEquals("Brand New Shop", newTx.merchantName)
        assertEquals(BigDecimal("999.00"), newTx.amount)
    }
}
