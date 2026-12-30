package com.pennywiseai.tracker.presentation.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.DateFormatStyle
import com.pennywiseai.tracker.core.NumberFormatStyle
import com.pennywiseai.tracker.data.manager.ConscienceText
import com.pennywiseai.tracker.data.preferences.DAILY_SUMMARY_DEFAULT
import com.pennywiseai.tracker.navigation.Conscience
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.widget.AddTransactionWidgetReceiver
import com.pennywiseai.tracker.widget.BudgetWidgetReceiver
import com.pennywiseai.tracker.widget.CategoryPieWidgetReceiver
import com.pennywiseai.tracker.widget.ChallengeWidgetReceiver
import com.pennywiseai.tracker.widget.GoalsListWidgetReceiver
import com.pennywiseai.tracker.widget.NextBillsWidgetReceiver
import com.pennywiseai.tracker.widget.RecentTransactionsWidgetReceiver
import com.pennywiseai.tracker.widget.SafeToSpendWidgetReceiver
import com.pennywiseai.tracker.widget.SpendingSummaryWidgetReceiver
import com.pennywiseai.tracker.widget.TrackingCheckupWidgetReceiver
import com.pennywiseai.tracker.widget.WidgetPinning
import java.time.LocalDate

// ── Widgets ──

/** Asks the launcher to place each widget. A single goal's widget isn't here: it's added from that goal. */
@Composable
internal fun WidgetsPage() {
    val context = LocalContext.current
    SettingsGroup {
        PINNABLE_WIDGETS.forEachIndexed { index, widget ->
            SettingsNavItem(
                icon = widget.icon,
                title = stringResource(widget.name),
                subtitle = stringResource(widget.description),
                onClick = {
                    if (!WidgetPinning.pin(context, widget.receiver)) {
                        Toast.makeText(context, R.string.settings_widgets_unsupported, Toast.LENGTH_LONG).show()
                    }
                },
                position = ListItemPosition.from(index, PINNABLE_WIDGETS.size),
                trailingIcon = Icons.Default.Add
            )
        }
    }
}

internal class PinnableWidget(
    val receiver: Class<out GlanceAppWidgetReceiver>,
    @StringRes val name: Int,
    @StringRes val description: Int,
    val icon: ImageVector
)

internal val PINNABLE_WIDGETS = listOf(
    PinnableWidget(
        SpendingSummaryWidgetReceiver::class.java, R.string.widget_name_summary, R.string.widget_summary_description, Icons.Default.Today
    ),
    PinnableWidget(
        BudgetWidgetReceiver::class.java, R.string.widget_name_budget, R.string.widget_description_budget, Icons.Default.AccountBalanceWallet
    ),
    PinnableWidget(
        SafeToSpendWidgetReceiver::class.java, R.string.safe_to_spend_title, R.string.widget_description_safe_to_spend, Icons.Default.Savings
    ),
    PinnableWidget(
        RecentTransactionsWidgetReceiver::class.java, R.string.widget_name_recent, R.string.widget_recent_description, Icons.Default.Receipt
    ),
    PinnableWidget(
        NextBillsWidgetReceiver::class.java, R.string.widget_name_next_bills, R.string.widget_description_next_bills, Icons.Default.CalendarMonth
    ),
    PinnableWidget(
        CategoryPieWidgetReceiver::class.java, R.string.widget_name_category_pie, R.string.widget_description_category_pie, Icons.Default.PieChart
    ),
    PinnableWidget(
        GoalsListWidgetReceiver::class.java, R.string.widget_name_goals, R.string.widget_description_goals, Icons.Default.Flag
    ),
    PinnableWidget(
        ChallengeWidgetReceiver::class.java, R.string.widget_name_challenge, R.string.widget_description_challenge, Icons.Default.EmojiEvents
    ),
    PinnableWidget(
        AddTransactionWidgetReceiver::class.java, R.string.widget_name_add_transaction, R.string.widget_cash_description, Icons.Default.Payments
    ),
    PinnableWidget(
        TrackingCheckupWidgetReceiver::class.java, R.string.widget_name_tracking, R.string.widget_tracking_description, Icons.Default.Sms
    )
)

// ── Language & formats ──

@Composable
internal fun FormatsPage(settingsViewModel: SettingsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val numberFormatStyle by settingsViewModel.numberFormatStyle.collectAsStateWithLifecycle(initialValue = NumberFormatStyle.AUTO)
    val dateFormatStyle by settingsViewModel.dateFormatStyle.collectAsStateWithLifecycle(initialValue = DateFormatStyle.AUTO)
    var showNumberFormatSheet by remember { mutableStateOf(false) }
    var showDateFormatSheet by remember { mutableStateOf(false) }
    val hasPerAppLanguage = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    SettingsGroup {
        SettingsNavItem(
            icon = Icons.Default.Language,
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
            title = stringResource(R.string.settings_number_format_title),
            subtitle = numberFormatStyleExample(numberFormatStyle),
            onClick = { showNumberFormatSheet = true },
            position = ListItemPosition.Middle,
            trailingText = numberFormatStyleLabel(numberFormatStyle)
        )
        SettingsNavItem(
            icon = Icons.Default.CalendarMonth,
            title = stringResource(R.string.settings_date_format_title),
            subtitle = dateFormatStyleExample(dateFormatStyle),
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
internal fun NotificationsPage(onNavigate: (NavKey) -> Unit, settingsViewModel: SettingsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val dailySummaryEnabled by settingsViewModel.dailySummaryEnabled.collectAsStateWithLifecycle(initialValue = DAILY_SUMMARY_DEFAULT)
    val weeklySummaryEnabled by settingsViewModel.weeklySummaryEnabled.collectAsStateWithLifecycle(initialValue = false)
    val conscienceEnabled by settingsViewModel.conscienceEnabled.collectAsStateWithLifecycle(initialValue = false)
    // The recap is a notification: on Android 13+ turning it on asks for the
    // permission first, and a refusal leaves it off with a word on why.
    val dailySummaryPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            settingsViewModel.setDailySummaryEnabled(true)
        } else {
            Toast.makeText(context, R.string.settings_daily_summary_needs_permission, Toast.LENGTH_LONG).show()
        }
    }
    val weeklySummaryPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            settingsViewModel.setWeeklySummaryEnabled(true)
        } else {
            Toast.makeText(context, R.string.settings_weekly_summary_needs_permission, Toast.LENGTH_LONG).show()
        }
    }
    val budgetAlertsEnabled by settingsViewModel.budgetAlertsEnabled.collectAsStateWithLifecycle(initialValue = false)
    val budgetAlertsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            settingsViewModel.setBudgetAlertsEnabled(true)
        } else {
            Toast.makeText(context, R.string.settings_budget_alerts_needs_permission, Toast.LENGTH_LONG).show()
        }
    }
    val conscienceAvailable = remember(context) { ConscienceText(context).speaksAppLanguage }
    fun needsNotificationPermission() =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED

    val permissionMissing = needsNotificationPermission()
    val rowCount = (if (permissionMissing) 1 else 0) + 3 + (if (conscienceAvailable) 1 else 0) + 1
    var row = 0
    SettingsGroup {
        if (permissionMissing) {
            SettingsNavItem(
                icon = Icons.Default.NotificationsOff,
                title = stringResource(R.string.settings_notifications_permission_title),
                subtitle = stringResource(R.string.settings_notifications_permission_subtitle),
                onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    )
                },
                position = ListItemPosition.from(row++, rowCount),
                trailingIcon = Icons.AutoMirrored.Filled.OpenInNew
            )
        }
        SettingsSwitchRow(
            icon = Icons.Default.Schedule,
            title = stringResource(R.string.settings_daily_summary_title),
            subtitle = stringResource(R.string.settings_daily_summary_subtitle),
            checked = dailySummaryEnabled,
            onCheckedChange = { enabled ->
                if (enabled && needsNotificationPermission()) {
                    dailySummaryPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    settingsViewModel.setDailySummaryEnabled(enabled)
                }
            },
            position = ListItemPosition.from(row++, rowCount)
        )
        SettingsSwitchRow(
            icon = Icons.Default.Insights,
            title = stringResource(R.string.settings_weekly_summary_title),
            subtitle = stringResource(R.string.settings_weekly_summary_subtitle),
            checked = weeklySummaryEnabled,
            onCheckedChange = { enabled ->
                if (enabled && needsNotificationPermission()) {
                    weeklySummaryPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    settingsViewModel.setWeeklySummaryEnabled(enabled)
                }
            },
            position = ListItemPosition.from(row++, rowCount)
        )
        SettingsSwitchRow(
            icon = Icons.Default.Notifications,
            title = stringResource(R.string.settings_budget_alerts_title),
            subtitle = stringResource(R.string.settings_budget_alerts_subtitle, 80),
            checked = budgetAlertsEnabled,
            onCheckedChange = { enabled ->
                if (enabled && needsNotificationPermission()) {
                    budgetAlertsPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    settingsViewModel.setBudgetAlertsEnabled(enabled)
                }
            },
            position = ListItemPosition.from(row++, rowCount)
        )
        if (conscienceAvailable) {
            // Its own screen, with the switch at the top.
            SettingsNavItem(
                icon = Icons.Default.Psychology,
                title = stringResource(R.string.conscience_title),
                subtitle = stringResource(
                    if (conscienceEnabled) R.string.conscience_nav_subtitle_on else R.string.conscience_nav_subtitle_off
                ),
                onClick = { onNavigate(Conscience) },
                position = ListItemPosition.from(row++, rowCount)
            )
        }
        SettingsNavItem(
            icon = Icons.Default.Tune,
            title = stringResource(R.string.settings_notification_types_title),
            subtitle = stringResource(R.string.settings_notification_types_subtitle),
            onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                )
            },
            position = ListItemPosition.from(row++, rowCount),
            trailingIcon = Icons.AutoMirrored.Filled.OpenInNew
        )
    }
}
