package com.pennywiseai.tracker.presentation.transactions.components

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.QueryStats
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.LoanDirection
import com.pennywiseai.tracker.data.database.entity.LoanEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.preferences.ThemeStyle
import com.pennywiseai.tracker.data.repository.LinkedTransactionSummary
import com.pennywiseai.tracker.ui.components.CategoryIcon
import com.pennywiseai.tracker.ui.components.EmojiGlyph
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.PennyWiseTheme
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.investment_dark
import com.pennywiseai.tracker.ui.theme.investment_light
import com.pennywiseai.tracker.ui.theme.loan_dark
import com.pennywiseai.tracker.ui.theme.loan_light
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.formatAmount
import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * Stateless Hero Card + optional peeping "See Duplicates" tab.
 *
 * Kept decoupled from [com.pennywiseai.tracker.presentation.transactions.TransactionDetailViewModel]
 * so it can be previewed and screenshot-tested directly without Hilt/Room/ViewModel wiring.
 */
@Composable
fun TransactionHeroSection(
    transaction: TransactionEntity,
    merchantDisplayName: String,
    typeColor: Color,
    sign: String,
    primaryCurrency: String,
    convertedAmount: BigDecimal?,
    categoryColor: Color?,
    categoryEmoji: String?,
    hasSplits: Boolean,
    splitCount: Int,
    loan: LoanEntity?,
    linkedSummary: LinkedTransactionSummary?,
    isIncomeMasked: Boolean,
    duplicateCount: Int,
    onMerchantClick: () -> Unit,
    onTypeClick: () -> Unit,
    onLoanClick: (Long) -> Unit,
    onUnmarkLoanClick: () -> Unit,
    onMarkAsLoanClick: () -> Unit,
    onAmountClick: () -> Unit,
    onCategoryClick: () -> Unit,
    onSeeDuplicates: () -> Unit,
    onReimbursableClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val isDark = com.pennywiseai.tracker.ui.theme.isDarkTheme()
    val baseHeroContainer = MaterialTheme.colorScheme.surfaceContainerLow
    val heroCardBg = remember(categoryColor, isDark, baseHeroContainer) {
        if (categoryColor != null && categoryColor != Color.Unspecified) {
            val alpha = if (isDark) 0.12f else 0.08f
            categoryColor.copy(alpha = alpha).compositeOver(baseHeroContainer)
        } else {
            baseHeroContainer
        }
    }
    val excludedAlpha = if (transaction.excludedFromAnalytics) 0.72f else 1f

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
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
                Text(
                    text = if (isIncomeMasked) AmountPrivacy.MASK else merchantDisplayName,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = excludedAlpha),
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.small)
                        .clickable(onClick = onMerchantClick)
                        .padding(horizontal = Spacing.sm, vertical = Spacing.xs)
                )

                Spacer(modifier = Modifier.height(Spacing.sm))

                val typeLabel = stringResource(
                    when (transaction.transactionType) {
                        TransactionType.INCOME -> R.string.txn_type_income
                        TransactionType.EXPENSE -> R.string.txn_type_expense
                        TransactionType.CREDIT -> R.string.txn_type_credit
                        TransactionType.TRANSFER -> R.string.txn_type_transfer
                        TransactionType.INVESTMENT -> R.string.txn_type_investment
                    }
                )
                val typeIcon = when (transaction.transactionType) {
                    TransactionType.INCOME -> Icons.AutoMirrored.Filled.TrendingUp
                    TransactionType.EXPENSE -> Icons.AutoMirrored.Filled.TrendingDown
                    TransactionType.CREDIT -> Icons.Default.CreditCard
                    TransactionType.TRANSFER -> Icons.Default.SwapHoriz
                    TransactionType.INVESTMENT -> Icons.AutoMirrored.Filled.ShowChart
                }
                SuggestionChip(
                    onClick = onTypeClick,
                    label = {
                        Text(
                            text = if (isIncomeMasked) AmountPrivacy.MASK else typeLabel,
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

                val loanColor = if (isDark) loan_dark else loan_light
                Spacer(modifier = Modifier.height(Spacing.xs))
                if (loan != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        SuggestionChip(
                            onClick = { onLoanClick(loan.id) },
                            label = {
                                Text(
                                    text = if (loan.direction == LoanDirection.LENT) {
                                        stringResource(R.string.txn_detail_loan_lent_to, loan.personName)
                                    } else {
                                        stringResource(R.string.txn_detail_loan_borrowed_from, loan.personName)
                                    },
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
                        IconButton(onClick = onUnmarkLoanClick, shapes = IconButtonDefaults.shapes()) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = stringResource(R.string.txn_detail_unmark_loan),
                                modifier = Modifier.size(Dimensions.Icon.small),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else if (transaction.lentSharesTotal == null) {
                    SuggestionChip(
                        onClick = onMarkAsLoanClick,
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
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            iconContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        border = null
                    )
                }

                Spacer(modifier = Modifier.height(Spacing.sm))

                val isExp = transaction.transactionType == TransactionType.EXPENSE ||
                    transaction.transactionType == TransactionType.CREDIT
                val isEarnings = isExp && (linkedSummary?.isReimbursementEarnings(transaction.amount) == true)
                val effectiveSign = if (CurrencyFormatter.SHOW_TRANSACTION_AMOUNT_SIGNS) sign else ""
                val heroAmountText = when {
                    isEarnings -> {
                        val earnings = linkedSummary.reimbursementEarnings(transaction.amount)
                        val prefix = if (CurrencyFormatter.SHOW_TRANSACTION_AMOUNT_SIGNS) "+" else ""
                        "$prefix${CurrencyFormatter.formatCurrency(earnings, transaction.currency)}"
                    }
                    isExp && linkedSummary != null && linkedSummary.totalExpenseOffset > BigDecimal.ZERO -> {
                        val net = linkedSummary.netExpense(transaction.amount)
                        CurrencyFormatter.signed(effectiveSign, CurrencyFormatter.formatCurrency(net, transaction.currency))
                    }
                    !isExp && linkedSummary != null && linkedSummary.totalIncomeOffset > BigDecimal.ZERO -> {
                        val net = linkedSummary.netIncome(transaction.amount)
                        CurrencyFormatter.signed(effectiveSign, CurrencyFormatter.formatCurrency(net, transaction.currency))
                    }
                    else -> CurrencyFormatter.signed(effectiveSign, transaction.formatAmount())
                }

                val effectiveHeroColor = when {
                    transaction.excludedFromAnalytics -> if (isDark) Color(0xFFB0B0B0) else Color(0xFF757575)
                    isIncomeMasked -> MaterialTheme.colorScheme.onSurface
                    isEarnings -> MaterialTheme.colorScheme.primary
                    else -> typeColor
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.small)
                        .clickable(onClick = onAmountClick)
                        .padding(horizontal = Spacing.sm, vertical = Spacing.xs)
                ) {
                    if (linkedSummary != null && linkedSummary.linkCount > 0) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.txn_link_linked_badge),
                            tint = effectiveHeroColor,
                            modifier = Modifier
                                .size(Dimensions.Icon.medium)
                                .padding(end = Spacing.xs)
                        )
                    }
                    Text(
                        text = if (isIncomeMasked) AmountPrivacy.MASK else heroAmountText,
                        style = MaterialTheme.typography.displaySmall,
                        fontWeight = FontWeight.Bold,
                        color = effectiveHeroColor,
                        textAlign = TextAlign.Center
                    )
                }

                if (transaction.transactionType != TransactionType.TRANSFER) {
                    Surface(
                        shape = RoundedCornerShape(Dimensions.CornerRadius.extraLarge),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        border = BorderStroke(
                            Dimensions.Component.dividerThickness,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                        ),
                        modifier = Modifier
                            .alpha(excludedAlpha)
                            .padding(top = Spacing.sm)
                            .clickable(onClick = onCategoryClick)
                    ) {
                        Row(
                            modifier = Modifier.padding(
                                start = Spacing.xs,
                                end = Spacing.md,
                                top = Spacing.xs,
                                bottom = Spacing.xs
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.smd)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = if (hasSplits && splitCount > 0) Color(0xFFD49B24) else Color.White,
                                shadowElevation = Dimensions.Elevation.raisedCard,
                                modifier = Modifier.size(Dimensions.Icon.large)
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(Spacing.xs)
                                ) {
                                    if (isIncomeMasked) {
                                        Icon(
                                            imageVector = Icons.Default.Lock,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(Dimensions.Icon.inline)
                                        )
                                    } else if (hasSplits && splitCount > 0) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.CallSplit,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(Dimensions.Icon.inline)
                                        )
                                    } else if (categoryEmoji != null) {
                                        EmojiGlyph(emoji = categoryEmoji, box = Dimensions.Icon.inline)
                                    } else {
                                        CategoryIcon(
                                            category = transaction.category,
                                            size = Dimensions.Icon.inline
                                        )
                                    }
                                }
                            }
                            Text(
                                text = if (isIncomeMasked) {
                                    AmountPrivacy.MASK
                                } else if (hasSplits && splitCount > 0) {
                                    pluralStringResource(R.plurals.txn_detail_split_categories, splitCount, splitCount)
                                } else {
                                    categoryLabel(transaction.category)
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                if (isEarnings) {
                    Spacer(modifier = Modifier.height(Spacing.xs))
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.padding(top = Spacing.xxs)
                    ) {
                        Text(
                            text = stringResource(R.string.txn_link_reimbursement_earnings),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xxs)
                        )
                    }
                }

                // Reimbursable expected indicator (clickable to edit/postpone without auto-focus)
                if (isExp && transaction.reimbursableAmount != null) {
                    val expected = transaction.reimbursableAmount
                    val linked = linkedSummary?.totalExpenseOffset ?: BigDecimal.ZERO
                    val remaining = (expected - linked).coerceAtLeast(BigDecimal.ZERO)
                    val isSettled = remaining.signum() == 0
                    val dateText = transaction.reimbursableDueAt
                        ?.format(com.pennywiseai.tracker.utils.AppDates.dateFormatter())
                        .orEmpty()
                    Spacer(modifier = Modifier.height(Spacing.md))
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (isSettled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.tertiaryContainer,
                        modifier = Modifier
                            .padding(top = Spacing.xxs)
                            .clip(MaterialTheme.shapes.small)
                            .clickable(role = Role.Button, onClick = onReimbursableClick)
                    ) {
                        Text(
                            text = when {
                                isIncomeMasked -> AmountPrivacy.MASK
                                isSettled -> stringResource(R.string.reimbursable_hero_settled)
                                else -> stringResource(
                                    R.string.reimbursable_hero_expected,
                                    CurrencyFormatter.formatCurrency(remaining, transaction.currency, maskIfHidden = false),
                                    dateText
                                )
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isSettled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xxs)
                        )
                    }
                } else if (isExp && transaction.reimbursableAmount == null && !isIncomeMasked) {
                    Spacer(modifier = Modifier.height(Spacing.md))
                    Text(
                        text = stringResource(R.string.reimbursable_hero_mark_chip),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(MaterialTheme.shapes.small)
                            .clickable(role = Role.Button, onClick = onReimbursableClick)
                            .padding(horizontal = Spacing.sm, vertical = Spacing.xxs)
                    )
                }

                if (transaction.currency.isNotEmpty() &&
                    !transaction.currency.equals(primaryCurrency, ignoreCase = true) &&
                    convertedAmount != null
                ) {
                    Text(
                        text = "\u2248 ${CurrencyFormatter.formatCurrency(convertedAmount, primaryCurrency)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (duplicateCount > 0) {
            SeeDuplicatesPeepButton(
                duplicateCount = duplicateCount,
                onClick = onSeeDuplicates,
                categoryColor = categoryColor
            )
        }
    }
}

/**
 * Compact tab peeping directly out from beneath the bottom edge of the hero card.
 *
 * Uses a plain [Surface] + [clickable] instead of M3 `OutlinedButton` / `Surface(onClick)`
 * so Material's `minimumInteractiveComponentSize` does not inject transparent top/bottom gaps
 * between the hero card and the button.
 */
@Composable
fun SeeDuplicatesPeepButton(
    duplicateCount: Int,
    onClick: () -> Unit,
    categoryColor: Color?,
    modifier: Modifier = Modifier
) {
    val isDark = com.pennywiseai.tracker.ui.theme.isDarkTheme()
    val peepShape = RoundedCornerShape(
        topStart = Spacing.none,
        topEnd = Spacing.none,
        bottomStart = Dimensions.CornerRadius.card,
        bottomEnd = Dimensions.CornerRadius.card
    )
    val basePeepSurface = MaterialTheme.colorScheme.background
    val peepBg = basePeepSurface

    Surface(
        modifier = modifier
            .padding(horizontal = Spacing.xl)
            .wrapContentWidth()
            .clip(peepShape)
            .clickable(
                role = Role.Button,
                onClick = onClick
            ),
        shape = peepShape,
        color = peepBg,
        border = if (isDark) {
            BorderStroke(
                width = Dimensions.Component.hairline,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.22f)
            )
        } else {
            null
        }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Icon(
                imageVector = Icons.Default.Layers,
                contentDescription = null,
                modifier = Modifier.size(Dimensions.Icon.small),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = pluralStringResource(
                    R.plurals.txn_detail_see_duplicates_count,
                    duplicateCount,
                    duplicateCount
                ),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
fun ExcludeFromAnalyticsCard(
    isExcluded: Boolean,
    isLinkedDuplicate: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .alpha(if (isLinkedDuplicate) 0.5f else 1f)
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
            // Display-only — the Row's clickable is the single toggle handler
            // so a tap can't fire the VM call twice (Greptile #454).
            Switch(
                checked = isLinkedDuplicate || isExcluded,
                onCheckedChange = null,
                enabled = !isLinkedDuplicate
            )
        }
    }
}

@Composable
internal fun TransactionHeroSectionPreviewContent(
    isDark: Boolean,
    isAmoled: Boolean = false,
    duplicateCount: Int = 2,
    themeStyle: ThemeStyle = ThemeStyle.DYNAMIC
) {
    val sampleTx = TransactionEntity(
        id = 1L,
        amount = BigDecimal("2000"),
        merchantName = "Mutual Fund SIP",
        category = "Investments",
        transactionType = TransactionType.INVESTMENT,
        dateTime = LocalDateTime.of(2026, 12, 11, 6, 9),
        transactionHash = "preview-hash"
    )
    PennyWiseTheme(
        darkTheme = isDark,
        dynamicColor = false,
        themeStyle = themeStyle,
        isAmoledMode = isAmoled
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(Dimensions.Padding.content)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                TransactionHeroSection(
                    transaction = sampleTx,
                    merchantDisplayName = sampleTx.merchantName,
                    typeColor = if (isDark) investment_dark else investment_light,
                    sign = "",
                    primaryCurrency = "INR",
                    convertedAmount = null,
                    categoryColor = Color(0xFF26A69A),
                    categoryEmoji = null,
                    hasSplits = false,
                    splitCount = 0,
                    loan = null,
                    linkedSummary = null,
                    isIncomeMasked = false,
                    duplicateCount = duplicateCount,
                    onMerchantClick = {},
                    onTypeClick = {},
                    onLoanClick = {},
                    onUnmarkLoanClick = {},
                    onMarkAsLoanClick = {},
                    onAmountClick = {},
                    onCategoryClick = {},
                    onSeeDuplicates = {}
                )
                Spacer(modifier = Modifier.height(if (duplicateCount > 0) Spacing.sm else Spacing.md))
                ExcludeFromAnalyticsCard(
                    isExcluded = false,
                    isLinkedDuplicate = false,
                    onClick = {}
                )
            }
        }
    }
}

@Preview(name = "Hero + Peep Button (Light)", widthDp = 412)
@Composable
private fun TransactionHeroSectionLightPreview() {
    TransactionHeroSectionPreviewContent(isDark = false, duplicateCount = 2)
}

@Preview(
    name = "Hero + Peep Button (Dark AMOLED)",
    widthDp = 412,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Composable
private fun TransactionHeroSectionDarkAmoledPreview() {
    TransactionHeroSectionPreviewContent(isDark = true, isAmoled = true, duplicateCount = 1)
}
