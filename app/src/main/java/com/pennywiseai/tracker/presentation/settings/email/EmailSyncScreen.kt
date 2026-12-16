package com.pennywiseai.tracker.presentation.settings.email

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.parser.core.email.EmailParserRegistry
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.email.model.ConnectionMode
import com.pennywiseai.tracker.email.model.EmailSyncStrategy
import com.pennywiseai.tracker.email.model.ImapConfigSnapshot
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.components.SmsParsingProgressDialog
import com.pennywiseai.tracker.presentation.settings.SettingsChoice
import com.pennywiseai.tracker.presentation.settings.SettingsChoiceSheet
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AppDates
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private const val EMAIL_BRIDGE_SETUP_DOCS_URL =
    "https://github.com/paresh996/pennywiseai-tracker/blob/main/docs/email-bridge-setup.md"
private const val NTFY_SETUP_DOCS_URL =
    "https://github.com/paresh996/pennywiseai-tracker/blob/main/docs/email-ntfy-setup.md"

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun EmailSyncScreen(
    onNavigateBack: () -> Unit,
    viewModel: EmailSyncViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val syncWorkInfo by viewModel.syncWorkInfo.collectAsStateWithLifecycle()
    val isSyncProgressVisible by viewModel.isSyncProgressVisible.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val runWithNotificationPermission = com.pennywiseai.tracker.ui.components.rememberNotificationPermissionThenRun()

    LaunchedEffect(Unit) {
        viewModel.toastMessages.collect { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    var forceResync by rememberSaveable { mutableStateOf(false) }

    var selectedTab by rememberSaveable {
        mutableStateOf(
            if (state.connection.mode == ConnectionMode.IMAP_APP_PASSWORD && !state.connection.isOAuthConnected) {
                ConnectionMode.IMAP_APP_PASSWORD
            } else {
                ConnectionMode.GOOGLE_OAUTH
            }
        )
    }

    var oauthClientIdInput by rememberSaveable(state.customOAuthClientId, state.defaultOAuthClientId) {
        mutableStateOf(state.customOAuthClientId ?: state.defaultOAuthClientId)
    }
    var showAdvancedOAuth by rememberSaveable { mutableStateOf(false) }

    var imapEmail by rememberSaveable(state.imapConfig.email) { mutableStateOf(state.imapConfig.email) }
    var imapPassword by remember { mutableStateOf("") }
    var imapHost by rememberSaveable(state.imapConfig.host) { mutableStateOf(state.imapConfig.host) }
    var imapPort by rememberSaveable(state.imapConfig.port) { mutableStateOf(state.imapConfig.port.toString()) }
    var showAdvancedImap by rememberSaveable { mutableStateOf(false) }

    var bridgeUrl by rememberSaveable(state.bridgeConfig.baseUrl) { mutableStateOf(state.bridgeConfig.baseUrl) }
    var bridgeToken by remember { mutableStateOf("") }

    var ntfyTopic by rememberSaveable(state.ntfyConfig.topic) { mutableStateOf(state.ntfyConfig.topic) }
    var ntfySecret by remember { mutableStateOf("") }

    var showEmailScanSheet by remember { mutableStateOf(false) }
    var showEmailScanDatePicker by remember { mutableStateOf(false) }
    var customDatePicked by remember { mutableStateOf(false) }

    fun openDocsUrl(url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    PennyWiseScaffold(
        title = "",
        navigationIcon = {
            IconButton(onClick = onNavigateBack, shapes = IconButtonDefaults.shapes()) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.email_sync_back))
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .padding(horizontal = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
            contentPadding = PaddingValues(vertical = Spacing.md)
        ) {
            item {
                Text(
                    text = stringResource(R.string.email_sync_screen_title),
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Spacer(Modifier.height(Spacing.xs))
                Text(
                    text = stringResource(R.string.email_sync_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            item {
                val supportedBanks = remember { EmailParserRegistry.getSupportedBankInfos() }
                var showSupportedBanks by rememberSaveable { mutableStateOf(false) }
                Card(
                    onClick = { showSupportedBanks = !showSupportedBanks },
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                            Text(
                                text = stringResource(R.string.email_sync_supported_banks_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = if (showSupportedBanks) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        AnimatedVisibility(visible = showSupportedBanks) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = Spacing.xs),
                                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                            ) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                                )
                                supportedBanks.forEachIndexed { index, bank ->
                                    Text(
                                        text = "${index + 1}. ${bank.bankName}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(vertical = Spacing.xxs)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            state.statusMessage?.let { msg ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = if (state.isStatusError) {
                                MaterialTheme.colorScheme.errorContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            }
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(Spacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (state.isStatusError) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                },
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = viewModel::clearMessage) {
                                Text("Dismiss")
                            }
                        }
                    }
                }
            }

            // Section 1: Account & Authentication (OAuth 2.0 and IMAP can both be enabled simultaneously)
            item {
                val oauthConnected = state.connection.isOAuthConnected
                val imapConnected = state.connection.isImapConnected ||
                    (state.imapConfig.hasPassword && state.imapConfig.email.isNotBlank())
                Text(
                    text = stringResource(R.string.email_sync_section_account),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(Spacing.xs))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    FilterChip(
                        selected = selectedTab == ConnectionMode.GOOGLE_OAUTH,
                        onClick = { selectedTab = ConnectionMode.GOOGLE_OAUTH },
                        label = { Text("Google OAuth 2.0") },
                        leadingIcon = { Icon(Icons.Default.Cloud, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        trailingIcon = if (oauthConnected) {
                            { Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary) }
                        } else null
                    )
                    FilterChip(
                        selected = selectedTab == ConnectionMode.IMAP_APP_PASSWORD,
                        onClick = { selectedTab = ConnectionMode.IMAP_APP_PASSWORD },
                        label = { Text("IMAP + App Password") },
                        leadingIcon = { Icon(Icons.Default.Email, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        trailingIcon = if (imapConnected) {
                            { Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary) }
                        } else null
                    )
                }
            }

            item {
                if (selectedTab == ConnectionMode.GOOGLE_OAUTH) {
                    GoogleOAuthCard(
                        state = state,
                        clientIdInput = oauthClientIdInput,
                        onClientIdChange = { oauthClientIdInput = it },
                        showAdvanced = showAdvancedOAuth,
                        onToggleAdvanced = { showAdvancedOAuth = !showAdvancedOAuth },
                        onConnect = {
                            viewModel.connectGoogleOAuth(context, oauthClientIdInput.ifBlank { null })
                        },
                        onDisconnect = viewModel::disconnectGoogleOAuth
                    )
                } else {
                    ImapCredentialsCard(
                        state = state,
                        email = imapEmail,
                        onEmailChange = { imapEmail = it },
                        password = imapPassword,
                        onPasswordChange = { imapPassword = it },
                        host = imapHost,
                        onHostChange = { imapHost = it },
                        port = imapPort,
                        onPortChange = { imapPort = it },
                        showAdvanced = showAdvancedImap,
                        onToggleAdvanced = { showAdvancedImap = !showAdvancedImap },
                        onSave = {
                            viewModel.connectImap(imapEmail, imapPassword, imapHost, imapPort) {
                                imapPassword = ""
                            }
                        },
                        onDisconnect = viewModel::disconnectImap
                    )
                }
            }

            // Section 2: Email Scan Period (matches SMS Scan Period)
            item {
                val period = state.emailScanPeriod
                val subtitle = when {
                    period.allTime -> stringResource(R.string.email_sync_scan_subtitle_all_time)
                    period.useCustomDate -> {
                        val formattedDate = period.customDateMillis?.let { formatEmailScanCustomDate(it) }
                        if (formattedDate != null) {
                            stringResource(R.string.email_sync_scan_subtitle_from_date, formattedDate)
                        } else {
                            stringResource(R.string.email_sync_scan_subtitle_custom)
                        }
                    }
                    else -> pluralStringResource(R.plurals.email_sync_scan_subtitle_months, period.scanMonths, period.scanMonths)
                }
                val badge = when {
                    period.allTime -> stringResource(R.string.settings_sms_scan_all_time)
                    period.useCustomDate -> period.customDateMillis?.let { formatEmailScanCustomDateShort(it) }
                        ?: stringResource(R.string.settings_sms_scan_custom_short)
                    else -> pluralStringResource(R.plurals.settings_sms_scan_months_short, period.scanMonths, period.scanMonths)
                }
                Card(
                    onClick = { showEmailScanSheet = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(Spacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.md)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CalendarMonth,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.email_sync_scan_period_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // Section 3: Sync & Real-Time Delivery Strategies
            item {
                Text(
                    text = stringResource(R.string.email_sync_section_delivery),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }

            item {
                StrategyOptionCard(
                    title = stringResource(R.string.email_sync_strategy_polling_title),
                    pros = stringResource(R.string.email_sync_strategy_polling_pros),
                    cons = stringResource(R.string.email_sync_strategy_polling_cons),
                    selected = state.syncStrategy == EmailSyncStrategy.DIRECT_POLLING,
                    enabled = true,
                    infoUrl = null,
                    onOpenInfo = {},
                    onSelect = { viewModel.selectSyncStrategy(EmailSyncStrategy.DIRECT_POLLING) }
                ) {
                    PollingControls(
                        intervalMinutes = state.pollingIntervalMinutes,
                        syncOnAppOpen = state.syncOnAppOpen,
                        onSelectInterval = viewModel::setPollingIntervalMinutes,
                        onToggleAppOpen = viewModel::setSyncOnAppOpen
                    )
                }
            }

            item {
                StrategyOptionCard(
                    title = stringResource(R.string.email_sync_strategy_bridge_title),
                    pros = stringResource(R.string.email_sync_strategy_bridge_pros),
                    cons = stringResource(R.string.email_sync_strategy_bridge_cons),
                    selected = state.syncStrategy == EmailSyncStrategy.EMAIL_BRIDGE,
                    enabled = true,
                    infoUrl = EMAIL_BRIDGE_SETUP_DOCS_URL,
                    onOpenInfo = { openDocsUrl(EMAIL_BRIDGE_SETUP_DOCS_URL) },
                    onSelect = { viewModel.selectSyncStrategy(EmailSyncStrategy.EMAIL_BRIDGE) }
                ) {
                    EmailBridgeControls(
                        bridgeUrl = bridgeUrl,
                        onBridgeUrlChange = { bridgeUrl = it },
                        bridgeToken = bridgeToken,
                        onBridgeTokenChange = { bridgeToken = it },
                        hasSavedToken = state.bridgeConfig.hasToken,
                        isBusy = state.isBusy,
                        intervalMinutes = state.pollingIntervalMinutes,
                        syncOnAppOpen = state.syncOnAppOpen,
                        onSelectInterval = viewModel::setPollingIntervalMinutes,
                        onToggleAppOpen = viewModel::setSyncOnAppOpen,
                        onTest = { viewModel.testBridge(bridgeUrl, bridgeToken) },
                        onSave = {
                            viewModel.saveBridgeConfig(bridgeUrl, bridgeToken) { bridgeToken = "" }
                        },
                        onClearToken = viewModel::clearBridgeToken
                    )
                }
            }

            item {
                StrategyOptionCard(
                    title = stringResource(R.string.email_sync_strategy_ntfy_title),
                    pros = stringResource(R.string.email_sync_strategy_ntfy_pros),
                    cons = stringResource(R.string.email_sync_strategy_ntfy_cons),
                    selected = state.syncStrategy == EmailSyncStrategy.NTFY_WAKEUP,
                    enabled = true,
                    infoUrl = NTFY_SETUP_DOCS_URL,
                    onOpenInfo = { openDocsUrl(NTFY_SETUP_DOCS_URL) },
                    onSelect = { viewModel.selectSyncStrategy(EmailSyncStrategy.NTFY_WAKEUP) }
                ) {
                    NtfyControls(
                        topic = ntfyTopic,
                        onTopicChange = { ntfyTopic = it },
                        secret = ntfySecret,
                        onSecretChange = { ntfySecret = it },
                        hasSavedSecret = state.ntfyConfig.hasSecret,
                        bridgeUrl = bridgeUrl,
                        onBridgeUrlChange = { bridgeUrl = it },
                        bridgeToken = bridgeToken,
                        onBridgeTokenChange = { bridgeToken = it },
                        hasSavedBridgeToken = state.bridgeConfig.hasToken,
                        onSaveNtfy = {
                            viewModel.saveNtfyConfig(ntfyTopic, ntfySecret) { ntfySecret = "" }
                        },
                        onClearNtfySecret = viewModel::clearNtfySecret,
                        onSaveBridge = {
                            viewModel.saveBridgeConfig(bridgeUrl, bridgeToken) { bridgeToken = "" }
                        }
                    )
                }
            }

            item {
                val imapActive = state.connection.isImapConnected ||
                    (state.imapConfig.hasPassword && state.imapConfig.email.isNotBlank())
                StrategyOptionCard(
                    title = stringResource(R.string.email_sync_strategy_idle_title),
                    pros = stringResource(R.string.email_sync_strategy_idle_pros),
                    cons = stringResource(R.string.email_sync_strategy_idle_cons),
                    selected = state.syncStrategy == EmailSyncStrategy.IMAP_IDLE,
                    enabled = imapActive,
                    infoUrl = null,
                    onOpenInfo = {},
                    onSelect = { viewModel.selectSyncStrategy(EmailSyncStrategy.IMAP_IDLE) }
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            Icon(
                                Icons.Default.NotificationsActive,
                                contentDescription = null,
                                tint = if (state.isIdleServiceRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(
                                    if (state.isIdleServiceRunning) R.string.email_sync_idle_status_running
                                    else R.string.email_sync_idle_status_stopped
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                val pm = context.getSystemService(PowerManager::class.java)
                                val alreadyExempt = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
                                if (alreadyExempt) {
                                    val openedList = runCatching {
                                        context.startActivity(
                                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                        )
                                    }.isSuccess
                                    if (!openedList) {
                                        val openedApp = runCatching {
                                            context.startActivity(
                                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                                    data = Uri.parse("package:${context.packageName}")
                                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                }
                                            )
                                        }.isSuccess
                                        if (!openedApp) {
                                            Toast.makeText(
                                                context,
                                                "Battery optimization is already disabled for ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME}",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                } else {
                                    val openedPrompt = runCatching {
                                        context.startActivity(
                                            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                                data = Uri.parse("package:${context.packageName}")
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                        )
                                    }.isSuccess
                                    if (!openedPrompt) {
                                        val openedList = runCatching {
                                            context.startActivity(
                                                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                }
                                            )
                                        }.isSuccess
                                        if (!openedList) {
                                            runCatching {
                                                context.startActivity(
                                                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                                        data = Uri.parse("package:${context.packageName}")
                                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    }
                                                )
                                            }.onFailure {
                                                Toast.makeText(
                                                    context,
                                                    "Open Android Settings -> Apps -> ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} -> Battery to set Unrestricted",
                                                    Toast.LENGTH_LONG
                                                ).show()
                                            }
                                        }
                                    }
                                }
                            },
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Text(stringResource(R.string.email_sync_idle_battery_btn))
                        }
                    }
                }
            }

            // Section 4: Diagnostics & Sync Now (without displaying polled emails)
            item {
                Text(
                    text = stringResource(R.string.email_sync_section_diagnostics),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(Spacing.xs))
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        val lastSyncedText = state.syncStatus.lastSyncAtMillis?.let { millis ->
                            val formatted = Instant.ofEpochMilli(millis)
                                .atZone(ZoneId.systemDefault())
                                .toLocalDateTime()
                                .format(DateTimeFormatter.ofPattern("dd MMM, HH:mm:ss"))
                            "Last sync: $formatted (${state.syncStatus.lastFetchedCount} new)"
                        } ?: stringResource(R.string.email_sync_never_synced)

                        Text(lastSyncedText, style = MaterialTheme.typography.bodyMedium)
                        state.syncStatus.lastSyncError?.let { err ->
                            Text(
                                text = "Last error: $err",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !state.isBusy) { forceResync = !forceResync },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                        ) {
                            Checkbox(
                                checked = forceResync,
                                onCheckedChange = { forceResync = it },
                                enabled = !state.isBusy
                            )
                            Text(
                                text = stringResource(R.string.email_sync_force_resync_checkbox),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Button(
                            onClick = {
                                runWithNotificationPermission {
                                    viewModel.syncNow(forceResync = forceResync)
                                }
                            },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                            shapes = ButtonDefaults.shapes()
                        ) {
                            if (state.isBusy) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(Spacing.sm))
                            } else {
                                Icon(Icons.Default.Sync, contentDescription = null)
                                Spacer(Modifier.width(Spacing.xs))
                            }
                            Text(stringResource(R.string.email_sync_now))
                        }
                    }
                }
            }
        }
    }

    if (isSyncProgressVisible) {
        SmsParsingProgressDialog(
            isVisible = true,
            workInfo = syncWorkInfo,
            title = stringResource(R.string.email_scan_title),
            onDismiss = viewModel::dismissSyncProgress,
            onCancel = viewModel::cancelSyncNow
        )
    }

    if (showEmailScanSheet) {
        val period = state.emailScanPeriod
        val customDate = period.customDateMillis?.let { formatEmailScanCustomDate(it) }
        val monthly = !period.allTime && !period.useCustomDate
        SettingsChoiceSheet(
            title = stringResource(R.string.email_sync_scan_period_title),
            body = stringResource(R.string.email_sync_scan_period_dialog_body),
            onDismiss = {
                showEmailScanSheet = false
                if (customDatePicked) {
                    customDatePicked = false
                    showEmailScanDatePicker = true
                }
            },
            choices = buildList {
                add(
                    SettingsChoice(stringResource(R.string.settings_sms_scan_all_time), period.allTime) {
                        viewModel.updateEmailScanAllTime(true)
                    }
                )
                add(
                    SettingsChoice(
                        label = if (customDate != null) stringResource(R.string.settings_sms_scan_option_custom_with_date, customDate)
                        else stringResource(R.string.settings_sms_scan_option_custom),
                        selected = period.useCustomDate && !period.allTime
                    ) { customDatePicked = true }
                )
                listOf(1, 2, 3, 6, 12, 24).forEach { months ->
                    add(
                        SettingsChoice(
                            label = if (months == 24) pluralStringResource(R.plurals.settings_sms_scan_option_years, 2, 2)
                            else pluralStringResource(R.plurals.settings_sms_scan_option_months, months, months),
                            selected = monthly && period.scanMonths == months
                        ) {
                            viewModel.updateEmailScanMonths(months)
                            viewModel.updateEmailScanAllTime(false)
                        }
                    )
                }
            }
        )
    }

    if (showEmailScanDatePicker) {
        val todayMillis = LocalDate.now()
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli()
        val initialSelectedDateMillis = state.emailScanPeriod.customDateMillis
            ?: LocalDate.now()
                .minusMonths(3)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = initialSelectedDateMillis,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                    return utcTimeMillis <= todayMillis
                }
            }
        )

        fun reopenScanSheet() {
            showEmailScanDatePicker = false
            showEmailScanSheet = true
        }

        DatePickerDialog(
            onDismissRequest = { reopenScanSheet() },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            viewModel.updateEmailScanCustomDate(millis)
                        }
                        showEmailScanDatePicker = false
                    },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.settings_action_ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { reopenScanSheet() }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.settings_action_cancel))
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }
}

@Composable
private fun GoogleOAuthCard(
    state: EmailSyncUiState,
    clientIdInput: String,
    onClientIdChange: (String) -> Unit,
    showAdvanced: Boolean,
    onToggleAdvanced: () -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit
) {
    val isOAuthActive = state.connection.isOAuthConnected
    val oauthEmail = state.connection.oauthEmail ?: state.connection.accountEmail
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Text(stringResource(R.string.email_sync_mode_oauth_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.email_sync_mode_oauth_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            if (isOAuthActive) {
                Text(
                    text = stringResource(R.string.email_sync_oauth_connected_as, oauthEmail ?: "Google account"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium
                )
                if (!state.connection.hasGmailScope) {
                    Text(
                        text = stringResource(R.string.email_sync_oauth_missing_gmail_scope),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            if (state.defaultOAuthClientId.isBlank() || showAdvanced) {
                OutlinedTextField(
                    value = clientIdInput,
                    onValueChange = onClientIdChange,
                    label = { Text("Google OAuth Client ID") },
                    placeholder = { Text("12345...apps.googleusercontent.com") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (state.defaultOAuthClientId.isNotBlank()) {
                TextButton(onClick = onToggleAdvanced) {
                    Text(if (showAdvanced) "Hide custom Client ID" else "Advanced: Custom Client ID")
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Button(
                    onClick = onConnect,
                    enabled = !state.isBusy && (state.defaultOAuthClientId.isNotBlank() || clientIdInput.isNotBlank()),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(Spacing.xs))
                    Text(
                        stringResource(
                            if (isOAuthActive && !state.connection.hasGmailScope) R.string.email_sync_oauth_reconnect_scope
                            else R.string.email_sync_oauth_signin
                        )
                    )
                }
                if (isOAuthActive) {
                    OutlinedButton(onClick = onDisconnect, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.email_sync_oauth_disconnect), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun ImapCredentialsCard(
    state: EmailSyncUiState,
    email: String,
    onEmailChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    host: String,
    onHostChange: (String) -> Unit,
    port: String,
    onPortChange: (String) -> Unit,
    showAdvanced: Boolean,
    onToggleAdvanced: () -> Unit,
    onSave: () -> Unit,
    onDisconnect: () -> Unit
) {
    val isImapActive = state.connection.isImapConnected ||
        (state.imapConfig.hasPassword && state.imapConfig.email.isNotBlank())
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Text(stringResource(R.string.email_sync_mode_imap_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.email_sync_mode_imap_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            if (state.imapConfig.hasPassword) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    Icon(Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                    Text(
                        text = stringResource(R.string.email_sync_imap_saved_badge),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            OutlinedTextField(
                value = email,
                onValueChange = onEmailChange,
                label = { Text(stringResource(R.string.email_sync_imap_email_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = password,
                onValueChange = onPasswordChange,
                label = {
                    Text(
                        stringResource(
                            if (state.imapConfig.hasPassword) R.string.email_sync_imap_password_replace_label
                            else R.string.email_sync_imap_password_label
                        )
                    )
                },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth()
            )

            TextButton(onClick = onToggleAdvanced) {
                Text(
                    stringResource(
                        if (showAdvanced) R.string.email_sync_imap_advanced_hide
                        else R.string.email_sync_imap_advanced_show
                    )
                )
            }

            AnimatedVisibility(visible = showAdvanced) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    OutlinedTextField(
                        value = host,
                        onValueChange = onHostChange,
                        label = { Text(stringResource(R.string.email_sync_imap_host_label)) },
                        placeholder = { Text(ImapConfigSnapshot.DEFAULT_IMAP_HOST) },
                        singleLine = true,
                        modifier = Modifier.weight(2f)
                    )
                    OutlinedTextField(
                        value = port,
                        onValueChange = onPortChange,
                        label = { Text(stringResource(R.string.email_sync_imap_port_label)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            if (state.isVerifyingImap) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = stringResource(R.string.email_sync_imap_verifying),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Button(
                    onClick = onSave,
                    enabled = !state.isBusy && email.isNotBlank() && (password.isNotEmpty() || state.imapConfig.hasPassword),
                    shapes = ButtonDefaults.shapes()
                ) {
                    if (state.isVerifyingImap) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(Spacing.sm))
                        Text(stringResource(R.string.email_sync_imap_verifying_btn))
                    } else {
                        Text(stringResource(R.string.email_sync_imap_save))
                    }
                }
                if (isImapActive || state.imapConfig.hasPassword) {
                    OutlinedButton(onClick = onDisconnect, enabled = !state.isBusy, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.email_sync_imap_disconnect), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun StrategyOptionCard(
    title: String,
    pros: String,
    cons: String,
    selected: Boolean,
    enabled: Boolean,
    infoUrl: String?,
    onOpenInfo: () -> Unit,
    onSelect: () -> Unit,
    expandedContent: @Composable () -> Unit
) {
    Card(
        onClick = { if (enabled) onSelect() },
        enabled = enabled,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(Spacing.md)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = selected, onClick = if (enabled) onSelect else null, enabled = enabled)
                Spacer(Modifier.width(Spacing.xs))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (infoUrl != null) {
                    IconButton(
                        onClick = onOpenInfo,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = stringResource(R.string.email_sync_info_cd),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(Spacing.xs))
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("Pros: ") }
                    append(pros)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(Spacing.xs))
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("Cons: ") }
                    append(cons)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            AnimatedVisibility(visible = selected) {
                Column(modifier = Modifier.padding(top = Spacing.sm)) {
                    HorizontalDivider(modifier = Modifier.padding(bottom = Spacing.sm))
                    expandedContent()
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PollingControls(
    intervalMinutes: Int,
    syncOnAppOpen: Boolean,
    onSelectInterval: (Int) -> Unit,
    onToggleAppOpen: (Boolean) -> Unit
) {
    val options = listOf(15 to "15m", 30 to "30m", 60 to "1h", 360 to "6h", 0 to "Manual")
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(stringResource(R.string.email_sync_polling_interval_label), style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            options.forEach { (minutes, label) ->
                FilterChip(
                    selected = intervalMinutes == minutes,
                    onClick = { onSelectInterval(minutes) },
                    label = { Text(label) }
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(stringResource(R.string.email_sync_on_app_open), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Switch(checked = syncOnAppOpen, onCheckedChange = onToggleAppOpen)
        }
    }
}

@Composable
private fun EmailBridgeControls(
    bridgeUrl: String,
    onBridgeUrlChange: (String) -> Unit,
    bridgeToken: String,
    onBridgeTokenChange: (String) -> Unit,
    hasSavedToken: Boolean,
    isBusy: Boolean,
    intervalMinutes: Int,
    syncOnAppOpen: Boolean,
    onSelectInterval: (Int) -> Unit,
    onToggleAppOpen: (Boolean) -> Unit,
    onTest: () -> Unit,
    onSave: () -> Unit,
    onClearToken: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        OutlinedTextField(
            value = bridgeUrl,
            onValueChange = onBridgeUrlChange,
            label = { Text(stringResource(R.string.email_sync_bridge_url_label)) },
            placeholder = { Text("https://email-bridge.example.com") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = bridgeToken,
            onValueChange = onBridgeTokenChange,
            label = { Text(stringResource(R.string.email_sync_bridge_token_label)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        if (hasSavedToken) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.email_sync_bridge_token_saved), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                TextButton(onClick = onClearToken) { Text("Clear token") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Button(onClick = onSave, enabled = !isBusy, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.email_sync_bridge_save))
            }
            OutlinedButton(onClick = onTest, enabled = !isBusy && bridgeUrl.isNotBlank(), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.email_sync_bridge_test))
            }
        }
        PollingControls(intervalMinutes, syncOnAppOpen, onSelectInterval, onToggleAppOpen)
    }
}

@Composable
private fun NtfyControls(
    topic: String,
    onTopicChange: (String) -> Unit,
    secret: String,
    onSecretChange: (String) -> Unit,
    hasSavedSecret: Boolean,
    bridgeUrl: String,
    onBridgeUrlChange: (String) -> Unit,
    bridgeToken: String,
    onBridgeTokenChange: (String) -> Unit,
    hasSavedBridgeToken: Boolean,
    onSaveNtfy: () -> Unit,
    onClearNtfySecret: () -> Unit,
    onSaveBridge: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(
            text = stringResource(R.string.email_sync_ntfy_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = topic,
            onValueChange = onTopicChange,
            label = { Text(stringResource(R.string.email_sync_ntfy_topic_label)) },
            placeholder = { Text("autocent-mail") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = secret,
            onValueChange = onSecretChange,
            label = { Text(stringResource(R.string.email_sync_ntfy_secret_label)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        if (hasSavedSecret) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.email_sync_ntfy_secret_saved), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                TextButton(onClick = onClearNtfySecret) { Text("Clear secret") }
            }
        }
        Button(onClick = onSaveNtfy, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.email_sync_ntfy_save))
        }
        HorizontalDivider()
        Text(
            text = "Optional Email Bridge Pull URL (used on wake-up if set; otherwise uses connected OAuth/IMAP):",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = bridgeUrl,
            onValueChange = onBridgeUrlChange,
            label = { Text(stringResource(R.string.email_sync_bridge_url_label)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = bridgeToken,
            onValueChange = onBridgeTokenChange,
            label = { Text(stringResource(R.string.email_sync_bridge_token_label)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        if (hasSavedBridgeToken) {
            Text(stringResource(R.string.email_sync_bridge_token_saved), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        OutlinedButton(onClick = onSaveBridge, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.email_sync_bridge_save))
        }
    }
}

private fun formatEmailScanCustomDate(dateMillis: Long): String {
    return Instant.ofEpochMilli(dateMillis)
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
        .format(AppDates.dateFormatter())
}

private fun formatEmailScanCustomDateShort(dateMillis: Long): String {
    return Instant.ofEpochMilli(dateMillis)
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
        .format(AppDates.dayMonthFormatter())
}
