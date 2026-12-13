package com.pennywiseai.tracker.presentation.tagsreview

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.shared.data.bootstrap.DefaultCategoryData
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.worker.TagsReviewWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class ReviewClassification {
    NEEDS,
    WANTS;

    fun toggled(): ReviewClassification = when (this) {
        NEEDS -> WANTS
        WANTS -> NEEDS
    }

    companion object {
        fun fromTagName(raw: String?): ReviewClassification? = when {
            raw.equals("NEEDS", ignoreCase = true) -> NEEDS
            raw.equals("WANTS", ignoreCase = true) -> WANTS
            else -> null
        }
    }
}

data class TagsReviewItemUiState(
    val transaction: TransactionEntity,
    val initialClassification: ReviewClassification,
    val currentClassification: ReviewClassification
) {
    val isEdited: Boolean
        get() = currentClassification != initialClassification
}

data class TagsReviewUiState(
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    val items: List<TagsReviewItemUiState> = emptyList(),
    val undoStack: List<Long> = emptyList()
) {
    val hasPendingChanges: Boolean
        get() = items.any { it.isEdited }
}

@HiltViewModel
class TagsReviewViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    savedStateHandle: SavedStateHandle,
    private val transactionRepository: TransactionRepository,
    private val tagRepository: TagRepository,
    private val categoryRepository: CategoryRepository,
    private val ignoredAccountsStore: IgnoredAccountsStore
) : ViewModel() {

    private val windowStartMillis: Long? = savedStateHandle.get<Long>("windowStartMillis")?.takeIf { it > 0L }
    private val windowEndMillis: Long? = savedStateHandle.get<Long>("windowEndMillis")?.takeIf { it > 0L }

    private val _uiState = MutableStateFlow(TagsReviewUiState())
    val uiState: StateFlow<TagsReviewUiState> = _uiState.asStateFlow()

    init {
        loadUnreviewedTransactions()
    }

    private fun loadUnreviewedTransactions() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }

            val ignored = ignoredAccountsStore.keys()
            val rawTransactions = if (windowStartMillis != null && windowEndMillis != null && windowEndMillis > windowStartMillis) {
                transactionRepository.getUnreviewedTagTransactionsBetween(
                    start = TagsReviewWorker.toLocalDateTime(windowStartMillis),
                    endExclusive = TagsReviewWorker.toLocalDateTime(windowEndMillis)
                )
            } else {
                transactionRepository.observeUnreviewedTagTransactions().first()
            }.filterNot { IgnoredAccountsStore.isIgnored(ignored, it.bankName, it.accountNumber) }

            val categories = categoryRepository.getAllCategories().first()
            val categoryDefaults = categories.associate { it.name.lowercase() to it.defaultTag }
            val tagMap = tagRepository.observeTransactionTagNames().first()

            val items = rawTransactions.map { tx ->
                val txTags = tagMap[tx.id].orEmpty()
                val explicit = txTags.firstNotNullOfOrNull { ReviewClassification.fromTagName(it) }
                val catDefault = ReviewClassification.fromTagName(categoryDefaults[tx.category.lowercase()])
                    ?: ReviewClassification.fromTagName(
                        DefaultCategoryData.ALL.firstOrNull { it.name.equals(tx.category, ignoreCase = true) }?.defaultTag
                    )
                val initial = explicit ?: catDefault ?: ReviewClassification.WANTS
                TagsReviewItemUiState(
                    transaction = tx,
                    initialClassification = initial,
                    currentClassification = initial
                )
            }

            _uiState.value = TagsReviewUiState(
                isLoading = false,
                isSaving = false,
                items = items,
                undoStack = emptyList()
            )
        }
    }

    fun toggleTransactionTag(transactionId: Long) {
        _uiState.update { state ->
            if (state.isSaving) return@update state
            val updatedItems = state.items.map { item ->
                if (item.transaction.id == transactionId) {
                    item.copy(currentClassification = item.currentClassification.toggled())
                } else {
                    item
                }
            }
            val updatedStack = if (updatedItems != state.items) {
                state.undoStack + transactionId
            } else {
                state.undoStack
            }
            state.copy(items = updatedItems, undoStack = updatedStack)
        }
    }

    fun undoLastChange() {
        _uiState.update { state ->
            if (state.isSaving || state.undoStack.isEmpty()) return@update state
            val targetId = state.undoStack.last()
            val remainingStack = state.undoStack.dropLast(1)
            val updatedItems = state.items.map { item ->
                if (item.transaction.id == targetId) {
                    item.copy(currentClassification = item.currentClassification.toggled())
                } else {
                    item
                }
            }
            state.copy(items = updatedItems, undoStack = remainingStack)
        }
    }

    fun saveAndMarkReviewed(onComplete: () -> Unit) {
        val snapshot = _uiState.value
        if (snapshot.isSaving) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true) }
            try {
                for (item in snapshot.items) {
                    if (item.isEdited) {
                        val addTag = item.currentClassification.name
                        val removeTag = item.currentClassification.toggled().name
                        tagRepository.applyTagChanges(
                            transactionId = item.transaction.id,
                            add = listOf(addTag),
                            remove = listOf(removeTag)
                        )
                    }
                }
                transactionRepository.markTagsReviewed(snapshot.items.map { it.transaction.id })
                TagsReviewWorker.cancelNotification(context)
                onComplete()
            } finally {
                _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    fun markAllReviewedWithoutEdits(onComplete: () -> Unit) {
        val snapshot = _uiState.value
        if (snapshot.isSaving || snapshot.items.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true) }
            try {
                transactionRepository.markTagsReviewed(snapshot.items.map { it.transaction.id })
                TagsReviewWorker.cancelNotification(context)
                onComplete()
            } finally {
                _uiState.update { it.copy(isSaving = false) }
            }
        }
    }
}
