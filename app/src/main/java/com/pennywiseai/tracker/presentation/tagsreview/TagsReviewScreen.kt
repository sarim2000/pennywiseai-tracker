package com.pennywiseai.tracker.presentation.tagsreview

import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Sell
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.contacts.LocalMerchantDisplay
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.ui.components.CategoryIcon
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.components.cards.toShape
import com.pennywiseai.tracker.ui.icons.CategoryMapping
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.credit_dark
import com.pennywiseai.tracker.ui.theme.credit_light
import com.pennywiseai.tracker.ui.theme.expense_dark
import com.pennywiseai.tracker.ui.theme.expense_light
import com.pennywiseai.tracker.ui.theme.isDarkTheme
import com.pennywiseai.tracker.ui.theme.tag_needs_dark
import com.pennywiseai.tracker.ui.theme.tag_needs_light
import com.pennywiseai.tracker.ui.theme.tag_on_needs_dark
import com.pennywiseai.tracker.ui.theme.tag_on_needs_light
import com.pennywiseai.tracker.ui.theme.tag_on_wants_dark
import com.pennywiseai.tracker.ui.theme.tag_on_wants_light
import com.pennywiseai.tracker.ui.theme.tag_wants_dark
import com.pennywiseai.tracker.ui.theme.tag_wants_light
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TagsReviewScreen(
    onNavigateBack: () -> Unit,
    viewModel: TagsReviewViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showWhyDialog by remember { mutableStateOf(false) }

    // Pressing Back discards unsaved changes and keeps transactions unreviewed.
    BackHandler(enabled = !uiState.isSaving) {
        onNavigateBack()
    }

    PennyWiseScaffold(
        title = stringResource(R.string.tags_review_title),
        navigationIcon = {
            IconButton(
                onClick = { if (!uiState.isSaving) onNavigateBack() },
                shapes = IconButtonDefaults.shapes()
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.txn_detail_back)
                )
            }
        },
        actions = {
            if (uiState.hasPendingChanges) {
                TextButton(
                    onClick = { viewModel.undoLastChange() },
                    enabled = !uiState.isSaving,
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Undo,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.tags_review_action_undo),
                        fontWeight = FontWeight.Bold
                    )
                }
                FilledTonalButton(
                    onClick = { viewModel.saveAndMarkReviewed(onNavigateBack) },
                    enabled = !uiState.isSaving,
                    contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = 4.dp),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(
                        text = stringResource(R.string.tags_review_action_save),
                        fontWeight = FontWeight.Bold
                    )
                }
            } else if (uiState.items.isNotEmpty() && !uiState.isLoading) {
                TextButton(
                    onClick = { viewModel.markAllReviewedWithoutEdits(onNavigateBack) },
                    enabled = !uiState.isSaving,
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(text = stringResource(R.string.tags_review_action_mark_reviewed))
                }
            }

            IconButton(
                onClick = { showWhyDialog = true },
                shapes = IconButtonDefaults.shapes()
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = stringResource(R.string.tags_review_info_cd)
                )
            }
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            when {
                uiState.isLoading -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }
                uiState.items.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = Spacing.lg),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .background(
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                                    shape = CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Sell,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(Spacing.md))
                        Text(
                            text = stringResource(R.string.tags_review_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(Spacing.xs))
                        Text(
                            text = stringResource(R.string.tags_review_empty_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                else -> {
                    val currentYear = remember { LocalDate.now().year }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            horizontal = Dimensions.Padding.content,
                            vertical = Spacing.sm
                        ),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        item(key = "hint") {
                            Text(
                                text = stringResource(R.string.tags_review_tap_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = Spacing.sm)
                            )
                        }
                        itemsIndexed(
                            items = uiState.items,
                            key = { _, item -> item.transaction.id }
                        ) { index, item ->
                            TagsReviewRow(
                                item = item,
                                currentYear = currentYear,
                                position = ListItemPosition.from(index, uiState.items.size),
                                onToggle = { viewModel.toggleTransactionTag(item.transaction.id) }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showWhyDialog) {
        WhyReviewTagsDialog(onDismiss = { showWhyDialog = false })
    }
}

@Composable
private fun TagsReviewRow(
    item: TagsReviewItemUiState,
    currentYear: Int,
    position: ListItemPosition,
    onToggle: () -> Unit
) {
    val view = LocalView.current
    val isDark = isDarkTheme()
    val tx = item.transaction
    val merchantDisplay = LocalMerchantDisplay.current
    val displayMerchant = merchantDisplay(tx.merchantName) ?: tx.merchantName

    val dateTimeText = remember(tx.dateTime, currentYear) {
        val formatter = if (tx.dateTime.year == currentYear) {
            AppDates.dayMonthTimeFormatter()
        } else {
            AppDates.dateTimeFormatter()
        }
        tx.dateTime.format(formatter)
    }

    val amountText = remember(tx.amount, tx.currency) {
        CurrencyFormatter.formatCurrency(tx.amount, tx.currency)
    }
    val amountColor = remember(tx.transactionType, isDark) {
        if (tx.transactionType == TransactionType.CREDIT) {
            if (isDark) credit_dark else credit_light
        } else {
            if (isDark) expense_dark else expense_light
        }
    }

    val categoryColor = remember(tx.category) {
        CategoryMapping.colorFor(tx.category)
    }

    val isNeeds = item.currentClassification == ReviewClassification.NEEDS
    val tagBg = if (isNeeds) {
        if (isDark) tag_needs_dark else tag_needs_light
    } else {
        if (isDark) tag_wants_dark else tag_wants_light
    }
    val tagFg = if (isNeeds) {
        if (isDark) tag_on_needs_dark else tag_on_needs_light
    } else {
        if (isDark) tag_on_wants_dark else tag_on_wants_light
    }

    val cardBorder = if (item.isEdited) {
        BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f))
    } else {
        null
    }
    val cardContainer = if (item.isEdited) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (isDark) 0.22f else 0.16f)
    } else {
        null
    }

    val handleTap = {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        onToggle()
    }

    PennyWiseCardV2(
        modifier = Modifier.fillMaxWidth(),
        shape = position.toShape(),
        containerColor = cardContainer,
        border = cardBorder,
        onClick = handleTap,
        contentPadding = Dimensions.Padding.cardCompact
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.smd)
        ) {
            Box(
                modifier = Modifier
                    .size(Dimensions.Icon.list)
                    .clip(CircleShape)
                    .background(categoryColor.copy(alpha = if (isDark) 0.22f else 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                CategoryIcon(
                    category = tx.category,
                    size = 20.dp
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = displayMerchant,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = dateTimeText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    Text(
                        text = amountText,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = amountColor,
                        maxLines = 1
                    )
                    if (item.isEdited) {
                        Text(
                            text = "• ${stringResource(R.string.tags_review_edited_badge)}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1
                        )
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(8.dp),
                color = tagBg,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = handleTap)
            ) {
                Text(
                    text = item.currentClassification.name,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = tagFg,
                    modifier = Modifier.padding(horizontal = Spacing.smd, vertical = Spacing.xs)
                )
            }
        }
    }
}
