package com.pennywiseai.tracker.ui.components.cards

import com.pennywiseai.tracker.utils.AppDates

import android.content.res.Resources
import androidx.compose.ui.platform.LocalContext
import com.pennywiseai.tracker.R
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import com.pennywiseai.tracker.ui.theme.isDarkTheme
import com.pennywiseai.tracker.ui.theme.tag_needs_dark
import com.pennywiseai.tracker.ui.theme.tag_needs_light
import com.pennywiseai.tracker.ui.theme.tag_wants_dark
import com.pennywiseai.tracker.ui.theme.tag_wants_light
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.view.HapticFeedbackConstants
import com.pennywiseai.tracker.data.contacts.LocalMerchantDisplay
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.repository.LinkedTransactionSummary
import com.pennywiseai.tracker.ui.LocalNavAnimatedVisibilityScope
import com.pennywiseai.tracker.ui.LocalSharedTransitionScope
import com.pennywiseai.tracker.ui.sharedElementIcon
import com.pennywiseai.tracker.ui.components.BrandIcon
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.formatAmount
import java.math.BigDecimal
import java.time.format.DateTimeFormatter
import com.pennywiseai.tracker.ui.icons.categoryLabel

@Composable
fun TransactionItem(
    transaction: TransactionEntity,
    convertedAmount: BigDecimal? = null,
    displayCurrency: String? = null,
    showDate: Boolean = true,
    showTypeLabel: Boolean = true,
    listItemPosition: ListItemPosition = ListItemPosition.Single,
    profileAccountKeys: Map<Long, Set<String>> = emptyMap(),
    tags: List<String> = emptyList(),
    categoryDefaultTag: String? = null,
    onClick: () -> Unit = {},
    /** Optional long-press handler — used for bulk-edit selection entry. */
    onLongClick: (() -> Unit)? = null,
    /** Overrides the row's container colour (e.g. for selected state). */
    containerColor: androidx.compose.ui.graphics.Color? = null,
    linkedSummary: LinkedTransactionSummary? = null,
    isIncomeHiddenByDefault: Boolean = false,
    onUnlockIncome: (() -> Unit)? = null,
    onCategoryClick: ((TransactionEntity) -> Unit)? = null,
    isSplit: Boolean = false,
    onSplitClick: ((TransactionEntity) -> Unit)? = null,
    duplicateCount: Int = 0,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val isDark = isDarkTheme()
    val amountColor = remember(transaction.transactionType, isDark) {
        when (transaction.transactionType) {
            TransactionType.INCOME -> if (!isDark) income_light else income_dark
            TransactionType.EXPENSE -> if (!isDark) expense_light else expense_dark
            TransactionType.CREDIT -> if (!isDark) credit_light else credit_dark
            TransactionType.TRANSFER -> if (!isDark) transfer_light else transfer_dark
            TransactionType.INVESTMENT -> if (!isDark) investment_light else investment_dark
        }
    }

    val dateText = remember(transaction.dateTime) {
        transaction.dateTime.format(AppDates.dayMonthFormatter())
    }

    val isEffectivelyBusiness = remember(transaction, profileAccountKeys) {
        val effectiveProfileId = transaction.profileId ?: run {
            if (transaction.bankName != null && transaction.accountNumber != null) {
                val key = "${transaction.bankName}_${transaction.accountNumber}"
                profileAccountKeys.entries.firstOrNull { (_, keys) -> keys.contains(key) }?.key
            } else null
        }
        effectiveProfileId == ProfileEntity.BUSINESS_ID
    }

    val description = transaction.description?.takeIf { it.isNotBlank() }

    val resources = LocalContext.current.resources
    val isSensitiveType = transaction.transactionType == TransactionType.INCOME || transaction.transactionType == TransactionType.INVESTMENT
    val isIncomeMasked = isSensitiveType && AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault)

    val isExpenseOrCredit = transaction.transactionType == TransactionType.EXPENSE || transaction.transactionType == TransactionType.CREDIT

    val mandatoryTag = remember(transaction, tags, categoryDefaultTag) {
        if (isExpenseOrCredit) {
            tags.firstOrNull { it.equals("NEEDS", ignoreCase = true) }?.let { "Needs" }
                ?: tags.firstOrNull { it.equals("WANTS", ignoreCase = true) }?.let { "Wants" }
                ?: (categoryDefaultTag?.let { if (it.equals("NEEDS", true)) "Needs" else "Wants" })
                ?: com.pennywiseai.shared.data.bootstrap.DefaultCategoryData.ALL.firstOrNull { it.name.equals(transaction.category, ignoreCase = true) }?.defaultTag?.let {
                    if (it.equals("NEEDS", true)) "Needs" else "Wants"
                }
                ?: "Wants"
        } else null
    }

    val otherTags = remember(tags) {
        tags.filterNot { it.equals("NEEDS", ignoreCase = true) || it.equals("WANTS", ignoreCase = true) }
    }

    val subtitle = remember(
        transaction,
        mandatoryTag,
        otherTags,
        dateText,
        description,
        isDark,
        isEffectivelyBusiness,
        AmountPrivacy.hidden,
        isSplit,
        isIncomeMasked,
        isIncomeHiddenByDefault,
        linkedSummary,
        duplicateCount
    ) {
        buildAnnotatedString {
            append(dateText)

            if (mandatoryTag != null) {
                append(" \u00B7 ")
                val tagColor = if (mandatoryTag.equals("Needs", ignoreCase = true)) {
                    if (isDark) tag_needs_dark else tag_needs_light
                } else {
                    if (isDark) tag_wants_dark else tag_wants_light
                }
                withStyle(SpanStyle(color = tagColor, fontWeight = FontWeight.Medium)) {
                    append("#$mandatoryTag")
                }
            }

            for (customTag in otherTags) {
                append(" \u00B7 ")
                append("#$customTag")
            }

            if (description != null) {
                append(" \u00B7 ")
                append(if (isIncomeMasked) AmountPrivacy.MASK else CurrencyFormatter.maskAmountsIn(description))
            }

            val trailingMeta = buildList {
                if (showTypeLabel) {
                    when (transaction.transactionType) {
                        TransactionType.CREDIT -> add(resources.getString(R.string.txn_item_tag_credit))
                        TransactionType.TRANSFER -> {
                            if (transferTitleOverride(transaction, resources) == null) {
                                add(resources.getString(R.string.txn_item_tag_transfer))
                            }
                        }
                        TransactionType.INVESTMENT -> {
                            if (isIncomeMasked) {
                                add(AmountPrivacy.MASK)
                            } else {
                                add(resources.getString(R.string.txn_item_tag_investment))
                            }
                        }
                        else -> {}
                    }
                }
                if (transaction.isRecurring) add(resources.getString(R.string.txn_item_tag_recurring))
                if (isEffectivelyBusiness) add(resources.getString(R.string.txn_item_tag_business))
                if (transaction.excludedFromAnalytics) add(resources.getString(R.string.txn_item_tag_excluded))
                if (linkedSummary != null && linkedSummary.linkCount > 0) {
                    val isExp = transaction.transactionType == TransactionType.EXPENSE || transaction.transactionType == TransactionType.CREDIT
                    if (isExp) {
                        if (linkedSummary.isReimbursementEarnings(transaction.amount)) {
                            add(resources.getString(R.string.txn_link_reimbursement_earnings))
                        } else {
                            val refundedAmtText = if (isIncomeMasked) AmountPrivacy.MASK else CurrencyFormatter.formatCurrency(transaction.amount, transaction.currency)
                            add(resources.getString(R.string.txn_link_item_tag_refunded, refundedAmtText, linkedSummary.linkCount))
                        }
                    } else {
                        add("${linkedSummary.linkCount} linked")
                    }
                }
                transaction.balanceAfter?.let { balance ->
                    val isBalanceMasked = AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault)
                    val balanceText = if (isBalanceMasked) AmountPrivacy.MASK else CurrencyFormatter.formatCurrency(balance, transaction.currency)
                    add(resources.getString(R.string.txn_item_balance_after, balanceText))
                }
            }

            for (meta in trailingMeta) {
                append(" \u00B7 ")
                append(meta)
            }
        }
    }

    val amountPrefix = remember(transaction.transactionType) {
        if (!CurrencyFormatter.SHOW_TRANSACTION_AMOUNT_SIGNS) ""
        else when (transaction.transactionType) {
            TransactionType.INCOME -> "+"
            TransactionType.EXPENSE, TransactionType.CREDIT, TransactionType.INVESTMENT -> "-"
            TransactionType.TRANSFER -> ""
        }
    }

    val isExpenseType = transaction.transactionType == TransactionType.EXPENSE || transaction.transactionType == TransactionType.CREDIT
    val isEarnings = isExpenseType && (linkedSummary?.isReimbursementEarnings(transaction.amount) == true)
    val effectiveAmountColor = when {
        transaction.excludedFromAnalytics -> if (isDark) Color(0xFFB0B0B0) else Color(0xFF757575)
        isEarnings -> if (!isDark) income_light else income_dark
        else -> amountColor
    }
    val effectiveAmountPrefix = if (CurrencyFormatter.SHOW_TRANSACTION_AMOUNT_SIGNS && isEarnings) "+" else amountPrefix

    val formattedAmount = if (convertedAmount != null && displayCurrency != null) {
        CurrencyFormatter.formatCurrency(convertedAmount, displayCurrency)
    } else if (linkedSummary != null && linkedSummary.linkCount > 0) {
        when {
            isEarnings -> {
                val earnings = linkedSummary.reimbursementEarnings(transaction.amount)
                CurrencyFormatter.formatCurrency(earnings, transaction.currency)
            }
            isExpenseType -> {
                val net = linkedSummary.netExpense(transaction.amount)
                CurrencyFormatter.formatCurrency(net, transaction.currency)
            }
            else -> {
                val net = linkedSummary.netIncome(transaction.amount)
                CurrencyFormatter.formatCurrency(net, transaction.currency)
            }
        }
    } else {
        transaction.formatAmount()
    }

    val sharedTransitionScope = LocalSharedTransitionScope.current
    val animatedVisibilityScope = LocalNavAnimatedVisibilityScope.current
    val merchantDisplay = LocalMerchantDisplay.current

    // For a paired self-transfer row, the event ("Transfer → 9999" /
    // "Transfer from 1234") is more informative than the merchant name (often
    // the user's own contact name), and stops the two legs from looking like
    // duplicate rows in the list. Falls back to merchant otherwise.
    val transferTitle = transferTitleOverride(transaction, resources)

    val excludedAlpha = if (transaction.excludedFromAnalytics) 0.72f else 1f
    val titleColor = MaterialTheme.colorScheme.onSurface.copy(alpha = excludedAlpha)
    val displayTitle = if (isIncomeMasked) AmountPrivacy.MASK else (transferTitle ?: merchantDisplay(transaction.merchantName) ?: transaction.merchantName)

    Box(modifier = modifier.fillMaxWidth()) {
        ListItemCardV2(
            title = displayTitle,
            subtitle = subtitle,
            amount = CurrencyFormatter.signed(effectiveAmountPrefix, formattedAmount),
            titleColor = titleColor,
            amountColor = effectiveAmountColor,
            shape = listItemPosition.toShape(),
            contentPadding = Dimensions.Padding.cardCompact,
            onClick = {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                if (isIncomeMasked && onUnlockIncome != null) {
                    onUnlockIncome()
                } else {
                    onClick()
                }
            },
            onLongClick = onLongClick,
            containerColor = containerColor,
            modifier = Modifier,
            leadingContent = {
            val iconModifier = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
                with(sharedTransitionScope) {
                    sharedElementIcon(
                        key = "brand_icon_${transaction.id}",
                        animatedVisibilityScope = animatedVisibilityScope
                    )
                }
            } else {
                Modifier
            }
            val styledIconModifier = iconModifier.alpha(excludedAlpha)
            if (isIncomeMasked) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = styledIconModifier
                        .size(Dimensions.Icon.list)
                        .clickable {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            if (onUnlockIncome != null) {
                                onUnlockIncome()
                            }
                        }
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = stringResource(R.string.income_privacy_prompt_title),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            } else if (isSplit) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xFFD49B24),
                    modifier = styledIconModifier
                        .size(Dimensions.Icon.list)
                        .clickable {
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            if (onCategoryClick != null) {
                                onCategoryClick(transaction)
                            } else {
                                onSplitClick?.invoke(transaction)
                            }
                        }
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.CallSplit,
                            contentDescription = stringResource(R.string.txn_detail_split_label),
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            } else if (transaction.transactionType == TransactionType.TRANSFER) {
                Surface(
                    shape = CircleShape,
                    color = transfer_light,
                    modifier = styledIconModifier.size(Dimensions.Icon.list)
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Icon(
                            imageVector = Icons.Default.SwapHoriz,
                            contentDescription = stringResource(R.string.txn_type_transfer),
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            } else {
                val categoryClickModifier = if (onCategoryClick != null) {
                    Modifier.clickable {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        onCategoryClick(transaction)
                    }
                } else Modifier

                BrandIcon(
                    merchantName = transaction.merchantName,
                    modifier = styledIconModifier.then(categoryClickModifier),
                    size = Dimensions.Icon.list,
                    showBackground = true,
                    category = transaction.category
                )
            }
        },
        trailingContent = {
            if (convertedAmount != null && displayCurrency != null) {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(Spacing.xxs)
                ) {
                    val displayColor = if (isIncomeMasked) MaterialTheme.colorScheme.onSurface else effectiveAmountColor
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        if (linkedSummary != null && linkedSummary.linkCount > 0) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.txn_link_linked_badge),
                                tint = displayColor,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                        Text(
                            text = if (isIncomeMasked) AmountPrivacy.MASK else CurrencyFormatter.signed(effectiveAmountPrefix, CurrencyFormatter.formatCurrency(convertedAmount, displayCurrency)),
                            style = PennyWiseText.amountRow,
                            color = displayColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = if (isIncomeMasked) "(${AmountPrivacy.MASK})" else "(${transaction.formatAmount()})",
                        style = PennyWiseText.amountSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                val displayColor = if (isIncomeMasked) MaterialTheme.colorScheme.onSurface else effectiveAmountColor
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (linkedSummary != null && linkedSummary.linkCount > 0) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.txn_link_linked_badge),
                            tint = displayColor,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                    Text(
                        text = if (isIncomeMasked) AmountPrivacy.MASK else CurrencyFormatter.signed(effectiveAmountPrefix, formattedAmount),
                        style = PennyWiseText.amountRow,
                        color = displayColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        )
        if (duplicateCount > 0) {
            Text(
                text = "+$duplicateCount",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 10.sp,
                    lineHeight = 10.sp
                ),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = excludedAlpha),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 6.dp, top = 4.dp)
            )
        }
    }
}

/**
 * For TRANSFER rows that have `fromAccount` and `toAccount` populated,
 * synthesise a title that describes the event (which leg + the other
 * account's last-4) rather than the merchant. Returns null for any other
 * row, in which case the default merchant-as-title rendering wins.
 */
private fun shortAccountLabel(account: String): String? =
    account.takeUnless { it == com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity.WALLET_ACCOUNT_MARKER }
        ?.takeLast(4)?.takeIf { it.isNotBlank() }

private fun transferTitleOverride(transaction: TransactionEntity, resources: Resources): String? {
    if (transaction.transactionType != TransactionType.TRANSFER) return null
    val mine = transaction.accountNumber
    val from = transaction.fromAccount
    val to = transaction.toAccount
    val toLabel = to?.let { shortAccountLabel(it) ?: transaction.toBankName.orEmpty() }
    val fromLabel = from?.let { shortAccountLabel(it) ?: transaction.fromBankName.orEmpty() }
    return when {
        from != null && to != null && mine == from -> resources.getString(R.string.txn_item_transfer_to, toLabel)
        from != null && to != null && mine == to -> resources.getString(R.string.txn_item_transfer_from, fromLabel)
        to != null && mine != to -> resources.getString(R.string.txn_item_transfer_to, toLabel)
        from != null && mine != from -> resources.getString(R.string.txn_item_transfer_from, fromLabel)
        else -> null
    }
}
