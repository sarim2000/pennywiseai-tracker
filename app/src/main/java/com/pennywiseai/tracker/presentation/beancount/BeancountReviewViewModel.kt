package com.pennywiseai.tracker.presentation.beancount

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.beancount.BeancountDeduplicator
import com.pennywiseai.tracker.data.beancount.ImportBeancountUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class ReviewFilter {
    ALL,
    NEW_ONLY,
    UPDATES_ONLY,
    UNCHANGED
}

sealed interface BeancountReviewUiState {
    data object Loading : BeancountReviewUiState
    data class NeedPassphrase(val uriString: String, val error: String? = null) : BeancountReviewUiState
    data class Review(
        val allItems: List<ImportBeancountUseCase.BeancountReviewItem>,
        val currentFilter: ReviewFilter = ReviewFilter.ALL,
        val totalParsed: Int,
        val newCount: Int,
        val updateCount: Int,
        val unchangedCount: Int,
        val isImporting: Boolean = false,
        val errorMessage: String? = null
    ) : BeancountReviewUiState {
        val visibleItems: List<ImportBeancountUseCase.BeancountReviewItem>
            get() = when (currentFilter) {
                ReviewFilter.ALL -> allItems
                ReviewFilter.NEW_ONLY -> allItems.filter { it.matchResult is BeancountDeduplicator.MatchResult.New }
                ReviewFilter.UPDATES_ONLY -> allItems.filter { it.matchResult is BeancountDeduplicator.MatchResult.DuplicateToUpdate }
                ReviewFilter.UNCHANGED -> allItems.filter { it.matchResult is BeancountDeduplicator.MatchResult.UnchangedDuplicate }
            }

        val selectedCount: Int
            get() = allItems.count { it.isSelected }
    }
    data class Success(val insertedCount: Int, val updatedCount: Int, val linksCount: Int) : BeancountReviewUiState
    data class Error(val message: String) : BeancountReviewUiState
}

@HiltViewModel
class BeancountReviewViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val importBeancountUseCase: ImportBeancountUseCase
) : ViewModel() {

    private val _uiState = MutableStateFlow<BeancountReviewUiState>(BeancountReviewUiState.Loading)
    val uiState: StateFlow<BeancountReviewUiState> = _uiState.asStateFlow()

    private val initialUri: String? = savedStateHandle.get<String>("uriString")
    private val initialPassphrase: String? = savedStateHandle.get<String>("passphrase")

    init {
        if (!initialUri.isNullOrBlank()) {
            loadAndAnalyze(initialUri, initialPassphrase)
        } else {
            _uiState.value = BeancountReviewUiState.Error("No file URI provided")
        }
    }

    fun loadAndAnalyze(uriString: String, passphrase: String? = null) {
        viewModelScope.launch {
            _uiState.value = BeancountReviewUiState.Loading
            val uri = Uri.parse(uriString)
            when (val res = importBeancountUseCase.parseAndAnalyze(uri, passphrase)) {
                is ImportBeancountUseCase.PreviewResult.Success -> {
                    _uiState.value = BeancountReviewUiState.Review(
                        allItems = res.items,
                        totalParsed = res.totalParsed,
                        newCount = res.newCount,
                        updateCount = res.updateCount,
                        unchangedCount = res.unchangedCount
                    )
                }
                is ImportBeancountUseCase.PreviewResult.NeedPassphrase -> {
                    _uiState.value = BeancountReviewUiState.NeedPassphrase(uriString)
                }
                is ImportBeancountUseCase.PreviewResult.Error -> {
                    _uiState.value = BeancountReviewUiState.Error(res.message)
                }
            }
        }
    }

    fun submitPassphrase(uriString: String, passphrase: String) {
        loadAndAnalyze(uriString, passphrase)
    }

    fun toggleItemSelection(itemId: String) {
        _uiState.update { current ->
            if (current !is BeancountReviewUiState.Review) return@update current
            val updated = current.allItems.map { item ->
                if (item.itemId == itemId) item.copy(isSelected = !item.isSelected) else item
            }
            current.copy(allItems = updated)
        }
    }

    fun selectAll(select: Boolean) {
        _uiState.update { current ->
            if (current !is BeancountReviewUiState.Review) return@update current
            val updated = current.allItems.map { it.copy(isSelected = select) }
            current.copy(allItems = updated)
        }
    }

    fun selectNewAndUpdatesOnly() {
        _uiState.update { current ->
            if (current !is BeancountReviewUiState.Review) return@update current
            val updated = current.allItems.map { item ->
                val shouldSelect = item.matchResult !is BeancountDeduplicator.MatchResult.UnchangedDuplicate
                item.copy(isSelected = shouldSelect)
            }
            current.copy(allItems = updated)
        }
    }

    fun setFilter(filter: ReviewFilter) {
        _uiState.update { current ->
            if (current !is BeancountReviewUiState.Review) return@update current
            current.copy(currentFilter = filter)
        }
    }

    fun commitSelected() {
        val current = _uiState.value
        if (current !is BeancountReviewUiState.Review) return

        val selected = current.allItems.filter { it.isSelected }
        if (selected.isEmpty()) return

        viewModelScope.launch {
            _uiState.value = current.copy(isImporting = true)
            when (val res = importBeancountUseCase.commitImport(selected)) {
                is ImportBeancountUseCase.CommitResult.Success -> {
                    _uiState.value = BeancountReviewUiState.Success(
                        insertedCount = res.insertedCount,
                        updatedCount = res.updatedCount,
                        linksCount = res.linksCount
                    )
                }
                is ImportBeancountUseCase.CommitResult.Error -> {
                    _uiState.value = current.copy(isImporting = false, errorMessage = res.message)
                }
            }
        }
    }
}
