package com.pennywiseai.tracker.presentation.add

import android.content.ActivityNotFoundException
import android.widget.Toast
import com.pennywiseai.tracker.utils.AppDates

import com.pennywiseai.tracker.presentation.transactions.transactionTypeLabel
import com.pennywiseai.tracker.R
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import com.pennywiseai.tracker.utils.LocationUtils
import com.pennywiseai.tracker.utils.findFragmentActivity
import com.pennywiseai.tracker.utils.FOREGROUND_LOCATION_PERMISSIONS
import com.pennywiseai.tracker.utils.LocationPermissionRationaleDialog
import com.pennywiseai.tracker.utils.hasForegroundLocationPermission
import com.pennywiseai.tracker.utils.shouldShowForegroundLocationRationale
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import com.pennywiseai.tracker.domain.model.AmountInput
import com.pennywiseai.tracker.ui.components.AmountKeyboardBar
import com.pennywiseai.tracker.ui.components.amountSumHint
import com.pennywiseai.tracker.ui.components.normalizeAmount
import com.pennywiseai.tracker.ui.components.rememberDecimalComma
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.receipt.ReceiptManager
import com.pennywiseai.tracker.presentation.common.ReceiptPreview
import com.pennywiseai.tracker.presentation.categories.CategoryEditDialog
import com.pennywiseai.tracker.ui.components.CategoryMenuItems
import com.pennywiseai.tracker.ui.components.ConnectedChoiceRow
import com.pennywiseai.tracker.ui.components.SelectedCategoryIcon
import com.pennywiseai.tracker.ui.components.CategoryChip
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.domain.model.displayName
import com.pennywiseai.tracker.domain.model.getAccountType
import com.pennywiseai.tracker.domain.model.icon
import com.pennywiseai.tracker.presentation.accounts.AccountType
import com.pennywiseai.tracker.ui.components.TagInputField
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.UiText
import androidx.compose.ui.platform.LocalDensity
import java.time.format.DateTimeFormatter
import java.util.Locale
import com.pennywiseai.tracker.ui.icons.categoryLabel
import androidx.compose.ui.platform.LocalDensity

// Reusable filled text field colors with no indicator
@Composable
private fun filledFieldColors() = TextFieldDefaults.colors(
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

private val topShape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 4.dp, bottomEnd = 4.dp)
private val bottomShape = RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp, bottomStart = 16.dp, bottomEnd = 16.dp)
private val middleShape = RoundedCornerShape(4.dp)
private val fullShape = RoundedCornerShape(16.dp)

/** Which account picker the shared account dropdown is currently assigning to. */
private enum class AccountPickerTarget { FROM, TO }

/**
 * Tappable account card used by the single-account picker and by both legs of a
 * TRANSFER. Shows the selected account (alias when set, else bank name, with a
 * ••last4 subtitle) or [placeholder], with a clear button when an account is
 * set. The alias line matches the dropdown items so the account doesn't change
 * name the moment the menu closes (#637).
 */
@Composable
private fun AccountSelectorCard(
    account: AccountBalanceEntity?,
    placeholder: String,
    shape: androidx.compose.ui.graphics.Shape,
    onClick: () -> Unit,
    onClear: () -> Unit,
    isPrivacyLocked: Boolean = false
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = null
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                (account?.getAccountType() ?: AccountType.SAVINGS).icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Column(modifier = Modifier.weight(1f)) {
                val isNonCashMasked = isPrivacyLocked && account != null && account.getAccountType() != AccountType.CASH
                Text(
                    text = when {
                        isNonCashMasked -> com.pennywiseai.tracker.utils.AmountPrivacy.MASK
                        account != null -> account.alias?.takeIf { a -> a.isNotBlank() } ?: account.bankName
                        else -> placeholder
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (account != null)
                        MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (account != null &&
                    !isNonCashMasked &&
                    account.accountLast4 != AccountBalanceEntity.WALLET_ACCOUNT_MARKER) {
                    Text(
                        text = "••${account.accountLast4}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (account != null) {
                IconButton(
                    onClick = onClear,
                    modifier = Modifier.size(24.dp),
                    shapes = IconButtonDefaults.shapes()
                ) {
                    Icon(
                        Icons.Default.Clear,
                        contentDescription = stringResource(R.string.add_clear),
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Icon(
                Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TransactionTabContent(
    viewModel: AddViewModel,
    onSave: () -> Unit
) {
    val uiState by viewModel.transactionUiState.collectAsState()
    val categories by viewModel.transactionCategories.collectAsStateWithLifecycle()
    var showAddCategoryDialog by remember { mutableStateOf(false) }
    val accounts by viewModel.accounts.collectAsState()
    val isIncomeHiddenByDefault by viewModel.isIncomeHiddenByDefault.collectAsStateWithLifecycle(false)
    val isPrivacyLocked = com.pennywiseai.tracker.utils.AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault)
    val availableGroups by viewModel.availableGroups.collectAsState()

    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    var showCategoryMenu by remember { mutableStateOf(false) }
    var showLocationDialog by remember { mutableStateOf(false) }
    var showGroupSheet by remember { mutableStateOf(false) }
    // Which account picker is open (null = closed). For a TRANSFER this routes the
    // chosen account to either the FROM or TO card; for other types only FROM is used.
    var accountPickerTarget by remember { mutableStateOf<AccountPickerTarget?>(null) }
    var showCurrencyMenu by remember { mutableStateOf(false) }

    var amountFieldValue by remember {
        mutableStateOf(
            TextFieldValue(
                text = uiState.amount,
                selection = TextRange(uiState.amount.length)
            )
        )
    }
    LaunchedEffect(uiState.amount) {
        if (uiState.amount != amountFieldValue.text) {
            amountFieldValue = TextFieldValue(
                text = uiState.amount,
                selection = TextRange(uiState.amount.length)
            )
        }
    }

    val amountFocusRequester = remember { FocusRequester() }
    var amountFocused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val decimalComma = rememberDecimalComma()
    val amountHint = amountSumHint(amountFieldValue.text, uiState.currency)
    LaunchedEffect(Unit) {
        delay(100)
        amountFieldValue = amountFieldValue.copy(selection = TextRange(amountFieldValue.text.length))
        amountFocusRequester.requestFocus()
    }

    val isTransfer = uiState.transactionType == TransactionType.TRANSFER

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Dimensions.Padding.content, vertical = Dimensions.Padding.content),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            // ── Amount ──
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalAlignment = Alignment.Top
            ) {
                ExposedDropdownMenuBox(
                    expanded = showCurrencyMenu,
                    onExpandedChange = { showCurrencyMenu = it },
                    modifier = Modifier.width(130.dp)
                ) {
                    TextField(
                        value = "${CurrencyFormatter.getCurrencySymbol(uiState.currency)} ${uiState.currency}",
                        onValueChange = {},
                        readOnly = true,
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = showCurrencyMenu) },
                        modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                        singleLine = true,
                        shape = fullShape,
                        colors = filledFieldColors()
                    )
                    ExposedDropdownMenu(
                        expanded = showCurrencyMenu,
                        onDismissRequest = { showCurrencyMenu = false }
                    ) {
                        CurrencyFormatter.getSupportedCurrencies().forEach { currency ->
                            DropdownMenuItem(
                                text = { Text("${CurrencyFormatter.getCurrencySymbol(currency)} $currency") },
                                onClick = {
                                    viewModel.updateTransactionCurrency(currency)
                                    showCurrencyMenu = false
                                }
                            )
                        }
                    }
                }

                TextField(
                    value = amountFieldValue,
                    onValueChange = { next ->
                        val cleaned = normalizeAmount(
                            next.text,
                            CurrencyFormatter.fractionDigits(uiState.currency),
                            decimalComma,
                            before = amountFieldValue.text
                        )
                        if (cleaned != null) {
                            amountFieldValue = if (cleaned == next.text) {
                                next
                            } else {
                                next.copy(text = cleaned, selection = TextRange(cleaned.length))
                            }
                            if (cleaned != uiState.amount) {
                                viewModel.updateTransactionAmount(cleaned)
                            }
                        }
                    },
                    label = { Text(stringResource(R.string.add_field_amount), fontWeight = FontWeight.SemiBold) },
                    textStyle = MaterialTheme.typography.headlineSmall,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    isError = uiState.amountError != null || amountHint?.isError == true,
                    supportingText = amountHint?.let { h ->
                        {
                            Text(
                                text = h.text,
                                color = if (h.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } ?: uiState.amountError?.let { { Text(it.asString()) } },
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { amountFocused = it.isFocused }
                        .focusRequester(amountFocusRequester),
                    singleLine = true,
                    shape = fullShape,
                    colors = filledFieldColors()
                )
            }

            // ── Merchant + Notes + Reference (connected cards) ──
            // Merchant is meaningless for a TRANSFER (it moves money between own
            // accounts), so hide it and start the group at Notes.
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(1.5.dp)
            ) {
                if (!isTransfer) {
                    val merchantSuggestions by viewModel.merchantSuggestions.collectAsStateWithLifecycle()
                    var showMerchantSuggestions by remember { mutableStateOf(false) }

                    ExposedDropdownMenuBox(
                        expanded = showMerchantSuggestions && merchantSuggestions.isNotEmpty(),
                        onExpandedChange = { showMerchantSuggestions = it },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        TextField(
                            value = uiState.merchant,
                            onValueChange = {
                                viewModel.updateTransactionMerchant(it)
                                showMerchantSuggestions = true
                            },
                            label = { Text(stringResource(R.string.add_field_merchant), fontWeight = FontWeight.SemiBold) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
                            shape = topShape,
                            leadingIcon = { Icon(Icons.Default.Store, contentDescription = null) },
                            isError = uiState.merchantError != null,
                            supportingText = uiState.merchantError?.let { { Text(it.asString()) } },
                            colors = filledFieldColors()
                        )

                        ExposedDropdownMenu(
                            expanded = showMerchantSuggestions && merchantSuggestions.isNotEmpty(),
                            onDismissRequest = { showMerchantSuggestions = false }
                        ) {
                            merchantSuggestions.forEach { suggestion ->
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
                                        viewModel.selectMerchantSuggestion(suggestion)
                                        showMerchantSuggestions = false
                                    }
                                )
                            }
                        }
                    }
                }

                TextField(
                    value = uiState.notes,
                    onValueChange = viewModel::updateTransactionNotes,
                    label = { Text(stringResource(R.string.add_field_notes), fontWeight = FontWeight.SemiBold) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = if (isTransfer) topShape else middleShape,
                    leadingIcon = { Icon(Icons.Default.Description, contentDescription = null) },
                    colors = filledFieldColors()
                )

                TextField(
                    value = uiState.reference,
                    onValueChange = viewModel::updateTransactionReference,
                    label = { Text(stringResource(R.string.add_field_reference), fontWeight = FontWeight.SemiBold) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = bottomShape,
                    leadingIcon = { Icon(Icons.Default.Tag, contentDescription = null) },
                    colors = filledFieldColors()
                )
            }

            // ── Tags (create or select existing) ──
            val allTagNames by viewModel.allTagNames.collectAsState()
            TagInputField(
                selectedTags = uiState.tags,
                allTags = allTagNames,
                onAddTag = viewModel::addTransactionTag,
                onRemoveTag = viewModel::removeTransactionTag
            )

            // ── Transaction Type chips ──
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                TransactionType.values().forEach { type ->
                    FilterChip(
                        selected = uiState.transactionType == type,
                        shapes = FilterChipDefaults.shapes(),
                        onClick = { viewModel.updateTransactionType(type) },
                        label = {
                            Text(stringResource(transactionTypeLabel(type)))
                        },
                        leadingIcon = if (uiState.transactionType == type) {
                            {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(Dimensions.Icon.small)
                                )
                            }
                        } else null,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(0.7f),
                            labelColor = MaterialTheme.colorScheme.onSurface
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            borderWidth = 0.dp,
                            selected = uiState.transactionType == type,
                            enabled = true
                        )
                    )
                }
            }

            // ── Date + Time row ──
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
                                text = uiState.date.format(DateTimeFormatter.ofPattern("yyyy")),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = uiState.date.format(AppDates.pattern("dd MMMM")),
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
                        val hour = if (uiState.date.hour % 12 == 0) 12 else uiState.date.hour % 12
                        val minute = uiState.date.minute
                        val amPm = if (uiState.date.hour < 12) "AM" else "PM"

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

            // ── Account(s) + Category (connected cards) ──
            if (isTransfer) {
                // Two account pickers: From (money out) and To (money in).
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(1.5.dp)
                ) {
                    AccountSelectorCard(
                        account = uiState.selectedAccount,
                        placeholder = stringResource(R.string.add_txn_from_account),
                        shape = topShape,
                        onClick = { accountPickerTarget = AccountPickerTarget.FROM },
                        onClear = { viewModel.updateSelectedAccount(null) },
                        isPrivacyLocked = isPrivacyLocked
                    )
                    AccountSelectorCard(
                        account = uiState.toAccount,
                        placeholder = stringResource(R.string.add_txn_to_account),
                        shape = bottomShape,
                        onClick = { accountPickerTarget = AccountPickerTarget.TO },
                        onClear = { viewModel.updateToAccount(null) },
                        isPrivacyLocked = isPrivacyLocked
                    )
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(1.5.dp)
                ) {
                    // Account card
                    AccountSelectorCard(
                        account = uiState.selectedAccount,
                        placeholder = stringResource(R.string.add_txn_select_account),
                        shape = topShape,
                        onClick = { accountPickerTarget = AccountPickerTarget.FROM },
                        onClear = { viewModel.updateSelectedAccount(null) },
                        isPrivacyLocked = isPrivacyLocked
                    )

                    // Category field
                    ExposedDropdownMenuBox(
                        expanded = showCategoryMenu,
                        onExpandedChange = { showCategoryMenu = it },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        TextField(
                            value = categoryLabel(uiState.category),
                            onValueChange = {},
                            label = { Text(stringResource(R.string.add_field_category), fontWeight = FontWeight.SemiBold) },
                            readOnly = true,
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                            shape = bottomShape,
                            leadingIcon = { SelectedCategoryIcon(categories.find { it.name == uiState.category }) },
                            trailingIcon = {
                                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null)
                            },
                            isError = uiState.categoryError != null,
                            supportingText = uiState.categoryError?.let { { Text(it.asString()) } },
                            colors = filledFieldColors()
                        )

                        ExposedDropdownMenu(
                            expanded = showCategoryMenu,
                            onDismissRequest = { showCategoryMenu = false }
                        ) {
                            CategoryMenuItems(
                                categories = categories,
                                isIncome = uiState.transactionType == TransactionType.INCOME,
                                onSelected = {
                                    viewModel.updateTransactionCategory(it.name)
                                    showCategoryMenu = false
                                },
                                onAddCategory = {
                                    showCategoryMenu = false
                                    showAddCategoryDialog = true
                                }
                            )
                        }
                    }
                }
            }

            if (showAddCategoryDialog) {
                CategoryEditDialog(
                    defaultIsIncome = uiState.transactionType == TransactionType.INCOME,
                    defaultIsInvestment = uiState.transactionType == TransactionType.INVESTMENT,
                    lockType = true,
                    parentOptions = categories,
                    onDismiss = { showAddCategoryDialog = false },
                    onSave = { name, color, _, _, icon, parentId, defaultTag ->
                        // Close only once the category is created and selected, so the
                        // modal dialog blocks Save / type changes until it lands.
                        viewModel.createAndSelectCategory(name, color, icon, parentId, defaultTag) { showAddCategoryDialog = false }
                    }
                )
            }

            // Account selection dropdown menu (shared by From/To pickers).
            DropdownMenu(
                expanded = accountPickerTarget != null,
                onDismissRequest = { accountPickerTarget = null }
            ) {
                val target = accountPickerTarget
                // "No account" only makes sense outside a transfer — both transfer
                // legs must reference a real account to move money.
                if (!isTransfer) {
                    SelectableDropdownMenuItem(
                        selected = uiState.selectedAccount == null,
                        shapes = MenuDefaults.itemShape(0, 1),
                        colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                        text = {
                            Column {
                                Text(stringResource(R.string.add_txn_no_account))
                                Text(
                                    stringResource(R.string.add_txn_no_account_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        onClick = {
                            viewModel.updateSelectedAccount(null)
                            accountPickerTarget = null
                        },
                        leadingIcon = { Icon(Icons.Default.Block, contentDescription = null) },
                        selectedLeadingIcon = { Icon(Icons.Default.Check, contentDescription = null) }
                    )
                    HorizontalDivider()
                }
                val selectedForTarget = when (target) {
                    AccountPickerTarget.TO -> uiState.toAccount
                    else -> uiState.selectedAccount
                }
                val visibleAccounts = if (isPrivacyLocked) {
                    accounts.filter { it.getAccountType() == AccountType.CASH }
                } else {
                    accounts
                }
                val groupedAccounts = visibleAccounts.groupBy { it.getAccountType() }
                groupedAccounts.forEach { (accountType, accountList) ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = accountType.displayName(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = FontWeight.Bold
                            )
                        },
                        onClick = {},
                        enabled = false
                    )
                    accountList.forEachIndexed { index, account ->
                        SelectableDropdownMenuItem(
                            selected = selectedForTarget?.id == account.id,
                            shapes = MenuDefaults.itemShape(index, accountList.size),
                            colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                            text = {
                                Column {
                                    Text(account.displayLabel)
                                    Text(
                                        if (isPrivacyLocked) com.pennywiseai.tracker.utils.AmountPrivacy.MASK else CurrencyFormatter.formatCurrency(account.balance, account.currency),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            },
                            onClick = {
                                if (target == AccountPickerTarget.TO) {
                                    viewModel.updateToAccount(account)
                                } else {
                                    viewModel.updateSelectedAccount(account)
                                }
                                accountPickerTarget = null
                            },
                            leadingIcon = {
                                Icon(
                                    accountType.icon,
                                    contentDescription = null
                                )
                            },
                            selectedLeadingIcon = { Icon(Icons.Default.Check, contentDescription = null) }
                        )
                    }
                }
            }

            // ── Budget Impact (INCOME only) ──
            if (uiState.transactionType == TransactionType.INCOME) {
                val activeBudgetCategories by viewModel.activeBudgetCategories.collectAsState()
                val refundCategories by viewModel.refundCategories.collectAsState()
                AddBudgetImpactSection(
                    budgetImpactType = uiState.budgetImpactType,
                    budgetCategory = uiState.budgetCategory,
                    activeBudgetCategories = if (uiState.budgetImpactType == BudgetImpactType.DEDUCT_SPENT) refundCategories else activeBudgetCategories,
                    onImpactTypeChange = viewModel::updateBudgetImpactType,
                    onCategoryChange = viewModel::updateBudgetCategory
                )
            }

            // ── Receipt ──
            val scanToastContext = LocalContext.current
            val scanToastText = uiState.receiptScanMessage?.asString()
            LaunchedEffect(scanToastText) {
                if (scanToastText != null) {
                    Toast.makeText(scanToastContext, scanToastText, Toast.LENGTH_LONG).show()
                    viewModel.clearReceiptScanMessage()
                }
            }
            ReceiptPickerSection(
                receiptUri = uiState.receiptUri,
                onReceiptSelected = { uri -> viewModel.updateReceiptUri(uri) },
                onScanReceipt = { uri -> viewModel.scanReceipt(uri) },
                onReceiptRemoved = { viewModel.updateReceiptUri(null) },
                onCreateCameraUri = { viewModel.createCameraUri() },
                receiptError = uiState.receiptError?.asString(),
                checking = uiState.checkingReceipt,
                scanning = uiState.scanningReceipt,
                onCancelCheck = viewModel::cancelReceiptCheck
            )

            // ── Location ──
            val hasLocation = uiState.latitude != null && uiState.longitude != null
            Card(
                onClick = { showLocationDialog = true },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        Icons.Outlined.LocationOn,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (hasLocation) {
                                "%.4f, %.4f".format(Locale.US, uiState.latitude, uiState.longitude)
                            } else {
                                stringResource(R.string.txn_detail_location_add)
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (hasLocation) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (hasLocation) {
                                stringResource(R.string.txn_detail_location_title)
                            } else {
                                stringResource(R.string.txn_detail_location_add_desc)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (hasLocation) {
                        IconButton(
                            onClick = { viewModel.removeLocation() },
                            modifier = Modifier.size(24.dp),
                            shapes = IconButtonDefaults.shapes()
                        ) {
                            Icon(
                                Icons.Default.Clear,
                                contentDescription = stringResource(R.string.add_clear),
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // ── Group ──
            val selectedGroup = availableGroups.find { it.id == uiState.selectedGroupId }
            Card(
                onClick = { showGroupSheet = true },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        Icons.Outlined.FolderOpen,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = selectedGroup?.name ?: stringResource(R.string.txn_detail_menu_add_to_group),
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (selectedGroup != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (selectedGroup != null) {
                            Text(
                                text = stringResource(R.string.txn_detail_group_title),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (selectedGroup != null) {
                        IconButton(
                            onClick = { viewModel.selectGroup(null) },
                            modifier = Modifier.size(24.dp),
                            shapes = IconButtonDefaults.shapes()
                        ) {
                            Icon(
                                Icons.Default.Clear,
                                contentDescription = stringResource(R.string.add_clear),
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Icon(
                        Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // ── Exclude from Analytics ──
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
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
                        Icons.Outlined.VisibilityOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.txn_detail_exclude_analytics_title),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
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

            // Bottom padding for save button overlay
            Spacer(modifier = Modifier.height(72.dp + Spacing.lg))
        }

        // ── Bottom Bar: Math keyboard bar while typing amount, else Sticky Save Button ──
        if (amountFocused && WindowInsets.isImeVisible) {
            AmountKeyboardBar(
                onOperator = { op ->
                    val next = AmountInput.append(amountFieldValue.text, op)
                    amountFieldValue = TextFieldValue(next, TextRange(next.length))
                    viewModel.updateTransactionAmount(next)
                },
                onEquals = {
                    AmountInput.fold(amountFieldValue.text, CurrencyFormatter.fractionDigits(uiState.currency))?.let { folded ->
                        amountFieldValue = TextFieldValue(folded, TextRange(folded.length))
                        viewModel.updateTransactionAmount(folded)
                    }
                },
                onDone = {
                    AmountInput.fold(amountFieldValue.text, CurrencyFormatter.fractionDigits(uiState.currency))?.let { folded ->
                        amountFieldValue = TextFieldValue(folded, TextRange(folded.length))
                        viewModel.updateTransactionAmount(folded)
                    }
                    focusManager.clearFocus()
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
                // Fade in above the button only; behind it stays solid, so a
                // disabled (translucent) Save never shows the form through it.
                .background(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color.Transparent, MaterialTheme.colorScheme.surface),
                        endY = with(LocalDensity.current) { Spacing.lg.toPx() }
                    )
                ),
            contentAlignment = Alignment.BottomCenter
        ) {
            Button(
                onClick = { viewModel.saveTransaction(onSuccess = onSave) },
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

    // Date Picker Dialog
    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = uiState.date
                .toLocalDate()
                .atStartOfDay()
                .toInstant(java.time.ZoneOffset.UTC)
                .toEpochMilli()
        )

        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            viewModel.updateTransactionDate(millis)
                        }
                        showDatePicker = false
                    },
                    shapes = ButtonDefaults.shapes()
                ) { Text(stringResource(R.string.add_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.add_cancel)) }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }

    // Time Picker Dialog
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

    // Location Dialog
    if (showLocationDialog) {
        val context = androidx.compose.ui.platform.LocalContext.current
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

    // Group Selection Bottom Sheet
    if (showGroupSheet) {
        ModalBottomSheet(
            onDismissRequest = { showGroupSheet = false }
        ) {
            var showCreateField by remember { mutableStateOf(false) }
            var newGroupName by remember { mutableStateOf("") }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Text(
                    text = stringResource(R.string.txn_detail_group_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                if (uiState.selectedGroupId != null) {
                    val currentGroup = availableGroups.find { it.id == uiState.selectedGroupId }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.txn_detail_group_current, currentGroup?.name ?: ""),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        TextButton(
                            onClick = {
                                viewModel.selectGroup(null)
                                showGroupSheet = false
                            },
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Text(stringResource(R.string.txn_detail_group_remove), color = MaterialTheme.colorScheme.error)
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(bottom = Spacing.xs))
                }

                val otherGroups = availableGroups.filter { it.id != uiState.selectedGroupId }
                if (otherGroups.isNotEmpty()) {
                    Text(
                        text = if (uiState.selectedGroupId != null) stringResource(R.string.txn_detail_group_move_to) else stringResource(R.string.txn_detail_menu_add_to_group),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    otherGroups.forEach { group ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.selectGroup(group.id)
                                    showGroupSheet = false
                                }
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
                    Spacer(modifier = Modifier.height(Spacing.xs))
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
                                        viewModel.createAndSelectGroup(newGroupName.trim(), null) {
                                            showGroupSheet = false
                                        }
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
}

@Composable
fun ReceiptPickerSection(
    receiptUri: android.net.Uri?,
    onReceiptSelected: (android.net.Uri) -> Unit,
    onReceiptRemoved: () -> Unit,
    onCreateCameraUri: () -> android.net.Uri,
    onScanReceipt: ((android.net.Uri) -> Unit)? = null,
    receiptError: String? = null,
    checking: Boolean = false,
    scanning: Boolean = false,
    onCancelCheck: () -> Unit = {}
) {
    var pendingScan by remember { mutableStateOf(false) }
    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        val scan = pendingScan
        pendingScan = false
        uri?.let { if (scan && onScanReceipt != null) onScanReceipt(it) else onReceiptSelected(it) }
    }
    // Some phones report a photo picker that is switched off; the plain file chooser still lists photos.
    val galleryFallbackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        val scan = pendingScan
        pendingScan = false
        uri?.let { if (scan && onScanReceipt != null) onScanReceipt(it) else onReceiptSelected(it) }
    }

    val pdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { onReceiptSelected(it) } }

    var cameraUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success -> if (success) cameraUri?.let { onReceiptSelected(it) } }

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
        try {
            galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: ActivityNotFoundException) {
            launchPicker { galleryFallbackLauncher.launch("image/*") }
        }
    }
    val takePhoto = {
        val uri = onCreateCameraUri()
        cameraUri = uri
        launchPicker { cameraLauncher.launch(uri) }
    }
    val pickPdf = { launchPicker { pdfLauncher.launch(arrayOf(ReceiptManager.PDF_MIME)) } }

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
                        .padding(Spacing.xs)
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
            if (onScanReceipt != null) {
                OutlinedButton(
                    onClick = {
                        pendingScan = true
                        pickPhoto()
                    },
                    enabled = !scanning && !checking,
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(Icons.Default.DocumentScanner, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(stringResource(if (scanning) R.string.add_receipt_scanning else R.string.add_receipt_scan))
                }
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

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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
