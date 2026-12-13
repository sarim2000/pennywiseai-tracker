package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.dao.CategoryDao
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.dao.TransactionSplitDao
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class TransactionRepositoryMandatoryTagTest {

    @Test
    fun `updateCategoryForMerchant switches WANTS to NEEDS when category changes from Others to Bills and Utilities`() = runBlocking {
        val txDao = mockk<TransactionDao>(relaxed = true)
        val splitDao = mockk<TransactionSplitDao>(relaxed = true)
        val prefs = mockk<UserPreferencesRepository>(relaxed = true)
        val categoryDao = mockk<CategoryDao>(relaxed = true)
        val goalRepo = mockk<GoalRepository>(relaxed = true)
        val tagRepo = mockk<TagRepository>(relaxed = true)

        coEvery { txDao.getIdsForMerchantCategoryTagSync("Electricity Board", "Bills & Utilities") } returns listOf(11L, 12L)
        coEvery { categoryDao.getCategoryByName("Bills & Utilities") } returns CategoryEntity(
            name = "Bills & Utilities",
            color = "#4CAF50",
            defaultTag = "NEEDS"
        )
        coEvery { tagRepo.applyTagChanges(any(), any(), any()) } returns true

        val repo = TransactionRepository(
            transactionDao = txDao,
            transactionSplitDao = splitDao,
            userPreferencesRepository = prefs,
            categoryDao = categoryDao,
            goalRepository = goalRepo,
            tagRepository = tagRepo
        )

        repo.updateCategoryForMerchant("Electricity Board", "Bills & Utilities")

        coVerify(exactly = 1) { txDao.updateCategoryForMerchant("Electricity Board", "Bills & Utilities") }
        coVerify(exactly = 1) { tagRepo.applyTagChanges(11L, listOf("NEEDS"), emptyList()) }
        coVerify(exactly = 1) { tagRepo.applyTagChanges(12L, listOf("NEEDS"), emptyList()) }
    }

    @Test
    fun `updateCategory switches NEEDS to WANTS when single expense category changes from Healthcare to Shopping`() = runBlocking {
        val txDao = mockk<TransactionDao>(relaxed = true)
        val splitDao = mockk<TransactionSplitDao>(relaxed = true)
        val prefs = mockk<UserPreferencesRepository>(relaxed = true)
        val categoryDao = mockk<CategoryDao>(relaxed = true)
        val goalRepo = mockk<GoalRepository>(relaxed = true)
        val tagRepo = mockk<TagRepository>(relaxed = true)

        coEvery { txDao.getTransactionById(7L) } returns TransactionEntity(
            id = 7L,
            amount = BigDecimal("500.00"),
            merchantName = "Apollo Pharmacy",
            category = "Healthcare",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.of(2026, 12, 1, 12, 0),
            transactionHash = "h-7",
            isTagReviewed = true
        )
        coEvery { categoryDao.getCategoryByName("Shopping") } returns CategoryEntity(
            name = "Shopping",
            color = "#FF9900",
            defaultTag = "WANTS"
        )
        coEvery { tagRepo.applyTagChanges(any(), any(), any()) } returns true

        val repo = TransactionRepository(
            transactionDao = txDao,
            transactionSplitDao = splitDao,
            userPreferencesRepository = prefs,
            categoryDao = categoryDao,
            goalRepository = goalRepo,
            tagRepository = tagRepo
        )

        repo.updateCategory(7L, "Shopping")

        coVerify(exactly = 1) { txDao.updateCategoryById(7L, "Shopping", any()) }
        coVerify(exactly = 1) { tagRepo.applyTagChanges(7L, listOf("WANTS"), emptyList()) }
    }
}
