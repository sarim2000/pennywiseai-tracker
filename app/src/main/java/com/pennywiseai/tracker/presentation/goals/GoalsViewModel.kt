package com.pennywiseai.tracker.presentation.goals

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.billing.EntitlementGate
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.GoalProgress
import com.pennywiseai.tracker.data.repository.GoalRepository
import com.pennywiseai.tracker.data.repository.ProfileRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The active goals of the selected profile, and how many more, archived too, belong to another one (#1695). */
data class ListedGoals(val goals: List<GoalProgress>, val inOtherProfiles: Int)

/** The Goals section on the Budgets screen (#914). */
@HiltViewModel
class GoalsViewModel @Inject constructor(
    private val goalRepository: GoalRepository,
    private val entitlementGate: EntitlementGate,
    userPreferencesRepository: UserPreferencesRepository,
    profileRepository: ProfileRepository,
) : ViewModel() {

    /** Null while loading, so the section doesn't flash its empty state. */
    val activeGoals: StateFlow<ListedGoals?> =
        combine(
            goalRepository.observeActiveGoals(), goalRepository.observeArchivedGoals(), userPreferencesRepository.selectedProfileId
        ) { active, archived, selected ->
            ListedGoals(active.filter { it.goal.isListedIn(selected) }, (active + archived).count { !it.goal.isListedIn(selected) })
        }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val archivedGoals: StateFlow<List<GoalProgress>> =
        combine(goalRepository.observeArchivedGoals(), userPreferencesRepository.selectedProfileId) { goals, selected ->
            goals.filter { it.goal.isListedIn(selected) }
        }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val profiles: StateFlow<Map<Long, ProfileEntity>> = profileRepository.observeAllProfiles()
        .map { all -> all.associateBy { it.id } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** Runs [onAllowed] when a new goal may be created, else [onBlocked] (the upgrade sheet). */
    fun requestCreate(onAllowed: () -> Unit, onBlocked: () -> Unit) {
        viewModelScope.launch {
            if (goalRepository.canCreateGoal(entitlementGate.isProEntitled.value)) onAllowed() else onBlocked()
        }
    }

    // Lives in the ViewModel (scoped to the Budgets back-stack entry), so coming
    // back from the new goal or rotating doesn't start another one.
    private var createOnOpenHandled = false

    /** [requestCreate] the first time only: the goals widget's "+" opening Budgets. */
    fun createOnOpenOnce(onAllowed: () -> Unit, onBlocked: () -> Unit) {
        if (createOnOpenHandled) return
        createOnOpenHandled = true
        requestCreate(onAllowed, onBlocked)
    }

    fun unarchive(goalId: Long) {
        viewModelScope.launch { goalRepository.setArchived(goalId, false) }
    }
}
