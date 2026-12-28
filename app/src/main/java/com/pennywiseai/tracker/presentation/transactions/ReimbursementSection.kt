package com.pennywiseai.tracker.presentation.transactions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.ReimbursementStatus
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.rules.MoneyBack
import com.pennywiseai.tracker.data.mapper.formatAmount
import com.pennywiseai.tracker.domain.refund.MoneyBackTotals
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.RowLabels
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.income
import com.pennywiseai.tracker.ui.theme.spending
import com.pennywiseai.tracker.ui.theme.success
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal
import java.time.YearMonth

/**
 * "Paid back" on the transaction screen (#1389, #1525). On a purchase: the money linked
 * back to it ("Paid back · 450 of 1,000"), each row unlinkable, and "Link money back"
 * while something is left; or, with nothing linked, waiting to be paid back or labelled
 * paid back outside the app. On money received: the purchases it pays back, and "Link
 * another purchase" while some of it is free; with nothing linked, "Link to a purchase"
 * while a purchase in its currency is waiting to be paid back. Draws nothing otherwise.
 */
@Composable
fun ReimbursementSection(
    viewModel: TransactionReimbursementViewModel,
    transaction: TransactionEntity,
    onOpenTransaction: (Long) -> Unit,
    onOpenAll: () -> Unit,
    onPickPayment: () -> Unit,
    onPickPurchase: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val moneyBack by viewModel.moneyBack.collectAsStateWithLifecycle()
    val paysBack by viewModel.paysBack.collectAsStateWithLifecycle()
    val canLink by viewModel.canLink.collectAsStateWithLifecycle()
    val canPay by viewModel.canPay.collectAsStateWithLifecycle()
    val purchasesToLink by viewModel.purchasesToLink.collectAsStateWithLifecycle()
    val oldPayment by viewModel.oldPayment.collectAsStateWithLifecycle()
    val oldPaidBack by viewModel.oldPaidBack.collectAsStateWithLifecycle()
    val status = transaction.reimbursementStatus
    val isIncome = transaction.transactionType == TransactionType.INCOME
    // False next to an old reimbursement link (#1389), which stays as it was.
    val offerPurchase = canPay

    val title = when {
        isIncome && (paysBack.isNotEmpty() || oldPaidBack.isNotEmpty() || (offerPurchase && purchasesToLink > 0)) ->
            stringResource(R.string.reimburse_paid_back_title)
        !isIncome && moneyBack.isNotEmpty() -> stringResource(
            R.string.money_back_section_title,
            CurrencyFormatter.formatCurrency(transaction.refundedTotal ?: BigDecimal.ZERO, transaction.currency),
            transaction.formatAmount(),
        )
        !isIncome && status != null -> stringResource(R.string.reimburse_section_title)
        else -> return
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.Layout.headerToContent)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            TextButton(onClick = onOpenAll, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.reimburse_see_all)) }
        }
        var unlinkId by remember { mutableStateOf<Long?>(null) }
        if (isIncome) {
            PaysBackRows(viewModel, transaction, paysBack, oldPaidBack, offerPurchase, onOpenTransaction, onPickPurchase) { unlinkId = it }
        } else {
            PurchaseRows(viewModel, transaction, moneyBack, canLink, oldPayment, onOpenTransaction, onPickPayment) { unlinkId = it }
        }
        unlinkId?.let { id ->
            AlertDialog(
                onDismissRequest = { unlinkId = null },
                title = { Text(stringResource(R.string.money_back_unlink_confirm_title)) },
                text = { Text(stringResource(R.string.money_back_unlink_confirm_message)) },
                confirmButton = {
                    TextButton(onClick = { unlinkId = null; viewModel.unlink(id) }, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.money_back_unlink_confirm))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { unlinkId = null }, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.txn_detail_action_cancel))
                    }
                },
            )
        }
    }
}

@Composable
private fun PurchaseRows(
    viewModel: TransactionReimbursementViewModel,
    transaction: TransactionEntity,
    moneyBack: List<com.pennywiseai.tracker.data.database.entity.LinkedTransaction>,
    canLink: Boolean,
    oldPayment: TransactionEntity?,
    onOpenTransaction: (Long) -> Unit,
    onPickPayment: () -> Unit,
    onUnlink: (Long) -> Unit,
) {
    GroupedList {
        if (moneyBack.isNotEmpty()) {
            val count = moneyBack.size + if (canLink) 1 else 0
            moneyBack.forEachIndexed { i, linked ->
                val payment = linked.transaction
                GroupedRow(position = ListItemPosition.from(i, count), onClick = { onOpenTransaction(payment.id) }) {
                    RowLabels(title = payment.merchantName, subtitle = payment.dateTime.format(AppDates.dateFormatter()))
                    Text(
                        CurrencyFormatter.signed("+", CurrencyFormatter.formatCurrency(linked.linkAmount, payment.currency)),
                        style = PennyWiseText.amountRow,
                        color = MaterialTheme.colorScheme.income,
                    )
                    IconButton(onClick = { onUnlink(payment.id) }, shapes = IconButtonDefaults.shapes()) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = stringResource(R.string.money_back_unlink, payment.merchantName),
                            modifier = Modifier.size(Dimensions.Icon.small),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (canLink) {
                GroupedRow(position = ListItemPosition.from(count - 1, count), onClick = onPickPayment) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.medium),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    RowLabels(
                        title = stringResource(R.string.money_back_link),
                        subtitle = stringResource(
                            R.string.money_back_left,
                            CurrencyFormatter.formatCurrency(MoneyBack.leftOn(transaction), transaction.currency),
                        ),
                        titleColor = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            return@GroupedList
        }
        when (transaction.reimbursementStatus) {
            // Always opens the sheet: one that can't take links (a split bill) can still be paid back in cash.
            ReimbursementStatus.PENDING -> GroupedRow(position = ListItemPosition.Single, onClick = onPickPayment) {
                Icon(
                    Icons.Outlined.Schedule,
                    contentDescription = null,
                    modifier = Modifier.size(Dimensions.Icon.medium),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                RowLabels(
                    title = stringResource(R.string.reimburse_pending_title),
                    subtitle = stringResource(R.string.reimburse_pending_subtitle),
                )
                IconButton(onClick = viewModel::clear, shapes = IconButtonDefaults.shapes()) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = stringResource(R.string.reimburse_remove),
                        modifier = Modifier.size(Dimensions.Icon.small),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            ReimbursementStatus.REIMBURSED -> {
                // Paid back outside the app, or by a payment from before #1525 that couldn't be linked.
                val linked = oldPayment
                GroupedRow(position = ListItemPosition.Single, onClick = linked?.let { { onOpenTransaction(it.id) } }) {
                    Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.medium),
                        tint = MaterialTheme.colorScheme.success,
                    )
                    RowLabels(
                        title = stringResource(R.string.reimburse_done_title),
                        subtitle = if (linked != null) {
                            stringResource(
                                R.string.reimburse_done_by,
                                linked.merchantName,
                                linked.formatAmount(),
                                linked.dateTime.format(AppDates.dateFormatter()),
                            )
                        } else {
                            stringResource(R.string.reimburse_done_unlinked)
                        },
                    )
                    IconButton(onClick = viewModel::markPending, shapes = IconButtonDefaults.shapes()) {
                        Icon(
                            Icons.AutoMirrored.Filled.Undo,
                            contentDescription = stringResource(R.string.reimburse_undo),
                            modifier = Modifier.size(Dimensions.Icon.small),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            null -> Unit
        }
    }
}

@Composable
private fun PaysBackRows(
    viewModel: TransactionReimbursementViewModel,
    transaction: TransactionEntity,
    paysBack: List<com.pennywiseai.tracker.data.database.entity.LinkedTransaction>,
    oldPaidBack: List<TransactionEntity>,
    offerPurchase: Boolean,
    onOpenTransaction: (Long) -> Unit,
    onPickPurchase: () -> Unit,
    onUnlink: (Long) -> Unit,
) {
    val free = MoneyBack.freeOn(transaction)
    // Money excluded from analytics counts as nothing, so its unlinked part isn't income either.
    val notLinked = if (transaction.excludedFromAnalytics) R.string.money_back_not_linked_excluded else R.string.money_back_not_linked
    val hasLinks = paysBack.isNotEmpty() || oldPaidBack.isNotEmpty()
    // Linked: "Link another purchase" says what's free. Nothing linked: the section shows while
    // a purchase is waiting to be paid back (ReimbursementSection's title).
    val linkRow = offerPurchase && (!hasLinks || free.signum() > 0)
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        GroupedList {
            val count = paysBack.size + oldPaidBack.size + if (linkRow) 1 else 0
            paysBack.forEachIndexed { i, linked ->
                val purchase = linked.transaction
                GroupedRow(position = ListItemPosition.from(i, count), onClick = { onOpenTransaction(purchase.id) }) {
                    RowLabels(title = purchase.merchantName, subtitle = purchase.dateTime.format(AppDates.dateFormatter()))
                    Text(
                        CurrencyFormatter.signed("-", CurrencyFormatter.formatCurrency(linked.linkAmount, purchase.currency)),
                        style = PennyWiseText.amountRow,
                        color = MaterialTheme.colorScheme.spending,
                    )
                    IconButton(onClick = { onUnlink(purchase.id) }, shapes = IconButtonDefaults.shapes()) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = stringResource(R.string.money_back_unlink, purchase.merchantName),
                            modifier = Modifier.size(Dimensions.Icon.small),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            oldPaidBack.forEachIndexed { i, expense ->
                GroupedRow(position = ListItemPosition.from(paysBack.size + i, count), onClick = { onOpenTransaction(expense.id) }) {
                    RowLabels(title = expense.merchantName, subtitle = expense.dateTime.format(AppDates.dateFormatter()))
                    Text(
                        CurrencyFormatter.signed("-", expense.formatAmount()),
                        style = PennyWiseText.amountRow,
                        color = MaterialTheme.colorScheme.spending,
                    )
                }
            }
            if (linkRow) {
                GroupedRow(position = ListItemPosition.from(count - 1, count), onClick = onPickPurchase) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.medium),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    RowLabels(
                        title = stringResource(if (hasLinks) R.string.money_back_link_another else R.string.money_back_link_purchase),
                        subtitle = if (hasLinks) {
                            stringResource(notLinked, CurrencyFormatter.formatCurrency(free, transaction.currency))
                        } else {
                            stringResource(R.string.money_back_link_purchase_hint)
                        },
                        titleColor = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
        if (!linkRow && paysBack.isNotEmpty() && free.signum() > 0) {
            Text(
                stringResource(notLinked, CurrencyFormatter.formatCurrency(free, transaction.currency)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.sm),
            )
        }
    }
}

/**
 * "What paid it back?" (#1525): money received in the purchase's currency since its day,
 * with something free on it, newest first. Tick several; each takes what it can of what is
 * left on the purchase, in the order ticked ([MoneyBack.fill]), so no amount is typed and
 * the purchase is never paid back more than its amount. "No linked payment" marks it paid
 * back by cash or a payment PennyWise didn't record.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PaidBackBySheet(
    viewModel: TransactionReimbursementViewModel,
    expense: TransactionEntity,
    onDismiss: () -> Unit,
) {
    // Opened only once its rows are in: a sheet that grew after opening jumped between heights.
    var loading by remember(expense.id) { mutableStateOf(true) }
    LaunchedEffect(expense.id) {
        viewModel.loadCandidates()
        loading = false
    }
    val candidates by viewModel.candidates.collectAsStateWithLifecycle()
    // A purchase that can't take links (a split bill) is offered "No linked payment" only.
    val canLink by viewModel.canLink.collectAsStateWithLifecycle()
    val cycleStartDay by viewModel.cycleStartDay.collectAsStateWithLifecycle()
    // Why a purchase that counts in no total lists nothing to pick (#1525).
    val uncounted by viewModel.uncounted.collectAsStateWithLifecycle()
    val rows = (candidates.takeUnless { loading } ?: return).takeIf { canLink }.orEmpty()
    var ticked by rememberSaveable(expense.id) { mutableStateOf(listOf<Long>()) }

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
                    stringResource(R.string.reimburse_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )
                val reason = uncounted
                if (canLink) {
                    Text(
                        stringResource(R.string.reimburse_sheet_hint, expense.currency, expense.dateTime.format(AppDates.dateFormatter())),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (reason != null) {
                    Text(
                        stringResource(
                            when (reason) {
                                MoneyBackTotals.Uncounted.CARD_SPEND_NOT_COUNTED -> R.string.money_back_uncounted_card
                                MoneyBackTotals.Uncounted.IGNORED_ACCOUNT -> R.string.money_back_uncounted_ignored
                            }
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val byId = rows.associateBy { it.id }
            val left = MoneyBack.leftOn(expense)
            val shares = MoneyBack.fill(left, ticked.mapNotNull { id -> byId[id]?.let { id to MoneyBack.freeOn(it) } }).toMap()
            val taken = shares.values.fold(BigDecimal.ZERO, BigDecimal::add)
            val nothingLeft = (left - taken).signum() <= 0
            // "No linked payment" only while nothing is linked: after that, the section shows what's left.
            val offerWaiting = expense.refundedTotal == null
            val count = rows.size + if (offerWaiting) 1 else 0
            LazyColumn(
                modifier = Modifier.weight(1f, fill = false),
                contentPadding = PaddingValues(bottom = Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.Layout.groupedListGap),
            ) {
                if (offerWaiting) {
                    item(key = "waiting") {
                        // No leading icon, so its text lines up with the payment rows under it.
                        GroupedRow(
                            position = ListItemPosition.from(0, count),
                            onClick = {
                                viewModel.markReimbursedUnlinked()
                                onDismiss()
                            },
                        ) {
                            RowLabels(
                                title = stringResource(R.string.reimburse_sheet_unlinked),
                                subtitle = stringResource(R.string.reimburse_sheet_unlinked_hint),
                            )
                        }
                    }
                }
                itemsIndexed(rows, key = { _, it -> it.id }) { i, payment ->
                    val isTicked = payment.id in ticked
                    val free = MoneyBack.freeOn(payment)
                    val share = shares[payment.id]
                    val enabled = isTicked || !nothingLeft
                    val date = payment.dateTime.format(AppDates.dateFormatter())
                    val subtitle = when {
                        !enabled -> stringResource(R.string.money_back_sheet_nothing_left)
                        share != null && share < free -> "$date · " + stringResource(
                            R.string.money_back_sheet_uses,
                            CurrencyFormatter.formatCurrency(share, payment.currency),
                            CurrencyFormatter.formatCurrency(free, payment.currency),
                        )
                        free < payment.amount -> "$date · " + stringResource(
                            R.string.money_back_sheet_free,
                            CurrencyFormatter.formatCurrency(free, payment.currency),
                        )
                        else -> date
                    }
                    GroupedRow(
                        position = ListItemPosition.from(i + if (offerWaiting) 1 else 0, count),
                        enabled = enabled,
                        onClick = { ticked = if (isTicked) ticked - payment.id else ticked + payment.id },
                        modifier = Modifier.semantics {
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
                        RowLabels(title = payment.merchantName, subtitle = subtitle, titleColor = ink)
                        Text(
                            CurrencyFormatter.signed("+", payment.formatAmount()),
                            style = PennyWiseText.amountRow,
                            color = if (enabled) MaterialTheme.colorScheme.income else ink,
                        )
                    }
                }
                if (rows.isEmpty() && canLink) {
                    item(key = "empty") {
                        Text(
                            stringResource(R.string.reimburse_sheet_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.sm),
                        )
                    }
                }
            }
            if (rows.isNotEmpty()) {
                PinnedToScreenBottom {
                    SheetFooter(expense, cycleStartDay, ticked.mapNotNull { id -> byId[id]?.let { it to (shares[id] ?: BigDecimal.ZERO) } }, onLink = {
                        viewModel.link(ticked.filter { it in shares })
                        onDismiss()
                    })
                }
            }
        }
    }
}

/**
 * Lifts [content] above the screen's bottom edge while the sheet is half open, so the
 * footer (and Link) stays in reach without dragging the sheet up. Fully open, it sits in
 * place. It covers the rows it floats over with the sheet's color.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PinnedToScreenBottom(content: @Composable () -> Unit) {
    val density = LocalDensity.current
    // Where the footer ends when the sheet is fully open: above the navigation bar and the sheet's bottom padding.
    val bottomGap = WindowInsets.navigationBars.getBottom(density) + with(density) { Spacing.md.toPx() }
    val overlap = with(density) { Spacing.sm.toPx() }
    val fade = with(density) { Spacing.lg.toPx() }
    val color = BottomSheetDefaults.ContainerColor
    var lift by remember { mutableFloatStateOf(0f) }
    Box(
        Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coordinates ->
                val bottom = coordinates.positionInRoot().y + coordinates.size.height
                val limit = coordinates.findRootCoordinates().size.height - bottomGap
                lift = (bottom - limit).coerceAtLeast(0f)
            },
    ) {
        Box(
            Modifier
                .graphicsLayer { translationY = -lift }
                .drawBehind {
                    if (lift > 0f) {
                        // From a little above the footer down past the screen's edge, over the rows behind it,
                        // with a short fade on top so a row cut off behind it doesn't end in a hard line.
                        drawRect(
                            Brush.verticalGradient(listOf(Color.Transparent, color), startY = -overlap - fade, endY = -overlap),
                            topLeft = Offset(0f, -overlap - fade),
                            size = Size(size.width, fade),
                        )
                        drawRect(color, topLeft = Offset(0f, -overlap), size = Size(size.width, size.height + overlap + lift + bottomGap))
                    }
                },
        ) { content() }
    }
}

/**
 * "450 of 1,000 · 550 left", the budget month the money comes off when it isn't the
 * payment's, and Link. The month follows the user's budget cycle ([cycleStartDay]), so
 * with a cycle from the 25th a payment on the 26th is in the next month's.
 */
@Composable
private fun SheetFooter(
    expense: TransactionEntity,
    cycleStartDay: Int,
    picked: List<Pair<TransactionEntity, BigDecimal>>,
    onLink: () -> Unit,
) {
    val back = (expense.refundedTotal ?: BigDecimal.ZERO) + picked.fold(BigDecimal.ZERO) { sum, (_, share) -> sum + share }
    val left = (expense.amount - back).max(BigDecimal.ZERO)
    val cycle = MoneyBackTotals.budgetMonthOf(expense.dateTime.toLocalDate(), cycleStartDay)
    val otherMonth = picked.filter { (payment, _) -> MoneyBackTotals.budgetMonthOf(payment.dateTime.toLocalDate(), cycleStartDay) != cycle }
        .fold(BigDecimal.ZERO) { sum, (_, share) -> sum + share }
    Column(Modifier.padding(horizontal = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(
            stringResource(
                R.string.money_back_sheet_progress,
                CurrencyFormatter.formatCurrency(back, expense.currency),
                expense.formatAmount(),
                CurrencyFormatter.formatCurrency(left, expense.currency),
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (otherMonth.signum() > 0) {
            Text(
                stringResource(
                    R.string.money_back_sheet_moves,
                    CurrencyFormatter.formatCurrency(otherMonth, expense.currency),
                    if (cycle.first.dayOfMonth == 1 && YearMonth.from(cycle.first) == YearMonth.from(cycle.second)) {
                        cycle.first.format(AppDates.pattern("MMMM yyyy"))
                    } else {
                        "${cycle.first.format(AppDates.pattern("d MMM"))} – ${cycle.second.format(AppDates.pattern("d MMM yyyy"))}"
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Button(
            onClick = onLink,
            enabled = picked.isNotEmpty(),
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.money_back_sheet_link)) }
    }
}

internal const val DISABLED_ALPHA = 0.38f
