package com.pennywiseai.tracker.presentation.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.theme.Spacing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutomationGuideScreen(
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.settings_back)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg)
        ) {
            item {
                Text(
                    text = stringResource(R.string.settings_automation_guide_title),
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }

            // ── Section 1: Overview ──
            item {
                GuideCard(
                    title = "How External Automation Works",
                    icon = Icons.Default.Info,
                    tint = MaterialTheme.colorScheme.primary
                ) {
                    Text(
                        text = "You can automatically log, update, or remove transactions in ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} from other Android apps like MacroDroid, Automate, or directly from a terminal/ADB script without opening the app.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(Spacing.sm))
                    Text(
                        text = "${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} listens for background Broadcast Intents. Even if the app is force-stopped or not running in the background, Android will deliver the intent and record your data instantly.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(Spacing.sm))
                    OutlinedButton(
                        onClick = {
                            context.startActivity(
                                android.content.Intent(
                                    android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse(com.pennywiseai.tracker.core.Constants.Links.AUTOMATION_GUIDE_DOC_URL)
                                )
                            )
                        }
                    ) {
                        Text("Read full Automation Guide on GitHub")
                    }
                }
            }

            // ── Section 2: Component & Action Target ──
            item {
                GuideCard(
                    title = "Target Component & Security",
                    icon = Icons.Default.Tune,
                    tint = MaterialTheme.colorScheme.secondary
                ) {
                    Text(
                        text = "When setting up your automation app, choose 'Send Intent' or 'Send Broadcast Intent' with these settings:",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(Spacing.sm))
                    CodeSnippetBox(
                        label = "Package / Receiver Component",
                        snippet = "dev.autocent/com.pennywiseai.tracker.receiver.AutomationBroadcastReceiver",
                        context = context
                    )
                    Spacer(modifier = Modifier.height(Spacing.xs))
                    Text(
                        text = "Note: If using the debug APK, the package name is 'dev.autocent.debug'.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(Spacing.sm))
                    CodeSnippetBox(
                        label = "Secret Key Extra (Optional)",
                        snippet = "--es secret \"your_secret_key\"",
                        context = context
                    )
                    Text(
                        text = "If you configured a Secret Key in Settings > External Automation, you must include it under the 'secret' (or 'key') extra in every broadcast.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // ── Section 3: Supported Tasks ──
            item {
                Text(
                    text = "Supported Intent Actions",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            // Action 1: CREATE
            item {
                ActionDetailsCard(
                    actionName = "CREATE Transaction",
                    actionIntent = "com.pennywiseai.tracker.automation.action.CREATE",
                    context = context,
                    requiredParams = listOf(
                        "amount" to "Decimal value (e.g. 150.0)",
                        "merchant" to "Merchant / Payee name (defaults to 'Transfer' for transfers)",
                        "category" to "Must pre-exist in ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} (defaults to 'Others' for transfers)"
                    ),
                    optionalParams = listOf(
                        "type" to "EXPENSE (default), INCOME, TRANSFER, INVESTMENT, CREDIT",
                        "bank" to "Bank / Source name (e.g. 'XYZ Bank' or 'Cash')",
                        "account" to "Account last 4 (e.g. '1234' or auto-resolved if bank has 1 account)",
                        "to_bank" to "Destination bank name (Required for TRANSFER)",
                        "to_account" to "Destination account last 4 (auto-resolves 'CASH' if to_bank is 'Cash')",
                        "tags" to "Comma-separated tag names (e.g. 'NEEDS, TRIP'). Must exist in app.",
                        "date" to "Date & time (ISO format or 'now')",
                        "notes" to "Transaction description / memo",
                        "reference" to "UPI Ref number or transaction ID",
                        "latitude" / "longitude" to "Coordinates to attach location (e.g. 12.9716, 77.5946)"
                    )
                )
            }

            // Action 2: EDIT
            item {
                ActionDetailsCard(
                    actionName = "EDIT Transaction",
                    actionIntent = "com.pennywiseai.tracker.automation.action.EDIT",
                    context = context,
                    requiredParams = listOf(
                        "Filter criteria" to "At least one search filter: filter_id, filter_merchant, filter_amount, filter_category, filter_type, filter_date_from, filter_date_to, filter_bank, filter_account, filter_tag, filter_reference"
                    ),
                    optionalParams = listOf(
                        "new_amount" to "Updated amount (must be positive)",
                        "new_merchant" to "Updated merchant name",
                        "new_category" to "Updated category (must be compatible with transaction type)",
                        "new_type" to "Updated transaction type (e.g. EXPENSE, INCOME)",
                        "new_notes" to "Updated description",
                        "new_tags" to "Replaces all tags with comma-separated list",
                        "add_tags" to "Adds comma-separated tags to existing tags",
                        "remove_tags" to "Removes comma-separated tags from existing tags",
                        "new_latitude" / "new_longitude" to "Updates location for manual transactions",
                        "remove_location" to "Set true to remove location from manual transactions"
                    )
                )
            }

            // Action 3: DELETE
            item {
                ActionDetailsCard(
                    actionName = "DELETE Transaction",
                    actionIntent = "com.pennywiseai.tracker.automation.action.DELETE",
                    context = context,
                    requiredParams = listOf(
                        "Filter criteria" to "At least one search filter: filter_id, filter_merchant, filter_amount, filter_category, filter_type, filter_date_from, filter_date_to, filter_bank, filter_account, filter_tag, filter_reference"
                    ),
                    optionalParams = listOf(
                        "All matches" to "Every transaction matching all provided filters will be moved to Bin."
                    )
                )
            }

            // ── Section 4: Practical Examples ──
            item {
                Text(
                    text = "Ready-to-Use Examples",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            item {
                ExampleCard(
                    title = "1. Expense with Tags & Location (Termux / ADB)",
                    snippet = "am broadcast -n dev.autocent/com.pennywiseai.tracker.receiver.AutomationBroadcastReceiver \\\n" +
                            "  -a com.pennywiseai.tracker.automation.action.CREATE \\\n" +
                            "  --ed amount 140.0 \\\n" +
                            "  --es merchant \"Blue Tokai Coffee\" \\\n" +
                            "  --es category \"Food & Dining\" \\\n" +
                            "  --es tags \"NEEDS\" \\\n" +
                            "  --es bank \"HDFC Bank\" \\\n" +
                            "  --ed lat 12.9716 \\\n" +
                            "  --ed lng 77.5946",
                    context = context
                )
            }

            item {
                ExampleCard(
                    title = "2. Bank to Cash Transfer (ATM Withdrawal)",
                    snippet = "am broadcast -n dev.autocent/com.pennywiseai.tracker.receiver.AutomationBroadcastReceiver \\\n" +
                            "  -a com.pennywiseai.tracker.automation.action.CREATE \\\n" +
                            "  --es type \"TRANSFER\" \\\n" +
                            "  --ed amount 2000.0 \\\n" +
                            "  --es from_bank \"HDFC Bank\" \\\n" +
                            "  --es to_bank \"Cash\"",
                    context = context
                )
            }

            item {
                ExampleCard(
                    title = "3. Edit Recent Transaction Description",
                    snippet = "am broadcast -n dev.autocent/com.pennywiseai.tracker.receiver.AutomationBroadcastReceiver \\\n" +
                            "  -a com.pennywiseai.tracker.automation.action.EDIT \\\n" +
                            "  --es filter_merchant \"Blue Tokai\" \\\n" +
                            "  --es new_notes \"Client project meeting coffee\"",
                    context = context
                )
            }

            item {
                ExampleCard(
                    title = "4. Delete Cancelled Order by Merchant & Amount",
                    snippet = "am broadcast -n dev.autocent/com.pennywiseai.tracker.receiver.AutomationBroadcastReceiver \\\n" +
                            "  -a com.pennywiseai.tracker.automation.action.DELETE \\\n" +
                            "  --es filter_merchant \"Swiggy\" \\\n" +
                            "  --ed filter_amount 350.0",
                    context = context
                )
            }

            item {
                Spacer(modifier = Modifier.height(Spacing.xl))
            }
        }
    }
}

@Composable
private fun GuideCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Icon(imageVector = icon, contentDescription = null, tint = tint)
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.height(Spacing.xs))
            content()
        }
    }
}

@Composable
private fun ActionDetailsCard(
    actionName: String,
    actionIntent: String,
    context: Context,
    requiredParams: List<Pair<String, String>>,
    optionalParams: List<Pair<String, String>>
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Text(
                text = actionName,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            CodeSnippetBox(
                label = "Intent Action",
                snippet = actionIntent,
                context = context
            )
            Spacer(modifier = Modifier.height(Spacing.xs))

            Text(
                text = "Required Fields:",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
            requiredParams.forEach { (key, desc) ->
                Row(modifier = Modifier.padding(start = Spacing.xs)) {
                    Text("• ", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text("$key: ", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                    Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            Spacer(modifier = Modifier.height(Spacing.xs))
            Text(
                text = "Optional Extras:",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
            optionalParams.forEach { (key, desc) ->
                Row(modifier = Modifier.padding(start = Spacing.xs)) {
                    Text("• ", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("$key: ", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodySmall)
                    Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun ExampleCard(
    title: String,
    snippet: String,
    context: Context
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(Spacing.xs))
            CodeSnippetBox(
                label = "Shell / Automation Command",
                snippet = snippet,
                context = context
            )
        }
    }
}

@Composable
private fun CodeSnippetBox(
    label: String,
    snippet: String,
    context: Context
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(Spacing.sm)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            IconButton(
                onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Automation Snippet", snippet))
                    Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.size(24.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = "Copy",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(Spacing.xxs))
        Text(
            text = snippet,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 16.sp
            ),
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
private operator fun String.div(s: String): String = "$this / $s"
