package com.pennywiseai.tracker.presentation.goals

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.database.entity.GoalEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.GoalDetail
import com.pennywiseai.tracker.data.repository.GoalRepository
import com.pennywiseai.tracker.data.repository.GoalRules
import com.pennywiseai.tracker.data.repository.ProfileRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

/** A goal can be for one profile (#1695): the Goals list follows the profile chosen on Home. */
@OptIn(ExperimentalCoroutinesApi::class)
class GoalProfilesTest {
    private val today = LocalDate.now()
    private val both = goal(1, null)
    private val personal = goal(2, ProfileEntity.PERSONAL_ID)
    private val business = goal(3, ProfileEntity.BUSINESS_ID)
    private val selected = MutableStateFlow<Long?>(null)
    private val goals = mockk<GoalRepository>(relaxed = true)
    private val preferences = mockk<UserPreferencesRepository>(relaxed = true) {
        every { selectedProfileId } returns selected
        every { baseCurrency } returns flowOf("INR")
    }
    private val profiles = mockk<ProfileRepository>(relaxed = true)

    private fun goal(id: Long, profileId: Long?) = GoalEntity(
        id = id, name = "Goal $id", targetAmount = BigDecimal("1000"), dueDate = today.plusMonths(6), profileId = profileId
    )

    private fun progress(goal: GoalEntity) = GoalRules.progress(goal, emptyList(), today)

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `the list follows the chosen profile and counts the goals it leaves out`() = runTest {
        every { goals.observeActiveGoals(any()) } returns flowOf(listOf(both, personal, business).map(::progress))
        val archived = goal(4, ProfileEntity.BUSINESS_ID).copy(isArchived = true)
        every { goals.observeArchivedGoals(any()) } returns flowOf(listOf(progress(archived)))
        val model = GoalsViewModel(goals, mockk(relaxed = true), preferences, profiles)
        suspend fun listed(profileId: Long?): Pair<List<Long>, Int> {
            selected.value = profileId
            return model.activeGoals.filterNotNull().first().let { l -> l.goals.map { it.goal.id } to l.inOtherProfiles }
        }

        assertEquals(listOf(1L, 2L, 3L) to 0, listed(null))
        // The business one and the archived one.
        assertEquals(listOf(1L, 2L) to 2, listed(ProfileEntity.PERSONAL_ID))
        assertEquals(emptyList<Long>(), model.archivedGoals.first { it.isEmpty() }.map { it.goal.id })
        assertEquals(listOf(1L, 3L) to 1, listed(ProfileEntity.BUSINESS_ID))
        model.viewModelScope.cancel()
    }

    @Test
    fun `a new goal starts in the chosen profile`() = runTest {
        selected.value = ProfileEntity.BUSINESS_ID
        val model = GoalEditViewModel(goals, preferences, profiles, SavedStateHandle())
        model.update { it.copy(name = "Desk", target = "100") }
        model.save()

        coVerify {
            goals.createGoal("Desk", BigDecimal("100"), "INR", any(), any(), BigDecimal.ZERO, ProfileEntity.BUSINESS_ID)
        }
    }

    @Test
    fun `an edited goal keeps its profile until it's changed`() = runTest {
        selected.value = ProfileEntity.PERSONAL_ID
        every { goals.observeGoalDetail(3, any()) } returns flowOf(GoalDetail(progress(business), emptyList()))
        coEvery { goals.updateGoal(any()) } returns Unit
        val model = GoalEditViewModel(goals, preferences, profiles, SavedStateHandle(mapOf("goalId" to 3L)))

        assertEquals(ProfileEntity.BUSINESS_ID, model.uiState.value.form.profileId)
        model.update { it.copy(profileId = null) }
        model.save()

        coVerify { goals.updateGoal(match { it.id == 3L && it.profileId == null }) }
        assertNull(model.uiState.value.form.profileId)
    }
}
