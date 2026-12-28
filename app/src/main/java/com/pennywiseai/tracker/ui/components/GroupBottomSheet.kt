package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.RowLabels
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GroupBottomSheet(
    currentGroup: TransactionGroupEntity?,
    availableGroups: List<TransactionGroupEntity>,
    onDismiss: () -> Unit,
    onAddToGroup: (Long) -> Unit,
    onRemoveFromGroup: () -> Unit,
    onCreateGroup: (String, String?) -> Unit
) {
    var showCreateField by remember { mutableStateOf(false) }
    val newGroupNameState = rememberTextFieldState()
    val newGroupName = newGroupNameState.text.toString()

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimensions.Padding.content)
                .padding(bottom = Dimensions.Padding.content)
        ) {
            Text(
                text = stringResource(R.string.txn_detail_group_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = Spacing.md)
            )

            if (currentGroup != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = Spacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.txn_detail_group_current, currentGroup.name),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(onClick = {
                        onRemoveFromGroup()
                        onDismiss()
                    }, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.txn_detail_group_remove), color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            val otherGroups = availableGroups.filter { it.id != currentGroup?.id }
            if (otherGroups.isNotEmpty()) {
                Text(
                    text = if (currentGroup != null) stringResource(R.string.txn_detail_group_move_to) else stringResource(R.string.txn_detail_menu_add_to_group),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = Spacing.sm)
                )
                GroupedList(
                    modifier = Modifier
                        .heightIn(max = Dimensions.Component.dialogListMaxHeight)
                        .verticalScroll(rememberScrollState())
                ) {
                    otherGroups.forEachIndexed { index, group ->
                        GroupedRow(
                            position = ListItemPosition.from(index, otherGroups.size),
                            onClick = { onAddToGroup(group.id) }
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.FolderOpen,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(Dimensions.Icon.medium)
                            )
                            RowLabels(title = group.name)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(Spacing.sm))
            }

            if (showCreateField) {
                OutlinedTextField(
                    shape = RoundedField.shape,
                    state = newGroupNameState,
                    label = { Text(stringResource(R.string.txn_detail_group_name)) },
                    modifier = Modifier.fillMaxWidth(),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                if (newGroupName.isNotBlank()) {
                                    onCreateGroup(newGroupName.trim(), null)
                                }
                            },
                            enabled = newGroupName.isNotBlank(),
                            shapes = IconButtonDefaults.shapes()
                        ) {
                            Icon(Icons.Default.Check, contentDescription = stringResource(R.string.txn_detail_group_create))
                        }
                    }
                )
            } else {
                TextButton(
                    onClick = { showCreateField = true },
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.small)
                    )
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.txn_detail_group_create_new))
                }
            }
        }
    }
}
