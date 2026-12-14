package com.pennywiseai.tracker.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pennywiseai.tracker.data.share.ShareCardConfig
import com.pennywiseai.tracker.data.share.ShareHero
import com.pennywiseai.tracker.data.share.SharePeriod
import com.pennywiseai.tracker.data.trip.TripNudgeState
import com.pennywiseai.tracker.data.trip.claimedNudge
import com.pennywiseai.tracker.data.trip.keepGoingNudge
import com.pennywiseai.tracker.domain.smsimport.SmsScanRecord
import com.pennywiseai.tracker.domain.finbrain.AlertToggles
import com.pennywiseai.tracker.domain.finbrain.BudgetingModelId
import com.pennywiseai.tracker.domain.finbrain.CeilingCategoryMapping
import com.pennywiseai.tracker.domain.finbrain.CityCostSnapshot
import com.pennywiseai.tracker.domain.finbrain.CityCostSource
import com.pennywiseai.tracker.domain.finbrain.CityTier
import com.pennywiseai.tracker.domain.finbrain.FinBrainProfile
import com.pennywiseai.tracker.domain.finbrain.SinkingFundItem
import com.pennywiseai.tracker.utils.AntiTheftSensitivity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.pennywiseai.tracker.data.preferences.HomeSection
import com.pennywiseai.tracker.data.preferences.HomeSectionLayout
import com.pennywiseai.tracker.widget.WidgetRefresher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "user_preferences",
    produceMigrations = { _ ->
        listOf(
            object : androidx.datastore.core.DataMigration<Preferences> {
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
        )
    }
)

/**
 * Whether the evening recap is on for someone who never touched its switch:
 * off, an opt-in from Settings → Notifications. The single source of that
 * default: the pref, the Settings switch and the scheduler all read it.
 */
const val DAILY_SUMMARY_DEFAULT = false

enum class TagsReviewPeriod {
    PAST_DAY,
    PAST_WEEK,
    PAST_MONTH;

    companion object {
        fun fromName(raw: String?): TagsReviewPeriod =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: PAST_DAY
    }
}

@Singleton
open class UserPreferencesRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object PreferencesKeys {
        val DARK_THEME_ENABLED = booleanPreferencesKey("dark_theme_enabled")
        val DYNAMIC_COLOR_ENABLED = booleanPreferencesKey("dynamic_color_enabled")
        val THEME_STYLE = stringPreferencesKey("theme_style")
        val ACCENT_COLOR = stringPreferencesKey("accent_color")
        val IS_AMOLED_MODE = booleanPreferencesKey("is_amoled_mode")
        val HIDE_STATUS_BAR = booleanPreferencesKey("hide_status_bar")
        val APP_FONT = stringPreferencesKey("app_font")
        val UI_DENSITY = stringPreferencesKey("ui_density")
        val ODOMETER_ANIMATIONS_ENABLED = booleanPreferencesKey("odometer_animations_enabled")
        val CIRCULAR_THEME_REVEAL_ENABLED = booleanPreferencesKey("circular_theme_reveal_enabled")
        val HAS_SKIPPED_SMS_PERMISSION = booleanPreferencesKey("has_skipped_sms_permission")
        val HAS_COMPLETED_SMS_SCAN_AUTH = booleanPreferencesKey("has_completed_sms_scan_auth")
        val DEVELOPER_MODE_ENABLED = booleanPreferencesKey("developer_mode_enabled")
        val COUNT_CREDIT_AS_EXPENSE = booleanPreferencesKey("count_credit_as_expense")
        val DAILY_SUMMARY_ENABLED = booleanPreferencesKey("daily_summary_enabled")
        val BUDGET_THRESHOLD_ALERT_ENABLED = booleanPreferencesKey("budget_threshold_alert_enabled")
        val BUDGET_THRESHOLD_PERCENT = intPreferencesKey("budget_threshold_percent")
        val BUDGET_NOTIFIED_CYCLES = stringSetPreferencesKey("budget_notified_cycles")
        val GOAL_PROGRESS_NOTIFICATION_ENABLED = booleanPreferencesKey("goal_progress_notification_enabled")
        val GOAL_PROGRESS_LAST_NOTIFIED_MONTH = stringPreferencesKey("goal_progress_last_notified_month")
        val TAGS_REVIEW_ENABLED = booleanPreferencesKey("tags_review_enabled")
        val TAGS_REVIEW_PERIOD = stringPreferencesKey("tags_review_period")
        val TAGS_REVIEW_LAST_NOTIFIED_WINDOW_END = longPreferencesKey("tags_review_last_notified_window_end")
        val SYSTEM_PROMPT = stringPreferencesKey("system_prompt")
        val SELECTED_AI_MODEL_ID = stringPreferencesKey("selected_ai_model_id")
        val HAS_SHOWN_SCAN_TUTORIAL = booleanPreferencesKey("has_shown_scan_tutorial")
        val ACTIVE_DOWNLOAD_ID = longPreferencesKey("active_download_id")
        val SMS_SCAN_MONTHS = intPreferencesKey("sms_scan_months")
        val SMS_SCAN_ALL_TIME = booleanPreferencesKey("sms_scan_all_time")
        val SMS_SCAN_USE_CUSTOM_DATE = booleanPreferencesKey("sms_scan_use_custom_date")
        val SMS_SCAN_CUSTOM_DATE = longPreferencesKey("sms_scan_custom_date")
        val LAST_SCAN_TIMESTAMP = longPreferencesKey("last_scan_timestamp")
        val LAST_SCAN_PERIOD = intPreferencesKey("last_scan_period")
        val LAST_SCAN_RECORD = stringPreferencesKey("last_scan_record")
        val LAST_LIVE_SMS_AT = longPreferencesKey("last_live_sms_at")
        val SMS_TRACKING_ENABLED = booleanPreferencesKey("sms_tracking_enabled")
        val BASE_CURRENCY = stringPreferencesKey("base_currency")

        // Share card — which single figure the card leads with, and over what window
        val SHARE_CARD_HERO = stringPreferencesKey("share_card_hero")
        val SHARE_CARD_PERIOD = stringPreferencesKey("share_card_period")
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
        // "Track as … bill" on transaction alerts: "key|epochDay" per merchant
        // offered, to cap how often it's offered. Device-local.
        val RECURRING_OFFER_LOG = stringSetPreferencesKey("recurring_offer_log")

        // App Lock preferences
        val APP_LOCK_ENABLED = booleanPreferencesKey("app_lock_enabled")
        val APP_LOCK_TIMEOUT_MINUTES = intPreferencesKey("app_lock_timeout_minutes")
        val LAST_AUTH_TIMESTAMP = longPreferencesKey("last_auth_timestamp")
        // Device-local: whether the "App Lock needs a screen lock" notice was shown.
        val APP_LOCK_NO_SCREEN_LOCK_NOTICE_SHOWN = booleanPreferencesKey("app_lock_no_screen_lock_notice_shown")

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
        val ANTI_THEFT_SENSITIVITY = stringPreferencesKey("anti_theft_sensitivity")

        // Selected Profile
        val SELECTED_PROFILE_ID = longPreferencesKey("selected_profile_id")

        // Blur Effects
        val BLUR_EFFECTS_ENABLED = booleanPreferencesKey("blur_effects_enabled")

        // Navigation Bar Style
        val NAV_BAR_STYLE = stringPreferencesKey("nav_bar_style")

        // Routes of the bottom-bar tabs the user hid (#912)
        val HIDDEN_NAV_TABS = stringSetPreferencesKey("hidden_nav_tabs")
        val AUTO_CHAT_CAUTION_PENDING = booleanPreferencesKey("auto_chat_caution_pending")
        val HAS_SHOWN_AUTO_CHAT_CAUTION = booleanPreferencesKey("has_shown_auto_chat_caution")

        // Number Format Style (digit grouping: Auto / Indian / International)
        val NUMBER_FORMAT_STYLE = stringPreferencesKey("number_format_style")
        val DATE_FORMAT_STYLE = stringPreferencesKey("date_format_style")

        // Analytics Chart Type
        val ANALYTICS_CHART_TYPE = stringPreferencesKey("analytics_chart_type")
        val ANALYTICS_GROUP_BY = stringPreferencesKey("analytics_group_by")

        // Default Filters
        val DEFAULT_TRANSACTION_TYPES = stringSetPreferencesKey("default_transaction_types")
        val DEFAULT_PERIOD = stringPreferencesKey("default_period")
        val DEFAULT_TREND_GRANULARITY = stringPreferencesKey("default_trend_granularity")
        val DEFAULT_CATEGORIES = stringSetPreferencesKey("default_categories")
        val DEFAULT_ACCOUNTS = stringSetPreferencesKey("default_accounts")
        val DEFAULT_TAGS = stringSetPreferencesKey("default_tags")

        // Cover Style
        val COVER_STYLE = stringPreferencesKey("cover_style")

        // Home screen section order / visibility (#770) — see HomeSectionLayout
        val HOME_SECTIONS = stringPreferencesKey("home_sections")
        val HOME_CUSTOMIZE_BANNER_DISMISSED = booleanPreferencesKey("home_customize_banner_dismissed")

        // Accounts left out of Home's "Safe to spend", as "bankName_last4" keys
        val SAFE_TO_SPEND_EXCLUDED = stringSetPreferencesKey("safe_to_spend_excluded_accounts")

        // Profile & Onboarding
        val USER_NAME = stringPreferencesKey("user_name")
        val PROFILE_IMAGE_URI = stringPreferencesKey("profile_image_uri")
        val PROFILE_BACKGROUND_COLOR = intPreferencesKey("profile_background_color")
        val HAS_COMPLETED_ONBOARDING = booleanPreferencesKey("has_completed_onboarding")
        val MAIN_ACCOUNT_KEY = stringPreferencesKey("main_account_key")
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
        val IS_INCOME_HIDDEN_BY_DEFAULT = booleanPreferencesKey("is_income_hidden_by_default")
        val RECORD_TRANSACTION_LOCATION = booleanPreferencesKey("record_transaction_location")
        val AUTH_METHOD = stringPreferencesKey("auth_method")
        val DEMO_MODE_ENABLED = booleanPreferencesKey("demo_mode_enabled")
        val AUTOMATION_INTEGRATION_ENABLED = booleanPreferencesKey("automation_integration_enabled")
        val AUTOMATION_SECRET_KEY = stringPreferencesKey("automation_secret_key")
        val BACKUP_PASSPHRASE = stringPreferencesKey("backup_passphrase")
        val BACKUP_PROFILES_JSON = stringPreferencesKey("backup_profiles_json")

        // Financial Brain
        val FIN_BRAIN_ENABLED = booleanPreferencesKey("fin_brain_enabled")
        val FIN_BRAIN_ONLINE_ENRICHMENT_ENABLED = booleanPreferencesKey("fin_brain_online_enrichment_enabled")
        val FIN_BRAIN_BIRTHDATE_EPOCH_DAY = longPreferencesKey("fin_brain_birthdate_epoch_day")
        val FIN_BRAIN_CITY_NAME = stringPreferencesKey("fin_brain_city_name")
        val FIN_BRAIN_CITY_COUNTRY = stringPreferencesKey("fin_brain_city_country")
        val FIN_BRAIN_CITY_TIER = intPreferencesKey("fin_brain_city_tier")
        val FIN_BRAIN_IS_MANUAL_TIER = booleanPreferencesKey("fin_brain_is_manual_tier")
        val FIN_BRAIN_CITY_COST_JSON = stringPreferencesKey("fin_brain_city_cost_json")
        val FIN_BRAIN_LIQUID_CASH = doublePreferencesKey("fin_brain_liquid_cash")
        val FIN_BRAIN_LIQUID_CASH_UPDATED_AT = longPreferencesKey("fin_brain_liquid_cash_updated_at")
        val FIN_BRAIN_TUNING_BANNER_DISMISSED = booleanPreferencesKey("fin_brain_tuning_banner_dismissed")
        val FIN_BRAIN_CASH_NUDGE_DISMISSED_AT = longPreferencesKey("fin_brain_cash_nudge_dismissed_at")
        val FIN_BRAIN_ACTIVE_MODEL = stringPreferencesKey("fin_brain_active_model")
        val FIN_BRAIN_HOUSING_CATEGORIES = stringSetPreferencesKey("fin_brain_housing_categories")
        val FIN_BRAIN_DEBT_EMI_CATEGORIES = stringSetPreferencesKey("fin_brain_debt_emi_categories")
        val FIN_BRAIN_ALERT_CRITICAL = booleanPreferencesKey("fin_brain_alert_critical")
        val FIN_BRAIN_ALERT_MID_MONTH = booleanPreferencesKey("fin_brain_alert_mid_month")
        val FIN_BRAIN_ALERT_IDLE_CASH = booleanPreferencesKey("fin_brain_alert_idle_cash")
        val FIN_BRAIN_ALERT_POSITIVE = booleanPreferencesKey("fin_brain_alert_positive")
        val FIN_BRAIN_ALERT_SCORECARD = booleanPreferencesKey("fin_brain_alert_scorecard")
        val FIN_BRAIN_COOLDOWNS_JSON = stringPreferencesKey("fin_brain_cooldowns_json")
        val FIN_BRAIN_SINKING_FUNDS_JSON = stringPreferencesKey("fin_brain_sinking_funds_json")
    }

    private companion object {
        // F-Droid support nudge: at most one contextual prompt per this many days.
        const val SUPPORT_NUDGE_COOLDOWN_DAYS = 30L
        val finBrainJson = Json { ignoreUnknownKeys = true }
    }

    @Serializable
    private data class CityCostSnapshotDto(
        val cityName: String,
        val country: String,
        val tierLevel: Int,
        val costOfLivingIndex: Double? = null,
        val rentIndex: Double? = null,
        val groceriesIndex: Double? = null,
        val restaurantIndex: Double? = null,
        val source: String = CityCostSource.BUNDLED.name,
        val updatedAtEpochMs: Long = 0L
    )

    private fun decodeCityCostSnapshot(raw: String?): CityCostSnapshot? {
        if (raw.isNullOrBlank()) return null
        return try {
            val dto = finBrainJson.decodeFromString<CityCostSnapshotDto>(raw)
            CityCostSnapshot(
                cityName = dto.cityName,
                country = dto.country,
                tier = CityTier.fromLevel(dto.tierLevel),
                costOfLivingIndex = dto.costOfLivingIndex,
                rentIndex = dto.rentIndex,
                groceriesIndex = dto.groceriesIndex,
                restaurantIndex = dto.restaurantIndex,
                source = try {
                    CityCostSource.valueOf(dto.source)
                } catch (_: Exception) {
                    CityCostSource.BUNDLED
                },
                updatedAtEpochMs = dto.updatedAtEpochMs
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun encodeCityCostSnapshot(snapshot: CityCostSnapshot): String {
        val dto = CityCostSnapshotDto(
            cityName = snapshot.cityName,
            country = snapshot.country,
            tierLevel = snapshot.tier.level,
            costOfLivingIndex = snapshot.costOfLivingIndex,
            rentIndex = snapshot.rentIndex,
            groceriesIndex = snapshot.groceriesIndex,
            restaurantIndex = snapshot.restaurantIndex,
            source = snapshot.source.name,
            updatedAtEpochMs = snapshot.updatedAtEpochMs
        )
        return finBrainJson.encodeToString(dto)
    }

    private fun decodeSinkingFunds(raw: String?): List<SinkingFundItem> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            finBrainJson.decodeFromString<List<SinkingFundItem>>(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun encodeSinkingFunds(items: List<SinkingFundItem>): String =
        finBrainJson.encodeToString(items)

    val userPreferences: Flow<UserPreferences> = context.dataStore.data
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
                hideStatusBar = preferences[PreferencesKeys.HIDE_STATUS_BAR] ?: false,
                appFont = preferences[PreferencesKeys.APP_FONT]?.let {
                    try { AppFont.valueOf(it) } catch (_: Exception) { AppFont.SYSTEM }
                } ?: AppFont.SYSTEM,
                uiDensity = preferences[PreferencesKeys.UI_DENSITY]?.let {
                    try { UiDensity.valueOf(it) } catch (_: Exception) { UiDensity.COMPACT }
                } ?: UiDensity.COMPACT,
                odometerAnimationsEnabled = preferences[PreferencesKeys.ODOMETER_ANIMATIONS_ENABLED] ?: true,
                circularThemeRevealEnabled = preferences[PreferencesKeys.CIRCULAR_THEME_REVEAL_ENABLED] ?: true,
                hasSkippedSmsPermission = preferences[PreferencesKeys.HAS_SKIPPED_SMS_PERMISSION] ?: false,
                hasCompletedSmsScanAuth = preferences[PreferencesKeys.HAS_COMPLETED_SMS_SCAN_AUTH] ?: false,
                isDeveloperModeEnabled = preferences[PreferencesKeys.DEVELOPER_MODE_ENABLED] ?: false,
                hasShownScanTutorial = preferences[PreferencesKeys.HAS_SHOWN_SCAN_TUTORIAL] ?: false,
                smsScanMonths = preferences[PreferencesKeys.SMS_SCAN_MONTHS] ?: 3,
                smsScanAllTime = preferences[PreferencesKeys.SMS_SCAN_ALL_TIME] ?: true,
                baseCurrency = preferences[PreferencesKeys.BASE_CURRENCY] ?: "INR",
                unifiedCurrencyMode = preferences[PreferencesKeys.UNIFIED_CURRENCY_MODE] ?: false,
                displayCurrency = preferences[PreferencesKeys.DISPLAY_CURRENCY]
                    ?: preferences[PreferencesKeys.BASE_CURRENCY] ?: "INR",
                blurEffectsEnabled = preferences[PreferencesKeys.BLUR_EFFECTS_ENABLED] ?: false,
                navBarStyle = preferences[PreferencesKeys.NAV_BAR_STYLE]?.let {
                    try { NavBarStyle.valueOf(it) } catch (_: Exception) { NavBarStyle.NORMAL }
                } ?: NavBarStyle.NORMAL,
                hiddenNavTabs = preferences[PreferencesKeys.HIDDEN_NAV_TABS]
                    ?: com.pennywiseai.tracker.presentation.navigation.BottomNavItem.DEFAULT_HIDDEN_ROUTES,
                coverStyle = preferences[PreferencesKeys.COVER_STYLE]?.let {
                    try { CoverStyle.valueOf(it) } catch (_: Exception) { CoverStyle.FOREST }
                } ?: CoverStyle.FOREST,
                userName = preferences[PreferencesKeys.USER_NAME] ?: "User",
                profileImageUri = preferences[PreferencesKeys.PROFILE_IMAGE_URI]
                    ?: if (preferences[PreferencesKeys.HAS_COMPLETED_ONBOARDING] == true) "avatar://0" else null,
                profileBackgroundColor = preferences[PreferencesKeys.PROFILE_BACKGROUND_COLOR] ?: 0,
                hasCompletedOnboarding = preferences[PreferencesKeys.HAS_COMPLETED_ONBOARDING] ?: false,
                mainAccountKey = preferences[PreferencesKeys.MAIN_ACCOUNT_KEY],
                defaultTransactionTypes = preferences[PreferencesKeys.DEFAULT_TRANSACTION_TYPES] ?: setOf("ALL"),
                defaultPeriod = preferences[PreferencesKeys.DEFAULT_PERIOD] ?: "THIS_MONTH",
                defaultTrendGranularity = preferences[PreferencesKeys.DEFAULT_TREND_GRANULARITY] ?: "WEEKLY",
                defaultGroupBy = preferences[PreferencesKeys.ANALYTICS_GROUP_BY] ?: "CATEGORY",
                defaultCategories = preferences[PreferencesKeys.DEFAULT_CATEGORIES] ?: emptySet(),
                defaultAccounts = preferences[PreferencesKeys.DEFAULT_ACCOUNTS] ?: emptySet(),
                defaultTags = preferences[PreferencesKeys.DEFAULT_TAGS] ?: emptySet(),
                finBrainEnabled = preferences[PreferencesKeys.FIN_BRAIN_ENABLED] ?: false,
                finBrainOnlineEnrichmentEnabled = preferences[PreferencesKeys.FIN_BRAIN_ONLINE_ENRICHMENT_ENABLED] ?: true,
                finBrainBirthdateEpochDay = preferences[PreferencesKeys.FIN_BRAIN_BIRTHDATE_EPOCH_DAY],
                finBrainCityName = preferences[PreferencesKeys.FIN_BRAIN_CITY_NAME],
                finBrainCityCountry = preferences[PreferencesKeys.FIN_BRAIN_CITY_COUNTRY],
                finBrainCityTier = preferences[PreferencesKeys.FIN_BRAIN_CITY_TIER] ?: 2,
                finBrainIsManualTier = preferences[PreferencesKeys.FIN_BRAIN_IS_MANUAL_TIER] ?: false,
                finBrainCityCostJson = preferences[PreferencesKeys.FIN_BRAIN_CITY_COST_JSON],
                finBrainLiquidCash = preferences[PreferencesKeys.FIN_BRAIN_LIQUID_CASH],
                finBrainActiveModel = preferences[PreferencesKeys.FIN_BRAIN_ACTIVE_MODEL]
                    ?: BudgetingModelId.AUTO_ADAPTIVE.name,
                finBrainHousingCategories = preferences[PreferencesKeys.FIN_BRAIN_HOUSING_CATEGORIES] ?: emptySet(),
                finBrainDebtEmiCategories = preferences[PreferencesKeys.FIN_BRAIN_DEBT_EMI_CATEGORIES] ?: emptySet(),
                finBrainAlertCritical = preferences[PreferencesKeys.FIN_BRAIN_ALERT_CRITICAL] ?: true,
                finBrainAlertMidMonth = preferences[PreferencesKeys.FIN_BRAIN_ALERT_MID_MONTH] ?: true,
                finBrainAlertIdleCash = preferences[PreferencesKeys.FIN_BRAIN_ALERT_IDLE_CASH] ?: true,
                finBrainAlertPositive = preferences[PreferencesKeys.FIN_BRAIN_ALERT_POSITIVE] ?: true,
                finBrainAlertScorecard = preferences[PreferencesKeys.FIN_BRAIN_ALERT_SCORECARD] ?: true,
                finBrainSinkingFundsJson = preferences[PreferencesKeys.FIN_BRAIN_SINKING_FUNDS_JSON],
                budgetThresholdAlertEnabled = preferences[PreferencesKeys.BUDGET_THRESHOLD_ALERT_ENABLED] ?: false,
                budgetThresholdPercent = preferences[PreferencesKeys.BUDGET_THRESHOLD_PERCENT] ?: 80,
                goalProgressNotificationEnabled = preferences[PreferencesKeys.GOAL_PROGRESS_NOTIFICATION_ENABLED] ?: false,
                tagsReviewEnabled = preferences[PreferencesKeys.TAGS_REVIEW_ENABLED] ?: false,
                tagsReviewPeriod = TagsReviewPeriod.fromName(preferences[PreferencesKeys.TAGS_REVIEW_PERIOD]).name
            )
        }

    val baseCurrency: Flow<String> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.BASE_CURRENCY] ?: "INR"
        }

    val unifiedCurrencyMode: Flow<Boolean> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.UNIFIED_CURRENCY_MODE] ?: false
        }

    val displayCurrency: Flow<String> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.DISPLAY_CURRENCY]
                ?: preferences[PreferencesKeys.BASE_CURRENCY] ?: "INR"
        }

    val isDeveloperModeEnabled: Flow<Boolean> = context.dataStore.data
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
    val countCreditCardAsExpense: Flow<Boolean> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.COUNT_CREDIT_AS_EXPENSE] ?: false
        }

    val numberFormatStyle: Flow<NumberFormatStyle> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.NUMBER_FORMAT_STYLE]?.let {
                try {
                    NumberFormatStyle.valueOf(it)
                } catch (_: Exception) {
                    NumberFormatStyle.AUTO
                }
            } ?: NumberFormatStyle.AUTO
        }

    val dateFormatStyle: Flow<DateFormatStyle> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.DATE_FORMAT_STYLE]
                ?.let { name -> DateFormatStyle.entries.firstOrNull { it.name == name } }
                ?: DateFormatStyle.AUTO
        }

    suspend fun updateDarkThemeEnabled(enabled: Boolean?) {
        context.dataStore.edit { preferences ->
            if (enabled == null) {
                preferences.safeRemove(PreferencesKeys.DARK_THEME_ENABLED)
            } else {
                preferences[PreferencesKeys.DARK_THEME_ENABLED] = enabled
            }
        }
    }

    suspend fun updateDynamicColorEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.DYNAMIC_COLOR_ENABLED] = enabled
        }
    }

    suspend fun updateThemeStyle(themeStyle: ThemeStyle) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.THEME_STYLE] = themeStyle.name
        }
    }

    suspend fun updateAccentColor(accentColor: AccentColor) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.ACCENT_COLOR] = accentColor.name
        }
    }

    suspend fun updateAmoledMode(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.IS_AMOLED_MODE] = enabled
        }
    }

    val hideStatusBar: Flow<Boolean> = userPreferences.map { it.hideStatusBar }

    suspend fun updateHideStatusBar(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.HIDE_STATUS_BAR] = enabled
        }
    }

    suspend fun updateAppFont(appFont: AppFont) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.APP_FONT] = appFont.name
        }
    }

    suspend fun updateUiDensity(uiDensity: UiDensity) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.UI_DENSITY] = uiDensity.name
        }
    }

    suspend fun updateOdometerAnimationsEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.ODOMETER_ANIMATIONS_ENABLED] = enabled
        }
    }

    suspend fun updateCircularThemeRevealEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.CIRCULAR_THEME_REVEAL_ENABLED] = enabled
        }
    }

    suspend fun updateSkippedSmsPermission(skipped: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.HAS_SKIPPED_SMS_PERMISSION] = skipped
        }
    }
    
    suspend fun setDeveloperModeEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.DEVELOPER_MODE_ENABLED] = enabled
        }
    }

    suspend fun setCountCreditCardAsExpense(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.COUNT_CREDIT_AS_EXPENSE] = enabled
        }
    }

    /** The 9 PM recap notification (DailySummaryWorker); default in [DAILY_SUMMARY_DEFAULT]. */
    val dailySummaryEnabled: Flow<Boolean> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.DAILY_SUMMARY_ENABLED] ?: DAILY_SUMMARY_DEFAULT }

    suspend fun setDailySummaryEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.DAILY_SUMMARY_ENABLED] = enabled
        }
    }

    val budgetThresholdAlertEnabled: Flow<Boolean> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.BUDGET_THRESHOLD_ALERT_ENABLED] ?: false }

    suspend fun setBudgetThresholdAlertEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.BUDGET_THRESHOLD_ALERT_ENABLED] = enabled
        }
    }

    val budgetThresholdPercent: Flow<Int> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.BUDGET_THRESHOLD_PERCENT] ?: 80 }

    suspend fun setBudgetThresholdPercent(percent: Int) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.BUDGET_THRESHOLD_PERCENT] = percent
        }
    }

    suspend fun isBudgetCycleNotified(key: String): Boolean {
        val prefs = context.dataStore.data.first()
        return prefs[PreferencesKeys.BUDGET_NOTIFIED_CYCLES]?.contains(key) == true
    }

    suspend fun markBudgetCycleNotified(key: String) {
        context.dataStore.edit { preferences ->
            val current = preferences[PreferencesKeys.BUDGET_NOTIFIED_CYCLES] ?: emptySet()
            val updated = (current + key).toList().takeLast(100).toSet()
            preferences[PreferencesKeys.BUDGET_NOTIFIED_CYCLES] = updated
        }
    }

    val goalProgressNotificationEnabled: Flow<Boolean> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.GOAL_PROGRESS_NOTIFICATION_ENABLED] ?: false }

    suspend fun setGoalProgressNotificationEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.GOAL_PROGRESS_NOTIFICATION_ENABLED] = enabled
        }
    }

    suspend fun getGoalProgressLastNotifiedMonth(): String? {
        return context.dataStore.data.first()[PreferencesKeys.GOAL_PROGRESS_LAST_NOTIFIED_MONTH]
    }

    suspend fun setGoalProgressLastNotifiedMonth(ym: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.GOAL_PROGRESS_LAST_NOTIFIED_MONTH] = ym
        }
    }

    val tagsReviewEnabled: Flow<Boolean> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.TAGS_REVIEW_ENABLED] ?: false }

    suspend fun setTagsReviewEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.TAGS_REVIEW_ENABLED] = enabled
        }
    }

    val tagsReviewPeriod: Flow<TagsReviewPeriod> = context.dataStore.data
        .map { preferences -> TagsReviewPeriod.fromName(preferences[PreferencesKeys.TAGS_REVIEW_PERIOD]) }

    suspend fun setTagsReviewPeriod(period: TagsReviewPeriod) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.TAGS_REVIEW_PERIOD] = period.name
        }
    }

    suspend fun getTagsReviewLastNotifiedWindowEnd(): Long? {
        return context.dataStore.data.first()[PreferencesKeys.TAGS_REVIEW_LAST_NOTIFIED_WINDOW_END]
    }

    suspend fun setTagsReviewLastNotifiedWindowEnd(epochMillis: Long) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.TAGS_REVIEW_LAST_NOTIFIED_WINDOW_END] = epochMillis
        }
    }
    
    suspend fun updateSystemPrompt(prompt: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SYSTEM_PROMPT] = prompt
        }
    }
    
    fun getSystemPrompt(): Flow<String?> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.SYSTEM_PROMPT]
        }

    val selectedAiModelId: Flow<String> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.SELECTED_AI_MODEL_ID]
                ?: com.pennywiseai.tracker.core.Constants.ModelDownload.DEFAULT_MODEL.id
        }

    suspend fun getSelectedAiModelId(): String = selectedAiModelId.first()

    suspend fun setSelectedAiModelId(modelId: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SELECTED_AI_MODEL_ID] = modelId
        }
    }
    
    suspend fun markScanTutorialShown() {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.HAS_SHOWN_SCAN_TUTORIAL] = true
        }
    }
    
    suspend fun saveActiveDownloadId(id: Long) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.ACTIVE_DOWNLOAD_ID] = id
        }
    }
    
    suspend fun getActiveDownloadId(): Long? {
        return context.dataStore.data
            .map { preferences -> preferences[PreferencesKeys.ACTIVE_DOWNLOAD_ID] }
            .first()
    }
    
    suspend fun clearActiveDownloadId() {
        context.dataStore.edit { preferences ->
            preferences.safeRemove(PreferencesKeys.ACTIVE_DOWNLOAD_ID)
        }
    }
    
    val smsScanMonths: Flow<Int> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.SMS_SCAN_MONTHS] ?: 3 // Default to 3 months
        }
    
    suspend fun updateSmsScanMonths(months: Int) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SMS_SCAN_MONTHS] = months
        }
    }

    suspend fun getSmsScanMonths(): Int {
        return context.dataStore.data
            .map { preferences -> preferences[PreferencesKeys.SMS_SCAN_MONTHS] ?: 3 }
            .first()
    }

    val smsScanAllTime: Flow<Boolean> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.SMS_SCAN_ALL_TIME] ?: true
        }

    suspend fun updateSmsScanAllTime(allTime: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SMS_SCAN_ALL_TIME] = allTime
        }
    }

    suspend fun getSmsScanAllTime(): Boolean {
        return context.dataStore.data
            .map { preferences -> preferences[PreferencesKeys.SMS_SCAN_ALL_TIME] ?: true }
            .first()
    }

    val smsScanUseCustomDate: Flow<Boolean> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.SMS_SCAN_USE_CUSTOM_DATE] ?: false
        }

    suspend fun updateSmsScanUseCustomDate(useCustomDate: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SMS_SCAN_USE_CUSTOM_DATE] = useCustomDate
        }
    }

    suspend fun getSmsScanUseCustomDate(): Boolean {
        return context.dataStore.data
            .map { preferences -> preferences[PreferencesKeys.SMS_SCAN_USE_CUSTOM_DATE] ?: false }
            .first()
    }

    val smsScanCustomDate: Flow<Long?> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.SMS_SCAN_CUSTOM_DATE] }

    suspend fun updateSmsScanCustomDate(dateMillis: Long) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SMS_SCAN_CUSTOM_DATE] = dateMillis
        }
    }

    suspend fun getSmsScanCustomDate(): Long? {
        return context.dataStore.data
            .map { preferences -> preferences[PreferencesKeys.SMS_SCAN_CUSTOM_DATE] }
            .first()
    }
    
    suspend fun setLastScanTimestamp(timestamp: Long) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.LAST_SCAN_TIMESTAMP] = timestamp
        }
    }
    
    suspend fun setLastScanPeriod(period: Int) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.LAST_SCAN_PERIOD] = period
        }
    }

    val lastScanRecord: Flow<SmsScanRecord?> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.LAST_SCAN_RECORD]?.let(SmsScanRecord::fromJson) }

    suspend fun setLastScanRecord(record: SmsScanRecord) {
        context.dataStore.edit { preferences ->
            val current = preferences[PreferencesKeys.LAST_SCAN_RECORD]?.let(SmsScanRecord::fromJson)
            if (record.mayReplace(current)) {
                preferences[PreferencesKeys.LAST_SCAN_RECORD] = record.toJson()
            }
        }
    }

    val lastLiveSmsAt: Flow<Long?> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.LAST_LIVE_SMS_AT] }

    suspend fun setLastLiveSmsAt(millis: Long) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.LAST_LIVE_SMS_AT] = millis
        }
    }

    private fun tripNudgeKey(tripId: Long) = stringPreferencesKey("trip_nudge_$tripId")

    suspend fun claimTripNudge(trip: com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity, now: java.time.LocalDateTime): Boolean {
        val key = tripNudgeKey(trip.id)
        var claimed = false
        context.dataStore.edit { preferences ->
            claimedNudge(trip, now, TripNudgeState.decode(preferences[key]))?.let {
                preferences[key] = it.encode()
                claimed = true
            }
        }
        return claimed
    }

    suspend fun keepTripGoing(trip: com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity, now: java.time.LocalDateTime): Boolean {
        val key = tripNudgeKey(trip.id)
        var kept = false
        context.dataStore.edit { preferences ->
            keepGoingNudge(trip, now)?.let {
                preferences[key] = it.encode()
                kept = true
            }
        }
        return kept
    }

    suspend fun clearTripNudge(tripId: Long) {
        context.dataStore.edit { it.remove(tripNudgeKey(tripId)) }
    }

    val smsTrackingEnabled: Flow<Boolean> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.SMS_TRACKING_ENABLED] ?: true }

    suspend fun getSmsTrackingEnabled(): Boolean = smsTrackingEnabled.first()

    suspend fun setSmsTrackingEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SMS_TRACKING_ENABLED] = enabled
        }
    }

    /**
     * The user's saved share-card layout. Defaults have every section on: the preview
     * shows exactly what will be sent, so an opinionated default is safe and means the
     * first share is two taps rather than a configuration exercise.
     */
    val shareCardConfig: Flow<ShareCardConfig> = context.dataStore.data
        .map { preferences ->
            ShareCardConfig(
                hero = ShareHero.fromName(preferences[PreferencesKeys.SHARE_CARD_HERO]),
                period = SharePeriod.fromName(preferences[PreferencesKeys.SHARE_CARD_PERIOD]),
            )
        }

    /**
     * The month ("2026-07") whose share prompt the user has already dismissed or acted
     * on, or null if they never have.
     */
    val sharePromptHandledMonth: Flow<String?> = context.dataStore.data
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
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SHARE_PROMPT_HANDLED_MONTH] = month
        }
    }

    /** Whether the one-time Home Pro card (#945) has been tapped or dismissed. */
    val proHomeCardHandled: Flow<Boolean> = context.dataStore.data
        .map { it[PreferencesKeys.PRO_HOME_CARD_HANDLED] ?: false }

    /** Marked on the user's action, not on display — same reasoning as [markSharePromptHandled]. */
    suspend fun markProHomeCardHandled() {
        context.dataStore.edit { it[PreferencesKeys.PRO_HOME_CARD_HANDLED] = true }
    }

    /** Whether the one-time "start budgets on payday?" Home card was accepted or dismissed. */
    val paydaySuggestionHandled: Flow<Boolean> = context.dataStore.data
        .map { it[PreferencesKeys.PAYDAY_SUGGESTION_HANDLED] ?: false }

    /** Marked on the user's action, not on display — same reasoning as [markSharePromptHandled]. */
    suspend fun markPaydaySuggestionHandled() {
        context.dataStore.edit { it[PreferencesKeys.PAYDAY_SUGGESTION_HANDLED] = true }
    }

    /** Whether the top-of-Home layout customization reminder banner was dismissed. */
    val homeCustomizeBannerDismissed: Flow<Boolean> = context.dataStore.data
        .map { it[PreferencesKeys.HOME_CUSTOMIZE_BANNER_DISMISSED] ?: false }

    suspend fun dismissHomeCustomizeBanner() {
        context.dataStore.edit { it[PreferencesKeys.HOME_CUSTOMIZE_BANNER_DISMISSED] = true }
    }

    /** Recurring-bill suggestions marked "Not recurring"; they never come back. */
    val dismissedRecurringSuggestions: Flow<Set<String>> = context.dataStore.data
        .map { it[PreferencesKeys.DISMISSED_RECURRING_SUGGESTIONS] ?: emptySet() }

    suspend fun addDismissedRecurringSuggestions(keys: Collection<String>) {
        if (keys.isEmpty()) return
        context.dataStore.edit {
            it[PreferencesKeys.DISMISSED_RECURRING_SUGGESTIONS] =
                (it[PreferencesKeys.DISMISSED_RECURRING_SUGGESTIONS] ?: emptySet()) + keys
        }
    }

    suspend fun removeDismissedRecurringSuggestion(key: String) {
        context.dataStore.edit {
            it[PreferencesKeys.DISMISSED_RECURRING_SUGGESTIONS] =
                (it[PreferencesKeys.DISMISSED_RECURRING_SUGGESTIONS] ?: emptySet()) - key
        }
    }

    /** Suggestion keys the Home card showed when it was last dismissed. */
    val recurringHomeCardSeen: Flow<Set<String>> = context.dataStore.data
        .map { it[PreferencesKeys.RECURRING_HOME_CARD_SEEN] ?: emptySet() }

    /** When the Home card was last dismissed (epoch millis), or null. */
    val recurringHomeCardDismissedAt: Flow<Long?> = context.dataStore.data
        .map { it[PreferencesKeys.RECURRING_HOME_CARD_DISMISSED_AT] }

    suspend fun dismissRecurringHomeCard(shownKeys: Collection<String>, nowMillis: Long) {
        context.dataStore.edit {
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
    suspend fun tryRecordRecurringOffer(key: String, today: LocalDate, perMerchantDays: Long): Boolean {
        var allowed = false
        context.dataStore.edit { prefs ->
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
    suspend fun releaseRecurringOffer(key: String, today: LocalDate) {
        context.dataStore.edit { prefs ->
            prefs[PreferencesKeys.RECURRING_OFFER_LOG] =
                (prefs[PreferencesKeys.RECURRING_OFFER_LOG] ?: emptySet()) - "$key|${today.toEpochDay()}"
        }
    }

    suspend fun setShareCardConfig(config: ShareCardConfig) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SHARE_CARD_HERO] = config.hero.name
            preferences[PreferencesKeys.SHARE_CARD_PERIOD] = config.period.name
        }
    }

    suspend fun setFirstLaunchTime(timestamp: Long) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.FIRST_LAUNCH_TIME] = timestamp
        }
    }
    
    suspend fun hasShownReviewPrompt(): Boolean {
        return context.dataStore.data
            .map { preferences -> preferences[PreferencesKeys.HAS_SHOWN_REVIEW_PROMPT] ?: false }
            .first()
    }
    
    suspend fun markReviewPromptShown() {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.HAS_SHOWN_REVIEW_PROMPT] = true
            preferences[PreferencesKeys.LAST_REVIEW_PROMPT_TIME] = System.currentTimeMillis()
        }
    }
    
    // Flow methods for backup/restore
    fun getLastScanTimestamp(): Flow<Long?> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.LAST_SCAN_TIMESTAMP] }
    
    fun getLastScanPeriod(): Flow<Int?> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.LAST_SCAN_PERIOD] }
    
    fun getFirstLaunchTime(): Flow<Long?> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.FIRST_LAUNCH_TIME] }
    
    fun getHasShownReviewPrompt(): Flow<Boolean> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.HAS_SHOWN_REVIEW_PROMPT] ?: false }
    
    fun getLastReviewPromptTime(): Flow<Long?> = context.dataStore.data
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
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.HAS_SHOWN_SCAN_TUTORIAL] = shown
        }
    }

    val hasCompletedSmsScanAuth: Flow<Boolean> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.HAS_COMPLETED_SMS_SCAN_AUTH] ?: false }

    suspend fun getHasCompletedSmsScanAuth(): Boolean {
        return context.dataStore.data
            .map { preferences -> preferences[PreferencesKeys.HAS_COMPLETED_SMS_SCAN_AUTH] ?: false }
            .first()
    }

    suspend fun setHasCompletedSmsScanAuth(completed: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.HAS_COMPLETED_SMS_SCAN_AUTH] = completed
        }
    }
    
    suspend fun updateHasShownReviewPrompt(shown: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.HAS_SHOWN_REVIEW_PROMPT] = shown
        }
    }
    
    suspend fun updateLastReviewPromptTime(timestamp: Long) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.LAST_REVIEW_PROMPT_TIME] = timestamp
        }
    }

    // App Lock methods
    val isAppLockEnabled: Flow<Boolean> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.APP_LOCK_ENABLED] ?: false
        }

    suspend fun setAppLockEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.APP_LOCK_ENABLED] = enabled
        }
    }

    /**
     * Atomically updates both app lock enabled state and authentication timestamp.
     * This prevents race conditions where the flow sees enabled=true but timestamp=0.
     */
    suspend fun setAppLockEnabledWithTimestamp(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.APP_LOCK_ENABLED] = enabled
            if (enabled) {
                preferences[PreferencesKeys.LAST_AUTH_TIMESTAMP] = System.currentTimeMillis()
            }
        }
    }

    val appLockTimeoutMinutes: Flow<Int> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.APP_LOCK_TIMEOUT_MINUTES] ?: 1 // Default to 1 minute
        }

    suspend fun setAppLockTimeoutMinutes(minutes: Int) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.APP_LOCK_TIMEOUT_MINUTES] = minutes
        }
    }

    /**
     * Atomically updates timeout and authentication timestamp.
     * This prevents immediate lock when changing timeout by resetting the auth time.
     */
    suspend fun setAppLockTimeoutWithTimestamp(minutes: Int) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.APP_LOCK_TIMEOUT_MINUTES] = minutes
            preferences[PreferencesKeys.LAST_AUTH_TIMESTAMP] = System.currentTimeMillis()
        }
    }

    suspend fun getAppLockTimeoutMinutes(): Int {
        return context.dataStore.data
            .map { preferences -> preferences[PreferencesKeys.APP_LOCK_TIMEOUT_MINUTES] ?: 1 }
            .first()
    }

    suspend fun setLastAuthTimestamp(timestamp: Long) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.LAST_AUTH_TIMESTAMP] = timestamp
        }
    }

    suspend fun getLastAuthTimestamp(): Long {
        return context.dataStore.data
            .map { preferences -> preferences[PreferencesKeys.LAST_AUTH_TIMESTAMP] ?: 0L }
            .first()
    }

    /** True only the first time it's called: the no-screen-lock notice is shown once. */
    suspend fun claimAppLockNoScreenLockNotice(): Boolean {
        var first = false
        context.dataStore.edit { preferences ->
            first = preferences[PreferencesKeys.APP_LOCK_NO_SCREEN_LOCK_NOTICE_SHOWN] != true
            preferences[PreferencesKeys.APP_LOCK_NO_SCREEN_LOCK_NOTICE_SHOWN] = true
        }
        return first
    }

    fun getLastAuthTimestampFlow(): Flow<Long> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.LAST_AUTH_TIMESTAMP] ?: 0L
        }

    // Feature discovery - Full resync hint
    val hasUsedFullResync: Flow<Boolean> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.HAS_USED_FULL_RESYNC] ?: false
        }

    suspend fun markFullResyncUsed() {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.HAS_USED_FULL_RESYNC] = true
        }
    }

    // Pro tier — UI-cached entitlement so first frame after cold start
    // doesn't flicker `false → true` while BillingClient connects. Real
    // source of truth is Play; this is a hint only.
    val proCachedIsPro: Flow<Boolean> = context.dataStore.data
        .map { it[PreferencesKeys.PRO_CACHED_IS_PRO] ?: false }

    suspend fun setProCachedIsPro(isPro: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.PRO_CACHED_IS_PRO] = isPro
        }
    }

    /** Stored website license (Dodo). Null [StoredLicense.key] means none. */
    val storedLicense: Flow<StoredLicense?> = context.dataStore.data.map { p ->
        p[PreferencesKeys.LICENSE_KEY]?.let { key ->
            StoredLicense(
                key = key,
                instanceId = p[PreferencesKeys.LICENSE_INSTANCE_ID],
                validatedAt = p[PreferencesKeys.LICENSE_VALIDATED_AT] ?: 0L,
                productName = p[PreferencesKeys.LICENSE_PRODUCT_NAME],
            )
        }
    }

    suspend fun setStoredLicense(license: StoredLicense?) {
        context.dataStore.edit { p ->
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
    val supportNudgeLastShownDay: Flow<Long> = context.dataStore.data
        .map { it[PreferencesKeys.SUPPORT_NUDGE_LAST_SHOWN_DAY] ?: 0L }

    /**
     * Atomically decides whether to show the contextual F-Droid "Support
     * development" nudge and, if so, records it as shown before returning — so
     * back-to-back power-feature moments can't show it twice. Returns true at
     * most once per [SUPPORT_NUDGE_COOLDOWN_DAYS] days, across every trigger
     * site (a single global timestamp). Callers gate on the F-Droid flavor.
     */
    suspend fun claimSupportNudge(): Boolean {
        val today = LocalDate.now().toEpochDay()
        // Check-and-set inside a single edit{} so the read and write are one
        // atomic transaction — DataStore serializes edit blocks, so two
        // concurrent claims can't both observe the stale timestamp and win.
        var claimed = false
        context.dataStore.edit { prefs ->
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
    val lastStatementImportAt: Flow<Long?> = context.dataStore.data
        .map { it[PreferencesKeys.LAST_STATEMENT_IMPORT_AT] }

    suspend fun markStatementImported(epochMillis: Long) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.LAST_STATEMENT_IMPORT_AT] = epochMillis
        }
    }

    /**
     * Spreadsheet statement column mappings (#13), JSON keyed by header
     * signature — see StatementTableParser.encodeMappings. Device-local, not
     * backed up: a lost mapping costs one re-map.
     */
    suspend fun getStatementColumnMappings(): String? =
        context.dataStore.data.first()[PreferencesKeys.STATEMENT_COLUMN_MAPPINGS]

    suspend fun setStatementColumnMappings(json: String) {
        context.dataStore.edit { it[PreferencesKeys.STATEMENT_COLUMN_MAPPINGS] = json }
    }

    // What's New feature
    suspend fun getLastSeenAppVersion(): String? {
        return context.dataStore.data
            .map { preferences -> preferences[PreferencesKeys.LAST_SEEN_APP_VERSION] }
            .first()
    }

    suspend fun setLastSeenAppVersion(version: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.LAST_SEEN_APP_VERSION] = version
        }
    }

    // Unified Currency Mode
    suspend fun setUnifiedCurrencyMode(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.UNIFIED_CURRENCY_MODE] = enabled
        }
    }

    suspend fun setDisplayCurrency(currency: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.DISPLAY_CURRENCY] = currency
        }
    }

    // Budget Groups Migration
    val hasMigratedToBudgetGroups: Flow<Boolean> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.HAS_MIGRATED_TO_BUDGET_GROUPS] ?: false
        }

    suspend fun setHasMigratedToBudgetGroups(migrated: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.HAS_MIGRATED_TO_BUDGET_GROUPS] = migrated
        }
    }

    // Monthly Budget
    val monthlyBudgetLimit: Flow<java.math.BigDecimal?> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.MONTHLY_BUDGET_LIMIT]?.let { java.math.BigDecimal(it) }
        }

    suspend fun updateMonthlyBudgetLimit(amount: java.math.BigDecimal?) {
        context.dataStore.edit { preferences ->
            if (amount == null) {
                preferences.safeRemove(PreferencesKeys.MONTHLY_BUDGET_LIMIT)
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
    val budgetCycleStartDay: Flow<Int> = context.dataStore.data
        .map { preferences ->
            val raw = preferences[PreferencesKeys.BUDGET_CYCLE_START_DAY] ?: 1
            if (raw == com.pennywiseai.tracker.domain.model.BudgetCycle.LAST_WORKING_DAY) raw else raw.coerceIn(1, 31)
        }

    suspend fun getBudgetCycleStartDay(): Int = budgetCycleStartDay.first()

    suspend fun updateBudgetCycleStartDay(day: Int) {
        val clamped = if (day == com.pennywiseai.tracker.domain.model.BudgetCycle.LAST_WORKING_DAY) day else day.coerceIn(1, 31)
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.BUDGET_CYCLE_START_DAY] = clamped
        }
        // Every widget computes "this cycle" from this day.
        WidgetRefresher.refreshTransactionWidgets(context)
    }

    /**
     * Explicit base-currency choice from the Settings currency selector. Marks the
     * currency as user-set so the main account can no longer override it.
     */
    suspend fun updateBaseCurrency(currency: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.BASE_CURRENCY] = currency
            preferences[PreferencesKeys.BASE_CURRENCY_USER_SET] = true
        }
    }

    suspend fun updateNumberFormatStyle(style: NumberFormatStyle) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.NUMBER_FORMAT_STYLE] = style.name
        }
    }

    suspend fun updateDateFormatStyle(style: DateFormatStyle) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.DATE_FORMAT_STYLE] = style.name
        }
    }

    /**
     * Sets the base currency derived from the user's main account, but only if the
     * user hasn't explicitly chosen one via the Settings currency selector. The
     * explicit selector always wins.
     */
    suspend fun applyMainAccountCurrency(currency: String) {
        context.dataStore.edit { preferences ->
            if (preferences[PreferencesKeys.BASE_CURRENCY_USER_SET] != true) {
                preferences[PreferencesKeys.BASE_CURRENCY] = currency
            }
        }
    }

    // Balance Visibility
    val isBalanceHidden: Flow<Boolean> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.BALANCE_HIDDEN] ?: true // hidden until the user reveals it
        }

    /**
     * Whether every screen masks amounts, not just Home. Only a saved choice counts:
     * until the user taps the eye, Home stays hidden ([isBalanceHidden]) and the rest
     * of the app shows its numbers, so a fresh install doesn't look empty.
     */
    val isAmountHiddenEverywhere: Flow<Boolean> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.BALANCE_HIDDEN] ?: false }

    suspend fun setBalanceHidden(hidden: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.BALANCE_HIDDEN] = hidden
        }
        // The widgets' totals follow the same eye.
        WidgetRefresher.refreshTransactionWidgets(context)
    }

    /**
     * Flips the saved hide choice in one read-modify-write, so the eye and a shake
     * can't race. Returns the new value. [hiddenWhenUnset] is what the caller sees
     * before any choice: Home's eye sees hidden ([isBalanceHidden]), a shake sees
     * the rest of the app shown ([isAmountHiddenEverywhere]), so it hides.
     */
    suspend fun toggleBalanceHidden(hiddenWhenUnset: Boolean = true): Boolean {
        var hidden = true
        context.dataStore.edit { preferences ->
            hidden = !(preferences[PreferencesKeys.BALANCE_HIDDEN] ?: hiddenWhenUnset)
            preferences[PreferencesKeys.BALANCE_HIDDEN] = hidden
        }
        WidgetRefresher.refreshTransactionWidgets(context)
        return hidden
    }

    /** Shake the phone to hide / show amounts. Off by default: a jolt in a pocket shouldn't reveal them. */
    val shakeToHideAmounts: Flow<Boolean> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.SHAKE_TO_HIDE_AMOUNTS] ?: false }

    suspend fun setShakeToHideAmounts(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SHAKE_TO_HIDE_AMOUNTS] = enabled
        }
    }

    /** Motion/Anti-Theft sensitivity: Sensitive (default) responds faster to grabs and light shakes. */
    val antiTheftSensitivity: Flow<AntiTheftSensitivity> = context.dataStore.data
        .map { preferences ->
            AntiTheftSensitivity.fromString(preferences[PreferencesKeys.ANTI_THEFT_SENSITIVITY])
        }

    suspend fun setAntiTheftSensitivity(sensitivity: AntiTheftSensitivity) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.ANTI_THEFT_SENSITIVITY] = sensitivity.name
        }
    }

    /** True only the first time it's called: the first shake explains the gesture. */
    suspend fun claimShakeToHideHint(): Boolean {
        var first = false
        context.dataStore.edit { preferences ->
            first = preferences[PreferencesKeys.SHAKE_TO_HIDE_HINT_SHOWN] != true
            preferences[PreferencesKeys.SHAKE_TO_HIDE_HINT_SHOWN] = true
        }
        return first
    }

    // Replace UPI VPAs with matching contact names at display time.
    // Off by default — turning on prompts for READ_CONTACTS.
    val useContactsForVpa: Flow<Boolean> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.USE_CONTACTS_FOR_VPA] ?: false
        }

    suspend fun setUseContactsForVpa(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.USE_CONTACTS_FOR_VPA] = enabled
        }
    }

    /** The user's own UPI ID (#346), or null until they enter one. */
    val upiId: Flow<String?> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.UPI_ID]?.takeIf { it.isNotBlank() } }

    /** Blank or null clears it. */
    suspend fun setUpiId(id: String?) {
        context.dataStore.edit { preferences ->
            val trimmed = id?.trim().orEmpty()
            if (trimmed.isEmpty()) preferences.safeRemove(PreferencesKeys.UPI_ID) else preferences[PreferencesKeys.UPI_ID] = trimmed
        }
    }

    // Selected Profile
    val selectedProfileId: Flow<Long?> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.SELECTED_PROFILE_ID] }

    suspend fun updateSelectedProfileId(profileId: Long?) {
        context.dataStore.edit { preferences ->
            if (profileId == null) {
                preferences.safeRemove(PreferencesKeys.SELECTED_PROFILE_ID)
            } else {
                preferences[PreferencesKeys.SELECTED_PROFILE_ID] = profileId
            }
        }
        // The spend widgets are scoped to the selected profile.
        WidgetRefresher.refreshTransactionWidgets(context)
    }

    // Blur Effects
    val blurEffectsEnabled: Flow<Boolean> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.BLUR_EFFECTS_ENABLED] ?: false
        }

    suspend fun updateBlurEffectsEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.BLUR_EFFECTS_ENABLED] = enabled
        }
    }

    // Navigation Bar Style
    suspend fun updateNavBarStyle(style: NavBarStyle) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.NAV_BAR_STYLE] = style.name
        }
    }

    // Bottom-bar tabs (#912). Read-modify-write inside one edit so quick
    // toggles of two tabs can't overwrite each other.
    suspend fun setNavTabHidden(route: String, hidden: Boolean) {
        context.dataStore.edit { preferences ->
            val current = preferences[PreferencesKeys.HIDDEN_NAV_TABS]
                ?: com.pennywiseai.tracker.presentation.navigation.BottomNavItem.DEFAULT_HIDDEN_ROUTES
            preferences[PreferencesKeys.HIDDEN_NAV_TABS] =
                if (hidden) current + route else current - route
            // Manually turning Chat ON in Appearance already shows the Experimental AI dialog,
            // so mark the one-time first-visit caution as shown too.
            if (route == com.pennywiseai.tracker.presentation.navigation.BottomNavItem.Chat.route && !hidden) {
                applyAutoChatCautionShown(preferences)
            }
        }
    }

    val isAutoChatCautionPending: Flow<Boolean> = context.dataStore.data
        .map { preferences -> isAutoChatCautionPending(preferences) }

    /**
     * Automatically turns on the Chat bottom-bar tab when a local AI model finishes
     * downloading, and schedules the one-time Experimental AI popup on first visit
     * to the Chat tab if it hasn't been shown yet for this install.
     */
    suspend fun onModelDownloadedEnableChatTab() {
        context.dataStore.edit { preferences ->
            applyModelDownloadedEnableChatTab(preferences)
        }
    }

    suspend fun markAutoChatCautionShown() {
        context.dataStore.edit { preferences ->
            applyAutoChatCautionShown(preferences)
        }
    }

    internal fun isAutoChatCautionPending(preferences: androidx.datastore.preferences.core.Preferences): Boolean =
        preferences[PreferencesKeys.HAS_SHOWN_AUTO_CHAT_CAUTION] != true

    internal fun applyModelDownloadedEnableChatTab(preferences: androidx.datastore.preferences.core.MutablePreferences) {
        val chatRoute = com.pennywiseai.tracker.presentation.navigation.BottomNavItem.Chat.route
        val current = preferences[PreferencesKeys.HIDDEN_NAV_TABS]
            ?: com.pennywiseai.tracker.presentation.navigation.BottomNavItem.DEFAULT_HIDDEN_ROUTES
        preferences[PreferencesKeys.HIDDEN_NAV_TABS] = current - chatRoute
        if (preferences[PreferencesKeys.HAS_SHOWN_AUTO_CHAT_CAUTION] != true) {
            preferences[PreferencesKeys.AUTO_CHAT_CAUTION_PENDING] = true
        }
    }

    internal fun applyAutoChatCautionShown(preferences: androidx.datastore.preferences.core.MutablePreferences) {
        preferences[PreferencesKeys.HAS_SHOWN_AUTO_CHAT_CAUTION] = true
        preferences[PreferencesKeys.AUTO_CHAT_CAUTION_PENDING] = false
    }

    suspend fun updateHiddenNavTabs(routes: Set<String>) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.HIDDEN_NAV_TABS] = routes
        }
    }

    // Analytics Chart Type
    suspend fun saveAnalyticsChartType(chartType: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.ANALYTICS_CHART_TYPE] = chartType
        }
    }

    fun getAnalyticsChartType(): Flow<String?> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.ANALYTICS_CHART_TYPE] }

    suspend fun saveAnalyticsGroupBy(groupBy: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.ANALYTICS_GROUP_BY] = groupBy
        }
    }

    fun getAnalyticsGroupBy(): Flow<String?> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.ANALYTICS_GROUP_BY] }

    // Default Filters
    val defaultTransactionTypes: Flow<Set<String>> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.DEFAULT_TRANSACTION_TYPES] ?: setOf("ALL")
        }

    suspend fun updateDefaultTransactionTypes(types: Set<String>) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.DEFAULT_TRANSACTION_TYPES] = if (types.isEmpty()) setOf("ALL") else types
        }
    }

    val defaultPeriod: Flow<String> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.DEFAULT_PERIOD] ?: "THIS_MONTH"
        }

    suspend fun updateDefaultPeriod(period: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.DEFAULT_PERIOD] = period
        }
    }

    val defaultTrendGranularity: Flow<String> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.DEFAULT_TREND_GRANULARITY] ?: "WEEKLY"
        }

    suspend fun updateDefaultTrendGranularity(granularity: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.DEFAULT_TREND_GRANULARITY] = granularity
        }
    }

    val defaultCategories: Flow<Set<String>> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.DEFAULT_CATEGORIES] ?: emptySet()
        }

    suspend fun updateDefaultCategories(categories: Set<String>) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.DEFAULT_CATEGORIES] = categories
        }
    }

    val defaultAccounts: Flow<Set<String>> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.DEFAULT_ACCOUNTS] ?: emptySet()
        }

    suspend fun updateDefaultAccounts(accounts: Set<String>) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.DEFAULT_ACCOUNTS] = accounts
        }
    }

    val defaultTags: Flow<Set<String>> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.DEFAULT_TAGS] ?: emptySet()
        }

    suspend fun updateDefaultTags(tags: Set<String>) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.DEFAULT_TAGS] = tags
        }
    }

    // Cover Style
    suspend fun updateCoverStyle(style: CoverStyle) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.COVER_STYLE] = style.name
        }
    }

    // Home sections (#770)
    val homeSectionLayout: Flow<List<Pair<HomeSection, Boolean>>> = context.dataStore.data
        .map { preferences -> HomeSectionLayout.decode(preferences[PreferencesKeys.HOME_SECTIONS]) }

    /** Read-modify-write inside one `edit` so rapid taps can't clobber each other. */
    suspend fun updateHomeSectionLayout(
        transform: (List<Pair<HomeSection, Boolean>>) -> List<Pair<HomeSection, Boolean>>
    ) {
        context.dataStore.edit { preferences ->
            val current = HomeSectionLayout.decode(preferences[PreferencesKeys.HOME_SECTIONS])
            preferences[PreferencesKeys.HOME_SECTIONS] = HomeSectionLayout.encode(transform(current))
        }
    }

    /** Accounts left out of "Safe to spend" ("bankName_last4"); empty = every spendable account counts. */
    val safeToSpendExcludedAccounts: Flow<Set<String>> = context.dataStore.data
        .map { preferences -> preferences[PreferencesKeys.SAFE_TO_SPEND_EXCLUDED] ?: emptySet() }

    suspend fun setSafeToSpendAccountIncluded(key: String, included: Boolean) {
        context.dataStore.edit { preferences ->
            val current = preferences[PreferencesKeys.SAFE_TO_SPEND_EXCLUDED] ?: emptySet()
            preferences[PreferencesKeys.SAFE_TO_SPEND_EXCLUDED] = if (included) current - key else current + key
        }
    }

    // Profile & Onboarding
    suspend fun updateUserName(name: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.USER_NAME] = name
        }
    }

    suspend fun updateProfileImageUri(uri: String?) {
        context.dataStore.edit { preferences ->
            if (uri == null) {
                preferences.safeRemove(PreferencesKeys.PROFILE_IMAGE_URI)
            } else {
                preferences[PreferencesKeys.PROFILE_IMAGE_URI] = uri
            }
        }
    }

    suspend fun updateProfileBackgroundColor(color: Int) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.PROFILE_BACKGROUND_COLOR] = color
        }
    }

    suspend fun updateHasCompletedOnboarding(completed: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.HAS_COMPLETED_ONBOARDING] = completed
        }
    }

    suspend fun updateMainAccountKey(accountKey: String?) {
        context.dataStore.edit { preferences ->
            if (accountKey == null) {
                preferences.safeRemove(PreferencesKeys.MAIN_ACCOUNT_KEY)
            } else {
                preferences[PreferencesKeys.MAIN_ACCOUNT_KEY] = accountKey
            }
        }
    }

    val scheduledFolderBackupEnabled: Flow<Boolean> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.SCHEDULED_FOLDER_BACKUP_ENABLED] ?: false
        }

    val scheduledFolderBackupTreeUri: Flow<String?> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.SCHEDULED_FOLDER_BACKUP_TREE_URI]
        }

    val scheduledFolderBackupLastTimestamp: Flow<Long?> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.SCHEDULED_FOLDER_BACKUP_LAST_TIMESTAMP]
        }

    val scheduledFolderBackupLastSkippedReceipts: Flow<Int> = context.dataStore.data
        .map { it[PreferencesKeys.SCHEDULED_FOLDER_BACKUP_LAST_SKIPPED_RECEIPTS] ?: 0 }

    suspend fun isScheduledFolderBackupEnabled(): Boolean {
        return scheduledFolderBackupEnabled.first()
    }

    suspend fun getScheduledFolderBackupTreeUri(): String? {
        return scheduledFolderBackupTreeUri.first()
    }

    suspend fun setScheduledFolderBackupEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SCHEDULED_FOLDER_BACKUP_ENABLED] = enabled
        }
    }

    suspend fun setScheduledFolderBackupTreeUri(treeUri: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SCHEDULED_FOLDER_BACKUP_TREE_URI] = treeUri
        }
    }

    suspend fun setScheduledFolderBackupLastTimestamp(timestamp: Long) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SCHEDULED_FOLDER_BACKUP_LAST_TIMESTAMP] = timestamp
        }
    }

    suspend fun recordScheduledFolderBackup(timestamp: Long, skippedReceipts: Int) {
        // One edit, so "Last backup" never pairs a new time with the previous backup's count.
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SCHEDULED_FOLDER_BACKUP_LAST_TIMESTAMP] = timestamp
            preferences[PreferencesKeys.SCHEDULED_FOLDER_BACKUP_LAST_SKIPPED_RECEIPTS] = skippedReceipts
        }
    }

    val exportIncludeReceipts: Flow<Boolean> = context.dataStore.data
        .map { it[PreferencesKeys.EXPORT_INCLUDE_RECEIPTS] ?: true }

    val folderBackupIncludeReceipts: Flow<Boolean> = context.dataStore.data
        .map { it[PreferencesKeys.FOLDER_BACKUP_INCLUDE_RECEIPTS] ?: false }

    suspend fun setExportIncludeReceipts(include: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.EXPORT_INCLUDE_RECEIPTS] = include }
    }

    suspend fun setFolderBackupIncludeReceipts(include: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.FOLDER_BACKUP_INCLUDE_RECEIPTS] = include }
    }

    val isIncomeHiddenByDefault: Flow<Boolean> = context.dataStore.data
        .map { it[PreferencesKeys.IS_INCOME_HIDDEN_BY_DEFAULT] ?: true }

    suspend fun setIncomeHiddenByDefault(hidden: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.IS_INCOME_HIDDEN_BY_DEFAULT] = hidden }
    }

    val recordTransactionLocation: Flow<Boolean> = context.dataStore.data
        .map { it[PreferencesKeys.RECORD_TRANSACTION_LOCATION] ?: false }

    suspend fun setRecordTransactionLocation(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.RECORD_TRANSACTION_LOCATION] = enabled }
    }

    val authMethod: Flow<String> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.AUTH_METHOD] ?: "DEVICE_CREDENTIAL"
        }

    suspend fun setAuthMethod(method: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.AUTH_METHOD] = method
        }
    }

    val isDemoModeEnabled: Flow<Boolean> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.DEMO_MODE_ENABLED] ?: false
        }

    suspend fun setDemoModeEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.DEMO_MODE_ENABLED] = enabled
        }
    }

    val isAutomationIntegrationEnabled: Flow<Boolean> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.AUTOMATION_INTEGRATION_ENABLED] ?: true
        }

    suspend fun setAutomationIntegrationEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.AUTOMATION_INTEGRATION_ENABLED] = enabled
        }
    }

    val automationSecretKey: Flow<String> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.AUTOMATION_SECRET_KEY] ?: ""
        }

    suspend fun setAutomationSecretKey(key: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.AUTOMATION_SECRET_KEY] = key.trim()
        }
    }

    val backupPassphrase: Flow<String?> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.BACKUP_PASSPHRASE]?.takeIf { it.isNotBlank() }
        }

    suspend fun setBackupPassphrase(passphrase: String?) {
        context.dataStore.edit { preferences ->
            if (passphrase.isNullOrBlank()) {
                preferences.safeRemove(PreferencesKeys.BACKUP_PASSPHRASE)
            } else {
                preferences[PreferencesKeys.BACKUP_PASSPHRASE] = passphrase
            }
        }
    }

    val backupProfilesJson: Flow<String?> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.BACKUP_PROFILES_JSON]
        }

    suspend fun setBackupProfilesJson(json: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.BACKUP_PROFILES_JSON] = json
        }
    }

    val finBrainProfile: Flow<FinBrainProfile> = context.dataStore.data
        .map { preferences ->
            val modelId = preferences[PreferencesKeys.FIN_BRAIN_ACTIVE_MODEL]?.let { raw ->
                try {
                    BudgetingModelId.valueOf(raw)
                } catch (_: Exception) {
                    BudgetingModelId.AUTO_ADAPTIVE
                }
            } ?: BudgetingModelId.AUTO_ADAPTIVE
            val snapshot = decodeCityCostSnapshot(preferences[PreferencesKeys.FIN_BRAIN_CITY_COST_JSON])
            FinBrainProfile(
                enabled = preferences[PreferencesKeys.FIN_BRAIN_ENABLED] ?: false,
                onlineEnrichmentEnabled = preferences[PreferencesKeys.FIN_BRAIN_ONLINE_ENRICHMENT_ENABLED] ?: true,
                birthdate = preferences[PreferencesKeys.FIN_BRAIN_BIRTHDATE_EPOCH_DAY]?.let { LocalDate.ofEpochDay(it) },
                cityName = preferences[PreferencesKeys.FIN_BRAIN_CITY_NAME],
                cityCountry = preferences[PreferencesKeys.FIN_BRAIN_CITY_COUNTRY],
                cityTier = CityTier.fromLevel(preferences[PreferencesKeys.FIN_BRAIN_CITY_TIER] ?: 2),
                isManualTier = preferences[PreferencesKeys.FIN_BRAIN_IS_MANUAL_TIER] ?: false,
                cityCostSnapshot = snapshot,
                liquidCash = preferences[PreferencesKeys.FIN_BRAIN_LIQUID_CASH],
                liquidCashUpdatedAtEpochMs = preferences[PreferencesKeys.FIN_BRAIN_LIQUID_CASH_UPDATED_AT],
                activeModel = modelId,
                ceilingMapping = CeilingCategoryMapping(
                    housingCategories = preferences[PreferencesKeys.FIN_BRAIN_HOUSING_CATEGORIES] ?: emptySet(),
                    debtEmiCategories = preferences[PreferencesKeys.FIN_BRAIN_DEBT_EMI_CATEGORIES] ?: emptySet()
                ),
                alerts = AlertToggles(
                    criticalEnabled = preferences[PreferencesKeys.FIN_BRAIN_ALERT_CRITICAL] ?: true,
                    midMonthEnabled = preferences[PreferencesKeys.FIN_BRAIN_ALERT_MID_MONTH] ?: true,
                    idleCashEnabled = preferences[PreferencesKeys.FIN_BRAIN_ALERT_IDLE_CASH] ?: true,
                    positiveEnabled = preferences[PreferencesKeys.FIN_BRAIN_ALERT_POSITIVE] ?: true,
                    scorecardEnabled = preferences[PreferencesKeys.FIN_BRAIN_ALERT_SCORECARD] ?: true
                ),
                sinkingFunds = decodeSinkingFunds(preferences[PreferencesKeys.FIN_BRAIN_SINKING_FUNDS_JSON])
            )
        }

    val finBrainCooldownsJson: Flow<String?> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.FIN_BRAIN_COOLDOWNS_JSON]
        }

    val finBrainTuningBannerDismissed: Flow<Boolean> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.FIN_BRAIN_TUNING_BANNER_DISMISSED] ?: false
        }

    val finBrainCashNudgeDismissedAt: Flow<Long?> = context.dataStore.data
        .map { preferences ->
            preferences[PreferencesKeys.FIN_BRAIN_CASH_NUDGE_DISMISSED_AT]
        }

    suspend fun dismissFinBrainTuningBanner() {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.FIN_BRAIN_TUNING_BANNER_DISMISSED] = true
        }
    }

    suspend fun dismissFinBrainCashNudge() {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.FIN_BRAIN_CASH_NUDGE_DISMISSED_AT] = System.currentTimeMillis()
        }
    }

    suspend fun setFinBrainEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.FIN_BRAIN_ENABLED] = enabled
        }
    }

    suspend fun setFinBrainOnlineEnrichmentEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.FIN_BRAIN_ONLINE_ENRICHMENT_ENABLED] = enabled
        }
    }

    suspend fun setFinBrainBirthdate(date: LocalDate?) {
        context.dataStore.edit { preferences ->
            if (date == null) {
                preferences.safeRemove(PreferencesKeys.FIN_BRAIN_BIRTHDATE_EPOCH_DAY)
            } else {
                preferences[PreferencesKeys.FIN_BRAIN_BIRTHDATE_EPOCH_DAY] = date.toEpochDay()
            }
        }
    }

    suspend fun setFinBrainCitySelection(
        cityName: String?,
        country: String?,
        tier: CityTier,
        isManualTier: Boolean,
        snapshot: CityCostSnapshot? = null
    ) {
        context.dataStore.edit { preferences ->
            if (cityName.isNullOrBlank()) {
                preferences.safeRemove(PreferencesKeys.FIN_BRAIN_CITY_NAME)
            } else {
                preferences[PreferencesKeys.FIN_BRAIN_CITY_NAME] = cityName
            }
            if (country.isNullOrBlank()) {
                preferences.safeRemove(PreferencesKeys.FIN_BRAIN_CITY_COUNTRY)
            } else {
                preferences[PreferencesKeys.FIN_BRAIN_CITY_COUNTRY] = country
            }
            preferences[PreferencesKeys.FIN_BRAIN_CITY_TIER] = tier.level
            preferences[PreferencesKeys.FIN_BRAIN_IS_MANUAL_TIER] = isManualTier
            if (snapshot == null) {
                preferences.safeRemove(PreferencesKeys.FIN_BRAIN_CITY_COST_JSON)
            } else {
                preferences[PreferencesKeys.FIN_BRAIN_CITY_COST_JSON] = encodeCityCostSnapshot(snapshot)
            }
        }
    }

    suspend fun setFinBrainManualTier(tier: CityTier) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.FIN_BRAIN_CITY_TIER] = tier.level
            preferences[PreferencesKeys.FIN_BRAIN_IS_MANUAL_TIER] = true
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_CITY_NAME)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_CITY_COUNTRY)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_CITY_COST_JSON)
        }
    }

    suspend fun setFinBrainCityCostSnapshot(snapshot: CityCostSnapshot?) {
        context.dataStore.edit { preferences ->
            if (snapshot == null) {
                preferences.safeRemove(PreferencesKeys.FIN_BRAIN_CITY_COST_JSON)
            } else {
                preferences[PreferencesKeys.FIN_BRAIN_CITY_COST_JSON] = encodeCityCostSnapshot(snapshot)
                preferences[PreferencesKeys.FIN_BRAIN_CITY_TIER] = snapshot.tier.level
            }
        }
    }

    suspend fun setFinBrainLiquidCash(amount: Double?) {
        context.dataStore.edit { preferences ->
            if (amount == null) {
                preferences.safeRemove(PreferencesKeys.FIN_BRAIN_LIQUID_CASH)
                preferences.safeRemove(PreferencesKeys.FIN_BRAIN_LIQUID_CASH_UPDATED_AT)
            } else {
                preferences[PreferencesKeys.FIN_BRAIN_LIQUID_CASH] = amount.coerceAtLeast(0.0)
                preferences[PreferencesKeys.FIN_BRAIN_LIQUID_CASH_UPDATED_AT] = System.currentTimeMillis()
                preferences.safeRemove(PreferencesKeys.FIN_BRAIN_CASH_NUDGE_DISMISSED_AT)
            }
        }
    }

    suspend fun setFinBrainActiveModel(modelId: BudgetingModelId) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.FIN_BRAIN_ACTIVE_MODEL] = modelId.name
        }
    }

    suspend fun setFinBrainHousingCategories(categories: Set<String>) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.FIN_BRAIN_HOUSING_CATEGORIES] = categories
        }
    }

    suspend fun setFinBrainDebtEmiCategories(categories: Set<String>) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.FIN_BRAIN_DEBT_EMI_CATEGORIES] = categories
        }
    }

    suspend fun setFinBrainAlertToggles(toggles: AlertToggles) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.FIN_BRAIN_ALERT_CRITICAL] = toggles.criticalEnabled
            preferences[PreferencesKeys.FIN_BRAIN_ALERT_MID_MONTH] = toggles.midMonthEnabled
            preferences[PreferencesKeys.FIN_BRAIN_ALERT_IDLE_CASH] = toggles.idleCashEnabled
            preferences[PreferencesKeys.FIN_BRAIN_ALERT_POSITIVE] = toggles.positiveEnabled
            preferences[PreferencesKeys.FIN_BRAIN_ALERT_SCORECARD] = toggles.scorecardEnabled
        }
    }

    suspend fun setFinBrainCooldownsJson(json: String?) {
        context.dataStore.edit { preferences ->
            if (json.isNullOrBlank()) {
                preferences.safeRemove(PreferencesKeys.FIN_BRAIN_COOLDOWNS_JSON)
            } else {
                preferences[PreferencesKeys.FIN_BRAIN_COOLDOWNS_JSON] = json
            }
        }
    }

    suspend fun setFinBrainSinkingFunds(items: List<SinkingFundItem>) {
        context.dataStore.edit { preferences ->
            if (items.isEmpty()) {
                preferences.safeRemove(PreferencesKeys.FIN_BRAIN_SINKING_FUNDS_JSON)
            } else {
                preferences[PreferencesKeys.FIN_BRAIN_SINKING_FUNDS_JSON] = encodeSinkingFunds(items)
            }
        }
    }

    suspend fun restoreFinBrainPreferences(
        enabled: Boolean,
        onlineEnrichmentEnabled: Boolean,
        birthdateEpochDay: Long?,
        cityName: String?,
        cityCountry: String?,
        cityTier: Int,
        isManualTier: Boolean,
        cityCostJson: String?,
        liquidCash: Double?,
        activeModel: String,
        housingCategories: Set<String>,
        debtEmiCategories: Set<String>,
        alertCritical: Boolean,
        alertMidMonth: Boolean,
        alertIdleCash: Boolean,
        alertPositive: Boolean,
        alertScorecard: Boolean,
        sinkingFundsJson: String? = null
    ) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.FIN_BRAIN_ENABLED] = enabled
            preferences[PreferencesKeys.FIN_BRAIN_ONLINE_ENRICHMENT_ENABLED] = onlineEnrichmentEnabled
            if (birthdateEpochDay != null) {
                preferences[PreferencesKeys.FIN_BRAIN_BIRTHDATE_EPOCH_DAY] = birthdateEpochDay
            } else {
                preferences.safeRemove(PreferencesKeys.FIN_BRAIN_BIRTHDATE_EPOCH_DAY)
            }
            if (!cityName.isNullOrBlank()) {
                preferences[PreferencesKeys.FIN_BRAIN_CITY_NAME] = cityName
            } else {
                preferences.safeRemove(PreferencesKeys.FIN_BRAIN_CITY_NAME)
            }
            if (!cityCountry.isNullOrBlank()) {
                preferences[PreferencesKeys.FIN_BRAIN_CITY_COUNTRY] = cityCountry
            } else {
                preferences.safeRemove(PreferencesKeys.FIN_BRAIN_CITY_COUNTRY)
            }
            preferences[PreferencesKeys.FIN_BRAIN_CITY_TIER] = cityTier
            preferences[PreferencesKeys.FIN_BRAIN_IS_MANUAL_TIER] = isManualTier
            if (!cityCostJson.isNullOrBlank()) {
                preferences[PreferencesKeys.FIN_BRAIN_CITY_COST_JSON] = cityCostJson
            } else {
                preferences.safeRemove(PreferencesKeys.FIN_BRAIN_CITY_COST_JSON)
            }
            if (liquidCash != null) {
                preferences[PreferencesKeys.FIN_BRAIN_LIQUID_CASH] = liquidCash
            } else {
                preferences.safeRemove(PreferencesKeys.FIN_BRAIN_LIQUID_CASH)
            }
            preferences[PreferencesKeys.FIN_BRAIN_ACTIVE_MODEL] = activeModel
            preferences[PreferencesKeys.FIN_BRAIN_HOUSING_CATEGORIES] = housingCategories
            preferences[PreferencesKeys.FIN_BRAIN_DEBT_EMI_CATEGORIES] = debtEmiCategories
            preferences[PreferencesKeys.FIN_BRAIN_ALERT_CRITICAL] = alertCritical
            preferences[PreferencesKeys.FIN_BRAIN_ALERT_MID_MONTH] = alertMidMonth
            preferences[PreferencesKeys.FIN_BRAIN_ALERT_IDLE_CASH] = alertIdleCash
            preferences[PreferencesKeys.FIN_BRAIN_ALERT_POSITIVE] = alertPositive
            preferences[PreferencesKeys.FIN_BRAIN_ALERT_SCORECARD] = alertScorecard
            if (!sinkingFundsJson.isNullOrBlank()) {
                preferences[PreferencesKeys.FIN_BRAIN_SINKING_FUNDS_JSON] = sinkingFundsJson
            } else {
                preferences.safeRemove(PreferencesKeys.FIN_BRAIN_SINKING_FUNDS_JSON)
            }
        }
    }

    /**
     * Wipes all user data preferences, filters, exclusions, backup profiles, and linked accounts.
     */
    suspend fun clearUserData() {
        context.dataStore.edit { preferences ->
            preferences.safeRemove(PreferencesKeys.SAFE_TO_SPEND_EXCLUDED)
            preferences.safeRemove(PreferencesKeys.MAIN_ACCOUNT_KEY)
            preferences.safeRemove(PreferencesKeys.BACKUP_PROFILES_JSON)
            preferences.safeRemove(PreferencesKeys.BACKUP_PASSPHRASE)
            preferences.safeRemove(PreferencesKeys.SCHEDULED_FOLDER_BACKUP_ENABLED)
            preferences.safeRemove(PreferencesKeys.SCHEDULED_FOLDER_BACKUP_TREE_URI)
            preferences.safeRemove(PreferencesKeys.SCHEDULED_FOLDER_BACKUP_LAST_TIMESTAMP)
            preferences.safeRemove(PreferencesKeys.DEFAULT_TRANSACTION_TYPES)
            preferences.safeRemove(PreferencesKeys.DEFAULT_PERIOD)
            preferences.safeRemove(PreferencesKeys.DEFAULT_TREND_GRANULARITY)
            preferences.safeRemove(PreferencesKeys.DEFAULT_CATEGORIES)
            preferences.safeRemove(PreferencesKeys.DEFAULT_ACCOUNTS)
            preferences.safeRemove(PreferencesKeys.DEFAULT_TAGS)
            preferences.safeRemove(PreferencesKeys.SELECTED_PROFILE_ID)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_ENABLED)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_ONLINE_ENRICHMENT_ENABLED)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_BIRTHDATE_EPOCH_DAY)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_CITY_NAME)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_CITY_COUNTRY)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_CITY_TIER)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_IS_MANUAL_TIER)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_CITY_COST_JSON)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_LIQUID_CASH)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_ACTIVE_MODEL)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_HOUSING_CATEGORIES)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_DEBT_EMI_CATEGORIES)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_ALERT_CRITICAL)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_ALERT_MID_MONTH)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_ALERT_IDLE_CASH)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_ALERT_POSITIVE)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_ALERT_SCORECARD)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_COOLDOWNS_JSON)
            preferences.safeRemove(PreferencesKeys.FIN_BRAIN_SINKING_FUNDS_JSON)
        }
    }
}

data class UserPreferences(
    val isDarkThemeEnabled: Boolean? = null, // null means follow system
    val isDynamicColorEnabled: Boolean = false, // Default to custom brand colors
    val themeStyle: ThemeStyle = ThemeStyle.DYNAMIC,
    val accentColor: AccentColor = AccentColor.SURFACE,
    val isAmoledMode: Boolean = false,
    val hideStatusBar: Boolean = false,
    val appFont: AppFont = AppFont.SYSTEM,
    val uiDensity: UiDensity = UiDensity.COMPACT,
    val odometerAnimationsEnabled: Boolean = true,
    val circularThemeRevealEnabled: Boolean = true,
    val hasSkippedSmsPermission: Boolean = false,
    val hasCompletedSmsScanAuth: Boolean = false,
    val isDeveloperModeEnabled: Boolean = false,
    val hasShownScanTutorial: Boolean = false,
    val smsScanMonths: Int = 3,
    val smsScanAllTime: Boolean = true,
    val baseCurrency: String = "INR",
    val unifiedCurrencyMode: Boolean = false,
    val displayCurrency: String = "INR",
    val blurEffectsEnabled: Boolean = false,
    val navBarStyle: NavBarStyle = NavBarStyle.NORMAL,
    val hiddenNavTabs: Set<String> = emptySet(),
    val coverStyle: CoverStyle = CoverStyle.FOREST,
    val userName: String = "User",
    val profileImageUri: String? = null,
    val profileBackgroundColor: Int = 0,
    val hasCompletedOnboarding: Boolean = false,
    val mainAccountKey: String? = null,
    val selectedProfileId: Long? = null,
    /** Day of the month (1..31) the budget cycle starts on. 1 = calendar month. */
    val budgetCycleStartDay: Int = 1,
    val defaultTransactionTypes: Set<String> = setOf("ALL"),
    val defaultPeriod: String = "THIS_MONTH",
    val defaultTrendGranularity: String = "WEEKLY",
    val defaultGroupBy: String = "CATEGORY",
    val defaultCategories: Set<String> = emptySet(),
    val defaultAccounts: Set<String> = emptySet(),
    val defaultTags: Set<String> = emptySet(),
    val finBrainEnabled: Boolean = false,
    val finBrainOnlineEnrichmentEnabled: Boolean = true,
    val finBrainBirthdateEpochDay: Long? = null,
    val finBrainCityName: String? = null,
    val finBrainCityCountry: String? = null,
    val finBrainCityTier: Int = 2,
    val finBrainIsManualTier: Boolean = false,
    val finBrainCityCostJson: String? = null,
    val finBrainLiquidCash: Double? = null,
    val finBrainActiveModel: String = "AUTO_ADAPTIVE",
    val finBrainHousingCategories: Set<String> = emptySet(),
    val finBrainDebtEmiCategories: Set<String> = emptySet(),
    val finBrainAlertCritical: Boolean = true,
    val finBrainAlertMidMonth: Boolean = true,
    val finBrainAlertIdleCash: Boolean = true,
    val finBrainAlertPositive: Boolean = true,
    val finBrainAlertScorecard: Boolean = true,
    val finBrainSinkingFundsJson: String? = null,
    val budgetThresholdAlertEnabled: Boolean = false,
    val budgetThresholdPercent: Int = 80,
    val goalProgressNotificationEnabled: Boolean = false,
    val tagsReviewEnabled: Boolean = false,
    val tagsReviewPeriod: String = TagsReviewPeriod.PAST_DAY.name
)

/**
 * Removes [key] without returning a non-null `T` from [MutablePreferences.remove], preventing
 * Kotlin JVM unboxing NullPointerExceptions when primitive keys (`Long`, `Double`, `Int`) are absent.
 */
private fun <T> MutablePreferences.safeRemove(key: Preferences.Key<T>) {
    if (contains(key)) {
        remove(key)
    }
}

/** A website-sold Pro license as persisted in DataStore. */
data class StoredLicense(
    val key: String,
    val instanceId: String?,
    val validatedAt: Long,
    val productName: String?,
)
