package com.pennywiseai.tracker.presentation.settings.freeze

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.FreezePeriodEntity
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AppDates
import java.time.LocalDateTime
import java.time.ZoneOffset

private enum class FreezePickerTarget {
    START_DATE,
    START_TIME,
    END_DATE,
    END_TIME
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FreezePeriodsScreen(
    onNavigateBack: () -> Unit,
    viewModel: FreezePeriodsViewModel = hiltViewModel()
) {
    val periods by viewModel.periods.collectAsStateWithLifecycle()
    val editor by viewModel.editor.collectAsStateWithLifecycle()
    var pendingDelete by remember { mutableStateOf<FreezePeriodEntity?>(null) }

    PennyWiseScaffold(
        title = "",
        navigationIcon = {
            IconButton(onClick = onNavigateBack, shapes = IconButtonDefaults.shapes()) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.freeze_periods_back)
                )
            }
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { viewModel.openNewPeriod() }) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = stringResource(R.string.freeze_periods_add)
                )
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.smd),
            contentPadding = PaddingValues(top = Spacing.md, bottom = 96.dp)
        ) {
            item {
                Text(
                    text = stringResource(R.string.freeze_periods_title),
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
            item {
                Text(
                    text = stringResource(R.string.freeze_periods_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            item {
                Button(
                    onClick = { viewModel.openNewPeriod() },
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.freeze_periods_add))
                }
            }
            if (periods.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(Spacing.lg),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(32.dp)
                            )
                            Text(
                                text = stringResource(R.string.freeze_periods_empty_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(R.string.freeze_periods_empty_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(periods, key = { it.id }) { period ->
                    FreezePeriodCard(
                        period = period,
                        onToggle = { enabled -> viewModel.togglePeriod(period, enabled) },
                        onEdit = { viewModel.editPeriod(period) },
                        onDelete = { pendingDelete = period }
                    )
                }
            }
        }
    }

    editor?.let { state ->
        FreezePeriodEditorDialog(
            state = state,
            onLabelChange = viewModel::updateLabel,
            onEnabledChange = viewModel::updateEnabledInEditor,
            onStartDatePicked = viewModel::updateStartDate,
            onStartTimePicked = viewModel::updateStartTime,
            onEndDatePicked = viewModel::updateEndDate,
            onEndTimePicked = viewModel::updateEndTime,
            onSave = viewModel::saveEditor,
            onDismiss = viewModel::closeEditor
        )
    }

    pendingDelete?.let { period ->
        val displayName = period.label.ifBlank { stringResource(R.string.freeze_periods_untitled) }
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.freeze_periods_delete_title)) },
            text = { Text(stringResource(R.string.freeze_periods_delete_body, displayName)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deletePeriod(period.id)
                        pendingDelete = null
                    },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(
                        text = stringResource(R.string.freeze_periods_delete_confirm),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDelete = null },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.settings_action_cancel))
                }
            }
        )
    }
}

@Composable
private fun FreezePeriodCard(
    period: FreezePeriodEntity,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val dateTimeFormatter = AppDates.dateTimeFormatter()
    val displayTitle = period.label.ifBlank { stringResource(R.string.freeze_periods_untitled) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        Text(
                            text = displayTitle,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (period.isEnabled) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            }
                        ) {
                            Text(
                                text = stringResource(
                                    if (period.isEnabled) R.string.freeze_periods_badge_active
                                    else R.string.freeze_periods_badge_paused
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (period.isEnabled) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.padding(horizontal = Spacing.xs, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = stringResource(
                            R.string.freeze_periods_start_value,
                            period.startDateTime.format(dateTimeFormatter)
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(
                            R.string.freeze_periods_end_value,
                            period.endDateTime.format(dateTimeFormatter)
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = period.isEnabled, onCheckedChange = onToggle)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onEdit, shapes = ButtonDefaults.shapes()) {
                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.freeze_periods_action_edit))
                }
                IconButton(onClick = onDelete, shapes = IconButtonDefaults.shapes()) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = stringResource(R.string.freeze_periods_action_delete_cd, displayTitle),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FreezePeriodEditorDialog(
    state: FreezePeriodEditorState,
    onLabelChange: (String) -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onStartDatePicked: (Long) -> Unit,
    onStartTimePicked: (Int, Int) -> Unit,
    onEndDatePicked: (Long) -> Unit,
    onEndTimePicked: (Int, Int) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit
) {
    var activePicker by remember { mutableStateOf<FreezePickerTarget?>(null) }
    val dateFormatter = AppDates.dateFormatter()
    val timeFormatter = AppDates.pattern("h:mm a")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (state.id == null) R.string.freeze_periods_editor_add_title
                    else R.string.freeze_periods_editor_edit_title
                )
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.smd)
            ) {
                OutlinedTextField(
                    value = state.label,
                    onValueChange = onLabelChange,
                    label = { Text(stringResource(R.string.freeze_periods_editor_label)) },
                    placeholder = { Text(stringResource(R.string.freeze_periods_editor_label_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                DateTimePickerSection(
                    title = stringResource(R.string.freeze_periods_editor_start),
                    value = state.startDateTime,
                    dateLabel = state.startDateTime.format(dateFormatter),
                    timeLabel = state.startDateTime.format(timeFormatter),
                    onPickDate = { activePicker = FreezePickerTarget.START_DATE },
                    onPickTime = { activePicker = FreezePickerTarget.START_TIME }
                )

                DateTimePickerSection(
                    title = stringResource(R.string.freeze_periods_editor_end),
                    value = state.endDateTime,
                    dateLabel = state.endDateTime.format(dateFormatter),
                    timeLabel = state.endDateTime.format(timeFormatter),
                    onPickDate = { activePicker = FreezePickerTarget.END_DATE },
                    onPickTime = { activePicker = FreezePickerTarget.END_TIME }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.freeze_periods_editor_enabled),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(checked = state.isEnabled, onCheckedChange = onEnabledChange)
                }

                state.errorRes?.let { errorRes ->
                    Text(
                        text = stringResource(errorRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onSave, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.freeze_periods_editor_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.settings_action_cancel))
            }
        }
    )

    when (activePicker) {
        FreezePickerTarget.START_DATE, FreezePickerTarget.END_DATE -> {
            val isStart = activePicker == FreezePickerTarget.START_DATE
            val current = if (isStart) state.startDateTime else state.endDateTime
            val datePickerState = rememberDatePickerState(
                initialSelectedDateMillis = current.toLocalDate()
                    .atStartOfDay()
                    .toInstant(ZoneOffset.UTC)
                    .toEpochMilli()
            )
            DatePickerDialog(
                onDismissRequest = { activePicker = null },
                confirmButton = {
                    TextButton(
                        onClick = {
                            datePickerState.selectedDateMillis?.let { millis ->
                                if (isStart) onStartDatePicked(millis) else onEndDatePicked(millis)
                            }
                            activePicker = null
                        },
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.settings_action_ok))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { activePicker = null }, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.settings_action_cancel))
                    }
                }
            ) {
                DatePicker(state = datePickerState)
            }
        }
        FreezePickerTarget.START_TIME, FreezePickerTarget.END_TIME -> {
            val isStart = activePicker == FreezePickerTarget.START_TIME
            val current = if (isStart) state.startDateTime else state.endDateTime
            val timePickerState = rememberTimePickerState(
                initialHour = current.hour,
                initialMinute = current.minute
            )
            AlertDialog(
                onDismissRequest = { activePicker = null },
                title = {
                    Text(
                        stringResource(
                            if (isStart) R.string.freeze_periods_pick_start_time
                            else R.string.freeze_periods_pick_end_time
                        )
                    )
                },
                text = { TimePicker(state = timePickerState) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            if (isStart) {
                                onStartTimePicked(timePickerState.hour, timePickerState.minute)
                            } else {
                                onEndTimePicked(timePickerState.hour, timePickerState.minute)
                            }
                            activePicker = null
                        },
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.settings_action_ok))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { activePicker = null }, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.settings_action_cancel))
                    }
                }
            )
        }
        null -> Unit
    }
}

@Composable
private fun DateTimePickerSection(
    title: String,
    @Suppress("UNUSED_PARAMETER") value: LocalDateTime,
    dateLabel: String,
    timeLabel: String,
    onPickDate: () -> Unit,
    onPickTime: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            OutlinedButton(
                onClick = onPickDate,
                modifier = Modifier.weight(1.25f),
                shapes = ButtonDefaults.shapes(),
                contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.sm)
            ) {
                Icon(Icons.Default.CalendarToday, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(text = dateLabel, style = MaterialTheme.typography.bodySmall)
            }
            OutlinedButton(
                onClick = onPickTime,
                modifier = Modifier.weight(1f),
                shapes = ButtonDefaults.shapes(),
                contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.sm)
            ) {
                Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(text = timeLabel, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
