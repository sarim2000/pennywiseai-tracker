package com.pennywiseai.tracker.presentation.transactions.components

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.isDarkTheme
import com.pennywiseai.tracker.ui.theme.tag_needs_dark
import com.pennywiseai.tracker.ui.theme.tag_needs_light
import com.pennywiseai.tracker.ui.theme.tag_on_needs_dark
import com.pennywiseai.tracker.ui.theme.tag_on_needs_light
import com.pennywiseai.tracker.ui.theme.tag_wants_dark
import com.pennywiseai.tracker.ui.theme.tag_wants_light
import com.pennywiseai.tracker.ui.theme.tag_on_wants_dark
import com.pennywiseai.tracker.ui.theme.tag_on_wants_light
import kotlinx.coroutines.delay

@Composable
fun TagEditorDialog(
    initialTags: List<String>,
    allAvailableTags: List<String>,
    isExpenseOrCredit: Boolean = true,
    categoryDefaultTag: String? = "WANTS",
    onConfirm: (List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    // Separate NEEDS / WANTS from other custom tags
    val initialNeedsWants = initialTags.firstOrNull { it.equals("NEEDS", ignoreCase = true) }
        ?.uppercase()
        ?: initialTags.firstOrNull { it.equals("WANTS", ignoreCase = true) }?.uppercase()
        ?: (categoryDefaultTag?.takeIf { it.equals("NEEDS", true) || it.equals("WANTS", true) } ?: "WANTS")

    var selectedClassification by remember { mutableStateOf(initialNeedsWants) }
    var selectedCustomTags by remember {
        mutableStateOf(
            initialTags.filterNot { it.equals("NEEDS", ignoreCase = true) || it.equals("WANTS", ignoreCase = true) }.toSet()
        )
    }

    var newTagInput by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    val totalCount = (if (isExpenseOrCredit) 1 else 0) + selectedCustomTags.size

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(R.plurals.txn_detail_label_tags, totalCount)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                if (isExpenseOrCredit) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Classification",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Required (choose one)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }

                        val isDark = isDarkTheme()
                        val needsBg = if (isDark) tag_needs_dark else tag_needs_light
                        val needsFg = if (isDark) tag_on_needs_dark else tag_on_needs_light
                        val wantsBg = if (isDark) tag_wants_dark else tag_wants_light
                        val wantsFg = if (isDark) tag_on_wants_dark else tag_on_wants_light

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            val isNeeds = selectedClassification.equals("NEEDS", ignoreCase = true)
                            FilterChip(
                                selected = isNeeds,
                                onClick = { selectedClassification = "NEEDS" },
                                label = {
                                    Text(
                                        "NEEDS",
                                        fontWeight = if (isNeeds) FontWeight.Bold else FontWeight.Normal,
                                        modifier = Modifier.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally)
                                    )
                                },
                                leadingIcon = if (isNeeds) {
                                    { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                } else null,
                                modifier = Modifier.weight(1f),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = isNeeds,
                                    borderColor = MaterialTheme.colorScheme.outlineVariant,
                                    selectedBorderColor = Color.Transparent
                                ),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = needsBg,
                                    selectedLabelColor = needsFg,
                                    selectedLeadingIconColor = needsFg
                                )
                            )

                            val isWants = selectedClassification.equals("WANTS", ignoreCase = true)
                            FilterChip(
                                selected = isWants,
                                onClick = { selectedClassification = "WANTS" },
                                label = {
                                    Text(
                                        "WANTS",
                                        fontWeight = if (isWants) FontWeight.Bold else FontWeight.Normal,
                                        modifier = Modifier.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally)
                                    )
                                },
                                leadingIcon = if (isWants) {
                                    { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                } else null,
                                modifier = Modifier.weight(1f),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = isWants,
                                    borderColor = MaterialTheme.colorScheme.outlineVariant,
                                    selectedBorderColor = Color.Transparent
                                ),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = wantsBg,
                                    selectedLabelColor = wantsFg,
                                    selectedLeadingIconColor = wantsFg
                                )
                            )
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.xs))
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    OutlinedTextField(
                        value = newTagInput,
                        onValueChange = { newTagInput = it },
                        placeholder = { Text("New tag") },
                        singleLine = true,
                        modifier = Modifier.weight(1f).focusRequester(focusRequester)
                    )
                    IconButton(
                        onClick = {
                            val trimmed = newTagInput.trim()
                            if (trimmed.isNotEmpty()) {
                                if (trimmed.equals("NEEDS", ignoreCase = true)) {
                                    selectedClassification = "NEEDS"
                                } else if (trimmed.equals("WANTS", ignoreCase = true)) {
                                    selectedClassification = "WANTS"
                                } else {
                                    selectedCustomTags = selectedCustomTags + trimmed
                                }
                                newTagInput = ""
                            }
                        },
                        enabled = newTagInput.isNotBlank()
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Add tag")
                    }
                }

                val tagsToDisplay = (allAvailableTags + selectedCustomTags)
                    .filterNot { it.equals("NEEDS", ignoreCase = true) || it.equals("WANTS", ignoreCase = true) }
                    .distinct()
                    .sorted()

                if (tagsToDisplay.isNotEmpty()) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        tagsToDisplay.forEach { tag ->
                            val isSelected = selectedCustomTags.contains(tag)
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    selectedCustomTags = if (isSelected) selectedCustomTags - tag else selectedCustomTags + tag
                                },
                                label = { Text(tag) },
                                leadingIcon = if (isSelected) {
                                    { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                } else null
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val finalTags = if (isExpenseOrCredit) {
                        selectedCustomTags.toList() + selectedClassification
                    } else {
                        selectedCustomTags.toList()
                    }
                    onConfirm(finalTags)
                },
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.txn_detail_action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.txn_detail_action_cancel))
            }
        }
    )
}
