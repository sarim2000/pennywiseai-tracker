package com.pennywiseai.tracker.presentation.settings.freeze

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.FreezePeriodEntity
import com.pennywiseai.tracker.data.repository.FreezePeriodRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class FreezePeriodEditorState(
    val id: Long? = null,
    val label: String = "",
    val startDateTime: LocalDateTime = LocalDate.now().minusMonths(1).atStartOfDay(),
    val endDateTime: LocalDateTime = LocalDate.now().atTime(23, 59, 59),
    val isEnabled: Boolean = true,
    @param:StringRes val errorRes: Int? = null
)

@HiltViewModel
class FreezePeriodsViewModel @Inject constructor(
    private val freezePeriodRepository: FreezePeriodRepository
) : ViewModel() {

    val periods: StateFlow<List<FreezePeriodEntity>> = freezePeriodRepository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _editor = MutableStateFlow<FreezePeriodEditorState?>(null)
    val editor: StateFlow<FreezePeriodEditorState?> = _editor.asStateFlow()

    fun openNewPeriod() {
        _editor.value = FreezePeriodEditorState(
            startDateTime = LocalDate.now().minusMonths(1).atStartOfDay(),
            endDateTime = LocalDate.now().atTime(23, 59, 59),
            isEnabled = true
        )
    }

    fun editPeriod(period: FreezePeriodEntity) {
        _editor.value = FreezePeriodEditorState(
            id = period.id,
            label = period.label,
            startDateTime = period.startDateTime,
            endDateTime = period.endDateTime,
            isEnabled = period.isEnabled
        )
    }

    fun closeEditor() {
        _editor.value = null
    }

    fun updateLabel(label: String) {
        _editor.update { it?.copy(label = label, errorRes = null) }
    }

    fun updateEnabledInEditor(enabled: Boolean) {
        _editor.update { it?.copy(isEnabled = enabled, errorRes = null) }
    }

    fun updateStartDate(utcMillis: Long) {
        val chosenDate = Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate()
        _editor.update { state ->
            state?.copy(
                startDateTime = chosenDate.atTime(state.startDateTime.toLocalTime()),
                errorRes = null
            )
        }
    }

    fun updateStartTime(hour: Int, minute: Int) {
        _editor.update { state ->
            state?.copy(
                startDateTime = state.startDateTime.toLocalDate().atTime(hour, minute, 0),
                errorRes = null
            )
        }
    }

    fun updateEndDate(utcMillis: Long) {
        val chosenDate = Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate()
        _editor.update { state ->
            state?.copy(
                endDateTime = chosenDate.atTime(state.endDateTime.toLocalTime()),
                errorRes = null
            )
        }
    }

    fun updateEndTime(hour: Int, minute: Int) {
        _editor.update { state ->
            state?.copy(
                endDateTime = state.endDateTime.toLocalDate().atTime(hour, minute, 59),
                errorRes = null
            )
        }
    }

    fun saveEditor() {
        val current = _editor.value ?: return
        if (current.endDateTime.isBefore(current.startDateTime)) {
            _editor.update { it?.copy(errorRes = R.string.freeze_period_error_range) }
            return
        }
        viewModelScope.launch {
            val id = current.id
            if (id == null) {
                freezePeriodRepository.addPeriod(
                    label = current.label,
                    startDateTime = current.startDateTime,
                    endDateTime = current.endDateTime,
                    isEnabled = current.isEnabled
                )
            } else {
                val existing = periods.value.firstOrNull { it.id == id } ?: return@launch
                freezePeriodRepository.updatePeriod(
                    existing.copy(
                        label = current.label,
                        startDateTime = current.startDateTime,
                        endDateTime = current.endDateTime,
                        isEnabled = current.isEnabled
                    )
                )
            }
            _editor.value = null
        }
    }

    fun togglePeriod(period: FreezePeriodEntity, enabled: Boolean) {
        viewModelScope.launch {
            freezePeriodRepository.setEnabled(period.id, enabled)
        }
    }

    fun deletePeriod(id: Long) {
        viewModelScope.launch {
            freezePeriodRepository.deletePeriod(id)
        }
    }
}
