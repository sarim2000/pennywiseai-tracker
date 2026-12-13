package com.pennywiseai.tracker.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Sell
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.presentation.common.AccountOption
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.presentation.common.TransactionTypeFilter
import com.pennywiseai.tracker.presentation.common.label
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.isDarkTheme
import kotlinx.coroutines.launch

@Composable
fun TransactionTypeFilterChip(
    selectedTypes: Set<TransactionTypeFilter>,
    onToggleType: (TransactionTypeFilter) -> Unit,
    onClearTypes: () -> Unit,
    modifier: Modifier = Modifier,
    defaultTypes: Set<TransactionTypeFilter> = emptySet(),
    typeOptions: List<TransactionTypeFilter> = listOf(
        TransactionTypeFilter.EXPENSE,
        TransactionTypeFilter.INCOME,
        TransactionTypeFilter.INVESTMENT,
        TransactionTypeFilter.CREDIT,
        TransactionTypeFilter.TRANSFER
    ),
    onMenuToggle: ((Boolean) -> Unit)? = null
) {
    var expanded by remember { mutableStateOf(false) }
    fun setExpanded(value: Boolean) {
        expanded = value
        onMenuToggle?.invoke(value)
    }
    val isAllSelected = selectedTypes.isEmpty() || TransactionTypeFilter.ALL in selectedTypes
    val isAllDefault = defaultTypes.isEmpty() || TransactionTypeFilter.ALL in defaultTypes
    val isDefault = if (isAllSelected) isAllDefault else (!isAllDefault && selectedTypes == defaultTypes)
    val isFiltered = !isDefault

    val chipText = when {
        isAllSelected -> stringResource(R.string.filter_type_all_types)
        selectedTypes.size == 1 -> selectedTypes.first().shortLabel()
        else -> "${selectedTypes.first().shortLabel()} +${selectedTypes.size - 1}"
    }

    val chipIcon = if (selectedTypes.size == 1) {
        selectedTypes.first().filterIcon()
    } else {
        Icons.AutoMirrored.Filled.ReceiptLong
    }

    Box(modifier = modifier) {
        ExpressiveFilterChip(
            selected = isFiltered,
            text = chipText,
            icon = chipIcon,
            onClick = { setExpanded(true) }
        )

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { setExpanded(false) },
            shape = MaterialTheme.shapes.large
        ) {
            SelectableDropdownMenuItem(
                selected = isAllSelected,
                text = { Text(stringResource(R.string.filter_type_all_types)) },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.ReceiptLong, contentDescription = null) },
                selectedLeadingIcon = { Icon(Icons.Default.Check, contentDescription = null) },
                shapes = MenuDefaults.itemShape(0, 1),
                colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                onClick = {
                    onClearTypes()
                    setExpanded(false)
                }
            )

            HorizontalDivider()

            typeOptions.forEach { type ->
                DropdownMenuItem(
                    text = { Text(type.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = {
                        Checkbox(
                            checked = type in selectedTypes,
                            onCheckedChange = null
                        )
                    },
                    trailingIcon = {
                        Icon(
                            imageVector = type.filterIcon(),
                            contentDescription = null,
                            modifier = Modifier.size(Dimensions.Icon.small)
                        )
                    },
                    onClick = { onToggleType(type) }
                )
            }
        }
    }
}

@Composable
fun CategoryFilterChip(
    availableCategories: List<String>,
    selectedCategories: Set<String>?,
    onToggleCategory: (String) -> Unit,
    onClearCategories: () -> Unit,
    modifier: Modifier = Modifier,
    defaultCategories: Set<String> = emptySet(),
    onMenuToggle: ((Boolean) -> Unit)? = null
) {
    var expanded by remember { mutableStateOf(false) }
    fun setExpanded(value: Boolean) {
        expanded = value
        onMenuToggle?.invoke(value)
    }
    val currentCategories = selectedCategories ?: emptySet()
    val isFiltered = currentCategories != defaultCategories

    val chipText = when {
        currentCategories.isEmpty() -> stringResource(R.string.txn_list_all_categories)
        currentCategories.size == 1 -> categoryLabel(currentCategories.first())
        else -> "${categoryLabel(currentCategories.first())} +${currentCategories.size - 1}"
    }

    Box(modifier = modifier) {
        ExpressiveFilterChip(
            selected = isFiltered,
            text = chipText,
            icon = Icons.Default.Category,
            onClick = { setExpanded(true) }
        )

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { setExpanded(false) },
            shape = MaterialTheme.shapes.large
        ) {
            SelectableDropdownMenuItem(
                selected = currentCategories.isEmpty(),
                text = { Text(stringResource(R.string.txn_list_all_categories)) },
                leadingIcon = { Icon(Icons.Default.Category, contentDescription = null) },
                selectedLeadingIcon = { Icon(Icons.Default.Check, contentDescription = null) },
                shapes = MenuDefaults.itemShape(0, 1),
                colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                onClick = {
                    onClearCategories()
                    setExpanded(false)
                }
            )

            if (availableCategories.isNotEmpty()) {
                HorizontalDivider()
            }

            availableCategories.forEach { category ->
                DropdownMenuItem(
                    text = { Text(categoryLabel(category), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = {
                        Checkbox(
                            checked = category in currentCategories,
                            onCheckedChange = null
                        )
                    },
                    trailingIcon = {
                        CategoryIcon(category = category, size = Dimensions.Icon.small)
                    },
                    onClick = { onToggleCategory(category) }
                )
            }
        }
    }
}

@Composable
fun TagFilterChip(
    availableTags: List<String>,
    selectedTags: Set<String>?,
    onToggleTag: (String) -> Unit,
    onClearTags: () -> Unit,
    modifier: Modifier = Modifier,
    defaultTags: Set<String> = emptySet(),
    onMenuToggle: ((Boolean) -> Unit)? = null
) {
    if (availableTags.isEmpty() && selectedTags.isNullOrEmpty() && defaultTags.isEmpty()) return

    var expanded by remember { mutableStateOf(false) }
    fun setExpanded(value: Boolean) {
        expanded = value
        onMenuToggle?.invoke(value)
    }
    val currentTags = selectedTags ?: emptySet()
    val isFiltered = currentTags != defaultTags

    val chipText = when {
        currentTags.isEmpty() -> stringResource(R.string.txn_list_all_tags)
        currentTags.size == 1 -> currentTags.first()
        else -> "${currentTags.first()} +${currentTags.size - 1}"
    }

    Box(modifier = modifier) {
        ExpressiveFilterChip(
            selected = isFiltered,
            text = chipText,
            icon = Icons.Default.Sell,
            onClick = { setExpanded(true) }
        )

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { setExpanded(false) },
            shape = MaterialTheme.shapes.large
        ) {
            SelectableDropdownMenuItem(
                selected = currentTags.isEmpty(),
                text = { Text(stringResource(R.string.txn_list_all_tags)) },
                leadingIcon = { Icon(Icons.Default.Sell, contentDescription = null) },
                selectedLeadingIcon = { Icon(Icons.Default.Check, contentDescription = null) },
                shapes = MenuDefaults.itemShape(0, 1),
                colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                onClick = {
                    onClearTags()
                    setExpanded(false)
                }
            )

            if (availableTags.isNotEmpty()) {
                HorizontalDivider()
            }

            availableTags.forEach { tag ->
                DropdownMenuItem(
                    text = { Text(tag, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = {
                        Checkbox(
                            checked = tag in currentTags,
                            onCheckedChange = null
                        )
                    },
                    onClick = { onToggleTag(tag) }
                )
            }
        }
    }
}

@Composable
fun AccountFilterChip(
    accountOptions: List<AccountOption>,
    selectedAccounts: Set<String>?,
    onToggleAccount: (String) -> Unit,
    onClearAccounts: () -> Unit,
    modifier: Modifier = Modifier,
    defaultAccounts: Set<String> = emptySet(),
    onMenuToggle: ((Boolean) -> Unit)? = null
) {
    if (accountOptions.isEmpty() && selectedAccounts.isNullOrEmpty() && defaultAccounts.isEmpty()) return

    var expanded by remember { mutableStateOf(false) }
    fun setExpanded(value: Boolean) {
        expanded = value
        onMenuToggle?.invoke(value)
    }
    val currentAccounts = selectedAccounts ?: emptySet()
    val isFiltered = currentAccounts != defaultAccounts

    val firstLabel = currentAccounts.firstOrNull()?.let { key ->
        accountOptions.firstOrNull { it.key == key }?.label ?: key
    }

    val chipText = when {
        currentAccounts.isEmpty() -> stringResource(R.string.txn_list_all_accounts)
        currentAccounts.size == 1 -> firstLabel ?: stringResource(R.string.txn_list_all_accounts)
        else -> "${firstLabel ?: currentAccounts.first()} +${currentAccounts.size - 1}"
    }

    Box(modifier = modifier) {
        ExpressiveFilterChip(
            selected = isFiltered,
            text = chipText,
            icon = Icons.Outlined.AccountBalanceWallet,
            onClick = { setExpanded(true) }
        )

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { setExpanded(false) },
            shape = MaterialTheme.shapes.large
        ) {
            SelectableDropdownMenuItem(
                selected = currentAccounts.isEmpty(),
                text = { Text(stringResource(R.string.txn_list_all_accounts)) },
                leadingIcon = { Icon(Icons.Outlined.AccountBalanceWallet, contentDescription = null) },
                selectedLeadingIcon = { Icon(Icons.Default.Check, contentDescription = null) },
                shapes = MenuDefaults.itemShape(0, 1),
                colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                onClick = {
                    onClearAccounts()
                    setExpanded(false)
                }
            )

            if (accountOptions.isNotEmpty()) {
                HorizontalDivider()
            }

            accountOptions.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = {
                        Checkbox(
                            checked = option.key in currentAccounts,
                            onCheckedChange = null
                        )
                    },
                    onClick = { onToggleAccount(option.key) }
                )
            }
        }
    }
}

@Composable
fun ProfileFilterChip(
    profiles: List<ProfileEntity>,
    selectedProfileId: Long?,
    onProfileSelected: (Long?) -> Unit,
    modifier: Modifier = Modifier,
    onMenuToggle: ((Boolean) -> Unit)? = null
) {
    if (profiles.isEmpty()) return

    var expanded by remember { mutableStateOf(false) }
    fun setExpanded(value: Boolean) {
        expanded = value
        onMenuToggle?.invoke(value)
    }
    val selectedProfileLabel = profiles.find { it.id == selectedProfileId }?.displayName()

    Box(modifier = modifier) {
        ExpressiveFilterChip(
            selected = selectedProfileId != null,
            text = selectedProfileLabel ?: stringResource(R.string.txn_list_all_profiles),
            icon = profileFilterIcon(profiles, selectedProfileId),
            onClick = { setExpanded(true) }
        )

        ProfileFilterDropdown(
            expanded = expanded,
            profiles = profiles,
            selectedProfileId = selectedProfileId,
            onProfileSelected = { id ->
                onProfileSelected(id)
                setExpanded(false)
            },
            onDismiss = { setExpanded(false) }
        )
    }
}

@Composable
fun PeriodFilterChip(
    selectedPeriod: TimePeriod,
    periodChipLabel: String,
    timePeriods: List<TimePeriod>,
    onPeriodSelected: (TimePeriod) -> Unit,
    modifier: Modifier = Modifier,
    defaultPeriod: TimePeriod = TimePeriod.THIS_MONTH,
    hasCustomRange: Boolean = false,
    onMenuToggle: ((Boolean) -> Unit)? = null
) {
    var expanded by remember { mutableStateOf(false) }
    fun setExpanded(value: Boolean) {
        expanded = value
        onMenuToggle?.invoke(value)
    }

    Box(modifier = modifier) {
        ExpressiveFilterChip(
            selected = selectedPeriod != defaultPeriod || hasCustomRange,
            text = periodChipLabel,
            icon = Icons.Default.CalendarMonth,
            onClick = { setExpanded(true) }
        )

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { setExpanded(false) },
            shape = MaterialTheme.shapes.large
        ) {
            timePeriods.forEachIndexed { index, period ->
                SelectableDropdownMenuItem(
                    selected = selectedPeriod == period,
                    text = { Text(period.label) },
                    shapes = MenuDefaults.itemShape(index, timePeriods.size),
                    colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                    selectedLeadingIcon = { Icon(Icons.Default.Check, contentDescription = null) },
                    onClick = {
                        onPeriodSelected(period)
                        setExpanded(false)
                    }
                )
            }
        }
    }
}

/**
 * Horizontal filter chip strip flanked by subtle double-chevron scroll hints (`«` / `»`)
 * whenever additional chips exist off-screen. When `"Clear"` and `"Set as Default"` action
 * chips are hidden off the left edge (`hasActionChips && actionChipsHiddenLeft`), the left
 * double chevron uses both action button text colors (error + green) as a visual cue.
 */
@Composable
fun FilterRowWithScrollIndicators(
    state: LazyListState,
    hasActionChips: Boolean,
    modifier: Modifier = Modifier,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(Spacing.xs),
    content: LazyListScope.() -> Unit
) {
    val scope = rememberCoroutineScope()
    val canScrollBackward by remember(state) { derivedStateOf { state.canScrollBackward } }
    val canScrollForward by remember(state) { derivedStateOf { state.canScrollForward } }
    val actionChipsHiddenLeft by remember(state, hasActionChips) {
        derivedStateOf {
            hasActionChips &&
                state.canScrollBackward &&
                state.layoutInfo.visibleItemsInfo.none { it.index <= 1 }
        }
    }

    val normalColor = MaterialTheme.colorScheme.onBackground
    val setAsDefaultColor = if (isDarkTheme()) Color(0xFF4ADE80) else Color(0xFF15803D)

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        LazyRow(
            state = state,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            horizontalArrangement = horizontalArrangement,
            content = content
        )

        AnimatedVisibility(
            visible = canScrollBackward,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.CenterStart)
        ) {
            FilterDoubleArrowHint(
                isLeft = true,
                firstColor = if (actionChipsHiddenLeft) setAsDefaultColor else normalColor,
                secondColor = if (actionChipsHiddenLeft) setAsDefaultColor else normalColor,
                onClick = { scope.launch { state.animateScrollToItem(0) } }
            )
        }

        AnimatedVisibility(
            visible = canScrollForward,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            FilterDoubleArrowHint(
                isLeft = false,
                firstColor = normalColor,
                secondColor = normalColor,
                onClick = { scope.launch { state.animateScrollBy(240f) } }
            )
        }
    }
}

@Composable
private fun FilterDoubleArrowHint(
    isLeft: Boolean,
    firstColor: Color,
    secondColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val icon = if (isLeft) Icons.Default.ChevronLeft else Icons.Default.ChevronRight
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy((-10).dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = firstColor,
            modifier = Modifier.size(18.dp)
        )
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = secondColor,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun FilterRowWithScrollIndicatorsPreview() {
    MaterialTheme {
        val state = androidx.compose.foundation.lazy.rememberLazyListState()
        FilterRowWithScrollIndicators(
            state = state,
            hasActionChips = true,
            modifier = Modifier.fillMaxWidth()
        ) {
            items(10) { index ->
                ExpressiveFilterChip(
                    selected = index == 0,
                    text = "Filter $index",
                    icon = Icons.Default.Category,
                    onClick = {}
                )
            }
        }
    }
}
