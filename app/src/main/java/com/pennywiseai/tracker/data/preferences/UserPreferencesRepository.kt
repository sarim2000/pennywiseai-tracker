package com.pennywiseai.tracker.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pennywiseai.tracker.core.DateFormatStyle
import com.pennywiseai.tracker.core.NumberFormatStyle
import com.pennywiseai.tracker.core.TransactionWidgets
import com.pennywiseai.tracker.data.backup.SettingsSnapshot
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.preferences.HomeSection
import com.pennywiseai.tracker.data.preferences.HomeSectionLayout
import com.pennywiseai.tracker.data.preferences.HomeShortcut
import com.pennywiseai.tracker.data.preferences.HomeShortcutLayout
import com.pennywiseai.tracker.data.trip.TripNudgeState
import com.pennywiseai.tracker.data.trip.claimedNudge
import com.pennywiseai.tracker.data.trip.keepGoingNudge
import com.pennywiseai.tracker.domain.challenges.ChallengeState
import com.pennywiseai.tracker.domain.conscience.ConscienceCadence
import com.pennywiseai.tracker.domain.conscience.ConscienceCandidate
import com.pennywiseai.tracker.domain.conscience.ConscienceChoice
import com.pennywiseai.tracker.domain.conscience.ConscienceFeedback
import com.pennywiseai.tracker.domain.conscience.ConscienceFrequency
import com.pennywiseai.tracker.domain.conscience.ConscienceKind
import com.pennywiseai.tracker.domain.conscience.ConscienceLines
import com.pennywiseai.tracker.domain.conscience.ConscienceReaction
import com.pennywiseai.tracker.domain.conscience.ConscienceRemark
import com.pennywiseai.tracker.domain.conscience.ConscienceRemarks
import com.pennywiseai.tracker.domain.insights.insightCycleOf
import com.pennywiseai.tracker.domain.smsimport.SmsScanRecord
import com.pennywiseai.tracker.domain.spending.BudgetAlertTier
import com.pennywiseai.tracker.domain.spending.MoneyAlertRules
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

private val conscienceJson = Json { ignoreUnknownKeys = true }

/** The one DataStore file behind [UserPreferencesRepository]. Renaming it loses every setting. */
internal const val USER_PREFERENCES_STORE_NAME = "user_preferences"

/** Users who onboarded before all-time scanning existed keep the scan window they had. */
internal object SmsScanAllTimeMigration : androidx.datastore.core.DataMigration<Preferences> {
    override suspend fun cleanUp() {}

    override suspend fun migrate(currentData: Preferences): Preferences {
        val prefs = currentData.toMutablePreferences()
        val hasCompletedOnboarding = prefs[booleanPreferencesKey("has_completed_onboarding")] == true
        val hasAllTimeSet = prefs.contains(booleanPreferencesKey("sms_scan_all_time"))

        if (hasCompletedOnboarding && !hasAllTimeSet) {
            prefs[booleanPreferencesKey("sms_scan_all_time")] = false
        }
        return prefs
    }

    override suspend fun shouldMigrate(currentData: Preferences): Boolean {
        val hasCompletedOnboarding = currentData[booleanPreferencesKey("has_completed_onboarding")] == true
        val hasAllTimeSet = currentData.contains(booleanPreferencesKey("sms_scan_all_time"))
        return hasCompletedOnboarding && !hasAllTimeSet
    }
}

/**
 * Celebration claims meaning "what was already earned is recorded, without confetti"
 * ([UserPreferencesRepository.seedCelebrations]). A restore forgets them, so restored
 * history is recorded the same way.
 */
object CelebrationSeeds {
    const val ACHIEVEMENTS = "achievements_seeded"
    const val GOALS = "goals_seeded"
    val ALL = setOf(ACHIEVEMENTS, GOALS)
}

/**
 * Dismissal keys still worth keeping: those for [keepMonth], the month the cycle whose card
 * can still show ends in, or none when no card can. Keys look like `budget_month:2026-10:JOD:2026-10-01`.
 */
internal fun eligibleBudgetMonthDismissals(keys: Set<String>, keepMonth: YearMonth?): Set<String> {
    if (keepMonth == null) return emptySet()
    val prefix = "budget_month:$keepMonth:"
    return keys.filterTo(linkedSetOf()) { it.startsWith(prefix) }
}

/**
 * Settings that can't be parsed start over, setup included, instead of crashing every launch
 * until the user clears the app's data and loses their transactions with it. App lock may
 * have been on, so it comes back on: whoever holds the phone's screen lock can turn it off.
 * The saved step keeps setup open: with SMS access granted and none saved, the next launch
 * would take this for an upgrade from before setup existed and finish it unseen.
 */
internal val userPreferencesCorruptionHandler = ReplaceFileCorruptionHandler<Preferences> {
    preferencesOf(
        UserPreferencesRepository.PreferencesKeys.APP_LOCK_ENABLED to true,
        UserPreferencesRepository.PreferencesKeys.ONBOARDING_STEP to "WELCOME",
    )
}

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = USER_PREFERENCES_STORE_NAME,
    corruptionHandler = userPreferencesCorruptionHandler,
    produceMigrations = { _ -> listOf(SmsScanAllTimeMigration) }
)

/**
 * Whether the evening recap is on for someone who never touched its switch:
 * off, an opt-in from Settings → Notifications. The single source of that
 * default: the pref, the Settings switch and the scheduler all read it.
 */
const val DAILY_SUMMARY_DEFAULT = false

/** The name stored for someone who never gave one. */
const val DEFAULT_USER_NAME = "User"

@Singleton
open class UserPreferencesRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val transactionWidgets: TransactionWidgets
) : CurrencyPreferences,
    BudgetPreferences,
    ScanPreferences,
    PrivacyPreferences,
    NotificationPreferences,
    BackupPreferences,
    BillingPreferences,
    RecurringSuggestionPreferences,
    InsightPreferences {
    // Production always takes the delegate: a second DataStore on the same file throws.
    // The internal constructor exists so tests can give each case its own empty file.
    @Inject
    constructor(
        @ApplicationContext context: Context,
        transactionWidgets: TransactionWidgets
    ) : this(context.dataStore, transactionWidgets)

    internal object PreferencesKeys {
        val DARK_THEME_ENABLED = booleanPreferencesKey("dark_theme_enabled")
        val DYNAMIC_COLOR_ENABLED = booleanPreferencesKey("dynamic_color_enabled")
        val THEME_STYLE = stringPreferencesKey("theme_style")
        val ACCENT_COLOR = stringPreferencesKey("accent_color")
        val IS_AMOLED_MODE = booleanPreferencesKey("is_amoled_mode")
        val APP_FONT = stringPreferencesKey("app_font")
        val HAS_SKIPPED_SMS_PERMISSION = booleanPreferencesKey("has_skipped_sms_permission")
        val DEVELOPER_MODE_ENABLED = booleanPreferencesKey("developer_mode_enabled")
        val COUNT_CREDIT_AS_EXPENSE = booleanPreferencesKey("count_credit_as_expense")
        val SHOW_UNUSED_CARD_LIMIT = booleanPreferencesKey("show_unused_card_limit")
        val ATM_CASH_TO_WALLET = booleanPreferencesKey("atm_cash_to_wallet")
        val DAILY_SUMMARY_ENABLED = booleanPreferencesKey("daily_summary_enabled")
        val BACKGROUND_OEM_STEP_CONFIRMED_ON = stringPreferencesKey("background_oem_step_confirmed_on")
        val BUDGET_ALERTS_ENABLED = booleanPreferencesKey("budget_alerts_enabled")
        val WEEKLY_SUMMARY_ENABLED = booleanPreferencesKey("weekly_summary_enabled")
        val WEEKLY_SUMMARY_LAST_WEEK = stringPreferencesKey("weekly_summary_last_week")
        val REVIEW_PROMPT_HANDLED_YEAR = stringPreferencesKey("review_prompt_handled_year")
        val CONSCIENCE_ENABLED = booleanPreferencesKey("conscience_enabled")
        val CONSCIENCE_LOG = stringSetPreferencesKey("conscience_log")
        val CONSCIENCE_RETIRED_LINES = stringSetPreferencesKey("conscience_retired_lines")
        val CONSCIENCE_LIKED_LINES = stringSetPreferencesKey("conscience_liked_lines")
        val CONSCIENCE_MUTED_KINDS = stringSetPreferencesKey("conscience_muted_kinds")
        val CONSCIENCE_FREQUENCY = stringPreferencesKey("conscience_frequency")
        // Recent remarks (ConscienceRemark JSON) for the Conscience screen. Device-local.
        val CONSCIENCE_REMARKS = stringPreferencesKey("conscience_remarks")
        val SYSTEM_PROMPT = stringPreferencesKey("system_prompt")
        val HAS_SHOWN_SCAN_TUTORIAL = booleanPreferencesKey("has_shown_scan_tutorial")
        val ACTIVE_DOWNLOAD_ID = longPreferencesKey("active_download_id")
        val SMS_SCAN_MONTHS = intPreferencesKey("sms_scan_months")
        val SMS_SCAN_ALL_TIME = booleanPreferencesKey("sms_scan_all_time")
        val SMS_SCAN_USE_CUSTOM_DATE = booleanPreferencesKey("sms_scan_use_custom_date")
        val SMS_SCAN_CUSTOM_DATE = longPreferencesKey("sms_scan_custom_date")
        val LAST_SCAN_TIMESTAMP = longPreferencesKey("last_scan_timestamp")
        val LAST_SCAN_PERIOD = intPreferencesKey("last_scan_period")
        // The SMS check-up's view of the latest scan (SmsScanRecord JSON) and of the live
        // receiver. Device-local; never the incremental cursor above.
        val LAST_SCAN_RECORD = stringPreferencesKey("last_scan_record")
        val LAST_LIVE_SMS_AT = longPreferencesKey("last_live_sms_at")
        val HIDE_BANK_SMS_ALERTS = booleanPreferencesKey("hide_bank_sms_alerts")
        val BASE_CURRENCY = stringPreferencesKey("base_currency")

        // Calendar month ("2026-07") the monthly share prompt was last acted on or
        // dismissed. A month string rather than a day count: "30 days" drifts off the
        // month boundary this prompt is entirely about.
        val SHARE_PROMPT_HANDLED_MONTH = stringPreferencesKey("share_prompt_handled_month")
        // Device-local on purpose: kept out of the backup's PreferencesSnapshot (#945).
        val PRO_HOME_CARD_HANDLED = booleanPreferencesKey("pro_home_card_handled")
        val PAYDAY_SUGGESTION_HANDLED = booleanPreferencesKey("payday_suggestion_handled")
        // Recurring-bill suggestions the user marked "Not recurring", as
        // RecurringSuggestions.keyFor keys. Backed up (AppPreferences).
        val DISMISSED_RECURRING_SUGGESTIONS = stringSetPreferencesKey("dismissed_recurring_suggestions")
        // The Home "possible recurring bills" card: the suggestions it showed when
        // last dismissed, and when. It comes back only for a new suggestion, and
        // not within 30 days. Device-local.
        val RECURRING_HOME_CARD_SEEN = stringSetPreferencesKey("recurring_home_card_seen")
        val RECURRING_HOME_CARD_DISMISSED_AT = longPreferencesKey("recurring_home_card_dismissed_at")
        // The Home "tracking may miss transactions" card stays hidden until this epoch ms. Device-local.
        val TRACKING_CARD_SNOOZED_UNTIL = longPreferencesKey("tracking_card_snoozed_until")
        // "Track as … bill" on transaction alerts: "key|epochDay" per merchant
        // offered, to cap how often it's offered. Device-local.
        val RECURRING_OFFER_LOG = stringSetPreferencesKey("recurring_offer_log")
        // Insight ids dismissed this cycle (Insight.id names the cycle). Device-local.
        val DISMISSED_INSIGHTS = stringSetPreferencesKey("dismissed_insights")
        // Moments already celebrated with confetti ("goal_reached:12"), so each fires once. Device-local.
        val CELEBRATED_MOMENTS = stringSetPreferencesKey("celebrated_moments")
        // "Month ended under budget" cards the user closed ("budget_month:2026-10:INR"), one per currency. Device-local.
        val BUDGET_MONTH_CARD_DISMISSED = stringSetPreferencesKey("budget_month_cards_dismissed")
        // The first day ("2026-11-09") of the last week whose Home guess was answered or
        // dismissed. The guess itself is never stored. Device-local.
        val WEEKLY_GUESS_HANDLED_WEEK = stringPreferencesKey("weekly_guess_handled_week")
        // "Don't ask again" on the weekly guess card. Device-local, like the other Home cards' choices.
        val WEEKLY_GUESS_OFF = booleanPreferencesKey("weekly_guess_off")
        // Plan → Challenges: the running challenge and the last few results, as JSON. Device-local.
        val CHALLENGES = stringPreferencesKey("challenges")

        // App Lock preferences
        val APP_LOCK_ENABLED = booleanPreferencesKey("app_lock_enabled")
        val APP_LOCK_TIMEOUT_MINUTES = intPreferencesKey("app_lock_timeout_minutes")
        val LAST_AUTH_TIMESTAMP = longPreferencesKey("last_auth_timestamp")
        // Device-local: whether the "App Lock needs a screen lock" notice was shown.
        val APP_LOCK_NO_SCREEN_LOCK_NOTICE_SHOWN = booleanPreferencesKey("app_lock_no_screen_lock_notice_shown")
        // Device-local, like App Lock: mask every widget amount while App Lock is on. Unset = on.
        val HIDE_WIDGET_AMOUNTS_WHILE_LOCKED = booleanPreferencesKey("hide_widget_amounts_while_locked")

        // In-App Review preferences
        val FIRST_LAUNCH_TIME = longPreferencesKey("first_launch_time")
        val HAS_SHOWN_REVIEW_PROMPT = booleanPreferencesKey("has_shown_review_prompt")
        val LAST_REVIEW_PROMPT_TIME = longPreferencesKey("last_review_prompt_time")

        // Feature discovery
        val HAS_USED_FULL_RESYNC = booleanPreferencesKey("has_used_full_resync")

        // Pro tier — UI-cached entitlement to avoid first-frame flicker
        // while the BillingClient connects.
        val PRO_CACHED_IS_PRO = booleanPreferencesKey("pro_cached_is_pro")

        // Website-sold Pro (Dodo license key). Key + activation instance are
        // what Dodo needs to validate; validated_at drives the offline policy.
        val LICENSE_KEY = stringPreferencesKey("license_key")
        val LICENSE_INSTANCE_ID = stringPreferencesKey("license_instance_id")
        val LICENSE_VALIDATED_AT = longPreferencesKey("license_validated_at")
        val LICENSE_PRODUCT_NAME = stringPreferencesKey("license_product_name")

        // F-Droid support nudge — epoch-day of the last contextual "Support
        // development" prompt, so it stays frequency-capped.
        val SUPPORT_NUDGE_LAST_SHOWN_DAY = longPreferencesKey("support_nudge_last_shown_epoch_day")

        // Pro tier — statement-import monthly quota tracking.
        val LAST_STATEMENT_IMPORT_AT = longPreferencesKey("last_statement_import_at")
        val STATEMENT_COLUMN_MAPPINGS = stringPreferencesKey("statement_column_mappings")

        // What's New feature
        val LAST_SEEN_APP_VERSION = stringPreferencesKey("last_seen_app_version")

        // Monthly Budget
        val MONTHLY_BUDGET_LIMIT = stringPreferencesKey("monthly_budget_limit")

        // Budget Cycle Start Day (1..31, default 1 = calendar month)
        val BUDGET_CYCLE_START_DAY = intPreferencesKey("budget_cycle_start_day")

        // Unified Currency Mode
        val UNIFIED_CURRENCY_MODE = booleanPreferencesKey("unified_currency_mode")
        val DISPLAY_CURRENCY = stringPreferencesKey("display_currency")

        // Budget Groups Migration
        val HAS_MIGRATED_TO_BUDGET_GROUPS = booleanPreferencesKey("has_migrated_to_budget_groups")

        // Balance Visibility
        val BALANCE_HIDDEN = booleanPreferencesKey("balance_hidden")
        val SHAKE_TO_HIDE_AMOUNTS = booleanPreferencesKey("shake_to_hide_amounts")
        val SHAKE_TO_HIDE_HINT_SHOWN = booleanPreferencesKey("shake_to_hide_hint_shown")

        // Selected Profile
        val SELECTED_PROFILE_ID = longPreferencesKey("selected_profile_id")

        // Blur Effects
        val BLUR_EFFECTS_ENABLED = booleanPreferencesKey("blur_effects_enabled")
        val RED_SPENDING = booleanPreferencesKey("red_spending")

        // Navigation Bar Style
        val NAV_BAR_STYLE = stringPreferencesKey("nav_bar_style")

        // Routes of the bottom-bar tabs the user hid (#912)
        val HIDDEN_NAV_TABS = stringSetPreferencesKey("hidden_nav_tabs")

        // Number Format Style (digit grouping: Auto / Indian / International)
        val NUMBER_FORMAT_STYLE = stringPreferencesKey("number_format_style")
        val DATE_FORMAT_STYLE = stringPreferencesKey("date_format_style")

        // Analytics Chart Type
        val ANALYTICS_CHART_TYPE = stringPreferencesKey("analytics_chart_type")
        val ANALYTICS_GROUP_BY = stringPreferencesKey("analytics_group_by")

        // Cover Style
        val COVER_STYLE = stringPreferencesKey("cover_style")

        // Home screen section order / visibility (#770) — see HomeSectionLayout
        val HOME_SECTIONS = stringPreferencesKey("home_sections")

        // Home's shortcut row, in order — see HomeShortcutLayout
        val HOME_SHORTCUTS = stringPreferencesKey("home_shortcuts")

        // Accounts left out of Home's "Safe to spend", as "bankName_last4" keys
        val SAFE_TO_SPEND_EXCLUDED = stringSetPreferencesKey("safe_to_spend_excluded_accounts")

        // Profile & Onboarding
        val USER_NAME = stringPreferencesKey("user_name")
        val PROFILE_IMAGE_URI = stringPreferencesKey("profile_image_uri")
        val PROFILE_BACKGROUND_COLOR = intPreferencesKey("profile_background_color")
        val HAS_COMPLETED_ONBOARDING = booleanPreferencesKey("has_completed_onboarding")
        val MAIN_ACCOUNT_KEY = stringPreferencesKey("main_account_key")
        // The onboarding step reached (an OnBoardingStep name), so a killed app resumes there.
        val ONBOARDING_STEP = stringPreferencesKey("onboarding_step")
        // The currency the user picked on Welcome; present only for an explicit pick, never a guess.
        // Not the base currency: that is only written when onboarding finishes.
        val ONBOARDING_CURRENCY = stringPreferencesKey("onboarding_currency")
        // True once the user explicitly picks a currency in the Settings selector.
        // While true, the main-account-derived currency must not override their choice.
        val BASE_CURRENCY_USER_SET = booleanPreferencesKey("base_currency_user_set")

        // UPI VPA → contact name lookup (opt-in; gated by READ_CONTACTS).
        val USE_CONTACTS_FOR_VPA = booleanPreferencesKey("use_contacts_for_vpa")

        // The user's own UPI ID, for asking people to pay their share of a split bill (#346).
        val UPI_ID = stringPreferencesKey("upi_id")

        // Scheduled folder backup (SAF tree URI; shared by standard and F-Droid).
        val SCHEDULED_FOLDER_BACKUP_ENABLED = booleanPreferencesKey("scheduled_folder_backup_enabled")
        val SCHEDULED_FOLDER_BACKUP_TREE_URI = stringPreferencesKey("scheduled_folder_backup_tree_uri")
        val SCHEDULED_FOLDER_BACKUP_LAST_TIMESTAMP = longPreferencesKey("scheduled_folder_backup_last_timestamp")
        val SCHEDULED_FOLDER_BACKUP_LAST_SKIPPED_RECEIPTS = intPreferencesKey("scheduled_folder_backup_last_skipped_receipts")

        // Embed receipt photos in backups (#839). Manual export defaults ON;
        // the daily folder backup defaults OFF (photos make every copy large).
        val EXPORT_INCLUDE_RECEIPTS = booleanPreferencesKey("export_include_receipts")
        val FOLDER_BACKUP_INCLUDE_RECEIPTS = booleanPreferencesKey("folder_backup_include_receipts")
    }

    /**
     * Which keys a backup carries in [SettingsSnapshot] and restores. Every key in
     * [PreferencesKeys] sits in exactly one bucket (SettingsBackupTest checks), so a
     * new setting has to decide whether it travels.
     */
    internal object SettingsBackup {
        private val K = PreferencesKeys

        val BOOLEANS = listOf(
            K.DARK_THEME_ENABLED, K.DYNAMIC_COLOR_ENABLED, K.IS_AMOLED_MODE, K.DEVELOPER_MODE_ENABLED,
            K.COUNT_CREDIT_AS_EXPENSE, K.ATM_CASH_TO_WALLET, K.DAILY_SUMMARY_ENABLED, K.BUDGET_ALERTS_ENABLED,
            K.WEEKLY_SUMMARY_ENABLED, K.CONSCIENCE_ENABLED, K.SMS_SCAN_ALL_TIME, K.SMS_SCAN_USE_CUSTOM_DATE,
            K.UNIFIED_CURRENCY_MODE, K.BALANCE_HIDDEN, K.SHAKE_TO_HIDE_AMOUNTS, K.BLUR_EFFECTS_ENABLED, K.RED_SPENDING,
            K.BASE_CURRENCY_USER_SET, K.USE_CONTACTS_FOR_VPA, K.EXPORT_INCLUDE_RECEIPTS,
            K.FOLDER_BACKUP_INCLUDE_RECEIPTS, K.SHOW_UNUSED_CARD_LIMIT
        )
        val INTS = listOf(K.SMS_SCAN_MONTHS, K.BUDGET_CYCLE_START_DAY, K.PROFILE_BACKGROUND_COLOR)
        val LONGS = listOf(K.SMS_SCAN_CUSTOM_DATE, K.SELECTED_PROFILE_ID)
        val STRINGS = listOf(
            K.THEME_STYLE, K.ACCENT_COLOR, K.APP_FONT, K.SYSTEM_PROMPT, K.BASE_CURRENCY,
            K.STATEMENT_COLUMN_MAPPINGS, K.DISPLAY_CURRENCY, K.NAV_BAR_STYLE,
            K.NUMBER_FORMAT_STYLE, K.DATE_FORMAT_STYLE, K.ANALYTICS_CHART_TYPE, K.ANALYTICS_GROUP_BY,
            K.COVER_STYLE, K.HOME_SECTIONS, K.HOME_SHORTCUTS, K.USER_NAME, K.PROFILE_IMAGE_URI, K.MAIN_ACCOUNT_KEY,
            K.CONSCIENCE_FREQUENCY
        )
        val STRING_SETS = listOf(
            K.CONSCIENCE_RETIRED_LINES, K.CONSCIENCE_LIKED_LINES, K.CONSCIENCE_MUTED_KINDS, K.HIDDEN_NAV_TABS,
            K.SAFE_TO_SPEND_EXCLUDED
        )

        /** User text or account identifiers: only in FULL exports, like the rest of the PII. */
        val FULL_ONLY = setOf(
            K.SYSTEM_PROMPT, K.STATEMENT_COLUMN_MAPPINGS, K.USER_NAME, K.MAIN_ACCOUNT_KEY, K.SAFE_TO_SPEND_EXCLUDED
        ).map { it.name }.toSet()

        /**
         * Still carried, by the older explicit sections of PreferencesSnapshot, with their
         * own merge rules (additive lists; UPI and license only fill an empty slot).
         */
        val IN_LEGACY_SECTIONS = setOf(
            K.DISMISSED_RECURRING_SUGGESTIONS, K.UPI_ID, K.LICENSE_KEY, K.LICENSE_INSTANCE_ID, K.HAS_SKIPPED_SMS_PERMISSION,
            K.HAS_SHOWN_SCAN_TUTORIAL, K.LAST_SCAN_TIMESTAMP, K.LAST_SCAN_PERIOD, K.FIRST_LAUNCH_TIME,
            K.HAS_SHOWN_REVIEW_PROMPT, K.LAST_REVIEW_PROMPT_TIME
        ).map { it.name }.toSet()

        /**
         * Stays on this device: delivery watermarks, nudge/"seen" flags, caches, one-shot
         * migrations, the SAF folder grant, App Lock (a security choice the new device's
         * owner makes) and onboarding (a restore always runs after it).
         */
        val DEVICE_ONLY = setOf(
            K.BACKGROUND_OEM_STEP_CONFIRMED_ON, K.WEEKLY_SUMMARY_LAST_WEEK, K.REVIEW_PROMPT_HANDLED_YEAR,
            K.CONSCIENCE_LOG, K.CONSCIENCE_REMARKS, K.ACTIVE_DOWNLOAD_ID, K.SHARE_PROMPT_HANDLED_MONTH, K.PRO_HOME_CARD_HANDLED,
            K.PAYDAY_SUGGESTION_HANDLED, K.RECURRING_HOME_CARD_SEEN, K.RECURRING_HOME_CARD_DISMISSED_AT,
            K.TRACKING_CARD_SNOOZED_UNTIL, K.RECURRING_OFFER_LOG, K.DISMISSED_INSIGHTS, K.CELEBRATED_MOMENTS,
            K.BUDGET_MONTH_CARD_DISMISSED,
            K.WEEKLY_GUESS_HANDLED_WEEK, K.WEEKLY_GUESS_OFF,
            K.CHALLENGES, K.APP_LOCK_ENABLED, K.APP_LOCK_TIMEOUT_MINUTES, K.LAST_AUTH_TIMESTAMP,
            K.APP_LOCK_NO_SCREEN_LOCK_NOTICE_SHOWN, K.HIDE_WIDGET_AMOUNTS_WHILE_LOCKED, K.HAS_USED_FULL_RESYNC,
            K.PRO_CACHED_IS_PRO, K.LICENSE_VALIDATED_AT, K.LICENSE_PRODUCT_NAME, K.SUPPORT_NUDGE_LAST_SHOWN_DAY,
            K.LAST_STATEMENT_IMPORT_AT, K.LAST_SEEN_APP_VERSION, K.MONTHLY_BUDGET_LIMIT,
            K.HAS_MIGRATED_TO_BUDGET_GROUPS, K.SHAKE_TO_HIDE_HINT_SHOWN, K.HAS_COMPLETED_ONBOARDING, K.ONBOARDING_STEP,
            K.ONBOARDING_CURRENCY,
            K.SCHEDULED_FOLDER_BACKUP_ENABLED, K.SCHEDULED_FOLDER_BACKUP_TREE_URI,
            K.SCHEDULED_FOLDER_BACKUP_LAST_TIMESTAMP, K.SCHEDULED_FOLDER_BACKUP_LAST_SKIPPED_RECEIPTS,
            K.LAST_SCAN_RECORD, K.LAST_LIVE_SMS_AT, K.HIDE_BANK_SMS_ALERTS
        ).map { it.name }.toSet()

        // A photo is a file on the old phone; only a built-in avatar means anything elsewhere.
        const val AVATAR_SCHEME = "avatar://"
    }

    /**
     * The backed-up settings as they are now; an unset key travels as null so a restore
     * resets it. [full] adds [SettingsBackup.FULL_ONLY].
     */
    suspend fun exportSettings(full: Boolean): SettingsSnapshot {
        val prefs = dataStore.data.first()
        fun <T> List<Preferences.Key<T>>.snapshot(): Map<String, T?> =
            filter { full || it.name !in SettingsBackup.FULL_ONLY }.associate { it.name to prefs[it] }
        val strings = SettingsBackup.STRINGS.snapshot().toMutableMap()
        val image = strings[PreferencesKeys.PROFILE_IMAGE_URI.name]
        if (image != null && !image.startsWith(SettingsBackup.AVATAR_SCHEME)) {
            strings.remove(PreferencesKeys.PROFILE_IMAGE_URI.name)
        }
        return SettingsSnapshot(
            booleans = SettingsBackup.BOOLEANS.snapshot(),
            ints = SettingsBackup.INTS.snapshot(),
            longs = SettingsBackup.LONGS.snapshot(),
            strings = strings,
            stringSets = SettingsBackup.STRING_SETS.snapshot().mapValues { (_, v) -> v?.sorted() }
        )
    }

    /**
     * Writes the snapshot's settings in one edit: a present value wins, a present null
     * resets, a missing key is left alone. Only allowlisted keys of the right type are
     * read. [profileId] maps the backup's profile id to this device's (null = gone).
     */
    suspend fun restoreSettings(snapshot: SettingsSnapshot, profileId: (Long) -> Long?) {
        var hiddenChanged = false
        dataStore.edit { prefs ->
            val hiddenBefore = prefs[PreferencesKeys.BALANCE_HIDDEN]
            fun <T : Any> List<Preferences.Key<T>>.restore(values: Map<String, T?>, accept: (Preferences.Key<T>, T) -> T? = { _, v -> v }) {
                for (key in this) {
                    if (key.name !in values) continue
                    val value = values[key.name]?.let { accept(key, it) }
                    if (value == null) prefs.remove(key) else prefs[key] = value
                }
            }
            SettingsBackup.BOOLEANS.restore(snapshot.booleans)
            SettingsBackup.INTS.restore(snapshot.ints)
            SettingsBackup.LONGS.restore(snapshot.longs) { key, v ->
                if (key == PreferencesKeys.SELECTED_PROFILE_ID) profileId(v) else v
            }
            // Not an avatar = a photo path from another phone: skip it, keep this one's.
            SettingsBackup.STRINGS.restore(
                snapshot.strings.filter { (name, v) ->
                    name != PreferencesKeys.PROFILE_IMAGE_URI.name || v == null || v.startsWith(SettingsBackup.AVATAR_SCHEME)
                }
            )
            SettingsBackup.STRING_SETS.restore(snapshot.stringSets.mapValues { (_, v) -> v?.toSet() })
            hiddenChanged = prefs[PreferencesKeys.BALANCE_HIDDEN] != hiddenBefore
        }
        // A restored eye changes what the widgets mask, which their data rebuild alone may not redraw.
        if (hiddenChanged) transactionWidgets.redraw()
    }

    private companion object {
        // F-Droid support nudge: at most one contextual prompt per this many days.
        const val SUPPORT_NUDGE_COOLDOWN_DAYS = 30L
    }

    val userPreferences: Flow<UserPreferences> = dataStore.data
        .map { preferences ->
            UserPreferences(
                isDarkThemeEnabled = preferences[PreferencesKeys.DARK_THEME_ENABLED],
                isDynamicColorEnabled = preferences[PreferencesKeys.DYNAMIC_COLOR_ENABLED] ?: false,
                themeStyle = preferences[PreferencesKeys.THEME_STYLE]?.let {
                    try { ThemeStyle.valueOf(it) } catch (_: Exception) { ThemeStyle.DYNAMIC }
                } ?: ThemeStyle.DYNAMIC,
                accentColor = preferences[PreferencesKeys.ACCENT_COLOR]?.let {
                    try { AccentColor.valueOf(it) } catch (_: Exception) { AccentColor.SURFACE }
                } ?: AccentColor.SURFACE,
                isAmoledMode = preferences[PreferencesKeys.IS_AMOLED_MODE] ?: false,
                // Absent until the user picks a font, so "never chose" follows the default.
                appFont = preferences[PreferencesKeys.APP_FONT]?.let {
                    try { AppFont.valueOf(it) } catch (_: Exception) { AppFont.DEFAULT }
                } ?: AppFont.DEFAULT,
                hasSkippedSmsPermission = preferences[PreferencesKeys.HAS_SKIPPED_SMS_PERMISSION] ?: false,
                isDeveloperModeEnabled = preferences[PreferencesKeys.DEVELOPER_MODE_ENABLED] ?: false,
                hasShownScanTutorial = preferences[PreferencesKeys.HAS_SHOWN_SCAN_TUTORIAL] ?: false,
                smsScanMonths = preferences[PreferencesKeys.SMS_SCAN_MONTHS] ?: 3,
                smsScanAllTime = preferences[PreferencesKeys.SMS_SCAN_ALL_TIME] ?: true,
                baseCurrency = preferences[PreferencesKeys.BASE_CURRENCY] ?: "INR",
                unifiedCurrencyMode = preferences[PreferencesKeys.UNIFIED_CURRENCY_MODE] ?: false,
                displayCurrency = preferences[PreferencesKeys.DISPLAY_CURRENCY]
                    ?: preferences[PreferencesKeys.BASE_CURRENCY] ?: "INR",
                blurEffectsEnabled = preferences[PreferencesKeys.BLUR_EFFECTS_ENABLED] ?: true,
                redSpending = preferences[PreferencesKeys.RED_SPENDING] ?: true,
                navBarStyle = preferences[PreferencesKeys.NAV_BAR_STYLE]?.let {
                    try { NavBarStyle.valueOf(it) } catch (_: Exception) { NavBarStyle.FLOATING }
                } ?: NavBarStyle.FLOATING,
                hiddenNavTabs = preferences[PreferencesKeys.HIDDEN_NAV_TABS] ?: emptySet(),
                coverStyle = preferences[PreferencesKeys.COVER_STYLE]?.let {
                    try { CoverStyle.valueOf(it) } catch (_: Exception) { CoverStyle.AURORA }
                } ?: CoverStyle.AURORA,
                userName = preferences[PreferencesKeys.USER_NAME] ?: DEFAULT_USER_NAME,
                profileImageUri = preferences[PreferencesKeys.PROFILE_IMAGE_URI]
                    ?: if (preferences[PreferencesKeys.HAS_COMPLETED_ONBOARDING] == true) "avatar://0" else null,
                profileBackgroundColor = preferences[PreferencesKeys.PROFILE_BACKGROUND_COLOR] ?: 0,
                hasCompletedOnboarding = preferences[PreferencesKeys.HAS_COMPLETED_ONBOARDING] ?: false,
                mainAccountKey = preferences[PreferencesKeys.MAIN_ACCOUNT_KEY]
            )
        }

    override val baseCurrency: Flow<String> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.BASE_CURRENCY] ?: "INR"
        }

    override val unifiedCurrencyMode: Flow<Boolean> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.UNIFIED_CURRENCY_MODE] ?: false
        }

    override val displayCurrency: Flow<String> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.DISPLAY_CURRENCY]
                ?: preferences[PreferencesKeys.BASE_CURRENCY] ?: "INR"
        }

    val isDeveloperModeEnabled: Flow<Boolean> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.DEVELOPER_MODE_ENABLED] ?: false
        }

    /**
     * When true, credit-card spend (TransactionType.CREDIT) is folded into the
     * fixed "expenses / spent" totals (Home card) instead
     * of being kept as a separate figure. Default off. The filter-driven
     * Analytics screen is unaffected — it already lets users select the Credit
     * type to view card spend. (#705)
     */
    val countCreditCardAsExpense: Flow<Boolean> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.COUNT_CREDIT_AS_EXPENSE] ?: false
        }

    /** The "Unused card limit" row at the end of Home's accounts list (#1845). Default on. */
    val showUnusedCardLimit: Flow<Boolean> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.SHOW_UNUSED_CARD_LIMIT] ?: true }

    val numberFormatStyle: Flow<NumberFormatStyle> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.NUMBER_FORMAT_STYLE]?.let {
                try {
                    NumberFormatStyle.valueOf(it)
                } catch (_: Exception) {
                    NumberFormatStyle.AUTO
                }
            } ?: NumberFormatStyle.AUTO
        }

    val dateFormatStyle: Flow<DateFormatStyle> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.DATE_FORMAT_STYLE]
                ?.let { name -> DateFormatStyle.entries.firstOrNull { it.name == name } }
                ?: DateFormatStyle.AUTO
        }

    suspend fun updateDarkThemeEnabled(enabled: Boolean?) {
        dataStore.edit { preferences ->
            if (enabled == null) {
                preferences.remove(PreferencesKeys.DARK_THEME_ENABLED)
            } else {
                preferences[PreferencesKeys.DARK_THEME_ENABLED] = enabled
            }
        }
    }

    suspend fun updateDynamicColorEnabled(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.DYNAMIC_COLOR_ENABLED] = enabled
        }
    }

    suspend fun updateThemeStyle(themeStyle: ThemeStyle) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.THEME_STYLE] = themeStyle.name
        }
    }

    suspend fun updateAccentColor(accentColor: AccentColor) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.ACCENT_COLOR] = accentColor.name
        }
    }

    suspend fun updateAmoledMode(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.IS_AMOLED_MODE] = enabled
        }
    }

    suspend fun updateAppFont(appFont: AppFont) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.APP_FONT] = appFont.name
        }
    }

    suspend fun updateSkippedSmsPermission(skipped: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.HAS_SKIPPED_SMS_PERMISSION] = skipped
        }
    }

    suspend fun setDeveloperModeEnabled(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.DEVELOPER_MODE_ENABLED] = enabled
        }
    }

    override val atmCashToWallet: Flow<Boolean> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.ATM_CASH_TO_WALLET] ?: false }

    suspend fun setAtmCashToWallet(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.ATM_CASH_TO_WALLET] = enabled
        }
    }

    suspend fun setCountCreditCardAsExpense(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.COUNT_CREDIT_AS_EXPENSE] = enabled
        }
    }

    suspend fun setShowUnusedCardLimit(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.SHOW_UNUSED_CARD_LIMIT] = enabled
        }
    }

    /** The 9 PM recap notification (DailySummaryWorker); default in [DAILY_SUMMARY_DEFAULT]. */
    override val dailySummaryEnabled: Flow<Boolean> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.DAILY_SUMMARY_ENABLED] ?: DAILY_SUMMARY_DEFAULT }

    override suspend fun setDailySummaryEnabled(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.DAILY_SUMMARY_ENABLED] = enabled
        }
    }

    /**
     * The device the user said the manufacturer step is done on: the setting lives
     * on that phone, so a phone transfer must not carry the answer over. Not in backups.
     */
    val backgroundOemStepConfirmedOn: Flow<String?> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.BACKGROUND_OEM_STEP_CONFIRMED_ON] }

    suspend fun setBackgroundOemStepConfirmedOn(device: String?) {
        dataStore.edit { preferences ->
            if (device != null) {
                preferences[PreferencesKeys.BACKGROUND_OEM_STEP_CONFIRMED_ON] = device
            } else {
                preferences.remove(PreferencesKeys.BACKGROUND_OEM_STEP_CONFIRMED_ON)
            }
        }
    }

    /** Budget notifications (MoneyAlertWorker); an opt-in from Settings → Notifications. */
    override val budgetAlertsEnabled: Flow<Boolean> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.BUDGET_ALERTS_ENABLED] ?: false }

    override suspend fun setBudgetAlertsEnabled(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.BUDGET_ALERTS_ENABLED] = enabled
        }
    }

    /**
     * Atomically records that this budget's [tier] alert is due for [window].
     * True at most once, across concurrent checks: see [MoneyAlertRules.nextBudgetLatch].
     * Stays on this device, outside backups: a restore can only cost one more true alert.
     */
    // ponytail: a deleted budget leaves its short key behind; sweep if budgets ever churn.
    override suspend fun claimBudgetAlert(budgetId: Long, window: String, tier: BudgetAlertTier): Boolean {
        val key = stringPreferencesKey("budget_alert_$budgetId")
        var claimed = false
        dataStore.edit { preferences ->
            MoneyAlertRules.nextBudgetLatch(preferences[key], window, tier)?.let {
                preferences[key] = it
                claimed = true
            }
        }
        return claimed
    }

    /** True once per dip of this account under its threshold; [isLow] false rearms it. */
    override suspend fun claimLowBalanceAlert(bankName: String, accountLast4: String, isLow: Boolean): Boolean {
        val key = lowBalanceToldKey(bankName, accountLast4)
        var claimed = false
        dataStore.edit { preferences ->
            if (!isLow) {
                preferences.remove(key)
            } else if (preferences[key] != true) {
                preferences[key] = true
                claimed = true
            }
        }
        return claimed
    }

    /** A rename is the same account in the same dip, so what it was told goes with it. */
    override suspend fun moveLowBalanceAlert(oldBankName: String, accountLast4: String, newBankName: String) {
        val oldKey = lowBalanceToldKey(oldBankName, accountLast4)
        dataStore.edit { preferences ->
            if (preferences[oldKey] == true) {
                preferences.remove(oldKey)
                preferences[lowBalanceToldKey(newBankName, accountLast4)] = true
            }
        }
    }

    private fun lowBalanceToldKey(bankName: String, accountLast4: String) =
        booleanPreferencesKey("low_balance_told_$bankName|$accountLast4")

    /**
     * One dynamic key per trip, like the budget and low-balance alert latches: it is in no
     * SettingsBackup bucket, so it never leaves this device, and a restore can only cost one more nudge.
     */
    private fun tripNudgeKey(tripId: Long) = stringPreferencesKey("trip_nudge_$tripId")

    override suspend fun claimTripNudge(trip: TransactionGroupEntity, now: LocalDateTime): Boolean {
        val key = tripNudgeKey(trip.id)
        var claimed = false
        dataStore.edit { preferences ->
            claimedNudge(trip, now, TripNudgeState.decode(preferences[key]))?.let {
                preferences[key] = it.encode()
                claimed = true
            }
        }
        return claimed
    }

    override suspend fun keepTripGoing(trip: TransactionGroupEntity, now: LocalDateTime): Boolean {
        val key = tripNudgeKey(trip.id)
        var kept = false
        dataStore.edit { preferences ->
            keepGoingNudge(trip, now)?.let {
                preferences[key] = it.encode()
                kept = true
            }
        }
        return kept
    }

    override suspend fun clearTripNudge(tripId: Long) {
        dataStore.edit { it.remove(tripNudgeKey(tripId)) }
    }

    override val conscienceEnabled: Flow<Boolean> = dataStore.data
        .map { it[PreferencesKeys.CONSCIENCE_ENABLED] ?: false }

    override suspend fun setConscienceEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            // Settle the kinds before the switch moves, since an unset list reads by the switch:
            // an earlier opt-in keeps its kinds through off and on, and a new one gets them all.
            if (PreferencesKeys.CONSCIENCE_MUTED_KINDS !in prefs) {
                prefs[PreferencesKeys.CONSCIENCE_MUTED_KINDS] = prefs.conscienceMutedKinds().mapTo(mutableSetOf()) { it.name }
            }
            prefs[PreferencesKeys.CONSCIENCE_ENABLED] = enabled
        }
    }

    override val conscienceFrequency: Flow<ConscienceFrequency> = dataStore.data.map { it.conscienceFrequency() }

    override suspend fun setConscienceFrequency(frequency: ConscienceFrequency) {
        dataStore.edit { it[PreferencesKeys.CONSCIENCE_FREQUENCY] = frequency.name }
    }

    private fun Preferences.conscienceFrequency(): ConscienceFrequency =
        ConscienceFrequency.entries.firstOrNull { it.name == this[PreferencesKeys.CONSCIENCE_FREQUENCY] }
            ?: ConscienceFrequency.NORMAL

    override val conscienceMutedKinds: Flow<Set<ConscienceKind>> = dataStore.data.map { it.conscienceMutedKinds() }

    /**
     * Never written while the switch is on: it was turned on before the other kinds existed
     * (or restored from a backup made then), so only the kinds agreed to then speak. The
     * rest start off, as switches on the screen. Nobody is upgraded silently.
     */
    private fun Preferences.conscienceMutedKinds(): Set<ConscienceKind> {
        val names = this[PreferencesKeys.CONSCIENCE_MUTED_KINDS]
            ?: return if (this[PreferencesKeys.CONSCIENCE_ENABLED] == true) ConscienceKind.ADDED_LATER else emptySet()
        return ConscienceKind.entries.filter { it.name in names }.toSet()
    }

    override suspend fun setConscienceKindEnabled(kind: ConscienceKind, enabled: Boolean) {
        dataStore.edit { prefs ->
            val muted = prefs[PreferencesKeys.CONSCIENCE_MUTED_KINDS]
                ?: prefs.conscienceMutedKinds().mapTo(mutableSetOf()) { it.name }
            prefs[PreferencesKeys.CONSCIENCE_MUTED_KINDS] = if (enabled) muted - kind.name else muted + kind.name
        }
    }

    override val conscienceFeedback: Flow<ConscienceFeedback> = dataStore.data.map { it.conscienceFeedback() }

    private fun Preferences.conscienceFeedback() = ConscienceFeedback(
        liked = this[PreferencesKeys.CONSCIENCE_LIKED_LINES].orEmpty(),
        retired = this[PreferencesKeys.CONSCIENCE_RETIRED_LINES].orEmpty(),
    )

    private fun MutablePreferences.setConscienceFeedback(feedback: ConscienceFeedback) {
        this[PreferencesKeys.CONSCIENCE_LIKED_LINES] = feedback.liked
        this[PreferencesKeys.CONSCIENCE_RETIRED_LINES] = feedback.retired
    }

    /** Newest first. Each read applies the 30-day cutoff, so reopening the screen drops expired remarks. */
    override val conscienceRemarks: Flow<List<ConscienceRemark>> = dataStore.data.map { it.conscienceRemarks() }

    // Every reader goes through here, and every write stores what it read, so expired remarks also leave storage.
    private fun Preferences.conscienceRemarks(nowMillis: Long = System.currentTimeMillis()): List<ConscienceRemark> {
        val raw = this[PreferencesKeys.CONSCIENCE_REMARKS] ?: return emptyList()
        val items = runCatching { conscienceJson.parseToJsonElement(raw).jsonArray }.getOrNull() ?: return emptyList()
        // One by one: a remark this build can't read (a kind renamed since) is skipped, not the list lost.
        val remarks = items.mapNotNull { runCatching { conscienceJson.decodeFromJsonElement<ConscienceRemark>(it) }.getOrNull() }
        return ConscienceRemarks.fresh(remarks, nowMillis)
    }

    /**
     * True when the reaction landed: the remark took it, or the line's standing changed.
     * False when the remark already had a reaction, or, for a remark that's gone, the line
     * already stood that way. That's what a confirmation promises.
     */
    override suspend fun reactToConscience(remarkId: Long, lineKey: String, reaction: ConscienceReaction): Boolean {
        var changed = false
        dataStore.edit { prefs ->
            changed = false
            val before = prefs.conscienceFeedback()
            val stored = prefs.conscienceRemarks()
            val (remarks, feedback) = ConscienceRemarks.react(stored, before, remarkId, lineKey, reaction) ?: return@edit
            // A tap on a remark that isn't stored only rates its line: no list to write.
            if (remarks != stored) prefs[PreferencesKeys.CONSCIENCE_REMARKS] = conscienceJson.encodeToString(remarks)
            prefs.setConscienceFeedback(feedback)
            changed = feedback != before || remarks != stored
        }
        return changed
    }

    /**
     * Every like and retirement in [contentLocale] undone, and its remarks open to a reaction
     * again. Another language's lines keep theirs: the screen there counts and resets them.
     */
    override suspend fun resetConscienceFeedback(contentLocale: String) {
        dataStore.edit { prefs ->
            val feedback = prefs.conscienceFeedback()
            val reset = feedback.inLanguage(contentLocale)
            prefs.setConscienceFeedback(ConscienceFeedback(feedback.liked - reset.liked, feedback.retired - reset.retired))
            val stored = prefs.conscienceRemarks()
            val remarks = stored.map { if (ConscienceLines.isIn(contentLocale, it.lineKey)) it.copy(reaction = null) else it }
            if (remarks != stored) prefs[PreferencesKeys.CONSCIENCE_REMARKS] = conscienceJson.encodeToString(remarks)
        }
    }

    /**
     * Spends a slot (unless the remark is only saved overnight, see [ConscienceCadence.record]),
     * picks the comment and stores it as a remark in one edit: the SMS
     * receiver and the notification listener can race, and only one may get the slot.
     * The switch and the muted kinds are re-read here, since they can change while the
     * history is read. Null when the cadence says no, no candidate has a line left, or
     * [remarkFor] can't render the choice.
     */
    override suspend fun tryClaimConscience(
        candidates: List<ConscienceCandidate>,
        contentLocale: String,
        nowMillis: Long,
        todayEpochDay: Long,
        random: Random,
        remarkFor: (ConscienceChoice) -> ConscienceRemark?,
    ): ConscienceRemark? {
        var claimed: ConscienceRemark? = null
        dataStore.edit { prefs ->
            claimed = null
            if (prefs[PreferencesKeys.CONSCIENCE_ENABLED] != true) return@edit
            val muted = prefs.conscienceMutedKinds()
            val log = ConscienceCadence.decode(prefs[PreferencesKeys.CONSCIENCE_LOG] ?: emptySet())
            val choice = ConscienceCadence.choose(
                candidates.filter { it.fact.kind !in muted }, log, prefs.conscienceFeedback(),
                prefs.conscienceFrequency(), contentLocale, nowMillis, todayEpochDay, random
            ) ?: return@edit
            val remark = remarkFor(choice) ?: return@edit
            prefs[PreferencesKeys.CONSCIENCE_LOG] =
                ConscienceCadence.encode(ConscienceCadence.record(log, choice, nowMillis, todayEpochDay, spendsSlot = remark.notified))
            prefs[PreferencesKeys.CONSCIENCE_REMARKS] =
                conscienceJson.encodeToString(ConscienceRemarks.add(prefs.conscienceRemarks(nowMillis), remark, nowMillis))
            claimed = remark
        }
        return claimed
    }

    suspend fun updateSystemPrompt(prompt: String) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.SYSTEM_PROMPT] = prompt
        }
    }

    fun getSystemPrompt(): Flow<String?> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.SYSTEM_PROMPT]
        }

    suspend fun markScanTutorialShown() {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.HAS_SHOWN_SCAN_TUTORIAL] = true
        }
    }

    suspend fun getActiveDownloadId(): Long? {
        return dataStore.data
            .map { preferences -> preferences[PreferencesKeys.ACTIVE_DOWNLOAD_ID] }
            .first()
    }

    suspend fun clearActiveDownloadId() {
        dataStore.edit { preferences ->
            preferences.remove(PreferencesKeys.ACTIVE_DOWNLOAD_ID)
        }
    }

    override val smsScanMonths: Flow<Int> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.SMS_SCAN_MONTHS] ?: 3 // Default to 3 months
        }

    override suspend fun updateSmsScanMonths(months: Int) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.SMS_SCAN_MONTHS] = months
        }
    }

    override suspend fun getSmsScanMonths(): Int {
        return dataStore.data
            .map { preferences -> preferences[PreferencesKeys.SMS_SCAN_MONTHS] ?: 3 }
            .first()
    }

    override val smsScanAllTime: Flow<Boolean> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.SMS_SCAN_ALL_TIME] ?: true
        }

    override suspend fun updateSmsScanAllTime(allTime: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.SMS_SCAN_ALL_TIME] = allTime
        }
    }

    override suspend fun getSmsScanAllTime(): Boolean {
        return dataStore.data
            .map { preferences -> preferences[PreferencesKeys.SMS_SCAN_ALL_TIME] ?: true }
            .first()
    }

    override val smsScanUseCustomDate: Flow<Boolean> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.SMS_SCAN_USE_CUSTOM_DATE] ?: false
        }

    override suspend fun updateSmsScanUseCustomDate(useCustomDate: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.SMS_SCAN_USE_CUSTOM_DATE] = useCustomDate
        }
    }

    override suspend fun getSmsScanUseCustomDate(): Boolean {
        return dataStore.data
            .map { preferences -> preferences[PreferencesKeys.SMS_SCAN_USE_CUSTOM_DATE] ?: false }
            .first()
    }

    override val smsScanCustomDate: Flow<Long?> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.SMS_SCAN_CUSTOM_DATE] }

    override suspend fun updateSmsScanCustomDate(dateMillis: Long) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.SMS_SCAN_CUSTOM_DATE] = dateMillis
        }
    }

    override suspend fun getSmsScanCustomDate(): Long? {
        return dataStore.data
            .map { preferences -> preferences[PreferencesKeys.SMS_SCAN_CUSTOM_DATE] }
            .first()
    }

    override suspend fun setLastScanTimestamp(timestamp: Long) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.LAST_SCAN_TIMESTAMP] = timestamp
        }
    }

    override suspend fun setLastScanPeriod(period: Int) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.LAST_SCAN_PERIOD] = period
        }
    }

    override val lastScanRecord: Flow<SmsScanRecord?> = dataStore.data
        .map { preferences -> SmsScanRecord.fromJson(preferences[PreferencesKeys.LAST_SCAN_RECORD]) }

    override suspend fun setLastScanRecord(record: SmsScanRecord) {
        dataStore.edit { preferences ->
            val current = SmsScanRecord.fromJson(preferences[PreferencesKeys.LAST_SCAN_RECORD])
            if (record.mayReplace(current)) preferences[PreferencesKeys.LAST_SCAN_RECORD] = record.toJson()
        }
    }

    override val lastLiveSmsAt: Flow<Long?> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.LAST_LIVE_SMS_AT] }

    override suspend fun setLastLiveSmsAt(millis: Long) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.LAST_LIVE_SMS_AT] = millis
        }
    }

    override val hideBankSmsAlerts: Flow<Boolean> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.HIDE_BANK_SMS_ALERTS] ?: false }

    override suspend fun setHideBankSmsAlerts(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.HIDE_BANK_SMS_ALERTS] = enabled
        }
    }

    /**
     * The month ("2026-07") whose share prompt the user has already dismissed or acted
     * on, or null if they never have.
     */
    val sharePromptHandledMonth: Flow<String?> = dataStore.data
        .map { it[PreferencesKeys.SHARE_PROMPT_HANDLED_MONTH] }

    /**
     * Records [month] as handled so the Home banner doesn't come back until the next one.
     *
     * Deliberately not the claim-on-decide shape used by [claimSupportNudge]: that nudge
     * is contextual and fires once at a moment, whereas this banner should persist across
     * launches until the user actually engages with it. Marking on dismissal rather than
     * on display means an app kill doesn't silently burn the month's only prompt.
     */
    suspend fun markSharePromptHandled(month: String) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.SHARE_PROMPT_HANDLED_MONTH] = month
        }
    }

    /** The year ("2026") whose January review banner was opened or dismissed. */
    val reviewPromptHandledYear: Flow<String?> = dataStore.data
        .map { it[PreferencesKeys.REVIEW_PROMPT_HANDLED_YEAR] }

    /** Marked on the user's action, not on display — same reasoning as [markSharePromptHandled]. */
    suspend fun markReviewPromptHandledYear(year: String) {
        dataStore.edit { it[PreferencesKeys.REVIEW_PROMPT_HANDLED_YEAR] = year }
    }

    /** The opt-in weekly recap (WeeklySummaryWorker). */
    override val weeklySummaryEnabled: Flow<Boolean> = dataStore.data
        .map { it[PreferencesKeys.WEEKLY_SUMMARY_ENABLED] ?: false }

    override suspend fun setWeeklySummaryEnabled(enabled: Boolean) {
        dataStore.edit { it[PreferencesKeys.WEEKLY_SUMMARY_ENABLED] = enabled }
    }

    /** The first day of the last week the weekly recap has dealt with. */
    override val weeklySummaryLastWeek: Flow<String?> = dataStore.data
        .map { it[PreferencesKeys.WEEKLY_SUMMARY_LAST_WEEK] }

    override suspend fun setWeeklySummaryLastWeek(weekStart: String) {
        dataStore.edit { it[PreferencesKeys.WEEKLY_SUMMARY_LAST_WEEK] = weekStart }
    }

    /** Whether the one-time Home Pro card (#945) has been tapped or dismissed. */
    val proHomeCardHandled: Flow<Boolean> = dataStore.data
        .map { it[PreferencesKeys.PRO_HOME_CARD_HANDLED] ?: false }

    /** Marked on the user's action, not on display — same reasoning as [markSharePromptHandled]. */
    suspend fun markProHomeCardHandled() {
        dataStore.edit { it[PreferencesKeys.PRO_HOME_CARD_HANDLED] = true }
    }

    /** Whether the one-time "start budgets on payday?" Home card was accepted or dismissed. */
    val paydaySuggestionHandled: Flow<Boolean> = dataStore.data
        .map { it[PreferencesKeys.PAYDAY_SUGGESTION_HANDLED] ?: false }

    /** Marked on the user's action, not on display — same reasoning as [markSharePromptHandled]. */
    suspend fun markPaydaySuggestionHandled() {
        dataStore.edit { it[PreferencesKeys.PAYDAY_SUGGESTION_HANDLED] = true }
    }

    /** Epoch ms until which the Home tracking warning stays hidden; 0 = not snoozed. */
    val trackingCardSnoozedUntil: Flow<Long> = dataStore.data
        .map { it[PreferencesKeys.TRACKING_CARD_SNOOZED_UNTIL] ?: 0L }

    suspend fun snoozeTrackingCard(untilMillis: Long) {
        dataStore.edit { it[PreferencesKeys.TRACKING_CARD_SNOOZED_UNTIL] = untilMillis }
    }

    /** Recurring-bill suggestions marked "Not recurring"; they never come back. */
    override val dismissedRecurringSuggestions: Flow<Set<String>> = dataStore.data
        .map { it[PreferencesKeys.DISMISSED_RECURRING_SUGGESTIONS] ?: emptySet() }

    override suspend fun addDismissedRecurringSuggestions(keys: Collection<String>) {
        if (keys.isEmpty()) return
        dataStore.edit {
            it[PreferencesKeys.DISMISSED_RECURRING_SUGGESTIONS] =
                (it[PreferencesKeys.DISMISSED_RECURRING_SUGGESTIONS] ?: emptySet()) + keys
        }
    }

    override suspend fun removeDismissedRecurringSuggestion(key: String) {
        dataStore.edit {
            it[PreferencesKeys.DISMISSED_RECURRING_SUGGESTIONS] =
                (it[PreferencesKeys.DISMISSED_RECURRING_SUGGESTIONS] ?: emptySet()) - key
        }
    }

    override val dismissedInsights: Flow<Set<String>> = dataStore.data
        .map { it[PreferencesKeys.DISMISSED_INSIGHTS] ?: emptySet() }

    override suspend fun dismissInsight(id: String) {
        val cycle = insightCycleOf(id)
        dataStore.edit {
            // Older cycles go; a newer one stays, in case a card from the cycle just ended
            // was still on screen when dismissed. Cycles are ISO dates, so they sort as text.
            val kept = (it[PreferencesKeys.DISMISSED_INSIGHTS] ?: emptySet()).filter { old ->
                val oldCycle = insightCycleOf(old)
                oldCycle != null && cycle != null && oldCycle >= cycle
            }
            it[PreferencesKeys.DISMISSED_INSIGHTS] = kept.toSet() + id
        }
    }

    override suspend fun restoreInsight(id: String) {
        dataStore.edit {
            it[PreferencesKeys.DISMISSED_INSIGHTS] = (it[PreferencesKeys.DISMISSED_INSIGHTS] ?: emptySet()) - id
        }
    }

    /** Suggestion keys the Home card showed when it was last dismissed. */
    val recurringHomeCardSeen: Flow<Set<String>> = dataStore.data
        .map { it[PreferencesKeys.RECURRING_HOME_CARD_SEEN] ?: emptySet() }

    /** When the Home card was last dismissed (epoch millis), or null. */
    val recurringHomeCardDismissedAt: Flow<Long?> = dataStore.data
        .map { it[PreferencesKeys.RECURRING_HOME_CARD_DISMISSED_AT] }

    suspend fun dismissRecurringHomeCard(shownKeys: Collection<String>, nowMillis: Long) {
        dataStore.edit {
            it[PreferencesKeys.RECURRING_HOME_CARD_SEEN] =
                (it[PreferencesKeys.RECURRING_HOME_CARD_SEEN] ?: emptySet()) + shownKeys
            it[PreferencesKeys.RECURRING_HOME_CARD_DISMISSED_AT] = nowMillis
        }
    }

    /**
     * Records a "Track as … bill" offer for [key] on [today] if the caps allow
     * it: one per merchant per [perMerchantDays], one a day overall. Returns
     * whether the offer may be shown. Entries older than [perMerchantDays] are
     * dropped as it goes.
     */
    override suspend fun tryRecordRecurringOffer(key: String, today: LocalDate, perMerchantDays: Long): Boolean {
        var allowed = false
        dataStore.edit { prefs ->
            val day = today.toEpochDay()
            val log = (prefs[PreferencesKeys.RECURRING_OFFER_LOG] ?: emptySet())
                .mapNotNull { entry ->
                    val at = entry.lastIndexOf('|')
                    entry.substring(at + 1).toLongOrNull()?.let { entry.substring(0, at) to it }
                }
                .filter { (_, offeredOn) -> day - offeredOn < perMerchantDays }
            allowed = log.none { (k, _) -> k == key } && log.none { (_, offeredOn) -> offeredOn == day }
            val kept = log.map { (k, offeredOn) -> "$k|$offeredOn" }.toSet()
            prefs[PreferencesKeys.RECURRING_OFFER_LOG] = if (allowed) kept + "$key|$day" else kept
        }
        return allowed
    }

    /** Undoes [tryRecordRecurringOffer] for an offer that was never shown. */
    override suspend fun releaseRecurringOffer(key: String, today: LocalDate) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.RECURRING_OFFER_LOG] =
                (prefs[PreferencesKeys.RECURRING_OFFER_LOG] ?: emptySet()) - "$key|${today.toEpochDay()}"
        }
    }

    suspend fun setFirstLaunchTime(timestamp: Long) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.FIRST_LAUNCH_TIME] = timestamp
        }
    }

    suspend fun hasShownReviewPrompt(): Boolean {
        return dataStore.data
            .map { preferences -> preferences[PreferencesKeys.HAS_SHOWN_REVIEW_PROMPT] ?: false }
            .first()
    }

    suspend fun markReviewPromptShown() {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.HAS_SHOWN_REVIEW_PROMPT] = true
            preferences[PreferencesKeys.LAST_REVIEW_PROMPT_TIME] = System.currentTimeMillis()
        }
    }

    // Flow methods for backup/restore
    override fun getLastScanTimestamp(): Flow<Long?> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.LAST_SCAN_TIMESTAMP] }

    override fun getLastScanPeriod(): Flow<Int?> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.LAST_SCAN_PERIOD] }

    fun getFirstLaunchTime(): Flow<Long?> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.FIRST_LAUNCH_TIME] }

    fun getHasShownReviewPrompt(): Flow<Boolean> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.HAS_SHOWN_REVIEW_PROMPT] ?: false }

    fun getLastReviewPromptTime(): Flow<Long?> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.LAST_REVIEW_PROMPT_TIME] }

    // Update methods for import
    suspend fun updateDarkTheme(enabled: Boolean?) {
        updateDarkThemeEnabled(enabled)
    }

    suspend fun updateDynamicColor(enabled: Boolean) {
        updateDynamicColorEnabled(enabled)
    }

    suspend fun updateHasSkippedSmsPermission(skipped: Boolean) {
        updateSkippedSmsPermission(skipped)
    }

    suspend fun updateDeveloperMode(enabled: Boolean) {
        setDeveloperModeEnabled(enabled)
    }

    suspend fun updateLastScanTimestamp(timestamp: Long) {
        setLastScanTimestamp(timestamp)
    }

    suspend fun updateLastScanPeriod(period: Int) {
        setLastScanPeriod(period)
    }

    suspend fun updateFirstLaunchTime(timestamp: Long) {
        setFirstLaunchTime(timestamp)
    }

    suspend fun updateHasShownScanTutorial(shown: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.HAS_SHOWN_SCAN_TUTORIAL] = shown
        }
    }

    suspend fun updateHasShownReviewPrompt(shown: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.HAS_SHOWN_REVIEW_PROMPT] = shown
        }
    }

    suspend fun updateLastReviewPromptTime(timestamp: Long) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.LAST_REVIEW_PROMPT_TIME] = timestamp
        }
    }

    // App Lock methods
    override val isAppLockEnabled: Flow<Boolean> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.APP_LOCK_ENABLED] ?: false
        }

    override suspend fun setAppLockEnabled(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.APP_LOCK_ENABLED] = enabled
        }
        // The widgets mask their amounts while the lock is on.
        transactionWidgets.redraw()
    }

    /**
     * Atomically updates both app lock enabled state and authentication timestamp.
     * This prevents race conditions where the flow sees enabled=true but timestamp=0.
     */
    override suspend fun setAppLockEnabledWithTimestamp(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.APP_LOCK_ENABLED] = enabled
            if (enabled) {
                preferences[PreferencesKeys.LAST_AUTH_TIMESTAMP] = System.currentTimeMillis()
            }
        }
        transactionWidgets.redraw()
    }

    override val hideWidgetAmountsWhileLocked: Flow<Boolean> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.HIDE_WIDGET_AMOUNTS_WHILE_LOCKED] ?: true }

    override suspend fun setHideWidgetAmountsWhileLocked(hide: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.HIDE_WIDGET_AMOUNTS_WHILE_LOCKED] = hide
        }
        transactionWidgets.redraw()
    }

    override val appLockTimeoutMinutes: Flow<Int> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.APP_LOCK_TIMEOUT_MINUTES] ?: 1 // Default to 1 minute
        }

    /**
     * Atomically updates timeout and authentication timestamp.
     * This prevents immediate lock when changing timeout by resetting the auth time.
     */
    override suspend fun setAppLockTimeoutWithTimestamp(minutes: Int) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.APP_LOCK_TIMEOUT_MINUTES] = minutes
            preferences[PreferencesKeys.LAST_AUTH_TIMESTAMP] = System.currentTimeMillis()
        }
    }

    override suspend fun getAppLockTimeoutMinutes(): Int {
        return dataStore.data
            .map { preferences -> preferences[PreferencesKeys.APP_LOCK_TIMEOUT_MINUTES] ?: 1 }
            .first()
    }

    override suspend fun setLastAuthTimestamp(timestamp: Long) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.LAST_AUTH_TIMESTAMP] = timestamp
        }
    }

    override suspend fun getLastAuthTimestamp(): Long {
        return dataStore.data
            .map { preferences -> preferences[PreferencesKeys.LAST_AUTH_TIMESTAMP] ?: 0L }
            .first()
    }

    /** True only the first time it's called: the no-screen-lock notice is shown once. */
    override suspend fun claimAppLockNoScreenLockNotice(): Boolean {
        var first = false
        dataStore.edit { preferences ->
            first = preferences[PreferencesKeys.APP_LOCK_NO_SCREEN_LOCK_NOTICE_SHOWN] != true
            preferences[PreferencesKeys.APP_LOCK_NO_SCREEN_LOCK_NOTICE_SHOWN] = true
        }
        return first
    }

    override fun getLastAuthTimestampFlow(): Flow<Long> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.LAST_AUTH_TIMESTAMP] ?: 0L
        }

    // Feature discovery - Full resync hint
    val hasUsedFullResync: Flow<Boolean> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.HAS_USED_FULL_RESYNC] ?: false
        }

    // Pro tier — UI-cached entitlement so first frame after cold start
    // doesn't flicker `false → true` while BillingClient connects. Real
    // source of truth is Play; this is a hint only.
    override val proCachedIsPro: Flow<Boolean> = dataStore.data
        .map { it[PreferencesKeys.PRO_CACHED_IS_PRO] ?: false }

    override suspend fun setProCachedIsPro(isPro: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.PRO_CACHED_IS_PRO] = isPro
        }
    }

    /** Stored website license (Dodo). Null [StoredLicense.key] means none. */
    override val storedLicense: Flow<StoredLicense?> = dataStore.data.map { p ->
        p[PreferencesKeys.LICENSE_KEY]?.let { key ->
            StoredLicense(
                key = key,
                instanceId = p[PreferencesKeys.LICENSE_INSTANCE_ID],
                validatedAt = p[PreferencesKeys.LICENSE_VALIDATED_AT] ?: 0L,
                productName = p[PreferencesKeys.LICENSE_PRODUCT_NAME],
            )
        }
    }

    override suspend fun setStoredLicense(license: StoredLicense?) {
        dataStore.edit { p ->
            if (license == null) {
                p.remove(PreferencesKeys.LICENSE_KEY)
                p.remove(PreferencesKeys.LICENSE_INSTANCE_ID)
                p.remove(PreferencesKeys.LICENSE_VALIDATED_AT)
                p.remove(PreferencesKeys.LICENSE_PRODUCT_NAME)
            } else {
                p[PreferencesKeys.LICENSE_KEY] = license.key
                license.instanceId?.let { p[PreferencesKeys.LICENSE_INSTANCE_ID] = it }
                    ?: p.remove(PreferencesKeys.LICENSE_INSTANCE_ID)
                p[PreferencesKeys.LICENSE_VALIDATED_AT] = license.validatedAt
                license.productName?.let { p[PreferencesKeys.LICENSE_PRODUCT_NAME] = it }
                    ?: p.remove(PreferencesKeys.LICENSE_PRODUCT_NAME)
            }
        }
    }

    /** Epoch-day the contextual F-Droid support nudge was last shown (0 = never). */
    val supportNudgeLastShownDay: Flow<Long> = dataStore.data
        .map { it[PreferencesKeys.SUPPORT_NUDGE_LAST_SHOWN_DAY] ?: 0L }

    /**
     * Atomically decides whether to show the contextual F-Droid "Support
     * development" nudge and, if so, records it as shown before returning — so
     * back-to-back power-feature moments can't show it twice. Returns true at
     * most once per [SUPPORT_NUDGE_COOLDOWN_DAYS] days, across every trigger
     * site (a single global timestamp). Callers gate on the F-Droid flavor.
     */
    override suspend fun claimSupportNudge(): Boolean {
        val today = LocalDate.now().toEpochDay()
        // Check-and-set inside a single edit{} so the read and write are one
        // atomic transaction — DataStore serializes edit blocks, so two
        // concurrent claims can't both observe the stale timestamp and win.
        var claimed = false
        dataStore.edit { prefs ->
            val last = prefs[PreferencesKeys.SUPPORT_NUDGE_LAST_SHOWN_DAY] ?: 0L
            if (today - last >= SUPPORT_NUDGE_COOLDOWN_DAYS) {
                prefs[PreferencesKeys.SUPPORT_NUDGE_LAST_SHOWN_DAY] = today
                claimed = true
            }
        }
        return claimed
    }

    /**
     * Epoch-millis of the last successful PDF statement import, or null if
     * the user has never imported. Consumed by the statement-import gate —
     * free users get one import per calendar month, so this single
     * timestamp is enough (no per-month counter needed since the limit is 1).
     */
    override val lastStatementImportAt: Flow<Long?> = dataStore.data
        .map { it[PreferencesKeys.LAST_STATEMENT_IMPORT_AT] }

    override suspend fun markStatementImported(epochMillis: Long) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.LAST_STATEMENT_IMPORT_AT] = epochMillis
        }
    }

    /**
     * Spreadsheet statement column mappings (#13), JSON keyed by header
     * signature — see StatementTableParser.encodeMappings. Device-local, not
     * backed up: a lost mapping costs one re-map.
     */
    suspend fun getStatementColumnMappings(): String? =
        dataStore.data.first()[PreferencesKeys.STATEMENT_COLUMN_MAPPINGS]

    suspend fun setStatementColumnMappings(json: String) {
        dataStore.edit { it[PreferencesKeys.STATEMENT_COLUMN_MAPPINGS] = json }
    }

    // What's New feature
    suspend fun getLastSeenAppVersion(): String? {
        return dataStore.data
            .map { preferences -> preferences[PreferencesKeys.LAST_SEEN_APP_VERSION] }
            .first()
    }

    suspend fun setLastSeenAppVersion(version: String) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.LAST_SEEN_APP_VERSION] = version
        }
    }

    // Unified Currency Mode
    override suspend fun setUnifiedCurrencyMode(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.UNIFIED_CURRENCY_MODE] = enabled
        }
    }

    override suspend fun setDisplayCurrency(currency: String) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.DISPLAY_CURRENCY] = currency
        }
    }

    // Budget Groups Migration
    val hasMigratedToBudgetGroups: Flow<Boolean> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.HAS_MIGRATED_TO_BUDGET_GROUPS] ?: false
        }

    // Monthly Budget
    val monthlyBudgetLimit: Flow<java.math.BigDecimal?> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.MONTHLY_BUDGET_LIMIT]?.let { java.math.BigDecimal(it) }
        }

    suspend fun updateMonthlyBudgetLimit(amount: java.math.BigDecimal?) {
        dataStore.edit { preferences ->
            if (amount == null) {
                preferences.remove(PreferencesKeys.MONTHLY_BUDGET_LIMIT)
            } else {
                preferences[PreferencesKeys.MONTHLY_BUDGET_LIMIT] = amount.toPlainString()
            }
        }
    }

    /**
     * Day of the month the user's budget cycle starts on. 1 = first of the month
     * (the calendar-month default); up to 31. Stored as an Int 1..31 — out-of-range
     * values from older builds or migrations are clamped at read time.
     */
    override val budgetCycleStartDay: Flow<Int> = dataStore.data
        .map { preferences ->
            val raw = preferences[PreferencesKeys.BUDGET_CYCLE_START_DAY] ?: 1
            if (raw == com.pennywiseai.tracker.domain.model.BudgetCycle.LAST_WORKING_DAY) raw else raw.coerceIn(1, 31)
        }

    override suspend fun getBudgetCycleStartDay(): Int = budgetCycleStartDay.first()

    override suspend fun updateBudgetCycleStartDay(day: Int) {
        val clamped = if (day == com.pennywiseai.tracker.domain.model.BudgetCycle.LAST_WORKING_DAY) day else day.coerceIn(1, 31)
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.BUDGET_CYCLE_START_DAY] = clamped
        }
        // Every widget computes "this cycle" from this day.
        transactionWidgets.refresh()
    }

    /**
     * Explicit base-currency choice from the Settings currency selector. Marks the
     * currency as user-set so the main account can no longer override it.
     */
    override suspend fun updateBaseCurrency(currency: String) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.BASE_CURRENCY] = currency
            preferences[PreferencesKeys.BASE_CURRENCY_USER_SET] = true
        }
    }

    suspend fun updateNumberFormatStyle(style: NumberFormatStyle) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.NUMBER_FORMAT_STYLE] = style.name
        }
    }

    suspend fun updateDateFormatStyle(style: DateFormatStyle) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.DATE_FORMAT_STYLE] = style.name
        }
    }

    /**
     * Sets the base currency derived from the user's main account, but only if the
     * user hasn't explicitly chosen one via the Settings currency selector. The
     * explicit selector always wins.
     */
    override suspend fun applyMainAccountCurrency(currency: String) {
        dataStore.edit { preferences ->
            if (preferences[PreferencesKeys.BASE_CURRENCY_USER_SET] != true) {
                preferences[PreferencesKeys.BASE_CURRENCY] = currency
            }
        }
    }

    // Balance Visibility
    override val isBalanceHidden: Flow<Boolean> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.BALANCE_HIDDEN] ?: true // hidden until the user reveals it
        }

    /**
     * Whether every screen masks amounts, not just Home. Only a saved choice counts:
     * until the user taps the eye, Home stays hidden ([isBalanceHidden]) and the rest
     * of the app shows its numbers, so a fresh install doesn't look empty.
     */
    override val isAmountHiddenEverywhere: Flow<Boolean> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.BALANCE_HIDDEN] ?: false }

    override suspend fun setBalanceHidden(hidden: Boolean): Boolean {
        var changed = false
        dataStore.edit { preferences ->
            changed = preferences[PreferencesKeys.BALANCE_HIDDEN] != hidden
            preferences[PreferencesKeys.BALANCE_HIDDEN] = hidden
        }
        // The widgets' totals follow the same eye.
        transactionWidgets.redraw()
        return changed
    }

    /**
     * Flips the saved hide choice in one read-modify-write, so the eye and a shake
     * can't race. Returns the new value. [hiddenWhenUnset] is what the caller sees
     * before any choice: Home's eye sees hidden ([isBalanceHidden]), a shake sees
     * the rest of the app shown ([isAmountHiddenEverywhere]), so it hides.
     */
    override suspend fun toggleBalanceHidden(hiddenWhenUnset: Boolean): Boolean {
        var hidden = true
        dataStore.edit { preferences ->
            hidden = !(preferences[PreferencesKeys.BALANCE_HIDDEN] ?: hiddenWhenUnset)
            preferences[PreferencesKeys.BALANCE_HIDDEN] = hidden
        }
        transactionWidgets.redraw()
        return hidden
    }

    /** Shake the phone to hide / show amounts. Off by default: a jolt in a pocket shouldn't reveal them. */
    override val shakeToHideAmounts: Flow<Boolean> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.SHAKE_TO_HIDE_AMOUNTS] ?: false }

    override suspend fun setShakeToHideAmounts(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.SHAKE_TO_HIDE_AMOUNTS] = enabled
        }
    }

    /** True only the first time it's called: the first shake explains the gesture. */
    override suspend fun claimShakeToHideHint(): Boolean {
        var first = false
        dataStore.edit { preferences ->
            first = preferences[PreferencesKeys.SHAKE_TO_HIDE_HINT_SHOWN] != true
            preferences[PreferencesKeys.SHAKE_TO_HIDE_HINT_SHOWN] = true
        }
        return first
    }

    /**
     * Records [keys] as celebrated in one edit and returns the ones that weren't yet:
     * the moments to celebrate now. Asking again returns nothing. A full disk returns
     * nothing either, so nothing plays and a later visit can retry.
     */
    suspend fun claimCelebrations(keys: Collection<String>): Set<String> {
        return try {
            var fresh = emptySet<String>()
            dataStore.edit { preferences ->
                val celebrated = preferences[PreferencesKeys.CELEBRATED_MOMENTS] ?: emptySet()
                fresh = keys.toSet() - celebrated
                if (fresh.isNotEmpty()) preferences[PreferencesKeys.CELEBRATED_MOMENTS] = celebrated + fresh
            }
            fresh
        } catch (_: IOException) {
            emptySet()
        }
    }

    /** The week (its first day) whose weekly guess was answered or dismissed. */
    val weeklyGuessHandledWeek: Flow<String?> = dataStore.data
        .map { it[PreferencesKeys.WEEKLY_GUESS_HANDLED_WEEK] }

    /** A full disk leaves the week unmarked: the card comes back on the next visit instead of crashing Home. */
    suspend fun markWeeklyGuessHandled(weekStart: String) {
        try {
            dataStore.edit { it[PreferencesKeys.WEEKLY_GUESS_HANDLED_WEEK] = weekStart }
        } catch (_: IOException) {
            // Full disk: nothing stored, so the next visit asks again.
        }
    }

    /** True once the user chose "Don't ask again" on the weekly guess. */
    val weeklyGuessOff: Flow<Boolean> = dataStore.data
        .map { it[PreferencesKeys.WEEKLY_GUESS_OFF] ?: false }

    suspend fun stopWeeklyGuess() {
        try {
            dataStore.edit { it[PreferencesKeys.WEEKLY_GUESS_OFF] = true }
        } catch (_: IOException) {
            // Full disk: nothing stored, so the card can come back and the choice be made again.
        }
    }

    /** Every moment already celebrated. */
    val celebratedMoments: Flow<Set<String>> = dataStore.data
        .map { it[PreferencesKeys.CELEBRATED_MOMENTS] ?: emptySet() }

    /** True only the first time [key] is asked for. */
    suspend fun celebrateOnce(key: String): Boolean = claimCelebrations(listOf(key)).isNotEmpty()

    /**
     * The first time [seed] is asked for, claims [history] with it, silently: what was already
     * earned on an install, an upgrade or a restore is history, not news. Later calls do nothing
     * and skip [history]'s query. A full disk claims nothing, so a later visit retries.
     */
    suspend fun seedCelebrations(seed: String, history: suspend () -> Collection<String>) {
        try {
            if (seed in dataStore.data.first()[PreferencesKeys.CELEBRATED_MOMENTS].orEmpty()) return
            val keys = history()
            dataStore.edit { prefs ->
                prefs[PreferencesKeys.CELEBRATED_MOMENTS] = prefs[PreferencesKeys.CELEBRATED_MOMENTS].orEmpty() + keys + seed
            }
        } catch (_: IOException) {
            // Nothing recorded; the next visit seeds again.
        }
    }

    /**
     * After a restore, which brings goals and history this device never saw: the next visit
     * seeds again (see [seedCelebrations]), so a restored, long-reached goal doesn't cheer.
     */
    suspend fun forgetCelebrationSeeds() {
        try {
            dataStore.edit { prefs ->
                val celebrated = prefs[PreferencesKeys.CELEBRATED_MOMENTS] ?: return@edit
                prefs[PreferencesKeys.CELEBRATED_MOMENTS] = celebrated - CelebrationSeeds.ALL
            }
        } catch (_: IOException) {
            // A full disk leaves the old seeds: restored history may cheer once.
        }
    }

    /** "Month ended under budget" cards the user closed, one key per currency. */
    val budgetMonthCardsDismissed: Flow<Set<String>> = dataStore.data
        .map { it[PreferencesKeys.BUDGET_MONTH_CARD_DISMISSED] ?: emptySet() }

    /** Remembers [key] and drops every other month's: only [keepMonth]'s card can still show. */
    suspend fun dismissBudgetMonthCard(key: String, keepMonth: YearMonth) {
        editBudgetMonthDismissals(keepMonth) { it + key }
    }

    /** Drops dismissal keys for any month but [keepMonth]; all of them when it's null. */
    suspend fun pruneBudgetMonthDismissals(keepMonth: YearMonth?) {
        editBudgetMonthDismissals(keepMonth) { it }
    }

    private suspend fun editBudgetMonthDismissals(keepMonth: YearMonth?, update: (Set<String>) -> Set<String>) {
        try {
            dataStore.edit { prefs ->
                val current = prefs[PreferencesKeys.BUDGET_MONTH_CARD_DISMISSED] ?: emptySet()
                val kept = eligibleBudgetMonthDismissals(update(current), keepMonth)
                if (kept == current) return@edit
                if (kept.isEmpty()) prefs.remove(PreferencesKeys.BUDGET_MONTH_CARD_DISMISSED)
                else prefs[PreferencesKeys.BUDGET_MONTH_CARD_DISMISSED] = kept
            }
        } catch (_: IOException) {
            // Full disk: leave the stored set alone so a later visit can try again.
        }
    }

    // By the raw JSON: every other preference write re-emits dataStore.data.
    val challenges: Flow<ChallengeState> = dataStore.data
        .map { it[PreferencesKeys.CHALLENGES] }
        .distinctUntilChanged()
        .map { ChallengeState.fromJson(it) }

    /** Applies [change] to the stored challenges in one edit. False if it couldn't be saved (full disk). */
    suspend fun updateChallenges(change: (ChallengeState) -> ChallengeState): Boolean = try {
        dataStore.edit { preferences ->
            val current = ChallengeState.fromJson(preferences[PreferencesKeys.CHALLENGES])
            val next = change(current)
            if (next != current) preferences[PreferencesKeys.CHALLENGES] = next.toJson()
        }
        true
    } catch (_: IOException) {
        false
    }

    /**
     * Shows every account again if the chosen profile isn't in [profileIds], and ends a challenge on
     * one that isn't: it would count no spending from here on, and be won for nothing.
     */
    suspend fun forgetMissingProfiles(profileIds: Set<Long>) {
        dataStore.edit { preferences ->
            if (preferences[PreferencesKeys.SELECTED_PROFILE_ID]?.let { it !in profileIds } == true) {
                preferences.remove(PreferencesKeys.SELECTED_PROFILE_ID)
            }
            val challenges = ChallengeState.fromJson(preferences[PreferencesKeys.CHALLENGES])
            if (challenges.active?.profileId?.let { it !in profileIds } == true) {
                preferences[PreferencesKeys.CHALLENGES] = challenges.copy(active = null).toJson()
            }
        }
    }

    // Replace UPI VPAs with matching contact names at display time.
    // Off by default — turning on prompts for READ_CONTACTS.
    val useContactsForVpa: Flow<Boolean> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.USE_CONTACTS_FOR_VPA] ?: false
        }

    suspend fun setUseContactsForVpa(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.USE_CONTACTS_FOR_VPA] = enabled
        }
    }

    /** The user's own UPI ID (#346), or null until they enter one. */
    val upiId: Flow<String?> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.UPI_ID]?.takeIf { it.isNotBlank() } }

    /** Blank or null clears it. */
    suspend fun setUpiId(id: String?) {
        dataStore.edit { preferences ->
            val trimmed = id?.trim().orEmpty()
            if (trimmed.isEmpty()) preferences.remove(PreferencesKeys.UPI_ID) else preferences[PreferencesKeys.UPI_ID] = trimmed
        }
    }

    // Selected Profile
    val selectedProfileId: Flow<Long?> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.SELECTED_PROFILE_ID] }

    suspend fun updateSelectedProfileId(profileId: Long?) {
        dataStore.edit { preferences ->
            if (profileId == null) {
                preferences.remove(PreferencesKeys.SELECTED_PROFILE_ID)
            } else {
                preferences[PreferencesKeys.SELECTED_PROFILE_ID] = profileId
            }
        }
        // The spend widgets are scoped to the selected profile.
        transactionWidgets.refresh()
    }

    // Blur Effects
    val blurEffectsEnabled: Flow<Boolean> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.BLUR_EFFECTS_ENABLED] ?: true
        }

    suspend fun updateBlurEffectsEnabled(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.BLUR_EFFECTS_ENABLED] = enabled
        }
    }

    suspend fun updateRedSpending(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.RED_SPENDING] = enabled
        }
    }

    // Navigation Bar Style
    suspend fun updateNavBarStyle(style: NavBarStyle) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.NAV_BAR_STYLE] = style.name
        }
    }

    // Bottom-bar tabs (#912). Read-modify-write inside one edit so quick
    // toggles of two tabs can't overwrite each other.
    suspend fun setNavTabHidden(route: String, hidden: Boolean) {
        dataStore.edit { preferences ->
            val current = preferences[PreferencesKeys.HIDDEN_NAV_TABS] ?: emptySet()
            preferences[PreferencesKeys.HIDDEN_NAV_TABS] =
                if (hidden) current + route else current - route
        }
    }

    suspend fun updateHiddenNavTabs(routes: Set<String>) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.HIDDEN_NAV_TABS] = routes
        }
    }

    // Analytics Chart Type
    suspend fun saveAnalyticsChartType(chartType: String) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.ANALYTICS_CHART_TYPE] = chartType
        }
    }

    fun getAnalyticsChartType(): Flow<String?> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.ANALYTICS_CHART_TYPE] }

    suspend fun saveAnalyticsGroupBy(groupBy: String) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.ANALYTICS_GROUP_BY] = groupBy
        }
    }

    fun getAnalyticsGroupBy(): Flow<String?> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.ANALYTICS_GROUP_BY] }

    // Cover Style
    suspend fun updateCoverStyle(style: CoverStyle) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.COVER_STYLE] = style.name
        }
    }

    // Home sections (#770)
    val homeSectionLayout: Flow<List<Pair<HomeSection, Boolean>>> = dataStore.data
        .map { preferences -> HomeSectionLayout.decode(preferences[PreferencesKeys.HOME_SECTIONS]) }

    /** Read-modify-write inside one `edit` so rapid taps can't clobber each other. */
    suspend fun updateHomeSectionLayout(
        transform: (List<Pair<HomeSection, Boolean>>) -> List<Pair<HomeSection, Boolean>>
    ) {
        dataStore.edit { preferences ->
            val current = HomeSectionLayout.decode(preferences[PreferencesKeys.HOME_SECTIONS])
            preferences[PreferencesKeys.HOME_SECTIONS] = HomeSectionLayout.encode(transform(current))
        }
    }

    // Home's shortcut row
    val homeShortcuts: Flow<List<HomeShortcut>> = dataStore.data
        .map { preferences -> HomeShortcutLayout.decode(preferences[PreferencesKeys.HOME_SHORTCUTS]) }

    /** Read-modify-write inside one `edit`, like [updateHomeSectionLayout]. */
    suspend fun updateHomeShortcuts(transform: (List<HomeShortcut>) -> List<HomeShortcut>) {
        dataStore.edit { preferences ->
            val current = HomeShortcutLayout.decode(preferences[PreferencesKeys.HOME_SHORTCUTS])
            preferences[PreferencesKeys.HOME_SHORTCUTS] = HomeShortcutLayout.encode(transform(current))
        }
    }

    /** Accounts left out of "Safe to spend" ("bankName_last4"); empty = every spendable account counts. */
    val safeToSpendExcludedAccounts: Flow<Set<String>> = dataStore.data
        .map { preferences -> preferences[PreferencesKeys.SAFE_TO_SPEND_EXCLUDED] ?: emptySet() }

    suspend fun setSafeToSpendAccountIncluded(key: String, included: Boolean) {
        dataStore.edit { preferences ->
            val current = preferences[PreferencesKeys.SAFE_TO_SPEND_EXCLUDED] ?: emptySet()
            preferences[PreferencesKeys.SAFE_TO_SPEND_EXCLUDED] = if (included) current - key else current + key
        }
    }

    // Profile & Onboarding
    suspend fun updateUserName(name: String) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.USER_NAME] = name
        }
    }

    /** Remembers [progress] across a kill; the profile values go to the keys onboarding finally writes. */
    suspend fun saveOnboardingProgress(progress: OnboardingProgress) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.ONBOARDING_STEP] = progress.step
            preferences[PreferencesKeys.USER_NAME] = progress.name
            progress.profileImageUri?.let { preferences[PreferencesKeys.PROFILE_IMAGE_URI] = it }
            progress.backgroundColor?.let { preferences[PreferencesKeys.PROFILE_BACKGROUND_COLOR] = it }
            if (progress.pickedCurrency != null) {
                preferences[PreferencesKeys.ONBOARDING_CURRENCY] = progress.pickedCurrency
            } else {
                preferences.remove(PreferencesKeys.ONBOARDING_CURRENCY)
            }
        }
    }

    /** The saved onboarding progress, or null when onboarding is finished or never left Welcome. */
    suspend fun getOnboardingProgress(): OnboardingProgress? {
        val preferences = dataStore.data.first()
        if (preferences[PreferencesKeys.HAS_COMPLETED_ONBOARDING] == true) return null
        val step = preferences[PreferencesKeys.ONBOARDING_STEP] ?: return null
        return OnboardingProgress(
            step = step,
            name = preferences[PreferencesKeys.USER_NAME] ?: "",
            profileImageUri = preferences[PreferencesKeys.PROFILE_IMAGE_URI],
            backgroundColor = preferences[PreferencesKeys.PROFILE_BACKGROUND_COLOR],
            pickedCurrency = preferences[PreferencesKeys.ONBOARDING_CURRENCY]
        )
    }

    suspend fun updateProfileImageUri(uri: String?) {
        dataStore.edit { preferences ->
            if (uri == null) {
                preferences.remove(PreferencesKeys.PROFILE_IMAGE_URI)
            } else {
                preferences[PreferencesKeys.PROFILE_IMAGE_URI] = uri
            }
        }
    }

    suspend fun updateProfileBackgroundColor(color: Int) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.PROFILE_BACKGROUND_COLOR] = color
        }
    }

    /** Name, picture and colour in one edit, so a failed write can't leave half a profile. */
    suspend fun updateProfile(name: String, imageUri: String?, backgroundColor: Int) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.USER_NAME] = name
            if (imageUri == null) {
                preferences.remove(PreferencesKeys.PROFILE_IMAGE_URI)
            } else {
                preferences[PreferencesKeys.PROFILE_IMAGE_URI] = imageUri
            }
            preferences[PreferencesKeys.PROFILE_BACKGROUND_COLOR] = backgroundColor
        }
    }

    /**
     * [freshInstall]: onboarding just finished on a new install (not the legacy
     * auto-complete for upgraders), so Home starts from [HomeSectionLayout.FRESH_INSTALL]
     * unless a layout is already stored.
     */
    suspend fun updateHasCompletedOnboarding(completed: Boolean, freshInstall: Boolean = false) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.HAS_COMPLETED_ONBOARDING] = completed
            if (completed) {
                preferences.remove(PreferencesKeys.ONBOARDING_STEP)
                preferences.remove(PreferencesKeys.ONBOARDING_CURRENCY)
            }
            if (completed && freshInstall) {
                HomeSectionLayout.seedForFreshInstall(preferences[PreferencesKeys.HOME_SECTIONS])
                    ?.let { preferences[PreferencesKeys.HOME_SECTIONS] = it }
            }
        }
    }

    suspend fun updateMainAccountKey(accountKey: String?) {
        dataStore.edit { preferences ->
            if (accountKey == null) {
                preferences.remove(PreferencesKeys.MAIN_ACCOUNT_KEY)
            } else {
                preferences[PreferencesKeys.MAIN_ACCOUNT_KEY] = accountKey
            }
        }
    }

    override val scheduledFolderBackupEnabled: Flow<Boolean> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.SCHEDULED_FOLDER_BACKUP_ENABLED] ?: false
        }

    val scheduledFolderBackupTreeUri: Flow<String?> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.SCHEDULED_FOLDER_BACKUP_TREE_URI]
        }

    override val scheduledFolderBackupLastTimestamp: Flow<Long?> = dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.SCHEDULED_FOLDER_BACKUP_LAST_TIMESTAMP]
        }

    override val scheduledFolderBackupLastSkippedReceipts: Flow<Int> = dataStore.data
        .map { it[PreferencesKeys.SCHEDULED_FOLDER_BACKUP_LAST_SKIPPED_RECEIPTS] ?: 0 }

    override suspend fun isScheduledFolderBackupEnabled(): Boolean {
        return scheduledFolderBackupEnabled.first()
    }

    override suspend fun getScheduledFolderBackupTreeUri(): String? {
        return scheduledFolderBackupTreeUri.first()
    }

    override suspend fun setScheduledFolderBackupEnabled(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.SCHEDULED_FOLDER_BACKUP_ENABLED] = enabled
        }
    }

    override suspend fun setScheduledFolderBackupTreeUri(treeUri: String) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.SCHEDULED_FOLDER_BACKUP_TREE_URI] = treeUri
        }
    }

    override suspend fun recordScheduledFolderBackup(timestamp: Long, skippedReceipts: Int) {
        // One edit, so "Last backup" never pairs a new time with the previous backup's count.
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.SCHEDULED_FOLDER_BACKUP_LAST_TIMESTAMP] = timestamp
            preferences[PreferencesKeys.SCHEDULED_FOLDER_BACKUP_LAST_SKIPPED_RECEIPTS] = skippedReceipts
        }
    }

    override val exportIncludeReceipts: Flow<Boolean> = dataStore.data
        .map { it[PreferencesKeys.EXPORT_INCLUDE_RECEIPTS] ?: true }

    override val folderBackupIncludeReceipts: Flow<Boolean> = dataStore.data
        .map { it[PreferencesKeys.FOLDER_BACKUP_INCLUDE_RECEIPTS] ?: false }

    override suspend fun setExportIncludeReceipts(include: Boolean) {
        dataStore.edit { it[PreferencesKeys.EXPORT_INCLUDE_RECEIPTS] = include }
    }

    override suspend fun setFolderBackupIncludeReceipts(include: Boolean) {
        dataStore.edit { it[PreferencesKeys.FOLDER_BACKUP_INCLUDE_RECEIPTS] = include }
    }
}

data class UserPreferences(
    val isDarkThemeEnabled: Boolean? = null, // null means follow system
    val isDynamicColorEnabled: Boolean = false, // Default to custom brand colors
    val themeStyle: ThemeStyle = ThemeStyle.DYNAMIC,
    val accentColor: AccentColor = AccentColor.SURFACE,
    val isAmoledMode: Boolean = false,
    val appFont: AppFont = AppFont.DEFAULT,
    val hasSkippedSmsPermission: Boolean = false,
    val isDeveloperModeEnabled: Boolean = false,
    val hasShownScanTutorial: Boolean = false,
    val smsScanMonths: Int = 3,
    val smsScanAllTime: Boolean = true,
    val baseCurrency: String = "INR",
    val unifiedCurrencyMode: Boolean = false,
    val displayCurrency: String = "INR",
    val blurEffectsEnabled: Boolean = true,
    val redSpending: Boolean = true,
    val navBarStyle: NavBarStyle = NavBarStyle.FLOATING,
    val hiddenNavTabs: Set<String> = emptySet(),
    val coverStyle: CoverStyle = CoverStyle.AURORA,
    val userName: String = DEFAULT_USER_NAME,
    val profileImageUri: String? = null,
    val profileBackgroundColor: Int = 0,
    val hasCompletedOnboarding: Boolean = false,
    val mainAccountKey: String? = null,
    val selectedProfileId: Long? = null,
    /** Day of the month (1..31) the budget cycle starts on. 1 = calendar month. */
    val budgetCycleStartDay: Int = 1
)

/** A website-sold Pro license as persisted in DataStore. */
data class StoredLicense(
    val key: String,
    val instanceId: String?,
    val validatedAt: Long,
    val productName: String?,
)

/**
 * What onboarding keeps across a kill: the [step] and the choices made before it. [profileImageUri]
 * is the stored form ("avatar://N" or a photo URI), [pickedCurrency] only an explicit pick.
 */
data class OnboardingProgress(
    val step: String,
    val name: String,
    val profileImageUri: String? = null,
    val backgroundColor: Int? = null,
    val pickedCurrency: String? = null
)
