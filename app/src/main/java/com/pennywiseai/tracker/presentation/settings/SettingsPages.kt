@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.pennywiseai.tracker.presentation.settings

import androidx.fragment.app.FragmentActivity
import com.pennywiseai.tracker.utils.findFragmentActivity
import com.pennywiseai.tracker.utils.FOREGROUND_LOCATION_PERMISSIONS
import com.pennywiseai.tracker.utils.LocationFlavorBehavior
import com.pennywiseai.tracker.utils.LocationPermissionRationaleDialog
import com.pennywiseai.tracker.utils.hasForegroundLocationPermission
import com.pennywiseai.tracker.utils.shouldShowForegroundLocationRationale
import com.pennywiseai.tracker.utils.AmountPrivacy
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.shape.CircleShape
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Pin
import com.pennywiseai.tracker.domain.security.AuthMethod
import com.pennywiseai.tracker.ui.components.dialogs.BackupExportFormat
import com.pennywiseai.tracker.ui.components.dialogs.ProtectBackupDialog
import com.pennywiseai.tracker.ui.components.dialogs.SaveBackupDialog
import com.pennywiseai.tracker.ui.components.security.SetCustomPinSheet

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.relocation.BringIntoViewRequester
import com.pennywiseai.tracker.ui.components.cards.HighlightableSettingRow
import kotlinx.coroutines.delay
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.Constants
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.preferences.DAILY_SUMMARY_DEFAULT
import com.pennywiseai.tracker.data.preferences.DateFormatStyle
import com.pennywiseai.tracker.data.preferences.NumberFormatStyle
import com.pennywiseai.tracker.data.preferences.TagsReviewPeriod
import com.pennywiseai.tracker.domain.loan.UpiRequest
import com.pennywiseai.tracker.domain.model.BudgetCycle
import com.pennywiseai.tracker.navigation.AiAccess
import com.pennywiseai.tracker.navigation.BackupProfiles
import com.pennywiseai.tracker.navigation.BudgetGroups
import com.pennywiseai.tracker.navigation.Categories
import com.pennywiseai.tracker.navigation.EmailSync
import com.pennywiseai.tracker.navigation.FreezePeriods
import com.pennywiseai.tracker.navigation.ExchangeRates
import com.pennywiseai.tracker.navigation.ImportStatement
import com.pennywiseai.tracker.navigation.LearnedCategories
import com.pennywiseai.tracker.navigation.Loans
import com.pennywiseai.tracker.navigation.ManageAccounts
import com.pennywiseai.tracker.navigation.RecurringTransactions
import com.pennywiseai.tracker.navigation.Rules
import com.pennywiseai.tracker.navigation.SettingsSection
import com.pennywiseai.tracker.navigation.SmsCheckup
import com.pennywiseai.tracker.navigation.Subscriptions
import com.pennywiseai.tracker.navigation.TagsReview
import com.pennywiseai.tracker.navigation.TransactionGroups
import com.pennywiseai.tracker.navigation.UnrecognizedSms
import com.pennywiseai.tracker.navigation.Webhooks
import com.pennywiseai.tracker.presentation.paywall.UpgradeSheet
import com.pennywiseai.tracker.presentation.split.UpiIdDialog
import com.pennywiseai.tracker.presentation.tagsreview.WhyReviewTagsDialog
import com.pennywiseai.tracker.ui.UiText
import com.pennywiseai.tracker.ui.ShakeToHideViewModel
import com.pennywiseai.tracker.utils.AntiTheftSensitivity
import com.pennywiseai.tracker.ui.components.cards.GroupedColumn
import com.pennywiseai.tracker.ui.components.cards.IconTile
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.RowLabels
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.amber_dark
import com.pennywiseai.tracker.ui.theme.amber_light
import com.pennywiseai.tracker.ui.theme.blue_dark
import com.pennywiseai.tracker.ui.theme.blue_light
import com.pennywiseai.tracker.ui.theme.cyan_dark
import com.pennywiseai.tracker.ui.theme.cyan_light
import com.pennywiseai.tracker.ui.theme.green_dark
import com.pennywiseai.tracker.ui.theme.green_light
import com.pennywiseai.tracker.ui.theme.grey_dark
import com.pennywiseai.tracker.ui.theme.grey_light
import com.pennywiseai.tracker.ui.theme.indigo_dark
import com.pennywiseai.tracker.ui.theme.indigo_light
import com.pennywiseai.tracker.ui.theme.orange_dark
import com.pennywiseai.tracker.ui.theme.orange_light
import com.pennywiseai.tracker.ui.theme.pink_dark
import com.pennywiseai.tracker.ui.theme.pink_light
import com.pennywiseai.tracker.ui.theme.purple_dark
import com.pennywiseai.tracker.ui.theme.purple_light
import com.pennywiseai.tracker.ui.theme.red_dark
import com.pennywiseai.tracker.ui.theme.red_light
import com.pennywiseai.tracker.ui.theme.teal_dark
import com.pennywiseai.tracker.ui.theme.teal_light
import com.pennywiseai.tracker.ui.theme.yellow_dark
import com.pennywiseai.tracker.ui.theme.yellow_light
import com.pennywiseai.tracker.presentation.applock.AppLockViewModel
import com.pennywiseai.tracker.presentation.permission.PermissionViewModel
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.time.LocalDate
import kotlin.time.Duration.Companion.milliseconds

/**
 * One page of Settings: a line on what the page is for, then its rows. Each page
 * owns its state, launchers and dialogs, so opening one doesn't start the others'.
 */
@Composable
fun SettingsSectionScreen(
    section: SettingsSection,
    onNavigateBack: () -> Unit,
    onNavigate: (NavKey) -> Unit,
    modifier: Modifier = Modifier,
    highlightSetting: String? = null
) {
    val (title, intro) = when (section) {
        SettingsSection.TRACKING -> R.string.settings_tracking_title to R.string.settings_tracking_intro
        SettingsSection.ACCOUNTS -> R.string.settings_accounts_categories_title to R.string.settings_accounts_categories_intro
        SettingsSection.PLANNING -> R.string.settings_planning_title to R.string.settings_planning_intro
        SettingsSection.CURRENCY -> R.string.settings_currency_section to R.string.settings_currency_intro
        SettingsSection.FORMATS -> R.string.settings_formats_title to R.string.settings_formats_intro
        SettingsSection.NOTIFICATIONS -> R.string.settings_notifications_section to R.string.settings_notifications_intro
        SettingsSection.SECURITY -> R.string.settings_security_section to R.string.settings_security_intro
        SettingsSection.DATA -> R.string.settings_data_section to R.string.settings_data_intro
        SettingsSection.AI -> R.string.settings_ai_section to R.string.settings_ai_intro
        SettingsSection.DEVELOPER -> R.string.settings_developer_section to R.string.settings_developer_intro
    }
    val (icon, color, shape) = when (section) {
        SettingsSection.TRACKING -> Triple(Icons.Default.Sms, androidx.compose.ui.graphics.Color(0xFFF97316), androidx.compose.material3.MaterialShapes.Cookie9Sided)
        SettingsSection.ACCOUNTS -> Triple(Icons.Default.AccountBalance, androidx.compose.ui.graphics.Color(0xFFEF4444), androidx.compose.material3.MaterialShapes.Sunny)
        SettingsSection.PLANNING -> Triple(Icons.Default.AccountBalanceWallet, androidx.compose.ui.graphics.Color(0xFF10B981), androidx.compose.material3.MaterialShapes.Clover4Leaf)
        SettingsSection.CURRENCY -> Triple(Icons.Default.CurrencyExchange, androidx.compose.ui.graphics.Color(0xFF14B8A6), androidx.compose.material3.MaterialShapes.Gem)
        SettingsSection.FORMATS -> Triple(Icons.Default.Language, androidx.compose.ui.graphics.Color(0xFF0EA5E9), androidx.compose.material3.MaterialShapes.Cookie9Sided)
        SettingsSection.NOTIFICATIONS -> Triple(Icons.Default.Notifications, androidx.compose.ui.graphics.Color(0xFF6366F1), androidx.compose.material3.MaterialShapes.Cookie9Sided)
        SettingsSection.SECURITY -> Triple(Icons.Default.Lock, androidx.compose.ui.graphics.Color(0xFFEC4899), androidx.compose.material3.MaterialShapes.Cookie6Sided)
        SettingsSection.DATA -> Triple(Icons.Default.Backup, androidx.compose.ui.graphics.Color(0xFF8B5CF6), androidx.compose.material3.MaterialShapes.Pentagon)
        SettingsSection.AI -> Triple(Icons.Default.AutoAwesome, androidx.compose.ui.graphics.Color(0xFFEAB308), androidx.compose.material3.MaterialShapes.Sunny)
        SettingsSection.DEVELOPER -> Triple(Icons.Default.Code, androidx.compose.ui.graphics.Color(0xFF64748B), androidx.compose.material3.MaterialShapes.Cookie9Sided)
    }
    SettingsPageScaffold(
        title = stringResource(title),
        intro = stringResource(intro),
        heroIcon = icon,
        heroColor = color,
        heroShape = shape,
        onNavigateBack = onNavigateBack,
        modifier = modifier,
    ) {
        val titleHighlight = highlightSetting
            ?.takeIf { it.startsWith(HIGHLIGHT_TITLE_PREFIX) }
            ?.removePrefix(HIGHLIGHT_TITLE_PREFIX)
        val isLegacySecurityHighlight = highlightSetting != null && titleHighlight == null
        CompositionLocalProvider(LocalHighlightedSettingTitle provides titleHighlight) {
            when (section) {
                SettingsSection.TRACKING -> TrackingPage(onNavigate)
                SettingsSection.ACCOUNTS -> AccountsPage(onNavigate)
                SettingsSection.PLANNING -> PlanningPage(onNavigate)
                SettingsSection.CURRENCY -> CurrencyPage(onNavigate)
                SettingsSection.FORMATS -> FormatsPage()
                SettingsSection.NOTIFICATIONS -> NotificationsPage(onNavigate)
                SettingsSection.SECURITY -> SecurityPage(
                    highlightLockSetting = isLegacySecurityHighlight && highlightSetting != "app_lock",
                    highlightAppLock = highlightSetting == "app_lock"
                )
                SettingsSection.DATA -> DataPage(onNavigate)
                SettingsSection.AI -> AiPage(onNavigate)
                SettingsSection.DEVELOPER -> DeveloperPage(onNavigate)
            }
        }
    }
}

// ── Automatic tracking ──

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrackingPage(
    onNavigate: (NavKey) -> Unit,
    settingsViewModel: SettingsViewModel = hiltViewModel(),
    permissionViewModel: PermissionViewModel = hiltViewModel(),
    trackedAppsViewModel: TrackedAppsViewModel = hiltViewModel(),
) {
    val smsScanMonths by settingsViewModel.smsScanMonths.collectAsStateWithLifecycle(initialValue = 3)
    val smsScanAllTime by settingsViewModel.smsScanAllTime.collectAsStateWithLifecycle(initialValue = false)
    val smsScanUseCustomDate by settingsViewModel.smsScanUseCustomDate.collectAsStateWithLifecycle(initialValue = false)
    val smsScanCustomDate by settingsViewModel.smsScanCustomDate.collectAsStateWithLifecycle(initialValue = null)
    val recordTransactionLocation by settingsViewModel.recordTransactionLocation.collectAsStateWithLifecycle(initialValue = false)
    val emailConnection by settingsViewModel.emailConnectionSummary.collectAsStateWithLifecycle()
    val emailSyncStrategy by settingsViewModel.emailSyncStrategy.collectAsStateWithLifecycle()
    val smsTrackingPref by settingsViewModel.smsTrackingEnabled.collectAsStateWithLifecycle()
    val emailTrackingEnabled by settingsViewModel.emailTrackingEnabled.collectAsStateWithLifecycle()
    val freezePeriods by settingsViewModel.freezePeriods.collectAsStateWithLifecycle()
    val activeFreezePeriodCount = freezePeriods.count { it.isEnabled }
    val context = LocalContext.current
    var hasSmsPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
        )
    }
    var showSmsPermissionRationaleDialog by remember { mutableStateOf(false) }
    var pendingEnableSmsAfterSettings by remember { mutableStateOf(false) }
    val smsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val granted = permissions[Manifest.permission.READ_SMS] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
        hasSmsPermission = granted
        if (granted) {
            pendingEnableSmsAfterSettings = false
            settingsViewModel.setSmsTrackingEnabled(true)
        } else {
            settingsViewModel.setSmsTrackingEnabled(false)
            showSmsPermissionRationaleDialog = true
        }
    }
    val effectiveSmsTrackingEnabled = smsTrackingPref && hasSmsPermission
    val trackedApps by trackedAppsViewModel.tracked.collectAsStateWithLifecycle()
    val permissionUiState by permissionViewModel.uiState.collectAsStateWithLifecycle()
    val hasNotificationAccess = permissionUiState.hasNotificationAccess
    var showSmsScanSheet by remember { mutableStateOf(false) }
    var showSmsScanDatePicker by remember { mutableStateOf(false) }
    var customDatePicked by remember { mutableStateOf(false) }
    var showTrackedAppsDialog by remember { mutableStateOf(false) }
    var showLocationPermissionRationaleDialog by remember { mutableStateOf(false) }
    var showStandardLocationUnavailableDialog by remember { mutableStateOf(false) }
    var pendingEnableLocationAfterSettings by remember { mutableStateOf(false) }
    var backgroundLocationGranted by remember {
        mutableStateOf(LocationFlavorBehavior.hasBackgroundLocationPermission(context))
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val smsGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
        hasSmsPermission = smsGranted
        if (pendingEnableSmsAfterSettings && smsGranted) {
            pendingEnableSmsAfterSettings = false
            settingsViewModel.setSmsTrackingEnabled(true)
        }
        val hasBg = LocationFlavorBehavior.hasBackgroundLocationPermission(context)
        backgroundLocationGranted = hasBg
        if (LocationFlavorBehavior.supportsBackgroundSmsLocation) {
            if (pendingEnableLocationAfterSettings && hasBg) {
                pendingEnableLocationAfterSettings = false
                settingsViewModel.updateRecordTransactionLocation(true)
            } else if (recordTransactionLocation && !hasBg) {
                settingsViewModel.updateRecordTransactionLocation(false)
            }
        }
    }

    LaunchedEffect(recordTransactionLocation, backgroundLocationGranted) {
        if (LocationFlavorBehavior.supportsBackgroundSmsLocation &&
            recordTransactionLocation &&
            !backgroundLocationGranted
        ) {
            settingsViewModel.updateRecordTransactionLocation(false)
        }
    }

    val notificationAccessLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        permissionViewModel.refreshNotificationAccess()
    }
    val backgroundLocationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val hasBg = granted || LocationFlavorBehavior.hasBackgroundLocationPermission(context)
        backgroundLocationGranted = hasBg
        if (hasBg) {
            pendingEnableLocationAfterSettings = false
            settingsViewModel.updateRecordTransactionLocation(true)
        } else {
            settingsViewModel.updateRecordTransactionLocation(false)
            pendingEnableLocationAfterSettings = true
            showLocationPermissionRationaleDialog = true
        }
    }
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        val hasBg = LocationFlavorBehavior.hasBackgroundLocationPermission(context)
        backgroundLocationGranted = hasBg
        if (hasBg) {
            pendingEnableLocationAfterSettings = false
            settingsViewModel.updateRecordTransactionLocation(true)
        } else if (hasForegroundLocationPermission(context)) {
            settingsViewModel.updateRecordTransactionLocation(false)
            val launchedBg = LocationFlavorBehavior.requestBackgroundLocationIfNeeded(
                backgroundLocationPermissionLauncher,
                context
            )
            if (!launchedBg) {
                pendingEnableLocationAfterSettings = true
                showLocationPermissionRationaleDialog = true
            }
        } else {
            settingsViewModel.updateRecordTransactionLocation(false)
            pendingEnableLocationAfterSettings = true
            showLocationPermissionRationaleDialog = true
        }
    }

    SectionHeaderV2(title = stringResource(R.string.settings_group_sms))

    SettingsGroup {
        SettingsSwitchRow(
            icon = Icons.Default.Sms,
            iconBgColor = teal_light,
            iconTint = teal_dark,
            title = stringResource(R.string.settings_sms_tracking_title),
            subtitle = stringResource(R.string.settings_sms_tracking_subtitle),
            checked = effectiveSmsTrackingEnabled,
            onCheckedChange = { enable ->
                if (enable) {
                    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
                    hasSmsPermission = granted
                    if (granted) {
                        settingsViewModel.setSmsTrackingEnabled(true)
                    } else {
                        smsPermissionLauncher.launch(
                            arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
                        )
                    }
                } else {
                    settingsViewModel.setSmsTrackingEnabled(false)
                }
            },
            position = ListItemPosition.Top
        )
        if (effectiveSmsTrackingEnabled) {
            SettingsNavItem(
                icon = Icons.Default.CalendarMonth,
                iconBgColor = teal_light,
                iconTint = teal_dark,
                title = stringResource(R.string.settings_sms_scan_title),
                subtitle = when {
                    smsScanAllTime -> stringResource(R.string.settings_sms_scan_subtitle_all_time)
                    smsScanUseCustomDate -> {
                        val formattedDate = smsScanCustomDate?.let { formatSmsScanCustomDate(it) }
                        if (formattedDate != null) {
                            stringResource(R.string.settings_sms_scan_subtitle_from_date, formattedDate)
                        } else {
                            stringResource(R.string.settings_sms_scan_subtitle_custom)
                        }
                    }
                    else -> pluralStringResource(R.plurals.settings_sms_scan_subtitle_months, smsScanMonths, smsScanMonths)
                },
                onClick = { showSmsScanSheet = true },
                position = ListItemPosition.Middle,
                trailingText = when {
                    smsScanAllTime -> stringResource(R.string.settings_sms_scan_all_time)
                    smsScanUseCustomDate -> smsScanCustomDate?.let { formatSmsScanCustomDateShort(it) }
                        ?: stringResource(R.string.settings_sms_scan_custom_short)
                    else -> pluralStringResource(R.plurals.settings_sms_scan_months_short, smsScanMonths, smsScanMonths)
                }
            )
        }
        SettingsSwitchRow(
            icon = Icons.Default.Place,
            iconBgColor = red_light,
            iconTint = red_dark,
            title = stringResource(R.string.settings_record_location_title),
            subtitle = stringResource(LocationFlavorBehavior.recordLocationSubtitleRes()),
            checked = if (LocationFlavorBehavior.supportsBackgroundSmsLocation) {
                recordTransactionLocation && backgroundLocationGranted
            } else {
                false
            },
            onCheckedChange = { wantsOn ->
                if (!LocationFlavorBehavior.supportsBackgroundSmsLocation) {
                    showStandardLocationUnavailableDialog = true
                } else if (wantsOn) {
                    val hasBg = LocationFlavorBehavior.hasBackgroundLocationPermission(context)
                    backgroundLocationGranted = hasBg
                    if (hasBg) {
                        pendingEnableLocationAfterSettings = false
                        settingsViewModel.updateRecordTransactionLocation(true)
                    } else {
                        settingsViewModel.updateRecordTransactionLocation(false)
                        if (!hasForegroundLocationPermission(context)) {
                            if (shouldShowForegroundLocationRationale(context.findFragmentActivity())) {
                                pendingEnableLocationAfterSettings = true
                                showLocationPermissionRationaleDialog = true
                            } else {
                                locationPermissionLauncher.launch(LocationFlavorBehavior.settingsLocationPermissions())
                            }
                        } else {
                            pendingEnableLocationAfterSettings = true
                            showLocationPermissionRationaleDialog = true
                        }
                    }
                } else {
                    pendingEnableLocationAfterSettings = false
                    settingsViewModel.updateRecordTransactionLocation(false)
                }
            },
            position = ListItemPosition.Bottom
        )
    }

    SectionHeaderV2(title = stringResource(R.string.settings_group_email))
    SettingsGroup {
        SettingsSwitchRow(
            icon = Icons.Default.MarkEmailRead,
            iconBgColor = blue_light,
            iconTint = blue_dark,
            title = stringResource(R.string.settings_email_tracking_title),
            subtitle = stringResource(R.string.settings_email_tracking_subtitle),
            checked = emailTrackingEnabled,
            onCheckedChange = settingsViewModel::setEmailTrackingEnabled,
            position = if (emailTrackingEnabled) ListItemPosition.Top else ListItemPosition.Single
        )
        if (emailTrackingEnabled) {
            val strategyLabel = when (emailSyncStrategy) {
                com.pennywiseai.tracker.email.model.EmailSyncStrategy.DIRECT_POLLING -> "Polling"
                com.pennywiseai.tracker.email.model.EmailSyncStrategy.EMAIL_BRIDGE -> "Email Bridge"
                com.pennywiseai.tracker.email.model.EmailSyncStrategy.NTFY_WAKEUP -> "ntfy"
                com.pennywiseai.tracker.email.model.EmailSyncStrategy.IMAP_IDLE -> "IMAP IDLE"
            }
            val emailSubtitle = when {
                emailConnection.isOAuthConnected && emailConnection.isImapConnected -> stringResource(
                    R.string.settings_email_sync_subtitle_both,
                    emailConnection.oauthEmail ?: "Google",
                    emailConnection.imapEmail ?: "IMAP",
                    strategyLabel
                )
                emailConnection.isOAuthConnected -> stringResource(
                    R.string.settings_email_sync_subtitle_oauth,
                    emailConnection.oauthEmail ?: emailConnection.accountEmail ?: "Google",
                    strategyLabel
                )
                emailConnection.isImapConnected -> stringResource(
                    R.string.settings_email_sync_subtitle_imap,
                    emailConnection.imapEmail ?: emailConnection.accountEmail ?: "IMAP",
                    strategyLabel
                )
                else -> stringResource(R.string.settings_email_sync_subtitle_off)
            }
            SettingsNavItem(
                icon = Icons.Default.Email,
                iconBgColor = blue_light,
                iconTint = blue_dark,
                title = stringResource(R.string.settings_email_sync_title),
                subtitle = emailSubtitle,
                onClick = { onNavigate(EmailSync) },
                position = ListItemPosition.Bottom
            )
        }
    }

    SectionHeaderV2(title = stringResource(R.string.settings_group_app_notifications))
    SettingsGroup {
        SettingsNavItem(
            icon = Icons.Default.Notifications,
            iconBgColor = indigo_light,
            iconTint = indigo_dark,
            title = stringResource(R.string.settings_notification_access_title),
            subtitle = if (hasNotificationAccess) stringResource(R.string.settings_notification_access_enabled) else stringResource(R.string.settings_notification_access_disabled),
            onClick = { notificationAccessLauncher.launch(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
            position = ListItemPosition.Top,
            trailingText = if (hasNotificationAccess) stringResource(R.string.settings_notification_access_on) else stringResource(R.string.settings_notification_access_off)
        )
        SettingsNavItem(
            icon = Icons.Default.Apps,
            iconBgColor = indigo_light,
            iconTint = indigo_dark,
            title = stringResource(R.string.settings_tracked_apps_title),
            subtitle = if (trackedApps.isEmpty()) stringResource(R.string.settings_tracked_apps_subtitle_none)
                else pluralStringResource(R.plurals.settings_tracked_apps_subtitle_count, trackedApps.size, trackedApps.size),
            onClick = { showTrackedAppsDialog = true },
            position = ListItemPosition.Bottom
        )
    }

    SectionHeaderV2(title = stringResource(R.string.settings_group_freeze_periods))
    SettingsGroup {
        SettingsNavItem(
            icon = Icons.Default.Lock,
            iconBgColor = cyan_light,
            iconTint = cyan_dark,
            title = stringResource(R.string.freeze_periods_title),
            subtitle = if (activeFreezePeriodCount == 0) {
                stringResource(R.string.freeze_periods_subtitle_none)
            } else {
                pluralStringResource(
                    R.plurals.freeze_periods_subtitle_active,
                    activeFreezePeriodCount,
                    activeFreezePeriodCount
                )
            },
            onClick = { onNavigate(FreezePeriods) },
            position = ListItemPosition.Single,
            trailingText = if (freezePeriods.isEmpty()) null else freezePeriods.size.toString()
        )
    }

    SectionHeaderV2(title = stringResource(R.string.sms_checkup_title))
    SettingsGroup {
        SettingsNavItem(
            icon = Icons.Default.Troubleshoot,
            iconBgColor = MaterialTheme.colorScheme.primaryContainer,
            iconTint = MaterialTheme.colorScheme.onPrimaryContainer,
            title = stringResource(R.string.sms_checkup_title),
            subtitle = stringResource(R.string.sms_checkup_settings_subtitle),
            onClick = { onNavigate(SmsCheckup) },
            position = ListItemPosition.Single
        )
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md, vertical = Spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.VerifiedUser,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = stringResource(R.string.settings_tracking_dedup_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (showTrackedAppsDialog) {
        TrackedAppsDialog(
            viewModel = trackedAppsViewModel,
            hasNotificationAccess = hasNotificationAccess,
            onEnableAccess = {
                notificationAccessLauncher.launch(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            },
            onDismiss = { showTrackedAppsDialog = false }
        )
    }

    if (showSmsScanSheet) {
        val customDate = smsScanCustomDate?.let { formatSmsScanCustomDate(it) }
        val monthly = !smsScanAllTime && !smsScanUseCustomDate
        SettingsChoiceSheet(
            title = stringResource(R.string.settings_sms_scan_title),
            body = stringResource(R.string.settings_sms_scan_dialog_body),
            onDismiss = {
                showSmsScanSheet = false
                // Opened only once the sheet is gone: cancelling the picker reopens the sheet,
                // and a hide still running would close it again.
                if (customDatePicked) {
                    customDatePicked = false
                    showSmsScanDatePicker = true
                }
            },
            choices = buildList {
                add(
                    SettingsChoice(stringResource(R.string.settings_sms_scan_all_time), smsScanAllTime) {
                        settingsViewModel.updateSmsScanAllTime(true)
                    }
                )
                add(
                    SettingsChoice(
                        label = if (customDate != null) stringResource(R.string.settings_sms_scan_option_custom_with_date, customDate)
                            else stringResource(R.string.settings_sms_scan_option_custom),
                        selected = smsScanUseCustomDate && !smsScanAllTime,
                    ) { customDatePicked = true }
                )
                listOf(1, 2, 3, 6, 12, 24).forEach { months ->
                    add(
                        SettingsChoice(
                            label = if (months == 24) pluralStringResource(R.plurals.settings_sms_scan_option_years, 2, 2)
                                else pluralStringResource(R.plurals.settings_sms_scan_option_months, months, months),
                            selected = monthly && smsScanMonths == months,
                        ) {
                            settingsViewModel.updateSmsScanMonths(months)
                            settingsViewModel.updateSmsScanAllTime(false)
                        }
                    )
                }
            }
        )
    }

    if (showSmsScanDatePicker) {
        val todayMillis = LocalDate.now()
            .atStartOfDay(java.time.ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli()
        val initialSelectedDateMillis = smsScanCustomDate
            ?: LocalDate.now()
                .minusMonths(3)
                .atStartOfDay(java.time.ZoneOffset.UTC)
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

        // Cancelling/dismissing the picker returns to the scan-period choices rather than
        // silently dropping the user back to the page (they came here to change the period).
        fun reopenScanSheet() {
            showSmsScanDatePicker = false
            showSmsScanSheet = true
        }

        DatePickerDialog(
            onDismissRequest = { reopenScanSheet() },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            settingsViewModel.updateSmsScanCustomDate(millis)
                        }
                        showSmsScanDatePicker = false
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

    if (showSmsPermissionRationaleDialog) {
        AlertDialog(
            onDismissRequest = { showSmsPermissionRationaleDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Default.Sms,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = {
                Text(stringResource(R.string.permission_title))
            },
            text = {
                Text(stringResource(R.string.permission_rationale))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showSmsPermissionRationaleDialog = false
                        pendingEnableSmsAfterSettings = true
                        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.fromParts("package", context.packageName, null)
                        }
                        context.startActivity(intent)
                    },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.settings_title))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showSmsPermissionRationaleDialog = false },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.settings_action_cancel))
                }
            }
        )
    }

    if (showLocationPermissionRationaleDialog) {
        LocationPermissionRationaleDialog(
            onDismiss = { showLocationPermissionRationaleDialog = false }
        )
    }

    if (showStandardLocationUnavailableDialog) {
        LocationFlavorBehavior.RecordLocationUnavailableDialog(
            onDismiss = { showStandardLocationUnavailableDialog = false }
        )
    }
}

// ── Accounts & categories ──

@Composable
private fun AccountsPage(
    onNavigate: (NavKey) -> Unit,
    settingsViewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val countCreditCardAsExpense by settingsViewModel.countCreditCardAsExpense.collectAsStateWithLifecycle(initialValue = false)
    val useContactsForVpa by settingsViewModel.useContactsForVpa.collectAsStateWithLifecycle(initialValue = false)
    val upiId by settingsViewModel.upiId.collectAsStateWithLifecycle(initialValue = null)
    val tagsReviewEnabled by settingsViewModel.tagsReviewEnabled.collectAsStateWithLifecycle(initialValue = false)
    val tagsReviewPeriod by settingsViewModel.tagsReviewPeriod.collectAsStateWithLifecycle(initialValue = TagsReviewPeriod.PAST_DAY)
    val unreviewedTagCount by settingsViewModel.unreviewedTagCount.collectAsStateWithLifecycle()
    var showUpiIdDialog by remember { mutableStateOf(false) }
    var showTagsReviewPeriodSheet by remember { mutableStateOf(false) }
    var showWhyReviewTagsDialog by remember { mutableStateOf(false) }
    var pendingTagsReviewAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val tagsReviewNotifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            pendingTagsReviewAction?.invoke()
        } else {
            Toast.makeText(context, R.string.settings_notifications_need_permission, Toast.LENGTH_LONG).show()
        }
        pendingTagsReviewAction = null
    }
    fun enableTagsReviewWithPermission() {
        val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            pendingTagsReviewAction = { settingsViewModel.setTagsReviewEnabled(true) }
            tagsReviewNotifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            settingsViewModel.setTagsReviewEnabled(true)
        }
    }
    // Launches the runtime permission request. If granted, we flip the
    // preference on; if denied, leave the switch off so the user can try
    // again without us silently turning the feature on later.
    val readContactsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) settingsViewModel.setUseContactsForVpa(true)
    }

    SettingsGroup {
        SettingsNavItem(
            icon = Icons.Default.AccountBalance,
            iconBgColor = red_light,
            iconTint = red_dark,
            title = stringResource(R.string.settings_manage_accounts_title),
            subtitle = stringResource(R.string.settings_manage_accounts_subtitle),
            onClick = { onNavigate(ManageAccounts) },
            position = ListItemPosition.Top
        )
        SettingsNavItem(
            icon = Icons.Default.Category,
            iconBgColor = purple_light,
            iconTint = purple_dark,
            title = stringResource(R.string.settings_categories_title),
            subtitle = stringResource(R.string.settings_categories_subtitle),
            onClick = { onNavigate(Categories) },
            position = ListItemPosition.Middle
        )
        SettingsNavItem(
            icon = Icons.Default.AutoAwesome,
            iconBgColor = orange_light,
            iconTint = orange_dark,
            title = stringResource(R.string.settings_smart_rules_title),
            subtitle = stringResource(R.string.settings_smart_rules_subtitle),
            onClick = { onNavigate(Rules) },
            position = ListItemPosition.Middle
        )
        SettingsNavItem(
            icon = Icons.Default.Lightbulb,
            iconBgColor = orange_light,
            iconTint = orange_dark,
            title = stringResource(R.string.learned_categories_title),
            subtitle = stringResource(R.string.learned_categories_subtitle),
            onClick = { onNavigate(LearnedCategories) },
            position = ListItemPosition.Middle
        )
        SettingsSwitchRow(
            icon = Icons.Default.CreditCard,
            iconBgColor = indigo_light,
            iconTint = indigo_dark,
            title = stringResource(R.string.settings_card_spend_as_expense_title),
            subtitle = stringResource(R.string.settings_card_spend_as_expense_subtitle),
            checked = countCreditCardAsExpense,
            onCheckedChange = { settingsViewModel.setCountCreditCardAsExpense(it) },
            position = ListItemPosition.Bottom
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Spacing.sm)
            .defaultMinSize(minHeight = Dimensions.Component.iconButton)
            .semantics { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        Text(
            text = stringResource(R.string.settings_tags_review_section),
            style = com.pennywiseai.tracker.ui.theme.PennyWiseText.sectionHeader,
            color = MaterialTheme.colorScheme.onSurface
        )
        IconButton(
            onClick = { showWhyReviewTagsDialog = true },
            modifier = Modifier.size(28.dp),
            shapes = IconButtonDefaults.shapes()
        ) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = stringResource(R.string.settings_tags_review_info_cd),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }

    SettingsGroup {
        SettingsSwitchRow(
            icon = Icons.Default.NotificationsActive,
            iconBgColor = amber_light,
            iconTint = amber_dark,
            title = stringResource(R.string.settings_tags_review_toggle_title),
            subtitle = stringResource(R.string.settings_tags_review_toggle_subtitle),
            checked = tagsReviewEnabled,
            onCheckedChange = { enabled ->
                if (enabled) {
                    enableTagsReviewWithPermission()
                } else {
                    settingsViewModel.setTagsReviewEnabled(false)
                }
            },
            position = ListItemPosition.Top
        )
        if (tagsReviewEnabled) {
            val periodLabel = when (tagsReviewPeriod) {
                TagsReviewPeriod.PAST_DAY -> stringResource(R.string.settings_tags_review_period_day)
                TagsReviewPeriod.PAST_WEEK -> stringResource(R.string.settings_tags_review_period_week)
                TagsReviewPeriod.PAST_MONTH -> stringResource(R.string.settings_tags_review_period_month)
            }
            SettingsNavItem(
                icon = Icons.Default.Schedule,
                iconBgColor = indigo_light,
                iconTint = indigo_dark,
                title = stringResource(R.string.settings_tags_review_frequency_title),
                subtitle = stringResource(R.string.settings_tags_review_frequency_subtitle),
                onClick = { showTagsReviewPeriodSheet = true },
                position = ListItemPosition.Middle,
                trailingText = periodLabel
            )
        }
        SettingsNavItem(
            icon = Icons.Default.Sell,
            iconBgColor = purple_light,
            iconTint = purple_dark,
            title = stringResource(R.string.settings_transaction_tags_review_title),
            subtitle = if (unreviewedTagCount > 0) {
                pluralStringResource(R.plurals.settings_transaction_tags_review_pending, unreviewedTagCount, unreviewedTagCount)
            } else {
                stringResource(R.string.settings_transaction_tags_review_all_caught_up)
            },
            onClick = { onNavigate(TagsReview()) },
            position = ListItemPosition.Bottom,
            trailingText = unreviewedTagCount.takeIf { it > 0 }?.toString()
        )
    }

    SectionHeaderV2(title = stringResource(R.string.settings_currency_section))
    CurrencySection(onNavigate = onNavigate, settingsViewModel = settingsViewModel)

    SectionHeaderV2(title = stringResource(R.string.settings_contacts_section))
    SettingsGroup {
        SettingsSwitchRow(
            icon = Icons.Default.Contacts,
            iconBgColor = teal_light,
            iconTint = teal_dark,
            title = stringResource(R.string.settings_contacts_vpa_title),
            subtitle = stringResource(R.string.settings_contacts_vpa_subtitle),
            checked = useContactsForVpa,
            onCheckedChange = { wantsOn ->
                if (wantsOn) {
                    val alreadyGranted = androidx.core.content.ContextCompat
                        .checkSelfPermission(
                            context,
                            android.Manifest.permission.READ_CONTACTS
                        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    if (alreadyGranted) {
                        settingsViewModel.setUseContactsForVpa(true)
                    } else {
                        readContactsLauncher.launch(android.Manifest.permission.READ_CONTACTS)
                    }
                } else {
                    settingsViewModel.setUseContactsForVpa(false)
                }
            },
            position = ListItemPosition.Top
        )
        SettingsNavItem(
            icon = Icons.Default.QrCode2,
            iconBgColor = teal_light,
            iconTint = teal_dark,
            title = stringResource(R.string.settings_upi_title),
            subtitle = upiId ?: stringResource(R.string.settings_upi_subtitle),
            onClick = { showUpiIdDialog = true },
            position = ListItemPosition.Bottom,
            trailingText = if (upiId == null) stringResource(R.string.settings_upi_not_set) else null
        )
    }

    if (showWhyReviewTagsDialog) {
        WhyReviewTagsDialog(onDismiss = { showWhyReviewTagsDialog = false })
    }

    if (showTagsReviewPeriodSheet) {
        SettingsChoiceSheet(
            title = stringResource(R.string.settings_tags_review_frequency_title),
            onDismiss = { showTagsReviewPeriodSheet = false },
            choices = listOf(
                SettingsChoice(
                    label = stringResource(R.string.settings_tags_review_period_day),
                    selected = tagsReviewPeriod == TagsReviewPeriod.PAST_DAY,
                    description = stringResource(R.string.settings_tags_review_period_day_desc)
                ) {
                    settingsViewModel.setTagsReviewPeriod(TagsReviewPeriod.PAST_DAY)
                },
                SettingsChoice(
                    label = stringResource(R.string.settings_tags_review_period_week),
                    selected = tagsReviewPeriod == TagsReviewPeriod.PAST_WEEK,
                    description = stringResource(R.string.settings_tags_review_period_week_desc)
                ) {
                    settingsViewModel.setTagsReviewPeriod(TagsReviewPeriod.PAST_WEEK)
                },
                SettingsChoice(
                    label = stringResource(R.string.settings_tags_review_period_month),
                    selected = tagsReviewPeriod == TagsReviewPeriod.PAST_MONTH,
                    description = stringResource(R.string.settings_tags_review_period_month_desc)
                ) {
                    settingsViewModel.setTagsReviewPeriod(TagsReviewPeriod.PAST_MONTH)
                }
            )
        )
    }

    if (showUpiIdDialog) {
        UpiIdDialog(
            initial = upiId.orEmpty(),
            allowClear = true,
            onDismiss = { showUpiIdDialog = false },
            onSave = { id ->
                val ok = id.isBlank() || UpiRequest.isValidUpiId(id)
                if (ok) {
                    settingsViewModel.setUpiId(id)
                    showUpiIdDialog = false
                }
                ok
            }
        )
    }
}

// ── Planning ──

@Composable
private fun PlanningPage(
    onNavigate: (NavKey) -> Unit,
    settingsViewModel: SettingsViewModel = hiltViewModel(),
) {
    val budgetCycleStartDay by settingsViewModel.budgetCycleStartDay.collectAsStateWithLifecycle(initialValue = 1)
    var showBudgetCycleSheet by remember { mutableStateOf(false) }

    SettingsGroup {
        // The start day changes how Home / Analytics bucket transactions too, so
        // the row and every choice say exactly which dates that means.
        SettingsNavItem(
            icon = Icons.Default.DateRange,
            iconBgColor = teal_light,
            iconTint = teal_dark,
            title = stringResource(R.string.settings_budget_cycle_title),
            subtitle = stringResource(R.string.settings_budget_cycle_current, budgetCycleRange(budgetCycleStartDay)),
            onClick = { showBudgetCycleSheet = true },
            position = ListItemPosition.Top,
            trailingText = if (BudgetCycle.isLastWorkingDay(budgetCycleStartDay)) {
                stringResource(R.string.settings_budget_cycle_last_working_day_short)
            } else {
                ordinalSuffix(budgetCycleStartDay)
            }
        )
        SettingsNavItem(
            icon = Icons.Default.AccountBalanceWallet,
            iconBgColor = green_light,
            iconTint = green_dark,
            title = stringResource(R.string.settings_budgets_title),
            subtitle = stringResource(R.string.settings_budgets_subtitle),
            onClick = { onNavigate(BudgetGroups()) },
            position = ListItemPosition.Middle
        )
        SettingsNavItem(
            icon = Icons.Default.Calculate,
            iconBgColor = indigo_light,
            iconTint = indigo_dark,
            title = stringResource(R.string.settings_financial_brain_title),
            subtitle = stringResource(R.string.settings_financial_brain_subtitle),
            onClick = { onNavigate(com.pennywiseai.tracker.navigation.FinancialBrainEligibility) },
            position = ListItemPosition.Middle
        )
        SettingsNavItem(
            icon = Icons.Default.Tune,
            iconBgColor = teal_light,
            iconTint = teal_dark,
            title = stringResource(R.string.settings_financial_brain_config_title),
            subtitle = stringResource(R.string.settings_financial_brain_config_subtitle),
            onClick = { onNavigate(com.pennywiseai.tracker.navigation.FinancialBrainConfig()) },
            position = ListItemPosition.Middle
        )
        SettingsNavItem(
            icon = Icons.Default.Subscriptions,
            iconBgColor = pink_light,
            iconTint = pink_dark,
            title = stringResource(R.string.subscriptions_title),
            subtitle = stringResource(R.string.settings_subscriptions_subtitle),
            onClick = { onNavigate(Subscriptions) },
            position = ListItemPosition.Middle
        )
        SettingsNavItem(
            icon = Icons.Default.EventRepeat,
            iconBgColor = green_light,
            iconTint = green_dark,
            title = stringResource(R.string.settings_recurring_title),
            subtitle = stringResource(R.string.settings_recurring_subtitle),
            onClick = { onNavigate(RecurringTransactions) },
            position = ListItemPosition.Middle
        )
        SettingsNavItem(
            icon = Icons.Default.SwapHoriz,
            iconBgColor = amber_light,
            iconTint = amber_dark,
            title = stringResource(R.string.settings_loans_title),
            subtitle = stringResource(R.string.settings_loans_subtitle),
            onClick = { onNavigate(Loans) },
            position = ListItemPosition.Middle
        )
        SettingsNavItem(
            icon = Icons.Default.Folder,
            iconBgColor = MaterialTheme.colorScheme.secondaryContainer,
            iconTint = MaterialTheme.colorScheme.onSecondaryContainer,
            title = stringResource(R.string.settings_transaction_groups_title),
            subtitle = stringResource(R.string.settings_transaction_groups_subtitle),
            onClick = { onNavigate(TransactionGroups) },
            position = ListItemPosition.Bottom
        )
    }

    if (showBudgetCycleSheet) {
        SettingsChoiceSheet(
            title = stringResource(R.string.settings_budget_cycle_title),
            body = stringResource(R.string.settings_budget_cycle_dialog_body),
            onDismiss = { showBudgetCycleSheet = false },
            choices = listOf(
                SettingsChoice(
                    label = stringResource(R.string.settings_budget_cycle_last_working_day),
                    selected = BudgetCycle.isLastWorkingDay(budgetCycleStartDay),
                    description = budgetCycleRange(BudgetCycle.LAST_WORKING_DAY),
                ) { settingsViewModel.updateBudgetCycleStartDay(BudgetCycle.LAST_WORKING_DAY) }
            ) + (BudgetCycle.MIN_START_DAY..BudgetCycle.MAX_START_DAY).map { day ->
                SettingsChoice(
                    label = ordinalSuffix(day),
                    selected = day == budgetCycleStartDay,
                    description = budgetCycleRange(day),
                ) { settingsViewModel.updateBudgetCycleStartDay(day) }
            }
        )
    }
}

/** The dates of the current cycle if it starts on [startDay], e.g. "Nov 15 – Dec 14". */
private fun budgetCycleRange(startDay: Int): String {
    val (start, end) = BudgetCycle.currentCycle(LocalDate.now(), startDay)
    val formatter = AppDates.dayMonthFormatter()
    return "${formatter.format(start)} – ${formatter.format(end)}"
}

// ── Currency ──

@Composable
private fun CurrencyPage(
    onNavigate: (NavKey) -> Unit,
    settingsViewModel: SettingsViewModel = hiltViewModel(),
) {
    CurrencySection(onNavigate = onNavigate, settingsViewModel = settingsViewModel)
}

@Composable
private fun CurrencySection(
    onNavigate: (NavKey) -> Unit,
    settingsViewModel: SettingsViewModel = hiltViewModel(),
) {
    val baseCurrency by settingsViewModel.baseCurrency.collectAsStateWithLifecycle(initialValue = "")
    val budgetConversionPrompt by settingsViewModel.budgetConversionPrompt.collectAsStateWithLifecycle()
    val unifiedCurrencyMode by settingsViewModel.unifiedCurrencyMode.collectAsStateWithLifecycle(initialValue = false)
    val displayCurrency by settingsViewModel.displayCurrency.collectAsStateWithLifecycle(initialValue = "")
    val availableCurrencies by settingsViewModel.availableCurrencies.collectAsStateWithLifecycle()
    val accounts by settingsViewModel.accounts.collectAsStateWithLifecycle()
    val mainAccountKey by settingsViewModel.mainAccountKey.collectAsStateWithLifecycle()
    var showMainAccountSheet by remember { mutableStateOf(false) }
    var showDefaultCurrencySheet by remember { mutableStateOf(false) }
    var showDisplayCurrencySheet by remember { mutableStateOf(false) }

    fun accountKey(account: AccountBalanceEntity) = "${account.bankName}_${account.accountLast4}"
    fun accountLabel(account: AccountBalanceEntity) = AccountBalanceEntity.accountLabel(
        account.alias?.takeIf { it.isNotBlank() } ?: account.bankName,
        account.accountLast4
    )
    fun currencyLabel(currency: String) = "${CurrencyFormatter.getCurrencySymbol(currency)} $currency"

    SettingsGroup {
        // Main account → sets the default currency (unless explicitly chosen below).
        if (accounts.isNotEmpty()) {
            SettingsNavItem(
                icon = Icons.Default.AccountBalanceWallet,
                iconBgColor = purple_light,
                iconTint = purple_dark,
                title = stringResource(R.string.settings_main_account_title),
                subtitle = stringResource(R.string.settings_main_account_subtitle),
                onClick = { showMainAccountSheet = true },
                position = ListItemPosition.Top,
                trailingText = accounts.firstOrNull { accountKey(it) == mainAccountKey }?.let { accountLabel(it) }
                    ?: stringResource(R.string.settings_main_account_not_set)
            )
        }
        SettingsNavItem(
            icon = Icons.Default.Flag,
            iconBgColor = indigo_light,
            iconTint = indigo_dark,
            title = stringResource(R.string.settings_default_currency_title),
            subtitle = stringResource(R.string.settings_default_currency_subtitle),
            onClick = { showDefaultCurrencySheet = true },
            position = if (accounts.isNotEmpty()) ListItemPosition.Middle else ListItemPosition.Top,
            trailingText = currencyLabel(baseCurrency)
        )
        SettingsSwitchRow(
            icon = Icons.Default.CurrencyExchange,
            iconBgColor = green_light,
            iconTint = green_dark,
            title = stringResource(R.string.settings_unified_currency_title),
            subtitle = stringResource(R.string.settings_unified_currency_subtitle),
            checked = unifiedCurrencyMode,
            onCheckedChange = { settingsViewModel.setUnifiedCurrencyMode(it) },
            position = ListItemPosition.Middle
        )
        AnimatedVisibility(visible = unifiedCurrencyMode) {
            SettingsNavItem(
                icon = Icons.Default.AttachMoney,
                iconBgColor = teal_light,
                iconTint = teal_dark,
                title = stringResource(R.string.settings_display_currency_title),
                subtitle = stringResource(R.string.settings_display_currency_subtitle),
                onClick = { showDisplayCurrencySheet = true },
                position = ListItemPosition.Middle,
                trailingText = currencyLabel(displayCurrency)
            )
        }
        SettingsNavItem(
            icon = Icons.Default.SwapHoriz,
            iconBgColor = blue_light,
            iconTint = blue_dark,
            title = stringResource(R.string.settings_exchange_rates_title),
            subtitle = stringResource(R.string.settings_exchange_rates_subtitle),
            onClick = { onNavigate(ExchangeRates) },
            position = ListItemPosition.Bottom
        )
    }

    if (showMainAccountSheet) {
        SettingsChoiceSheet(
            title = stringResource(R.string.settings_main_account_title),
            onDismiss = { showMainAccountSheet = false },
            choices = accounts.map { account ->
                SettingsChoice(accountLabel(account), accountKey(account) == mainAccountKey) {
                    settingsViewModel.setMainAccount(account)
                }
            }
        )
    }
    if (showDefaultCurrencySheet) {
        SettingsChoiceSheet(
            title = stringResource(R.string.settings_default_currency_title),
            onDismiss = { showDefaultCurrencySheet = false },
            choices = availableCurrencies.map { currency ->
                SettingsChoice(currencyLabel(currency), currency == baseCurrency) {
                    settingsViewModel.updateBaseCurrency(currency)
                }
            }
        )
    }
    if (showDisplayCurrencySheet) {
        SettingsChoiceSheet(
            title = stringResource(R.string.settings_display_currency_title),
            onDismiss = { showDisplayCurrencySheet = false },
            choices = availableCurrencies.map { currency ->
                SettingsChoice(currencyLabel(currency), currency == displayCurrency) {
                    settingsViewModel.setDisplayCurrency(currency)
                }
            }
        )
    }

    // Budget conversion question: only asked while the user is still here. Back
    // from Budgets it would convert limits they've since entered in the new
    // currency. A rotation isn't leaving, the ViewModel carries it across.
    val activity = androidx.activity.compose.LocalActivity.current
    DisposableEffect(settingsViewModel) {
        onDispose {
            if (activity?.isChangingConfigurations != true) settingsViewModel.dropBudgetConversion()
        }
    }
    budgetConversionPrompt?.let { prompt ->
        // Isolated: a Latin "1 INR = 84 JOD" reads in order inside Arabic text.
        val rate = "⁦1 ${prompt.from} = ${prompt.rate.round(java.math.MathContext(4)).toPlainString()} ${prompt.to}⁩"
        AlertDialog(
            onDismissRequest = { settingsViewModel.resolveBudgetConversion(convert = false) },
            title = { Text(stringResource(R.string.settings_budget_convert_title)) },
            text = { Text(stringResource(R.string.settings_budget_convert_message, prompt.from, prompt.to, rate)) },
            confirmButton = {
                TextButton(onClick = { settingsViewModel.resolveBudgetConversion(convert = true) }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.settings_budget_convert_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { settingsViewModel.resolveBudgetConversion(convert = false) }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.settings_budget_convert_keep))
                }
            }
        )
    }
}

// ── Language & formats ──

@Composable
private fun FormatsPage(settingsViewModel: SettingsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val numberFormatStyle by settingsViewModel.numberFormatStyle.collectAsStateWithLifecycle(initialValue = NumberFormatStyle.AUTO)
    val dateFormatStyle by settingsViewModel.dateFormatStyle.collectAsStateWithLifecycle(initialValue = DateFormatStyle.AUTO)
    var showNumberFormatSheet by remember { mutableStateOf(false) }
    var showDateFormatSheet by remember { mutableStateOf(false) }
    val hasPerAppLanguage = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    SettingsGroup {
        SettingsNavItem(
            icon = Icons.Default.Language,
            iconBgColor = orange_light,
            iconTint = orange_dark,
            title = stringResource(R.string.settings_language_title),
            subtitle = stringResource(
                if (hasPerAppLanguage) R.string.settings_language_subtitle else R.string.settings_language_subtitle_device
            ),
            onClick = {
                // Per-app language is a system screen on Android 13+; older
                // versions follow the device language, so open that instead.
                context.startActivity(
                    if (hasPerAppLanguage) {
                        Intent(Settings.ACTION_APP_LOCALE_SETTINGS)
                            .setData(Uri.fromParts("package", context.packageName, null))
                    } else {
                        Intent(Settings.ACTION_LOCALE_SETTINGS)
                    }
                )
            },
            position = ListItemPosition.Top
        )
        SettingsNavItem(
            icon = Icons.Default.Numbers,
            iconBgColor = green_light,
            iconTint = green_dark,
            title = stringResource(R.string.settings_number_format_title),
            subtitle = stringResource(R.string.settings_number_format_subtitle),
            onClick = { showNumberFormatSheet = true },
            position = ListItemPosition.Middle,
            trailingText = numberFormatStyleLabel(numberFormatStyle)
        )
        SettingsNavItem(
            icon = Icons.Default.CalendarMonth,
            iconBgColor = green_light,
            iconTint = green_dark,
            title = stringResource(R.string.settings_date_format_title),
            subtitle = stringResource(R.string.settings_date_format_subtitle),
            onClick = { showDateFormatSheet = true },
            position = ListItemPosition.Bottom,
            trailingText = dateFormatStyleLabel(dateFormatStyle)
        )
    }

    if (showNumberFormatSheet) {
        SettingsChoiceSheet(
            title = stringResource(R.string.settings_number_format_title),
            onDismiss = { showNumberFormatSheet = false },
            choices = NumberFormatStyle.entries.map { style ->
                SettingsChoice(numberFormatStyleLabel(style), style == numberFormatStyle, numberFormatStyleExample(style)) {
                    settingsViewModel.updateNumberFormatStyle(style)
                }
            }
        )
    }
    if (showDateFormatSheet) {
        SettingsChoiceSheet(
            title = stringResource(R.string.settings_date_format_title),
            onDismiss = { showDateFormatSheet = false },
            choices = DateFormatStyle.entries.map { style ->
                SettingsChoice(dateFormatStyleLabel(style), style == dateFormatStyle, dateFormatStyleExample(style)) {
                    settingsViewModel.updateDateFormatStyle(style)
                }
            }
        )
    }
}

// Each option is named by what it looks like today; only Auto needs a word.
@Composable
private fun dateFormatStyleLabel(style: DateFormatStyle): String =
    if (style == DateFormatStyle.AUTO) stringResource(R.string.settings_number_format_auto)
    else AppDates.dateFormatter(style = style).format(LocalDate.now())

@Composable
private fun dateFormatStyleExample(style: DateFormatStyle): String {
    val today = LocalDate.now()
    val short = AppDates.dayMonthFormatter(style = style).format(today)
    return if (style == DateFormatStyle.AUTO) "${AppDates.dateFormatter(style = style).format(today)} · $short" else short
}

@Composable
private fun numberFormatStyleLabel(style: NumberFormatStyle): String = stringResource(
    when (style) {
        NumberFormatStyle.AUTO -> R.string.settings_number_format_auto
        NumberFormatStyle.INDIAN -> R.string.settings_number_format_indian
        NumberFormatStyle.INTERNATIONAL -> R.string.settings_number_format_international
    }
)

@Composable
private fun numberFormatStyleExample(style: NumberFormatStyle): String = stringResource(
    when (style) {
        NumberFormatStyle.AUTO -> R.string.settings_number_format_auto_example
        NumberFormatStyle.INDIAN -> R.string.settings_number_format_indian_example
        NumberFormatStyle.INTERNATIONAL -> R.string.settings_number_format_international_example
    }
)

// ── Notifications ──

@Composable
private fun NotificationsPage(
    onNavigate: (NavKey) -> Unit,
    settingsViewModel: SettingsViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val dailySummaryEnabled by settingsViewModel.dailySummaryEnabled.collectAsStateWithLifecycle(initialValue = DAILY_SUMMARY_DEFAULT)
    val goalProgressEnabled by settingsViewModel.goalProgressNotificationEnabled.collectAsStateWithLifecycle(initialValue = false)
    val budgetThresholdAlertEnabled by settingsViewModel.budgetThresholdAlertEnabled.collectAsStateWithLifecycle(initialValue = false)
    val budgetThresholdPercent by settingsViewModel.budgetThresholdPercent.collectAsStateWithLifecycle(initialValue = 80)
    var showSafeBudgetLevelSheet by remember { mutableStateOf(false) }

    var pendingNotificationAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            pendingNotificationAction?.invoke()
        } else {
            Toast.makeText(context, R.string.settings_notifications_need_permission, Toast.LENGTH_LONG).show()
        }
        pendingNotificationAction = null
    }

    fun executeWithNotificationPermission(action: () -> Unit) {
        val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            pendingNotificationAction = action
            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            action()
        }
    }

    SettingsGroup {
        SettingsSwitchRow(
            icon = Icons.Default.Schedule,
            iconBgColor = indigo_light,
            iconTint = indigo_dark,
            title = stringResource(R.string.settings_daily_summary_title),
            subtitle = stringResource(R.string.settings_daily_summary_subtitle),
            checked = dailySummaryEnabled,
            onCheckedChange = { enabled ->
                if (enabled) {
                    executeWithNotificationPermission {
                        settingsViewModel.setDailySummaryEnabled(true)
                    }
                } else {
                    settingsViewModel.setDailySummaryEnabled(false)
                }
            },
            position = ListItemPosition.Top
        )
        SettingsSwitchRow(
            icon = Icons.Default.Flag,
            iconBgColor = green_light,
            iconTint = green_dark,
            title = stringResource(R.string.settings_goal_progress_title),
            subtitle = stringResource(R.string.settings_goal_progress_subtitle),
            checked = goalProgressEnabled,
            onCheckedChange = { enabled ->
                if (enabled) {
                    executeWithNotificationPermission {
                        settingsViewModel.setGoalProgressNotificationEnabled(true)
                    }
                } else {
                    settingsViewModel.setGoalProgressNotificationEnabled(false)
                }
            },
            position = ListItemPosition.Middle
        )
        SettingsSwitchRow(
            icon = Icons.Default.NotificationsActive,
            iconBgColor = amber_light,
            iconTint = amber_dark,
            title = stringResource(R.string.settings_budget_threshold_title),
            subtitle = stringResource(R.string.settings_budget_threshold_subtitle),
            checked = budgetThresholdAlertEnabled,
            onCheckedChange = { enabled ->
                if (enabled) {
                    executeWithNotificationPermission {
                        settingsViewModel.setBudgetThresholdAlertEnabled(true)
                    }
                } else {
                    settingsViewModel.setBudgetThresholdAlertEnabled(false)
                }
            },
            position = ListItemPosition.Middle
        )
        if (budgetThresholdAlertEnabled) {
            SettingsNavItem(
                icon = Icons.Default.Tune,
                iconBgColor = purple_light,
                iconTint = purple_dark,
                title = stringResource(R.string.settings_safe_budget_level_title),
                subtitle = stringResource(R.string.settings_safe_budget_level_subtitle, budgetThresholdPercent),
                onClick = { showSafeBudgetLevelSheet = true },
                position = ListItemPosition.Middle,
                trailingText = "$budgetThresholdPercent%"
            )
        }
        SettingsNavItem(
            icon = Icons.Default.AutoAwesome,
            iconBgColor = amber_light,
            iconTint = amber_dark,
            title = stringResource(R.string.settings_financial_brain_alerts_title),
            subtitle = stringResource(R.string.settings_financial_brain_alerts_subtitle),
            onClick = { onNavigate(com.pennywiseai.tracker.navigation.FinancialBrainConfig(scrollToAlerts = true)) },
            position = ListItemPosition.Middle
        )
        SettingsNavItem(
            icon = Icons.Default.Tune,
            iconBgColor = indigo_light,
            iconTint = indigo_dark,
            title = stringResource(R.string.settings_notification_types_title),
            subtitle = stringResource(R.string.settings_notification_types_subtitle),
            onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                )
            },
            position = ListItemPosition.Bottom,
            trailingIcon = Icons.AutoMirrored.Filled.OpenInNew
        )
    }

    if (showSafeBudgetLevelSheet) {
        val levels = listOf(50, 60, 70, 75, 80, 85, 90, 95)
        SettingsChoiceSheet(
            title = stringResource(R.string.settings_safe_budget_level_sheet_title),
            body = stringResource(R.string.settings_safe_budget_level_sheet_body),
            onDismiss = { showSafeBudgetLevelSheet = false },
            choices = levels.map { pct ->
                SettingsChoice(
                    label = "$pct%",
                    selected = pct == budgetThresholdPercent,
                    description = if (pct == 80) stringResource(R.string.settings_safe_budget_level_default) else null
                ) {
                    settingsViewModel.setBudgetThresholdPercent(pct)
                }
            }
        )
    }
}

// ── Security ──

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SecurityPage(
    appLockViewModel: AppLockViewModel = hiltViewModel(),
    shakeToHideViewModel: ShakeToHideViewModel = hiltViewModel(),
    settingsViewModel: SettingsViewModel = hiltViewModel(),
    highlightLockSetting: Boolean = false,
    highlightAppLock: Boolean = false
) {
    val context = LocalContext.current
    val activity = remember(context) { (context as? FragmentActivity) ?: context.findFragmentActivity() }
    val appLockUiState by appLockViewModel.uiState.collectAsStateWithLifecycle()
    val shakeToHideEnabled by shakeToHideViewModel.enabled.collectAsStateWithLifecycle()
    val antiTheftSensitivity by shakeToHideViewModel.sensitivity.collectAsStateWithLifecycle()
    val isIncomeHiddenByDefault by settingsViewModel.isIncomeHiddenByDefault.collectAsStateWithLifecycle(false)
    var showTimeoutSheet by remember { mutableStateOf(false) }
    var showSensitivitySheet by remember { mutableStateOf(false) }
    var showUnlockMethodSheet by remember { mutableStateOf(false) }
    var showSetPinSheet by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()

    var activeHighlightIncomeLock by remember { mutableStateOf(highlightLockSetting) }
    var activeHighlightAppLock by remember { mutableStateOf(highlightAppLock) }
    val incomeLockRequester = remember { BringIntoViewRequester() }
    val appLockRequester = remember { BringIntoViewRequester() }

    LaunchedEffect(highlightLockSetting, highlightAppLock) {
        if (highlightLockSetting) {
            activeHighlightIncomeLock = true
            incomeLockRequester.bringIntoView()
            delay(3000.milliseconds)
            activeHighlightIncomeLock = false
        } else if (highlightAppLock) {
            activeHighlightAppLock = true
            appLockRequester.bringIntoView()
            delay(3000.milliseconds)
            activeHighlightAppLock = false
        }
    }

    SettingsGroup {
        HighlightableSettingRow(
            isHighlighted = activeHighlightAppLock,
            bringIntoViewRequester = appLockRequester
        ) {
            SettingsSwitchRow(
                icon = Icons.Default.Lock,
                iconBgColor = red_light,
                iconTint = red_dark,
                title = stringResource(R.string.settings_app_lock_title),
                subtitle = if (appLockUiState.canUseBiometric) {
                    stringResource(R.string.settings_app_lock_subtitle)
                } else {
                    appLockUiState.biometricCapability.errorMessageRes?.let { stringResource(it) }.orEmpty()
                },
                checked = appLockUiState.isLockEnabled,
                onCheckedChange = { enable ->
                    if (enable) {
                        appLockViewModel.setAppLockEnabled(true)
                    } else {
                        activity?.let { act ->
                            appLockViewModel.disableAppLockWithAuth(act)
                        }
                    }
                },
                // Turning it off always works, even after the screen lock was removed.
                enabled = appLockUiState.canUseBiometric || appLockUiState.isLockEnabled,
                position = ListItemPosition.Top
            )
        }
        AnimatedVisibility(visible = appLockUiState.isLockEnabled) {
            SettingsNavItem(
                icon = Icons.Default.Timer,
                iconBgColor = pink_light,
                iconTint = pink_dark,
                title = stringResource(R.string.settings_lock_timeout_title),
                subtitle = when (appLockUiState.timeoutMinutes) {
                    0 -> stringResource(R.string.settings_lock_timeout_immediately_subtitle)
                    else -> pluralStringResource(
                        R.plurals.settings_lock_timeout_after_minutes,
                        appLockUiState.timeoutMinutes,
                        appLockUiState.timeoutMinutes
                    )
                },
                onClick = { showTimeoutSheet = true },
                position = ListItemPosition.Middle
            )
        }
        HighlightableSettingRow(
            isHighlighted = activeHighlightIncomeLock,
            bringIntoViewRequester = incomeLockRequester
        ) {
            SettingsSwitchRow(
                icon = Icons.Default.VisibilityOff,
                iconBgColor = purple_light,
                iconTint = purple_dark,
                title = stringResource(R.string.settings_hide_income_by_default_title),
                subtitle = stringResource(R.string.settings_hide_income_by_default_subtitle),
                checked = isIncomeHiddenByDefault,
                onCheckedChange = { enable ->
                    if (enable) {
                        settingsViewModel.updateIsIncomeHiddenByDefault(true)
                    } else {
                        activity?.let { act ->
                            settingsViewModel.disableIncomeLockWithAuth(act)
                        }
                    }
                },
                position = if (isIncomeHiddenByDefault) ListItemPosition.Middle else ListItemPosition.Bottom
            )
        }
        AnimatedVisibility(visible = isIncomeHiddenByDefault) {
            Column {
                SettingsNavItem(
                    icon = Icons.Default.Security,
                    iconBgColor = blue_light,
                    iconTint = blue_dark,
                    title = stringResource(R.string.settings_unlock_method_title),
                    subtitle = if (appLockUiState.authMethod == AuthMethod.CUSTOM_PIN) {
                        stringResource(R.string.settings_unlock_method_custom_pin, appLockUiState.customPinLength)
                    } else {
                        stringResource(R.string.settings_unlock_method_device)
                    },
                    onClick = { showUnlockMethodSheet = true },
                    position = ListItemPosition.Middle
                )
                if (appLockUiState.authMethod == AuthMethod.CUSTOM_PIN) {
                    SettingsNavItem(
                        icon = Icons.Default.Pin,
                        iconBgColor = purple_light,
                        iconTint = purple_dark,
                        title = stringResource(R.string.settings_change_custom_pin_title),
                        subtitle = stringResource(R.string.settings_change_custom_pin_subtitle),
                        onClick = { showSetPinSheet = true },
                        position = ListItemPosition.Middle
                    )
                }
                SettingsSwitchRow(
                    icon = Icons.Default.Vibration,
                    iconBgColor = teal_light,
                    iconTint = teal_dark,
                    title = stringResource(R.string.settings_shake_to_hide_title),
                    subtitle = stringResource(R.string.settings_shake_to_hide_subtitle),
                    checked = shakeToHideEnabled,
                    onCheckedChange = { shakeToHideViewModel.setEnabled(it) },
                    position = if (shakeToHideEnabled) ListItemPosition.Middle else ListItemPosition.Bottom
                )
                if (shakeToHideEnabled) {
                    SettingsNavItem(
                        icon = Icons.Default.Tune,
                        iconBgColor = teal_light,
                        iconTint = teal_dark,
                        title = stringResource(R.string.settings_anti_theft_sensitivity_title),
                        subtitle = if (antiTheftSensitivity == AntiTheftSensitivity.SENSITIVE) {
                            stringResource(R.string.settings_anti_theft_sensitivity_sensitive)
                        } else {
                            stringResource(R.string.settings_anti_theft_sensitivity_standard)
                        },
                        onClick = { showSensitivitySheet = true },
                        position = ListItemPosition.Bottom
                    )
                }
            }
        }
    }

    if (showSensitivitySheet) {
        SettingsChoiceSheet(
            title = stringResource(R.string.settings_anti_theft_sensitivity_title),
            body = stringResource(R.string.settings_anti_theft_sensitivity_dialog_body),
            onDismiss = { showSensitivitySheet = false },
            choices = listOf(
                AntiTheftSensitivity.SENSITIVE to stringResource(R.string.settings_anti_theft_sensitivity_sensitive),
                AntiTheftSensitivity.STANDARD to stringResource(R.string.settings_anti_theft_sensitivity_standard)
            ).map { (sensitivityOption, label) ->
                SettingsChoice(
                    label = label,
                    selected = antiTheftSensitivity == sensitivityOption,
                ) {
                    shakeToHideViewModel.setSensitivity(sensitivityOption)
                }
            }
        )
    }

    if (showTimeoutSheet) {
        SettingsChoiceSheet(
            title = stringResource(R.string.settings_lock_timeout_title),
            body = stringResource(R.string.settings_lock_timeout_dialog_body),
            onDismiss = { showTimeoutSheet = false },
            choices = listOf(0, 1, 5, 15).map { minutes ->
                SettingsChoice(
                    label = if (minutes == 0) stringResource(R.string.settings_lock_timeout_option_immediately)
                        else pluralStringResource(R.plurals.settings_lock_timeout_option_minutes, minutes, minutes),
                    selected = appLockUiState.timeoutMinutes == minutes,
                ) { appLockViewModel.setTimeoutMinutes(minutes) }
            }
        )
    }

    if (showUnlockMethodSheet) {
        SettingsChoiceSheet(
            title = stringResource(R.string.settings_unlock_method_title),
            body = stringResource(R.string.settings_unlock_method_body),
            onDismiss = { showUnlockMethodSheet = false },
            choices = listOf(
                SettingsChoice(
                    label = stringResource(R.string.settings_unlock_method_device),
                    selected = appLockUiState.authMethod == AuthMethod.DEVICE_CREDENTIAL
                ) {
                    if (appLockUiState.authMethod != AuthMethod.DEVICE_CREDENTIAL) {
                        showUnlockMethodSheet = false
                        activity?.let { act ->
                            appLockViewModel.appAuthManager.authenticate(
                                activity = act,
                                title = context.getString(R.string.settings_unlock_method_title),
                                subtitle = context.getString(R.string.settings_unlock_method_verify),
                                onSuccess = {
                                    coroutineScope.launch {
                                        appLockViewModel.appAuthManager.setAuthMethod(AuthMethod.DEVICE_CREDENTIAL)
                                        appLockViewModel.appAuthManager.clearCustomPin()
                                    }
                                }
                            )
                        }
                    } else {
                        showUnlockMethodSheet = false
                    }
                },
                SettingsChoice(
                    label = stringResource(R.string.settings_unlock_method_custom_pin_choice),
                    selected = appLockUiState.authMethod == AuthMethod.CUSTOM_PIN
                ) {
                    if (appLockUiState.authMethod != AuthMethod.CUSTOM_PIN) {
                        showUnlockMethodSheet = false
                        activity?.let { act ->
                            appLockViewModel.appAuthManager.authenticate(
                                activity = act,
                                title = context.getString(R.string.settings_unlock_method_title),
                                subtitle = context.getString(R.string.settings_unlock_method_verify),
                                onSuccess = {
                                    showSetPinSheet = true
                                }
                            )
                        }
                    } else {
                        showUnlockMethodSheet = false
                    }
                }
            )
        )
    }

    if (showSetPinSheet) {
        SetCustomPinSheet(
            appAuthManager = appLockViewModel.appAuthManager,
            onPinSetSuccess = {
                coroutineScope.launch {
                    appLockViewModel.appAuthManager.setAuthMethod(AuthMethod.CUSTOM_PIN)
                }
                showSetPinSheet = false
            },
            onDismiss = { showSetPinSheet = false }
        )
    }
}

// ── Data Management ──

@Composable
private fun DataPage(
    onNavigate: (NavKey) -> Unit,
    settingsViewModel: SettingsViewModel = hiltViewModel(),
    appLockViewModel: AppLockViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val activity = remember(context) { (context as? FragmentActivity) ?: context.findFragmentActivity() }
    val appLockUiState by appLockViewModel.uiState.collectAsStateWithLifecycle()
    val isIncomeHiddenByDefault by settingsViewModel.isIncomeHiddenByDefault.collectAsStateWithLifecycle(false)
    val isProEntitled by settingsViewModel.isProEntitled.collectAsStateWithLifecycle()
    val importExportMessage by settingsViewModel.importExportMessage.collectAsStateWithLifecycle()
    val isBackupOperationInProgress by settingsViewModel.isBackupOperationInProgress.collectAsStateWithLifecycle()
    val backupOperationStatusText by settingsViewModel.backupOperationStatusText.collectAsStateWithLifecycle()
    val exportedBackupFile by settingsViewModel.exportedBackupFile.collectAsStateWithLifecycle()
    val exportSkippedReceipts by settingsViewModel.exportSkippedReceipts.collectAsStateWithLifecycle()
    val deleteAllTransactionsCount by settingsViewModel.deleteAllTransactionsCount.collectAsStateWithLifecycle()
    val isDeletingAllTransactions by settingsViewModel.isDeletingAllTransactions.collectAsStateWithLifecycle()
    val deleteAllTransactionsResult by settingsViewModel.deleteAllTransactionsResult.collectAsStateWithLifecycle()
    val exportIncludeReceipts by settingsViewModel.exportIncludeReceipts.collectAsStateWithLifecycle(initialValue = true)
    val isAutomationIntegrationEnabled by settingsViewModel.isAutomationIntegrationEnabled.collectAsStateWithLifecycle(initialValue = false)
    val automationSecretKey by settingsViewModel.automationSecretKey.collectAsStateWithLifecycle(initialValue = "")
    var showSecretKeyDialog by remember { mutableStateOf(false) }
    var showUpgradeSheet by remember { mutableStateOf(false) }
    var showExportOptionsDialog by remember { mutableStateOf(false) }
    val backupPassphrase by settingsViewModel.backupPassphrase.collectAsStateWithLifecycle(initialValue = null)
    val isGoogleDriveConnected by settingsViewModel.isGoogleDriveConnected.collectAsStateWithLifecycle()
    val googleDriveEmail by settingsViewModel.googleDriveEmail.collectAsStateWithLifecycle()
    val googleDriveCustomClientId by settingsViewModel.googleDriveCustomClientId.collectAsStateWithLifecycle()
    val googleDriveDefaultClientId = settingsViewModel.googleDriveDefaultClientId
    val emailConnection by settingsViewModel.emailConnectionSummary.collectAsStateWithLifecycle()
    var showGoogleDriveDialog by remember { mutableStateOf(false) }
    var showExportFormatChoiceDialog by remember { mutableStateOf(false) }
    var showBeancountPassphraseDialog by remember { mutableStateOf(false) }
    val isPassphrasePromptVisible by settingsViewModel.isPassphrasePromptVisible.collectAsStateWithLifecycle()
    val isInvalidPassphraseAttempt by settingsViewModel.isInvalidPassphraseAttempt.collectAsStateWithLifecycle()
    val showSetPassphraseOnExportDialog by settingsViewModel.showSetPassphraseOnExportDialog.collectAsStateWithLifecycle()
    var showPassphraseConfigDialog by remember { mutableStateOf(false) }
    var pendingGoogleDriveUploadAfterConnect by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(isGoogleDriveConnected) {
        if (isGoogleDriveConnected && pendingGoogleDriveUploadAfterConnect) {
            pendingGoogleDriveUploadAfterConnect = false
            showExportOptionsDialog = false
            val file = exportedBackupFile
            if (file != null) {
                val timestamp = java.time.LocalDateTime.now().format(
                    java.time.format.DateTimeFormatter.ofPattern("yyyy_MM_dd_HHmmss")
                )
                val isBeancountGpg = file.name.endsWith(".gpg")
                val isBeancountPlain = file.name.endsWith(".bean")
                val isBeancountZip = file.name.endsWith(".zip")
                val fileName = when {
                    isBeancountGpg -> "${com.pennywiseai.tracker.core.Constants.Brand.BEANCOUNT_FILE_PREFIX}_$timestamp.bean.gpg"
                    isBeancountPlain -> "${com.pennywiseai.tracker.core.Constants.Brand.BEANCOUNT_FILE_PREFIX}_$timestamp.bean"
                    isBeancountZip -> "${com.pennywiseai.tracker.core.Constants.Brand.BEANCOUNT_FILE_PREFIX}_$timestamp.zip"
                    else -> "${com.pennywiseai.tracker.core.Constants.Brand.BACKUP_FILE_PREFIX}_$timestamp.${com.pennywiseai.tracker.core.Constants.Brand.BACKUP_EXTENSION}"
                }
                settingsViewModel.uploadBackupToGoogleDrive(file, fileName)
            }
        }
    }

    // File picker for import (auto-detects PennyWise backup or Beancount ledger)
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
        onResult = { uri ->
            uri?.let {
                settingsViewModel.handleImportUri(it) { reviewKey ->
                    onNavigate(reviewKey)
                }
            }
        }
    )

    // File picker for CSV transaction import
    val csvImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
        onResult = { uri ->
            uri?.let {
                settingsViewModel.importCsv(it)
            }
        }
    )

    // File saver for export
    val exportSaveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
        onResult = { uri ->
            uri?.let {
                settingsViewModel.saveBackupToFile(it)
            }
        }
    )



    val isDataLocked = AmountPrivacy.isDataProtectedAndLocked(isIncomeHiddenByDefault)

    fun withSecurityCheck(action: () -> Unit) {
        if (AmountPrivacy.isDataProtectedAndLocked(isIncomeHiddenByDefault)) {
            activity?.let { act ->
                val authCall = if (!isIncomeHiddenByDefault) {
                    settingsViewModel.appAuthManager::authenticateDeviceCredential
                } else {
                    settingsViewModel.appAuthManager::authenticate
                }
                authCall(
                    act,
                    "Unlock Data & Backup",
                    "Authenticate to access backup and data settings",
                    "",
                    {
                        AmountPrivacy.unlockAll()
                        action()
                    },
                    {}, {}, {},
                    {
                        AmountPrivacy.unlockAll()
                        action()
                    }
                )
            }
        } else {
            action()
        }
    }

    LaunchedEffect(Unit) {
        if (AmountPrivacy.isDataProtectedAndLocked(isIncomeHiddenByDefault)) {
            activity?.let { act ->
                val authCall = if (!isIncomeHiddenByDefault) {
                    settingsViewModel.appAuthManager::authenticateDeviceCredential
                } else {
                    settingsViewModel.appAuthManager::authenticate
                }
                authCall(
                    act,
                    "Unlock Data & Backup",
                    "Authenticate to access backup and data settings",
                    "",
                    {
                        AmountPrivacy.unlockAll()
                    },
                    {}, {}, {},
                    {
                        AmountPrivacy.unlockAll()
                    }
                )
            }
        }
    }

    if (isDataLocked) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = Spacing.xl, horizontal = Spacing.md),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(36.dp)
                )
            }
            Text(
                text = "Data & Backup Locked",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Authentication is required to view, export, import, or modify your data and backup settings.",
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(Spacing.sm))
            Button(
                onClick = {
                    activity?.let { act ->
                        val authCall = if (!isIncomeHiddenByDefault) {
                            settingsViewModel.appAuthManager::authenticateDeviceCredential
                        } else {
                            settingsViewModel.appAuthManager::authenticate
                        }
                        authCall(
                            act,
                            "Unlock Data & Backup",
                            "Authenticate to access backup and data settings",
                            "",
                            {
                                AmountPrivacy.unlockAll()
                            },
                            {}, {}, {},
                            {
                                AmountPrivacy.unlockAll()
                            }
                        )
                    }
                }
            ) {
                Icon(Icons.Default.Fingerprint, contentDescription = null)
                Spacer(modifier = Modifier.width(Spacing.xs))
                Text("Unlock Data & Backup", maxLines = 1, softWrap = false)
            }
        }
    } else {
        SectionHeaderV2(title = stringResource(R.string.settings_group_backup))
        SettingsGroup {
            SettingsNavItem(
                icon = Icons.Default.Upload,
                iconBgColor = blue_light,
                iconTint = blue_dark,
                title = stringResource(R.string.settings_export_data_title),
                subtitle = stringResource(R.string.settings_export_data_subtitle),
                onClick = { withSecurityCheck { showExportFormatChoiceDialog = true } },
                position = ListItemPosition.Top
            )
            SettingsSwitchRow(
                icon = Icons.Default.Receipt,
                iconBgColor = blue_light,
                iconTint = blue_dark,
                title = stringResource(R.string.settings_export_include_receipts_title),
                subtitle = stringResource(R.string.settings_export_include_receipts_subtitle),
                checked = exportIncludeReceipts,
                onCheckedChange = { checked -> withSecurityCheck { settingsViewModel.setExportIncludeReceipts(checked) } },
                position = ListItemPosition.Middle
            )
            SettingsNavItem(
                icon = Icons.Default.Lock,
                iconBgColor = purple_light,
                iconTint = purple_dark,
                title = stringResource(R.string.settings_backup_passphrase_title),
                subtitle = if (!backupPassphrase.isNullOrBlank()) {
                    stringResource(R.string.settings_backup_passphrase_configured)
                } else {
                    stringResource(R.string.settings_backup_passphrase_none)
                },
                onClick = { withSecurityCheck { showPassphraseConfigDialog = true } },
                position = ListItemPosition.Middle
            )
            SettingsNavItem(
                icon = Icons.Default.Download,
                iconBgColor = cyan_light,
                iconTint = cyan_dark,
                title = stringResource(R.string.settings_import_data_title),
                subtitle = stringResource(R.string.settings_import_data_subtitle),
                onClick = { withSecurityCheck { importLauncher.launch("*/*") } },
                position = ListItemPosition.Bottom
            )
        }

        SectionHeaderV2(title = stringResource(R.string.settings_group_auto_backup))
        SettingsGroup {
            SettingsNavItem(
                icon = Icons.Default.CloudSync,
                iconBgColor = purple_light,
                iconTint = purple_dark,
                title = stringResource(R.string.settings_automated_backup_profiles_title),
                subtitle = stringResource(R.string.settings_automated_backup_profiles_subtitle),
                onClick = {
                    withSecurityCheck {
                        if (isProEntitled) {
                            onNavigate(BackupProfiles)
                        } else {
                            showUpgradeSheet = true
                        }
                    }
                },
                position = ListItemPosition.Top
            )
            SettingsNavItem(
                icon = Icons.Default.Cloud,
                iconBgColor = if (isGoogleDriveConnected) blue_light else grey_light,
                iconTint = if (isGoogleDriveConnected) blue_dark else grey_dark,
                title = stringResource(R.string.settings_google_drive_title),
                subtitle = when {
                    isGoogleDriveConnected -> stringResource(R.string.settings_google_drive_connected, googleDriveEmail ?: "")
                    else -> stringResource(R.string.settings_google_drive_not_connected)
                },
                onClick = { withSecurityCheck { showGoogleDriveDialog = true } },
                position = ListItemPosition.Bottom
            )
        }

        SectionHeaderV2(title = stringResource(R.string.settings_group_import))
        SettingsGroup {
            SettingsNavItem(
                icon = Icons.Default.Description,
                iconBgColor = indigo_light,
                iconTint = indigo_dark,
                title = stringResource(R.string.settings_import_statement_title),
                subtitle = stringResource(R.string.settings_import_statement_subtitle),
                onClick = { withSecurityCheck { onNavigate(ImportStatement) } },
                position = ListItemPosition.Top
            )
            SettingsNavItem(
                icon = Icons.Default.Download,
                iconBgColor = cyan_light,
                iconTint = cyan_dark,
                title = stringResource(R.string.settings_import_csv_title),
                subtitle = stringResource(R.string.settings_import_csv_subtitle),
                onClick = { withSecurityCheck { csvImportLauncher.launch("*/*") } },
                position = ListItemPosition.Bottom
            )
        }

        SectionHeaderV2(title = stringResource(R.string.settings_group_automation))
        SettingsGroup {
            SettingsSwitchRow(
                icon = Icons.Default.Bolt,
                iconBgColor = purple_light,
                iconTint = purple_dark,
                title = stringResource(R.string.settings_automation_title),
                subtitle = stringResource(R.string.settings_automation_subtitle),
                checked = isAutomationIntegrationEnabled,
                onCheckedChange = { checked -> withSecurityCheck { settingsViewModel.setAutomationIntegrationEnabled(checked) } },
                position = if (isAutomationIntegrationEnabled) ListItemPosition.Top else ListItemPosition.Single
            )
            if (isAutomationIntegrationEnabled) {
                SettingsNavItem(
                    icon = Icons.Default.VpnKey,
                    iconBgColor = amber_light,
                    iconTint = amber_dark,
                    title = stringResource(R.string.settings_automation_secret_title),
                    subtitle = if (automationSecretKey.isNotBlank()) {
                        stringResource(R.string.settings_automation_secret_subtitle_set)
                    } else {
                        stringResource(R.string.settings_automation_secret_subtitle_none)
                    },
                    onClick = { withSecurityCheck { showSecretKeyDialog = true } },
                    position = ListItemPosition.Middle
                )
                SettingsNavItem(
                    icon = Icons.Default.Info,
                    iconBgColor = cyan_light,
                    iconTint = cyan_dark,
                    title = stringResource(R.string.settings_automation_guide_title),
                    subtitle = stringResource(R.string.settings_automation_guide_subtitle),
                    onClick = { withSecurityCheck { onNavigate(com.pennywiseai.tracker.navigation.AutomationGuide) } },
                    position = ListItemPosition.Bottom
                )
            }
        }

        SectionHeaderV2(title = stringResource(R.string.settings_group_danger))
        SettingsGroup {
            SettingsNavItem(
                icon = Icons.Default.DeleteForever,
                iconBgColor = red_light,
                iconTint = red_dark,
                title = stringResource(R.string.settings_delete_all_title),
                subtitle = stringResource(R.string.settings_delete_all_subtitle),
                onClick = {
                    withSecurityCheck {
                        settingsViewModel.requestDeleteAllData()
                    }
                },
                position = ListItemPosition.Single
            )
        }
    }

    // Delete-all-data confirmation. Irreversible and unbatched, so it
    // asks for the word DELETE rather than a single tap.
    deleteAllTransactionsCount?.let { count ->
        var confirmationText by rememberSaveable(count) { mutableStateOf("") }
        // The confirmation word is deliberately not translated.
        val confirmWord = "DELETE"
        val confirmed = confirmationText.trim().equals(confirmWord, ignoreCase = false)

        val emptyTextToolbar = remember {
            object : androidx.compose.ui.platform.TextToolbar {
                override val status: androidx.compose.ui.platform.TextToolbarStatus =
                    androidx.compose.ui.platform.TextToolbarStatus.Hidden
                override fun hide() {}
                override fun showMenu(
                    rect: androidx.compose.ui.geometry.Rect,
                    onCopyRequested: (() -> Unit)?,
                    onPasteRequested: (() -> Unit)?,
                    onCutRequested: (() -> Unit)?,
                    onSelectAllRequested: (() -> Unit)?
                ) {}
            }
        }

        AlertDialog(
            onDismissRequest = {
                if (!isDeletingAllTransactions) settingsViewModel.cancelDeleteAllData()
            },
            icon = {
                Icon(
                    Icons.Default.DeleteForever,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text(stringResource(R.string.settings_delete_all_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    Text(
                        stringResource(R.string.settings_delete_all_dialog_body_data)
                    )
                    Text(
                        stringResource(R.string.settings_delete_all_dialog_kept),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    CompositionLocalProvider(androidx.compose.ui.platform.LocalTextToolbar provides emptyTextToolbar) {
                        OutlinedTextField(
                            value = confirmationText,
                            onValueChange = { newValue ->
                                if (newValue.length <= confirmationText.length + 1) {
                                    confirmationText = newValue
                                }
                            },
                            singleLine = true,
                            enabled = !isDeletingAllTransactions,
                            label = { Text(stringResource(R.string.settings_delete_all_dialog_type_to_confirm, confirmWord)) },
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                keyboardType = androidx.compose.ui.text.input.KeyboardType.Password,
                                autoCorrectEnabled = false
                            ),
                            visualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        settingsViewModel.deleteAllData()
                    },
                    enabled = confirmed && !isDeletingAllTransactions,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(
                        if (isDeletingAllTransactions) stringResource(R.string.settings_delete_all_dialog_deleting)
                        else stringResource(R.string.settings_delete_all_dialog_confirm),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { settingsViewModel.cancelDeleteAllData() },
                    enabled = !isDeletingAllTransactions,
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.settings_action_cancel), maxLines = 1, softWrap = false)
                }
            }
        )
    }

    deleteAllTransactionsResult?.let { sentences ->
        AlertDialog(
            onDismissRequest = { settingsViewModel.clearDeleteAllDataResult() },
            title = { Text(stringResource(R.string.settings_delete_all_result_title)) },
            text = { Text(sentences.map { it.asString() }.joinToString(" ")) },
            confirmButton = {
                TextButton(onClick = { settingsViewModel.clearDeleteAllDataResult() }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.settings_action_ok), maxLines = 1, softWrap = false)
                }
            }
        )
    }

    // Loading indicator for backup encryption/decryption operations
    if (isBackupOperationInProgress) {
        Dialog(
            onDismissRequest = { /* non-dismissible while operation is running */ },
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
        ) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = Dimensions.Elevation.card
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = Spacing.xl, vertical = Spacing.lg),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.md)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.5.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = backupOperationStatusText ?: stringResource(R.string.settings_working_on_it),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }

    // Show import/export message only when no background operation is in progress
    if (!isBackupOperationInProgress) {
        importExportMessage?.let { message ->
            if (exportedBackupFile != null && message == UiText.Res(R.string.settings_backup_created_choose)) {
                showExportOptionsDialog = true
            } else if (message != UiText.Res(R.string.settings_importing_backup) && message != UiText.Res(R.string.settings_importing_transactions)) {
                LaunchedEffect(message) {
                    kotlinx.coroutines.delay(5000)
                    settingsViewModel.clearImportExportMessage()
                }

                AlertDialog(
                    onDismissRequest = { settingsViewModel.clearImportExportMessage() },
                    title = { Text(stringResource(R.string.settings_backup_status_title)) },
                    text = { Text(message.asString()) },
                    confirmButton = {
                        TextButton(onClick = { settingsViewModel.clearImportExportMessage() }, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.settings_action_ok))
                        }
                    }
                )
            }
        }
    }

    // Choose Export Format Dialog (PennyWise Backup vs Beancount Ledger)
    if (showExportFormatChoiceDialog) {
        AlertDialog(
            onDismissRequest = { showExportFormatChoiceDialog = false },
            icon = { Icon(Icons.Default.Upload, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text(stringResource(R.string.settings_export_format_choice_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Surface(
                        onClick = {
                            showExportFormatChoiceDialog = false
                            settingsViewModel.onExportBackupClicked()
                        },
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(Spacing.md)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Backup, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.width(Spacing.xs))
                                Text(stringResource(R.string.settings_export_format_pennywise_title), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
                            }
                            Spacer(modifier = Modifier.height(Spacing.xxs))
                            Text(
                                stringResource(R.string.settings_export_format_pennywise_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Surface(
                        onClick = {
                            showExportFormatChoiceDialog = false
                            showBeancountPassphraseDialog = true
                        },
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(Spacing.md)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.AutoMirrored.Filled.ReceiptLong, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.width(Spacing.xs))
                                Text(stringResource(R.string.settings_export_format_beancount_title), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
                            }
                            Spacer(modifier = Modifier.height(Spacing.xxs))
                            Text(
                                stringResource(R.string.settings_export_format_beancount_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showExportFormatChoiceDialog = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.settings_action_cancel), maxLines = 1, softWrap = false)
                }
            }
        )
    }

    // Beancount Export Passphrase Dialog
    if (showBeancountPassphraseDialog) {
        ProtectBackupDialog(
            format = BackupExportFormat.BEANCOUNT,
            onDismissRequest = { showBeancountPassphraseDialog = false },
            savedAppPassphrase = backupPassphrase,
            onConfirm = { pass, _, includeReceipts ->
                settingsViewModel.exportBeancount(pass, includeReceipts = includeReceipts)
                showBeancountPassphraseDialog = false
            }
        )
    }

    // Export options dialog
    if (showExportOptionsDialog && exportedBackupFile != null) {
        val timestamp = java.time.LocalDateTime.now().format(
            java.time.format.DateTimeFormatter.ofPattern("yyyy_MM_dd_HHmmss")
        )
        val isBeancountGpg = exportedBackupFile?.name?.endsWith(".gpg") == true
        val isBeancountPlain = exportedBackupFile?.name?.endsWith(".bean") == true
        val isBeancountZip = exportedBackupFile?.name?.endsWith(".zip") == true
        val fileName = when {
            isBeancountGpg -> "${com.pennywiseai.tracker.core.Constants.Brand.BEANCOUNT_FILE_PREFIX}_$timestamp.bean.gpg"
            isBeancountPlain -> "${com.pennywiseai.tracker.core.Constants.Brand.BEANCOUNT_FILE_PREFIX}_$timestamp.bean"
            isBeancountZip -> "${com.pennywiseai.tracker.core.Constants.Brand.BEANCOUNT_FILE_PREFIX}_$timestamp.zip"
            else -> "${com.pennywiseai.tracker.core.Constants.Brand.BACKUP_FILE_PREFIX}_$timestamp.${com.pennywiseai.tracker.core.Constants.Brand.BACKUP_EXTENSION}"
        }

        SaveBackupDialog(
            onDismissRequest = {
                showExportOptionsDialog = false
                pendingGoogleDriveUploadAfterConnect = false
                settingsViewModel.clearImportExportMessage()
            },
            isGoogleDriveConnected = isGoogleDriveConnected,
            googleDriveEmail = googleDriveEmail,
            onGoogleDriveClick = {
                val file = exportedBackupFile ?: return@SaveBackupDialog
                if (isGoogleDriveConnected) {
                    settingsViewModel.uploadBackupToGoogleDrive(file, fileName)
                    showExportOptionsDialog = false
                } else {
                    pendingGoogleDriveUploadAfterConnect = true
                    settingsViewModel.connectGoogleDrive(context)
                }
            },
            onSaveToFilesClick = {
                exportSaveLauncher.launch(fileName)
                showExportOptionsDialog = false
                pendingGoogleDriveUploadAfterConnect = false
                settingsViewModel.clearImportExportMessage()
            },
            onShareClick = {
                settingsViewModel.shareBackup()
                showExportOptionsDialog = false
                pendingGoogleDriveUploadAfterConnect = false
                settingsViewModel.clearImportExportMessage()
            },
            skippedReceipts = exportSkippedReceipts
        )
    }

    if (showGoogleDriveDialog) {
        var inputClientId by rememberSaveable(googleDriveCustomClientId, googleDriveDefaultClientId) {
            mutableStateOf(googleDriveCustomClientId ?: googleDriveDefaultClientId)
        }
        var showAdvancedClientId by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { showGoogleDriveDialog = false },
            icon = { Icon(Icons.Default.Cloud, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = {
                Text(if (isGoogleDriveConnected) "Google Drive Connected" else "Connect Google Drive")
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    if (isGoogleDriveConnected) {
                        Text(
                            "Your Google account is connected:",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = googleDriveEmail ?: "Account linked",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            "You can back up directly to Google Drive on manual export, or select Google Drive as a destination in Automated Backup Profiles.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            "Connect your Google account via browser sign-in (compatible with all Android OS, GrapheneOS & de-googled devices). Grants Drive backup & read-only Gmail sync.",
                            style = MaterialTheme.typography.bodyMedium
                        )

                        if (googleDriveDefaultClientId.isBlank()) {
                            OutlinedTextField(
                                value = inputClientId,
                                onValueChange = { inputClientId = it },
                                label = { Text("Google OAuth Client ID") },
                                placeholder = { Text("12345...apps.googleusercontent.com") },
                                supportingText = {
                                    Text("Required when building without GOOGLE_DRIVE_CLIENT_ID")
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            TextButton(onClick = { showAdvancedClientId = !showAdvancedClientId }) {
                                Text(if (showAdvancedClientId) "Hide custom Client ID" else "Advanced: Custom Client ID")
                            }
                            if (showAdvancedClientId) {
                                OutlinedTextField(
                                    value = inputClientId,
                                    onValueChange = { inputClientId = it },
                                    label = { Text("Override OAuth Client ID") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (isGoogleDriveConnected) {
                    TextButton(
                        onClick = {
                            settingsViewModel.disconnectGoogleDrive()
                            showGoogleDriveDialog = false
                        }
                    ) {
                        Text(stringResource(R.string.settings_google_drive_disconnect), color = MaterialTheme.colorScheme.error, maxLines = 1, softWrap = false)
                    }
                } else {
                    Button(
                        onClick = {
                            settingsViewModel.connectGoogleDrive(context, inputClientId.ifBlank { null })
                            showGoogleDriveDialog = false
                        },
                        enabled = googleDriveDefaultClientId.isNotBlank() || inputClientId.isNotBlank()
                    ) {
                        Icon(Icons.Default.CloudQueue, contentDescription = null)
                        Spacer(Modifier.width(Spacing.xs))
                        Text(stringResource(R.string.settings_google_drive_sign_in), maxLines = 1, softWrap = false)
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showGoogleDriveDialog = false }) {
                    Text(if (isGoogleDriveConnected) stringResource(R.string.settings_action_close) else stringResource(R.string.settings_action_cancel), maxLines = 1, softWrap = false)
                }
            }
        )
    }

    if (showUpgradeSheet) {
        UpgradeSheet(onDismiss = { showUpgradeSheet = false })
    }

    if (showSecretKeyDialog) {
        var keyInput by rememberSaveable(automationSecretKey) { mutableStateOf(automationSecretKey) }
        AlertDialog(
            onDismissRequest = { showSecretKeyDialog = false },
            icon = { Icon(Icons.Default.VpnKey, contentDescription = null, tint = amber_dark) },
            title = { Text(stringResource(R.string.settings_automation_secret_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Text(
                        stringResource(R.string.settings_automation_secret_dialog_message),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = keyInput,
                        onValueChange = { keyInput = it },
                        label = { Text("Secret Key") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        settingsViewModel.setAutomationSecretKey(keyInput.trim())
                        showSecretKeyDialog = false
                    },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.settings_action_ok))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        if (automationSecretKey.isNotBlank()) {
                            settingsViewModel.setAutomationSecretKey("")
                        }
                        showSecretKeyDialog = false
                    },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(if (automationSecretKey.isNotBlank()) "Clear" else stringResource(R.string.settings_action_cancel))
                }
            }
        )
    }

    // Configure Passphrase in Settings Dialog
    if (showPassphraseConfigDialog) {
        var inputPassphrase by rememberSaveable { mutableStateOf("") }
        val isConfigured = !backupPassphrase.isNullOrBlank()

        AlertDialog(
            onDismissRequest = { showPassphraseConfigDialog = false },
            icon = { Icon(Icons.Default.Lock, contentDescription = null) },
            title = { Text("Backup Passphrase", maxLines = 1, softWrap = false) },
            text = {
                Column {
                    if (isConfigured) {
                        Text(
                            "A backup passphrase is currently configured and encrypted. Once set, your passphrase is hidden and cannot be viewed.\n\nTo change your passphrase, enter a new one below. To remove encryption, tap Clear.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    } else {
                        Text(
                            "Set a passphrase to encrypt your backups. When configured, backups are automatically protected with AES-256-GCM encryption.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    Spacer(modifier = Modifier.height(Spacing.md))
                    OutlinedTextField(
                        value = inputPassphrase,
                        onValueChange = { inputPassphrase = it },
                        label = { Text(if (isConfigured) "New Passphrase" else "Passphrase") },
                        placeholder = { Text(if (isConfigured) "Enter new passphrase" else "Enter passphrase") },
                        singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val pass = inputPassphrase.trim().takeIf { it.isNotBlank() }
                        if (pass != null) {
                            settingsViewModel.setBackupPassphrase(pass)
                            showPassphraseConfigDialog = false
                        }
                    },
                    enabled = inputPassphrase.isNotBlank(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text("Save", maxLines = 1, softWrap = false)
                }
            },
            dismissButton = {
                Row {
                    if (isConfigured) {
                        TextButton(
                            onClick = {
                                settingsViewModel.setBackupPassphrase(null)
                                showPassphraseConfigDialog = false
                            },
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Text("Clear", maxLines = 1, softWrap = false)
                        }
                        Spacer(modifier = Modifier.width(Spacing.xs))
                    }
                    TextButton(
                        onClick = { showPassphraseConfigDialog = false },
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.settings_action_cancel), maxLines = 1, softWrap = false)
                    }
                }
            }
        )
    }

    // Set Passphrase Prompt on Export Dialog
    if (showSetPassphraseOnExportDialog) {
        ProtectBackupDialog(
            format = BackupExportFormat.PENNYWISE_BACKUP,
            onDismissRequest = { settingsViewModel.onDismissSetPassphraseExportDialog() },
            allowSaveToSettings = true,
            onConfirm = { pass, saveToSettings, _ ->
                settingsViewModel.exportWithCustomPassphrase(pass, saveToSettings)
            }
        )
    }

    // Passphrase Prompt on Import Dialog
    if (isPassphrasePromptVisible) {
        var importPassphraseInput by rememberSaveable { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = { settingsViewModel.onDismissPassphrasePrompt() },
            icon = { Icon(Icons.Default.Lock, contentDescription = null) },
            title = { Text("Encrypted Backup", maxLines = 1, softWrap = false) },
            text = {
                Column {
                    Text(
                        "This backup is encrypted. Enter the passphrase to decrypt and restore your data.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (isInvalidPassphraseAttempt) {
                        Spacer(modifier = Modifier.height(Spacing.xs))
                        Text(
                            "Incorrect passphrase. Please try again.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Spacer(modifier = Modifier.height(Spacing.md))
                    OutlinedTextField(
                        value = importPassphraseInput,
                        onValueChange = { importPassphraseInput = it },
                        label = { Text("Backup Passphrase") },
                        isError = isInvalidPassphraseAttempt,
                        singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (importPassphraseInput.isNotBlank()) {
                            settingsViewModel.onPassphraseEnteredForImport(importPassphraseInput)
                        }
                    },
                    enabled = importPassphraseInput.isNotBlank(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text("Unlock & Import", maxLines = 1, softWrap = false)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { settingsViewModel.onDismissPassphrasePrompt() },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.settings_action_cancel), maxLines = 1, softWrap = false)
                }
            }
        )
    }
}

// ── AI Features ──

@Composable
private fun AiPage(
    onNavigate: (NavKey) -> Unit,
    settingsViewModel: SettingsViewModel = hiltViewModel(),
) {
    val selectedModel by settingsViewModel.selectedModel.collectAsStateWithLifecycle()
    val modelItems by settingsViewModel.modelItems.collectAsStateWithLifecycle()
    val isProEntitled by settingsViewModel.isProEntitled.collectAsStateWithLifecycle()
    var showUpgradeSheet by remember { mutableStateOf(false) }

    LaunchedEffect(settingsViewModel) { settingsViewModel.watchModelStatus() }

    SettingsGroup {
        AiChatSettingsItem(
            selectedModel = selectedModel,
            modelItems = modelItems,
            onSelectModel = { settingsViewModel.selectAiModel(it) },
            onDownload = { settingsViewModel.startModelDownload(it) },
            onCancel = { settingsViewModel.cancelDownload(it) },
            onDelete = { settingsViewModel.deleteModel(it) }
        )
    }
    SettingsGroup {
        SettingsNavItem(
            icon = Icons.Default.AutoAwesome,
            iconBgColor = indigo_light,
            iconTint = indigo_dark,
            title = stringResource(R.string.ai_access_settings_title),
            subtitle = stringResource(if (isProEntitled) R.string.ai_access_settings_subtitle else R.string.ai_access_settings_subtitle_pro),
            onClick = { if (isProEntitled) onNavigate(AiAccess) else showUpgradeSheet = true },
            position = ListItemPosition.Single
        )
    }

    if (showUpgradeSheet) {
        UpgradeSheet(onDismiss = { showUpgradeSheet = false })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AiChatSettingsItem(
    selectedModel: Constants.AiModelSpec,
    modelItems: List<AiModelUiItem>,
    onSelectModel: (String) -> Unit,
    onDownload: (String) -> Unit,
    onCancel: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    var modelMenuExpanded by remember { mutableStateOf(false) }
    val selectedItem = modelItems.firstOrNull { it.spec.id == selectedModel.id }

    GroupedColumn(
        position = ListItemPosition.Single,
        verticalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconTile(
                icon = Icons.Default.AutoAwesome,
                containerColor = yellow_light,
                contentColor = yellow_dark
            )
            RowLabels(
                title = stringResource(R.string.settings_ai_chat_title),
                subtitle = when (selectedItem?.downloadState) {
                    DownloadState.COMPLETED -> stringResource(R.string.settings_ai_status_ready_named, selectedModel.displayName)
                    DownloadState.DOWNLOADING -> stringResource(R.string.settings_ai_status_downloading)
                    else -> stringResource(R.string.settings_ai_status_select_named, selectedModel.displayName, selectedModel.sizeMb)
                }
            )
        }

        // Active chat model dropdown
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            ExposedDropdownMenuBox(
                expanded = modelMenuExpanded,
                onExpandedChange = { modelMenuExpanded = it },
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = selectedModel.displayName,
                    onValueChange = {},
                    readOnly = true,
                    singleLine = true,
                    label = { Text(stringResource(R.string.settings_ai_active_model_label)) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = modelMenuExpanded) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = true)
                )
                ExposedDropdownMenu(
                    expanded = modelMenuExpanded,
                    onDismissRequest = { modelMenuExpanded = false }
                ) {
                    modelItems.forEach { item ->
                        val statusLabel = if (item.downloadState == DownloadState.COMPLETED) {
                            stringResource(R.string.settings_ai_model_ready)
                        } else {
                            stringResource(R.string.settings_ai_model_not_downloaded)
                        }
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(
                                        text = "${item.spec.displayName} (${item.spec.sizeMb} MB)",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (item.spec.id == selectedModel.id) FontWeight.SemiBold else FontWeight.Normal
                                    )
                                    Text(
                                        text = statusLabel,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (item.downloadState == DownloadState.COMPLETED) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            },
                            trailingIcon = if (item.spec.id == selectedModel.id) {
                                { Icon(Icons.Default.Check, contentDescription = null) }
                            } else null,
                            onClick = {
                                modelMenuExpanded = false
                                onSelectModel(item.spec.id)
                            }
                        )
                    }
                }
            }
            Text(
                text = stringResource(R.string.settings_ai_active_model_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        HorizontalDivider()

        com.pennywiseai.tracker.ui.components.ModelUnsupportedNote()

        // Download options for each model
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            modelItems.forEach { item ->
                AiModelDownloadRow(
                    item = item,
                    onDownload = { onDownload(item.spec.id) },
                    onCancel = { onCancel(item.spec.id) },
                    onDelete = { onDelete(item.spec.id) }
                )
            }
        }

        Text(
            text = stringResource(R.string.settings_ai_info),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun AiModelDownloadRow(
    item: AiModelUiItem,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = Spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    Text(
                        text = item.spec.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.settings_ai_model_size_mb, item.spec.sizeMb),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                when (item.downloadState) {
                    DownloadState.NOT_DOWNLOADED, DownloadState.PAUSED -> {
                        FilledTonalButton(
                            onClick = onDownload,
                            enabled = com.pennywiseai.tracker.ui.components.canRunAiModel(),
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                            Spacer(modifier = Modifier.width(Spacing.xs))
                            Text(stringResource(R.string.settings_ai_download))
                        }
                    }
                    DownloadState.DOWNLOADING -> {
                        Text(
                            text = "${item.progressPercent}%",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    DownloadState.COMPLETED -> {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = stringResource(R.string.settings_ai_downloaded),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(Dimensions.Icon.medium)
                            )
                            TextButton(onClick = onDelete, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(R.string.settings_ai_delete))
                            }
                        }
                    }
                    DownloadState.FAILED, DownloadState.ERROR_INSUFFICIENT_SPACE -> {
                        FilledTonalButton(
                            onClick = onDownload,
                            enabled = com.pennywiseai.tracker.ui.components.canRunAiModel(),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                            ),
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                            Spacer(modifier = Modifier.width(Spacing.xs))
                            Text(stringResource(R.string.settings_ai_retry))
                        }
                    }
                }
            }

            Text(
                text = item.spec.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (item.downloadState == DownloadState.ERROR_INSUFFICIENT_SPACE) {
                Text(
                    text = stringResource(R.string.settings_ai_status_insufficient_space),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else if (item.downloadState == DownloadState.FAILED) {
                Text(
                    text = stringResource(R.string.settings_ai_status_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            AnimatedVisibility(
                visible = item.downloadState == DownloadState.DOWNLOADING,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    LinearWavyProgressIndicator(
                        progress = { item.progressPercent / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.settings_ai_download_progress, item.downloadedMB, item.totalMB),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(
                            onClick = onCancel,
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Text(stringResource(R.string.settings_ai_cancel_download))
                        }
                    }
                }
            }
        }
    }
}

// ── Developer ──

@Composable
private fun DeveloperPage(
    onNavigate: (NavKey) -> Unit,
    settingsViewModel: SettingsViewModel = hiltViewModel(),
) {
    val isProEntitled by settingsViewModel.isProEntitled.collectAsStateWithLifecycle()
    val isDeveloperModeEnabled by settingsViewModel.isDeveloperModeEnabled.collectAsStateWithLifecycle(initialValue = false)
    var showUpgradeSheet by remember { mutableStateOf(false) }

    SettingsGroup {
        SettingsNavItem(
            icon = Icons.Default.CloudUpload,
            iconBgColor = teal_light,
            iconTint = teal_dark,
            title = stringResource(R.string.settings_webhooks_title),
            subtitle = stringResource(if (isProEntitled) R.string.settings_webhooks_subtitle else R.string.settings_webhooks_subtitle_pro),
            onClick = { if (isProEntitled) onNavigate(Webhooks) else showUpgradeSheet = true },
            position = ListItemPosition.Top
        )
        SettingsSwitchRow(
            icon = Icons.Default.Code,
            iconBgColor = grey_light,
            iconTint = grey_dark,
            title = stringResource(R.string.settings_developer_mode_title),
            subtitle = stringResource(R.string.settings_developer_mode_subtitle),
            checked = isDeveloperModeEnabled,
            onCheckedChange = { settingsViewModel.toggleDeveloperMode(it) },
            position = ListItemPosition.Bottom
        )
    }

    if (showUpgradeSheet) {
        UpgradeSheet(onDismiss = { showUpgradeSheet = false })
    }
}

/**
 * English ordinal suffix for the budget cycle start day — "1st", "2nd", "3rd",
 * "4th"… "11th", "12th", "13th" follow the standard rule that the last two
 * digits decide the suffix (the 11/12/13 teens are always "th").
 */
private fun ordinalSuffix(day: Int): String {
    val safe = day.coerceIn(1, 31)
    // ponytail: English-only suffixes; other languages get the bare day number.
    if (java.util.Locale.getDefault().language != "en") return "$safe"
    val suffix = when {
        safe in 11..13 -> "th"
        safe % 10 == 1 -> "st"
        safe % 10 == 2 -> "nd"
        safe % 10 == 3 -> "rd"
        else -> "th"
    }
    return "$safe$suffix"
}

private fun formatSmsScanCustomDate(dateMillis: Long): String {
    return java.time.Instant.ofEpochMilli(dateMillis)
        .atZone(java.time.ZoneId.systemDefault())
        .toLocalDate()
        .format(AppDates.dateFormatter())
}

private fun formatSmsScanCustomDateShort(dateMillis: Long): String {
    return java.time.Instant.ofEpochMilli(dateMillis)
        .atZone(java.time.ZoneId.systemDefault())
        .toLocalDate()
        .format(AppDates.dayMonthFormatter())
}
