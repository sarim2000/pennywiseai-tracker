package com.pennywiseai.tracker.presentation.subscriptions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.SubscriptionDirection
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.domain.spending.RecurringCharge
import com.pennywiseai.tracker.ui.components.BrandIcon
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.paymentsProgress
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.income
import com.pennywiseai.tracker.ui.theme.spending
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Bottom sheet for confirming a subscription payment / receipt (#412).
 *
 * Layout (top-down):
 *   - drag handle (single dismiss affordance — no redundant X)
 *   - eyebrow chip identifying the cadence ("MARK AS PAID" / "MARK AS RECEIVED")
 *   - brand icon + merchant name (compact header row)
 *   - hero amount — sized to the app's hero convention (headlineLarge Bold)
 *   - "When did you pay?" with 3 date chips (Today / Yesterday / Pick…)
 *   - CTA button with the amount baked into the label
 *   - small disclaimer about the cycle being advanced
 *
 * Adapts to subscription direction:
 *   - EXPENSE → expense palette + "Mark as paid"
 *   - INCOME  → income (teal) palette + "Mark as received"
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MarkAsPaidSheet(
    subscription: SubscriptionEntity,
    isPaidThisCycle: Boolean = false,
    candidates: List<TransactionEntity> = emptyList(),
    onDismiss: () -> Unit,
    onConfirm: (LocalDate) -> Unit,
    onLinkExisting: (TransactionEntity) -> Unit = {},
    /** "Link and update": link a charge at another price and bill it from now on, every cycle given (null keeps it). */
    onLinkWithNewPrice: (TransactionEntity, String?) -> Unit = { txn, _ -> onLinkExisting(txn) },
) {
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()

    val today = remember { LocalDate.now() }
    var selectedDate by remember { mutableStateOf(today) }
    var showDatePicker by remember { mutableStateOf(false) }

    val isIncome = subscription.direction == SubscriptionDirection.INCOME
    val amountColor = if (isIncome) {
        MaterialTheme.colorScheme.income
    } else {
        MaterialTheme.colorScheme.spending
    }
    val eyebrowText = stringResource(
        if (isIncome) R.string.mark_paid_eyebrow_received else R.string.mark_paid_eyebrow_paid
    )

    val confirmAndDismiss: () -> Unit = {
        onConfirm(selectedDate)
        scope.launch {
            sheetState.hide()
            onDismiss()
        }
    }

    val linkAndDismiss: (TransactionEntity) -> Unit = { txn ->
        onLinkExisting(txn)
        scope.launch {
            sheetState.hide()
            onDismiss()
        }
    }
    val linkNewPriceAndDismiss: (TransactionEntity, String?) -> Unit = { txn, cycle ->
        onLinkWithNewPrice(txn, cycle)
        scope.launch {
            sheetState.hide()
            onDismiss()
        }
    }
    // A charge at another price than the bill's (a plan switch) asks before linking: keep the
    // price, or bill the new one from now on. Only for a bill paid out, in its own currency.
    val isNewPrice: (TransactionEntity) -> Boolean = { txn ->
        !isIncome && txn.currency.equals(subscription.currency, ignoreCase = true) &&
            !RecurringCharge.sameAmount(txn.amount, subscription.amount)
    }
    var newPriceTarget by remember(subscription.id) { mutableStateOf<TransactionEntity?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        contentWindowInsets = { WindowInsets.navigationBars },
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(
                    horizontal = Dimensions.Padding.content,
                    vertical = Spacing.md,
                ),
        ) {
            // Eyebrow chip — financial-document micro-typography matching
            // the paywall sheet's pattern (gold there, primary here).
            EyebrowChip(
                text = eyebrowText,
                isAccent = isIncome,
            )
            Spacer(Modifier.height(Spacing.md))

            // Brand + merchant row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                BrandIcon(
                    merchantName = subscription.merchantName,
                    size = Dimensions.Icon.avatar,
                    showBackground = true,
                )
                Spacer(Modifier.width(Spacing.md))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = subscription.merchantName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    subscription.category?.let { cat ->
                        Text(
                            text = categoryLabel(cat),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(Spacing.lg))

            // Hero amount — typography carries the moment. amountHeadline
            // (headlineLarge size) matches the rest of the app's big-number
            // convention.
            Text(
                text = CurrencyFormatter.formatCurrency(subscription.amount, subscription.currency),
                style = PennyWiseText.amountHeadline,
                fontWeight = FontWeight.Bold,
                color = amountColor,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
            paymentsProgress(subscription)?.let { progress ->
                Text(
                    text = progress,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(Spacing.lg))

            // Already-paid notice — shown when this cycle was marked paid
            // already. Truth comes from the screen's VM (today-anchored
            // cycle check), passed in via [isPaidThisCycle] so the sheet
            // and row badge can't disagree.
            if (isPaidThisCycle) {
                androidx.compose.material3.Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(
                            horizontal = Dimensions.Padding.card,
                            vertical = Spacing.md,
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(Dimensions.Icon.inline),
                        )
                        Spacer(Modifier.width(Spacing.sm))
                        Text(
                            text = stringResource(
                                R.string.mark_paid_already_marked,
                                "${subscription.lastPaidAt?.format(AppDates.dayMonthFormatter())}"
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                Spacer(Modifier.height(Spacing.lg))
            }

            // Suggested-payment candidates (#412 follow-up). When the
            // subscription is on auto-pay, the bank SMS already created
            // EXPENSE rows for the merchant — tap one of these to link
            // (advances the schedule, no duplicate phantom row created).
            if (candidates.isNotEmpty()) {
                Text(
                    text = pluralStringResource(R.plurals.mark_paid_found_matches, candidates.size, candidates.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(Spacing.sm))
                GroupedList {
                    candidates.forEachIndexed { index, txn ->
                        val newPrice = isNewPrice(txn)
                        CandidateCard(
                            txn,
                            ListItemPosition.from(index, candidates.size),
                            isNewPrice = newPrice,
                            onClick = { if (newPrice) newPriceTarget = txn else linkAndDismiss(txn) },
                        )
                    }
                }
                newPriceTarget?.let { txn ->
                    Spacer(Modifier.height(Spacing.md))
                    NewPlanPrompt(
                        charge = txn,
                        currentCycle = subscription.billingCycle,
                        onLinkOnly = { linkAndDismiss(txn) },
                        onLinkAndUpdate = { cycle ->
                            linkNewPriceAndDismiss(txn, cycle.takeUnless { it == subscription.billingCycle })
                        },
                    )
                }
                Spacer(Modifier.height(Spacing.lg))
                OrDivider()
                Spacer(Modifier.height(Spacing.lg))
            }

            // Date selector — chips for the common cases (today, yesterday)
            // + a "Pick date" option that defers to the system date picker.
            Text(
                text = stringResource(R.string.mark_paid_when),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(Spacing.sm))
            DateChips(
                selected = selectedDate,
                today = today,
                onSelect = { selectedDate = it },
                onPickDate = { showDatePicker = true },
            )
            Spacer(Modifier.height(Spacing.lg))

            // CTA
            Button(
                onClick = confirmAndDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(Dimensions.Component.buttonHeight),
                shape = MaterialTheme.shapes.large,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                contentPadding = PaddingValues(horizontal = Spacing.md),
            ) {
                Text(
                    text = stringResource(
                        if (isIncome) R.string.mark_paid_cta_received else R.string.mark_paid_cta_paid,
                        CurrencyFormatter.formatCurrency(subscription.amount, subscription.currency)
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(Spacing.sm))

            // Quiet helper about cycle behavior so the user understands
            // why the subscription will "go away" from the due list.
            Text(
                text = if (isIncome) {
                    stringResource(R.string.mark_paid_helper_income, subscription.currency)
                } else {
                    stringResource(R.string.mark_paid_helper_expense)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(Spacing.sm))
        }
    }

    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = selectedDate.atStartOfDay(ZoneOffset.UTC)
                .toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    datePickerState.selectedDateMillis?.let { millis ->
                        selectedDate = java.time.Instant.ofEpochMilli(millis)
                            .atZone(ZoneOffset.UTC).toLocalDate()
                    }
                    showDatePicker = false
                }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.subscriptions_action_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.subscriptions_action_cancel)) }
            },
        ) {
            DatePicker(state = datePickerState)
        }
    }
}

/**
 * One suggested-payment card. Compact row: amount on the left (in the spending colour, like
 * a spend in the transactions list), merchant + relative date on the
 * right. Tap = link this transaction as the cycle's payment.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CandidateCard(
    txn: TransactionEntity,
    position: ListItemPosition,
    isNewPrice: Boolean = false,
    onClick: () -> Unit,
) {
    val amountColor = MaterialTheme.colorScheme.spending
    GroupedRow(position = position, onClick = onClick) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = CurrencyFormatter.formatCurrency(txn.amount, txn.currency),
                style = PennyWiseText.amountMedium,
                fontWeight = FontWeight.SemiBold,
                color = amountColor,
            )
            Text(
                text = txn.bankName?.let {
                    stringResource(R.string.mark_paid_candidate_subtitle, relativeDate(txn.dateTime.toLocalDate()), it)
                } ?: relativeDate(txn.dateTime.toLocalDate()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (isNewPrice) {
            androidx.compose.material3.Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                shape = CircleShape,
            ) {
                Text(
                    text = stringResource(R.string.mark_paid_new_price),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xxs),
                )
            }
            Spacer(Modifier.width(Spacing.sm))
        }
        Icon(
            imageVector = Icons.Outlined.CheckCircle,
            contentDescription = stringResource(R.string.mark_paid_link_payment),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(Dimensions.Icon.inline),
        )
    }
}

/**
 * "Bill EGP 1,000 from now on?" under a charge at another price: pick how often it
 * bills (the bill's own cycle first), then link it at the old price or take the new one.
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun NewPlanPrompt(
    charge: TransactionEntity,
    currentCycle: String,
    onLinkOnly: () -> Unit,
    onLinkAndUpdate: (String) -> Unit,
) {
    var cycle by remember(charge.id) { mutableStateOf(currentCycle) }
    androidx.compose.material3.Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(Dimensions.Padding.card)) {
            Text(
                text = stringResource(
                    R.string.mark_paid_new_plan_question,
                    CurrencyFormatter.formatCurrency(charge.amount, charge.currency),
                ),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(Spacing.sm))
            Text(
                text = stringResource(R.string.mark_paid_new_plan_every),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                modifier = Modifier.fillMaxWidth(),
            ) {
                (listOf(currentCycle) + PLAN_CYCLES.filter { it != currentCycle }).forEach { option ->
                    FilterChip(
                        selected = cycle == option,
                        shapes = FilterChipDefaults.shapes(),
                        onClick = { cycle = option },
                        label = { Text(billingCycleLabel(option)) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    )
                }
            }
            Spacer(Modifier.height(Spacing.sm))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onLinkOnly, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.mark_paid_link_only))
                }
                Button(onClick = { onLinkAndUpdate(cycle) }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.mark_paid_link_and_update))
                }
            }
        }
    }
}

/** The cycles a plan can switch to, as [SubscriptionEntity.billingCycle] stores them. */
private val PLAN_CYCLES = listOf("Weekly", "Monthly", "Quarterly", "Semi-Annual", "Annual")

/** "─── or mark today ───" divider sitting between the candidates list and the date selector. */
@Composable
private fun OrDivider() {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        androidx.compose.material3.HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outlineVariant,
        )
        Text(
            text = stringResource(R.string.mark_paid_or_mark_today),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        androidx.compose.material3.HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outlineVariant,
        )
    }
}

@Composable
private fun relativeDate(date: LocalDate): String {
    val today = LocalDate.now()
    val days = java.time.temporal.ChronoUnit.DAYS.between(date, today)
    return when {
        days == 0L -> stringResource(R.string.mark_paid_today)
        days == 1L -> stringResource(R.string.mark_paid_yesterday)
        days in 2..6 -> pluralStringResource(R.plurals.mark_paid_days_ago, days.toInt(), days.toInt())
        else -> date.format(AppDates.dayMonthFormatter())
    }
}

/** Tiny letter-spaced uppercase label. Matches the paywall eyebrow pattern. */
@Composable
private fun EyebrowChip(text: String, isAccent: Boolean) {
    val container = if (isAccent) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val content = if (isAccent) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    androidx.compose.material3.Surface(
        color = container,
        shape = CircleShape,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.SemiBold,
            ),
            color = content,
            modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateChips(
    selected: LocalDate,
    today: LocalDate,
    onSelect: (LocalDate) -> Unit,
    onPickDate: () -> Unit,
) {
    val yesterday = today.minusDays(1)
    val isToday = selected == today
    val isYesterday = selected == yesterday
    val isCustom = !isToday && !isYesterday

    Row(
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        modifier = Modifier.fillMaxWidth(),
    ) {
        FilterChip(
            selected = isToday,
            shapes = FilterChipDefaults.shapes(),
            onClick = { onSelect(today) },
            label = { Text(stringResource(R.string.mark_paid_today)) },
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
        )
        FilterChip(
            selected = isYesterday,
            shapes = FilterChipDefaults.shapes(),
            onClick = { onSelect(yesterday) },
            label = { Text(stringResource(R.string.mark_paid_yesterday)) },
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
        )
        FilterChip(
            selected = isCustom,
            shapes = FilterChipDefaults.shapes(),
            onClick = onPickDate,
            label = {
                Text(
                    text = if (isCustom) {
                        selected.format(AppDates.dayMonthFormatter())
                    } else {
                        stringResource(R.string.mark_paid_pick_date)
                    },
                )
            },
            leadingIcon = if (isCustom) null else {
                {
                    Icon(
                        imageVector = Icons.Outlined.CalendarToday,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.small),
                    )
                }
            },
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
        )
    }
}
