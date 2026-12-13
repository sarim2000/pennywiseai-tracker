package com.pennywiseai.tracker.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.email.conflict.EmailConflictResolver
import com.pennywiseai.tracker.email.conflict.PendingTransactionConflict
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class EmailConflictViewModel @Inject constructor(
    private val resolver: EmailConflictResolver
) : ViewModel() {

    val pendingConflicts: StateFlow<List<PendingTransactionConflict>> = resolver.pendingConflicts
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    private val _isResolving = MutableStateFlow(false)
    val isResolving: StateFlow<Boolean> = _isResolving.asStateFlow()

    private var handledOnOpen = false

    fun onAppOpened() {
        if (handledOnOpen) return
        handledOnOpen = true
        viewModelScope.launch {
            resolver.clearNotificationsAndDrainLegacyConflicts()
        }
    }

    fun resolveAsDuplicate(conflictId: String) {
        if (_isResolving.value) return
        viewModelScope.launch {
            _isResolving.value = true
            try {
                resolver.resolveAsDuplicate(conflictId)
            } finally {
                _isResolving.value = false
            }
        }
    }

    fun resolveAsDifferent(conflictId: String) {
        if (_isResolving.value) return
        viewModelScope.launch {
            _isResolving.value = true
            try {
                resolver.resolveAsDifferent(conflictId)
            } finally {
                _isResolving.value = false
            }
        }
    }
}
