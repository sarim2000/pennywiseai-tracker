package com.pennywiseai.tracker.presentation.settings

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.automirrored.filled.Rule
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.CurrencyExchange
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MarkEmailRead
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Numbers
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Pin
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Rule
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Webhook
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.navigation.About
import com.pennywiseai.tracker.navigation.AppJourney
import com.pennywiseai.tracker.navigation.Appearance
import com.pennywiseai.tracker.navigation.Faq
import com.pennywiseai.tracker.navigation.SettingsPage
import com.pennywiseai.tracker.navigation.SettingsSection

/**
 * When non-null inside [SettingsSectionScreen], matching [SettingsNavItem] and
 * [SettingsSwitchRow] entries briefly highlight and scroll into view.
 */
internal val LocalHighlightedSettingTitle = compositionLocalOf<String?> { null }

internal const val HIGHLIGHT_TITLE_PREFIX = "title:"

internal sealed interface SearchTarget {
    data class Section(val section: SettingsSection, val highlightByTitle: Boolean = true) : SearchTarget
    data class Screen(val key: NavKey) : SearchTarget
}

internal data class SettingsSearchEntry(
    @param:StringRes val titleRes: Int,
    @param:StringRes val sectionLabelRes: Int,
    val icon: ImageVector,
    val color: Color,
    val target: SearchTarget,
    val keywords: String
)

internal val settingsSearchEntries: List<SettingsSearchEntry> = listOf(
    // ── SMS & Email Tracking ──
    SettingsSearchEntry(
        R.string.settings_sms_tracking_title, R.string.settings_tracking_title,
        Icons.Default.Sms, Color(0xFFF97316), SearchTarget.Section(SettingsSection.TRACKING),
        "sms bank messages automatic detect alerts tracking"
    ),
    SettingsSearchEntry(
        R.string.settings_sms_scan_title, R.string.settings_tracking_title,
        Icons.Default.DateRange, Color(0xFFF97316), SearchTarget.Section(SettingsSection.TRACKING),
        "sms scan period history months all time date range"
    ),
    SettingsSearchEntry(
        R.string.settings_record_location_title, R.string.settings_tracking_title,
        Icons.Default.LocationOn, Color(0xFFF97316), SearchTarget.Section(SettingsSection.TRACKING),
        "location gps map coordinates openstreetmap geofence"
    ),
    SettingsSearchEntry(
        R.string.settings_email_tracking_title, R.string.settings_tracking_title,
        Icons.Default.MarkEmailRead, Color(0xFFF97316), SearchTarget.Section(SettingsSection.TRACKING),
        "email tracking capture bank alerts duplicate sms"
    ),
    SettingsSearchEntry(
        R.string.settings_email_sync_title, R.string.settings_tracking_title,
        Icons.Default.Sync, Color(0xFFF97316), SearchTarget.Section(SettingsSection.TRACKING),
        "email sync gmail oauth imap app password bridge ntfy idle push hdfc"
    ),
    SettingsSearchEntry(
        R.string.settings_notification_access_title, R.string.settings_tracking_title,
        Icons.Default.NotificationsActive, Color(0xFFF97316), SearchTarget.Section(SettingsSection.TRACKING),
        "notification access listener bank app notifications"
    ),
    SettingsSearchEntry(
        R.string.settings_tracked_apps_title, R.string.settings_tracking_title,
        Icons.Default.Tune, Color(0xFFF97316), SearchTarget.Section(SettingsSection.TRACKING),
        "track other apps notification filter upi gpay phonepe paytm"
    ),
    SettingsSearchEntry(
        R.string.freeze_periods_title, R.string.settings_tracking_title,
        Icons.Default.AcUnit, Color(0xFFF97316), SearchTarget.Section(SettingsSection.TRACKING),
        "freeze periods immutable lock date range history resync audit"
    ),
    SettingsSearchEntry(
        R.string.sms_checkup_title, R.string.settings_tracking_title,
        Icons.Default.HealthAndSafety, Color(0xFFF97316), SearchTarget.Section(SettingsSection.TRACKING),
        "check-up checkup missing not imported unrecognized sms email teach template"
    ),

    // ── Accounts & Categories ──
    SettingsSearchEntry(
        R.string.settings_manage_accounts_title, R.string.settings_accounts_categories_title,
        Icons.Default.AccountBalance, Color(0xFFEF4444), SearchTarget.Section(SettingsSection.ACCOUNTS),
        "accounts balance cash wallet merge credit card tracking only ignored business personal alias"
    ),
    SettingsSearchEntry(
        R.string.settings_categories_title, R.string.settings_accounts_categories_title,
        Icons.Default.Category, Color(0xFFEF4444), SearchTarget.Section(SettingsSection.ACCOUNTS),
        "categories custom icons colors needs wants investment hide"
    ),
    SettingsSearchEntry(
        R.string.settings_smart_rules_title, R.string.settings_accounts_categories_title,
        Icons.AutoMirrored.Filled.Rule, Color(0xFFEF4444), SearchTarget.Section(SettingsSection.ACCOUNTS),
        "rules automatic categorize block merchant utr location radius sender"
    ),
    SettingsSearchEntry(
        R.string.learned_categories_title, R.string.settings_accounts_categories_title,
        Icons.Default.School, Color(0xFFEF4444), SearchTarget.Section(SettingsSection.ACCOUNTS),
        "learned merchant categories auto remember"
    ),
    SettingsSearchEntry(
        R.string.settings_card_spend_as_expense_title, R.string.settings_accounts_categories_title,
        Icons.Default.CreditCard, Color(0xFFEF4444), SearchTarget.Section(SettingsSection.ACCOUNTS),
        "credit card spend expense bill"
    ),
    SettingsSearchEntry(
        R.string.settings_tags_review_toggle_title, R.string.settings_accounts_categories_title,
        Icons.AutoMirrored.Filled.Label, Color(0xFFEF4444), SearchTarget.Section(SettingsSection.ACCOUNTS),
        "tags review reminder notification 12am needs wants"
    ),
    SettingsSearchEntry(
        R.string.settings_tags_review_frequency_title, R.string.settings_accounts_categories_title,
        Icons.Default.Schedule, Color(0xFFEF4444), SearchTarget.Section(SettingsSection.ACCOUNTS),
        "tags review frequency daily weekly monthly"
    ),
    SettingsSearchEntry(
        R.string.settings_transaction_tags_review_title, R.string.settings_accounts_categories_title,
        Icons.AutoMirrored.Filled.FactCheck, Color(0xFFEF4444), SearchTarget.Section(SettingsSection.ACCOUNTS),
        "transaction tags review needs wants flip verify"
    ),
    SettingsSearchEntry(
        R.string.settings_contacts_vpa_title, R.string.settings_accounts_categories_title,
        Icons.Default.Contacts, Color(0xFFEF4444), SearchTarget.Section(SettingsSection.ACCOUNTS),
        "contacts upi vpa names"
    ),
    SettingsSearchEntry(
        R.string.settings_upi_title, R.string.settings_accounts_categories_title,
        Icons.Default.QrCode2, Color(0xFFEF4444), SearchTarget.Section(SettingsSection.ACCOUNTS),
        "upi id split bill qr"
    ),

    // ── Planning & Insights ──
    SettingsSearchEntry(
        R.string.settings_budget_cycle_title, R.string.settings_planning_title,
        Icons.Default.CalendarMonth, Color(0xFF10B981), SearchTarget.Section(SettingsSection.PLANNING),
        "budget cycle start day salary payday last working day"
    ),
    SettingsSearchEntry(
        R.string.settings_budgets_title, R.string.settings_planning_title,
        Icons.Default.AccountBalanceWallet, Color(0xFF10B981), SearchTarget.Section(SettingsSection.PLANNING),
        "budgets limit rollover goals savings"
    ),
    SettingsSearchEntry(
        R.string.settings_financial_brain_title, R.string.settings_planning_title,
        Icons.Default.Psychology, Color(0xFF10B981), SearchTarget.Section(SettingsSection.PLANNING),
        "financial brain advisor can i buy this runway wants wallet debt 20-4-10 30-30-3"
    ),
    SettingsSearchEntry(
        R.string.settings_financial_brain_config_title, R.string.settings_planning_title,
        Icons.Default.Tune, Color(0xFF10B981), SearchTarget.Section(SettingsSection.PLANNING),
        "financial brain config model sinking funds city tier birthdate fire auto adaptive"
    ),
    SettingsSearchEntry(
        R.string.subscriptions_title, R.string.settings_planning_title,
        Icons.Default.Subscriptions, Color(0xFF10B981), SearchTarget.Section(SettingsSection.PLANNING),
        "subscriptions bills netflix spotify rent renewals"
    ),
    SettingsSearchEntry(
        R.string.settings_recurring_title, R.string.settings_planning_title,
        Icons.Default.Repeat, Color(0xFF10B981), SearchTarget.Section(SettingsSection.PLANNING),
        "recurring cash repeat monthly schedule auto add"
    ),
    SettingsSearchEntry(
        R.string.settings_loans_title, R.string.settings_planning_title,
        Icons.Default.AccountBalanceWallet, Color(0xFF10B981), SearchTarget.Section(SettingsSection.PLANNING),
        "loans lent borrowed iou owe repay debt settle"
    ),
    SettingsSearchEntry(
        R.string.settings_transaction_groups_title, R.string.settings_planning_title,
        Icons.Default.Groups, Color(0xFF10B981), SearchTarget.Section(SettingsSection.PLANNING),
        "groups trips wedding event project total"
    ),

    // ── Currency & Formats ──
    SettingsSearchEntry(
        R.string.settings_main_account_title, R.string.settings_currency_section,
        Icons.Default.AccountBalance, Color(0xFF14B8A6), SearchTarget.Section(SettingsSection.CURRENCY),
        "main account primary home default currency"
    ),
    SettingsSearchEntry(
        R.string.settings_default_currency_title, R.string.settings_currency_section,
        Icons.Default.CurrencyExchange, Color(0xFF14B8A6), SearchTarget.Section(SettingsSection.CURRENCY),
        "default currency inr usd eur conversion"
    ),
    SettingsSearchEntry(
        R.string.settings_unified_currency_title, R.string.settings_currency_section,
        Icons.Default.CurrencyExchange, Color(0xFF14B8A6), SearchTarget.Section(SettingsSection.CURRENCY),
        "unified currency mode convert combined totals"
    ),
    SettingsSearchEntry(
        R.string.settings_display_currency_title, R.string.settings_currency_section,
        Icons.Default.CurrencyExchange, Color(0xFF14B8A6), SearchTarget.Section(SettingsSection.CURRENCY),
        "display currency multi currency"
    ),
    SettingsSearchEntry(
        R.string.settings_exchange_rates_title, R.string.settings_currency_section,
        Icons.Default.CurrencyExchange, Color(0xFF14B8A6), SearchTarget.Section(SettingsSection.CURRENCY),
        "exchange rates fx override foreign travel"
    ),
    SettingsSearchEntry(
        R.string.settings_language_title, R.string.settings_formats_title,
        Icons.Default.Language, Color(0xFF0EA5E9), SearchTarget.Section(SettingsSection.FORMATS),
        "language locale translate translation"
    ),
    SettingsSearchEntry(
        R.string.settings_number_format_title, R.string.settings_formats_title,
        Icons.Default.Numbers, Color(0xFF0EA5E9), SearchTarget.Section(SettingsSection.FORMATS),
        "number format indian lakh crore international commas"
    ),
    SettingsSearchEntry(
        R.string.settings_date_format_title, R.string.settings_formats_title,
        Icons.Default.CalendarMonth, Color(0xFF0EA5E9), SearchTarget.Section(SettingsSection.FORMATS),
        "date format day month year"
    ),

    // ── Appearance ──
    SettingsSearchEntry(
        R.string.settings_appearance_title, R.string.appearance_title,
        Icons.Default.Palette, Color(0xFFA855F7), SearchTarget.Screen(Appearance()),
        "theme dark light amoled black dynamic colors rose pine navigation floating bottom bar chat tab cover style density compact relaxed font google sans flex sn pro odometer motion circular reveal"
    ),

    // ── Notifications ──
    SettingsSearchEntry(
        R.string.settings_daily_summary_title, R.string.settings_notifications_section,
        Icons.Default.Notifications, Color(0xFF0EA5E9), SearchTarget.Section(SettingsSection.NOTIFICATIONS),
        "daily summary recap 9pm notification"
    ),
    SettingsSearchEntry(
        R.string.settings_goal_progress_title, R.string.settings_notifications_section,
        Icons.Default.Notifications, Color(0xFF0EA5E9), SearchTarget.Section(SettingsSection.NOTIFICATIONS),
        "monthly goal progress day 1 notification"
    ),
    SettingsSearchEntry(
        R.string.settings_budget_threshold_title, R.string.settings_notifications_section,
        Icons.Default.NotificationsActive, Color(0xFF0EA5E9), SearchTarget.Section(SettingsSection.NOTIFICATIONS),
        "budget threshold alert exceeded warning notification"
    ),
    SettingsSearchEntry(
        R.string.settings_safe_budget_level_title, R.string.settings_notifications_section,
        Icons.Default.Tune, Color(0xFF0EA5E9), SearchTarget.Section(SettingsSection.NOTIFICATIONS),
        "safe budget level percent threshold 80"
    ),
    SettingsSearchEntry(
        R.string.settings_financial_brain_alerts_title, R.string.settings_notifications_section,
        Icons.Default.Psychology, Color(0xFF0EA5E9), SearchTarget.Section(SettingsSection.NOTIFICATIONS),
        "financial brain alerts runway debt pacing scorecard"
    ),
    SettingsSearchEntry(
        R.string.settings_notification_types_title, R.string.settings_notifications_section,
        Icons.Default.Notifications, Color(0xFF0EA5E9), SearchTarget.Section(SettingsSection.NOTIFICATIONS),
        "notification types channels system android settings"
    ),

    // ── Security ──
    SettingsSearchEntry(
        R.string.settings_app_lock_title, R.string.settings_security_section,
        Icons.Default.Lock, Color(0xFFEC4899), SearchTarget.Section(SettingsSection.SECURITY),
        "app lock biometric fingerprint face protect"
    ),
    SettingsSearchEntry(
        R.string.settings_lock_timeout_title, R.string.settings_security_section,
        Icons.Default.Timer, Color(0xFFEC4899), SearchTarget.Section(SettingsSection.SECURITY),
        "lock timeout auto relock minutes immediately"
    ),
    SettingsSearchEntry(
        R.string.settings_hide_income_by_default_title, R.string.settings_security_section,
        Icons.Default.VisibilityOff, Color(0xFFEC4899), SearchTarget.Section(SettingsSection.SECURITY),
        "lock sensitive data hide income investments balances dots privacy 15s relock"
    ),
    SettingsSearchEntry(
        R.string.settings_unlock_method_title, R.string.settings_security_section,
        Icons.Default.Pin, Color(0xFFEC4899), SearchTarget.Section(SettingsSection.SECURITY),
        "unlock method device lock fingerprint phone pin custom pin"
    ),
    SettingsSearchEntry(
        R.string.settings_change_custom_pin_title, R.string.settings_security_section,
        Icons.Default.Pin, Color(0xFFEC4899), SearchTarget.Section(SettingsSection.SECURITY),
        "change custom pin 4 6 digit keystore"
    ),
    SettingsSearchEntry(
        R.string.settings_shake_to_hide_title, R.string.settings_security_section,
        Icons.Default.Vibration, Color(0xFFEC4899), SearchTarget.Section(SettingsSection.SECURITY),
        "anti-theft anti theft shake lock snatch hide instant"
    ),
    SettingsSearchEntry(
        R.string.settings_anti_theft_sensitivity_title, R.string.settings_security_section,
        Icons.Default.Vibration, Color(0xFFEC4899), SearchTarget.Section(SettingsSection.SECURITY),
        "anti-theft sensitivity motion standard sensitive"
    ),

    // ── Data & Backup ──
    SettingsSearchEntry(
        R.string.settings_export_data_title, R.string.settings_data_section,
        Icons.Default.FileUpload, Color(0xFF6366F1), SearchTarget.Section(SettingsSection.DATA),
        "export data backup autocent beancount bean gpg zip csv"
    ),
    SettingsSearchEntry(
        R.string.settings_export_include_receipts_title, R.string.settings_data_section,
        Icons.Default.FolderZip, Color(0xFF6366F1), SearchTarget.Section(SettingsSection.DATA),
        "include receipts photos pdf backup"
    ),
    SettingsSearchEntry(
        R.string.settings_backup_passphrase_title, R.string.settings_data_section,
        Icons.Default.Key, Color(0xFF6366F1), SearchTarget.Section(SettingsSection.DATA),
        "backup passphrase password encrypt aes 256 gcm"
    ),
    SettingsSearchEntry(
        R.string.settings_import_data_title, R.string.settings_data_section,
        Icons.Default.FileDownload, Color(0xFF6366F1), SearchTarget.Section(SettingsSection.DATA),
        "import data restore autocent pennywisebackup pwenc beancount bean gpg"
    ),
    SettingsSearchEntry(
        R.string.settings_automated_backup_profiles_title, R.string.settings_data_section,
        Icons.Default.Backup, Color(0xFF6366F1), SearchTarget.Section(SettingsSection.DATA),
        "automated backup profiles schedule daily weekly monthly quarterly cron retention"
    ),
    SettingsSearchEntry(
        R.string.settings_google_drive_title, R.string.settings_data_section,
        Icons.Default.CloudUpload, Color(0xFF6366F1), SearchTarget.Section(SettingsSection.DATA),
        "google drive cloud backup oauth pkce grapheneos client id"
    ),
    SettingsSearchEntry(
        R.string.settings_import_statement_title, R.string.settings_data_section,
        Icons.Default.Description, Color(0xFF6366F1), SearchTarget.Section(SettingsSection.DATA),
        "import statement pdf bank excel gpay phonepe paytm icici"
    ),
    SettingsSearchEntry(
        R.string.settings_import_csv_title, R.string.settings_data_section,
        Icons.Default.TableChart, Color(0xFF6366F1), SearchTarget.Section(SettingsSection.DATA),
        "import transactions csv excel sheets spreadsheet"
    ),
    SettingsSearchEntry(
        R.string.settings_automation_title, R.string.settings_data_section,
        Icons.Default.Code, Color(0xFF6366F1), SearchTarget.Section(SettingsSection.DATA),
        "external automation tasker macrodroid broadcast intent"
    ),
    SettingsSearchEntry(
        R.string.settings_automation_secret_title, R.string.settings_data_section,
        Icons.Default.Key, Color(0xFF6366F1), SearchTarget.Section(SettingsSection.DATA),
        "automation secret key tasker macrodroid"
    ),
    SettingsSearchEntry(
        R.string.settings_automation_guide_title, R.string.settings_data_section,
        Icons.Default.Description, Color(0xFF6366F1), SearchTarget.Section(SettingsSection.DATA),
        "automation guide intents examples tasker macrodroid"
    ),
    SettingsSearchEntry(
        R.string.settings_delete_all_title, R.string.settings_data_section,
        Icons.Default.DeleteForever, Color(0xFFEF4444), SearchTarget.Section(SettingsSection.DATA),
        "delete all data wipe reset clear factory"
    ),

    // ── AI Features ──
    SettingsSearchEntry(
        R.string.ai_access_settings_title, R.string.settings_ai_section,
        Icons.Default.AutoAwesome, Color(0xFFEAB308), SearchTarget.Section(SettingsSection.AI),
        "claude chatgpt mcp relay dashboard pairing code proposals write mode caution session"
    ),
    SettingsSearchEntry(
        R.string.settings_ai_chat_title, R.string.settings_ai_section,
        Icons.Default.Psychology, Color(0xFFEAB308), SearchTarget.Section(SettingsSection.AI),
        "local ai chat model download qwen gemma offline hugging face"
    ),

    // ── Developer ──
    SettingsSearchEntry(
        R.string.settings_webhooks_title, R.string.settings_developer_section,
        Icons.Default.Webhook, Color(0xFF64748B), SearchTarget.Section(SettingsSection.DEVELOPER),
        "webhooks http post endpoint server"
    ),
    SettingsSearchEntry(
        R.string.settings_developer_mode_title, R.string.settings_developer_section,
        Icons.Default.BugReport, Color(0xFF64748B), SearchTarget.Section(SettingsSection.DEVELOPER),
        "developer mode debug demo diagnostics"
    ),

    // ── Help & About ──
    SettingsSearchEntry(
        R.string.faq_title, R.string.faq_title,
        Icons.AutoMirrored.Filled.Help, Color(0xFFF43F5E), SearchTarget.Screen(Faq),
        "help faq guide troubleshooting questions gotcha"
    ),
    SettingsSearchEntry(
        R.string.about_journey_title, R.string.settings_about_title,
        Icons.Default.Explore, Color(0xFFEAB308), SearchTarget.Screen(AppJourney),
        "who made this story journey author creator pennywise"
    ),
    SettingsSearchEntry(
        R.string.settings_about_title, R.string.settings_about_title,
        Icons.Default.Info, Color(0xFF6366F1), SearchTarget.Screen(About),
        "about version build upstream pennywise open source license beancount"
    ),
)
