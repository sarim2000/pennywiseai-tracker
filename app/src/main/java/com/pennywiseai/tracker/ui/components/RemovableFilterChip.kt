package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.theme.Dimensions

@Composable
internal fun RemovableFilterChip(
    label: String,
    icon: ImageVector,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    val removeLabel = stringResource(R.string.txn_list_remove_filter, label)
    InputChip(
        selected = true,
        onClick = onRemove,
        label = {
            Text(label, modifier = Modifier.clearAndSetSemantics { contentDescription = removeLabel })
        },
        leadingIcon = {
            Icon(icon, contentDescription = null, modifier = Modifier.size(InputChipDefaults.IconSize))
        },
        trailingIcon = {
            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(InputChipDefaults.IconSize))
        },
        shapes = InputChipDefaults.shapes(
            shape = MaterialTheme.shapes.medium,
            selectedShape = MaterialTheme.shapes.medium
        ),
        colors = InputChipDefaults.inputChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
            selectedTrailingIconColor = MaterialTheme.colorScheme.onSecondaryContainer
        ),
        modifier = modifier
            .sizeIn(
                minWidth = Dimensions.Component.minTouchTarget,
                minHeight = Dimensions.Component.minTouchTarget
            )
            .semantics { role = Role.Button }
    )
}
