package com.pennywiseai.tracker.presentation.add

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.receipt.ReceiptManager
import com.pennywiseai.tracker.data.trip.tripClaiming
import com.pennywiseai.tracker.domain.model.AccountType
import com.pennywiseai.tracker.domain.model.getAccountType
import com.pennywiseai.tracker.presentation.accounts.icon
import com.pennywiseai.tracker.presentation.common.ReceiptPreview
import com.pennywiseai.tracker.presentation.transactions.CountsAsInvested
import com.pennywiseai.tracker.presentation.transactions.InvestIntoChips
import com.pennywiseai.tracker.presentation.transactions.transactionTypeLabel
import com.pennywiseai.tracker.ui.UiText
import com.pennywiseai.tracker.ui.components.AmountKeyboardBar
import com.pennywiseai.tracker.ui.components.CategoryChip
import com.pennywiseai.tracker.ui.components.CategoryEditDialog
import com.pennywiseai.tracker.ui.components.CategoryIcon
import com.pennywiseai.tracker.ui.components.ConnectedChoiceRow
import com.pennywiseai.tracker.ui.components.GroupBottomSheet
import com.pennywiseai.tracker.ui.components.QuickCategoryPickerSheet
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.SelectedCategoryIcon
import com.pennywiseai.tracker.ui.components.TagInputField
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.orSupporting
import com.pennywiseai.tracker.ui.components.rememberAmountEntry
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.text.rememberSyncedTextFieldState
import com.pennywiseai.tracker.ui.text.withCommittedText
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.money
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Which account picker the shared account menu is currently assigning to. */
private enum class AccountPickerTarget { FROM, TO }

/** The types on the face of the form; the rest sit under "More types". */
private val MAIN_TYPES = listOf(TransactionType.EXPENSE, TransactionType.INCOME, TransactionType.TRANSFER)

/** The leading glyph of an account row: the account's type, or a generic bank. */
@Composable
internal fun AccountGlyph(account: AccountBalanceEntity?) {
    Icon(
        (account?.getAccountType() ?: AccountType.SAVINGS).icon,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/**
 * The transaction form, in the order a person fills it: type → amount → merchant →
 * category / account / date → the optional rest folded under "More details" → Save,
 * kept above the keyboard.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TransactionTabContent(
    viewModel: AddViewModel,
    onSave: () -> Unit,
    onAddAccount: () -> Unit = {}
) {
    val uiState by viewModel.transactionUiState.collectAsStateWithLifecycle()
    // Without a pick, a running trip takes the row by itself.
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val shownGroup = uiState.group ?: tripClaiming(groups, uiState.transactionType, uiState.isRecurring, uiState.date).takeIf { uiState.joinTrip }
    val categories by viewModel.transactionCategories.collectAsStateWithLifecycle()
    val mostUsedCategories by viewModel.mostUsedCategories.collectAsStateWithLifecycle()
    // Non-null while the create dialog is open: its pre-filled name (#1058).
    var addCategoryName by remember { mutableStateOf<String?>(null) }
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()

    val alreadyRecorded by viewModel.alreadyRecorded.collectAsStateWithLifecycle()

    var showDatePicker by remember { mutableStateOf(false) }
    // Closing the picker would hand focus back to a text field and pop its keyboard up again.
    val focusManager = LocalFocusManager.current
    var showTimePicker by remember { mutableStateOf(false) }
    var showCategoryPicker by remember { mutableStateOf(false) }
    var showMoreTypes by remember { mutableStateOf(false) }
    // Which account picker is open (null = closed). For a TRANSFER this routes the
    // chosen account to either the FROM or TO row; for other types only FROM is used.
    var showGroupSheet by remember { mutableStateOf(false) }
    var accountPickerTarget by remember { mutableStateOf<AccountPickerTarget?>(null) }
    // The field takes a sum too ("120+35"). The form's amount is always what the sum comes
    // to (empty until it's finished), so Save checks that.
    val amountEntry = rememberAmountEntry(uiState.amount, viewModel::updateTransactionAmount, uiState.entryCurrency)
    var amountFocused by remember { mutableStateOf(false) }
    var moreOpen by rememberSaveable { mutableStateOf(false) }
    var saveBarHeight by remember { mutableIntStateOf(0) }

    val isTransfer = uiState.transactionType == TransactionType.TRANSFER
    // What "Scan receipt" filled in, or that it couldn't read the photo.
    val snackbarHostState = remember { SnackbarHostState() }
    val scanMessage = uiState.scanMessage?.asString()
    LaunchedEffect(scanMessage) {
        if (scanMessage != null) {
            snackbarHostState.showSnackbar(scanMessage)
            viewModel.scanMessageShown()
        }
    }
    // A budget impact without its category can't be saved: keep that field in view.
    val moreExpanded = moreOpen || (uiState.budgetImpactType != null && uiState.budgetCategory == null)

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .aboveSaveBar(saveBarHeight)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Dimensions.Padding.content, vertical = Dimensions.Padding.content),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            // ── Type: always three buttons, as a fourth cuts every label short. One picked
            // under More types takes Transfer's place, and Transfer moves into that menu. ──
            val shownTypes = if (uiState.transactionType in MAIN_TYPES) {
                MAIN_TYPES
            } else {
                MAIN_TYPES - TransactionType.TRANSFER + uiState.transactionType
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                ConnectedChoiceRow(
                    options = shownTypes,
                    selected = uiState.transactionType,
                    onSelect = viewModel::updateTransactionType,
                    label = { stringResource(transactionTypeLabel(it)) },
                    modifier = Modifier.weight(1f)
                )
                Box {
                    IconButton(onClick = { showMoreTypes = true }, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Rounded.MoreHoriz, contentDescription = stringResource(R.string.add_more_types))
                    }
                    DropdownMenu(
                        expanded = showMoreTypes,
                        onDismissRequest = { showMoreTypes = false },
                        shape = MaterialTheme.shapes.large
                    ) {
                        TransactionType.entries.filter { it !in shownTypes }.forEach { type ->
                            DropdownMenuItem(
                                text = { Text(stringResource(transactionTypeLabel(type))) },
                                onClick = {
                                    viewModel.updateTransactionType(type)
                                    showMoreTypes = false
                                }
                            )
                        }
                    }
                }
            }

            // ── Amount (or a sum, with the operator row on the keyboard) and its currency
            // (a transfer's is the From account's) ──
            val sumHint = amountEntry.sumHint
            TextField(
                state = amountEntry.state,
                inputTransformation = amountEntry.inputTransformation,
                label = { Text(stringResource(R.string.add_field_amount)) },
                textStyle = MaterialTheme.typography.headlineSmall.money(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                isError = sumHint?.isError ?: (uiState.amountError != null),
                supportingText = when {
                    sumHint != null -> { { Text(sumHint.text) } }
                    else -> uiState.amountError?.let { { Text(it.asString()) } }
                },
                leadingIcon = {
                    CurrencyButton(
                        currency = uiState.entryCurrency,
                        onPick = viewModel::updateTransactionCurrency,
                        enabled = !(isTransfer && uiState.selectedAccount != null)
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { state ->
                        // Leaving the field finishes the sum.
                        if (amountFocused && !state.isFocused) amountEntry.fold()
                        amountFocused = state.isFocused
                    },
                lineLimits = TextFieldLineLimits.SingleLine,
                shape = RoundedField.shape,
                colors = RoundedField.colors()
            )

            // ── Merchant: a transfer moves money between own accounts, so it has none ──
            if (!isTransfer) {
                TextField(
                    state = rememberSyncedTextFieldState(uiState.merchant, viewModel::updateTransactionMerchant),
                    label = { Text(stringResource(R.string.quick_add_where_hint)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    modifier = Modifier.fillMaxWidth(),
                    leadingIcon = { Icon(Icons.Default.Store, contentDescription = null) },
                    isError = uiState.merchantError != null,
                    supportingText = uiState.merchantError?.let { { Text(it.asString()) } },
                    shape = RoundedField.shape,
                    colors = RoundedField.colors()
                )
                val merchantSuggestions by viewModel.merchantSuggestions.collectAsStateWithLifecycle()
                MerchantSuggestionRow(merchantSuggestions, onPick = viewModel::pickMerchantSuggestion)
            }

            // ── Category / Account (From + To for a transfer) / Date ──
            val noAccount = stringResource(R.string.add_txn_no_account)
            val select = stringResource(R.string.add_select)
            val rows = 3
            GroupedList {
                if (isTransfer) {
                    PickerRow(
                        position = ListItemPosition.from(0, rows),
                        label = stringResource(R.string.add_txn_from_account),
                        value = uiState.selectedAccount?.displayLabel ?: select,
                        onClick = { focusManager.clearFocus(); accountPickerTarget = AccountPickerTarget.FROM },
                        leading = { AccountGlyph(uiState.selectedAccount) },
                        menu = {
                            AccountPickerSheet(
                                expanded = accountPickerTarget == AccountPickerTarget.FROM,
                                accounts = accounts.filter { it.id != uiState.toAccount?.id },
                                selected = uiState.selectedAccount,
                                onPick = { viewModel.updateSelectedAccount(it); accountPickerTarget = null },
                                onDismiss = { accountPickerTarget = null },
                                emptyHint = stringResource(R.string.rules_no_accounts),
                                onAddAccount = onAddAccount
                            )
                        }
                    )
                    PickerRow(
                        position = ListItemPosition.from(1, rows),
                        label = stringResource(R.string.add_txn_to_account),
                        value = uiState.toAccount?.displayLabel ?: select,
                        onClick = { focusManager.clearFocus(); accountPickerTarget = AccountPickerTarget.TO },
                        leading = { AccountGlyph(uiState.toAccount) },
                        menu = {
                            val from = uiState.selectedAccount
                            AccountPickerSheet(
                                expanded = accountPickerTarget == AccountPickerTarget.TO,
                                accounts = accounts.filter { from == null || (it.id != from.id) },
                                selected = uiState.toAccount,
                                onPick = { viewModel.updateToAccount(it); accountPickerTarget = null },
                                onDismiss = { accountPickerTarget = null },
                                emptyHint = stringResource(R.string.rules_no_accounts),
                                onAddAccount = onAddAccount
                            )
                        }
                    )
                } else {
                    val selectedCategory = categories.find { it.name == uiState.category }
                    PickerRow(
                        position = ListItemPosition.from(0, rows),
                        label = stringResource(R.string.add_field_category),
                        value = categoryLabel(uiState.category),
                        onClick = { focusManager.clearFocus(); showCategoryPicker = true },
                        leading = {
                            if (selectedCategory != null) {
                                CategoryChip(category = selectedCategory, showText = false)
                            } else {
                                Icon(Icons.Default.Category, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                        supporting = uiState.categoryError?.asString()
                    )
                    PickerRow(
                        position = ListItemPosition.from(1, rows),
                        label = stringResource(R.string.add_field_account),
                        value = uiState.selectedAccount?.displayLabel ?: noAccount,
                        valueColor = if (uiState.selectedAccount != null) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        onClick = { focusManager.clearFocus(); accountPickerTarget = AccountPickerTarget.FROM },
                        leading = { AccountGlyph(uiState.selectedAccount) },
                        menu = {
                            AccountPickerSheet(
                                expanded = accountPickerTarget == AccountPickerTarget.FROM,
                                accounts = accounts,
                                selected = uiState.selectedAccount,
                                onPick = { viewModel.updateSelectedAccount(it); accountPickerTarget = null },
                                onDismiss = { accountPickerTarget = null },
                                noneLabel = noAccount,
                                noneHint = stringResource(R.string.add_txn_no_account_hint)
                            )
                        }
                    )
                }
                PickerRow(
                    position = ListItemPosition.from(2, rows),
                    label = stringResource(R.string.add_field_date),
                    value = uiState.date.format(AppDates.dateFormatter()),
                    onClick = { focusManager.clearFocus(); showDatePicker = true },
                    leading = { Icon(Icons.Default.CalendarToday, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                )
            }

            if (uiState.crossesCurrencies) ReceivedAmountField(uiState, viewModel::updateReceivedAmount)

            if (uiState.transactionType == TransactionType.INVESTMENT) {
                InvestIntoChips(
                    accounts.filter { it.isInvestment && it.currency == uiState.currency },
                    label = { it.displayLabel },
                    onPick = viewModel::investInto
                )
            } else if (isTransfer && uiState.toAccount?.isInvestment == true && uiState.selectedAccount?.isInvestment != true &&
                // Saved in the paying account's currency: only the fund's own counts in it.
                uiState.toAccount?.currency == uiState.selectedAccount?.currency
            ) {
                CountsAsInvested()
            }

            alreadyRecorded?.let { AlreadyRecordedNote(it) }

            // ── More details: time, notes, reference, tags, budget impact, receipt ──
            val filled = listOfNotNull(
                stringResource(R.string.add_detail_notes).takeIf { uiState.notes.isNotBlank() },
                stringResource(R.string.add_detail_reference).takeIf { uiState.reference.isNotBlank() },
                "${stringResource(R.string.add_detail_tags)} (${uiState.tags.size})".takeIf { uiState.tags.isNotEmpty() },
                uiState.group?.name,
                stringResource(R.string.txn_detail_budget_impact).takeIf { uiState.budgetImpactType != null },
                stringResource(R.string.add_detail_receipt).takeIf { uiState.receiptUri != null }
            )
            val timeText = uiState.date.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(AppDates.locale()))
            GroupedList {
                MoreDetailsRow(
                    position = if (moreExpanded) ListItemPosition.Top else ListItemPosition.Single,
                    expanded = moreExpanded,
                    summary = filled.joinToString(" · ").ifEmpty { stringResource(R.string.add_more_details_hint) },
                    onToggle = { moreOpen = !moreExpanded }
                )
                if (moreExpanded) {
                    PickerRow(
                        position = ListItemPosition.Middle,
                        label = stringResource(R.string.add_field_time),
                        value = timeText,
                        onClick = { focusManager.clearFocus(); showTimePicker = true },
                        leading = { Icon(Icons.Default.Schedule, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    )
                    PickerRow(
                        position = ListItemPosition.Bottom,
                        label = stringResource(R.string.add_field_group),
                        value = shownGroup?.name ?: stringResource(R.string.add_no_group),
                        valueColor = if (shownGroup != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = { focusManager.clearFocus(); showGroupSheet = true },
                        leading = { Icon(Icons.Outlined.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    )
                }
            }
            if (moreExpanded) {
                TextField(
                    state = rememberSyncedTextFieldState(uiState.notes, viewModel::updateTransactionNotes),
                    label = { Text(stringResource(R.string.add_field_notes)) },
                    modifier = Modifier.fillMaxWidth(),
                    leadingIcon = { Icon(Icons.Default.Description, contentDescription = null) },
                    shape = RoundedField.shape,
                    colors = RoundedField.colors()
                )
                TextField(
                    state = rememberSyncedTextFieldState(uiState.reference, viewModel::updateTransactionReference),
                    label = { Text(stringResource(R.string.add_field_reference)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.fillMaxWidth(),
                    leadingIcon = { Icon(Icons.Default.Tag, contentDescription = null) },
                    shape = RoundedField.shape,
                    colors = RoundedField.colors()
                )
                val allTagNames by viewModel.allTagNames.collectAsStateWithLifecycle()
                TagInputField(
                    selectedTags = uiState.tags,
                    allTags = allTagNames,
                    onAddTag = viewModel::addTransactionTag,
                    onRemoveTag = viewModel::removeTransactionTag
                )
                if (uiState.transactionType == TransactionType.INCOME) {
                    val activeBudgetCategories by viewModel.activeBudgetCategories.collectAsStateWithLifecycle()
                    val refundCategories by viewModel.refundCategories.collectAsStateWithLifecycle()
                    AddBudgetImpactSection(
                        budgetImpactType = uiState.budgetImpactType,
                        budgetCategory = uiState.budgetCategory,
                        activeBudgetCategories = if (uiState.budgetImpactType == BudgetImpactType.DEDUCT_SPENT) refundCategories else activeBudgetCategories,
                        onImpactTypeChange = viewModel::updateBudgetImpactType,
                        onCategoryChange = viewModel::updateBudgetCategory
                    )
                }
                ReceiptPickerSection(
                    receiptUri = uiState.receiptUri,
                    onReceiptSelected = { uri -> viewModel.updateReceiptUri(uri) },
                    onReceiptRemoved = { viewModel.updateReceiptUri(null) },
                    onCreateCameraUri = { viewModel.createCameraUri() },
                    receiptError = uiState.receiptError?.asString(),
                    checking = uiState.checkingReceipt,
                    onCancelCheck = viewModel::cancelReceiptCheck,
                    // A transfer has no merchant or receipt total to fill in.
                    onScanReceipt = if (viewModel.canScanReceipts && !isTransfer) viewModel::scanReceipt else null,
                    scanning = uiState.scanningReceipt
                )
            }

            // Room for the Save bar laid over the end of the form.
            Spacer(modifier = Modifier.height(Dimensions.Component.fab + Spacing.xxl))
        }

        if (showGroupSheet) {
            GroupBottomSheet(
                currentGroup = shownGroup,
                availableGroups = groups,
                onDismiss = { showGroupSheet = false },
                onAddToGroup = { id -> viewModel.updateTransactionGroup(groups.find { it.id == id }); showGroupSheet = false },
                onRemoveFromGroup = { viewModel.updateTransactionGroup(null) },
                onCreateGroup = { name, note ->
                    viewModel.updateTransactionGroup(TransactionGroupEntity(name = name, note = note))
                    showGroupSheet = false
                }
            )
        }

        // A sheet, not a dropdown menu, so its search field can get the keyboard (#1058).
        if (showCategoryPicker) {
            QuickCategoryPickerSheet(
                currentCategory = uiState.category,
                categories = categories,
                onCategorySelected = {
                    viewModel.updateTransactionCategory(it)
                    showCategoryPicker = false
                },
                onDismiss = { showCategoryPicker = false },
                mostUsed = mostUsedCategories,
                onAddCategory = {
                    showCategoryPicker = false
                    addCategoryName = it
                }
            )
        }

        addCategoryName?.let { initialName ->
            // Why the last Add didn't land: the dialog stays open with it, over the field.
            var addCategoryError by remember { mutableStateOf<UiText?>(null) }
            CategoryEditDialog(
                defaultIsIncome = uiState.transactionType == TransactionType.INCOME,
                lockType = true,
                initialName = initialName,
                parentOptions = categories,
                onDismiss = { addCategoryName = null },
                onSave = { name, color, _, icon, parentId ->
                    // Close only once the category is created and selected, so the
                    // modal dialog blocks Save / type changes until it lands. A conflict
                    // keeps it open with the user's draft, as on Transaction details.
                    addCategoryError = null
                    viewModel.createAndSelectCategory(name, color, icon, parentId) { error ->
                        if (error == null) addCategoryName = null else addCategoryError = error
                    }
                },
                saveError = addCategoryError?.asString()
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .imePadding()
                .navigationBarsPadding()
                .padding(bottom = Dimensions.Component.fab + Spacing.lg)
        ) { data -> Snackbar(data, shape = MaterialTheme.shapes.large) }

        // While the amount is being typed, the operator row takes Save's place on the keyboard.
        if (amountFocused && WindowInsets.isImeVisible) {
            AmountKeyboardBar(
                onOperator = amountEntry::operator,
                onEquals = amountEntry::fold,
                onDone = {
                    amountEntry.fold()
                    focusManager.clearFocus()
                },
                // The screen's scaffold already pads for the navigation bar, which the
                // keyboard's inset includes: only the rest of the keyboard's height here.
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.ime.exclude(WindowInsets.navigationBars))
            )
        } else {
            SaveBar(
                error = uiState.error?.asString() ?: uiState.receiptError?.takeUnless { moreExpanded }?.asString(),
                // "120+" counts as 120 for the form, but booking it would drop the rest of the sum.
                enabled = uiState.isValid && !uiState.isLoading && !uiState.checkingReceipt && !uiState.scanningReceipt &&
                    !amountEntry.isUnfinished,
                loading = uiState.isLoading,
                // Checked again here: an operator typed in the same frame as the tap isn't drawn yet.
                onClick = withCommittedText {
                    if (!amountEntry.isUnfinished) {
                        viewModel.saveTransaction(onSuccess = onSave)
                    }
                },
                onHeight = { saveBarHeight = it },
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }

    if (showDatePicker) {
        AddDatePickerDialog(
            initial = uiState.date.toLocalDate(),
            onPick = viewModel::updateTransactionDate,
            onDismiss = { showDatePicker = false }
        )
    }

    if (showTimePicker) {
        val timePickerState = rememberTimePickerState(
            initialHour = uiState.date.hour,
            initialMinute = uiState.date.minute
        )
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            title = { Text(stringResource(R.string.add_select_time)) },
            text = { TimePicker(state = timePickerState) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.updateTransactionTime(timePickerState.hour, timePickerState.minute)
                        showTimePicker = false
                    },
                    shapes = ButtonDefaults.shapes()
                ) { Text(stringResource(R.string.add_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { showTimePicker = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.add_cancel)) }
            }
        )
    }
}

/**
 * While typing, ends a form's scrolling area above its [SaveBar], [height] pixels tall, so the
 * field being typed in scrolls clear of the bar instead of behind it. Otherwise the form runs on
 * under the bar's fade.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Modifier.aboveSaveBar(height: Int): Modifier =
    if (WindowInsets.isImeVisible) padding(bottom = with(LocalDensity.current) { height.toDp() }) else this

/**
 * Save, pinned to the bottom above the keyboard, with a save failure said right above it
 * (the draft stays, so the user can fix it and try again).
 */
@Composable
internal fun SaveBar(
    error: String?,
    enabled: Boolean,
    loading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** The bar's height in pixels, without the keyboard or navigation bar below it. */
    onHeight: (Int) -> Unit = {}
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            // Fade in above the bar only; behind it stays solid, so a disabled
            // (translucent) Save never shows the form through it.
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Transparent, MaterialTheme.colorScheme.surface),
                    endY = with(LocalDensity.current) { Spacing.lg.toPx() }
                )
            )
            .imePadding()
            .navigationBarsPadding()
            .onSizeChanged { onHeight(it.height) }
            .padding(horizontal = Dimensions.Padding.content)
            .padding(top = Spacing.lg, bottom = Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        error?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = Dimensions.Component.fab),
            shapes = ButtonDefaults.shapes()
        ) {
            if (loading) {
                LoadingIndicator(modifier = Modifier.size(Dimensions.Icon.medium))
            } else {
                Icon(Icons.Default.Done, contentDescription = null)
                Spacer(Modifier.width(Spacing.sm))
                Text(stringResource(R.string.add_save), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
fun ReceiptPickerSection(
    receiptUri: android.net.Uri?,
    onReceiptSelected: (android.net.Uri) -> Unit,
    onReceiptRemoved: () -> Unit,
    onCreateCameraUri: () -> android.net.Uri,
    receiptError: String? = null,
    checking: Boolean = false,
    onCancelCheck: () -> Unit = {},
    // Null hides "Scan receipt" (F-Droid has no OCR, and only the Add form fills from it).
    onScanReceipt: ((android.net.Uri) -> Unit)? = null,
    scanning: Boolean = false
) {
    // Whether the photo being picked is to be scanned, or only attached.
    var scanPick by rememberSaveable { mutableStateOf(false) }
    val deliver: (android.net.Uri?) -> Unit = { uri ->
        val scan = onScanReceipt?.takeIf { scanPick }
        scanPick = false
        uri?.let { if (scan != null) scan(it) else onReceiptSelected(it) }
    }
    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri -> deliver(uri) }
    // Some phones report a photo picker that is switched off; the plain file chooser still lists photos.
    val galleryFallbackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri -> deliver(uri) }

    val pdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { onReceiptSelected(it) } }

    // Saved with [scanPick]: the camera app can outlive this activity, and its photo still lands here.
    var cameraUri by rememberSaveable { mutableStateOf<android.net.Uri?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success -> deliver(cameraUri?.takeIf { success }) }

    val context = LocalContext.current
    // A picker with no app behind it says so instead of crashing.
    val launchPicker: (() -> Unit) -> Unit = { launch ->
        try {
            launch()
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.add_receipt_no_app, Toast.LENGTH_SHORT).show()
        }
    }
    val pickPhoto = {
        scanPick = false
        try {
            galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: ActivityNotFoundException) {
            launchPicker { galleryFallbackLauncher.launch("image/*") }
        }
    }
    val takePhoto = {
        scanPick = false
        val uri = onCreateCameraUri()
        cameraUri = uri
        launchPicker { cameraLauncher.launch(uri) }
    }
    val pickPdf = { launchPicker { pdfLauncher.launch(arrayOf(ReceiptManager.PDF_MIME)) } }
    // Photos only: a PDF keeps the attach-only flow.
    val scanPhoto = {
        pickPhoto()
        scanPick = true
    }
    val scanWithCamera = {
        takePhoto()
        scanPick = true
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Text(
            text = stringResource(R.string.add_receipt),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Above the buttons, so it's in sight where the file was picked rather than
        // under the Add screen's floating Save bar.
        if (checking) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(Dimensions.Icon.small),
                    strokeWidth = 2.dp
                )
                Text(
                    text = stringResource(R.string.add_receipt_checking),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f, fill = false)
                )
                // A provider that never answers would otherwise hold Save off for good.
                TextButton(onClick = onCancelCheck, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.add_receipt_check_cancel))
                }
            }
        }

        if (onScanReceipt != null) {
            var showScanMenu by remember { mutableStateOf(false) }
            Box {
                FilledTonalButton(
                    onClick = { showScanMenu = true },
                    enabled = !scanning,
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    if (scanning) {
                        CircularProgressIndicator(modifier = Modifier.size(Dimensions.Icon.small), strokeWidth = Spacing.xxs)
                    } else {
                        Icon(Icons.Default.DocumentScanner, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                    }
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(stringResource(if (scanning) R.string.add_receipt_scanning else R.string.add_receipt_scan))
                }
                DropdownMenu(expanded = showScanMenu, onDismissRequest = { showScanMenu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.add_receipt_gallery)) },
                        leadingIcon = { Icon(Icons.Default.Image, contentDescription = null) },
                        onClick = {
                            showScanMenu = false
                            scanPhoto()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.add_receipt_camera)) },
                        leadingIcon = { Icon(Icons.Default.CameraAlt, contentDescription = null) },
                        onClick = {
                            showScanMenu = false
                            scanWithCamera()
                        }
                    )
                }
            }
        }

        receiptError?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                // TalkBack reads out a rejected file, which appears without a screen change.
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }

        if (receiptUri != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.medium)
            ) {
                ReceiptPreview(
                    uri = receiptUri,
                    contentDescription = stringResource(R.string.add_receipt_image),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 160.dp)
                )
                FilledIconButton(
                    onClick = onReceiptRemoved,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .minimumInteractiveComponentSize()
                        .size(28.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    ),
                    shapes = IconButtonDefaults.shapes()
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = stringResource(R.string.add_receipt_remove),
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
            // Swaps in another file; the current one stays until the new one passes its check.
            var showReplaceMenu by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(
                    onClick = { showReplaceMenu = true },
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(Icons.Default.SwapHoriz, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.add_receipt_replace))
                }
                DropdownMenu(expanded = showReplaceMenu, onDismissRequest = { showReplaceMenu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.add_receipt_gallery)) },
                        leadingIcon = { Icon(Icons.Default.Image, contentDescription = null) },
                        onClick = {
                            showReplaceMenu = false
                            pickPhoto()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.add_receipt_camera)) },
                        leadingIcon = { Icon(Icons.Default.CameraAlt, contentDescription = null) },
                        onClick = {
                            showReplaceMenu = false
                            takePhoto()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.add_receipt_pdf)) },
                        leadingIcon = { Icon(Icons.Default.PictureAsPdf, contentDescription = null) },
                        onClick = {
                            showReplaceMenu = false
                            pickPdf()
                        }
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                OutlinedButton(
                    onClick = pickPhoto,
                    modifier = Modifier.weight(1f),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.add_receipt_gallery))
                }
                OutlinedButton(
                    onClick = takePhoto,
                    modifier = Modifier.weight(1f),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.add_receipt_camera))
                }
            }
            OutlinedButton(
                onClick = pickPdf,
                modifier = Modifier.fillMaxWidth(),
                shapes = ButtonDefaults.shapes()
            ) {
                Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                Spacer(modifier = Modifier.width(Spacing.xs))
                Text(stringResource(R.string.add_receipt_pdf))
            }
        }
    }
}

/** What the receipt picker says when a picked PDF is turned away. */
fun ReceiptManager.PdfProblem.message(): UiText = UiText.Res(
    when (this) {
        ReceiptManager.PdfProblem.TOO_LARGE -> R.string.add_receipt_pdf_too_large
        ReceiptManager.PdfProblem.UNREADABLE -> R.string.add_receipt_pdf_unreadable
    }
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddBudgetImpactSection(
    budgetImpactType: BudgetImpactType?,
    budgetCategory: String?,
    activeBudgetCategories: List<String>,
    onImpactTypeChange: (BudgetImpactType?) -> Unit,
    onCategoryChange: (String?) -> Unit
) {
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
            onSelect = onImpactTypeChange,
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
                    shape = RoundedField.shape,
                    state = rememberSyncedTextFieldState(
                        budgetCategory?.let { categoryLabel(it) } ?: stringResource(R.string.txn_detail_budget_select_category)
                    ) {},
                    readOnly = true,
                    label = { Text(stringResource(R.string.txn_detail_budget_category)) },
                    leadingIcon = budgetCategory?.let { { SelectedCategoryIcon(it) } },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                    colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors()
                )
                ExposedDropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                    shape = MaterialTheme.shapes.large
                ) {
                    if (activeBudgetCategories.isEmpty()) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.txn_detail_budget_no_categories)) },
                            onClick = { expanded = false },
                            enabled = false
                        )
                    } else {
                        activeBudgetCategories.forEach { category ->
                            DropdownMenuItem(
                                text = { Text(categoryLabel(category)) },
                                leadingIcon = { CategoryIcon(category, size = Dimensions.Icon.inline, decorative = true) },
                                onClick = {
                                    onCategoryChange(category)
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

/** What reached the To account of a transfer between two currencies, with the rate the two amounts come to. */
@Composable
private fun ReceivedAmountField(state: TransactionUiState, onChange: (String) -> Unit) {
    val to = state.toAccount?.currency ?: return
    val entry = rememberAmountEntry(state.receivedAmount, onChange, to)
    val rate = transferRate(state.amount, state.entryCurrency, state.receivedAmount, to)
    TextField(
        state = entry.state,
        inputTransformation = entry.inputTransformation,
        label = { Text(stringResource(R.string.add_transfer_received)) },
        textStyle = MaterialTheme.typography.headlineSmall.money(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        isError = entry.sumHint?.isError == true,
        supportingText = entry.sumHint.orSupporting {
            Text(
                when {
                    rate == null -> stringResource(R.string.add_transfer_received_hint)
                    state.receivedTyped -> rate
                    else -> stringResource(R.string.add_transfer_rate, rate)
                }
            )
        },
        leadingIcon = { CurrencyButton(currency = to, onPick = {}, enabled = false) },
        modifier = Modifier.fillMaxWidth().then(entry.modifier),
        lineLimits = TextFieldLineLimits.SingleLine,
        shape = RoundedField.shape,
        colors = RoundedField.colors()
    )
}

/** "$1 = ৳121.50", from the stronger currency so the figure keeps its digits; null until both amounts are in. */
internal fun transferRate(sent: String, from: String, received: String, to: String): String? {
    val out = sent.toBigDecimalOrNull()?.takeIf { it.signum() > 0 } ?: return null
    val arrived = received.toBigDecimalOrNull()?.takeIf { it.signum() > 0 } ?: return null
    val (strong, weak) = if (out >= arrived) (arrived to to) to (out to from) else (out to from) to (arrived to to)
    val rate = weak.first.divide(strong.first, 2, RoundingMode.HALF_UP)
    return "${CurrencyFormatter.formatCurrency(BigDecimal.ONE, strong.second, maskIfHidden = false)} = ${CurrencyFormatter.formatCurrency(rate, weak.second, maskIfHidden = false)}"
}
