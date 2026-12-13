package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.ui.theme.Spacing
import java.math.BigDecimal

/**
 * A bottom sheet containing the SplitEditor to allow splitting a transaction into
 * multiple category amounts, or clearing splits.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SplitEditorModalSheet(
    transaction: TransactionEntity,
    initialSplits: List<SplitItem>,
    availableCategories: List<String>,
    onSave: (List<SplitItem>) -> Unit,
    onDismiss: () -> Unit,
    effectiveAmount: BigDecimal? = null
) {
    val targetTotal = effectiveAmount ?: transaction.amount
    @Suppress("DEPRECATION")
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var splits by remember {
        val sanitized = if (initialSplits.isNotEmpty()) {
            val defaultCat = availableCategories.firstOrNull() ?: ""
            initialSplits.mapIndexed { idx, item ->
                if (item.category !in availableCategories) {
                    val replacement = availableCategories.getOrNull(idx)
                        ?: availableCategories.firstOrNull { c -> c != defaultCat }
                        ?: defaultCat
                    item.copy(category = replacement)
                } else {
                    item
                }
            }
        } else {
            // If initializing splits for the first time, create two half splits of targetTotal
            val half = (targetTotal / BigDecimal(2)).setScale(2, java.math.RoundingMode.HALF_UP)
            val otherHalf = targetTotal - half
            val validTxCat = transaction.category.takeIf { it in availableCategories }
            val firstCat = validTxCat ?: availableCategories.firstOrNull() ?: ""
            val secondCat = availableCategories.firstOrNull { it != firstCat } ?: firstCat
            listOf(
                SplitItem(id = 0, category = firstCat, amount = half),
                SplitItem(id = 0, category = secondCat, amount = otherHalf)
            )
        }
        mutableStateOf(sanitized)
    }

    val isAmountZero = targetTotal <= BigDecimal.ZERO
    val splitsTotal = splits.fold(BigDecimal.ZERO) { acc, split -> acc + split.amount }
    val effectiveTotal = if (isAmountZero) splitsTotal else targetTotal
    val remaining = effectiveTotal - splitsTotal
    val isBalanced = if (isAmountZero) splits.isNotEmpty() && splits.all { it.amount > BigDecimal.ZERO } else remaining.abs() <= BigDecimal("0.01")
    val isValid = (splits.isEmpty()) || (isBalanced && splits.size >= 2 && splits.all { it.amount > BigDecimal.ZERO })

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md)
                .padding(bottom = Spacing.xl)
        ) {
            SplitEditor(
                totalAmount = effectiveTotal,
                currency = transaction.currency,
                splits = splits,
                availableCategories = availableCategories,
                onSplitsChanged = { splits = it },
                onRemoveSplits = { splits = emptyList() },
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(Spacing.md))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.txn_detail_action_cancel))
                }

                Button(
                    onClick = {
                        onSave(splits)
                        onDismiss()
                    },
                    enabled = isValid,
                    modifier = Modifier.weight(1f),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.txn_detail_action_save))
                }
            }
        }
    }
}
