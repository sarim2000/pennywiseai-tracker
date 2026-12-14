package com.pennywiseai.tracker.presentation.groups

import androidx.compose.ui.res.pluralStringResource
import com.pennywiseai.tracker.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import com.pennywiseai.tracker.ui.theme.isDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.ui.effects.rememberOverscrollFlingBehavior
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.ui.theme.investment
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.ui.components.PennyWiseEmptyState
import com.pennywiseai.tracker.ui.components.rememberTripNow
import com.pennywiseai.tracker.data.repository.GroupSummary
import com.pennywiseai.tracker.data.trip.TripStatus
import com.pennywiseai.tracker.data.trip.isTrip
import com.pennywiseai.tracker.data.trip.tripStatus
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import java.math.BigDecimal
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TransactionGroupsScreen(
    onNavigateBack: () -> Unit = {},
    onNavigateToGroupDetail: (Long) -> Unit = {},
    viewModel: TransactionGroupsViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val scrollBehaviorSmall = TopAppBarDefaults.pinnedScrollBehavior()
    val scrollBehaviorLarge = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val hazeState = remember { HazeState() }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehaviorLarge.nestedScrollConnection),
        containerColor = Color.Transparent,
        topBar = {
            CustomTitleTopAppBar(
                scrollBehaviorSmall = scrollBehaviorSmall,
                scrollBehaviorLarge = scrollBehaviorLarge,
                title = stringResource(R.string.groups_title),
                hasBackButton = true,
                navigationContent = {
                    IconButton(onClick = onNavigateBack, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.group_back))
                    }
                },
                hazeState = hazeState
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { viewModel.showCreateDialog() }
            ) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.groups_create))
            }
        }
    ) { paddingValues ->
        val lazyListState = rememberLazyListState()
        val now = rememberTripNow(uiState.groups.map { it.group })

        if (uiState.isLoading) {
            Box(
                modifier = Modifier.fillMaxSize().padding(paddingValues),
                contentAlignment = Alignment.Center
            ) {
                LoadingIndicator()
            }
            return@Scaffold
        }

        if (uiState.groups.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(paddingValues),
                contentAlignment = Alignment.Center
            ) {
                PennyWiseEmptyState(
                    icon = Icons.Default.Folder,
                    headline = stringResource(R.string.groups_empty_title),
                    description = stringResource(R.string.groups_empty_hint)
                )
            }
            return@Scaffold
        }

        LazyColumn(
            state = lazyListState,
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(hazeState)
                .background(MaterialTheme.colorScheme.background)
                .overScrollVertical(),
            contentPadding = PaddingValues(
                start = Dimensions.Padding.content,
                end = Dimensions.Padding.content,
                top = Dimensions.Padding.content + paddingValues.calculateTopPadding(),
                bottom = paddingValues.calculateBottomPadding() + 80.dp
            ),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            flingBehavior = rememberOverscrollFlingBehavior { lazyListState }
        ) {
            items(uiState.groups, key = { it.group.id }) { summary ->
                GroupListItem(
                    summary = summary,
                    now = now,
                    onClick = { onNavigateToGroupDetail(summary.group.id) }
                )
            }
        }
    }

    if (uiState.showCreateDialog) {
        CreateGroupDialog(
            tripOverlap = uiState.tripOverlap,
            isSaving = uiState.isSaving,
            onTripDatesChanged = { viewModel.clearTripOverlap() },
            onDismiss = { viewModel.hideCreateDialog() },
            onCreate = { name, note, trip -> viewModel.createGroup(name, note, trip) }
        )
    }
    uiState.backfill?.let { offer ->
        TripBackfillSheet(offer = offer, onAdd = viewModel::addBackfill, onSkip = viewModel::skipBackfill)
    }
}

@Composable
private fun GroupListItem(
    summary: GroupSummary,
    now: java.time.LocalDateTime,
    onClick: () -> Unit
) {
    val isDark = isDarkTheme()
    val accentColor = if (isDark) income_dark else income_light

    PennyWiseCardV2(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = summary.group.name.take(1).uppercase(),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = accentColor
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    summary.group.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (summary.group.isTrip) {
                    val statusLabel = stringResource(
                        when (summary.group.tripStatus(now)) {
                            TripStatus.SCHEDULED -> R.string.trip_status_scheduled
                            TripStatus.RUNNING -> R.string.trip_status_running
                            else -> R.string.trip_status_ended
                        }
                    )
                    Text(
                        "${tripWindowText(summary.group)} · $statusLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (summary.group.tripStatus(now) == TripStatus.RUNNING) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                if (!summary.group.note.isNullOrBlank()) {
                    Text(
                        summary.group.note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
                Text(
                    pluralStringResource(R.plurals.groups_transaction_count, summary.transactionCount, summary.transactionCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Column(horizontalAlignment = Alignment.End) {
                if (summary.hasExpense) {
                    val expenseColor = if (isDark) expense_dark else expense_light
                    Text(
                        CurrencyFormatter.formatByCurrency(summary.expenseByCurrency, signPrefix = "-"),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = expenseColor
                    )
                }
                if (summary.hasInvested) {
                    Text(
                        stringResource(
                            R.string.group_card_invested,
                            CurrencyFormatter.formatByCurrency(summary.investedByCurrency)
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.investment
                    )
                }
                if (summary.hasIncome) {
                    Text(
                        CurrencyFormatter.formatByCurrency(summary.incomeByCurrency, signPrefix = "+"),
                        style = MaterialTheme.typography.bodySmall,
                        color = accentColor
                    )
                }
            }
        }
    }
}

@Composable
private fun CreateGroupDialog(
    tripOverlap: String?,
    isSaving: Boolean,
    onTripDatesChanged: () -> Unit,
    onDismiss: () -> Unit,
    onCreate: (String, String?, TripDraft) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var trip by rememberSaveable(stateSaver = TripDraft.Saver) { mutableStateOf(TripDraft()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.groups_new_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                TextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.group_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    shape = RoundedCornerShape(16.dp),
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                TextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text(stringResource(R.string.group_note)) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                TripFields(
                    draft = trip,
                    onChange = { trip = it },
                    error = tripOverlap?.let { stringResource(R.string.trip_overlap_error, it) },
                    onDatesChanged = onTripDatesChanged
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onCreate(name, note.ifBlank { null }, trip) },
                enabled = name.isNotBlank() && !isSaving,
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.groups_create_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.group_cancel))
            }
        }
    )
}
