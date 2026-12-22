package com.pennywiseai.tracker.presentation.transactions

import android.widget.Toast
import com.pennywiseai.tracker.ui.UiText
import com.pennywiseai.tracker.utils.AppDates
import androidx.activity.compose.BackHandler

import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.presentation.transactions.components.ExcludeFromAnalyticsCard
import com.pennywiseai.tracker.presentation.transactions.components.MarkAsLoanBottomSheet
import com.pennywiseai.tracker.presentation.transactions.components.ReimbursableDialog
import com.pennywiseai.tracker.presentation.transactions.components.TransactionHeroSection
import com.pennywiseai.tracker.presentation.goals.AddToGoalSheet
import com.pennywiseai.tracker.presentation.transactions.links.LinkedTransactionsSheet
import com.pennywiseai.tracker.presentation.transactions.links.TransactionLinkPickerSheet
import com.pennywiseai.tracker.ui.components.cards.LinkedTransactionSummaryCard
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.findFragmentActivity
import com.pennywiseai.tracker.utils.FOREGROUND_LOCATION_PERMISSIONS
import com.pennywiseai.tracker.utils.LocationPermissionRationaleDialog
import com.pennywiseai.tracker.utils.hasForegroundLocationPermission
import com.pennywiseai.tracker.utils.shouldShowForegroundLocationRationale
import com.pennywiseai.tracker.presentation.goals.TowardGoalsSection
import com.pennywiseai.tracker.presentation.goals.TransactionGoalsViewModel
import com.pennywiseai.tracker.presentation.split.SplitBillSheet
import com.pennywiseai.tracker.presentation.split.SplitBillViewModel
import com.pennywiseai.tracker.presentation.split.SplitSection
import com.pennywiseai.tracker.presentation.split.canSplit
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import com.pennywiseai.tracker.data.contacts.LocalMerchantDisplay
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import com.pennywiseai.tracker.domain.model.AmountInput
import com.pennywiseai.tracker.ui.components.AmountKeyboardBar
import com.pennywiseai.tracker.ui.components.amountSumHint
import com.pennywiseai.tracker.ui.components.normalizeAmount
import com.pennywiseai.tracker.ui.components.rememberDecimalComma
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlinx.coroutines.delay
import androidx.compose.ui.graphics.compositeOver
import com.pennywiseai.tracker.ui.components.toColorOr
import androidx.compose.material.icons.automirrored.filled.Undo
import com.pennywiseai.tracker.ui.theme.isDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.pennywiseai.tracker.data.receipt.ReceiptManager
import com.pennywiseai.tracker.presentation.add.ReceiptPickerSection
import com.pennywiseai.tracker.presentation.common.ReceiptPreview
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.Input
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import com.pennywiseai.tracker.ui.effects.tonal
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.presentation.categories.CategoryEditDialog
import com.pennywiseai.tracker.ui.components.CategoryMenuItems
import com.pennywiseai.tracker.ui.components.ConnectedChoiceRow
import com.pennywiseai.tracker.ui.components.SelectedCategoryIcon
import com.pennywiseai.tracker.data.database.entity.LoanDirection
import com.pennywiseai.tracker.data.database.entity.LoanEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.ui.LocalNavAnimatedVisibilityScope
import com.pennywiseai.tracker.ui.LocalSharedTransitionScope
import com.pennywiseai.tracker.ui.sharedElementIcon
import com.pennywiseai.tracker.ui.components.BrandIcon
import com.pennywiseai.tracker.ui.components.CategoryChip
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.components.SplitBreakdownCard
import com.pennywiseai.tracker.ui.components.SplitEditor
import com.pennywiseai.tracker.ui.components.SplitItem
import com.pennywiseai.tracker.ui.components.TagInputField
import com.pennywiseai.tracker.presentation.transactions.components.TagEditorDialog
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.CurrencyUtils
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import com.pennywiseai.tracker.utils.formatAmount
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.Dimensions
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import com.pennywiseai.tracker.ui.components.QuickCategoryPickerSheet
import com.pennywiseai.tracker.ui.components.forTransactionType
import java.util.Locale
import com.pennywiseai.tracker.ui.icons.categoryLabel

// Reusable filled field colors for edit mode
@Composable
private fun editFilledColors() = TextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent,
    focusedLabelColor = MaterialTheme.colorScheme.primary,
    unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(0.7f),
    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    disabledIndicatorColor = Color.Transparent,
    disabledLabelColor = MaterialTheme.colorScheme.primary,
    disabledTextColor = MaterialTheme.colorScheme.onSurface,
    disabledTrailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
    disabledLeadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant
)

private val editTopShape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 4.dp, bottomEnd = 4.dp)
private val editMiddleShape = RoundedCornerShape(4.dp)
private val editBottomShape = RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp, bottomStart = 16.dp, bottomEnd = 16.dp)
private val editFullShape = RoundedCornerShape(16.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionDetailScreen(
    transactionId: Long,
    onNavigateBack: () -> Unit,
    onNavigateToLoanDetail: (Long) -> Unit = {},
    onDuplicateTransaction: (Long) -> Unit = {},
    onNavigateToGoal: (Long) -> Unit = {},
    onCreateGoal: () -> Unit = {},
    onNavigateToTransaction: (Long) -> Unit = {},
    openReimbursable: Boolean = false,
    viewModel: TransactionDetailViewModel = hiltViewModel(),
    goalsViewModel: TransactionGoalsViewModel = hiltViewModel(),
    splitViewModel: SplitBillViewModel = hiltViewModel()
) {
    val transaction by viewModel.transaction.collectAsStateWithLifecycle()
    val isEditMode by viewModel.isEditMode.collectAsStateWithLifecycle()
    val editableTransaction by viewModel.editableTransaction.collectAsStateWithLifecycle()
    val isSaving by viewModel.isSaving.collectAsStateWithLifecycle()
    val checkingReceipt by viewModel.checkingReceipt.collectAsStateWithLifecycle()
    val saveSuccess by viewModel.saveSuccess.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val applyToAllFromMerchant by viewModel.applyToAllFromMerchant.collectAsStateWithLifecycle()
    val updateExistingTransactions by viewModel.updateExistingTransactions.collectAsStateWithLifecycle()
    val existingTransactionCount by viewModel.existingTransactionCount.collectAsStateWithLifecycle()
    val showDeleteDialog by viewModel.showDeleteDialog.collectAsStateWithLifecycle()
    val duplicates by viewModel.duplicates.collectAsStateWithLifecycle()
    var showDuplicatesSheet by remember { mutableStateOf(false) }
    val isDeleting by viewModel.isDeleting.collectAsStateWithLifecycle()
    val deleteSuccess by viewModel.deleteSuccess.collectAsStateWithLifecycle()
    val accountPrimaryCurrency by viewModel.primaryCurrency.collectAsStateWithLifecycle()
    val convertedAmount by viewModel.convertedAmount.collectAsStateWithLifecycle()

    // Split state
    val splits by viewModel.splits.collectAsStateWithLifecycle()
    val showSplitEditor by viewModel.showSplitEditor.collectAsStateWithLifecycle()
    val hasSplits by viewModel.hasSplits.collectAsStateWithLifecycle()

    // Loan state
    val loan by viewModel.loan.collectAsStateWithLifecycle()
    val showMarkAsLoanSheet by viewModel.showMarkAsLoanSheet.collectAsStateWithLifecycle()
    var showUnmarkLoanConfirm by remember { mutableStateOf(false) }
    val recentPersonNames by viewModel.recentPersonNames.collectAsStateWithLifecycle()
// Account profile state
    val accountProfileId by viewModel.accountProfileId.collectAsStateWithLifecycle()

    // Receipt state
    val receiptUri by viewModel.receiptUri.collectAsStateWithLifecycle()
    val pendingReceiptUri by viewModel.pendingReceiptUri.collectAsStateWithLifecycle()
    val showFullScreenReceipt by viewModel.showFullScreenReceipt.collectAsStateWithLifecycle()

    // Group state
    val currentGroup by viewModel.currentGroup.collectAsStateWithLifecycle()
    val availableGroups by viewModel.availableGroups.collectAsStateWithLifecycle()
    val showGroupSheet by viewModel.showGroupSheet.collectAsStateWithLifecycle()

    // Goals (#914)
    val linkedGoals by goalsViewModel.linked.collectAsStateWithLifecycle()
    val goals by goalsViewModel.goals.collectAsStateWithLifecycle()
    val addToGoal by goalsViewModel.sheet.collectAsStateWithLifecycle()
    val showLinkSheet by viewModel.showLinkSheet.collectAsStateWithLifecycle()
    val showPickerSheet by viewModel.showPickerSheet.collectAsStateWithLifecycle()
    val showMergeDuplicatesSheet by viewModel.showMergeDuplicatesSheet.collectAsStateWithLifecycle()
    val linkedSummary by viewModel.linkedSummary.collectAsStateWithLifecycle()
    val linkedItems by viewModel.linkedItems.collectAsStateWithLifecycle()
    val candidates by viewModel.candidates.collectAsStateWithLifecycle()
    val showPastCandidates by viewModel.showPastCandidates.collectAsStateWithLifecycle()
    val candidateSearchQuery by viewModel.candidateSearchQuery.collectAsStateWithLifecycle()
    val mergeCandidates by viewModel.mergeCandidates.collectAsStateWithLifecycle()
    val mergeCandidateDuplicateCounts by viewModel.mergeCandidateDuplicateCounts.collectAsStateWithLifecycle()
    val mergeSearchQuery by viewModel.mergeSearchQuery.collectAsStateWithLifecycle()
    val transactionLocation by viewModel.transactionLocation.collectAsStateWithLifecycle()
    val isIncomeHiddenByDefault by viewModel.isIncomeHiddenByDefault.collectAsStateWithLifecycle()
    var showAddToGoal by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(transaction) { goalsViewModel.setTransaction(transaction) }
    // Split a bill (#346): reload after a save so lent_shares_total is fresh.
    LaunchedEffect(transaction) { splitViewModel.setTransaction(transaction) }
    LaunchedEffect(Unit) { splitViewModel.changed.collect { viewModel.loadTransaction(transactionId) } }
    fun closeAddToGoal() { showAddToGoal = false; goalsViewModel.closeSheet() }
    LaunchedEffect(addToGoal.done) { if (addToGoal.done) closeAddToGoal() }
    // Loads what's left of the transaction whenever the sheet is open without it:
    // on open, and after process recreation restores an open sheet (its typed
    // fields are rememberSaveable and survive; the ViewModel's state doesn't).
    LaunchedEffect(showAddToGoal, transaction?.id) {
        if (showAddToGoal && transaction != null && goalsViewModel.sheet.value.left == null) goalsViewModel.openSheet()
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    
    // Show success snackbar
    val updatedMessage = stringResource(R.string.txn_detail_updated)
    LaunchedEffect(saveSuccess) {
        if (saveSuccess) {
            scope.launch {
                snackbarHostState.showSnackbar(updatedMessage)
                viewModel.clearSaveSuccess()
            }
        }
    }
    
    // Show error snackbar
    val errorText = errorMessage?.asString()
    LaunchedEffect(errorText) {
        errorText?.let {
            scope.launch {
                snackbarHostState.showSnackbar(it)
            }
        }
    }
    
    // Load immediately on composition start so data is ready during transition
    LaunchedEffect(transactionId) {
        viewModel.loadTransaction(transactionId)
    }

    // Reload on every resume so external changes — e.g. the linked loan being
    // deleted from the Loan screen — are reflected when returning here (#444).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.loadTransaction(transactionId)
    }
    
    val context = LocalContext.current

    // Handle delete success
    LaunchedEffect(deleteSuccess) {
        if (deleteSuccess) {
            // Closed by a save on a row deleted meanwhile: the reason outlives the screen (#1629).
            if (errorMessage == UiText.Res(R.string.txn_detail_error_gone)) {
                Toast.makeText(context, R.string.txn_detail_error_gone, Toast.LENGTH_LONG).show()
            }
            onNavigateBack()
        }
    }

    BackHandler(enabled = !isEditMode) {
        viewModel.commitPendingAutoApplyAndNavigate(onNavigateBack)
    }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.commitPendingAutoApplyInBackground()
        }
    }

    var showActionsMenu by remember { mutableStateOf(false) }
    var showReimbursableDialog by rememberSaveable { mutableStateOf(false) }
    var reimbursableAutoFocus by rememberSaveable { mutableStateOf(false) }
    var handledOpenReimbursable by rememberSaveable(transactionId, openReimbursable) { mutableStateOf(false) }
    LaunchedEffect(openReimbursable, transaction?.id) {
        if (openReimbursable && !handledOpenReimbursable && transaction != null) {
            handledOpenReimbursable = true
            reimbursableAutoFocus = false
            showReimbursableDialog = true
        }
    }

    val scrollBehaviorSmall = TopAppBarDefaults.pinnedScrollBehavior()
    val scrollBehaviorLarge = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val hazeState = remember { HazeState() }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehaviorLarge.nestedScrollConnection),
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        // Transaction actions (delete / group / duplicate / report) live in the
        // top-bar overflow menu, not floating buttons — a stack of FABs overlapped
        // the receipt content (#451 follow-up).
        floatingActionButton = {},
        topBar = {
            CustomTitleTopAppBar(
                scrollBehaviorSmall = scrollBehaviorSmall,
                scrollBehaviorLarge = scrollBehaviorLarge,
                title = if (isEditMode) stringResource(R.string.txn_detail_title_edit) else stringResource(R.string.txn_detail_title),
                hasBackButton = true,
                navigationContent = {
                    IconButton(onClick = {
                        if (isEditMode) {
                            viewModel.cancelEdit()
                        } else {
                            viewModel.commitPendingAutoApplyAndNavigate(onNavigateBack)
                        }
                    }, shapes = IconButtonDefaults.shapes()) {
                        Icon(
                            if (isEditMode) Icons.Default.Close else Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = if (isEditMode) stringResource(R.string.txn_detail_action_cancel) else stringResource(R.string.txn_detail_back)
                        )
                    }
                },
                actionContent = {
                    if (!isEditMode && transaction != null) {
                        val canUndo by viewModel.canUndo.collectAsStateWithLifecycle()
                        if (canUndo) {
                            Surface(
                                onClick = { viewModel.undoChanges() },
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier.padding(end = Spacing.xs)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = Spacing.sm, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Undo,
                                        contentDescription = stringResource(R.string.txn_detail_undo),
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                    Text(
                                        text = "UNDO",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                }
                            }
                        }
                        Box {
                            IconButton(onClick = { showActionsMenu = true }, shapes = IconButtonDefaults.shapes()) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = stringResource(R.string.txn_detail_more_actions)
                                )
                            }
                            val currentTx = transaction
                            val isTxnMasked = currentTx != null &&
                                (currentTx.transactionType == TransactionType.INCOME || currentTx.transactionType == TransactionType.INVESTMENT) &&
                                AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault)
                            val onUnlock = { (context as? androidx.fragment.app.FragmentActivity)?.let { act -> viewModel.unlockIncome(act) } }

                            val isLinkedDuplicate = currentTx?.duplicateOfId != null
                            DropdownMenu(
                                expanded = showActionsMenu,
                                onDismissRequest = { showActionsMenu = false }
                            ) {
                                if (!isLinkedDuplicate) {
                                    transaction?.let { txn ->
                                        val isExp = txn.transactionType == TransactionType.EXPENSE || txn.transactionType == TransactionType.CREDIT
                                        val isInc = txn.transactionType == TransactionType.INCOME
                                        if (isExp || isInc) {
                                            val hasLinks = (linkedSummary?.linkCount ?: 0) > 0
                                            val linkText = if (hasLinks) {
                                                if (isExp) stringResource(R.string.txn_link_sheet_title_refunds) else stringResource(R.string.txn_link_sheet_title_expenses)
                                            } else {
                                                if (isExp) stringResource(R.string.txn_link_menu_refund) else stringResource(R.string.txn_link_menu_expense)
                                            }
                                            DropdownMenuItem(
                                                text = { Text(linkText) },
                                                leadingIcon = {
                                                    Icon(Icons.Default.Link, contentDescription = null)
                                                },
                                                onClick = {
                                                    showActionsMenu = false
                                                    if (isTxnMasked) {
                                                        onUnlock()
                                                    } else if (hasLinks) {
                                                        viewModel.openLinkSheet()
                                                    } else {
                                                        viewModel.openPickerSheet()
                                                    }
                                                }
                                            )
                                        }
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.txn_detail_menu_add_to_group)) },
                                        leadingIcon = {
                                            Icon(Icons.Outlined.FolderOpen, contentDescription = null)
                                        },
                                        onClick = {
                                            showActionsMenu = false
                                            if (isTxnMasked) {
                                                onUnlock()
                                            } else {
                                                viewModel.showGroupSheet()
                                            }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.goal_add_to_goal)) },
                                        leadingIcon = {
                                            Icon(Icons.Outlined.Savings, contentDescription = null)
                                        },
                                        onClick = {
                                            showActionsMenu = false
                                            if (isTxnMasked) {
                                                onUnlock()
                                            } else {
                                                showAddToGoal = true
                                            }
                                        }
                                    )
                                    if (transaction?.let(::canSplit) == true) {
                                        DropdownMenuItem(
                                            text = {
                                                Text(stringResource(if (transaction?.lentSharesTotal != null) R.string.split_menu_edit else R.string.split_menu_split))
                                            },
                                            leadingIcon = {
                                                Icon(Icons.AutoMirrored.Filled.CallSplit, contentDescription = null)
                                            },
                                            onClick = {
                                                showActionsMenu = false
                                                if (isTxnMasked) {
                                                    onUnlock()
                                                } else {
                                                    splitViewModel.openSheet()
                                                }
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.txn_detail_menu_duplicate)) },
                                        leadingIcon = {
                                            Icon(Icons.Default.ContentCopy, contentDescription = null)
                                        },
                                        onClick = {
                                            showActionsMenu = false
                                            if (isTxnMasked) {
                                                onUnlock()
                                            } else {
                                                transaction?.let { onDuplicateTransaction(it.id) }
                                            }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.txn_detail_menu_merge_duplicates)) },
                                        leadingIcon = {
                                            Icon(Icons.Default.Layers, contentDescription = null)
                                        },
                                        onClick = {
                                            showActionsMenu = false
                                            if (isTxnMasked) {
                                                onUnlock()
                                            } else {
                                                viewModel.openMergeDuplicatesSheet()
                                            }
                                        }
                                    )
                                    HorizontalDivider()
                                }
                                DropdownMenuItem(
                                    text = {
                                        Text(stringResource(R.string.txn_detail_action_delete), color = MaterialTheme.colorScheme.error)
                                    },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    },
                                    onClick = {
                                        showActionsMenu = false
                                        if (isTxnMasked) {
                                            onUnlock()
                                        } else {
                                            viewModel.showDeleteDialog()
                                        }
                                    }
                                )
                            }
                        }
                    } else if (isEditMode) {
                        TextButton(
                            onClick = { viewModel.saveChanges() },
                            enabled = !isSaving && !checkingReceipt,
                            shapes = ButtonDefaults.shapes()
                        ) {
                            if (isSaving) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(Dimensions.Icon.small),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            } else {
                                Text(stringResource(R.string.txn_detail_action_save))
                            }
                        }
                    }
                },
                hazeState = hazeState
            )
        }
    ) { paddingValues ->
        val displayTransaction = if (isEditMode) editableTransaction else transaction
        displayTransaction?.let { txn ->
            TransactionDetailContent(
                transaction = txn,
                isEditMode = isEditMode,
                applyToAllFromMerchant = applyToAllFromMerchant,
                updateExistingTransactions = updateExistingTransactions,
                existingTransactionCount = existingTransactionCount,
                viewModel = viewModel,
                accountPrimaryCurrency = accountPrimaryCurrency,
                convertedAmount = convertedAmount,
                splits = splits,
                showSplitEditor = showSplitEditor,
                hasSplits = hasSplits,
                loan = loan,
                onNavigateToLoanDetail = onNavigateToLoanDetail,
                onUnmarkLoanClick = { showUnmarkLoanConfirm = true },
                accountProfileId = accountProfileId,
                hazeState = hazeState,
                towardGoals = {
                    TowardGoalsSection(linkedGoals, onOpenGoal = onNavigateToGoal, onRemove = goalsViewModel::remove)
                },
                splitWith = {
                    transaction?.let { SplitSection(splitViewModel, it, onOpenLoan = onNavigateToLoanDetail) }
                },
                transactionLocation = transactionLocation,
                isIncomeHiddenByDefault = isIncomeHiddenByDefault,
                duplicateCount = duplicates.size,
                onSeeDuplicates = {
                    if (duplicates.size == 1) {
                        onNavigateToTransaction(duplicates.first().id)
                    } else {
                        showDuplicatesSheet = true
                    }
                },
                onUnlockIncome = { (context as? androidx.fragment.app.FragmentActivity)?.let { act -> viewModel.unlockIncome(act) } },
                onReimbursableClick = {
                    reimbursableAutoFocus = txn.reimbursableAmount == null
                    showReimbursableDialog = true
                },
                modifier = Modifier.padding(paddingValues)
            )
        }
    }

    transaction?.let { SplitBillSheet(splitViewModel, it) }

    transaction?.let { txn ->
        if (showLinkSheet) {
            LinkedTransactionsSheet(
                transaction = txn,
                linkedItems = linkedItems,
                onDismiss = viewModel::closeLinkSheet,
                onLinkAnother = {
                    viewModel.closeLinkSheet()
                    viewModel.openPickerSheet()
                },
                onUnlink = viewModel::unlinkTransaction,
                onNavigateToTransaction = { targetId ->
                    viewModel.closeLinkSheet()
                    onNavigateToTransaction(targetId)
                },
                isPrivacyLocked = com.pennywiseai.tracker.utils.AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault),
                onUnlockIncome = { (context as? androidx.fragment.app.FragmentActivity)?.let { act -> viewModel.unlockIncome(act) } }
            )
        }

        if (showPickerSheet) {
            TransactionLinkPickerSheet(
                currentTransaction = txn,
                candidates = candidates,
                showPastTransactions = showPastCandidates,
                onToggleShowPast = viewModel::toggleShowPastCandidates,
                searchQuery = candidateSearchQuery,
                onSearchQueryChange = viewModel::setCandidateSearchQuery,
                onSelectCandidate = viewModel::getSuggestedAmounts,
                onConfirmLink = viewModel::linkTransaction,
                onDismiss = viewModel::closePickerSheet,
                isPrivacyLocked = com.pennywiseai.tracker.utils.AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault),
                onUnlockIncome = { (context as? androidx.fragment.app.FragmentActivity)?.let { act -> viewModel.unlockIncome(act) } }
            )
        }

        if (showMergeDuplicatesSheet) {
            MergeDuplicatePickerSheet(
                candidates = mergeCandidates,
                duplicateCounts = mergeCandidateDuplicateCounts,
                searchQuery = mergeSearchQuery,
                onSearchQueryChange = viewModel::setMergeSearchQuery,
                onSelectToMerge = { candidate ->
                    viewModel.mergeDuplicateTransaction(candidate.id)
                },
                onDismiss = viewModel::closeMergeDuplicatesSheet,
                isPrivacyLocked = com.pennywiseai.tracker.utils.AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault),
                onUnlockIncome = { (context as? androidx.fragment.app.FragmentActivity)?.let { act -> viewModel.unlockIncome(act) } }
            )
        }
    }

    if (showReimbursableDialog) {
        transaction?.let { txn ->
            ReimbursableDialog(
                maxAmount = txn.amount,
                currency = txn.currency,
                existingAmount = txn.reimbursableAmount,
                existingDueAt = txn.reimbursableDueAt,
                existingRemind = if (txn.reimbursableAmount != null) txn.reimbursableRemind else null,
                defaultTime = txn.dateTime.toLocalTime(),
                autoFocusAndSelect = reimbursableAutoFocus,
                onSave = { amount, dueAt, remind ->
                    viewModel.saveReimbursable(amount, dueAt, remind)
                },
                onRemove = if (txn.reimbursableAmount != null) viewModel::removeReimbursable else null,
                onDismiss = { showReimbursableDialog = false }
            )
        }
    }

    if (showAddToGoal) {
        transaction?.let { txn ->
            AddToGoalSheet(
                transaction = txn,
                goals = goals,
                state = addToGoal,
                onDismiss = ::closeAddToGoal,
                onSave = goalsViewModel::add,
                onCreateGoal = { closeAddToGoal(); onCreateGoal() },
                onEdited = goalsViewModel::clearError,
            )
        }
    }
    
    // Linked Duplicates Bottom Sheet
    if (showDuplicatesSheet) {
        ModalBottomSheet(
            onDismissRequest = { showDuplicatesSheet = false }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Dimensions.Padding.content)
                    .padding(bottom = Spacing.xl),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Text(
                    text = stringResource(R.string.txn_detail_duplicates_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = stringResource(R.string.txn_detail_duplicates_sheet_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(Spacing.xs))
                duplicates.forEach { dup ->
                    val sourceLabel = when {
                        com.pennywiseai.tracker.data.manager.EmailChannelTag.isEmailSender(dup.smsSender) ->
                            stringResource(R.string.txn_detail_source_email)
                        dup.smsSender in com.pennywiseai.tracker.receiver.BankNotificationConfig.notificationAliases ->
                            stringResource(R.string.txn_detail_source_notification)
                        else ->
                            stringResource(R.string.txn_detail_source_sms)
                    }
                    Surface(
                        onClick = {
                            showDuplicatesSheet = false
                            onNavigateToTransaction(dup.id)
                        },
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(Dimensions.Padding.cardCompact),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = dup.merchantName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "$sourceLabel · ${dup.dateTime.format(AppDates.dayMonthTimeFormatter())}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(Spacing.sm))
                            Text(
                                text = dup.formatAmount(),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }

    // Delete Confirmation Dialog
    if (showDeleteDialog) {
        val hasDuplicates = transaction?.duplicateOfId == null && duplicates.isNotEmpty()
        AlertDialog(
            onDismissRequest = { viewModel.hideDeleteDialog() },
            title = { Text(stringResource(R.string.txn_detail_delete_title)) },
            text = {
                Text(
                    if (hasDuplicates) {
                        stringResource(R.string.txn_detail_delete_with_duplicates_message, duplicates.size)
                    } else {
                        stringResource(R.string.txn_detail_delete_message)
                    }
                )
            },
            confirmButton = {
                if (hasDuplicates) {
                    Column(horizontalAlignment = Alignment.End) {
                        TextButton(
                            onClick = { viewModel.deleteWinnerAndPromoteNext() },
                            enabled = !isDeleting,
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Text(stringResource(R.string.txn_detail_delete_promote_next))
                        }
                        TextButton(
                            onClick = { viewModel.deleteWinnerAndAllDuplicates() },
                            enabled = !isDeleting,
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Text(
                                stringResource(R.string.txn_detail_delete_all),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                } else {
                    TextButton(
                        onClick = { viewModel.deleteTransaction() },
                        enabled = !isDeleting,
                        shapes = ButtonDefaults.shapes()
                    ) {
                        if (isDeleting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(Dimensions.Icon.small),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else {
                            Text(
                                stringResource(R.string.txn_detail_action_delete),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.hideDeleteDialog() }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.txn_detail_action_cancel))
                }
            }
        )
    }

    // Group Bottom Sheet
    if (showGroupSheet) {
        GroupBottomSheet(
            currentGroup = currentGroup,
            availableGroups = availableGroups,
            onDismiss = { viewModel.hideGroupSheet() },
            onAddToGroup = { groupId -> viewModel.addToGroup(groupId) },
            onRemoveFromGroup = { viewModel.removeFromGroup() },
            onCreateGroup = { name, note -> viewModel.createGroupAndAdd(name, note) }
        )
    }

    // Mark as Loan Bottom Sheet
    if (showMarkAsLoanSheet) {
        val txType = transaction?.transactionType
        val inferredDirection = if (txType == TransactionType.INCOME) LoanDirection.BORROWED else LoanDirection.LENT
        MarkAsLoanBottomSheet(
            transactionAmount = transaction?.amount ?: BigDecimal.ZERO,
            transactionCurrency = transaction?.currency ?: "INR",
            direction = inferredDirection,
            recentPersonNames = recentPersonNames,
            onDismiss = { viewModel.hideMarkAsLoanSheet() },
            onConfirm = { personName, note, loanAmount ->
                viewModel.createLoanFromTransaction(personName, inferredDirection, note, loanAmount)
            }
        )
    }

    // Unmark-as-loan confirmation (#444)
    if (showUnmarkLoanConfirm) {
        AlertDialog(
            onDismissRequest = { showUnmarkLoanConfirm = false },
            title = { Text(stringResource(R.string.txn_detail_unmark_loan_title)) },
            text = {
                Text(stringResource(R.string.txn_detail_unmark_loan_message))
            },
            confirmButton = {
                TextButton(onClick = {
                    showUnmarkLoanConfirm = false
                    viewModel.unlinkLoan()
                }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.txn_detail_unmark_loan_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showUnmarkLoanConfirm = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.txn_detail_action_cancel)) }
            }
        )
    }

    // Full-screen Receipt Dialog
    if (showFullScreenReceipt && receiptUri != null) {
        Dialog(
            onDismissRequest = { viewModel.hideFullScreenReceipt() },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                AsyncImage(
                    model = receiptUri,
                    contentDescription = stringResource(R.string.txn_detail_receipt_full_screen),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(Spacing.md),
                    contentScale = ContentScale.Fit
                )
                FilledIconButton(
                    onClick = { viewModel.hideFullScreenReceipt() },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(Spacing.md)
                        .statusBarsPadding(),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = Color.Black.copy(alpha = 0.5f),
                        contentColor = Color.White
                    ),
                    shapes = IconButtonDefaults.shapes()
                ) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.txn_detail_close))
                }
            }
        }
    }
}

@Composable
private fun TransactionDetailContent(
    transaction: TransactionEntity,
    isEditMode: Boolean,
    applyToAllFromMerchant: Boolean,
    updateExistingTransactions: Boolean,
    existingTransactionCount: Int,
    viewModel: TransactionDetailViewModel,
    accountPrimaryCurrency: String,
    convertedAmount: BigDecimal?,
    splits: List<SplitItem>,
    showSplitEditor: Boolean,
    hasSplits: Boolean,
    loan: LoanEntity?,
    onNavigateToLoanDetail: (Long) -> Unit,
    onUnmarkLoanClick: () -> Unit,
    accountProfileId: Long?,
    hazeState: HazeState,
    towardGoals: @Composable () -> Unit,
    splitWith: @Composable () -> Unit,
    transactionLocation: com.pennywiseai.tracker.data.database.entity.TransactionLocationEntity? = null,
    isIncomeHiddenByDefault: Boolean = false,
    duplicateCount: Int = 0,
    onSeeDuplicates: () -> Unit = {},
    onUnlockIncome: () -> Unit = {},
    onReimbursableClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val scrollState = rememberScrollState()
    val isDark = isDarkTheme()
    val typeColor = remember(transaction.transactionType, isDark) {
        when (transaction.transactionType) {
            TransactionType.INCOME -> if (isDark) income_dark else income_light
            TransactionType.EXPENSE -> if (isDark) expense_dark else expense_light
            TransactionType.CREDIT -> if (isDark) credit_dark else credit_light
            TransactionType.TRANSFER -> if (isDark) transfer_dark else transfer_light
            TransactionType.INVESTMENT -> if (isDark) investment_dark else investment_light
        }
    }
    val (ambientColor, _) = remember(typeColor, isDark) { tonal(typeColor, isDark) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Ambient glow header wash (smooth scroll-driven fade & parallax) — dark theme only
        if (isDark) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(300.dp)
                    .graphicsLayer {
                        val progress = (scrollState.value / 600f).coerceIn(0f, 1f)
                        alpha = (1f - progress * 0.9f)
                        translationY = -scrollState.value * 0.35f
                    }
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                ambientColor.copy(alpha = 0.35f),
                                ambientColor.copy(alpha = 0.12f),
                                Color.Transparent
                            )
                        )
                    )
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(hazeState)
                .imePadding()
                .overScrollVertical()
                .verticalScroll(scrollState)
                .padding(horizontal = Dimensions.Padding.content)
                .padding(top = Spacing.sm, bottom = Dimensions.Padding.content)
        ) {
            if (isEditMode) {
                EditableTransactionHeader(
                    transaction = transaction,
                    viewModel = viewModel
                )

                Spacer(modifier = Modifier.height(Spacing.lg))

                EditableExtractedInfoCard(
                    transaction = transaction,
                    applyToAllFromMerchant = applyToAllFromMerchant,
                    updateExistingTransactions = updateExistingTransactions,
                    existingTransactionCount = existingTransactionCount,
                    accountProfileId = accountProfileId,
                    viewModel = viewModel,
                    splits = splits,
                    showSplitEditor = showSplitEditor
                )

            } else {
                TransactionReceipt(
                    transaction = transaction,
                    primaryCurrency = accountPrimaryCurrency,
                    convertedAmount = convertedAmount,
                    viewModel = viewModel,
                    splits = splits,
                    hasSplits = hasSplits,
                    loan = loan,
                    onNavigateToLoanDetail = onNavigateToLoanDetail,
                    onUnmarkLoanClick = onUnmarkLoanClick,
                    accountProfileId = accountProfileId,
                    towardGoals = towardGoals,
                    splitWith = splitWith,
                    transactionLocation = transactionLocation,
                    isIncomeHiddenByDefault = isIncomeHiddenByDefault,
                    duplicateCount = duplicateCount,
                    onSeeDuplicates = onSeeDuplicates,
                    onUnlockIncome = onUnlockIncome,
                    onReimbursableClick = onReimbursableClick
                )
            }
        }
    }
}

// ==================== Clean detail read-only view ====================

@Composable
private fun TransactionReceipt(
    transaction: TransactionEntity,
    primaryCurrency: String,
    convertedAmount: BigDecimal?,
    viewModel: TransactionDetailViewModel,
    splits: List<SplitItem>,
    hasSplits: Boolean,
    loan: LoanEntity?,
    onNavigateToLoanDetail: (Long) -> Unit,
    onUnmarkLoanClick: () -> Unit,
    accountProfileId: Long? = null,
    towardGoals: @Composable () -> Unit = {},
    splitWith: @Composable () -> Unit = {},
    transactionLocation: com.pennywiseai.tracker.data.database.entity.TransactionLocationEntity? = null,
    isIncomeHiddenByDefault: Boolean = false,
    duplicateCount: Int = 0,
    onSeeDuplicates: () -> Unit = {},
    onUnlockIncome: () -> Unit = {},
    onReimbursableClick: () -> Unit = {}
) {
    val isDark = isDarkTheme()
    val context = LocalContext.current
    val typeColor = when (transaction.transactionType) {
        TransactionType.INCOME -> if (isDark) income_dark else income_light
        TransactionType.EXPENSE -> if (isDark) expense_dark else expense_light
        TransactionType.CREDIT -> if (isDark) credit_dark else credit_light
        TransactionType.TRANSFER -> if (isDark) transfer_dark else transfer_light
        TransactionType.INVESTMENT -> if (isDark) investment_dark else investment_light
    }
    val sign = when (transaction.transactionType) {
        TransactionType.INCOME -> "+"
        TransactionType.EXPENSE -> "-"
        TransactionType.CREDIT -> ""
        TransactionType.TRANSFER -> ""
        TransactionType.INVESTMENT -> ""
    }

    val sharedTransitionScope = LocalSharedTransitionScope.current
    val animatedVisibilityScope = LocalNavAnimatedVisibilityScope.current
    val linkedSummary by viewModel.linkedSummary.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle(emptyList())
    val allVisibleCategories by viewModel.allVisibleCategories.collectAsStateWithLifecycle()
    val availableAccounts by viewModel.availableAccounts.collectAsStateWithLifecycle(emptyList())
    val detailTags by viewModel.transactionTags.collectAsStateWithLifecycle()
    val allAvailableTags by viewModel.allTagNames.collectAsStateWithLifecycle()
    val receiptUri by viewModel.receiptUri.collectAsStateWithLifecycle()
    val allMerchants by viewModel.allMerchants.collectAsStateWithLifecycle(emptyList())
    val hasReceipt = receiptUri != null || transaction.receiptPath != null
    val isIncomeOrInvestment = transaction.transactionType == TransactionType.INCOME || transaction.transactionType == TransactionType.INVESTMENT
    val isIncomeMasked = isIncomeOrInvestment && AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault)

    var showAmountEditDialog by remember { mutableStateOf(false) }
    var showMerchantEditDialog by remember { mutableStateOf(false) }
    var showDateTimePicker by remember { mutableStateOf(false) }
    var showCategoryPicker by remember { mutableStateOf(false) }
    var showAccountPicker by remember { mutableStateOf(false) }
    var showTypePickerSheet by remember { mutableStateOf(false) }
    var pendingTypeChange by remember { mutableStateOf<TransactionType?>(null) }
    var pendingTransferCategory by remember { mutableStateOf<String?>(null) }
    var pendingTransferAutoApply by remember { mutableStateOf(false) }
    var pendingTransferSplits by remember { mutableStateOf<List<SplitItem>?>(null) }
    var showPendingTypeSplitSheet by remember { mutableStateOf(false) }
    var showTransferSetupSheet by remember { mutableStateOf(false) }
    var showSplitEditorSheet by remember { mutableStateOf(false) }
    var showTagEditorDialog by remember { mutableStateOf(false) }
    var showReceiptOptionsSheet by remember { mutableStateOf(false) }
    var showBudgetImpactSheet by remember { mutableStateOf(false) }
    var showTransferFromPicker by remember { mutableStateOf(false) }
    var showTransferToPicker by remember { mutableStateOf(false) }
    var showLocationEditDialog by remember { mutableStateOf(false) }

    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    val cameraLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.TakePicture()
    ) { success ->
        if (success) {
            pendingCameraUri?.let { viewModel.saveReceiptDirectly(it) }
        }
    }
    val galleryLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let { viewModel.saveReceiptDirectly(it) }
    }
    val pdfLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.saveReceiptDirectly(it) }
    }

    var isEditingDescription by remember { mutableStateOf(false) }
    var descriptionInputValue by remember(transaction.description) {
        val initial = transaction.description ?: ""
        mutableStateOf(TextFieldValue(initial, TextRange(initial.length)))
    }
    val descriptionFocusRequester = remember { FocusRequester() }

    var isEditingReference by remember { mutableStateOf(false) }
    var referenceInputValue by remember(transaction.reference) {
        val initial = transaction.reference ?: ""
        mutableStateOf(TextFieldValue(initial, TextRange(initial.length)))
    }
    val referenceFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(isEditingDescription) {
        if (isEditingDescription) {
            delay(100)
            descriptionFocusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    LaunchedEffect(isEditingReference) {
        if (isEditingReference) {
            delay(100)
            referenceFocusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {


        val currentCategoryEntity = remember(categories, transaction.category) {
            categories.find { it.name.equals(transaction.category, ignoreCase = true) }
        }
        val categoryColor = currentCategoryEntity?.color?.toColorOr(Color.Unspecified)
        val categoryEmoji = currentCategoryEntity?.icon?.takeIf { it.isNotBlank() }
        val context = LocalContext.current
        val isFrozenByPeriod by viewModel.isFrozenByPeriod.collectAsStateWithLifecycle()

        if (isFrozenByPeriod) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.tertiaryContainer
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(Spacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.txn_detail_frozen_period_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Text(
                            text = stringResource(R.string.txn_detail_frozen_period_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.85f)
                        )
                    }
                }
            }
        }

        if (transaction.duplicateOfId != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    Text(
                        text = stringResource(R.string.txn_detail_duplicate_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Button(
                        onClick = { viewModel.promoteAsMain() },
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.txn_detail_promote_as_main))
                    }
                    OutlinedButton(
                        onClick = { viewModel.markAsNonDuplicate() },
                        shapes = ButtonDefaults.shapes(),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.txn_detail_mark_non_duplicate))
                    }
                }
            }
        }

        // Prefer the user's saved alias (#583); else the contact-resolved
        // name when that toggle is on. The raw merchant is still what the
        // Edit field below renders so users can correct mis-detections.
        val merchantDisplay = LocalMerchantDisplay.current
        val currentAlias by viewModel.currentMerchantAlias.collectAsStateWithLifecycle()
        val rawMerchantName = currentAlias
            ?: merchantDisplay(transaction.merchantName)
            ?: transaction.merchantName
        val hasLinkedSummary = linkedSummary != null && linkedSummary!!.linkCount > 0
        val postHeroGap = if (duplicateCount > 0) Spacing.sm else Spacing.md

        Column(modifier = Modifier.fillMaxWidth()) {
            // ── Hero Header + Peeping Duplicate Button ──
            TransactionHeroSection(
                transaction = transaction,
                merchantDisplayName = rawMerchantName,
                typeColor = typeColor,
                sign = sign,
                primaryCurrency = primaryCurrency,
                convertedAmount = convertedAmount,
                categoryColor = categoryColor,
                categoryEmoji = categoryEmoji,
                hasSplits = hasSplits,
                splitCount = splits.size,
                loan = loan,
                linkedSummary = linkedSummary,
                isIncomeMasked = isIncomeMasked,
                duplicateCount = duplicateCount,
                onMerchantClick = {
                    if (isIncomeMasked) onUnlockIncome() else showMerchantEditDialog = true
                },
                onTypeClick = {
                    if (isIncomeMasked) onUnlockIncome() else showTypePickerSheet = true
                },
                onLoanClick = onNavigateToLoanDetail,
                onUnmarkLoanClick = onUnmarkLoanClick,
                onMarkAsLoanClick = { viewModel.showMarkAsLoanSheet() },
                onAmountClick = {
                    if (isIncomeMasked) onUnlockIncome() else showAmountEditDialog = true
                },
                onCategoryClick = {
                    if (isIncomeMasked) onUnlockIncome() else showCategoryPicker = true
                },
                onSeeDuplicates = onSeeDuplicates,
                onReimbursableClick = onReimbursableClick
            )

            Spacer(modifier = Modifier.height(postHeroGap))

            linkedSummary?.let { summary ->
                if (summary.linkCount > 0) {
                    LinkedTransactionSummaryCard(
                        transaction = transaction,
                        summary = summary,
                        isMasked = isIncomeMasked,
                        onClick = {
                            if (isIncomeMasked) {
                                onUnlockIncome()
                            } else {
                                viewModel.openLinkSheet()
                            }
                        }
                    )
                    Spacer(modifier = Modifier.height(Spacing.md))
                }
            }

            // ── Exclude from analytics (#451) ── placed above the detail rows so its
            // Switch never sits under the bottom-right floating action buttons.
            val isLinkedDuplicate = transaction.duplicateOfId != null
            ExcludeFromAnalyticsCard(
                isExcluded = transaction.excludedFromAnalytics,
                isLinkedDuplicate = isLinkedDuplicate,
                onClick = {
                    if (isLinkedDuplicate) {
                        android.widget.Toast.makeText(
                            context,
                            R.string.txn_detail_duplicate_cannot_include,
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    } else if (isIncomeMasked) {
                        onUnlockIncome()
                    } else {
                        viewModel.setExcludedFromAnalytics(!transaction.excludedFromAnalytics)
                    }
                }
            )
        }

        towardGoals()

        splitWith()

        // ── Details Section ──
        Column(modifier = Modifier.fillMaxWidth()) {
            // Date & Time
            DetailInfoRow(
                icon = Icons.Default.CalendarToday,
                label = stringResource(R.string.txn_detail_label_date_time),
                value = if (isIncomeMasked) AmountPrivacy.MASK else transaction.dateTime.format(
                    AppDates.dateTimeFormatter(weekday = true)
                ),
                onClick = {
                    if (isIncomeMasked) {
                        onUnlockIncome()
                    } else {
                        showDateTimePicker = true
                    }
                }
            )



            // Account info helpers
            val isPrivacyLocked = AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault)
            fun isCash(bank: String?): Boolean = bank?.equals("Cash", ignoreCase = true) == true
            fun maskedLeg(account: String, bank: String?): String = when {
                (isIncomeMasked || isPrivacyLocked) && !isCash(bank) -> AmountPrivacy.MASK
                account.isBlank() -> bank ?: account
                account.length > 4 -> "*".repeat(account.length - 4) + account.takeLast(4)
                else -> account
            }

            val isTransfer = transaction.transactionType == TransactionType.TRANSFER ||
                (transaction.fromAccount != null && transaction.toAccount != null)

            // Bank / Account (or Transfer flow row for transfers)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            if (isTransfer) {
                TransferFlowRow(
                    fromValue = maskedLeg(transaction.fromAccount ?: "", transaction.fromBankName),
                    toValue = maskedLeg(transaction.toAccount ?: "", transaction.toBankName),
                    onFromClick = {
                        if (isIncomeMasked) onUnlockIncome() else showTransferFromPicker = true
                    },
                    onToClick = {
                        if (isIncomeMasked) onUnlockIncome() else showTransferToPicker = true
                    }
                )
            } else {
                val isCashAcc = isCash(transaction.bankName)
                val accountDisplay = when {
                    (isIncomeMasked || isPrivacyLocked) && !isCashAcc -> AmountPrivacy.MASK
                    else -> transaction.accountNumber?.takeIf { it.isNotBlank() }?.let {
                        val bankPart = transaction.bankName?.takeIf { b -> b.isNotBlank() }
                        val masked = if (it.length > 4) "*".repeat(it.length - 4) + it.takeLast(4) else it
                        if (bankPart != null) "$bankPart ($masked)" else masked
                    } ?: transaction.bankName ?: stringResource(R.string.txn_detail_pick_account_title)
                }

                DetailInfoRow(
                    icon = Icons.Default.AccountBalance,
                    label = stringResource(R.string.txn_detail_label_bank),
                    value = accountDisplay,
                    onClick = {
                        if (isIncomeMasked || (isPrivacyLocked && !isCashAcc)) {
                            onUnlockIncome()
                        } else {
                            showAccountPicker = true
                        }
                    }
                )
            }

            // Tags (moved above Description)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            DetailInfoRow(
                icon = Icons.Default.Sell,
                label = pluralStringResource(R.plurals.txn_detail_label_tags, detailTags.size),
                value = if (isIncomeMasked) AmountPrivacy.MASK else if (detailTags.isNotEmpty()) detailTags.joinToString(", ") else stringResource(R.string.txn_detail_add_tag_hint),
                onClick = {
                    if (isIncomeMasked) {
                        onUnlockIncome()
                    } else {
                        showTagEditorDialog = true
                    }
                }
            )

            // Description
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            if (isEditingDescription) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.xs, vertical = Spacing.xs),
                    verticalAlignment = Alignment.Top
                ) {
                    OutlinedTextField(
                        value = descriptionInputValue,
                        onValueChange = { descriptionInputValue = it },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(descriptionFocusRequester),
                        label = { Text(stringResource(R.string.txn_detail_label_description)) },
                        minLines = 3,
                        maxLines = 6,
                        singleLine = false,
                        keyboardOptions = KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Default),
                        trailingIcon = {
                            Column(
                                verticalArrangement = Arrangement.Top,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                IconButton(onClick = {
                                    viewModel.saveDescriptionDirectly(descriptionInputValue.text)
                                    isEditingDescription = false
                                }) {
                                    Icon(Icons.Default.Check, contentDescription = "Save", tint = MaterialTheme.colorScheme.primary)
                                }
                                IconButton(onClick = {
                                    val initial = transaction.description ?: ""
                                    descriptionInputValue = TextFieldValue(initial, TextRange(initial.length))
                                    isEditingDescription = false
                                }) {
                                    Icon(Icons.Default.Close, contentDescription = "Cancel")
                                }
                            }
                        }
                    )
                }
            } else {
                val descValue = when {
                    isIncomeMasked -> AmountPrivacy.MASK
                    else -> transaction.description?.let { CurrencyFormatter.maskAmountsIn(it) }
                        ?: stringResource(R.string.txn_detail_add_note)
                }
                DetailInfoRow(
                    icon = Icons.Default.Description,
                    label = stringResource(R.string.txn_detail_label_description),
                    value = descValue,
                    onClick = {
                        if (isIncomeMasked) {
                            onUnlockIncome()
                        } else {
                            val initial = transaction.description ?: ""
                            descriptionInputValue = TextFieldValue(initial, TextRange(initial.length))
                            isEditingDescription = true
                        }
                    }
                )
            }

            // Recurring
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            DetailInfoRow(
                icon = Icons.Default.Repeat,
                label = stringResource(R.string.txn_detail_label_status),
                value = if (isIncomeMasked) AmountPrivacy.MASK else if (transaction.isRecurring) stringResource(R.string.txn_detail_status_recurring) else stringResource(R.string.txn_detail_status_one_time),
                onClick = {
                    if (isIncomeMasked) {
                        onUnlockIncome()
                    } else {
                        viewModel.saveRecurringDirectly(!transaction.isRecurring)
                    }
                }
            )

            // Applied rules (#1816)
            val appliedRules by viewModel.appliedRules.collectAsStateWithLifecycle()
            if (appliedRules.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                DetailInfoRow(
                    icon = Icons.Default.AutoFixHigh,
                    label = pluralStringResource(R.plurals.txn_detail_label_rules, appliedRules.size),
                    value = if (isIncomeMasked) AmountPrivacy.MASK else appliedRules.joinToString(", "),
                    onClick = null
                )
            }

            // Classification
            val effectiveProfileId = transaction.profileId ?: accountProfileId
            val isEffectivelyBusiness = effectiveProfileId == ProfileEntity.BUSINESS_ID
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            DetailInfoRow(
                icon = if (isEffectivelyBusiness) Icons.Default.Business else Icons.Default.Person,
                label = stringResource(R.string.txn_detail_label_classification),
                value = if (isIncomeMasked) AmountPrivacy.MASK else if (isEffectivelyBusiness) stringResource(R.string.txn_detail_business) else stringResource(R.string.txn_detail_personal),
                onClick = {
                    if (isIncomeMasked) {
                        onUnlockIncome()
                    } else {
                        viewModel.saveClassificationDirectly(!isEffectivelyBusiness)
                    }
                }
            )

            // Budget Impact for Income
            if (transaction.transactionType == TransactionType.INCOME) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                val budgetImpactDesc = when (transaction.budgetImpactType) {
                    null -> stringResource(R.string.txn_detail_budget_impact_none)
                    BudgetImpactType.DEDUCT_SPENT -> "Deduct Spent (${transaction.budgetCategory ?: "Refund"})"
                    BudgetImpactType.ADD_TO_LIMIT -> stringResource(R.string.txn_detail_budget_impact_extra)
                }
                DetailInfoRow(
                    icon = Icons.Default.Savings,
                    label = stringResource(R.string.txn_detail_budget_impact),
                    value = if (isIncomeMasked) AmountPrivacy.MASK else budgetImpactDesc,
                    onClick = {
                        if (isIncomeMasked) {
                            onUnlockIncome()
                        } else {
                            showBudgetImpactSheet = true
                        }
                    }
                )
            }

            // Balance
            transaction.balanceAfter?.let {
                val accountCurrency by viewModel.accountCurrency.collectAsStateWithLifecycle()
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                DetailInfoRow(
                    icon = Icons.Default.AccountBalanceWallet,
                    label = stringResource(R.string.txn_detail_label_balance),
                    value = CurrencyFormatter.formatCurrency(it, accountCurrency ?: transaction.currency)
                )
            }

            // Bank balance vs. ledger prediction (#734/#135): surface the gap and
            // offer to record it as an untracked transaction.
            val discrepancy by viewModel.balanceDiscrepancy.collectAsStateWithLifecycle()
            discrepancy?.let { d ->
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                DetailInfoRow(
                    icon = Icons.Default.Warning,
                    label = stringResource(R.string.txn_detail_label_balance_mismatch),
                    value = stringResource(
                        R.string.txn_detail_balance_mismatch_value,
                        CurrencyFormatter.formatCurrency(d.delta.abs(), d.currency),
                        CurrencyFormatter.formatCurrency(d.expected, d.currency)
                    )
                )
                val adding by viewModel.isAddingAdjustment.collectAsStateWithLifecycle()
                var showAdjustmentSheet by rememberSaveable { mutableStateOf(false) }
                if (showAdjustmentSheet) {
                    BalanceAdjustmentSheet(
                        discrepancy = d,
                        viewModel = viewModel,
                        onDismiss = { showAdjustmentSheet = false }
                    )
                }
                TextButton(
                    onClick = {
                        if (isIncomeMasked) {
                            onUnlockIncome()
                        } else {
                            showAdjustmentSheet = true
                        }
                    },
                    enabled = !adding,
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(
                        stringResource(
                            if (d.delta.signum() < 0) R.string.txn_detail_add_untracked_expense
                            else R.string.txn_detail_add_untracked_income,
                            CurrencyFormatter.formatCurrency(d.delta.abs(), d.currency)
                        )
                    )
                }
            }

            // Reference number (prefer extracted reference, fallback to SMS sender)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            if (isEditingReference) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.xs, vertical = Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = referenceInputValue,
                        onValueChange = { referenceInputValue = it },
                        modifier = Modifier.weight(1f).focusRequester(referenceFocusRequester),
                        label = { Text(stringResource(R.string.txn_detail_label_reference)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                            onDone = {
                                viewModel.saveReferenceDirectly(referenceInputValue.text)
                                isEditingReference = false
                            }
                        ),
                        trailingIcon = {
                            Row {
                                IconButton(onClick = {
                                    viewModel.saveReferenceDirectly(referenceInputValue.text)
                                    isEditingReference = false
                                }) {
                                    Icon(Icons.Default.Check, contentDescription = "Save", tint = MaterialTheme.colorScheme.primary)
                                }
                                IconButton(onClick = {
                                    val initial = transaction.reference ?: ""
                                    referenceInputValue = TextFieldValue(initial, TextRange(initial.length))
                                    isEditingReference = false
                                }) {
                                    Icon(Icons.Default.Close, contentDescription = "Cancel")
                                }
                            }
                        }
                    )
                }
            } else {
                val referenceDisplay = when {
                    isIncomeMasked -> AmountPrivacy.MASK
                    else -> transaction.reference ?: transaction.smsSender ?: stringResource(R.string.txn_detail_add_reference)
                }
                DetailInfoRow(
                    icon = Icons.Default.Tag,
                    label = stringResource(R.string.txn_detail_label_reference),
                    value = referenceDisplay,
                    onClick = {
                        if (isIncomeMasked) {
                            onUnlockIncome()
                        } else {
                            val initial = transaction.reference ?: ""
                            referenceInputValue = TextFieldValue(initial, TextRange(initial.length))
                            isEditingReference = true
                        }
                    }
                )
            }

            // Receipt Row
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            val checkingDirectReceipt by viewModel.checkingReceipt.collectAsStateWithLifecycle()
            val directReceiptError by viewModel.receiptError.collectAsStateWithLifecycle()
            DetailInfoRow(
                icon = Icons.Default.Receipt,
                label = stringResource(R.string.txn_detail_receipt),
                value = when {
                    isIncomeMasked -> AmountPrivacy.MASK
                    checkingDirectReceipt -> stringResource(R.string.add_receipt_checking)
                    hasReceipt -> "1 attached"
                    else -> "+ Attach receipt"
                },
                onClick = {
                    if (isIncomeMasked) {
                        onUnlockIncome()
                    } else if (!checkingDirectReceipt) {
                        showReceiptOptionsSheet = true
                    }
                }
            )
            directReceiptError?.asString()?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs)
                )
            }

            // Location
            val isManual = transaction.smsBody == null
            if (transactionLocation != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                val mapsUrl = "https://maps.google.com/?q=${transactionLocation.latitude},${transactionLocation.longitude}"
                val ctx = LocalContext.current
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (isIncomeMasked) {
                                onUnlockIncome()
                            } else {
                                runCatching {
                                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(mapsUrl)))
                                }
                            }
                        }
                        .padding(vertical = Spacing.md),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Place,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(Dimensions.Icon.small)
                    )
                    Spacer(modifier = Modifier.width(Spacing.md))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.txn_detail_location_title),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (isIncomeMasked) AmountPrivacy.MASK else "%.4f, %.4f".format(java.util.Locale.US, transactionLocation.latitude, transactionLocation.longitude),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = stringResource(R.string.txn_detail_location_view_map),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (isManual) {
                        IconButton(onClick = {
                            if (isIncomeMasked) {
                                onUnlockIncome()
                            } else {
                                showLocationEditDialog = true
                            }
                        }) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = stringResource(R.string.txn_detail_location_edit),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(Dimensions.Icon.small)
                            )
                        }
                        IconButton(onClick = {
                            if (isIncomeMasked) {
                                onUnlockIncome()
                            } else {
                                viewModel.removeLocation()
                            }
                        }) {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
                                contentDescription = stringResource(R.string.txn_detail_location_remove),
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(Dimensions.Icon.small)
                            )
                        }
                    } else {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(Dimensions.Icon.small)
                        )
                    }
                }
            } else if (isManual) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                DetailInfoRow(
                    icon = Icons.Default.AddLocationAlt,
                    label = stringResource(R.string.txn_detail_location_title),
                    value = if (isIncomeMasked) AmountPrivacy.MASK else stringResource(R.string.txn_detail_location_add),
                    onClick = {
                        if (isIncomeMasked) {
                            onUnlockIncome()
                        } else {
                            showLocationEditDialog = true
                        }
                    }
                )
            }
        }

        if (showLocationEditDialog) {
            val context = LocalContext.current
            var showMapPicker by remember { mutableStateOf(false) }
            var showLocationPermissionRationaleDialog by remember { mutableStateOf(false) }
            var rawInput by remember {
                mutableStateOf(
                    if (transactionLocation != null) "%.5f, %.5f".format(java.util.Locale.US, transactionLocation.latitude, transactionLocation.longitude)
                    else ""
                )
            }
            var inputError by remember { mutableStateOf<String?>(null) }
            val invalidStr = stringResource(R.string.txn_detail_location_invalid)
            val unableToGetLocStr = stringResource(R.string.location_unable_to_get)

            fun populateCurrentLocation() {
                val coords = viewModel.getCurrentLocation()
                if (coords != null) {
                    rawInput = "%.5f, %.5f".format(java.util.Locale.US, coords.first, coords.second)
                    inputError = null
                } else {
                    inputError = unableToGetLocStr
                }
            }

            val locationPermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                contract = androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
            ) { _ ->
                if (hasForegroundLocationPermission(context)) {
                    populateCurrentLocation()
                } else {
                    showLocationPermissionRationaleDialog = true
                }
            }

            AlertDialog(
                onDismissRequest = { showLocationEditDialog = false },
                icon = { Icon(Icons.Default.Place, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                title = { Text(stringResource(R.string.txn_detail_location_dialog_title)) },
                text = {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(Spacing.md)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    if (hasForegroundLocationPermission(context)) {
                                        populateCurrentLocation()
                                    } else if (shouldShowForegroundLocationRationale(context.findFragmentActivity())) {
                                        showLocationPermissionRationaleDialog = true
                                    } else {
                                        locationPermissionLauncher.launch(FOREGROUND_LOCATION_PERMISSIONS)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                                Spacer(modifier = Modifier.width(Spacing.xs))
                                Text(stringResource(R.string.txn_detail_location_use_current))
                            }

                            OutlinedButton(
                                onClick = { showMapPicker = true },
                                modifier = Modifier.fillMaxWidth(),
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Icon(Icons.Default.Map, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                                Spacer(modifier = Modifier.width(Spacing.xs))
                                Text(stringResource(R.string.txn_detail_location_pick_on_map))
                            }
                        }

                        OutlinedTextField(
                            value = rawInput,
                            onValueChange = {
                                rawInput = it
                                inputError = null
                            },
                            label = { Text(stringResource(R.string.txn_detail_location_dialog_hint)) },
                            isError = inputError != null,
                            supportingText = inputError?.let { { Text(it) } },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val parsed = com.pennywiseai.tracker.utils.LocationUtils.parseCoordinates(rawInput)
                            if (parsed != null) {
                                viewModel.setLocation(parsed.first, parsed.second)
                                showLocationEditDialog = false
                            } else {
                                inputError = invalidStr
                            }
                        },
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.txn_detail_action_save))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { showLocationEditDialog = false },
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.txn_detail_action_cancel))
                    }
                }
            )

            if (showMapPicker) {
                val parsedCoords = com.pennywiseai.tracker.utils.LocationUtils.parseCoordinates(rawInput)
                com.pennywiseai.tracker.ui.components.MapPickerBottomSheet(
                    initialLatitude = parsedCoords?.first ?: transactionLocation?.latitude,
                    initialLongitude = parsedCoords?.second ?: transactionLocation?.longitude,
                    onLocationPicked = { lat, lng ->
                        rawInput = "%.5f, %.5f".format(java.util.Locale.US, lat, lng)
                        inputError = null
                    },
                    onDismiss = { showMapPicker = false }
                )
            }

            if (showLocationPermissionRationaleDialog) {
                LocationPermissionRationaleDialog(
                    onDismiss = { showLocationPermissionRationaleDialog = false }
                )
            }
        }

        // ── Receipt Section ──
        val receiptUri by viewModel.receiptUri.collectAsStateWithLifecycle()
        receiptUri?.let { uri ->
            val pdfIntent = remember(uri) { viewModel.pdfReceiptViewIntent() }
            var canOpen by remember(pdfIntent) { mutableStateOf(true) }
            LifecycleResumeEffect(pdfIntent) {
                canOpen = pdfIntent == null || pdfIntent.resolveActivity(context.packageManager) != null
                onPauseOrDispose { }
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(enabled = canOpen) {
                        if (pdfIntent == null) {
                            viewModel.showFullScreenReceipt()
                        } else {
                            try {
                                context.startActivity(pdfIntent)
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, R.string.txn_detail_receipt_no_pdf_app, Toast.LENGTH_SHORT).show()
                            } catch (_: SecurityException) {
                                Toast.makeText(context, R.string.txn_detail_receipt_no_pdf_app, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(12.dp)
            ) {
                Column(modifier = Modifier.padding(Spacing.md)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        Icon(
                            Icons.Default.Receipt,
                            contentDescription = null,
                            modifier = Modifier.size(Dimensions.Icon.medium),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = stringResource(R.string.txn_detail_receipt),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        if (canOpen) {
                            Text(
                                text = stringResource(R.string.txn_detail_receipt_tap_to_view),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(Spacing.sm))
                    ReceiptPreview(
                        uri = uri,
                        contentDescription = stringResource(R.string.txn_detail_receipt),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                    if (!canOpen) {
                        Spacer(modifier = Modifier.height(Spacing.sm))
                        Text(
                            text = stringResource(R.string.txn_detail_receipt_no_pdf_viewer),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        val receiptMissing by viewModel.receiptMissing.collectAsStateWithLifecycle()
        if (receiptUri == null && receiptMissing) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.medium
            ) {
                Row(
                    modifier = Modifier.padding(Spacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    Icon(
                        Icons.Default.Receipt,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.medium),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.txn_detail_receipt_missing),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // ── Split Breakdown ──
        if (hasSplits && splits.isNotEmpty()) {
            SplitBreakdownCard(
                splits = splits,
                currency = transaction.currency
            )
        }

        // ── SMS / Email Section ──
        if (!transaction.smsBody.isNullOrBlank()) {
            ExpandableSmsSection(
                smsBody = transaction.smsBody,
                isEmail = com.pennywiseai.tracker.data.manager.EmailChannelTag.isEmailSender(transaction.smsSender)
            )
        }

        if (showAmountEditDialog) {
            AmountEditDialog(
                initialAmount = transaction.amount,
                initialCurrency = transaction.currency,
                onConfirm = { newAmount, newCurrency ->
                    showAmountEditDialog = false
                    viewModel.saveAmountDirectly(newAmount, newCurrency)
                },
                onDismiss = { showAmountEditDialog = false }
            )
        }

        if (showTypePickerSheet) {
            TransactionTypePickerSheet(
                currentType = transaction.transactionType,
                onTypeSelected = { newType ->
                    showTypePickerSheet = false
                    if (newType == transaction.transactionType) return@TransactionTypePickerSheet
                    if (newType == TransactionType.TRANSFER) {
                        if (transaction.fromAccount != null && transaction.toAccount != null) {
                            viewModel.changeTypePreservingSplits(
                                newType,
                                transaction.fromBankName,
                                transaction.fromAccount,
                                transaction.toBankName,
                                transaction.toAccount
                            )
                        } else {
                            showTransferSetupSheet = true
                        }
                    } else {
                        val targetCats = allVisibleCategories.forTransactionType(newType).map { it.name }
                        val isSupported = if (hasSplits && splits.isNotEmpty()) {
                            splits.all { it.category in targetCats }
                        } else {
                            transaction.category in targetCats
                        }

                        if (isSupported) {
                            viewModel.changeTypePreservingSplits(newType)
                        } else {
                            // Category / splits are NOT supported by newType!
                            // Do not change transaction type yet; prompt user to pick category first.
                            pendingTypeChange = newType
                        }
                    }
                },
                onDismiss = { showTypePickerSheet = false }
            )
        }

        if (pendingTypeChange != null && !showPendingTypeSplitSheet) {
            val targetType = pendingTypeChange!!
            val candidateCategories = allVisibleCategories.forTransactionType(targetType)
            QuickCategoryPickerSheet(
                currentCategory = "",
                categories = candidateCategories,
                onCategorySelected = { },
                autoApplyMerchant = transaction.merchantName,
                onCategorySelectedWithAutoApply = { newCat, autoApply ->
                    val chosenType = pendingTypeChange
                    pendingTypeChange = null
                    if (chosenType != null) {
                        if (chosenType == TransactionType.TRANSFER && (transaction.fromAccount == null || transaction.toAccount == null)) {
                            pendingTransferCategory = newCat
                            pendingTransferAutoApply = autoApply
                            showTransferSetupSheet = true
                        } else {
                            viewModel.changeTypeWithCategory(
                                newType = chosenType,
                                newCategory = newCat,
                                fromBank = transaction.fromBankName,
                                fromAccount = transaction.fromAccount,
                                toBank = transaction.toBankName,
                                toAccount = transaction.toAccount,
                                autoApplyToAll = autoApply
                            )
                        }
                    }
                },
                onSplitSelected = {
                    showPendingTypeSplitSheet = true
                },
                isSplit = false,
                onDismiss = {
                    // Revert / cancel: do NOT change transaction type.
                    pendingTypeChange = null
                }
            )
        }

        if (pendingTypeChange != null && showPendingTypeSplitSheet) {
            val targetType = pendingTypeChange!!
            val candidateCategoryNames = allVisibleCategories.forTransactionType(targetType).map { it.name }
            val firstCat = candidateCategoryNames.firstOrNull() ?: ""
            val secondCat = candidateCategoryNames.firstOrNull { it != firstCat } ?: firstCat
            val half = (transaction.amount / BigDecimal(2)).setScale(2, java.math.RoundingMode.HALF_UP)
            val remaining = transaction.amount - half
            val initialProposedSplits = listOf(
                SplitItem(id = 0, category = firstCat, amount = half),
                SplitItem(id = 0, category = secondCat, amount = remaining)
            )

            com.pennywiseai.tracker.ui.components.SplitEditorModalSheet(
                transaction = transaction,
                initialSplits = initialProposedSplits,
                availableCategories = candidateCategoryNames,
                onSave = { updatedSplits ->
                    val chosenType = pendingTypeChange
                    showPendingTypeSplitSheet = false
                    pendingTypeChange = null
                    if (chosenType != null) {
                        if (chosenType == TransactionType.TRANSFER && (transaction.fromAccount == null || transaction.toAccount == null)) {
                            pendingTransferSplits = updatedSplits
                            showTransferSetupSheet = true
                        } else {
                            viewModel.changeTypeWithSplits(
                                newType = chosenType,
                                splits = updatedSplits,
                                defaultCategory = firstCat,
                                fromBank = transaction.fromBankName,
                                fromAccount = transaction.fromAccount,
                                toBank = transaction.toBankName,
                                toAccount = transaction.toAccount
                            )
                        }
                    }
                },
                onDismiss = {
                    showPendingTypeSplitSheet = false
                    pendingTypeChange = null
                }
            )
        }

        if (showTransferSetupSheet) {
            TransferSetupSheet(
                accounts = availableAccounts,
                initialFromBank = transaction.fromBankName ?: transaction.bankName,
                initialFromAccount = transaction.fromAccount ?: transaction.accountNumber,
                initialToBank = transaction.toBankName,
                initialToAccount = transaction.toAccount,
                onConfirm = { fromB, fromA, toB, toA ->
                    showTransferSetupSheet = false
                    val chosenCat = pendingTransferCategory
                    val chosenSplits = pendingTransferSplits
                    val chosenAutoApply = pendingTransferAutoApply
                    pendingTransferCategory = null
                    pendingTransferSplits = null
                    pendingTransferAutoApply = false
                    if (chosenSplits != null) {
                        viewModel.changeTypeWithSplits(
                            newType = TransactionType.TRANSFER,
                            splits = chosenSplits,
                            defaultCategory = availableAccounts.firstOrNull()?.let { "Transfer" } ?: "Others",
                            fromBank = fromB,
                            fromAccount = fromA,
                            toBank = toB,
                            toAccount = toA
                        )
                    } else if (chosenCat != null) {
                        viewModel.changeTypeWithCategory(
                            newType = TransactionType.TRANSFER,
                            newCategory = chosenCat,
                            fromBank = fromB,
                            fromAccount = fromA,
                            toBank = toB,
                            toAccount = toA,
                            autoApplyToAll = chosenAutoApply
                        )
                    } else {
                        viewModel.changeTypePreservingSplits(TransactionType.TRANSFER, fromB, fromA, toB, toA)
                    }
                },
                onDismiss = {
                    showTransferSetupSheet = false
                    pendingTransferCategory = null
                    pendingTransferSplits = null
                    pendingTransferAutoApply = false
                }
            )
        }

        if (showTransferFromPicker) {
            AccountPickerSheet(
                accounts = availableAccounts,
                currentBank = transaction.fromBankName,
                currentAccount = transaction.fromAccount,
                onAccountSelected = { bank, acct ->
                    showTransferFromPicker = false
                    viewModel.saveTransferAccountsDirectly(bank, acct, transaction.toBankName, transaction.toAccount)
                },
                onDismiss = { showTransferFromPicker = false },
                isIncomeHiddenByDefault = isIncomeHiddenByDefault,
                onUnlock = onUnlockIncome
            )
        }

        if (showTransferToPicker) {
            AccountPickerSheet(
                accounts = availableAccounts,
                currentBank = transaction.toBankName,
                currentAccount = transaction.toAccount,
                onAccountSelected = { bank, acct ->
                    showTransferToPicker = false
                    viewModel.saveTransferAccountsDirectly(transaction.fromBankName, transaction.fromAccount, bank, acct)
                },
                onDismiss = { showTransferToPicker = false },
                isIncomeHiddenByDefault = isIncomeHiddenByDefault,
                onUnlock = onUnlockIncome
            )
        }

        if (showSplitEditorSheet) {
            val effAmt = linkedSummary?.let { summary ->
                when (transaction.transactionType) {
                    TransactionType.INCOME -> summary.netIncome(transaction.amount)
                    TransactionType.EXPENSE, TransactionType.CREDIT -> summary.netExpense(transaction.amount).coerceAtLeast(BigDecimal.ZERO)
                    else -> transaction.amount
                }
            } ?: transaction.amount

            com.pennywiseai.tracker.ui.components.SplitEditorModalSheet(
                transaction = transaction,
                initialSplits = splits,
                availableCategories = allVisibleCategories.forTransactionType(transaction.transactionType).map { it.name },
                effectiveAmount = effAmt,
                onSave = { updatedSplits ->
                    showSplitEditorSheet = false
                    viewModel.saveSplitsDirectly(updatedSplits)
                },
                onDismiss = { showSplitEditorSheet = false }
            )
        }

        if (showTagEditorDialog) {
            val isExpenseOrCredit = transaction.transactionType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)
            val catDefaultTag = allVisibleCategories.firstOrNull { it.name == transaction.category }?.defaultTag ?: "WANTS"
            TagEditorDialog(
                initialTags = detailTags,
                allAvailableTags = allAvailableTags,
                isExpenseOrCredit = isExpenseOrCredit,
                categoryDefaultTag = catDefaultTag,
                onConfirm = { updatedTags ->
                    showTagEditorDialog = false
                    viewModel.saveTagsDirectly(updatedTags)
                },
                onDismiss = { showTagEditorDialog = false }
            )
        }

        if (showReceiptOptionsSheet) {
            ReceiptOptionsSheet(
                hasReceipt = hasReceipt,
                onViewReceipt = {
                    val pdfIntent = viewModel.pdfReceiptViewIntent()
                    if (pdfIntent != null) {
                        try {
                            context.startActivity(pdfIntent)
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, R.string.txn_detail_receipt_no_pdf_app, Toast.LENGTH_SHORT).show()
                        } catch (_: SecurityException) {
                            Toast.makeText(context, R.string.txn_detail_receipt_no_pdf_app, Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        viewModel.showFullScreenReceipt()
                    }
                },
                onTakePhoto = {
                    val uri = viewModel.createCameraUri()
                    pendingCameraUri = uri
                    cameraLauncher.launch(uri)
                },
                onChooseFromGallery = {
                    galleryLauncher.launch("image/*")
                },
                onChoosePdf = {
                    try {
                        pdfLauncher.launch(arrayOf(ReceiptManager.PDF_MIME))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, R.string.add_receipt_no_app, Toast.LENGTH_SHORT).show()
                    }
                },
                onRemoveReceipt = {
                    viewModel.removeReceiptDirectly()
                },
                onDismiss = { showReceiptOptionsSheet = false }
            )
        }

        if (showBudgetImpactSheet) {
            BudgetImpactPickerSheet(
                currentImpact = transaction.budgetImpactType,
                currentCategory = transaction.budgetCategory,
                availableCategories = categories.map { it.name },
                onSelect = { impactType, category ->
                    showBudgetImpactSheet = false
                    viewModel.saveBudgetImpactDirectly(impactType, category)
                },
                onDismiss = { showBudgetImpactSheet = false }
            )
        }

        if (showMerchantEditDialog) {
            val currentAlias by viewModel.currentMerchantAlias.collectAsStateWithLifecycle()
            MerchantEditDialog(
                initialName = transaction.merchantName,
                initialAlias = currentAlias ?: "",
                merchantSuggestions = allMerchants,
                onConfirm = { name, alias, applyToAll ->
                    showMerchantEditDialog = false
                    viewModel.saveMerchantDirectly(name, alias.ifBlank { null }, applyToAll)
                },
                onDismiss = { showMerchantEditDialog = false }
            )
        }

        if (showDateTimePicker) {
            SeamlessDateTimePicker(
                initialDateTime = transaction.dateTime,
                onDateTimeSelected = { newDateTime ->
                    showDateTimePicker = false
                    viewModel.saveDateTimeDirectly(newDateTime)
                },
                onDismiss = { showDateTimePicker = false }
            )
        }

        if (showCategoryPicker) {
            QuickCategoryPickerSheet(
                transaction = transaction,
                categories = allVisibleCategories,
                onCategorySelected = { newCat, autoApply ->
                    showCategoryPicker = false
                    viewModel.saveCategoryDirectly(newCat, autoApply)
                },
                onSplitSelected = {
                    showCategoryPicker = false
                    val effAmt = linkedSummary?.let { summary ->
                        when (transaction.transactionType) {
                            TransactionType.INCOME -> summary.netIncome(transaction.amount)
                            TransactionType.EXPENSE, TransactionType.CREDIT -> summary.netExpense(transaction.amount).coerceAtLeast(BigDecimal.ZERO)
                            else -> transaction.amount
                        }
                    } ?: transaction.amount

                    if (effAmt <= BigDecimal.ZERO) {
                        android.widget.Toast.makeText(context, context.getString(R.string.txn_link_cannot_split_zero_effective), android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        showSplitEditorSheet = true
                    }
                },
                isSplit = hasSplits && splits.isNotEmpty(),
                onDismiss = { showCategoryPicker = false }
            )
        }

        if (showAccountPicker) {
            AccountPickerSheet(
                accounts = availableAccounts,
                currentBank = transaction.bankName,
                currentAccount = transaction.accountNumber,
                onAccountSelected = { bank, acct ->
                    showAccountPicker = false
                    viewModel.saveAccountDirectly(bank, acct)
                },
                onDismiss = { showAccountPicker = false },
                isIncomeHiddenByDefault = isIncomeHiddenByDefault,
                onUnlock = onUnlockIncome
            )
        }
    }
}

@Composable
private fun DetailInfoRow(
    icon: ImageVector,
    label: String,
    value: String,
    onClick: (() -> Unit)? = null
) {
    val rowModifier = Modifier
        .fillMaxWidth()
        .then(
            if (onClick != null) {
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onClick)
            } else Modifier
        )
        .padding(horizontal = Spacing.xs, vertical = Spacing.sm)

    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            icon,
            contentDescription = null,
            modifier = Modifier.size(Dimensions.Icon.medium),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (onClick != null) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            )
        }
    }
}

@Composable
private fun AmountEditDialog(
    initialAmount: BigDecimal,
    initialCurrency: String,
    onConfirm: (amount: BigDecimal, currency: String) -> Unit,
    onDismiss: () -> Unit
) {
    val initialStr = initialAmount.stripTrailingZeros().toPlainString()
    var amountValue by remember {
        mutableStateOf(TextFieldValue(initialStr, TextRange(0, initialStr.length)))
    }
    var selectedCurrency by remember { mutableStateOf(initialCurrency) }
    var hasError by remember { mutableStateOf(false) }
    val amountFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val decimalComma = rememberDecimalComma()
    var amountFocused by remember { mutableStateOf(false) }
    val amountHint = amountSumHint(amountValue.text, selectedCurrency)

    LaunchedEffect(Unit) {
        delay(100)
        amountFocusRequester.requestFocus()
        keyboardController?.show()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            decorFitsSystemWindows = false,
            usePlatformDefaultWidth = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = Spacing.lg, vertical = Spacing.xl),
            contentAlignment = Alignment.TopCenter
        ) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss
                    )
            )
            Surface(
                shape = AlertDialogDefaults.shape,
                color = AlertDialogDefaults.containerColor,
                tonalElevation = AlertDialogDefaults.TonalElevation,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp)
                    .padding(top = Spacing.lg)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(Spacing.lg),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    Text(
                        text = stringResource(R.string.txn_detail_edit_amount_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = AlertDialogDefaults.titleContentColor
                    )
                    Spacer(modifier = Modifier.height(Spacing.xxs))
                    CurrencyDropdown(
                        selectedCurrency = selectedCurrency,
                        onCurrencySelected = { selectedCurrency = it },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = amountValue,
                        onValueChange = { input ->
                            val cleaned = normalizeAmount(
                                input.text,
                                CurrencyFormatter.fractionDigits(selectedCurrency),
                                decimalComma,
                                before = amountValue.text
                            )
                            if (cleaned != null) {
                                amountValue = if (cleaned == input.text) input else input.copy(text = cleaned, selection = TextRange(cleaned.length))
                                hasError = false
                            }
                        },
                        label = { Text("Amount ($selectedCurrency)") },
                        singleLine = true,
                        isError = hasError || amountHint?.isError == true,
                        supportingText = amountHint?.let { h ->
                            {
                                Text(
                                    text = h.text,
                                    color = if (h.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Decimal,
                            imeAction = androidx.compose.ui.text.input.ImeAction.Done
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { amountFocused = it.isFocused }
                            .focusRequester(amountFocusRequester)
                    )
                    if (amountFocused) {
                        AmountKeyboardBar(
                            onOperator = { op ->
                                val next = AmountInput.append(amountValue.text, op)
                                amountValue = TextFieldValue(next, TextRange(next.length))
                                hasError = false
                            },
                            onEquals = {
                                AmountInput.fold(amountValue.text, CurrencyFormatter.fractionDigits(selectedCurrency))?.let { folded ->
                                    amountValue = TextFieldValue(folded, TextRange(folded.length))
                                }
                            },
                            onDone = {
                                AmountInput.fold(amountValue.text, CurrencyFormatter.fractionDigits(selectedCurrency))?.let { folded ->
                                    amountValue = TextFieldValue(folded, TextRange(folded.length))
                                }
                                focusManager.clearFocus()
                            }
                        )
                    }
                    if (hasError) {
                        Text(
                            text = "Please enter a valid amount greater than 0",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Spacer(modifier = Modifier.height(Spacing.xs))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.txn_detail_action_cancel))
                        }
                        Spacer(modifier = Modifier.width(Spacing.xs))
                        TextButton(
                            onClick = {
                                val parsed = AmountInput.value(amountValue.text, CurrencyFormatter.fractionDigits(selectedCurrency))
                                if (parsed != null && parsed > BigDecimal.ZERO) {
                                    onConfirm(parsed, selectedCurrency)
                                } else {
                                    hasError = true
                                }
                            },
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Text(stringResource(R.string.txn_detail_action_ok))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MerchantEditDialog(
    initialName: String,
    initialAlias: String,
    merchantSuggestions: List<String> = emptyList(),
    onConfirm: (name: String, alias: String, applyToAll: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var nameValue by remember {
        mutableStateOf(TextFieldValue(initialName, TextRange(initialName.length)))
    }
    var aliasValue by remember {
        mutableStateOf(TextFieldValue(initialAlias, TextRange(initialAlias.length)))
    }
    var applyToAll by remember { mutableStateOf(false) }
    var hasError by remember { mutableStateOf(false) }
    var showSuggestions by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    val filteredSuggestions = remember(nameValue.text, merchantSuggestions) {
        val q = nameValue.text.trim()
        if (q.isEmpty()) emptyList()
        else merchantSuggestions
            .filter { it.isNotBlank() && it.contains(q, ignoreCase = true) && !it.equals(q, ignoreCase = true) }
            .distinct()
            .take(6)
    }

    LaunchedEffect(Unit) {
        delay(100)
        focusRequester.requestFocus()
        keyboardController?.show()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.txn_detail_edit_merchant_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                ExposedDropdownMenuBox(
                    expanded = showSuggestions && filteredSuggestions.isNotEmpty(),
                    onExpandedChange = { showSuggestions = it }
                ) {
                    OutlinedTextField(
                        value = nameValue,
                        onValueChange = {
                            nameValue = it
                            hasError = false
                            showSuggestions = true
                        },
                        label = { Text(stringResource(R.string.txn_detail_field_merchant)) },
                        singleLine = true,
                        isError = hasError,
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable)
                            .focusRequester(focusRequester)
                    )
                    ExposedDropdownMenu(
                        expanded = showSuggestions && filteredSuggestions.isNotEmpty(),
                        onDismissRequest = { showSuggestions = false }
                    ) {
                        filteredSuggestions.forEach { suggestion ->
                            DropdownMenuItem(
                                text = { Text(suggestion) },
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.History,
                                        contentDescription = null,
                                        modifier = Modifier.size(Dimensions.Icon.small)
                                    )
                                },
                                onClick = {
                                    nameValue = TextFieldValue(suggestion, TextRange(suggestion.length))
                                    showSuggestions = false
                                }
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = aliasValue,
                    onValueChange = { aliasValue = it },
                    label = { Text(stringResource(R.string.txn_detail_field_alias)) },
                    placeholder = { Text(stringResource(R.string.txn_detail_field_alias_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { applyToAll = !applyToAll }
                        .padding(vertical = Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = applyToAll,
                        onCheckedChange = { applyToAll = it }
                    )
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(
                        text = stringResource(R.string.txn_detail_apply_category_to_merchant, nameValue.text.ifBlank { initialName }),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (nameValue.text.isNotBlank()) {
                        onConfirm(nameValue.text.trim(), aliasValue.text.trim(), applyToAll)
                    } else {
                        hasError = true
                    }
                },
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.txn_detail_action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.txn_detail_action_cancel))
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeamlessDateTimePicker(
    initialDateTime: LocalDateTime,
    onDateTimeSelected: (LocalDateTime) -> Unit,
    onDismiss: () -> Unit
) {
    var step by remember { mutableStateOf(0) } // 0: Date, 1: Time
    var selectedLocalDate by remember { mutableStateOf(initialDateTime.toLocalDate()) }

    val datePickerState = rememberDatePickerState(
        initialSelectedDateMillis = null
    )

    LaunchedEffect(datePickerState.selectedDateMillis) {
        val millis = datePickerState.selectedDateMillis
        if (millis != null) {
            val picked = java.time.Instant.ofEpochMilli(millis)
                .atZone(java.time.ZoneId.of("UTC"))
                .toLocalDate()
            selectedLocalDate = picked
            step = 1
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .wrapContentHeight()
                .padding(Spacing.sm),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(Spacing.md),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (step == 1) {
                        IconButton(onClick = { step = 0 }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to date")
                        }
                    } else {
                        Spacer(modifier = Modifier.size(48.dp))
                    }

                    Text(
                        text = if (step == 0) stringResource(R.string.txn_detail_select_date) else stringResource(R.string.txn_detail_select_time),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )

                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.txn_detail_close))
                    }
                }

                if (step == 0) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = Spacing.xs),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = {
                                selectedLocalDate = initialDateTime.toLocalDate()
                                step = 1
                            }
                        ) {
                            Text(stringResource(R.string.txn_detail_skip_to_time))
                        }
                    }

                    DatePicker(
                        state = datePickerState,
                        showModeToggle = false,
                        title = null,
                        headline = null,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    SeamlessTimePickerContent(
                        selectedDate = selectedLocalDate,
                        initialTime = initialDateTime.toLocalTime(),
                        onTimePicked = { pickedTime ->
                            onDateTimeSelected(selectedLocalDate.atTime(pickedTime))
                        },
                        onDismiss = onDismiss
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeamlessTimePickerContent(
    selectedDate: LocalDate,
    initialTime: LocalTime,
    onTimePicked: (LocalTime) -> Unit,
    onDismiss: () -> Unit
) {
    val timePickerState = rememberTimePickerState(
        initialHour = initialTime.hour,
        initialMinute = initialTime.minute,
        is24Hour = false
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Spacing.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        // "Keep original time..." pill
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.clickable {
                onTimePicked(initialTime)
            }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Icon(
                    Icons.Default.AccessTime,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Text(
                    text = "Keep original time (${initialTime.format(DateTimeFormatter.ofPattern("hh:mm a"))})",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }

        // Clock dial time picker with 1-minute granularity matching 5.png
        TimePicker(
            state = timePickerState
        )

        // Cancel and OK buttons matching 5.png
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Spacing.xs),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.txn_detail_action_cancel))
            }
            Spacer(modifier = Modifier.width(Spacing.xs))
            TextButton(
                onClick = {
                    onTimePicked(LocalTime.of(timePickerState.hour, timePickerState.minute))
                },
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.txn_detail_action_ok))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountPickerSheet(
    accounts: List<TransactionDetailViewModel.AccountInfo>,
    currentBank: String?,
    currentAccount: String?,
    onAccountSelected: (bankName: String?, accountNumber: String?) -> Unit,
    onDismiss: () -> Unit,
    isIncomeHiddenByDefault: Boolean = false,
    onUnlock: (() -> Unit)? = null
) {
    val isPrivacyLocked = AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault)
    val visibleAccounts = if (isPrivacyLocked) {
        accounts.filter { it.bankName.equals("Cash", ignoreCase = true) }
    } else {
        accounts
    }
    @Suppress("DEPRECATION")
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md)
                .padding(bottom = Spacing.xl)
                .verticalScroll(rememberScrollState())
        ) {
            Text(
                text = stringResource(R.string.txn_detail_pick_account_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = Spacing.md)
            )

            if (isPrivacyLocked && accounts.size > visibleAccounts.size && onUnlock != null) {
                OutlinedButton(
                    onClick = onUnlock,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = Spacing.sm),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.small)
                    )
                    Spacer(Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.income_privacy_prompt_title))
                }
            }

            for (account in visibleAccounts) {
                val isSelected = account.bankName.equals(currentBank, ignoreCase = true) &&
                    (account.accountLast4 == currentAccount || currentAccount.isNullOrBlank())

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = Spacing.xs)
                        .clickable {
                            onAccountSelected(account.bankName, account.accountLast4)
                        },
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.md, vertical = Spacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.md)
                    ) {
                        Icon(
                            imageVector = if (account.isCreditCard) Icons.Default.CreditCard else Icons.Default.AccountBalance,
                            contentDescription = null,
                            tint = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = account.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                            )
                            if (account.accountLast4.isNotBlank()) {
                                Text(
                                    text = "•••• ${account.accountLast4}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TransferFlowRow(
    fromValue: String,
    toValue: String,
    onFromClick: (() -> Unit)? = null,
    onToClick: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.xs, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Icon(
            Icons.Default.SwapHoriz,
            contentDescription = null,
            modifier = Modifier.size(Dimensions.Icon.medium),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            tonalElevation = 1.dp,
            modifier = Modifier.then(
                if (onFromClick != null) Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onFromClick) else Modifier
            )
        ) {
            Text(
                text = fromValue,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = Spacing.sm)
            )
        }

        Icon(
            Icons.AutoMirrored.Filled.ArrowForward,
            contentDescription = null,
            modifier = Modifier.size(Dimensions.Icon.small),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            tonalElevation = 1.dp,
            modifier = Modifier.then(
                if (onToClick != null) Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onToClick) else Modifier
            )
        ) {
            Text(
                text = toValue,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = Spacing.sm)
            )
        }
    }
}

@Composable
private fun ExpandableSmsSection(
    smsBody: String,
    isEmail: Boolean = false
) {
    var expanded by remember { mutableStateOf(false) }
    val showLabel = if (isEmail) stringResource(R.string.txn_detail_email_show) else stringResource(R.string.txn_detail_sms_show)
    val hideLabel = if (isEmail) stringResource(R.string.txn_detail_email_hide) else stringResource(R.string.txn_detail_sms_hide)

    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    Icon(
                        if (isEmail) Icons.Default.Email else Icons.AutoMirrored.Filled.Chat,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(Dimensions.Icon.small)
                    )
                    Text(
                        text = if (expanded) hideLabel else showLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(Dimensions.Icon.medium)
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn() + slideInVertically(),
                exit = fadeOut() + slideOutVertically()
            ) {
                val displayBody = CurrencyFormatter.maskAmountsIn(smsBody)
                val looksLikeHtml = isEmail && remember(displayBody) {
                    Regex(
                        """<\s*(?:html|body|table|tbody|tr|td|div|p|br|span|strong|b|em|a)\b[^>]*>""",
                        RegexOption.IGNORE_CASE
                    ).containsMatchIn(displayBody)
                }
                if (looksLikeHtml) {
                    val onSurfaceColor = MaterialTheme.colorScheme.onSurface
                    val textHex = remember(onSurfaceColor) {
                        val r = (onSurfaceColor.red * 255).toInt().coerceIn(0, 255)
                        val g = (onSurfaceColor.green * 255).toInt().coerceIn(0, 255)
                        val b = (onSurfaceColor.blue * 255).toInt().coerceIn(0, 255)
                        String.format("#%02X%02X%02X", r, g, b)
                    }
                    val htmlDocument = remember(displayBody, textHex) {
                        if (displayBody.contains("<html", ignoreCase = true)) {
                            displayBody
                        } else {
                            """
                            <!DOCTYPE html>
                            <html>
                            <head>
                            <meta name="viewport" content="width=device-width, initial-scale=1.0" />
                            <style>
                              body { margin: 0; padding: 0; color: $textHex; background: transparent; font-family: sans-serif; font-size: 13px; line-height: 1.45; word-wrap: break-word; }
                              table { max-width: 100%; border-collapse: collapse; }
                              img { display: none; }
                            </style>
                            </head>
                            <body>$displayBody</body>
                            </html>
                            """.trimIndent()
                        }
                    }
                    androidx.compose.ui.viewinterop.AndroidView(
                        factory = { ctx ->
                            android.webkit.WebView(ctx).apply {
                                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                                settings.apply {
                                    javaScriptEnabled = false
                                    loadsImagesAutomatically = false
                                    blockNetworkLoads = true
                                    allowFileAccess = false
                                    allowContentAccess = false
                                }
                            }
                        },
                        update = { webView ->
                            webView.loadDataWithBaseURL(null, htmlDocument, "text/html", "UTF-8", null)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 80.dp, max = 420.dp)
                            .padding(start = Spacing.md, end = Spacing.md, bottom = Spacing.md)
                    )
                } else {
                    Text(
                        text = displayBody,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = Spacing.md, end = Spacing.md, bottom = Spacing.md)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditableTransactionHeader(
    transaction: TransactionEntity,
    viewModel: TransactionDetailViewModel
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        // Amount and Currency
        val primaryCurrency by viewModel.primaryCurrency.collectAsStateWithLifecycle()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalAlignment = Alignment.Top
        ) {
            CurrencyDropdown(
                selectedCurrency = transaction.currency.ifEmpty { primaryCurrency },
                onCurrencySelected = { viewModel.updateCurrency(it) },
                modifier = Modifier.width(130.dp)
            )

            val editCurrency = transaction.currency.ifEmpty { primaryCurrency }
            var editAmountText by remember(transaction.id) {
                mutableStateOf(transaction.amount.stripTrailingZeros().toPlainString())
            }
            val editDecimalComma = rememberDecimalComma()
            val editAmountHint = amountSumHint(editAmountText, editCurrency)
            var editAmountFocused by remember { mutableStateOf(false) }
            val editFocusManager = androidx.compose.ui.platform.LocalFocusManager.current

            Column(modifier = Modifier.weight(1f)) {
                TextField(
                    value = editAmountText,
                    onValueChange = { raw ->
                        val cleaned = normalizeAmount(
                            raw,
                            CurrencyFormatter.fractionDigits(editCurrency),
                            editDecimalComma,
                            before = editAmountText
                        )
                        if (cleaned != null) {
                            editAmountText = cleaned
                            AmountInput.value(cleaned, CurrencyFormatter.fractionDigits(editCurrency))
                                ?.takeIf { it > BigDecimal.ZERO }
                                ?.let { viewModel.updateAmount(it.toPlainString()) }
                        }
                    },
                    label = { Text(stringResource(R.string.txn_detail_field_amount), fontWeight = FontWeight.SemiBold) },
                    textStyle = MaterialTheme.typography.headlineSmall,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    isError = editAmountHint?.isError == true,
                    supportingText = editAmountHint?.let { h ->
                        {
                            Text(
                                text = h.text,
                                color = if (h.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { editAmountFocused = it.isFocused },
                    shape = editFullShape,
                    colors = editFilledColors()
                )
                if (editAmountFocused) {
                    Spacer(Modifier.height(Spacing.xs))
                    AmountKeyboardBar(
                        onOperator = { op -> editAmountText = AmountInput.append(editAmountText, op) },
                        onEquals = {
                            AmountInput.fold(editAmountText, CurrencyFormatter.fractionDigits(editCurrency))?.let { folded ->
                                editAmountText = folded
                                viewModel.updateAmount(folded)
                            }
                        },
                        onDone = {
                            AmountInput.fold(editAmountText, CurrencyFormatter.fractionDigits(editCurrency))?.let { folded ->
                                editAmountText = folded
                                viewModel.updateAmount(folded)
                            }
                            editFocusManager.clearFocus()
                        }
                    )
                }
            }
        }

        // Merchant + Description (connected group)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(1.5.dp)
        ) {
            TextField(
                value = transaction.merchantName,
                onValueChange = { viewModel.updateMerchantName(it) },
                label = { Text(stringResource(R.string.txn_detail_field_merchant), fontWeight = FontWeight.SemiBold) },
                leadingIcon = {
                    BrandIcon(
                        merchantName = transaction.merchantName,
                        category = transaction.category,
                        size = 24.dp,
                        showBackground = false
                    )
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = editTopShape,
                isError = transaction.merchantName.isBlank(),
                colors = editFilledColors()
            )

            // Display alias (#583): shown in place of the merchant everywhere,
            // for all transactions from it. The raw merchant above is unchanged.
            val merchantAlias by viewModel.merchantAlias.collectAsStateWithLifecycle()
            TextField(
                value = merchantAlias,
                onValueChange = { viewModel.updateMerchantAlias(it) },
                label = { Text(stringResource(R.string.txn_detail_field_alias), fontWeight = FontWeight.SemiBold) },
                placeholder = { Text(stringResource(R.string.txn_detail_field_alias_placeholder)) },
                leadingIcon = {
                    Icon(
                        Icons.Default.Badge,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.medium)
                    )
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = editMiddleShape,
                colors = editFilledColors()
            )

            TextField(
                value = transaction.description ?: "",
                onValueChange = { viewModel.updateDescription(it) },
                label = { Text(stringResource(R.string.txn_detail_field_description), fontWeight = FontWeight.SemiBold) },
                leadingIcon = {
                    Icon(
                        Icons.Default.Description,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.medium)
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                shape = editMiddleShape,
                colors = editFilledColors()
            )

            // Only the extracted/typed reference; the view mode's smsSender
            // fallback is display-only and must never be saved as a reference.
            TextField(
                value = transaction.reference ?: "",
                onValueChange = { viewModel.updateReference(it) },
                label = { Text(stringResource(R.string.txn_detail_field_reference), fontWeight = FontWeight.SemiBold) },
                leadingIcon = {
                    Icon(
                        Icons.Default.Tag,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.medium)
                    )
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = editBottomShape,
                colors = editFilledColors()
            )
        }

        // Tags (optional) — create or select existing
        val editTags by viewModel.editableTags.collectAsStateWithLifecycle()
        val allTagNames by viewModel.allTagNames.collectAsStateWithLifecycle()
        TagInputField(
            selectedTags = editTags,
            allTags = allTagNames,
            onAddTag = { viewModel.addTag(it) },
            onRemoveTag = { viewModel.removeTag(it) }
        )
        // #752: mirrors the category checkbox below — saved as a Smart Rule.
        if (editTags.isNotEmpty()) {
            val applyTagsToAll by viewModel.applyTagsToAllFromMerchant.collectAsStateWithLifecycle()
            // The rule keys on the merchant as saved before this edit, so name that one.
            val originalMerchant = viewModel.transaction.collectAsStateWithLifecycle().value?.merchantName
            Row(
                modifier = Modifier.fillMaxWidth().toggleable(
                    value = applyTagsToAll,
                    role = Role.Checkbox,
                    onValueChange = { viewModel.toggleApplyTagsToAllFromMerchant() }
                ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = applyTagsToAll,
                    onCheckedChange = null,
                    modifier = Modifier.minimumInteractiveComponentSize()
                )
                Text(
                    text = stringResource(R.string.txn_detail_apply_tags_to_merchant, originalMerchant ?: transaction.merchantName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        // Transaction Type
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            TransactionType.values().forEach { type ->
                FilterChip(
                    selected = transaction.transactionType == type,
                    shapes = FilterChipDefaults.shapes(),
                    onClick = { viewModel.updateTransactionType(type) },
                    label = {
                        Text(
                            stringResource(transactionTypeLabel(type)),
                            maxLines = 1
                        )
                    },
                    leadingIcon = if (transaction.transactionType == type) {
                        { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small)) }
                    } else null,
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(0.7f),
                        labelColor = MaterialTheme.colorScheme.onSurface
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        borderWidth = 0.dp,
                        selected = transaction.transactionType == type,
                        enabled = true
                    )
                )
            }
        }

        // Date and Time
        DateTimeField(
            dateTime = transaction.dateTime,
            onDateTimeChange = { viewModel.updateDateTime(it) }
        )

    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditableExtractedInfoCard(
    transaction: TransactionEntity,
    applyToAllFromMerchant: Boolean,
    updateExistingTransactions: Boolean,
    existingTransactionCount: Int,
    accountProfileId: Long?,
    viewModel: TransactionDetailViewModel,
    splits: List<SplitItem>,
    showSplitEditor: Boolean
) {
    val categories by viewModel.categories.collectAsStateWithLifecycle(initialValue = emptyList())

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        // Account + Category (connected group)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(1.5.dp)
        ) {
            if (transaction.transactionType == TransactionType.TRANSFER) {
                AccountNumberField(
                    accountNumber = transaction.fromAccount,
                    onAccountNumberChange = { viewModel.updateFromAccount(it) },
                    onAccountSelected = { bank, suffix -> viewModel.updateFromAccount(suffix, bank) },
                    bankName = transaction.fromBankName,
                    excludeBankName = transaction.toBankName,
                    viewModel = viewModel,
                    label = stringResource(R.string.txn_detail_field_from_account),
                    placeholder = stringResource(R.string.txn_detail_field_from_account_placeholder),
                    excludeAccount = transaction.toAccount
                )
                AccountNumberField(
                    accountNumber = transaction.toAccount,
                    onAccountNumberChange = { viewModel.updateToAccount(it) },
                    onAccountSelected = { bank, suffix -> viewModel.updateToAccount(suffix, bank) },
                    bankName = transaction.toBankName,
                    excludeBankName = transaction.fromBankName,
                    viewModel = viewModel,
                    label = stringResource(R.string.txn_detail_field_to_account),
                    placeholder = stringResource(R.string.txn_detail_field_to_account_placeholder),
                    excludeAccount = transaction.fromAccount
                )
            } else {
                AccountNumberField(
                    accountNumber = transaction.accountNumber,
                    onAccountNumberChange = { viewModel.updateAccountNumber(it) },
                    onAccountSelected = { bank, suffix -> viewModel.selectAccount(suffix, bank) },
                    viewModel = viewModel,
                    // Without the bank, two accounts sharing a number (HDFC ••1155
                    // and a wallet ••1155) were indistinguishable (#876).
                    bankName = transaction.bankName
                )
            }

            if (!showSplitEditor) {
                CategoryDropdown(
                    selectedCategory = transaction.category,
                    onCategorySelected = { viewModel.updateCategory(it) },
                    isIncomeTransaction = transaction.transactionType == TransactionType.INCOME,
                    viewModel = viewModel
                )
            }
        }

        // Split button
        if (!showSplitEditor && transaction.transactionType in TransactionDetailViewModel.SPLITTABLE_TYPES) {
            OutlinedButton(
                onClick = { viewModel.enableSplitMode() },
                modifier = Modifier.fillMaxWidth(),
                shapes = ButtonDefaults.shapes()
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.CallSplit,
                    contentDescription = null,
                    modifier = Modifier.size(Dimensions.Icon.small)
                )
                Spacer(modifier = Modifier.width(Spacing.xs))
                Text(stringResource(R.string.txn_detail_split_into_categories))
            }
        }

        // Checkboxes
        if (!showSplitEditor) {
            // The mapping keys on the merchant as saved before this edit, so name that one.
            val originalMerchant = viewModel.transaction.collectAsStateWithLifecycle().value?.merchantName
            // The whole row toggles, so tapping the label ticks the box (#911).
            Row(
                modifier = Modifier.fillMaxWidth().toggleable(
                    value = applyToAllFromMerchant,
                    role = Role.Checkbox,
                    onValueChange = { viewModel.toggleApplyToAllFromMerchant() }
                ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = applyToAllFromMerchant,
                    onCheckedChange = null,
                    modifier = Modifier.minimumInteractiveComponentSize()
                )
                Text(
                    text = stringResource(R.string.txn_detail_apply_category_to_merchant, originalMerchant ?: transaction.merchantName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            if (existingTransactionCount > 0) {
                Spacer(modifier = Modifier.height(Spacing.sm))
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(
                        value = updateExistingTransactions,
                        role = Role.Checkbox,
                        onValueChange = { viewModel.toggleUpdateExistingTransactions() }
                    ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = updateExistingTransactions,
                        onCheckedChange = null,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    )
                    Text(
                        text = pluralStringResource(R.plurals.txn_detail_update_existing, existingTransactionCount, existingTransactionCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            if (transaction.transactionType == TransactionType.INCOME) {
                BudgetImpactSection(viewModel = viewModel)
            }
        }

        // Classification toggle
        val accountDefault = accountProfileId ?: ProfileEntity.PERSONAL_ID
        val effectiveProfileId = transaction.profileId ?: accountDefault
        val isEffectivelyBusiness = effectiveProfileId == ProfileEntity.BUSINESS_ID
        Text(
            text = stringResource(R.string.txn_detail_label_classification),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(Spacing.xs))
        ConnectedChoiceRow(
            options = listOf(ProfileEntity.PERSONAL_ID, ProfileEntity.BUSINESS_ID),
            selected = if (isEffectivelyBusiness) ProfileEntity.BUSINESS_ID else ProfileEntity.PERSONAL_ID,
            onSelect = { profileId ->
                // Picking the account's own default clears the override.
                viewModel.updateProfileId(if (accountDefault == profileId) null else profileId)
            },
            label = { profileId ->
                stringResource(
                    if (profileId == ProfileEntity.BUSINESS_ID) R.string.txn_detail_business else R.string.txn_detail_personal
                )
            }
        )

        // Recurring
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = transaction.isRecurring,
                onCheckedChange = { viewModel.updateRecurringStatus(it) }
            )
            Text(
                text = stringResource(R.string.txn_detail_recurring_checkbox),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        // Receipt attachment
        val existingReceiptUri by viewModel.receiptUri.collectAsStateWithLifecycle()
        val pendingReceiptUri by viewModel.pendingReceiptUri.collectAsStateWithLifecycle()
        val receiptRemoved by viewModel.receiptRemoved.collectAsStateWithLifecycle()
        val displayReceiptUri = pendingReceiptUri ?: if (receiptRemoved) null else existingReceiptUri
        ReceiptPickerSection(
            receiptUri = displayReceiptUri,
            onReceiptSelected = { uri -> viewModel.updatePendingReceiptUri(uri) },
            onReceiptRemoved = { viewModel.removeReceipt() },
            onCreateCameraUri = { viewModel.createCameraUri() },
            receiptError = viewModel.receiptError.collectAsStateWithLifecycle().value?.asString(),
            checking = viewModel.checkingReceipt.collectAsStateWithLifecycle().value,
            onCancelCheck = viewModel::cancelReceiptCheck
        )

        // Bank (read-only)
        transaction.bankName?.let {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Icon(
                    Icons.Default.AccountBalance,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(Dimensions.Icon.small)
                )
                Text(
                    text = stringResource(R.string.txn_detail_bank_read_only, it),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    // Show SplitEditor when in split mode
    if (showSplitEditor) {
        Spacer(modifier = Modifier.height(Spacing.md))
        SplitEditor(
            totalAmount = transaction.amount,
            currency = transaction.currency,
            splits = splits,
            availableCategories = categories.forTransactionType(transaction.transactionType).map { it.name },
            onSplitsChanged = { viewModel.updateSplits(it) },
            onRemoveSplits = { viewModel.removeSplits() },
            modifier = Modifier.padding(horizontal = 0.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BudgetImpactSection(viewModel: TransactionDetailViewModel) {
    val budgetImpactType by viewModel.budgetImpactType.collectAsStateWithLifecycle()
    val budgetCategory by viewModel.budgetCategory.collectAsStateWithLifecycle()
    val activeBudgetCategories by viewModel.activeBudgetCategories.collectAsStateWithLifecycle()
    val refundCategories by viewModel.refundCategories.collectAsStateWithLifecycle()
    val pickable = if (budgetImpactType == BudgetImpactType.DEDUCT_SPENT) refundCategories else activeBudgetCategories

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        Text(
            text = stringResource(R.string.txn_detail_budget_impact),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        ConnectedChoiceRow(
            options = listOf(null, BudgetImpactType.DEDUCT_SPENT, BudgetImpactType.ADD_TO_LIMIT),
            selected = budgetImpactType,
            onSelect = { viewModel.updateBudgetImpactType(it) },
            label = {
                stringResource(
                    when (it) {
                        null -> R.string.txn_detail_budget_impact_none
                        BudgetImpactType.DEDUCT_SPENT -> R.string.txn_detail_budget_impact_refund
                        BudgetImpactType.ADD_TO_LIMIT -> R.string.txn_detail_budget_impact_extra
                    }
                )
            },
            textStyle = MaterialTheme.typography.labelSmall
        )

        if (budgetImpactType != null) {
            var expanded by remember { mutableStateOf(false) }
            ExposedDropdownMenuBox(
                expanded = expanded,
                onExpandedChange = { expanded = it }
            ) {
                OutlinedTextField(
                    value = budgetCategory ?: stringResource(R.string.txn_detail_budget_select_category),
                    onValueChange = {},
                    readOnly = true,
                    label = { Text(stringResource(R.string.txn_detail_budget_category)) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                    colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors()
                )
                ExposedDropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false }
                ) {
                    if (pickable.isEmpty()) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.txn_detail_budget_no_categories)) },
                            onClick = { expanded = false },
                            enabled = false
                        )
                    } else {
                        pickable.forEach { category ->
                            DropdownMenuItem(
                                text = { Text(categoryLabel(category)) },
                                onClick = {
                                    viewModel.updateBudgetCategory(category)
                                    expanded = false
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CategoryDropdown(
    selectedCategory: String,
    onCategorySelected: (String) -> Unit,
    isIncomeTransaction: Boolean,
    viewModel: TransactionDetailViewModel
) {
    val categories by viewModel.categories.collectAsStateWithLifecycle(initialValue = emptyList())
    var expanded by remember { mutableStateOf(false) }
    var showAddDialog by remember { mutableStateOf(false) }

    // Find the selected category entity for displaying with color
    val selectedCategoryEntity = categories.find { it.name == selectedCategory }
    
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it }
    ) {
        TextField(
            value = categoryLabel(selectedCategory),
            onValueChange = { },
            label = { Text(stringResource(R.string.txn_detail_label_category), fontWeight = FontWeight.SemiBold) },
            leadingIcon = { SelectedCategoryIcon(selectedCategoryEntity) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
            readOnly = true,
            shape = editFullShape,
            colors = editFilledColors()
        )
        
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            // Create a new category without leaving the edit flow (#584).
            CategoryMenuItems(
                categories = categories,
                isIncome = isIncomeTransaction,
                onSelected = {
                    onCategorySelected(it.name)
                    expanded = false
                },
                onAddCategory = {
                    expanded = false
                    showAddDialog = true
                }
            )
        }
    }

    if (showAddDialog) {
        val txType = viewModel.transaction.value?.transactionType
        val isInvestment = txType == TransactionType.INVESTMENT
        val isIncome = txType == TransactionType.INCOME || isIncomeTransaction
        CategoryEditDialog(
            defaultIsIncome = isIncome,
            defaultIsInvestment = isInvestment,
            lockType = true,
            // Same parent picker as Settings → Categories (#876).
            parentOptions = categories,
            onDismiss = { showAddDialog = false },
            onSave = { name, color, _, _, icon, parentId, defaultTag ->
                // Dismiss only once the category is actually created/selected, so a
                // failure (e.g. same-name type conflict) keeps the dialog open with
                // the user's input intact.
                viewModel.createAndSelectCategory(name, color, icon, parentId, defaultTag) { success ->
                    if (success) showAddDialog = false
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateTimeField(
    dateTime: LocalDateTime,
    onDateTimeChange: (LocalDateTime) -> Unit
) {
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Date button
        Box(
            modifier = Modifier
                .weight(1f)
                .background(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(Dimensions.CornerRadius.medium)
                )
                .padding(Spacing.sm)
                .clickable(
                    onClick = { showDatePicker = true },
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() }
                ),
            contentAlignment = Alignment.Center
        ) {
            Row(
                modifier = Modifier.padding(vertical = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    Icons.Default.CalendarToday,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.size(Spacing.sm))
                Column {
                    Text(
                        text = dateTime.format(DateTimeFormatter.ofPattern("yyyy")),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = dateTime.format(AppDates.pattern("dd MMMM")),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Time display
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = Spacing.sm, vertical = Spacing.sm)
                .clickable { showTimePicker = true },
            contentAlignment = Alignment.CenterEnd
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End
            ) {
                val hour = if (dateTime.hour % 12 == 0) 12 else dateTime.hour % 12
                val minute = dateTime.minute
                val amPm = if (dateTime.hour < 12) "AM" else "PM"

                Box(
                    modifier = Modifier
                        .padding(Spacing.xs)
                        .background(
                            color = MaterialTheme.colorScheme.primary.copy(0.2f),
                            shape = MaterialTheme.shapes.small
                        )
                ) {
                    Text(
                        text = String.format("%02d", hour),
                        color = MaterialTheme.colorScheme.primary,
                        style = PennyWiseText.amountMedium,
                        modifier = Modifier.padding(Spacing.xs)
                    )
                }
                Text(
                    text = ":",
                    color = MaterialTheme.colorScheme.onSurface,
                    style = PennyWiseText.amountMedium
                )
                Box(
                    modifier = Modifier
                        .padding(Spacing.xs)
                        .background(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.small
                        )
                ) {
                    Text(
                        text = String.format("%02d", minute),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = PennyWiseText.amountMedium,
                        modifier = Modifier.padding(Spacing.xs)
                    )
                }
                Box(modifier = Modifier.padding(Spacing.xs)) {
                    Text(
                        text = amPm,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
    
    // Date Picker Dialog
    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = dateTime.toLocalDate().toEpochDay() * 24 * 60 * 60 * 1000
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    datePickerState.selectedDateMillis?.let { millis ->
                        val newDate = java.time.Instant.ofEpochMilli(millis)
                            .atZone(java.time.ZoneId.systemDefault())
                            .toLocalDate()
                        onDateTimeChange(dateTime.withYear(newDate.year)
                            .withMonth(newDate.monthValue)
                            .withDayOfMonth(newDate.dayOfMonth))
                    }
                    showDatePicker = false
                }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.txn_detail_action_ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.txn_detail_action_cancel))
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }
    
    // Time Picker Dialog
    if (showTimePicker) {
        val timePickerState = rememberTimePickerState(
            initialHour = dateTime.hour,
            initialMinute = dateTime.minute
        )
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            title = { Text(stringResource(R.string.txn_detail_select_time)) },
            text = {
                TimePicker(state = timePickerState)
            },
            confirmButton = {
                TextButton(onClick = {
                    onDateTimeChange(dateTime.withHour(timePickerState.hour)
                        .withMinute(timePickerState.minute))
                    showTimePicker = false
                }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.txn_detail_action_ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { showTimePicker = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.txn_detail_action_cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CurrencyDropdown(
    selectedCurrency: String,
    onCurrencySelected: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val allCurrencies = remember { CurrencyUtils.getAllSupportedCurrencies() }
    var searchQuery by remember { mutableStateOf(selectedCurrency) }

    LaunchedEffect(selectedCurrency) {
        if (searchQuery != selectedCurrency) {
            searchQuery = selectedCurrency
        }
    }

    val filteredCurrencies = remember(searchQuery, allCurrencies) {
        if (searchQuery.isBlank()) {
            allCurrencies
        } else {
            val q = searchQuery.trim()
            allCurrencies.filter { c ->
                val sym = CurrencyFormatter.getCurrencySymbol(c)
                c.contains(q, ignoreCase = true) || sym.contains(q, ignoreCase = true)
            }
        }
    }

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = modifier
    ) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { input ->
                searchQuery = input
                expanded = true
                val exactMatch = allCurrencies.firstOrNull { it.equals(input.trim(), ignoreCase = true) }
                if (exactMatch != null) {
                    onCurrencySelected(exactMatch)
                }
            },
            label = { Text("Currency") },
            leadingIcon = {
                Text(
                    text = CurrencyFormatter.getCurrencySymbol(selectedCurrency),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 12.dp, end = 4.dp)
                )
            },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
            singleLine = true
        )

        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = {
                expanded = false
                if (allCurrencies.none { it.equals(searchQuery.trim(), ignoreCase = true) }) {
                    searchQuery = selectedCurrency
                }
            }
        ) {
            if (filteredCurrencies.isEmpty()) {
                DropdownMenuItem(
                    text = { Text("No matching currencies") },
                    onClick = { },
                    enabled = false
                )
            } else {
                filteredCurrencies.forEach { currency ->
                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    CurrencyFormatter.getCurrencySymbol(currency),
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.width(32.dp)
                                )
                                Text(currency)
                            }
                        },
                        onClick = {
                            onCurrencySelected(currency)
                            searchQuery = currency
                            expanded = false
                        },
                        contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountNumberField(
    accountNumber: String?,
    onAccountNumberChange: (String?) -> Unit,
    viewModel: TransactionDetailViewModel,
    label: String = stringResource(R.string.txn_detail_field_account),
    placeholder: String = stringResource(R.string.txn_detail_field_account_placeholder),
    excludeAccount: String? = null,
    // A real account picked from the dropdown, as (bankName, last4): accounts are
    // keyed by both (#566 / #570), and last4 may be blank for a Cash account (#913).
    onAccountSelected: (String, String) -> Unit,
    bankName: String? = null,
    excludeBankName: String? = null
) {
    val isIncomeHiddenByDefault by viewModel.isIncomeHiddenByDefault.collectAsStateWithLifecycle(false)
    val isPrivacyLocked = AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault)
    val availableAccounts by viewModel.availableAccounts.collectAsStateWithLifecycle()
    val filteredAccounts = availableAccounts.filter {
        (!isPrivacyLocked || it.bankName.equals("Cash", ignoreCase = true)) &&
        (it.accountLast4 != excludeAccount || (excludeBankName != null && it.bankName != excludeBankName))
    }
    var expanded by remember { mutableStateOf(false) }
    var selectedAccount by remember(accountNumber, bankName, availableAccounts) {
        mutableStateOf(availableAccounts.matchFor(accountNumber, bankName)?.displayName ?: accountNumber ?: "")
    }
    
    val isCashAcc = bankName?.equals("Cash", ignoreCase = true) == true
    val displayAccount = if (isPrivacyLocked && !isCashAcc) AmountPrivacy.MASK else selectedAccount

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it }
    ) {
        TextField(
            value = displayAccount,
            onValueChange = { newValue ->
                selectedAccount = newValue
                // If manually typing, update the account number directly
                if (!availableAccounts.any { it.displayName == newValue }) {
                    onAccountNumberChange(newValue.ifEmpty { null })
                }
            },
            label = { Text(label, fontWeight = FontWeight.SemiBold) },
            leadingIcon = {
                Icon(
                    if (availableAccounts.any { it.displayName == selectedAccount && it.isCreditCard }) {
                        Icons.Default.CreditCard
                    } else {
                        Icons.Default.AccountBalance
                    },
                    contentDescription = null,
                    modifier = Modifier.size(Dimensions.Icon.medium)
                )
            },
            shape = editFullShape,
            colors = editFilledColors(),
            trailingIcon = {
                Row {
                    // Clear button if there's text
                    if (selectedAccount.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                selectedAccount = ""
                                onAccountNumberChange(null)
                            },
                            shapes = IconButtonDefaults.shapes()
                        ) {
                            Icon(
                                Icons.Default.Clear,
                                contentDescription = stringResource(R.string.txn_detail_clear),
                                modifier = Modifier.size(Dimensions.Icon.medium)
                            )
                        }
                    }
                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
            singleLine = true,
            placeholder = { Text(placeholder) }
        )
        
        if (filteredAccounts.isNotEmpty()) {
            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false }
            ) {
                filteredAccounts.forEach { account ->
                    DropdownMenuItem(
                        text = { 
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    if (account.isCreditCard) Icons.Default.CreditCard 
                                    else Icons.Default.AccountBalance,
                                    contentDescription = null,
                                    modifier = Modifier.size(Dimensions.Icon.medium),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(account.displayName)
                            }
                        },
                        onClick = {
                            selectedAccount = account.displayName
                            onAccountSelected(account.bankName, account.accountLast4)
                            expanded = false
                        },
                        contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding
                    )
                }
            }
        }
    }
}



/**
 * Names the untracked amount behind a balance mismatch before it's added
 * (#734): the amount is fixed, only "what was it?" and the category are asked.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BalanceAdjustmentSheet(
    discrepancy: com.pennywiseai.tracker.utils.BalanceDiscrepancy,
    viewModel: TransactionDetailViewModel,
    onDismiss: () -> Unit
) {
    val type = balanceAdjustmentType(discrepancy)
    val isIncome = type == TransactionType.INCOME
    val categories by viewModel.adjustmentCategories.collectAsStateWithLifecycle()
    var merchant by rememberSaveable { mutableStateOf("") }
    // Null until the user picks: the view model then tries the merchant's mapping.
    var pickedCategory by rememberSaveable { mutableStateOf<String?>(null) }
    val shownCategory = pickedCategory ?: categories.balanceAdjustmentDefaultCategory(type)
    var expanded by remember { mutableStateOf(false) }
    val isDark = isDarkTheme()
    val amountColor = when {
        isIncome -> if (isDark) income_dark else income_light
        else -> if (isDark) expense_dark else expense_light
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Dimensions.Padding.content)
                .padding(bottom = Spacing.xl)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Column {
                Text(
                    text = stringResource(
                        if (isIncome) R.string.txn_detail_adjustment_title_income
                        else R.string.txn_detail_adjustment_title_expense
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = (if (isIncome) "+" else "-") +
                        CurrencyFormatter.formatCurrency(discrepancy.delta.abs(), discrepancy.currency),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = amountColor
                )
            }
            TextField(
                value = merchant,
                onValueChange = { merchant = it },
                label = { Text(stringResource(R.string.txn_detail_adjustment_what)) },
                placeholder = { Text(stringResource(R.string.txn_detail_adjustment_what_placeholder)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = editFullShape,
                colors = editFilledColors()
            )
            ExposedDropdownMenuBox(
                expanded = expanded,
                onExpandedChange = { expanded = it }
            ) {
                TextField(
                    value = categoryLabel(shownCategory),
                    onValueChange = { },
                    label = { Text(stringResource(R.string.txn_detail_label_category)) },
                    leadingIcon = { SelectedCategoryIcon(categories.find { it.name == shownCategory }) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                    readOnly = true,
                    shape = editFullShape,
                    colors = editFilledColors()
                )
                ExposedDropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false }
                ) {
                    CategoryMenuItems(
                        categories = categories,
                        isIncome = isIncome,
                        onSelected = {
                            pickedCategory = it.name
                            expanded = false
                        }
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End)
            ) {
                TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.txn_detail_action_cancel))
                }
                Button(onClick = {
                    viewModel.addBalanceAdjustment(merchant, pickedCategory)
                    onDismiss()
                }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.txn_detail_adjustment_add))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GroupBottomSheet(
    currentGroup: TransactionGroupEntity?,
    availableGroups: List<TransactionGroupEntity>,
    onDismiss: () -> Unit,
    onAddToGroup: (Long) -> Unit,
    onRemoveFromGroup: () -> Unit,
    onCreateGroup: (String, String?) -> Unit
) {
    var showCreateField by remember { mutableStateOf(false) }
    var newGroupName by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimensions.Padding.content)
                .padding(bottom = Dimensions.Padding.content)
        ) {
            Text(
                text = stringResource(R.string.txn_detail_group_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = Spacing.md)
            )

            if (currentGroup != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = Spacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.txn_detail_group_current, currentGroup.name),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(onClick = {
                        onRemoveFromGroup()
                        onDismiss()
                    }, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.txn_detail_group_remove), color = MaterialTheme.colorScheme.error)
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(bottom = Spacing.md))
            }

            val otherGroups = availableGroups.filter { it.id != currentGroup?.id }
            if (otherGroups.isNotEmpty()) {
                Text(
                    text = if (currentGroup != null) stringResource(R.string.txn_detail_group_move_to) else stringResource(R.string.txn_detail_menu_add_to_group),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = Spacing.sm)
                )
                otherGroups.forEach { group ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onAddToGroup(group.id) }
                            .padding(vertical = Spacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.md)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.FolderOpen,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(Dimensions.Icon.medium)
                        )
                        Text(
                            text = group.name,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                Spacer(modifier = Modifier.height(Spacing.sm))
            }

            if (showCreateField) {
                OutlinedTextField(
                    value = newGroupName,
                    onValueChange = { newGroupName = it },
                    label = { Text(stringResource(R.string.txn_detail_group_name)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                if (newGroupName.isNotBlank()) {
                                    onCreateGroup(newGroupName.trim(), null)
                                }
                            },
                            enabled = newGroupName.isNotBlank(),
                            shapes = IconButtonDefaults.shapes()
                        ) {
                            Icon(Icons.Default.Check, contentDescription = stringResource(R.string.txn_detail_group_create))
                        }
                    }
                )
            } else {
                TextButton(
                    onClick = { showCreateField = true },
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.small)
                    )
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.txn_detail_group_create_new))
                }
            }
        }
    }
}
@androidx.annotation.StringRes
internal fun transactionTypeLabel(type: TransactionType): Int = when (type) {
    TransactionType.INCOME -> R.string.txn_type_income
    TransactionType.EXPENSE -> R.string.txn_type_expense
    TransactionType.CREDIT -> R.string.txn_type_credit
    TransactionType.TRANSFER -> R.string.txn_type_transfer
    TransactionType.INVESTMENT -> R.string.txn_type_investment
}

/**
 * The account an edit field's [accountNumber] (and [bankName]) refers to (#876).
 * Same bank and number first; failing that, the one account with that number.
 * The number must match whole — a short or empty last-4 used to suffix-match
 * every account, so picking HDFC ••1155 could show some other account.
 */
internal fun List<TransactionDetailViewModel.AccountInfo>.matchFor(
    accountNumber: String?,
    bankName: String?
): TransactionDetailViewModel.AccountInfo? {
    // A blank number names an account only together with its bank: a Cash
    // account added without a number is ("Cash", "") (#913).
    if (accountNumber.isNullOrBlank()) {
        return if (accountNumber != null && bankName != null) find { it.accountLast4 == accountNumber && it.bankName == bankName } else null
    }
    val sameNumber = filter {
        it.accountLast4 == accountNumber ||
            (it.accountLast4.length >= 4 && accountNumber.endsWith(it.accountLast4))
    }
    return bankName?.let { bank -> sameNumber.find { it.bankName == bank } } ?: sameNumber.singleOrNull()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TransactionTypePickerSheet(
    currentType: TransactionType,
    onTypeSelected: (TransactionType) -> Unit,
    onDismiss: () -> Unit
) {
    @Suppress("DEPRECATION")
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md)
                .padding(bottom = Spacing.xl)
        ) {
            Text(
                text = stringResource(R.string.txn_list_change_type),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = Spacing.md)
            )

            val types = listOf(
                TransactionType.EXPENSE to (stringResource(R.string.txn_type_expense) to Icons.AutoMirrored.Filled.TrendingDown),
                TransactionType.INCOME to (stringResource(R.string.txn_type_income) to Icons.AutoMirrored.Filled.TrendingUp),
                TransactionType.CREDIT to (stringResource(R.string.txn_type_credit) to Icons.Default.CreditCard),
                TransactionType.TRANSFER to (stringResource(R.string.txn_type_transfer) to Icons.Default.SwapHoriz),
                TransactionType.INVESTMENT to (stringResource(R.string.txn_type_investment) to Icons.AutoMirrored.Filled.ShowChart)
            )

            types.forEach { (type, pair) ->
                val (label, icon) = pair
                val isSelected = type == currentType
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = Spacing.xs)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onTypeSelected(type) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.md)
                    ) {
                        Icon(icon, contentDescription = null, tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        if (isSelected) {
                            Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TransferSetupSheet(
    accounts: List<TransactionDetailViewModel.AccountInfo>,
    initialFromBank: String?,
    initialFromAccount: String?,
    initialToBank: String?,
    initialToAccount: String?,
    onConfirm: (fromBank: String, fromAccount: String, toBank: String, toAccount: String) -> Unit,
    onDismiss: () -> Unit
) {
    var fromBank by remember { mutableStateOf(initialFromBank) }
    var fromAccount by remember { mutableStateOf(initialFromAccount) }
    var toBank by remember { mutableStateOf(initialToBank) }
    var toAccount by remember { mutableStateOf(initialToAccount) }

    var pickingForFrom by remember { mutableStateOf(false) }
    var pickingForTo by remember { mutableStateOf(false) }

    val isValid = fromBank != null && toBank != null &&
        (fromBank != toBank || fromAccount != toAccount)

    @Suppress("DEPRECATION")
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md)
                .padding(bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Text(
                text = "Setup Transfer Accounts",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Please select both From and To accounts to record a transfer.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            OutlinedCard(
                onClick = { pickingForFrom = true },
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(Spacing.md),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("From Account", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = fromBank?.let { "$it ${fromAccount?.takeLast(4)?.let { acc -> "••$acc" } ?: ""}" } ?: "Select From Account",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
                }
            }

            OutlinedCard(
                onClick = { pickingForTo = true },
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(Spacing.md),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("To Account", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = toBank?.let { "$it ${toAccount?.takeLast(4)?.let { acc -> "••$acc" } ?: ""}" } ?: "Select To Account",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f), shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.txn_detail_action_cancel))
                }
                Button(
                    onClick = {
                        if (isValid) {
                            onConfirm(fromBank!!, fromAccount ?: "", toBank!!, toAccount ?: "")
                        }
                    },
                    enabled = isValid,
                    modifier = Modifier.weight(1f),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.txn_detail_action_save))
                }
            }
        }
    }

    if (pickingForFrom) {
        AccountPickerSheet(
            accounts = accounts,
            currentBank = fromBank,
            currentAccount = fromAccount,
            onAccountSelected = { bank, acct ->
                fromBank = bank
                fromAccount = acct
                pickingForFrom = false
            },
            onDismiss = { pickingForFrom = false }
        )
    }

    if (pickingForTo) {
        AccountPickerSheet(
            accounts = accounts,
            currentBank = toBank,
            currentAccount = toAccount,
            onAccountSelected = { bank, acct ->
                toBank = bank
                toAccount = acct
                pickingForTo = false
            },
            onDismiss = { pickingForTo = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReceiptOptionsSheet(
    hasReceipt: Boolean,
    onViewReceipt: () -> Unit,
    onTakePhoto: () -> Unit,
    onChooseFromGallery: () -> Unit,
    onChoosePdf: () -> Unit = {},
    onRemoveReceipt: () -> Unit,
    onDismiss: () -> Unit
) {
    @Suppress("DEPRECATION")
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md)
                .padding(bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Text(
                text = stringResource(R.string.txn_detail_receipt),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = Spacing.sm)
            )

            @Suppress("DEPRECATION")
            if (hasReceipt) {
                ListItem(
                    headlineContent = { Text("View Full Screen") },
                    leadingContent = { Icon(Icons.Default.Visibility, contentDescription = null) },
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                        onDismiss()
                        onViewReceipt()
                    }
                )
            }

            @Suppress("DEPRECATION")
            ListItem(
                headlineContent = { Text(if (hasReceipt) "Replace via Camera" else "Take Photo (Camera)") },
                leadingContent = { Icon(Icons.Default.CameraAlt, contentDescription = null) },
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                    onDismiss()
                    onTakePhoto()
                }
            )

            @Suppress("DEPRECATION")
            ListItem(
                headlineContent = { Text(if (hasReceipt) "Replace from Gallery" else "Choose from Gallery") },
                leadingContent = { Icon(Icons.Default.Image, contentDescription = null) },
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                    onDismiss()
                    onChooseFromGallery()
                }
            )

            @Suppress("DEPRECATION")
            ListItem(
                headlineContent = { Text(stringResource(R.string.add_receipt_pdf)) },
                leadingContent = { Icon(Icons.Default.PictureAsPdf, contentDescription = null) },
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                    onDismiss()
                    onChoosePdf()
                }
            )

            if (hasReceipt) {
                @Suppress("DEPRECATION")
                ListItem(
                    headlineContent = { Text("Remove Receipt", color = MaterialTheme.colorScheme.error) },
                    leadingContent = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                        onDismiss()
                        onRemoveReceipt()
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BudgetImpactPickerSheet(
    currentImpact: BudgetImpactType?,
    currentCategory: String?,
    availableCategories: List<String>,
    onSelect: (BudgetImpactType?, String?) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedType by remember { mutableStateOf<BudgetImpactType?>(currentImpact) }
    var selectedCategory by remember { mutableStateOf(currentCategory ?: availableCategories.firstOrNull() ?: "") }
    var showCategoryDropdown by remember { mutableStateOf(false) }

    @Suppress("DEPRECATION")
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md)
                .padding(bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Text(
                text = stringResource(R.string.txn_detail_budget_impact),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = Spacing.xs)
            )

            val options: List<Pair<BudgetImpactType?, String>> = listOf(
                null to stringResource(R.string.txn_detail_budget_impact_none),
                BudgetImpactType.DEDUCT_SPENT to stringResource(R.string.txn_detail_budget_impact_refund),
                BudgetImpactType.ADD_TO_LIMIT to stringResource(R.string.txn_detail_budget_impact_extra)
            )

            options.forEach { (type, desc) ->
                val isSelected = selectedType == type
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { selectedType = type }
                ) {
                    Row(
                        modifier = Modifier.padding(Spacing.md),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = desc,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.weight(1f)
                        )
                        if (isSelected) {
                            Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }

            if (selectedType == BudgetImpactType.DEDUCT_SPENT) {
                Spacer(modifier = Modifier.height(Spacing.xs))
                Text("Select Category to Offset:", style = MaterialTheme.typography.labelMedium)
                ExposedDropdownMenuBox(
                    expanded = showCategoryDropdown,
                    onExpandedChange = { showCategoryDropdown = it }
                ) {
                    TextField(
                        value = selectedCategory,
                        onValueChange = {},
                        readOnly = true,
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = showCategoryDropdown) },
                        modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                    )
                    ExposedDropdownMenu(
                        expanded = showCategoryDropdown,
                        onDismissRequest = { showCategoryDropdown = false }
                    ) {
                        availableCategories.forEach { cat ->
                            DropdownMenuItem(
                                text = { Text(cat) },
                                onClick = {
                                    selectedCategory = cat
                                    showCategoryDropdown = false
                                }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(Spacing.sm))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f), shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.txn_detail_action_cancel))
                }
                Button(
                    onClick = {
                        val cat = if (selectedType == BudgetImpactType.DEDUCT_SPENT) selectedCategory else null
                        onSelect(selectedType, cat)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.txn_detail_action_save))
                }
            }
        }
    }
}
