package com.pennywiseai.tracker.presentation.unrecognized

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.UnrecognizedSmsEntity
import com.pennywiseai.tracker.data.manager.EmailChannelTag
import com.pennywiseai.tracker.email.model.EmailScanPeriodConfig
import com.pennywiseai.tracker.email.model.EmailSenderFormatter
import com.pennywiseai.tracker.navigation.AddTransaction
import com.pennywiseai.tracker.receiver.BankNotificationConfig
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.PennyWiseEmptyState
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.components.skeleton.TransactionItemSkeleton
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.ui.effects.rememberOverscrollFlingBehavior
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.worker.OptimizedSmsReaderWorker
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UnrecognizedSmsScreen(
    modifier: Modifier = Modifier,
    onNavigateBack: () -> Unit,
    onAddSuggestion: (AddTransaction) -> Unit,
    onOpenEmailSync: () -> Unit = {},
    viewModel: UnrecognizedSmsViewModel = hiltViewModel()
) {
    val unrecognizedMessages by viewModel.unrecognizedMessages.collectAsStateWithLifecycle()
    val suggestions by viewModel.suggestions.collectAsStateWithLifecycle()
    val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
    val isEmailConnected by viewModel.isEmailConnected.collectAsStateWithLifecycle()
    val isEmailScanning by viewModel.isEmailScanning.collectAsStateWithLifecycle()
    val emailScanWorkInfo by viewModel.emailScanWorkInfo.collectAsStateWithLifecycle()
    val emailScanPeriod by viewModel.emailScanPeriod.collectAsStateWithLifecycle()
    val formatChanged by viewModel.formatChanged.collectAsStateWithLifecycle()
    val taughtTemplates by viewModel.taughtTemplates.collectAsStateWithLifecycle()
    val taughtSenders by viewModel.taughtSenders.collectAsStateWithLifecycle()
    val autoAddOffers by viewModel.autoAddOffers.collectAsStateWithLifecycle()
    val teach by viewModel.teach.collectAsStateWithLifecycle()
    val inboxPicker by viewModel.inboxPicker.collectAsStateWithLifecycle()
    var showTaughtTemplates by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        viewModel.notices.collect { snackbarHostState.showSnackbar(context.getString(it)) }
    }
    LaunchedEffect(Unit) {
        viewModel.textNotices.collect { snackbarHostState.showSnackbar(it) }
    }
    var selectedMessage by remember { mutableStateOf<UnrecognizedSmsEntity?>(null) }
    var showDeleteConfirmation by remember { mutableStateOf(false) }

    val scrollBehaviorSmall = TopAppBarDefaults.pinnedScrollBehavior()
    val scrollBehaviorLarge = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val hazeState = remember { HazeState() }
    val lazyListState = rememberLazyListState()

    // Staggered entrance animation state — only animates on first composition
    var hasAnimated by rememberSaveable { mutableStateOf(false) }
    val density = LocalDensity.current
    val slideOffsetPx = with(density) { 30.dp.roundToPx() }

    LaunchedEffect(Unit) {
        if (!hasAnimated) {
            delay(600)
            hasAnimated = true
        }
    }

    Scaffold(
        modifier = modifier.nestedScroll(scrollBehaviorLarge.nestedScrollConnection),
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            CustomTitleTopAppBar(
                scrollBehaviorSmall = scrollBehaviorSmall,
                scrollBehaviorLarge = scrollBehaviorLarge,
                title = stringResource(R.string.unrecognized_title),
                hasBackButton = true,
                navigationContent = {
                    IconButton(onClick = onNavigateBack, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.unrecognized_back))
                    }
                },
                hazeState = hazeState
            )
        }
    ) { paddingValues ->
        LazyColumn(
            state = lazyListState,
            modifier = Modifier
                .fillMaxSize()
                .overScrollVertical()
                .hazeSource(hazeState)
                .background(MaterialTheme.colorScheme.background),
            contentPadding = PaddingValues(
                start = Dimensions.Padding.content,
                end = Dimensions.Padding.content,
                top = Dimensions.Padding.content + paddingValues.calculateTopPadding(),
                bottom = paddingValues.calculateBottomPadding()
            ),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
            flingBehavior = rememberOverscrollFlingBehavior { lazyListState }
        ) {
            // Header card with info (0ms delay)
            item {
                val visible = remember { mutableStateOf(hasAnimated) }
                LaunchedEffect(Unit) {
                    if (!hasAnimated) { delay(0); visible.value = true }
                }
                AnimatedVisibility(
                    visible = visible.value,
                    enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) + slideInVertically(
                        initialOffsetY = { slideOffsetPx },
                        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec()
                    )
                ) {
                    PennyWiseCardV2(
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                            ) {
                                Icon(
                                    Icons.Default.Info,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = stringResource(R.string.unrecognized_header_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f)
                                )
                                if (unrecognizedMessages.isNotEmpty()) {
                                    Badge(containerColor = MaterialTheme.colorScheme.primary) {
                                        Text(
                                            pluralStringResource(
                                                R.plurals.unrecognized_new_count,
                                                unrecognizedMessages.size,
                                                unrecognizedMessages.size
                                            )
                                        )
                                    }
                                }
                            }

                            Text(
                                text = stringResource(R.string.unrecognized_header_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            if (viewModel.canReadInbox || taughtTemplates.isNotEmpty()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                                ) {
                                    if (viewModel.canReadInbox) {
                                        TextButton(onClick = viewModel::openInboxPicker, shapes = ButtonDefaults.shapes()) {
                                            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                                            Spacer(modifier = Modifier.width(Spacing.xs))
                                            Text(stringResource(R.string.teach_find_message))
                                        }
                                    }
                                    if (taughtTemplates.isNotEmpty()) {
                                        TextButton(onClick = { showTaughtTemplates = true }, shapes = ButtonDefaults.shapes()) {
                                            Text(stringResource(R.string.teach_taught_count, taughtTemplates.size))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            items(autoAddOffers, key = { "auto_add_${it.key}" }) { sender ->
                PennyWiseCardV2(modifier = Modifier.fillMaxWidth().animateItem()) {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Text(
                            text = stringResource(R.string.teach_auto_add_offer, sender.name),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.teach_auto_add_offer_support),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                            Button(onClick = { viewModel.setAutoAdd(sender, true) }, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(R.string.teach_auto_add_turn_on))
                            }
                            TextButton(onClick = { viewModel.dismissAutoAddOffer(sender) }, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(R.string.teach_auto_add_not_now))
                            }
                        }
                    }
                }
            }

            // Broad scan-all-emails action before the first SMS/Email card
            item(key = "scan_all_emails_card") {
                ScanAllEmailsCard(
                    isEmailConnected = isEmailConnected,
                    isScanning = isEmailScanning,
                    processed = emailScanWorkInfo?.progress?.getInt(OptimizedSmsReaderWorker.PROGRESS_PROCESSED, 0) ?: 0,
                    total = emailScanWorkInfo?.progress?.getInt(OptimizedSmsReaderWorker.PROGRESS_TOTAL, 0) ?: 0,
                    periodLabel = formatEmailScanPeriod(emailScanPeriod),
                    onScanAll = viewModel::scanAllEmails,
                    onSetupEmail = onOpenEmailSync
                )
            }

            // Loading State — skeleton items
            if (isLoading) {
                items(4) {
                    UnrecognizedSmsItemSkeleton()
                }
            } else if (unrecognizedMessages.isEmpty()) {
                // Empty State
                item {
                    PennyWiseEmptyState(
                        icon = Icons.Outlined.MarkEmailRead,
                        headline = stringResource(R.string.unrecognized_empty_title),
                        description = stringResource(R.string.unrecognized_empty_body)
                    )
                }
            } else {
                // Message items with staggered animation (50ms per item, starting at 50ms)
                itemsIndexed(
                    items = unrecognizedMessages,
                    key = { _, message -> message.id }
                ) { index, message ->
                    val visible = remember { mutableStateOf(hasAnimated) }
                    LaunchedEffect(Unit) {
                        if (!hasAnimated) { delay((index + 1) * 50L); visible.value = true }
                    }
                    AnimatedVisibility(
                        visible = visible.value,
                        enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) + slideInVertically(
                            initialOffsetY = { slideOffsetPx },
                            animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec()
                        )
                    ) {
                        UnrecognizedSmsItem(
                            message = message,
                            suggestion = suggestions[message.id]?.transaction,
                            onAddSuggestion = {
                                suggestions[message.id]?.let {
                                    if (it.taught) viewModel.addTaught(message) else onAddSuggestion(it.draft())
                                }
                            },
                            formatChanged = message.id in formatChanged,
                            onTeach = { viewModel.teachWaiting(message) },
                            onDelete = {
                                selectedMessage = message
                                showDeleteConfirmation = true
                            }
                        )
                    }
                }
            }
        }
    }

    teach?.let { state ->
        TeachMessageSheet(
            state = state,
            onTap = viewModel::onTeachTap,
            onSelectField = viewModel::onTeachField,
            onSelectType = viewModel::onTeachType,
            onSelectCurrency = viewModel::onTeachCurrency,
            onSelectFormat = viewModel::onTeachFormat,
            onMerchantTyped = viewModel::onTeachMerchantTyped,
            onSave = viewModel::saveTeach,
            onDismiss = viewModel::dismissTeach
        )
    }

    inboxPicker?.let { picker ->
        InboxPickerSheet(
            messages = picker.messages,
            onPick = viewModel::teachFromInbox,
            onDismiss = viewModel::closeInboxPicker
        )
    }

    if (showTaughtTemplates && taughtTemplates.isNotEmpty()) {
        TaughtTemplatesSheet(
            templates = taughtTemplates,
            senders = taughtSenders,
            onAutoAdd = viewModel::setAutoAdd,
            onDelete = viewModel::deleteTemplate,
            onDismiss = { showTaughtTemplates = false }
        )
    }

    // Delete confirmation dialog
    if (showDeleteConfirmation && selectedMessage != null) {
        AlertDialog(
            onDismissRequest = {
                showDeleteConfirmation = false
                selectedMessage = null
            },
            title = { Text(stringResource(R.string.unrecognized_delete_title)) },
            text = {
                Text(stringResource(R.string.unrecognized_delete_body))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        selectedMessage?.let { viewModel.deleteMessage(it) }
                        showDeleteConfirmation = false
                        selectedMessage = null
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.unrecognized_delete))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirmation = false
                        selectedMessage = null
                    },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.unrecognized_cancel))
                }
            }
        )
    }
}

@Composable
private fun ScanAllEmailsCard(
    isEmailConnected: Boolean,
    isScanning: Boolean,
    processed: Int,
    total: Int,
    periodLabel: String,
    onScanAll: () -> Unit,
    onSetupEmail: () -> Unit
) {
    PennyWiseCardV2(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Icon(
                    imageVector = Icons.Default.Email,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = stringResource(R.string.unrecognized_scan_all_emails_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Text(
                text = if (isEmailConnected) {
                    stringResource(R.string.unrecognized_scan_all_emails_body, periodLabel)
                } else {
                    stringResource(R.string.unrecognized_scan_all_emails_not_connected)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (isScanning) {
                if (total > 0) {
                    LinearProgressIndicator(
                        progress = { (processed.toFloat() / total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = stringResource(R.string.unrecognized_scan_all_emails_progress, processed, total),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        text = stringResource(R.string.unrecognized_scan_all_emails_starting),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                if (isEmailConnected) {
                    FilledTonalButton(
                        onClick = onScanAll,
                        enabled = !isScanning,
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            modifier = Modifier.size(Dimensions.Icon.small)
                        )
                        Spacer(modifier = Modifier.width(Spacing.xs))
                        Text(stringResource(R.string.unrecognized_scan_all_emails_button))
                    }
                } else {
                    OutlinedButton(
                        onClick = onSetupEmail,
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.unrecognized_scan_all_emails_setup))
                    }
                }
            }
        }
    }
}

@Composable
private fun formatEmailScanPeriod(config: EmailScanPeriodConfig): String = when {
    config.allTime -> stringResource(R.string.settings_sms_scan_all_time)
    config.useCustomDate && config.customDateMillis != null -> {
        val date = java.time.Instant.ofEpochMilli(config.customDateMillis)
            .atZone(java.time.ZoneId.systemDefault())
            .toLocalDate()
        stringResource(R.string.settings_sms_scan_subtitle_from_date, date.format(AppDates.dateFormatter()))
    }
    config.useCustomDate -> stringResource(R.string.settings_sms_scan_subtitle_custom)
    else -> pluralStringResource(R.plurals.settings_sms_scan_subtitle_months, config.scanMonths, config.scanMonths)
}

@Composable
private fun UnrecognizedSmsItem(
    message: UnrecognizedSmsEntity,
    suggestion: ParsedTransaction?,
    onAddSuggestion: (ParsedTransaction) -> Unit,
    formatChanged: Boolean,
    onTeach: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    PennyWiseCardV2(
        modifier = modifier.fillMaxWidth()
    ) {
        val context = LocalContext.current
        val isEmail = EmailChannelTag.isEmailSender(message.sender)
        val parsedEmail = remember(message.sender, isEmail) {
            if (isEmail) EmailSenderFormatter.parse(message.sender) else null
        }
        val smsDisplayName = remember(message.sender, isEmail) {
            if (!isEmail) BankNotificationConfig.displayName(context, message.sender) else ""
        }
        val emailTitle = remember(parsedEmail) {
            if (parsedEmail == null) ""
            else parsedEmail.displayName.ifBlank { parsedEmail.emailAddress.ifBlank { EmailChannelTag.decodeSender(message.sender) } }
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            // Header with sender (or Email Name + Email ID) and date
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isEmail) emailTitle else smsDisplayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (isEmail) {
                        val emailAddress = parsedEmail?.emailAddress.orEmpty()
                        if (emailAddress.isNotBlank()) {
                            Text(
                                text = emailAddress,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Text(
                        text = message.receivedAt.format(
                            AppDates.dateTimeFormatter()
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (isEmail) {
                    Badge(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    ) {
                        Text(
                            stringResource(R.string.unrecognized_email_badge),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }

            // Message content (truncated)
            Text(
                text = CurrencyFormatter.maskAmountsIn(message.smsBody),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface
            )

            suggestion?.let { tx ->
                SuggestionLine(tx, onAdd = { onAddSuggestion(tx) })
            }

            if (formatChanged) {
                Text(
                    text = stringResource(R.string.teach_format_changed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            // Action buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDelete, shapes = IconButtonDefaults.shapes()) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = stringResource(R.string.unrecognized_delete),
                        modifier = Modifier.size(Dimensions.Icon.inline)
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                FilledTonalButton(onClick = onTeach, shapes = ButtonDefaults.shapes()) {
                    Icon(
                        Icons.Default.School,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.small)
                    )
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.teach_action))
                }
            }
        }
    }
}

/** "Looks like: ₹500.00 debit · Test Store · ••1234" with an Add action (#994). */
@Composable
private fun SuggestionLine(tx: ParsedTransaction, onAdd: () -> Unit) {
    val amount = CurrencyFormatter.formatCurrency(tx.amount, tx.currency)
    val parts = listOfNotNull(
        if (tx.type == TransactionType.INCOME) stringResource(R.string.unrecognized_suggestion_credit, amount)
        else stringResource(R.string.unrecognized_suggestion_debit, amount),
        tx.merchant,
        tx.accountLast4?.let { "••$it" }
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.unrecognized_suggestion, parts.joinToString(" · ")),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onAdd, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.unrecognized_suggestion_add))
        }
    }
}

@Composable
private fun UnrecognizedSmsItemSkeleton(
    modifier: Modifier = Modifier
) {
    TransactionItemSkeleton(modifier = modifier)
}
