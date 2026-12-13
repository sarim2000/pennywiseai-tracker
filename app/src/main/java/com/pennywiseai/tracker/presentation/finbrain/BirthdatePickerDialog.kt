package com.pennywiseai.tracker.presentation.finbrain

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.time.format.TextStyle
import java.util.Locale

private enum class BirthdatePickerStep {
    DAY,
    YEAR,
    MONTH
}

private val RAW_DDMMYYYY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("ddMMuuuu")
    .withResolverStyle(ResolverStyle.STRICT)
private val DISPLAY_HEADER_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.getDefault())

/**
 * Birthdate selector supporting Year -> Month -> Day drill-down in calendar mode
 * and strict DD/MM/YYYY entry when toggled to text-input mode via the top-right pencil icon.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BirthdatePickerDialog(
    initialDate: LocalDate?,
    onDismiss: () -> Unit,
    onConfirm: (LocalDate) -> Unit
) {
    val today = remember { LocalDate.now() }
    val currentMonth = remember { YearMonth.from(today) }
    val fallbackDate = remember { today.minusYears(26) }

    var isInputMode by rememberSaveable { mutableStateOf(false) }
    var selectedDate by rememberSaveable { mutableStateOf(initialDate) }
    var displayedYear by rememberSaveable { mutableStateOf((initialDate ?: fallbackDate).year) }
    var displayedMonth by rememberSaveable { mutableStateOf((initialDate ?: fallbackDate).monthValue) }
    var step by rememberSaveable { mutableStateOf(BirthdatePickerStep.DAY) }
    var rawDigits by rememberSaveable { mutableStateOf(initialDate?.format(RAW_DDMMYYYY_FORMAT).orEmpty()) }
    var inputError by remember { mutableStateOf<String?>(null) }

    val displayedYearMonth = remember(displayedYear, displayedMonth) {
        YearMonth.of(displayedYear, displayedMonth)
    }

    BasicAlertDialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                // Header
                Column(modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 16.dp, bottom = 12.dp)) {
                    Text(
                        text = "Select date",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = selectedDate?.format(DISPLAY_HEADER_FORMAT) ?: "DD/MM/YYYY",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Medium,
                            color = if (selectedDate != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        IconButton(
                            onClick = {
                                if (!isInputMode) {
                                    rawDigits = selectedDate?.format(RAW_DDMMYYYY_FORMAT).orEmpty()
                                    inputError = null
                                    isInputMode = true
                                } else {
                                    inputError = null
                                    step = BirthdatePickerStep.DAY
                                    isInputMode = false
                                }
                            }
                        ) {
                            Icon(
                                imageVector = if (isInputMode) Icons.Default.CalendarToday else Icons.Default.Edit,
                                contentDescription = if (isInputMode) "Switch to calendar" else "Enter date manually"
                            )
                        }
                    }
                }

                HorizontalDivider()

                if (isInputMode) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = rawDigits,
                            onValueChange = { next ->
                                val cleaned = next.filter { it.isDigit() }.take(8)
                                rawDigits = cleaned
                                inputError = null
                                if (cleaned.length == 8) {
                                    val parsed = parseStrictBirthdateDigits(cleaned, today)
                                    if (parsed != null) {
                                        selectedDate = parsed
                                        displayedYear = parsed.year
                                        displayedMonth = parsed.monthValue
                                    } else {
                                        inputError = "Invalid date. Use DD/MM/YYYY."
                                    }
                                }
                            },
                            label = { Text("Birthdate") },
                            placeholder = { Text("DD/MM/YYYY") },
                            supportingText = {
                                Text(inputError ?: "Format: DD/MM/YYYY")
                            },
                            isError = inputError != null,
                            singleLine = true,
                            visualTransformation = DdMmYyyyVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                } else {
                    when (step) {
                        BirthdatePickerStep.DAY -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { step = BirthdatePickerStep.YEAR }
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val monthName = displayedYearMonth.month.getDisplayName(TextStyle.FULL, Locale.getDefault())
                                    Text(
                                        text = "$monthName ${displayedYearMonth.year}",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Icon(
                                        imageVector = Icons.Default.ArrowDropDown,
                                        contentDescription = "Choose year and month",
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    val minYm = YearMonth.of(1920, 1)
                                    IconButton(
                                        onClick = {
                                            val prev = displayedYearMonth.minusMonths(1)
                                            if (!prev.isBefore(minYm)) {
                                                displayedYear = prev.year
                                                displayedMonth = prev.monthValue
                                            }
                                        },
                                        enabled = displayedYearMonth.isAfter(minYm)
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous month")
                                    }
                                    IconButton(
                                        onClick = {
                                            val next = displayedYearMonth.plusMonths(1)
                                            if (!next.isAfter(currentMonth)) {
                                                displayedYear = next.year
                                                displayedMonth = next.monthValue
                                            }
                                        },
                                        enabled = displayedYearMonth.isBefore(currentMonth)
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next month")
                                    }
                                }
                            }

                            CalendarMonthGrid(
                                yearMonth = displayedYearMonth,
                                selectedDate = selectedDate,
                                today = today,
                                onSelectDate = { date ->
                                    selectedDate = date
                                    rawDigits = date.format(RAW_DDMMYYYY_FORMAT)
                                    inputError = null
                                },
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }

                        BirthdatePickerStep.YEAR -> {
                            val years = remember(today.year) { (1920..today.year).toList() }
                            val selectedIndex = (displayedYear - 1920).coerceIn(0, years.lastIndex)
                            val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = (selectedIndex - 4).coerceAtLeast(0))
                            LaunchedEffect(Unit) {
                                gridState.scrollToItem((selectedIndex - 4).coerceAtLeast(0))
                            }

                            Text(
                                text = "Select year",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp)
                            )

                            LazyVerticalGrid(
                                state = gridState,
                                columns = GridCells.Fixed(3),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(264.dp)
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                            ) {
                                items(years) { year ->
                                    val isCurrent = year == displayedYear
                                    Surface(
                                        shape = CircleShape,
                                        color = if (isCurrent) MaterialTheme.colorScheme.primary else Color.Transparent,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .clickable {
                                                displayedYear = year
                                                if (year == today.year && displayedMonth > today.monthValue) {
                                                    displayedMonth = today.monthValue
                                                }
                                                step = BirthdatePickerStep.MONTH
                                            }
                                    ) {
                                        Text(
                                            text = year.toString(),
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (isCurrent) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.padding(vertical = 10.dp)
                                        )
                                    }
                                }
                            }
                        }

                        BirthdatePickerStep.MONTH -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Select month · $displayedYear",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                TextButton(onClick = { step = BirthdatePickerStep.YEAR }) {
                                    Text("Change year")
                                }
                            }

                            LazyVerticalGrid(
                                columns = GridCells.Fixed(3),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(256.dp)
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                            ) {
                                items(Month.entries) { month ->
                                    val isFuture = displayedYear == today.year && month.value > today.monthValue
                                    val isCurrent = month.value == displayedMonth
                                    Surface(
                                        shape = RoundedCornerShape(20.dp),
                                        color = if (isCurrent && !isFuture) MaterialTheme.colorScheme.primary else Color.Transparent,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(20.dp))
                                            .then(
                                                if (!isFuture) {
                                                    Modifier.clickable {
                                                        displayedMonth = month.value
                                                        step = BirthdatePickerStep.DAY
                                                    }
                                                } else {
                                                    Modifier
                                                }
                                            )
                                    ) {
                                        Text(
                                            text = month.getDisplayName(TextStyle.SHORT, Locale.getDefault()),
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                            color = when {
                                                isFuture -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
                                                isCurrent -> MaterialTheme.colorScheme.onPrimary
                                                else -> MaterialTheme.colorScheme.onSurface
                                            },
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.padding(vertical = 14.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel")
                    }
                    TextButton(
                        onClick = {
                            if (isInputMode) {
                                if (rawDigits.length < 8) {
                                    inputError = "Enter complete date as DD/MM/YYYY."
                                } else {
                                    val parsed = parseStrictBirthdateDigits(rawDigits, today)
                                    if (parsed == null) {
                                        inputError = "Enter a valid past date (DD/MM/YYYY)."
                                    } else {
                                        onConfirm(parsed)
                                    }
                                }
                            } else {
                                selectedDate?.let(onConfirm)
                                if (selectedDate == null) {
                                    onDismiss()
                                }
                            }
                        }
                    ) {
                        Text("Save")
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarMonthGrid(
    yearMonth: YearMonth,
    selectedDate: LocalDate?,
    today: LocalDate,
    onSelectDate: (LocalDate) -> Unit,
    modifier: Modifier = Modifier
) {
    val firstDay = yearMonth.atDay(1)
    // Sunday-first leading blank count (Sunday = 7 -> 0, Monday = 1 -> 1, ..., Saturday = 6 -> 6)
    val leadingBlanks = firstDay.dayOfWeek.value % 7
    val totalDays = yearMonth.lengthOfMonth()
    val rows = (leadingBlanks + totalDays + 6) / 7
    val weekdayHeaders = listOf("S", "M", "T", "W", "T", "F", "S")

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(modifier = Modifier.fillMaxWidth()) {
            weekdayHeaders.forEach { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).padding(vertical = 4.dp)
                )
            }
        }
        for (row in 0 until rows) {
            Row(modifier = Modifier.fillMaxWidth()) {
                for (col in 0 until 7) {
                    val cellIndex = row * 7 + col
                    val dayNum = cellIndex - leadingBlanks + 1
                    if (dayNum !in 1..totalDays) {
                        Spacer(Modifier.weight(1f).aspectRatio(1f))
                    } else {
                        val date = yearMonth.atDay(dayNum)
                        val isFuture = date.isAfter(today)
                        val isSelected = date == selectedDate
                        val isToday = date == today
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .aspectRatio(1f)
                                .padding(2.dp)
                                .clip(CircleShape)
                                .then(if (!isFuture) Modifier.clickable { onSelectDate(date) } else Modifier),
                            contentAlignment = Alignment.Center
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                                border = if (isToday && !isSelected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
                                modifier = Modifier.matchParentSize()
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = dayNum.toString(),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = when {
                                            isSelected -> MaterialTheme.colorScheme.onPrimary
                                            isFuture -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
                                            else -> MaterialTheme.colorScheme.onSurface
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun parseStrictBirthdateDigits(digits: String, today: LocalDate): LocalDate? {
    if (digits.length != 8) return null
    val parsed = runCatching { LocalDate.parse(digits, RAW_DDMMYYYY_FORMAT) }.getOrNull() ?: return null
    if (parsed.year < 1900 || parsed.isAfter(today)) return null
    return parsed
}

private class DdMmYyyyVisualTransformation : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val trimmed = text.text.take(8)
        val out = buildString {
            for (i in trimmed.indices) {
                append(trimmed[i])
                if (i == 1 || i == 3) append('/')
            }
        }
        val offsetMapping = object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int = when {
                offset <= 1 -> offset
                offset <= 3 -> offset + 1
                offset <= 8 -> offset + 2
                else -> 10
            }.coerceAtMost(out.length)

            override fun transformedToOriginal(offset: Int): Int = when {
                offset <= 2 -> offset
                offset <= 5 -> offset - 1
                offset <= 10 -> offset - 2
                else -> trimmed.length
            }.coerceIn(0, trimmed.length)
        }
        return TransformedText(AnnotatedString(out), offsetMapping)
    }
}
