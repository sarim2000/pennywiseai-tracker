package com.pennywiseai.tracker.presentation.transactions.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.theme.Spacing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReceiptOptionsSheet(
    hasReceipt: Boolean,
    onViewReceipt: () -> Unit,
    onTakePhoto: () -> Unit,
    onChooseFromGallery: () -> Unit,
    onChoosePdf: () -> Unit = {},
    onScanReceipt: (() -> Unit)? = null,
    onRemoveReceipt: () -> Unit,
    onDismiss: () -> Unit
) {
    @Suppress("DEPRECATION")
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md)
                .padding(bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Text(
                text = stringResource(R.string.txn_detail_receipt),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = Spacing.sm)
            )

            @Suppress("DEPRECATION")
            if (hasReceipt) {
                ListItem(
                    headlineContent = { Text("View Full Screen") },
                    leadingContent = { Icon(Icons.Default.Visibility, contentDescription = null) },
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                        onDismiss()
                        onViewReceipt()
                    }
                )
            }

            @Suppress("DEPRECATION")
            ListItem(
                headlineContent = { Text(if (hasReceipt) "Replace via Camera" else "Take Photo (Camera)") },
                leadingContent = { Icon(Icons.Default.CameraAlt, contentDescription = null) },
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                    onDismiss()
                    onTakePhoto()
                }
            )

            @Suppress("DEPRECATION")
            ListItem(
                headlineContent = { Text(if (hasReceipt) "Replace from Gallery" else "Choose from Gallery") },
                leadingContent = { Icon(Icons.Default.PhotoLibrary, contentDescription = null) },
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                    onDismiss()
                    onChooseFromGallery()
                }
            )

            @Suppress("DEPRECATION")
            ListItem(
                headlineContent = { Text(stringResource(R.string.add_receipt_pdf)) },
                leadingContent = { Icon(Icons.Default.PictureAsPdf, contentDescription = null) },
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                    onDismiss()
                    onChoosePdf()
                }
            )

            if (onScanReceipt != null) {
                @Suppress("DEPRECATION")
                ListItem(
                    headlineContent = { Text(stringResource(R.string.add_receipt_scan)) },
                    leadingContent = { Icon(Icons.Default.DocumentScanner, contentDescription = null) },
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                        onDismiss()
                        onScanReceipt()
                    }
                )
            }

            @Suppress("DEPRECATION")
            if (hasReceipt) {
                ListItem(
                    headlineContent = {
                        Text(
                            "Remove Receipt",
                            color = MaterialTheme.colorScheme.error
                        )
                    },
                    leadingContent = {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                    },
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                        onDismiss()
                        onRemoveReceipt()
                    }
                )
            }
        }
    }
}
