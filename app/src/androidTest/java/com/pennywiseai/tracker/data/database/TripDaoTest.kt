package com.pennywiseai.tracker.data.database

import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pennywiseai.tracker.data.database.entity.ReimbursementStatus
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.trip.withTripGroup
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.math.BigDecimal
import java.time.LocalDateTime

/** #1463: removing a row from a trip keeps it out by hash; adding it back clears that. */
@RunWith(AndroidJUnit4::class)
class TripDaoTest {
    private val db = Room.inMemoryDatabaseBuilder(
        InstrumentationRegistry.getInstrumentation().targetContext, PennyWiseDatabase::class.java
    ).build()
    private val groups = db.transactionGroupDao()
    private val transactions = db.transactionDao()
    private val at = LocalDateTime.of(2026, 12, 2, 10, 0)

    @After fun close() = db.close()

    private fun txn(hash: String) = TransactionEntity(
        amount = BigDecimal("10"), merchantName = "Synthetic shop", category = "Others",
        transactionType = TransactionType.EXPENSE, dateTime = at, transactionHash = hash
    )

    @Test fun removedRowStaysOutUntilAddedBackByHand() = runBlocking {
        val tripId = groups.insertGroup(
            TransactionGroupEntity(name = "Synthetic trip", tripStart = at.minusDays(1), tripEnd = null)
        )
        assertEquals(tripId, transactions.getRunningTrip(at)?.id)

        val joined = transactions.withTripGroup(listOf(txn("h1")), at).single()
        assertEquals(tripId, joined.groupId)
        val id = transactions.insertTransaction(joined)

        groups.removeFromGroup(id)
        assertNull(transactions.getTransactionById(id)!!.groupId)
        assertNull(transactions.withTripGroup(listOf(txn("h1")), at).single().groupId)

        groups.addToGroup(id, tripId)
        assertEquals(tripId, transactions.withTripGroup(listOf(txn("h1")), at).single().groupId)
    }

    @Test fun deletingTheTripDropsItsExclusions() = runBlocking {
        val group = TransactionGroupEntity(name = "Synthetic trip", tripStart = at.minusDays(1))
        val tripId = groups.insertGroup(group)
        val id = transactions.insertTransaction(txn("h1").copy(groupId = tripId))
        groups.removeFromGroup(id)
        assertEquals(1, groups.getAllTripExclusions().size)

        groups.unlinkAndDeleteGroup(group.copy(id = tripId))
        assertEquals(0, groups.getAllTripExclusions().size)
    }

    @Test fun movingToAnotherGroupExcludesFromTheTripItLeft() = runBlocking {
        val tripId = groups.insertGroup(TransactionGroupEntity(name = "Synthetic trip", tripStart = at.minusDays(1)))
        val otherId = groups.insertGroup(TransactionGroupEntity(name = "Synthetic other"))
        val id = transactions.insertTransaction(txn("h1").copy(groupId = tripId))

        groups.addToGroup(id, otherId)

        assertEquals(otherId, transactions.getTransactionById(id)!!.groupId)
        assertEquals(listOf("h1"), transactions.getTripExclusions(tripId))
    }

    @Test fun movingIntoANewGroupExcludesFromTheTripItLeft() = runBlocking {
        val tripId = groups.insertGroup(TransactionGroupEntity(name = "Synthetic trip", tripStart = at.minusDays(1)))
        val id = transactions.insertTransaction(txn("h1").copy(groupId = tripId))

        val newId = groups.createGroupAndLink(TransactionGroupEntity(name = "Synthetic new"), id)

        assertEquals(newId, transactions.getTransactionById(id)!!.groupId)
        assertEquals(listOf("h1"), transactions.getTripExclusions(tripId))
    }

    @Test fun backfillQueryFindsOnlyWindowedUngroupedSpendingAndTheBatchIsOneAtomicLink() = runBlocking {
        val trip = TransactionGroupEntity(name = "Synthetic trip", tripStart = at.minusDays(1), tripEnd = at.plusDays(1))
        val tripId = groups.insertGroup(trip)
        val otherId = groups.insertGroup(TransactionGroupEntity(name = "Synthetic other"))
        val inside = transactions.insertTransaction(txn("in"))
        val removed = transactions.insertTransaction(txn("removed"))
        val grouped = transactions.insertTransaction(txn("grouped").copy(groupId = otherId))
        transactions.insertTransaction(txn("income").copy(transactionType = TransactionType.INCOME))
        transactions.insertTransaction(txn("recurring").copy(isRecurring = true))
        transactions.insertTransaction(txn("loan").copy(loanId = 1))
        transactions.insertTransaction(txn("deleted").copy(isDeleted = true))
        transactions.insertTransaction(txn("early").copy(dateTime = at.minusDays(2)))
        transactions.insertTransaction(txn("late").copy(dateTime = at.plusDays(2)))
        groups.insertTripExclusion(com.pennywiseai.tracker.data.database.entity.TripExclusionEntity(tripId, "removed"))

        val found = groups.getTripBackfillCandidates(tripId, trip.tripStart!!, trip.tripEnd, 500)
        assertEquals(listOf("in"), found.map { it.transactionHash })

        // Open end: nothing after the start is cut off.
        val openEnded = groups.getTripBackfillCandidates(tripId, trip.tripStart!!, null, 500).map { it.transactionHash }
        assertEquals(setOf("in", "late"), openEnded.toSet())
        assertEquals(1, groups.getTripBackfillCandidates(tripId, trip.tripStart!!, null, 1).size)

        // A row grouped meanwhile stays where it is; the rest link together.
        groups.addAllToGroup(listOf(inside, grouped, removed), tripId, at)
        assertEquals(tripId, transactions.getTransactionById(inside)!!.groupId)
        assertEquals(otherId, transactions.getTransactionById(grouped)!!.groupId)
        assertEquals(tripId, transactions.getTransactionById(removed)!!.groupId)
        // Putting a row back by hand clears its exclusion, as for any manual add.
        assertEquals(emptyList<String>(), transactions.getTripExclusions(tripId))
    }

    @Test fun aRowCarryingADeletedTripIsRepairedAndOneWithALiveTripKeepsIt() = runBlocking {
        val tripId = groups.insertGroup(TransactionGroupEntity(name = "Synthetic trip", tripStart = at.minusDays(1)))
        val live = transactions.insertTransaction(txn("live").copy(groupId = tripId))
        val orphan = transactions.insertTransaction(txn("orphan").copy(groupId = tripId + 100))
        transactions.insertTransactions(listOf(txn("batch-live").copy(groupId = tripId), txn("batch-orphan").copy(groupId = tripId + 100)))

        transactions.clearDanglingGroup(live)
        transactions.clearDanglingGroup(orphan)
        transactions.clearDanglingGroups(listOf("batch-live", "batch-orphan"))

        assertEquals(tripId, transactions.getTransactionById(live)!!.groupId)
        assertNull(transactions.getTransactionById(orphan)!!.groupId)
        assertEquals(tripId, transactions.getTransactionByHash("batch-live")!!.groupId)
        assertNull(transactions.getTransactionByHash("batch-orphan")!!.groupId)
    }

    @Test fun removeIfInLeavesARowThatMovedAloneAndExcludesNothing() = runBlocking {
        val tripId = groups.insertGroup(TransactionGroupEntity(name = "Synthetic trip", tripStart = at.minusDays(1)))
        val otherTripId = groups.insertGroup(TransactionGroupEntity(name = "Synthetic other trip", tripStart = at.plusDays(30)))
        val id = transactions.insertTransaction(txn("h1").copy(groupId = otherTripId))

        assertEquals(false, groups.removeFromGroupIfIn(id, tripId))
        assertEquals(otherTripId, transactions.getTransactionById(id)!!.groupId)
        assertEquals(0, groups.getAllTripExclusions().size)

        assertEquals(true, groups.removeFromGroupIfIn(id, otherTripId))
        assertNull(transactions.getTransactionById(id)!!.groupId)
        assertEquals(1, groups.getAllTripExclusions().size)
    }

    @Test fun markAllReimbursableTouchesOnlyUnmarkedSpendingAndUndoRestoresIt() = runBlocking {
        val groupId = groups.insertGroup(TransactionGroupEntity(name = "Synthetic group"))
        val plain = transactions.insertTransaction(txn("plain").copy(groupId = groupId))
        val credit = transactions.insertTransaction(txn("credit").copy(groupId = groupId, transactionType = TransactionType.CREDIT))
        val income = transactions.insertTransaction(txn("income").copy(groupId = groupId, transactionType = TransactionType.INCOME))
        val done = transactions.insertTransaction(txn("done").copy(groupId = groupId, reimbursementStatus = ReimbursementStatus.REIMBURSED))
        val outside = transactions.insertTransaction(txn("outside"))

        val changed = groups.markGroupReimbursable(groupId, listOf(plain, credit, income, done, outside), at)

        assertEquals(setOf(plain, credit), changed.toSet())
        assertEquals(ReimbursementStatus.PENDING, transactions.getTransactionById(plain)!!.reimbursementStatus)
        assertNull(transactions.getTransactionById(income)!!.reimbursementStatus)
        assertNull(transactions.getTransactionById(outside)!!.reimbursementStatus)

        groups.undoGroupReimbursable(changed, at)

        assertNull(transactions.getTransactionById(plain)!!.reimbursementStatus)
        assertNull(transactions.getTransactionById(credit)!!.reimbursementStatus)
        assertEquals(ReimbursementStatus.REIMBURSED, transactions.getTransactionById(done)!!.reimbursementStatus)
    }
}
