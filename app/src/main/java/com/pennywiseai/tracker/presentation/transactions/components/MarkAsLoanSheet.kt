package com.pennywiseai.tracker.presentation.transactions.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.LoanDirection
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MarkAsLoanBottomSheet(
    transactionAmount: BigDecimal,
    transactionCurrency: String,
    direction: LoanDirection,
    recentPersonNames: List<String>,
    onDismiss: () -> Unit,
    onConfirm: (personName: String, note: String?, loanAmount: BigDecimal?) -> Unit
) {
    var personName by remember { mutableStateOf("") }
    var isAddingNew by remember { mutableStateOf(recentPersonNames.isEmpty()) }
    var note by remember { mutableStateOf("") }
    var loanAmountInput by remember(transactionAmount) {
        mutableStateOf(if (transactionAmount > BigDecimal.ZERO) transactionAmount.toPlainString() else "")
    }
    val parsedLoanAmount = loanAmountInput.toBigDecimalOrNull()
    val isLoanAmountValid = parsedLoanAmount != null &&
            parsedLoanAmount > BigDecimal.ZERO &&
            (transactionAmount <= BigDecimal.ZERO || parsedLoanAmount <= transactionAmount)

    val isDark = isDarkTheme()
    val loanColor = if (isDark) loan_dark else loan_light
    @Suppress("DEPRECATION")
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val fieldShape = RoundedCornerShape(16.dp)
    val fieldColors = TextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent,
        focusedLabelColor = MaterialTheme.colorScheme.primary,
        unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(0.7f)
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Dimensions.Padding.content)
                .padding(bottom = Spacing.xl)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            val formattedAmount = if (transactionAmount > BigDecimal.ZERO) {
                CurrencyFormatter.formatCurrency(transactionAmount, transactionCurrency)
            } else ""
            Text(
                text = stringResource(
                    if (direction == LoanDirection.LENT) R.string.txn_detail_loan_sheet_lent else R.string.txn_detail_loan_sheet_borrowed,
                    formattedAmount
                ),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = if (direction == LoanDirection.LENT) stringResource(R.string.txn_detail_loan_sheet_who_lent) else stringResource(R.string.txn_detail_loan_sheet_who_borrowed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!isAddingNew && recentPersonNames.isNotEmpty()) {
                recentPersonNames.forEach { name ->
                    Surface(
                        onClick = { personName = name },
                        shape = RoundedCornerShape(Dimensions.CornerRadius.medium),
                        color = if (personName == name) loanColor.copy(alpha = 0.12f)
                        else MaterialTheme.colorScheme.surfaceContainerLow,
                        border = if (personName == name) BorderStroke(1.dp, loanColor)
                        else null
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(loanColor.copy(alpha = 0.15f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    name.take(1).uppercase(),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = loanColor
                                )
                            }
                            Text(
                                name,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f)
                            )
                            if (personName == name) {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = null,
                                    tint = loanColor,
                                    modifier = Modifier.size(Dimensions.Icon.small)
                                )
                            }
                        }
                    }
                }

                TextButton(onClick = { isAddingNew = true; personName = "" }, shapes = ButtonDefaults.shapes()) {
                    Icon(
                        Icons.Default.PersonAdd,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.small)
                    )
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.txn_detail_loan_new_person))
                }
            } else {
                TextField(
                    value = personName,
                    onValueChange = { personName = it },
                    label = { Text(stringResource(R.string.txn_detail_loan_person_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = fieldShape,
                    colors = fieldColors
                )
                if (recentPersonNames.isNotEmpty()) {
                    TextButton(onClick = { isAddingNew = false; personName = "" }, shapes = ButtonDefaults.shapes()) {
                        Icon(
                            Icons.Default.People,
                            contentDescription = null,
                            modifier = Modifier.size(Dimensions.Icon.small)
                        )
                        Spacer(modifier = Modifier.width(Spacing.xs))
                        Text(stringResource(R.string.txn_detail_loan_pick_existing))
                    }
                }
            }

            TextField(
                value = loanAmountInput,
                onValueChange = { loanAmountInput = it },
                label = { Text(stringResource(R.string.txn_detail_loan_amount)) },
                supportingText = {
                    Text(
                        if (parsedLoanAmount != null && transactionAmount > BigDecimal.ZERO && parsedLoanAmount < transactionAmount) {
                            stringResource(R.string.txn_detail_loan_amount_partial_hint)
                        } else if (transactionAmount > BigDecimal.ZERO) {
                            stringResource(R.string.txn_detail_loan_amount_max, CurrencyFormatter.formatCurrency(transactionAmount, transactionCurrency))
                        } else {
                            ""
                        }
                    )
                },
                isError = !isLoanAmountValid,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth(),
                shape = fieldShape,
                colors = fieldColors
            )

            TextField(
                value = note,
                onValueChange = { note = it },
                label = { Text(stringResource(R.string.txn_detail_loan_note)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = fieldShape,
                colors = fieldColors
            )

            Button(
                onClick = {
                    onConfirm(
                        personName.trim(),
                        note.trim().ifEmpty { null },
                        parsedLoanAmount
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = personName.isNotBlank() && isLoanAmountValid,
                shape = RoundedCornerShape(Dimensions.CornerRadius.medium),
                colors = ButtonDefaults.buttonColors(
                    containerColor = loanColor
                )
            ) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = null,
                    modifier = Modifier.size(Dimensions.Icon.small)
                )
                Spacer(modifier = Modifier.width(Spacing.xs))
                Text(stringResource(R.string.txn_detail_action_confirm))
            }
        }
    }
}
