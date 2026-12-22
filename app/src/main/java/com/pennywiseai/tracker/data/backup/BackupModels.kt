package com.pennywiseai.tracker.data.backup

import com.pennywiseai.tracker.data.database.entity.*
import kotlinx.serialization.Contextual
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * Backup format models.
 *
 * ## Compatibility contract (see docs/backup-format.md)
 *
 * Serialized with [backupJson] (kotlinx.serialization), which is configured to
 * be tolerant in both directions:
 *  - **Backward** (old backup → new app): every field here has a Kotlin
 *    default, so a key missing from an older backup falls back to that default
 *    instead of crashing. THIS is the property that fixes the "can't restore an
 *    old backup" bug — never remove a default from a field that ships in a
 *    release.
 *  - **Forward** (new backup → old app): `ignoreUnknownKeys = true` means a
 *    field added in a newer version is silently ignored by an older app.
 *
 * Invariant for maintainers: **every property in this file, and every backup-
 * serialized entity, must have a default value.** A `BackupSchemaGuardTest`
 * enforces this in CI.
 */
@Serializable
data class PennyWiseBackup(
    @SerialName("_format")
    val format: String = CURRENT_FORMAT,

    @SerialName("_warning")
    val warning: String = "Contains sensitive financial data. Keep this file secure.",

    @SerialName("_created")
    val created: String = LocalDateTime.now().toString(),

    @SerialName("metadata")
    val metadata: BackupMetadata = BackupMetadata(),

    @SerialName("database")
    val database: DatabaseSnapshot = DatabaseSnapshot(),

    @SerialName("preferences")
    val preferences: PreferencesSnapshot = PreferencesSnapshot(),

    // Receipt photos (#839), embedded so the backup stays one JSON file that
    // every app version can read — older apps just ignore this key, and
    // backups written before it existed decode to an empty list.
    @SerialName("receipts")
    val receipts: List<BackupReceipt> = emptyList()
) {
    companion object {
        /** Current format string written by this app version. */
        const val CURRENT_FORMAT = "Autocent Backup v2.0"

        /** Compatible format prefixes accepted on import (Autocent and legacy PennyWise backups). */
        val COMPATIBLE_PREFIXES = listOf("AutoCent Backup v2", "Autocent Backup v2", "PennyWise Backup v1", "PennyWise AI Backup v2")

        fun isCompatibleFormat(format: String): Boolean =
            COMPATIBLE_PREFIXES.any { format.startsWith(it) }

        /** Prefix accepted on import — any `v1.x` backup is compatible. Kept for backwards-compatibility. */
        const val COMPATIBLE_PREFIX = "PennyWise Backup v1"
    }
}

/**
 * Encrypted backup envelope. When a backup is password-protected, the serialized
 * [PennyWiseBackup] JSON payload is encrypted using AES-256-GCM and wrapped in this schema.
 */
@Serializable
data class EncryptedBackupEnvelope(
    @SerialName("_encrypted")
    val encrypted: Boolean = true,

    @SerialName("_format")
    val format: String = CURRENT_ENCRYPTED_FORMAT,

    @SerialName("algorithm")
    val algorithm: String = "AES-256-GCM",

    @SerialName("kdf")
    val kdf: String = "PBKDF2WithHmacSHA256",

    @SerialName("iterations")
    val iterations: Int = 100_000,

    @SerialName("salt")
    val saltBase64: String = "",

    @SerialName("iv")
    val ivBase64: String = "",

    @SerialName("ciphertext")
    val ciphertextBase64: String = ""
) {
    companion object {
        const val CURRENT_ENCRYPTED_FORMAT = "Autocent Encrypted Backup v2.0"
        val COMPATIBLE_ENCRYPTED_PREFIXES = listOf(
            "Autocent Encrypted Backup v2",
            "PennyWise AI Encrypted Backup v2",
            "PennyWise Encrypted Backup"
        )

        fun isCompatibleEncryptedFormat(format: String): Boolean =
            COMPATIBLE_ENCRYPTED_PREFIXES.any { format.startsWith(it) }
    }
}

/**
 * One receipt photo. [path] is the transaction's `receiptPath` (relative to
 * `filesDir`, e.g. `receipts/receipt_123.jpg`); [dataBase64] is the file's
 * bytes, standard Base64. Untrusted on import — see [BackupReceipts].
 */
@Serializable
data class BackupReceipt(
    @SerialName("path")
    val path: String = "",

    @SerialName("data_base64")
    val dataBase64: String = ""
)

/**
 * Metadata about the backup. Informational only — never block an import on it,
 * so every field is defaulted and a malformed/absent metadata block still lets
 * the database restore.
 */
@Serializable
data class BackupMetadata(
    @SerialName("export_id")
    val exportId: String = "",

    @SerialName("app_version")
    val appVersion: String = "",

    @SerialName("database_version")
    val databaseVersion: Int = 0,

    @SerialName("device")
    val device: String = "",

    @SerialName("android_version")
    val androidVersion: Int = 0,

    @SerialName("statistics")
    val statistics: BackupStatistics = BackupStatistics()
)

/**
 * Statistics about the backup content.
 */
@Serializable
data class BackupStatistics(
    @SerialName("total_transactions")
    val totalTransactions: Int = 0,

    @SerialName("total_categories")
    val totalCategories: Int = 0,

    @SerialName("total_cards")
    val totalCards: Int = 0,

    @SerialName("total_subscriptions")
    val totalSubscriptions: Int = 0,

    @SerialName("total_rules")
    val totalRules: Int = 0,

    @SerialName("total_rule_applications")
    val totalRuleApplications: Int = 0,

    @SerialName("total_exchange_rates")
    val totalExchangeRates: Int = 0,

    @SerialName("total_budgets")
    val totalBudgets: Int = 0,

    @SerialName("total_budget_categories")
    val totalBudgetCategories: Int = 0,

    @SerialName("total_transaction_splits")
    val totalTransactionSplits: Int = 0,

    @SerialName("total_bank_notifications")
    val totalBankNotifications: Int = 0,

    @SerialName("total_loans")
    val totalLoans: Int = 0,

    @SerialName("total_transaction_groups")
    val totalTransactionGroups: Int = 0,

    @SerialName("total_profiles")
    val totalProfiles: Int = 0,

    @SerialName("total_budget_month_snapshots")
    val totalBudgetMonthSnapshots: Int = 0,

    @SerialName("total_budget_category_month_snapshots")
    val totalBudgetCategoryMonthSnapshots: Int = 0,

    @SerialName("total_merchant_aliases")
    val totalMerchantAliases: Int = 0,

    @SerialName("total_recurring_transactions")
    val totalRecurringTransactions: Int = 0,

    @SerialName("total_receipts")
    val totalReceipts: Int = 0,

    @SerialName("total_goals")
    val totalGoals: Int = 0,

    @SerialName("total_goal_contributions")
    val totalGoalContributions: Int = 0,

    @SerialName("total_loan_shares")
    val totalLoanShares: Int = 0,
    @SerialName("total_transaction_links")
    val totalTransactionLinks: Int = 0,
    @SerialName("total_transaction_locations")
    val totalTransactionLocations: Int = 0,
    @SerialName("total_webhook_profiles")
    val totalWebhookProfiles: Int = 0,
    @SerialName("total_freeze_periods")
    val totalFreezePeriods: Int = 0,
    @SerialName("total_trip_exclusions")
    val totalTripExclusions: Int = 0,

    @SerialName("date_range")
    val dateRange: DateRange? = null
)

/**
 * Date range of transactions.
 */
@Serializable
data class DateRange(
    @SerialName("earliest")
    val earliest: String? = null,

    @SerialName("latest")
    val latest: String? = null
)

/**
 * Complete database snapshot.
 *
 * Every list defaults to `emptyList()`, so a backup that omits a whole table
 * (older formats, or a newer table an older app never knew about) imports
 * cleanly with that table simply empty.
 */
@Serializable
data class DatabaseSnapshot(
    @SerialName("transactions")
    val transactions: List<TransactionEntity> = emptyList(),

    @SerialName("categories")
    val categories: List<CategoryEntity> = emptyList(),

    @SerialName("cards")
    val cards: List<CardEntity> = emptyList(),

    @SerialName("account_balances")
    val accountBalances: List<AccountBalanceEntity> = emptyList(),

    @SerialName("subscriptions")
    val subscriptions: List<SubscriptionEntity> = emptyList(),

    @SerialName("merchant_mappings")
    val merchantMappings: List<MerchantMappingEntity> = emptyList(),

    @SerialName("merchant_aliases")
    val merchantAliases: List<MerchantAliasEntity> = emptyList(),

    @SerialName("unrecognized_sms")
    val unrecognizedSms: List<UnrecognizedSmsEntity> = emptyList(),

    @SerialName("chat_messages")
    val chatMessages: List<ChatMessage> = emptyList(),

    @SerialName("rules")
    val rules: List<RuleEntity> = emptyList(),

    @SerialName("rule_applications")
    val ruleApplications: List<RuleApplicationEntity> = emptyList(),

    @SerialName("exchange_rates")
    val exchangeRates: List<ExchangeRateEntity> = emptyList(),

    @SerialName("budgets")
    val budgets: List<BudgetEntity> = emptyList(),

    @SerialName("budget_categories")
    val budgetCategories: List<BudgetCategoryEntity> = emptyList(),

    @SerialName("transaction_splits")
    val transactionSplits: List<TransactionSplitEntity> = emptyList(),

    @SerialName("bank_notifications")
    val bankNotifications: List<BankNotificationEntity> = emptyList(),

    @SerialName("loans")
    val loans: List<LoanEntity> = emptyList(),

    @SerialName("transaction_groups")
    val transactionGroups: List<TransactionGroupEntity> = emptyList(),

    @SerialName("profiles")
    val profiles: List<ProfileEntity> = emptyList(),

    @SerialName("budget_month_snapshots")
    val budgetMonthSnapshots: List<BudgetMonthSnapshotEntity> = emptyList(),

    @SerialName("budget_category_month_snapshots")
    val budgetCategoryMonthSnapshots: List<BudgetCategoryMonthSnapshotEntity> = emptyList(),

    @SerialName("tags")
    val tags: List<TagEntity> = emptyList(),

    @SerialName("transaction_tag_cross_refs")
    val transactionTagCrossRefs: List<TransactionTagCrossRef> = emptyList(),

    @SerialName("recurring_transactions")
    val recurringTransactions: List<RecurringTransactionEntity> = emptyList(),

    // Savings goals (#914). Contributions reference goals by id and,
    // optionally, transactions by id; the importer remaps both.
    @SerialName("goals")
    val goals: List<GoalEntity> = emptyList(),

    @SerialName("goal_contributions")
    val goalContributions: List<GoalContributionEntity> = emptyList(),

    // Split-bill shares (#346): each points at a loan and a transaction by id;
    // the importer remaps both.
    @SerialName("loan_shares")
    val loanShares: List<LoanShareEntity> = emptyList(),

    @SerialName("transaction_links")
    val transactionLinks: List<TransactionLinkEntity> = emptyList(),
    @SerialName("refund_links")
    val refundLinks: List<UpstreamRefundLinkSnapshot> = emptyList(),
    @SerialName("trip_exclusions")
    val tripExclusions: List<TripExclusionEntity> = emptyList(),
    @SerialName("transaction_locations")
    val transactionLocations: List<TransactionLocationEntity> = emptyList(),
    @SerialName("webhook_profiles")
    val webhookProfiles: List<WebhookProfileEntity> = emptyList(),
    @SerialName("freeze_periods")
    val freezePeriods: List<FreezePeriodEntity> = emptyList()
)

/**
 * Upstream `RefundLinkEntity` wire model (`refund_links` in upstream `.pennywisebackup`).
 * Upstream serializes `RefundLinkEntity` properties in camelCase (`purchaseId`, `refundId`,
 * `createdAt`), while `@JsonNames` also accepts snake_case if ever emitted. Translated on
 * import into [TransactionLinkEntity] for the fork's cross-currency linking table.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class UpstreamRefundLinkSnapshot(
    val id: Long = 0,

    @JsonNames("purchase_id")
    val purchaseId: Long = 0,

    @JsonNames("refund_id")
    val refundId: Long = 0,

    @Contextual
    val amount: BigDecimal = BigDecimal.ZERO,

    @JsonNames("created_at")
    @Contextual
    val createdAt: LocalDateTime = LocalDateTime.now()
)

/**
 * User preferences snapshot. Every section is defaulted so a backup missing a
 * whole section (or written by an app that didn't have it yet) still imports.
 */
@Serializable
data class PreferencesSnapshot(
    @SerialName("theme")
    val theme: ThemePreferences = ThemePreferences(),

    @SerialName("sms")
    val sms: SmsPreferences = SmsPreferences(),

    @SerialName("developer")
    val developer: DeveloperPreferences = DeveloperPreferences(),

    @SerialName("app")
    val app: AppPreferences = AppPreferences()
)

@Serializable
data class ThemePreferences(
    @SerialName("is_dark_theme_enabled")
    val isDarkThemeEnabled: Boolean? = null,

    @SerialName("is_dynamic_color_enabled")
    val isDynamicColorEnabled: Boolean = false,

    // Routes of hidden bottom-bar tabs (#912). Null in older backups, so a
    // restore of one leaves the current choice alone.
    @SerialName("hidden_nav_tabs")
    val hiddenNavTabs: List<String>? = null,

    @SerialName("app_font")
    val appFont: String? = null,

    @SerialName("ui_density")
    val uiDensity: String? = null,

    @SerialName("odometer_animations_enabled")
    val odometerAnimationsEnabled: Boolean? = null,

    @SerialName("circular_theme_reveal_enabled")
    val circularThemeRevealEnabled: Boolean? = null
)

@Serializable
data class SmsPreferences(
    @SerialName("has_skipped_sms_permission")
    val hasSkippedSmsPermission: Boolean = false,

    @SerialName("sms_scan_months")
    val smsScanMonths: Int = 6,

    @SerialName("last_scan_timestamp")
    val lastScanTimestamp: Long? = null,

    @SerialName("last_scan_period")
    val lastScanPeriod: Int? = null,

    @SerialName("sms_scan_use_custom_date")
    val smsScanUseCustomDate: Boolean = false,

    @SerialName("sms_scan_custom_date")
    val smsScanCustomDate: Long? = null
)

@Serializable
data class DeveloperPreferences(
    @SerialName("is_developer_mode_enabled")
    val isDeveloperModeEnabled: Boolean = false,

    @SerialName("system_prompt")
    val systemPrompt: String? = null
)

@Serializable
data class AppPreferences(
    @SerialName("has_shown_scan_tutorial")
    val hasShownScanTutorial: Boolean = false,

    @SerialName("first_launch_time")
    val firstLaunchTime: Long? = null,

    @SerialName("has_shown_review_prompt")
    val hasShownReviewPrompt: Boolean = false,

    @SerialName("last_review_prompt_time")
    val lastReviewPromptTime: Long? = null,

    // Website-sold Pro license (Dodo). Travels with the backup so a restore on
    // a new phone keeps Pro without re-entering the key or hitting the
    // one-device activation limit. Both optional: pre-license backups omit them.
    @SerialName("license_key")
    val licenseKey: String? = null,

    @SerialName("license_instance_id")
    val licenseInstanceId: String? = null,

    // Accounts the user chose to ignore (#826), as "bankName_last4" keys.
    // Without this a restore silently starts tracking a relative's account
    // again. Defaulted, so pre-#826 backups still import.
    @SerialName("ignored_accounts")
    val ignoredAccounts: List<String> = emptyList(),

    // The order the user dragged their accounts into (#1395), as "bankName_last4"
    // keys. FULL exports only, like ignored_accounts. Defaulted, so older backups
    // import and leave this device's order alone.
    @SerialName("account_order")
    val accountOrder: List<String> = emptyList(),

    @SerialName("bank_account_merges")
    val bankAccountMerges: Map<String, String> = emptyMap(),

    // The user's own UPI ID for split-bill requests (#346). FULL exports only.
    @SerialName("upi_id")
    val upiId: String? = null,

    // Recurring-bill suggestions marked "Not recurring" ("CUR|merchantkey"), so a
    // restore doesn't ask again. FULL exports only: they name merchants.
    @SerialName("dismissed_recurring_suggestions")
    val dismissedRecurringSuggestions: List<String> = emptyList(),

    // Accounts marked as Tracking-Only, as "bankName_last4" keys.
    @SerialName("tracking_only_accounts")
    val trackingOnlyAccounts: List<String> = emptyList(),

    // Default filter settings
    @SerialName("default_transaction_types")
    val defaultTransactionTypes: List<String> = emptyList(),

    @SerialName("default_period")
    val defaultPeriod: String? = null,

    @SerialName("default_trend_granularity")
    val defaultTrendGranularity: String? = null,

    @SerialName("default_group_by")
    val defaultGroupBy: String? = null,

    @SerialName("default_categories")
    val defaultCategories: List<String> = emptyList(),

    @SerialName("default_accounts")
    val defaultAccounts: List<String> = emptyList(),

    @SerialName("default_tags")
    val defaultTags: List<String> = emptyList(),

    @SerialName("record_transaction_location")
    val recordTransactionLocation: Boolean = false,

    @SerialName("hide_status_bar")
    val hideStatusBar: Boolean = false,

    @SerialName("is_income_hidden_by_default")
    val isIncomeHiddenByDefault: Boolean = true,

    @SerialName("fin_brain_enabled")
    val finBrainEnabled: Boolean = false,

    @SerialName("fin_brain_online_enrichment_enabled")
    val finBrainOnlineEnrichmentEnabled: Boolean = true,

    @SerialName("fin_brain_birthdate_epoch_day")
    val finBrainBirthdateEpochDay: Long? = null,

    @SerialName("fin_brain_city_name")
    val finBrainCityName: String? = null,

    @SerialName("fin_brain_city_country")
    val finBrainCityCountry: String? = null,

    @SerialName("fin_brain_city_tier")
    val finBrainCityTier: Int = 2,

    @SerialName("fin_brain_is_manual_tier")
    val finBrainIsManualTier: Boolean = false,

    @SerialName("fin_brain_city_cost_json")
    val finBrainCityCostJson: String? = null,

    @SerialName("fin_brain_liquid_cash")
    val finBrainLiquidCash: Double? = null,

    @SerialName("fin_brain_active_model")
    val finBrainActiveModel: String = "AUTO_ADAPTIVE",

    @SerialName("fin_brain_housing_categories")
    val finBrainHousingCategories: List<String> = emptyList(),

    @SerialName("fin_brain_debt_emi_categories")
    val finBrainDebtEmiCategories: List<String> = emptyList(),

    @SerialName("fin_brain_alert_critical")
    val finBrainAlertCritical: Boolean = true,

    @SerialName("fin_brain_alert_mid_month")
    val finBrainAlertMidMonth: Boolean = true,

    @SerialName("fin_brain_alert_idle_cash")
    val finBrainAlertIdleCash: Boolean = true,

    @SerialName("fin_brain_alert_positive")
    val finBrainAlertPositive: Boolean = true,

    @SerialName("fin_brain_alert_scorecard")
    val finBrainAlertScorecard: Boolean = true,

    @SerialName("fin_brain_sinking_funds_json")
    val finBrainSinkingFundsJson: String? = null,

    @SerialName("budget_threshold_alert_enabled")
    val budgetThresholdAlertEnabled: Boolean = false,

    @SerialName("budget_threshold_percent")
    val budgetThresholdPercent: Int = 80,

    @SerialName("goal_progress_notification_enabled")
    val goalProgressNotificationEnabled: Boolean = false,

    @SerialName("tags_review_enabled")
    val tagsReviewEnabled: Boolean = false,

    @SerialName("tags_review_period")
    val tagsReviewPeriod: String = "PAST_DAY",

    @SerialName("taught_templates")
    val taughtTemplates: List<TaughtTemplate> = emptyList(),

    @SerialName("weekend_country")
    val weekendCountry: String? = null
)

/**
 * One taught message shape, as stored on the device and in backups. Fields and enums
 * travel by name so older/newer versions decode cleanly.
 */
@Serializable
data class TaughtTemplate(
    @SerialName("version")
    val version: Int = CURRENT_VERSION,

    @SerialName("id")
    val id: String = "",

    @SerialName("sender_key")
    val senderKey: String = "",

    @SerialName("parts")
    val parts: List<TaughtTemplatePart> = emptyList(),

    @SerialName("type")
    val type: String = "",

    @SerialName("currency")
    val currency: String = "",

    @SerialName("bank_name")
    val bankName: String = "",

    @SerialName("amount_format")
    val amountFormat: String? = null,

    @SerialName("fixed_merchant")
    val fixedMerchant: String? = null
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

@Serializable
data class TaughtTemplatePart(
    @SerialName("field")
    val field: String = "",

    @SerialName("text")
    val text: String = ""
)

/**
 * Import result. [skippedRows] counts entity rows that failed to insert and
 * were skipped so a single bad row never aborts the whole restore.
 */
sealed class ImportResult {
    data class Success(
        val importedTransactions: Int,
        val importedCategories: Int,
        val skippedDuplicates: Int,
        val skippedRows: Int = 0,
        val skippedReceipts: Int = 0
    ) : ImportResult()

    data class Error(val message: String) : ImportResult()

    /** Returned when the backup is encrypted and requires a passphrase (or entered passphrase was invalid). */
    data class RequiresPassphrase(val isInvalidAttempt: Boolean = false) : ImportResult()
}

/**
 * Export result.
 */
sealed class ExportResult {
    data class Success(val file: java.io.File, val skippedReceipts: Int = 0) : ExportResult()
    data class Error(val message: String) : ExportResult()
}

/**
 * Import strategy options.
 */
enum class ImportStrategy {
    REPLACE_ALL,    // Replace all existing data
    MERGE,          // Merge with existing data (skip duplicates)
    SELECTIVE       // User selects what to import
}

/**
 * Privacy level for export.
 */
enum class ExportPrivacy {
    FULL,          // Export everything as-is
    MASKED,        // Mask sensitive data like account numbers
    ANONYMOUS      // Remove merchant names and descriptions
}
