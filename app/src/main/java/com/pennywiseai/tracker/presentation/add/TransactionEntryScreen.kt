package com.pennywiseai.tracker.presentation.add

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.domain.model.AmountInput
import com.pennywiseai.tracker.data.receipt.ReceiptManager
import com.pennywiseai.tracker.presentation.common.ReceiptPreview
import com.pennywiseai.tracker.ui.components.AmountKeyboardBar
import com.pennywiseai.tracker.ui.components.amountSumHint
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.LoanDirection
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.presentation.categories.CategoryEditDialog
import com.pennywiseai.tracker.presentation.transactions.components.*
import com.pennywiseai.tracker.ui.components.SplitBreakdownCard
import com.pennywiseai.tracker.ui.components.SplitEditorModalSheet
import java.math.BigDecimal
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.pennywiseai.tracker.presentation.transactions.components.*
import com.pennywiseai.tracker.presentation.transactions.transactionTypeLabel
import com.pennywiseai.tracker.ui.components.CategoryIcon
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.EmojiGlyph
import com.pennywiseai.tracker.ui.components.QuickCategoryPickerSheet
import com.pennywiseai.tracker.ui.components.toColorOr
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.ui.effects.tonal
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.LocationUtils
import com.pennywiseai.tracker.utils.FOREGROUND_LOCATION_PERMISSIONS
import com.pennywiseai.tracker.utils.LocationPermissionRationaleDialog
import com.pennywiseai.tracker.utils.hasForegroundLocationPermission
import com.pennywiseai.tracker.utils.shouldShowForegroundLocationRationale
import com.pennywiseai.tracker.utils.findFragmentActivity
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TransactionEntryScreen(
    viewModel: AddViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit = {}
) {
    val uiState by viewModel.transactionUiState.collectAsStateWithLifecycle()
    val categories by viewModel.transactionCategories.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val merchantSuggestions by viewModel.merchantSuggestions.collectAsStateWithLifecycle()
    val allTagNames by viewModel.allTagNames.collectAsStateWithLifecycle()
    val availableGroups by viewModel.availableGroups.collectAsStateWithLifecycle()
    val isIncomeHiddenByDefault by viewModel.isIncomeHiddenByDefault.collectAsStateWithLifecycle(false)
    val pendingLoan by viewModel.pendingLoan.collectAsStateWithLifecycle()
    val pendingReimbursable by viewModel.pendingReimbursable.collectAsStateWithLifecycle()
    val distinctLoanPeople by viewModel.distinctLoanPeople.collectAsStateWithLifecycle()
    val pendingSplits by viewModel.pendingSplits.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val activity = remember(context) { context.findFragmentActivity() }
    val isPrivacyLocked = AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault)

    val scrollState = rememberScrollState()
    val isDark = isDarkTheme()
    val hazeState = remember { HazeState() }
    val amountFocusRequester = remember { FocusRequester() }
    var amountFocused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current

    var showDiscardDialog by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showCategoryPicker by remember { mutableStateOf(false) }
    var showAddCategoryDialog by remember { mutableStateOf(false) }
    var showTypePickerSheet by remember { mutableStateOf(false) }
    var showAccountPicker by remember { mutableStateOf(false) }
    var showTransferFromPicker by remember { mutableStateOf(false) }
    var showTransferToPicker by remember { mutableStateOf(false) }
    var showTagEditorDialog by remember { mutableStateOf(false) }
    var showReceiptOptionsSheet by remember { mutableStateOf(false) }
    var showLocationDialog by remember { mutableStateOf(false) }
    var showGroupSheet by remember { mutableStateOf(false) }
    var showBudgetImpactSheet by remember { mutableStateOf(false) }
    var showMarkAsLoanSheet by remember { mutableStateOf(false) }
    var showReimbursableDialog by remember { mutableStateOf(false) }
    var reimbursableAutoFocus by remember { mutableStateOf(false) }
    var showSplitEditorSheet by remember { mutableStateOf(false) }

    var isEditingNotes by remember { mutableStateOf(false) }
    var notesInputValue by remember(uiState.notes) {
        mutableStateOf(TextFieldValue(uiState.notes, TextRange(uiState.notes.length)))
    }
    val notesFocusRequester = remember { FocusRequester() }

    var isEditingReference by remember { mutableStateOf(false) }
    var referenceInputValue by remember(uiState.reference) {
        mutableStateOf(TextFieldValue(uiState.reference, TextRange(uiState.reference.length)))
    }
    val referenceFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    val scrollBehaviorSmall = TopAppBarDefaults.pinnedScrollBehavior()
    val scrollBehaviorLarge = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val isTransfer = uiState.transactionType == TransactionType.TRANSFER
    val coroutineScope = rememberCoroutineScope()
    val isImeVisible = WindowInsets.isImeVisible

    fun dismissKeyboardAndOpen(action: () -> Unit) {
        focusManager.clearFocus()
        keyboardController?.hide()
        if (isImeVisible) {
            coroutineScope.launch {
                delay(120.milliseconds)
                action()
            }
        } else {
            action()
        }
    }

    fun dismissKeyboardIfAmountFilled() {
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    val isDirty = uiState.amount.isNotBlank() ||
            uiState.merchant.isNotBlank() ||
            uiState.notes.isNotBlank() ||
            uiState.reference.isNotBlank() ||
            uiState.tags.isNotEmpty() ||
            uiState.receiptUri != null ||
            pendingLoan != null ||
            pendingSplits.isNotEmpty()

    fun handleBack() {
        if (isDirty) {
            showDiscardDialog = true
        } else {
            onNavigateBack()
        }
    }

    BackHandler(onBack = ::handleBack)

    LaunchedEffect(Unit) {
        delay(150)
        amountFocusRequester.requestFocus()
        val hasLocationPermission = androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED || androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

        if (hasLocationPermission && uiState.latitude == null && uiState.longitude == null) {
            viewModel.captureCurrentLocation()
        }
    }

    LaunchedEffect(isEditingNotes) {
        if (isEditingNotes) {
            delay(100)
            notesFocusRequester.requestFocus()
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

    // Receipt photo launchers
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        if (success) {
            pendingCameraUri?.let { viewModel.updateReceiptUri(it) }
        }
    }
    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let { viewModel.updateReceiptUri(it) }
    }
    val pdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.updateReceiptUri(it) }
    }
    val scanReceiptLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let { viewModel.scanReceipt(it) }
    }
    val scanToastText = uiState.receiptScanMessage?.asString()
    LaunchedEffect(scanToastText) {
        if (scanToastText != null) {
            Toast.makeText(context, scanToastText, Toast.LENGTH_LONG).show()
            viewModel.clearReceiptScanMessage()
        }
    }
    val pickPdf = {
        try {
            pdfLauncher.launch(arrayOf(ReceiptManager.PDF_MIME))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.add_receipt_no_app, Toast.LENGTH_SHORT).show()
        }
    }

    val typeColor = remember(uiState.transactionType, isDark) {
        when (uiState.transactionType) {
            TransactionType.INCOME -> if (isDark) income_dark else income_light
            TransactionType.EXPENSE -> if (isDark) expense_dark else expense_light
            TransactionType.CREDIT -> if (isDark) credit_dark else credit_light
            TransactionType.TRANSFER -> if (isDark) transfer_dark else transfer_light
            TransactionType.INVESTMENT -> if (isDark) investment_dark else investment_light
        }
    }
    val (ambientColor, _) = remember(typeColor, isDark) { tonal(typeColor, isDark) }

    val currentCategoryEntity = remember(categories, uiState.category) {
        categories.find { it.name.equals(uiState.category, ignoreCase = true) }
    }
    val categoryColor = currentCategoryEntity?.color?.toColorOr(Color.Unspecified)
    val baseHeroContainer = MaterialTheme.colorScheme.surfaceContainerLow
    val heroCardBg = remember(categoryColor, isDark, baseHeroContainer, isTransfer) {
        if (!isTransfer && categoryColor != null && categoryColor != Color.Unspecified) {
            val alpha = if (isDark) 0.12f else 0.08f
            categoryColor.copy(alpha = alpha).compositeOver(baseHeroContainer)
        } else {
            baseHeroContainer
        }
    }

    val pickerAccounts = remember(accounts) {
        accounts.map { it.toPickerItem() }
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            CustomTitleTopAppBar(
                scrollBehaviorSmall = scrollBehaviorSmall,
                scrollBehaviorLarge = scrollBehaviorLarge,
                title = stringResource(R.string.add_title),
                titleTrailingContent = {
                    if (isIncomeHiddenByDefault) {
                        com.pennywiseai.tracker.ui.components.PrivacyLockIconButton(
                            isLocked = isPrivacyLocked,
                            onLock = { AmountPrivacy.incomeUnlocked = false },
                            onUnlock = {
                                activity?.let { act -> viewModel.unlockIncome(act) }
                            }
                        )
                    }
                },
                hasBackButton = true,
                navigationContent = {
                    IconButton(onClick = ::handleBack, shapes = IconButtonDefaults.shapes()) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = stringResource(R.string.txn_detail_action_cancel)
                        )
                    }
                },
                hazeState = hazeState
            )
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .background(MaterialTheme.colorScheme.background)
        ) {
            // Ambient glow wash in dark theme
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
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        dismissKeyboardIfAmountFilled()
                    }
                    .imePadding()
                    .overScrollVertical()
                    .verticalScroll(scrollState)
                    .padding(horizontal = Dimensions.Padding.content)
                    .padding(top = Spacing.sm, bottom = 88.dp)
            ) {
                // ── Hero Card ──
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.extraLarge,
                    color = heroCardBg,
                    tonalElevation = Dimensions.Elevation.raisedCard
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.lg, vertical = Spacing.lg),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        // Merchant field (hidden on transfer)
                        if (!isTransfer) {
                            InPlaceMerchantField(
                                value = uiState.merchant,
                                onValueChange = viewModel::updateTransactionMerchant,
                                suggestions = merchantSuggestions,
                                onSuggestionSelected = viewModel::selectMerchantSuggestion
                            )
                            Spacer(modifier = Modifier.height(Spacing.sm))
                        }

                        // Transaction Type chip
                        val typeLabel = stringResource(transactionTypeLabel(uiState.transactionType))
                        val typeIcon = when (uiState.transactionType) {
                            TransactionType.INCOME -> Icons.AutoMirrored.Filled.TrendingUp
                            TransactionType.EXPENSE -> Icons.AutoMirrored.Filled.TrendingDown
                            TransactionType.CREDIT -> Icons.Default.CreditCard
                            TransactionType.TRANSFER -> Icons.Default.SwapHoriz
                            TransactionType.INVESTMENT -> Icons.AutoMirrored.Filled.ShowChart
                        }
                        SuggestionChip(
                            onClick = {
                                dismissKeyboardAndOpen {
                                    showTypePickerSheet = true
                                }
                            },
                            label = {
                                Text(
                                    text = typeLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                            },
                            icon = {
                                Icon(
                                    typeIcon,
                                    contentDescription = null,
                                    modifier = Modifier.size(Dimensions.Icon.small),
                                    tint = typeColor
                                )
                            },
                            colors = SuggestionChipDefaults.suggestionChipColors(
                                containerColor = typeColor.copy(alpha = 0.12f),
                                labelColor = typeColor,
                                iconContentColor = typeColor
                            ),
                            border = null
                        )

                        // Loan chip (Mark as loan)
                        val isDarkTheme = isDarkTheme()
                        val loanColor = if (isDarkTheme) loan_dark else loan_light
                        Spacer(modifier = Modifier.height(Spacing.xs))
                        if (pendingLoan != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                            ) {
                                SuggestionChip(
                                    onClick = {
                                        dismissKeyboardAndOpen {
                                            showMarkAsLoanSheet = true
                                        }
                                    },
                                    label = {
                                        Text(
                                            text = if (pendingLoan!!.direction == LoanDirection.LENT)
                                                stringResource(R.string.txn_detail_loan_lent_to, pendingLoan!!.personName)
                                            else stringResource(R.string.txn_detail_loan_borrowed_from, pendingLoan!!.personName),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    },
                                    icon = {
                                        Icon(
                                            Icons.Default.SwapHoriz,
                                            contentDescription = null,
                                            modifier = Modifier.size(Dimensions.Icon.small),
                                            tint = loanColor
                                        )
                                    },
                                    colors = SuggestionChipDefaults.suggestionChipColors(
                                        containerColor = loanColor.copy(alpha = 0.12f),
                                        labelColor = loanColor,
                                        iconContentColor = loanColor
                                    ),
                                    border = null
                                )
                                IconButton(
                                    onClick = { viewModel.updatePendingLoan(null) },
                                    shapes = IconButtonDefaults.shapes()
                                ) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = stringResource(R.string.txn_detail_unmark_loan),
                                        modifier = Modifier.size(Dimensions.Icon.small),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        } else if (!isTransfer) {
                            SuggestionChip(
                                onClick = {
                                    dismissKeyboardAndOpen {
                                        showMarkAsLoanSheet = true
                                    }
                                },
                                label = {
                                    Text(
                                        text = stringResource(R.string.txn_detail_mark_as_loan),
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                },
                                icon = {
                                    Icon(
                                        Icons.Default.SwapHoriz,
                                        contentDescription = null,
                                        modifier = Modifier.size(Dimensions.Icon.small)
                                    )
                                },
                                colors = SuggestionChipDefaults.suggestionChipColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    iconContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                border = null
                            )
                        }

                        Spacer(modifier = Modifier.height(Spacing.sm))

                        // Amount field (currency dropdown + decimal input)
                        InPlaceAmountField(
                            amount = uiState.amount,
                            onAmountChange = viewModel::updateTransactionAmount,
                            currency = uiState.currency,
                            onCurrencyChange = viewModel::updateTransactionCurrency,
                            amountColor = typeColor,
                            focusRequester = amountFocusRequester,
                            onFocusChanged = { amountFocused = it }
                        )
                        amountSumHint(uiState.amount, uiState.currency)?.let { hint ->
                            Text(
                                text = hint.text,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (hint.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = Spacing.xxs)
                            )
                        }

                        // Category Pill (hidden on transfer)
                        if (!isTransfer) {
                            Surface(
                                shape = RoundedCornerShape(24.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                                modifier = Modifier
                                    .padding(top = Spacing.sm)
                                    .clickable {
                                        dismissKeyboardAndOpen {
                                            showCategoryPicker = true
                                        }
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Surface(
                                        shape = CircleShape,
                                        color = if (pendingSplits.isNotEmpty()) Color(0xFFD49B24) else Color.White,
                                        shadowElevation = 2.dp,
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier.fillMaxSize().padding(5.dp)
                                        ) {
                                            if (pendingSplits.isNotEmpty()) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Filled.CallSplit,
                                                    contentDescription = null,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            } else {
                                                val emoji = currentCategoryEntity?.icon?.takeIf { it.isNotBlank() }
                                                if (emoji != null) {
                                                    EmojiGlyph(emoji = emoji, box = 18.dp)
                                                } else {
                                                    CategoryIcon(
                                                        category = uiState.category,
                                                        size = 18.dp
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    Text(
                                        text = if (pendingSplits.isNotEmpty()) {
                                            pluralStringResource(R.plurals.txn_detail_split_categories, pendingSplits.size, pendingSplits.size)
                                        } else {
                                            categoryLabel(uiState.category)
                                        },
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }

                        // Reimbursable chip / indicator (EXPENSE & CREDIT only)
                        val isExpOrCredit = uiState.transactionType == TransactionType.EXPENSE ||
                            uiState.transactionType == TransactionType.CREDIT
                        if (isExpOrCredit) {
                            Spacer(modifier = Modifier.height(Spacing.md))
                            val currentReimb = pendingReimbursable
                            if (currentReimb != null) {
                                val dueText = currentReimb.dueAt.format(AppDates.dateFormatter())
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                    modifier = Modifier
                                        .clip(MaterialTheme.shapes.small)
                                        .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                            dismissKeyboardAndOpen {
                                                reimbursableAutoFocus = false
                                                showReimbursableDialog = true
                                            }
                                        }
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.reimbursable_hero_expected,
                                            com.pennywiseai.tracker.utils.CurrencyFormatter.formatCurrency(
                                                currentReimb.amount,
                                                uiState.currency,
                                                maskIfHidden = false
                                            ),
                                            dueText
                                        ),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                        modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xxs)
                                    )
                                }
                            } else {
                                Text(
                                    text = stringResource(R.string.reimbursable_hero_mark_chip),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .clip(MaterialTheme.shapes.small)
                                        .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                            val parsedAmount = AmountInput.value(
                                                uiState.amount,
                                                com.pennywiseai.tracker.utils.CurrencyFormatter.fractionDigits(uiState.currency)
                                            )
                                            if (parsedAmount == null || parsedAmount.signum() <= 0) {
                                                Toast.makeText(
                                                    context,
                                                    R.string.reimbursable_enter_amount_first,
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            } else {
                                                dismissKeyboardAndOpen {
                                                    reimbursableAutoFocus = true
                                                    showReimbursableDialog = true
                                                }
                                            }
                                        }
                                        .padding(horizontal = Spacing.sm, vertical = Spacing.xxs)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(Spacing.md))

                // ── Exclude from Analytics Card ──
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp)),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.setExcludedFromAnalytics(!uiState.excludedFromAnalytics) }
                            .padding(Spacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        Icon(
                            Icons.Default.QueryStats,
                            contentDescription = null,
                            modifier = Modifier.size(Dimensions.Icon.medium),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.txn_detail_exclude_analytics_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(R.string.txn_detail_exclude_analytics_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = uiState.excludedFromAnalytics,
                            onCheckedChange = null
                        )
                    }
                }

                // ── Split Breakdown ──
                if (pendingSplits.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(Spacing.md))
                    SplitBreakdownCard(
                        splits = pendingSplits,
                        currency = uiState.currency
                    )
                }

                Spacer(modifier = Modifier.height(Spacing.md))

                // ── Details Section Rows ──
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Date & Time
                    DetailInfoRow(
                        icon = Icons.Default.CalendarToday,
                        label = stringResource(R.string.txn_detail_label_date_time),
                        value = uiState.date.format(AppDates.dateTimeFormatter(weekday = true)),
                        onClick = {
                            dismissKeyboardAndOpen {
                                showDatePicker = true
                            }
                        }
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    // Bank / Account or Transfer row
                    val maskAccountLabel: @Composable (AccountBalanceEntity?, Int) -> String = { account, fallbackResId ->
                        when {
                            account == null -> stringResource(fallbackResId)
                            isPrivacyLocked && !account.bankName.equals("Cash", ignoreCase = true) -> AmountPrivacy.MASK
                            else -> account.displayLabel
                        }
                    }

                    if (isTransfer) {
                        TransferFlowRow(
                            fromValue = maskAccountLabel(uiState.selectedAccount, R.string.add_txn_from_account),
                            toValue = maskAccountLabel(uiState.toAccount, R.string.add_txn_to_account),
                            onFromClick = {
                                dismissKeyboardAndOpen {
                                    if (isPrivacyLocked) {
                                        activity?.let { act ->
                                            viewModel.unlockIncome(act) {
                                                showTransferFromPicker = true
                                            }
                                        } ?: run { showTransferFromPicker = true }
                                    } else {
                                        showTransferFromPicker = true
                                    }
                                }
                            },
                            onToClick = {
                                dismissKeyboardAndOpen {
                                    if (isPrivacyLocked) {
                                        activity?.let { act ->
                                            viewModel.unlockIncome(act) {
                                                showTransferToPicker = true
                                            }
                                        } ?: run { showTransferToPicker = true }
                                    } else {
                                        showTransferToPicker = true
                                    }
                                }
                            }
                        )
                    } else {
                        DetailInfoRow(
                            icon = Icons.Default.AccountBalance,
                            label = stringResource(R.string.txn_detail_label_bank),
                            value = maskAccountLabel(uiState.selectedAccount, R.string.add_txn_select_account),
                            onClick = {
                                dismissKeyboardAndOpen {
                                    if (isPrivacyLocked) {
                                        activity?.let { act ->
                                            viewModel.unlockIncome(act) {
                                                showAccountPicker = true
                                            }
                                        } ?: run { showAccountPicker = true }
                                    } else {
                                        showAccountPicker = true
                                    }
                                }
                            }
                        )
                    }

                    // Tags (placed above Description)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    DetailInfoRow(
                        icon = Icons.Default.Sell,
                        label = pluralStringResource(R.plurals.txn_detail_label_tags, uiState.tags.size),
                        value = if (uiState.tags.isNotEmpty()) uiState.tags.joinToString(", ") else stringResource(R.string.txn_detail_add_tag_hint),
                        onClick = {
                            dismissKeyboardAndOpen {
                                showTagEditorDialog = true
                            }
                        }
                    )

                    // Description / Notes
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    if (isEditingNotes) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Spacing.xs, vertical = Spacing.xs),
                            verticalAlignment = Alignment.Top
                        ) {
                            OutlinedTextField(
                                value = notesInputValue,
                                onValueChange = { notesInputValue = it },
                                modifier = Modifier
                                    .weight(1f)
                                    .focusRequester(notesFocusRequester),
                                label = { Text(stringResource(R.string.txn_detail_label_description)) },
                                minLines = 2,
                                maxLines = 5,
                                singleLine = false,
                                trailingIcon = {
                                    Column(
                                        verticalArrangement = Arrangement.Top,
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        IconButton(onClick = {
                                            viewModel.updateTransactionNotes(notesInputValue.text)
                                            isEditingNotes = false
                                        }) {
                                            Icon(Icons.Default.Check, contentDescription = "Save", tint = MaterialTheme.colorScheme.primary)
                                        }
                                        IconButton(onClick = {
                                            notesInputValue = TextFieldValue(uiState.notes, TextRange(uiState.notes.length))
                                            isEditingNotes = false
                                        }) {
                                            Icon(Icons.Default.Close, contentDescription = "Cancel")
                                        }
                                    }
                                }
                            )
                        }
                    } else {
                        DetailInfoRow(
                            icon = Icons.Default.Description,
                            label = stringResource(R.string.txn_detail_label_description),
                            value = uiState.notes.ifBlank { stringResource(R.string.txn_detail_add_note) },
                            onClick = {
                                dismissKeyboardIfAmountFilled()
                                notesInputValue = TextFieldValue(uiState.notes, TextRange(uiState.notes.length))
                                isEditingNotes = true
                            }
                        )
                    }

                    // Recurring
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    DetailInfoRow(
                        icon = Icons.Default.Repeat,
                        label = stringResource(R.string.txn_detail_label_status),
                        value = if (uiState.isRecurring) stringResource(R.string.txn_detail_status_recurring) else stringResource(R.string.txn_detail_status_one_time),
                        onClick = {
                            dismissKeyboardIfAmountFilled()
                            viewModel.updateTransactionRecurring(!uiState.isRecurring)
                        }
                    )

                    // Reference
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
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(
                                    onDone = {
                                        viewModel.updateTransactionReference(referenceInputValue.text)
                                        isEditingReference = false
                                    }
                                ),
                                trailingIcon = {
                                    Row {
                                        IconButton(onClick = {
                                            viewModel.updateTransactionReference(referenceInputValue.text)
                                            isEditingReference = false
                                        }) {
                                            Icon(Icons.Default.Check, contentDescription = "Save", tint = MaterialTheme.colorScheme.primary)
                                        }
                                        IconButton(onClick = {
                                            referenceInputValue = TextFieldValue(uiState.reference, TextRange(uiState.reference.length))
                                            isEditingReference = false
                                        }) {
                                            Icon(Icons.Default.Close, contentDescription = "Cancel")
                                        }
                                    }
                                }
                            )
                        }
                    } else {
                        DetailInfoRow(
                            icon = Icons.Default.Tag,
                            label = stringResource(R.string.txn_detail_label_reference),
                            value = uiState.reference.ifBlank { stringResource(R.string.txn_detail_add_reference) },
                            onClick = {
                                dismissKeyboardIfAmountFilled()
                                referenceInputValue = TextFieldValue(uiState.reference, TextRange(uiState.reference.length))
                                isEditingReference = true
                            }
                        )
                    }

                    // Receipt
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    DetailInfoRow(
                        icon = Icons.Default.Receipt,
                        label = stringResource(R.string.txn_detail_receipt),
                        value = when {
                            uiState.scanningReceipt -> stringResource(R.string.add_receipt_scanning)
                            uiState.checkingReceipt -> stringResource(R.string.add_receipt_checking)
                            uiState.receiptUri != null -> "1 attached"
                            else -> "+ Attach / Scan receipt"
                        },
                        onClick = {
                            if (uiState.checkingReceipt) {
                                viewModel.cancelReceiptCheck()
                            } else {
                                dismissKeyboardAndOpen {
                                    showReceiptOptionsSheet = true
                                }
                            }
                        }
                    )
                    uiState.receiptError?.asString()?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs)
                        )
                    }

                    // Location
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    val hasLocation = uiState.latitude != null && uiState.longitude != null
                    DetailInfoRow(
                        icon = Icons.Default.Place,
                        label = stringResource(R.string.txn_detail_location_title),
                        value = if (hasLocation) "%.4f, %.4f".format(Locale.US, uiState.latitude, uiState.longitude) else stringResource(R.string.txn_detail_location_add),
                        onClick = {
                            dismissKeyboardAndOpen {
                                showLocationDialog = true
                            }
                        }
                    )

                    // Group
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    val selectedGroup = availableGroups.find { it.id == uiState.selectedGroupId }
                    DetailInfoRow(
                        icon = Icons.Outlined.FolderOpen,
                        label = stringResource(R.string.txn_detail_group_title),
                        value = selectedGroup?.name ?: stringResource(R.string.txn_detail_menu_add_to_group),
                        onClick = {
                            dismissKeyboardAndOpen {
                                showGroupSheet = true
                            }
                        }
                    )

                    // Budget Impact (Income only)
                    if (uiState.transactionType == TransactionType.INCOME) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        val budgetImpactDesc = when (uiState.budgetImpactType) {
                            null -> stringResource(R.string.txn_detail_budget_impact_none)
                            BudgetImpactType.DEDUCT_SPENT -> "Deduct Spent (${uiState.budgetCategory ?: "Refund"})"
                            BudgetImpactType.ADD_TO_LIMIT -> stringResource(R.string.txn_detail_budget_impact_extra)
                        }
                        DetailInfoRow(
                            icon = Icons.Default.Savings,
                            label = stringResource(R.string.txn_detail_budget_impact),
                            value = budgetImpactDesc,
                            onClick = {
                                dismissKeyboardAndOpen {
                                    showBudgetImpactSheet = true
                                }
                            }
                        )
                    }
                }
            }

            // ── Sticky Save Button or Math Keyboard Bar ──
            if (amountFocused && isImeVisible) {
                AmountKeyboardBar(
                    onOperator = { op -> viewModel.updateTransactionAmount(AmountInput.append(uiState.amount, op)) },
                    onEquals = {
                        AmountInput.fold(
                            uiState.amount,
                            com.pennywiseai.tracker.utils.CurrencyFormatter.fractionDigits(uiState.currency)
                        )?.let(viewModel::updateTransactionAmount)
                    },
                    onDone = {
                        AmountInput.fold(
                            uiState.amount,
                            com.pennywiseai.tracker.utils.CurrencyFormatter.fractionDigits(uiState.currency)
                        )?.let(viewModel::updateTransactionAmount)
                        focusManager.clearFocus()
                        keyboardController?.hide()
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .imePadding()
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .background(
                            brush = Brush.verticalGradient(
                                colors = listOf(Color.Transparent, MaterialTheme.colorScheme.surface),
                                endY = with(LocalDensity.current) { Spacing.lg.toPx() }
                            )
                        ),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Button(
                        onClick = { viewModel.saveTransaction(onSuccess = onNavigateBack) },
                        enabled = uiState.isValid && !uiState.isLoading && !uiState.checkingReceipt,
                        modifier = Modifier
                            .padding(top = Spacing.lg)
                            .navigationBarsPadding()
                            .padding(horizontal = Dimensions.Padding.content)
                            .fillMaxWidth()
                            .height(56.dp),
                        shapes = ButtonDefaults.shapes()
                    ) {
                        if (uiState.isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(Dimensions.Icon.small),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Default.Done, contentDescription = null)
                            Spacer(Modifier.width(Spacing.sm))
                            Text(stringResource(R.string.add_save), style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
        }
    }

    // Reimbursable dialog
    if (showReimbursableDialog) {
        val parsedAmount = AmountInput.value(
            uiState.amount,
            com.pennywiseai.tracker.utils.CurrencyFormatter.fractionDigits(uiState.currency)
        )
        if (parsedAmount != null && parsedAmount.signum() > 0) {
            val currentReimb = pendingReimbursable
            ReimbursableDialog(
                maxAmount = parsedAmount,
                currency = uiState.currency,
                existingAmount = currentReimb?.amount,
                existingDueAt = currentReimb?.dueAt,
                existingRemind = currentReimb?.remind,
                defaultTime = uiState.date.toLocalTime(),
                autoFocusAndSelect = reimbursableAutoFocus,
                onSave = { amt, due, remind ->
                    viewModel.updatePendingReimbursable(
                        AddViewModel.PendingReimbursable(amt, due, remind)
                    )
                },
                onRemove = if (currentReimb != null) {
                    { viewModel.updatePendingReimbursable(null) }
                } else {
                    null
                },
                onDismiss = { showReimbursableDialog = false }
            )
        } else {
            showReimbursableDialog = false
        }
    }

    // Date & Time Picker
    if (showDatePicker) {
        SeamlessDateTimePicker(
            initialDateTime = uiState.date,
            onDateTimeSelected = { newDateTime ->
                showDatePicker = false
                viewModel.updateTransactionDate(newDateTime.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
            },
            onDismiss = { showDatePicker = false }
        )
    }

    // Category Picker
    if (showCategoryPicker) {
        QuickCategoryPickerSheet(
            currentCategory = uiState.category,
            categories = categories,
            onCategorySelected = { pickedCat: String ->
                showCategoryPicker = false
                viewModel.updatePendingSplits(emptyList())
                viewModel.updateTransactionCategory(pickedCat)
            },
            onSplitSelected = {
                showCategoryPicker = false
                showSplitEditorSheet = true
            },
            isSplit = pendingSplits.isNotEmpty(),
            onDismiss = { showCategoryPicker = false }
        )
    }

    // Split Editor Sheet
    if (showSplitEditorSheet) {
        val txAmount = uiState.amount.toBigDecimalOrNull() ?: BigDecimal.ZERO
        val draftTx = TransactionEntity(
            amount = txAmount,
            merchantName = uiState.merchant,
            category = uiState.category,
            dateTime = uiState.date,
            transactionType = uiState.transactionType,
            currency = uiState.currency,
            transactionHash = ""
        )
        SplitEditorModalSheet(
            transaction = draftTx,
            initialSplits = pendingSplits,
            availableCategories = categories.map { it.name },
            onSave = { updatedSplits ->
                showSplitEditorSheet = false
                viewModel.updatePendingSplits(updatedSplits)
                if (updatedSplits.isNotEmpty() && (uiState.amount.isBlank() || txAmount == BigDecimal.ZERO)) {
                    val total = updatedSplits.fold(BigDecimal.ZERO) { acc, s -> acc + s.amount }
                    viewModel.updateTransactionAmount(total.toPlainString())
                }
            },
            onDismiss = { showSplitEditorSheet = false }
        )
    }

    // Add Category Dialog
    if (showAddCategoryDialog) {
        CategoryEditDialog(
            defaultIsIncome = uiState.transactionType == TransactionType.INCOME,
            defaultIsInvestment = uiState.transactionType == TransactionType.INVESTMENT,
            lockType = true,
            parentOptions = categories,
            onDismiss = { showAddCategoryDialog = false },
            onSave = { name, color, _, _, icon, parentId, defaultTag ->
                viewModel.createAndSelectCategory(name, color, icon, parentId, defaultTag) { showAddCategoryDialog = false }
            }
        )
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text(stringResource(R.string.txn_entry_discard_title)) },
            dismissButton = {
                TextButton(
                    onClick = { showDiscardDialog = false }
                ) {
                    Text(stringResource(R.string.txn_entry_discard_no))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDiscardDialog = false
                        onNavigateBack()
                    }
                ) {
                    Text(stringResource(R.string.txn_entry_discard_yes))
                }
            }
        )
    }

    // Type Picker Sheet
    if (showTypePickerSheet) {
        TransactionTypePickerSheet(
            currentType = uiState.transactionType,
            onTypeSelected = { newType ->
                showTypePickerSheet = false
                viewModel.updateTransactionType(newType)
            },
            onDismiss = { showTypePickerSheet = false }
        )
    }

    // Account Picker (single)
    if (showAccountPicker) {
        AccountPickerSheet(
            accounts = pickerAccounts,
            currentBank = uiState.selectedAccount?.bankName,
            currentAccount = uiState.selectedAccount?.accountLast4,
            onAccountSelected = { bank, acct ->
                showAccountPicker = false
                val matched = accounts.firstOrNull { it.bankName == bank && it.accountLast4 == acct }
                viewModel.updateSelectedAccount(matched)
            },
            onDismiss = { showAccountPicker = false },
            isIncomeHiddenByDefault = isIncomeHiddenByDefault,
            onUnlock = { activity?.let { act -> viewModel.unlockIncome(act) } }
        )
    }

    // Transfer From Account Picker
    if (showTransferFromPicker) {
        AccountPickerSheet(
            accounts = pickerAccounts,
            currentBank = uiState.selectedAccount?.bankName,
            currentAccount = uiState.selectedAccount?.accountLast4,
            onAccountSelected = { bank, acct ->
                showTransferFromPicker = false
                val matched = accounts.firstOrNull { it.bankName == bank && it.accountLast4 == acct }
                viewModel.updateSelectedAccount(matched)
            },
            onDismiss = { showTransferFromPicker = false },
            isIncomeHiddenByDefault = isIncomeHiddenByDefault,
            onUnlock = { activity?.let { act -> viewModel.unlockIncome(act) } }
        )
    }

    // Transfer To Account Picker
    if (showTransferToPicker) {
        AccountPickerSheet(
            accounts = pickerAccounts,
            currentBank = uiState.toAccount?.bankName,
            currentAccount = uiState.toAccount?.accountLast4,
            onAccountSelected = { bank, acct ->
                showTransferToPicker = false
                val matched = accounts.firstOrNull { it.bankName == bank && it.accountLast4 == acct }
                viewModel.updateToAccount(matched)
            },
            onDismiss = { showTransferToPicker = false },
            isIncomeHiddenByDefault = isIncomeHiddenByDefault,
            onUnlock = { activity?.let { act -> viewModel.unlockIncome(act) } }
        )
    }

    // Tag Editor Dialog
    if (showTagEditorDialog) {
        val isExpenseOrCredit = uiState.transactionType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)
        val catDefaultTag = currentCategoryEntity?.defaultTag ?: "WANTS"
        TagEditorDialog(
            initialTags = uiState.tags,
            allAvailableTags = allTagNames,
            isExpenseOrCredit = isExpenseOrCredit,
            categoryDefaultTag = catDefaultTag,
            onConfirm = { updatedTags ->
                showTagEditorDialog = false
                viewModel.setTransactionTags(updatedTags)
            },
            onDismiss = { showTagEditorDialog = false }
        )
    }

    // Receipt Options Sheet
    if (showReceiptOptionsSheet) {
        ReceiptOptionsSheet(
            hasReceipt = uiState.receiptUri != null,
            onViewReceipt = {},
            onTakePhoto = {
                val uri = viewModel.createCameraUri()
                pendingCameraUri = uri
                cameraLauncher.launch(uri)
            },
            onChooseFromGallery = {
                galleryLauncher.launch("image/*")
            },
            onChoosePdf = pickPdf,
            onScanReceipt = {
                scanReceiptLauncher.launch("image/*")
            },
            onRemoveReceipt = {
                viewModel.updateReceiptUri(null)
            },
            onDismiss = { showReceiptOptionsSheet = false }
        )
    }

    // Location Dialog
    if (showLocationDialog) {
        val context = LocalContext.current
        var showMapPicker by remember { mutableStateOf(false) }
        var showLocationPermissionRationaleDialog by remember { mutableStateOf(false) }
        var rawInput by remember {
            mutableStateOf(
                if (uiState.latitude != null && uiState.longitude != null)
                    "%.5f, %.5f".format(Locale.US, uiState.latitude, uiState.longitude)
                else ""
            )
        }
        var inputError by remember { mutableStateOf<String?>(null) }
        val invalidStr = stringResource(R.string.txn_detail_location_invalid)
        val unableToGetLocStr = stringResource(R.string.location_unable_to_get)

        fun populateCurrentLocation() {
            val coords = viewModel.getCurrentLocation()
            if (coords != null) {
                rawInput = "%.5f, %.5f".format(Locale.US, coords.first, coords.second)
                inputError = null
            } else {
                inputError = unableToGetLocStr
            }
        }

        val locationPermissionLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestMultiplePermissions()
        ) { _ ->
            if (hasForegroundLocationPermission(context)) {
                populateCurrentLocation()
            } else {
                showLocationPermissionRationaleDialog = true
            }
        }

        AlertDialog(
            onDismissRequest = { showLocationDialog = false },
            title = { Text(stringResource(R.string.txn_detail_location_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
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
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (hasForegroundLocationPermission(context)) {
                                    populateCurrentLocation()
                                } else if (shouldShowForegroundLocationRationale(activity)) {
                                    showLocationPermissionRationaleDialog = true
                                } else {
                                    locationPermissionLauncher.launch(FOREGROUND_LOCATION_PERMISSIONS)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                            Spacer(Modifier.width(Spacing.xs))
                            Text(stringResource(R.string.txn_detail_location_use_current))
                        }

                        OutlinedButton(
                            onClick = { showMapPicker = true },
                            modifier = Modifier.fillMaxWidth(),
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Icon(Icons.Default.Map, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                            Spacer(Modifier.width(Spacing.xs))
                            Text(stringResource(R.string.txn_detail_location_pick_on_map))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val parsed = LocationUtils.parseCoordinates(rawInput)
                        if (parsed != null) {
                            viewModel.setLocation(parsed.first, parsed.second)
                            showLocationDialog = false
                        } else {
                            inputError = invalidStr
                        }
                    },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.add_save))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showLocationDialog = false },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.add_cancel))
                }
            }
        )

        if (showMapPicker) {
            val parsedCoords = LocationUtils.parseCoordinates(rawInput)
            com.pennywiseai.tracker.ui.components.MapPickerBottomSheet(
                initialLatitude = parsedCoords?.first ?: uiState.latitude,
                initialLongitude = parsedCoords?.second ?: uiState.longitude,
                onLocationPicked = { lat, lng ->
                    rawInput = "%.5f, %.5f".format(Locale.US, lat, lng)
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

    // Budget Impact Picker Sheet
    if (showBudgetImpactSheet) {
        val activeBudgetCategories by viewModel.activeBudgetCategories.collectAsStateWithLifecycle()
        val refundCategories by viewModel.refundCategories.collectAsStateWithLifecycle()
        val cats = if (uiState.budgetImpactType == BudgetImpactType.DEDUCT_SPENT) refundCategories else activeBudgetCategories
        BudgetImpactPickerSheet(
            currentImpact = uiState.budgetImpactType,
            currentCategory = uiState.budgetCategory,
            availableCategories = cats,
            onSelect = { impact, cat ->
                viewModel.updateBudgetImpactType(impact)
                viewModel.updateBudgetCategory(cat)
            },
            onDismiss = { showBudgetImpactSheet = false }
        )
    }

    // Mark As Loan Bottom Sheet
    if (showMarkAsLoanSheet) {
        val inferredDirection = if (uiState.transactionType == TransactionType.INCOME) {
            LoanDirection.BORROWED
        } else {
            LoanDirection.LENT
        }
        val txnAmount = uiState.amount.toBigDecimalOrNull() ?: BigDecimal.ZERO
        MarkAsLoanBottomSheet(
            transactionAmount = txnAmount,
            transactionCurrency = uiState.currency,
            direction = inferredDirection,
            recentPersonNames = distinctLoanPeople,
            onDismiss = {
                dismissKeyboardIfAmountFilled()
                showMarkAsLoanSheet = false
            },
            onConfirm = { personName, note, loanAmount ->
                viewModel.updatePendingLoan(
                    AddViewModel.PendingLoan(
                        personName = personName,
                        direction = inferredDirection,
                        note = note,
                        loanAmount = loanAmount
                    )
                )
                dismissKeyboardIfAmountFilled()
                showMarkAsLoanSheet = false
            }
        )
    }
}
