package com.pennywiseai.tracker.presentation.transactions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.ReimbursementStatus
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.formatAmount
import com.pennywiseai.tracker.domain.refund.MoneyBack
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.RowLabels
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.spending
import com.pennywiseai.tracker.ui.theme.tabular
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal

/**
 * "What did it pay back?": [PaidBackBySheet] the other way round, opened from money
 * received. Purchases in the payment's currency up to its day with something left to come
 * back, those waiting to be paid back first. Tick several; each takes what it can of what is
 * free on the payment, in the order ticked ([MoneyBack.fill]), so no amount is typed and the
 * payment never pays back more than its amount. What isn't linked stays income. Linking
 * clears the payment's own budget impact, so the footer says so when it has one.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PaysBackSheet(
    viewModel: TransactionReimbursementViewModel,
    payment: TransactionEntity,
    onDismiss: () -> Unit,
) {
    // Opened only once its rows are in, as PaidBackBySheet is: a sheet that grew after opening jumped.
    var loading by remember(payment.id) { mutableStateOf(true) }
    LaunchedEffect(payment.id) {
        viewModel.loadPurchaseCandidates()
        loading = false
    }
    val candidates by viewModel.purchaseCandidates.collectAsStateWithLifecycle()
    val rows = candidates.takeUnless { loading } ?: return
    var ticked by rememberSaveable(payment.id) { mutableStateOf(listOf<Long>()) }

    val byId = rows.associateBy { it.id }
    val free = MoneyBack.freeOn(payment)
    val shares = MoneyBack.fill(free, ticked.mapNotNull { id -> byId[id]?.let { id to MoneyBack.leftOn(it) } }).toMap()
    val taken = shares.values.fold(BigDecimal.ZERO, BigDecimal::add)
    val nothingFree = (free - taken).signum() <= 0
    val (waiting, other) = rows.partition { it.reimbursementStatus == ReimbursementStatus.PENDING }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .navigationBarsPadding()
                .padding(horizontal = Dimensions.Padding.content)
                .padding(bottom = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Column(Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                Text(
                    stringResource(R.string.money_back_pays_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )
                val day = payment.dateTime.toLocalDate()
                Text(
                    stringResource(
                        R.string.money_back_pays_sheet_hint,
                        payment.currency,
                        day.minusDays(MoneyBack.PURCHASE_WINDOW_DAYS).format(AppDates.dateFormatter()),
                        day.format(AppDates.dateFormatter()),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LazyColumn(
                modifier = Modifier.weight(1f, fill = false),
                contentPadding = PaddingValues(bottom = Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.Layout.groupedListGap),
            ) {
                val pick: (Long) -> Unit = { id -> ticked = if (id in ticked) ticked - id else ticked + id }
                purchaseGroup("waiting", R.string.reimburse_waiting_label, waiting, ticked, shares, nothingFree, pick)
                purchaseGroup("other", R.string.money_back_pays_sheet_other, other, ticked, shares, nothingFree, pick)
                if (rows.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            stringResource(R.string.money_back_pays_sheet_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.sm),
                        )
                    }
                }
            }
            if (rows.isNotEmpty()) {
                PinnedToScreenBottom {
                    PaysBackFooter(payment, taken, enabled = shares.isNotEmpty(), onLink = {
                        viewModel.linkPurchases(ticked.filter { it in shares })
                        onDismiss()
                    })
                }
            }
        }
    }
}

/** One captioned group of the sheet's purchases, skipped when [purchases] is empty. */
private fun LazyListScope.purchaseGroup(
    key: String,
    caption: Int,
    purchases: List<TransactionEntity>,
    ticked: List<Long>,
    shares: Map<Long, BigDecimal>,
    nothingFree: Boolean,
    onPick: (Long) -> Unit,
) {
    if (purchases.isEmpty()) return
    item(key = "caption-$key") {
        Text(
            stringResource(caption),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .animateItem()
                .padding(horizontal = Spacing.sm)
                .padding(top = Spacing.xs)
                .semantics { heading() },
        )
    }
    itemsIndexed(purchases, key = { _, it -> it.id }) { i, purchase ->
        val isTicked = purchase.id in ticked
        val left = MoneyBack.leftOn(purchase)
        val share = shares[purchase.id]
        val enabled = isTicked || !nothingFree
        val date = purchase.dateTime.format(AppDates.dateFormatter())
        val subtitle = when {
            !enabled -> stringResource(R.string.money_back_pays_sheet_used_up)
            share != null && share < left -> "$date · " + stringResource(
                R.string.money_back_sheet_uses,
                CurrencyFormatter.formatCurrency(share, purchase.currency),
                CurrencyFormatter.formatCurrency(left, purchase.currency),
            )
            left < purchase.amount -> "$date · " + stringResource(
                R.string.money_back_left,
                CurrencyFormatter.formatCurrency(left, purchase.currency),
            )
            else -> date
        }
        GroupedRow(
            position = ListItemPosition.from(i, purchases.size),
            enabled = enabled,
            onClick = { onPick(purchase.id) },
            modifier = Modifier.animateItem().semantics {
                role = Role.Checkbox
                selected = isTicked
            },
        ) {
            val ink = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA)
            Icon(
                if (isTicked) Icons.Default.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                contentDescription = null,
                modifier = Modifier.size(Dimensions.Icon.medium),
                tint = if (isTicked) MaterialTheme.colorScheme.primary else ink,
            )
            RowLabels(title = purchase.merchantName, subtitle = subtitle, titleColor = ink)
            Text(
                CurrencyFormatter.signed("-", purchase.formatAmount()),
                style = PennyWiseText.amountRow,
                color = if (enabled) MaterialTheme.colorScheme.spending else ink,
            )
        }
    }
}

/**
 * "4,030 of 4,500 used · 470 stays income", a warning when the payment has a budget impact
 * of its own (linking clears it), and Link.
 */
@Composable
private fun PaysBackFooter(
    payment: TransactionEntity,
    taken: BigDecimal,
    enabled: Boolean,
    onLink: () -> Unit,
) {
    val used = (payment.refundLinkedTotal ?: BigDecimal.ZERO) + taken
    val rest = (payment.amount - used).max(BigDecimal.ZERO)
    Column(Modifier.padding(horizontal = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(
            stringResource(
                if (payment.excludedFromAnalytics) R.string.money_back_pays_sheet_progress_excluded else R.string.money_back_pays_sheet_progress,
                CurrencyFormatter.formatCurrency(used, payment.currency),
                payment.formatAmount(),
                CurrencyFormatter.formatCurrency(rest, payment.currency),
            ),
            style = MaterialTheme.typography.bodyMedium.tabular(),
            color = MaterialTheme.colorScheme.onSurface,
        )
        payment.budgetImpactType?.let { impact ->
            val category = payment.budgetCategory?.let { categoryLabel(it) }
            val clears = when {
                category == null -> stringResource(R.string.money_back_pays_sheet_clears_impact)
                impact == BudgetImpactType.DEDUCT_SPENT -> stringResource(R.string.money_back_pays_sheet_clears_refund, category)
                else -> stringResource(R.string.money_back_pays_sheet_clears_extra, category)
            }
            val warning = if (rest.signum() > 0) {
                clears + " " + stringResource(
                    if (payment.excludedFromAnalytics) R.string.money_back_pays_sheet_rest_excluded else R.string.money_back_pays_sheet_rest_income,
                    CurrencyFormatter.formatCurrency(rest, payment.currency))
            } else {
                clears
            }
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = RoundedCornerShape(Dimensions.CornerRadius.large),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(Icons.Outlined.Info, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                    Text(warning, style = MaterialTheme.typography.bodyMedium.tabular())
                }
            }
        }
        Button(
            onClick = onLink,
            enabled = enabled,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.money_back_sheet_link)) }
    }
}
