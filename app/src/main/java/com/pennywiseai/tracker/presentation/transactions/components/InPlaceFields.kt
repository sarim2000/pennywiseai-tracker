package com.pennywiseai.tracker.presentation.transactions.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import com.pennywiseai.tracker.ui.components.normalizeAmount
import com.pennywiseai.tracker.ui.components.rememberDecimalComma
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.isDarkTheme
import com.pennywiseai.tracker.utils.CurrencyFormatter

/**
 * In-place editable Merchant Name field with subtle underline, slightly darker background tint,
 * and autocomplete suggestions dropdown as the user types.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InPlaceMerchantField(
    value: String,
    onValueChange: (String) -> Unit,
    suggestions: List<String>,
    onSuggestionSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Merchant name"
) {
    val isDark = isDarkTheme()
    var expanded by remember { mutableStateOf(false) }

    // Area above underline is slightly darker to emphasize it's an input area
    val containerColor = if (isDark) {
        Color.Black.copy(alpha = 0.22f)
    } else {
        Color.Black.copy(alpha = 0.05f)
    }
    val underlineColor = if (isDark) {
        Color.White.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
    }

    val filteredSuggestions = remember(value, suggestions) {
        val q = value.trim()
        if (q.isEmpty()) emptyList()
        else suggestions
            .filter { it.isNotBlank() && it.contains(q, ignoreCase = true) && !it.equals(q, ignoreCase = true) }
            .distinct()
            .take(6)
    }

    ExposedDropdownMenuBox(
        expanded = expanded && filteredSuggestions.isNotEmpty(),
        onExpandedChange = { expanded = it },
        modifier = modifier.wrapContentWidth()
    ) {
        Box(
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable)
                .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 2.dp, bottomEnd = 2.dp))
                .background(containerColor)
                .drawBehind {
                    val strokeWidth = 1.5.dp.toPx()
                    val y = size.height - strokeWidth / 2
                    drawLine(
                        color = underlineColor,
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = strokeWidth
                    )
                }
                .padding(horizontal = Spacing.md, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            BasicTextField(
                value = value,
                onValueChange = {
                    onValueChange(it)
                    expanded = true
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurface
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                decorationBox = { innerTextField ->
                    Box(contentAlignment = Alignment.Center) {
                        if (value.isBlank()) {
                            Text(
                                text = placeholder,
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.Normal,
                                    textAlign = TextAlign.Center
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            )
                        }
                        innerTextField()
                    }
                }
            )
        }

        ExposedDropdownMenu(
            expanded = expanded && filteredSuggestions.isNotEmpty(),
            onDismissRequest = { expanded = false }
        ) {
            filteredSuggestions.forEach { suggestion ->
                DropdownMenuItem(
                    text = { Text(suggestion) },
                    leadingIcon = {
                        Icon(
                            Icons.Default.History,
                            contentDescription = null,
                            modifier = Modifier.size(Dimensions.Icon.small)
                        )
                    },
                    onClick = {
                        onSuggestionSelected(suggestion)
                        expanded = false
                    }
                )
            }
        }
    }
}

/**
 * In-place editable Amount field:
 * - Currency symbol dropdown (compact closed state showing symbol only, expanded showing symbol + code).
 * - Decimal number input field with subtle underline, slightly darker background tint, and large headline typography.
 */
@Composable
fun InPlaceAmountField(
    amount: String,
    onAmountChange: (String) -> Unit,
    currency: String,
    onCurrencyChange: (String) -> Unit,
    amountColor: Color,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onFocusChanged: (Boolean) -> Unit = {},
) {
    val isDark = isDarkTheme()
    var showCurrencyDropdown by remember { mutableStateOf(false) }

    val containerColor = if (isDark) {
        Color.Black.copy(alpha = 0.22f)
    } else {
        Color.Black.copy(alpha = 0.05f)
    }
    val underlineColor = if (isDark) {
        Color.White.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
    }

    val textMeasurer = rememberTextMeasurer()
    val displayTextStyle = MaterialTheme.typography.displaySmall.copy(
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Left,
        color = amountColor
    )
    val density = LocalDensity.current

    val twoDigitWidthDp = remember(density, displayTextStyle) {
        val measured = textMeasurer.measure("00", displayTextStyle)
        with(density) { measured.size.width.toDp() } + 16.dp
    }

    val dynamicBoxWidth = remember(amount, density, displayTextStyle, twoDigitWidthDp) {
        if (amount.isBlank() || amount.length <= 2) {
            twoDigitWidthDp
        } else {
            val measured = textMeasurer.measure(amount, displayTextStyle)
            val w = with(density) { measured.size.width.toDp() } + 16.dp
            w.coerceIn(twoDigitWidthDp, 220.dp)
        }
    }

    Row(
        modifier = modifier.wrapContentWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        // Currency Symbol Dropdown
        Box {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = containerColor,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { showCurrencyDropdown = true }
                    .padding(horizontal = Spacing.sm, vertical = 6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = CurrencyFormatter.getCurrencySymbol(currency),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = amountColor
                    )
                    Icon(
                        Icons.Default.ArrowDropDown,
                        contentDescription = "Select currency",
                        tint = amountColor.copy(alpha = 0.7f),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            DropdownMenu(
                expanded = showCurrencyDropdown,
                onDismissRequest = { showCurrencyDropdown = false }
            ) {
                CurrencyFormatter.getSupportedCurrencies().forEach { curr ->
                    DropdownMenuItem(
                        text = {
                            Text("${CurrencyFormatter.getCurrencySymbol(curr)}  $curr")
                        },
                        onClick = {
                            onCurrencyChange(curr)
                            showCurrencyDropdown = false
                        }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(Spacing.sm))

        // Amount Number Input with underline & subtle darker area (dynamically adapts in width)
        Box(
            modifier = Modifier
                .width(dynamicBoxWidth)
                .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 2.dp, bottomEnd = 2.dp))
                .background(containerColor)
                .drawBehind {
                    val strokeWidth = 2.dp.toPx()
                    val y = size.height - strokeWidth / 2
                    drawLine(
                        color = underlineColor,
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = strokeWidth
                    )
                }
                .padding(horizontal = 4.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            var amountFieldValue by remember {
                mutableStateOf(
                    TextFieldValue(
                        text = amount,
                        selection = TextRange(amount.length)
                    )
                )
            }
            val decimalComma = rememberDecimalComma()
            LaunchedEffect(amount) {
                if (amount != amountFieldValue.text) {
                    amountFieldValue = TextFieldValue(
                        text = amount,
                        selection = TextRange(amount.length)
                    )
                }
            }
            BasicTextField(
                value = amountFieldValue,
                onValueChange = { next ->
                    val cleaned = normalizeAmount(
                        next.text,
                        CurrencyFormatter.fractionDigits(currency),
                        decimalComma,
                        before = amount
                    )
                    if (cleaned != null) {
                        amountFieldValue = if (cleaned == next.text) {
                            next
                        } else {
                            TextFieldValue(
                                text = cleaned,
                                selection = TextRange(cleaned.length)
                            )
                        }
                        if (cleaned != amount) {
                            onAmountChange(cleaned)
                        }
                    }
                },
                singleLine = true,
                textStyle = displayTextStyle,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                cursorBrush = SolidColor(amountColor),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { onFocusChanged(it.isFocused) }
                    .then(
                        if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier
                    ),
                decorationBox = { innerTextField ->
                    Box(contentAlignment = Alignment.Center) {
                        if (amount.isBlank()) {
                            Text(
                                text = "",
                                style = displayTextStyle,
                                color = amountColor.copy(alpha = 0.35f)
                            )
                        }
                        innerTextField()
                    }
                }
            )
        }
    }
}
