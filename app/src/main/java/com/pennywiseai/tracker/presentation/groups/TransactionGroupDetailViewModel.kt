@file:OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)

package com.pennywiseai.tracker.presentation.groups

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.repository.TransactionGroupRepository
import com.pennywiseai.tracker.data.repository.groupTotalsOf
import com.pennywiseai.tracker.data.trip.TripOverlapException
import com.pennywiseai.tracker.data.trip.tripStartMovedEarlier
import com.pennywiseai.tracker.utils.Money
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class TransactionGroupDetailUiState(
    val group: TransactionGroupEntity? = null,
    val linkedTransactions: List<TransactionEntity> = emptyList(),
    // Per-currency totals — a group can mix currencies, which can't be summed
    // into one figure. Keyed by currency code.
    val expenseByCurrency: Map<String, Money> = emptyMap(),
    val investedByCurrency: Map<String, Money> = emptyMap(),
    val incomeByCurrency: Map<String, Money> = emptyMap(),
    val isLoading: Boolean = true,
    val showAddSheet: Boolean = false,
    val showDeleteDialog: Boolean = false,
    val showEditDialog: Boolean = false,
    val isDeleted: Boolean = false,
    val ungroupedTransactions: List<TransactionEntity> = emptyList(),
    val addSearchQuery: String = "",
    val tripOverlap: String? = null,
    val isSaving: Boolean = false,
    val backfill: TripBackfillOffer? = null
)

@HiltViewModel
class TransactionGroupDetailViewModel @Inject constructor(
    private val repository: TransactionGroupRepository,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val groupId: Long = savedStateHandle.get<Long>("groupId") ?: -1L

    private val _uiState = MutableStateFlow(TransactionGroupDetailUiState())
    val uiState: StateFlow<TransactionGroupDetailUiState> = _uiState.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    private var addSheetJob: Job? = null

    init {
        loadGroup()
    }

    private fun loadGroup() {
        viewModelScope.launch {
            val group = repository.getGroupById(groupId)
            _uiState.value = _uiState.value.copy(group = group, isLoading = false)
        }
        viewModelScope.launch {
            repository.getTransactionsForGroup(groupId).collect { txns ->
                // Same totals as the list and the Home card, from one definition.
                val totals = groupTotalsOf(txns)
                _uiState.value = _uiState.value.copy(
                    linkedTransactions = txns,
                    expenseByCurrency = totals.expense,
                    incomeByCurrency = totals.income,
                    investedByCurrency = totals.invested
                )
            }
        }
    }

    fun showAddSheet() {
        addSheetJob?.cancel()
        _uiState.value = _uiState.value.copy(showAddSheet = true)
        addSheetJob = viewModelScope.launch {
            _searchQuery
                .debounce(300)
                .flatMapLatest { query ->
                    if (query.isBlank()) {
                        repository.getRecentUngroupedTransactions()
                    } else {
                        repository.searchUngroupedTransactions(query)
                    }
                }
                .collect { txns ->
                    _uiState.value = _uiState.value.copy(ungroupedTransactions = txns)
                }
        }
    }

    fun hideAddSheet() {
        addSheetJob?.cancel()
        addSheetJob = null
        _uiState.value = _uiState.value.copy(showAddSheet = false, addSearchQuery = "", ungroupedTransactions = emptyList())
        _searchQuery.value = ""
    }

    fun updateAddSearchQuery(query: String) {
        _uiState.value = _uiState.value.copy(addSearchQuery = query)
        _searchQuery.value = query
    }

    fun addTransaction(transactionId: Long) {
        viewModelScope.launch {
            repository.addTransactionToGroup(transactionId, groupId)
        }
    }

    fun removeTransaction(transactionId: Long) {
        viewModelScope.launch {
            repository.removeTransactionFromGroup(transactionId)
        }
    }

    fun showDeleteDialog() { _uiState.value = _uiState.value.copy(showDeleteDialog = true) }
    fun hideDeleteDialog() { _uiState.value = _uiState.value.copy(showDeleteDialog = false) }
    fun showEditDialog() { _uiState.value = _uiState.value.copy(showEditDialog = true) }
    fun hideEditDialog() { _uiState.value = _uiState.value.copy(showEditDialog = false, tripOverlap = null) }
    fun clearTripOverlap() { _uiState.value = _uiState.value.copy(tripOverlap = null) }

    fun updateGroupName(name: String, note: String?, trip: TripDraft = TripDraft()) {
        val group = _uiState.value.group ?: return
        if (_uiState.value.isSaving) return
        _uiState.value = _uiState.value.copy(isSaving = true)
        viewModelScope.launch {
            val (start, end) = trip.window
            try {
                repository.updateGroup(
                    group.copy(
                        name = name.trim(),
                        note = note?.trim()?.takeIf { it.isNotEmpty() },
                        tripStart = start,
                        tripEnd = end
                    )
                )
                val saved = repository.getGroupById(groupId)
                _uiState.update { it.copy(group = saved, showEditDialog = false, tripOverlap = null) }
                val found = if (saved != null && tripStartMovedEarlier(group, saved)) {
                    repository.tripBackfillCandidates(groupId)
                } else null
                _uiState.update {
                    it.copy(backfill = found?.takeIf { f -> f.rows.isNotEmpty() }?.let { f -> TripBackfillOffer(groupId, f.rows, f.capped) })
                }
            } catch (e: TripOverlapException) {
                _uiState.value = _uiState.value.copy(tripOverlap = e.other)
            } finally {
                _uiState.value = _uiState.value.copy(isSaving = false)
            }
        }
    }

    fun skipBackfill() { _uiState.value = _uiState.value.copy(backfill = null) }

    fun addBackfill(ids: List<Long>) {
        viewModelScope.launch {
            if (runCatching { repository.addTransactionsToGroup(ids, groupId) }
                    .onFailure { if (it is CancellationException) throw it }
                    .isSuccess
            ) {
                _uiState.update { it.copy(backfill = null) }
            }
        }
    }

    fun stopTrip() {
        viewModelScope.launch {
            repository.stopTrip(groupId)
            _uiState.value = _uiState.value.copy(group = repository.getGroupById(groupId))
        }
    }

    fun deleteGroup() {
        viewModelScope.launch {
            repository.deleteGroup(groupId)
            _uiState.value = _uiState.value.copy(isDeleted = true, showDeleteDialog = false)
        }
    }
}
