package com.pennywiseai.tracker.ui.components.cards

import android.content.res.Resources
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.contacts.LocalMerchantDisplay
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.ReimbursementStatus
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.formatAmount
import com.pennywiseai.tracker.data.ledger.TransferRows
import com.pennywiseai.tracker.data.ledger.countedAmount
import com.pennywiseai.tracker.ui.LocalNavAnimatedVisibilityScope
import com.pennywiseai.tracker.ui.LocalSharedTransitionScope
import com.pennywiseai.tracker.ui.components.BrandLogo
import com.pennywiseai.tracker.ui.components.EmojiGlyph
import com.pennywiseai.tracker.ui.icons.BrandIcons
import com.pennywiseai.tracker.ui.icons.IconProvider
import com.pennywiseai.tracker.ui.icons.IconResource
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.icons.isValidCategoryOverride
import com.pennywiseai.tracker.ui.sharedElementIcon
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.ui.theme.spending
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal
import java.time.format.DateTimeFormatter

@Composable
fun TransactionItem(
    transaction: TransactionEntity,
    convertedAmount: BigDecimal? = null,
    /** The part of a split row shown in a category-filtered list (#1192); shown instead of its amount. */
    splitShare: BigDecimal? = null,
    /** How many category splits the row has; a row in Others that is split is filed, not unsorted. */
    splitCount: Int = 0,
    displayCurrency: String? = null,
    showDate: Boolean = true,
    showTypeLabel: Boolean = true,
    listItemPosition: ListItemPosition = ListItemPosition.Single,
    profileAccountKeys: Map<Long, Set<String>> = emptyMap(),
    /** The account the list is filtered to (`"${bankName}_${accountLast4}"`), if any: signs a transfer by its direction. */
    viewedAccountKey: String? = null,
    onClick: () -> Unit = {},
    /** Optional long-press handler — used for bulk-edit selection entry. */
    onLongClick: (() -> Unit)? = null,
    /** Overrides the row's container colour (e.g. for selected state). */
    containerColor: Color? = null,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val colorScheme = MaterialTheme.colorScheme
    val rowInk = containerColor?.let { colorScheme.contentColorFor(it).takeIf { ink -> ink.isSpecified } ?: it.bestInk() }
    val amountColor = rowInk ?: when (transaction.transactionType) {
        TransactionType.INCOME -> colorScheme.income
        TransactionType.EXPENSE -> colorScheme.spending
        TransactionType.CREDIT -> colorScheme.credit
        TransactionType.TRANSFER -> colorScheme.transfer
        TransactionType.INVESTMENT -> colorScheme.investment
    }

    val dateTimeFormatter = if (showDate) AppDates.dayMonthTimeFormatter() else AppDates.pattern("h:mm a")
    val dateTimeText = remember(transaction.dateTime, dateTimeFormatter) {
        transaction.dateTime.format(dateTimeFormatter)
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

    // User-written description, if present, is surfaced as the LEAD segment of
    // the subtitle (kept short) — not as the title. Promoting it to title made
    // casual notes ("movie night with sarah") read as inconsistent next to
    // brand-name merchants ("Uber", "Netflix") and routinely got truncated. The
    // merchant stays the visual heading; the description is a small contextual
    // tag below. (#383)
    val description = transaction.description?.takeIf { it.isNotBlank() }

    val resources = LocalContext.current.resources
    // For a paired self-transfer row, the event ("Transfer ••1234 → ••9999",
    // "Transfer → 9999" / "Transfer from 1234") is more informative than the
    // merchant name (often the user's own contact name), and stops the two legs
    // from looking like duplicate rows in the list. Falls back to merchant otherwise.
    val transferTitle = TransferRows.routeTitle(transaction, resources.getString(R.string.txn_item_tag_transfer))
        ?: transferTitleOverride(transaction, resources)
    val unsorted = transaction.needsCategory(splitCount)
    val categoryText = when {
        unsorted -> resources.getString(R.string.home_section_unsorted)
        splitCount > 0 && isUnsortedCategory(transaction.category) ->
            resources.getQuantityString(R.plurals.txn_detail_split_categories, splitCount, splitCount)
        else -> categoryLabel(transaction.category)
    }
    val subtitle = remember(transaction, splitShare, categoryText, dateTimeText, isEffectivelyBusiness, viewedAccountKey, AmountPrivacy.hidden) {
        buildList {
            // First, so a long description can't truncate it out of the one-line subtitle.
            if (splitShare != null) add(resources.getString(R.string.txn_item_tag_split_of, transaction.formatAmount()))
            // "Groceries · 6:42 PM": what it was, then when.
            add(categoryText)
            if (description != null) add(CurrencyFormatter.maskAmountsIn(description))
            add(dateTimeText)

            if (showTypeLabel) {
                when (transaction.transactionType) {
                    TransactionType.CREDIT -> add(resources.getString(R.string.txn_item_tag_credit))
                    TransactionType.TRANSFER -> {
                        if (transferTitle == null) {
                            add(resources.getString(R.string.txn_item_tag_transfer))
                        }
                    }
                    TransactionType.INVESTMENT -> {
                        val label = resources.getString(R.string.txn_item_tag_investment)
                        if (!categoryText.equals(label, ignoreCase = true)) add(label)
                    }
                    else -> {}
                }
            }
            if (transaction.transactionType == TransactionType.INCOME && transaction.budgetImpactType == BudgetImpactType.DEDUCT_SPENT) {
                add(resources.getString(R.string.txn_detail_budget_impact_refund))
            }
            if (transaction.isRecurring) add(resources.getString(R.string.txn_item_tag_recurring))
            // Read from a bank's alert email rather than its SMS.
            if (com.pennywiseai.tracker.data.email.BankEmailSenders.isEmailSender(transaction.smsSender)) {
                add(resources.getString(R.string.txn_item_tag_email))
            }
            if (isEffectivelyBusiness) add(resources.getString(R.string.txn_item_tag_business))
            // Mark rows the user excluded from analytics so it's visible in the
            // list which ones are skipped by spending stats (#451).
            if (transaction.excludedFromAnalytics) add(resources.getString(R.string.txn_item_tag_excluded))
            when (transaction.reimbursementStatus) {
                ReimbursementStatus.PENDING -> add(resources.getString(R.string.txn_item_tag_reimbursable))
                ReimbursementStatus.REIMBURSED -> add(resources.getString(R.string.txn_item_tag_reimbursed))
                null -> {}
            }
            // The SMS's stated balance is its own account's: not shown in the other side's list.
            transaction.balanceAfter?.takeIf { TransferRows.balanceAfterBelongsTo(transaction, viewedAccountKey) }?.let { balance ->
                add(resources.getString(R.string.txn_item_balance_after, CurrencyFormatter.formatCurrency(balance, transaction.currency)))
            }
        }.joinToString(" \u00B7 ")
    }

    val amountPrefix = remember(transaction, viewedAccountKey) {
        when (transaction.transactionType) {
            TransactionType.INCOME -> "+"
            TransactionType.EXPENSE, TransactionType.CREDIT, TransactionType.INVESTMENT -> "-"
            TransactionType.TRANSFER -> TransferRows.transferSign(transaction, viewedAccountKey)
        }
    }

    val nativeAmount = splitShare?.let { CurrencyFormatter.formatCurrency(it, transaction.currency) }
        ?: transaction.formatAmount()
    val formattedAmount = if (convertedAmount != null && displayCurrency != null) {
        CurrencyFormatter.formatCurrency(convertedAmount, displayCurrency)
    } else {
        nativeAmount
    }

    // Money back (#1525), in the row's own currency; not on a split share. A purchase shows what it
    // comes to once its money back comes off; money received shows what of it still counts as income.
    val afterMoneyBack = when {
        splitShare != null -> null
        transaction.transactionType == TransactionType.INCOME -> transaction.refundLinkedTotal?.let {
            stringResource(
                R.string.money_back_left_as_income,
                CurrencyFormatter.signed("+", CurrencyFormatter.formatCurrency((transaction.amount - it).max(BigDecimal.ZERO), transaction.currency))
            )
        }
        else -> transaction.refundedTotal?.let {
            stringResource(
                R.string.money_back_after_refunds,
                CurrencyFormatter.formatCurrency((transaction.amount - it).max(BigDecimal.ZERO), transaction.currency)
            )
        }
    }

    val sharedTransitionScope = LocalSharedTransitionScope.current
    val animatedVisibilityScope = LocalNavAnimatedVisibilityScope.current
    val merchantDisplay = LocalMerchantDisplay.current

    ListItemCardV2(
        title = transferTitle ?: merchantDisplay(transaction.merchantName) ?: transaction.merchantName,
        subtitle = subtitle,
        amount = CurrencyFormatter.signed(amountPrefix, formattedAmount),
        amountColor = amountColor,
        subtitleColor = rowInk ?: if (unsorted) {
            colorScheme.unsorted
        } else {
            colorScheme.onSurfaceVariant
        },
        shape = listItemPosition.toShape(),
        contentPadding = Dimensions.Padding.card,
        onClick = {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onClick()
        },
        onLongClick = onLongClick,
        containerColor = containerColor,
        modifier = modifier,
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
            TransactionAvatar(
                merchantName = transaction.merchantName,
                category = transaction.category,
                modifier = iconModifier,
                rowFill = containerColor,
                unsorted = unsorted,
                splitCount = splitCount,
                transfer = transaction.transactionType == TransactionType.TRANSFER,
                // The subtitle names the category, or the split when there's no parent to name.
                contentDescription = if (splitCount > 0 && !isUnsortedCategory(transaction.category)) {
                    pluralStringResource(R.plurals.txn_detail_split_categories, splitCount, splitCount)
                } else {
                    null
                }
            )
        },
        trailingContent = {
            if (convertedAmount != null && displayCurrency != null) {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(Spacing.xxs)
                ) {
                    Text(
                        text = CurrencyFormatter.signed(amountPrefix, CurrencyFormatter.formatCurrency(convertedAmount, displayCurrency)),
                        style = PennyWiseText.amountRow,
                        color = amountColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "($nativeAmount)",
                        style = PennyWiseText.amountSmall,
                        color = rowInk ?: colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    afterMoneyBack?.let { MoneyBackChip(it, rowInk) }
                }
            } else if (afterMoneyBack != null) {
                // Money back (#1525): the amount, struck through and greyed, over what it comes to now.
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(Spacing.xxs)
                ) {
                    Text(
                        text = CurrencyFormatter.signed(amountPrefix, formattedAmount),
                        style = PennyWiseText.amountRow.copy(textDecoration = TextDecoration.LineThrough),
                        color = rowInk ?: colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    MoneyBackChip(afterMoneyBack, rowInk)
                }
            } else {
                Text(
                    text = CurrencyFormatter.signed(amountPrefix, formattedAmount),
                    style = PennyWiseText.amountRow,
                    color = amountColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    )
}

/**
 * For TRANSFER rows with only one of `fromAccount` / `toAccount` set,
 * synthesise a title that describes the event (which leg + the other
 * account's last-4) rather than the merchant. Rows with both get
 * [TransferRows.routeTitle] instead. Returns null for any other row, in
 * which case the default merchant-as-title rendering wins.
 */
private fun transferTitleOverride(transaction: TransactionEntity, resources: Resources): String? {
    if (transaction.transactionType != TransactionType.TRANSFER) return null
    val mine = transaction.accountNumber
    val from = transaction.fromAccount
    val to = transaction.toAccount
    // A Cash wallet saved without an identifier has a blank last4: name it by its bank name instead.
    val toLabel = to?.let { TransferRows.shortAccount(it) ?: transaction.toBankName.orEmpty() }
    val fromLabel = from?.let { TransferRows.shortAccount(it) ?: transaction.fromBankName.orEmpty() }
    return when {
        from != null && to != null && mine == from -> resources.getString(R.string.txn_item_transfer_to, toLabel)
        from != null && to != null && mine == to -> resources.getString(R.string.txn_item_transfer_from, fromLabel)
        to != null && mine != to -> resources.getString(R.string.txn_item_transfer_to, toLabel)
        from != null && mine != from -> resources.getString(R.string.txn_item_transfer_from, fromLabel)
        else -> null
    }
}

/**
 * Whether the row still needs a category: blank, the legacy "Uncategorized" sentinel
 * ([isValidCategoryOverride]), or Others, where SMS rows land when nothing matched.
 * Others is the set Home's "Needs a category" count walks, so the row says the same
 * thing as that count.
 *
 * ponytail: matches Others by its built-in name; a user who renamed Others keeps the
 * count on Home but not this styling. Pass the current name in if that ever matters.
 */
fun isUnsortedCategory(category: String): Boolean =
    !category.isValidCategoryOverride() || category.equals("Others", ignoreCase = true)

/**
 * [isUnsortedCategory] for a whole row. One that counts for nothing (kept out of totals,
 * or lent or borrowed in full) isn't asked about, as on Home's "Needs a category" card.
 */
fun TransactionEntity.needsCategory(splitCount: Int = 0): Boolean =
    splitCount == 0 && isUnsortedCategory(category) && countedAmount().signum() > 0

/**
 * What marks a row that needs a category: its "?" badge, label and chip. Tertiary is a
 * fill and sits on the surface in some accents (Surface dark: 1.1:1), so it's nudged
 * until it reads on every neutral surface.
 */
val ColorScheme.unsorted: Color
    get() = tertiary.readableOn(neutralSurfaces)

/** What the small badge on a merchant logo shows. */
enum class AvatarCorner { Category, NeedsCategory, Split }

/**
 * The badge on a merchant logo: a status the logo would otherwise hide, else the
 * category the user gave the row. None without a logo ([hasLogo] false), where the
 * category is the avatar's own glyph, on a transfer, and for a category that is no
 * choice of the user's (blank, "Uncategorized", Others).
 */
fun avatarCorner(hasLogo: Boolean, category: String, unsorted: Boolean, split: Boolean, transfer: Boolean): AvatarCorner? = when {
    !hasLogo -> null
    unsorted -> AvatarCorner.NeedsCategory
    split -> AvatarCorner.Split
    transfer || isUnsortedCategory(category) -> null
    else -> AvatarCorner.Category
}

/**
 * A transaction's leading badge. A bundled merchant logo leads, with the category (or the
 * row's status) as a small [TransactionCornerBadge] at its bottom end. Without a logo: a
 * "?" on [unsorted] for a row that still needs a category, else the split or transfer
 * glyph, else the category glyph, each on a wash of its colour. The row uses a circle;
 * the detail screen passes an Expressive cookie [shape] at a larger [size].
 */
@Composable
fun TransactionAvatar(
    merchantName: String,
    category: String,
    modifier: Modifier = Modifier,
    size: Dp = Dimensions.Icon.list,
    glyphSize: Dp = Dimensions.Icon.medium,
    shape: Shape = CircleShape,
    rowFill: Color? = null,
    unsorted: Boolean = isUnsortedCategory(category),
    /** How many categories the row is split across; 0 when it isn't. */
    splitCount: Int = 0,
    transfer: Boolean = false,
    /** What the avatar sits on: the corner badge's ring and wash are drawn in it. */
    backdrop: Color = rowFill ?: MaterialTheme.colorScheme.surfaceContainerLow,
    cornerSize: Dp = Dimensions.Icon.cornerBadge,
    cornerGlyphSize: Dp = Dimensions.Icon.cornerBadgeGlyph,
    /** Read out for the avatar; null keeps it silent beside a title and category already read. */
    contentDescription: String? = null,
    logoShape: Shape = MaterialTheme.shapes.extraSmall,
) {
    val colorScheme = MaterialTheme.colorScheme
    // Not remembered: these read the live user category styles, so a changed icon shows at once.
    val logo = BrandIcons.getIconResource(merchantName)
    val icon = when {
        logo != null -> IconResource.DrawableResource(logo)
        splitCount > 0 -> IconResource.VectorIcon(Icons.AutoMirrored.Filled.CallSplit, colorScheme.primary)
        transfer -> IconResource.VectorIcon(Icons.Default.SwapHoriz, colorScheme.transfer)
        else -> IconProvider.getCategoryIcon(merchantName, category)
    }
    Box(
        modifier = modifier
            .size(size)
            .clearAndSetSemantics { contentDescription?.let { this.contentDescription = it } }
    ) {
        val base = Modifier.matchParentSize().clip(shape)
        when {
            unsorted && icon !is IconResource.DrawableResource -> Box(
                modifier = base.background(colorScheme.unsorted),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Help,
                    contentDescription = null,
                    tint = colorScheme.unsorted.bestInk(),
                    modifier = Modifier.size(glyphSize)
                )
            }
            icon is IconResource.DrawableResource -> Box(
                modifier = base.background(colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center
            ) {
                BrandLogo(
                    resId = icon.resId,
                    contentDescription = null,
                    modifier = Modifier.size(glyphSize),
                    shape = logoShape,
                )
            }
            icon is IconResource.VectorIcon -> {
                val wash = icon.tint.copy(alpha = Dimensions.Alpha.categoryTint)
                Box(modifier = base.background(wash), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon.icon,
                        contentDescription = null,
                        tint = if (rowFill != null) {
                            icon.tint.copy(alpha = 1f).readableOn(listOf(wash.compositeOver(rowFill)), GRAPHIC_CONTRAST)
                        } else {
                            colorScheme.inkOnWash(icon.tint, Dimensions.Alpha.categoryTint, GRAPHIC_CONTRAST)
                        },
                        modifier = Modifier.size(glyphSize)
                    )
                }
            }
            icon is IconResource.Emoji -> Box(
                modifier = base.background(icon.tint.copy(alpha = Dimensions.Alpha.categoryTint)),
                contentAlignment = Alignment.Center
            ) {
                EmojiGlyph(icon.emoji, glyphSize)
            }
        }
        TransactionCornerBadge(
            merchantName = merchantName,
            category = category,
            backdrop = backdrop,
            modifier = Modifier.align(Alignment.BottomEnd),
            unsorted = unsorted,
            splitCount = splitCount,
            transfer = transfer,
            size = cornerSize,
            glyphSize = cornerGlyphSize
        )
    }
}

/**
 * The [avatarCorner] badge for [merchantName]'s logo, ringed in [backdrop] so it reads
 * where it overlaps the logo. Place it at the bottom end of the logo; it draws nothing
 * when the merchant has no bundled logo or no corner applies. [describe] reads it out,
 * for rows that don't name the category in text.
 */
@Composable
fun TransactionCornerBadge(
    merchantName: String,
    category: String,
    backdrop: Color,
    modifier: Modifier = Modifier,
    unsorted: Boolean = false,
    splitCount: Int = 0,
    transfer: Boolean = false,
    size: Dp = Dimensions.Icon.cornerBadge,
    glyphSize: Dp = Dimensions.Icon.cornerBadgeGlyph,
    describe: Boolean = false,
) {
    val corner = avatarCorner(
        hasLogo = BrandIcons.getIconResource(merchantName) != null,
        category = category,
        unsorted = unsorted,
        split = splitCount > 0,
        transfer = transfer
    ) ?: return
    val colorScheme = MaterialTheme.colorScheme
    val icon = when (corner) {
        AvatarCorner.NeedsCategory -> IconResource.VectorIcon(Icons.AutoMirrored.Filled.Help, colorScheme.unsorted)
        AvatarCorner.Split -> IconResource.VectorIcon(Icons.AutoMirrored.Filled.CallSplit, colorScheme.primary)
        AvatarCorner.Category -> IconProvider.getCategoryIcon(merchantName, category)
    }
    val tint = icon.tint.copy(alpha = 1f)
    // "Needs a category" keeps its solid fill, as on the full-size badge; the rest wash.
    val fill = if (corner == AvatarCorner.NeedsCategory) tint
    else tint.copy(alpha = Dimensions.Alpha.categoryTint).compositeOver(backdrop)
    val description = when {
        !describe -> null
        corner == AvatarCorner.NeedsCategory -> stringResource(R.string.home_section_unsorted)
        corner == AvatarCorner.Split -> pluralStringResource(R.plurals.txn_detail_split_categories, splitCount, splitCount)
        else -> categoryLabel(category)
    }
    Box(
        modifier = modifier
            .size(size)
            .background(fill, CircleShape)
            .border(Dimensions.Component.dividerThickness, backdrop, CircleShape)
            .clearAndSetSemantics { description?.let { contentDescription = it } },
        contentAlignment = Alignment.Center
    ) {
        when (icon) {
            is IconResource.VectorIcon -> Icon(
                imageVector = icon.icon,
                contentDescription = null,
                tint = if (corner == AvatarCorner.NeedsCategory) fill.bestInk() else tint.readableOn(listOf(fill), GRAPHIC_CONTRAST),
                modifier = Modifier.size(glyphSize)
            )
            is IconResource.Emoji -> EmojiGlyph(icon.emoji, glyphSize, decorative = true)
        }
    }
}

/** "↩ EGP 550 after refunds", or "↩ +EGP 150 left as income" on money received (#1525). */
@Composable
private fun MoneyBackChip(label: String, rowInk: Color?) {
    val ink = rowInk ?: MaterialTheme.colorScheme.onSecondaryContainer
    androidx.compose.material3.Surface(
        shape = MaterialTheme.shapes.small,
        color = if (rowInk != null) Color.Transparent else MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.xs, vertical = Spacing.xxs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xxs)
        ) {
            androidx.compose.material3.Icon(
                androidx.compose.material.icons.Icons.AutoMirrored.Filled.Undo,
                contentDescription = null,
                modifier = Modifier.size(Dimensions.Icon.small),
                tint = ink
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
