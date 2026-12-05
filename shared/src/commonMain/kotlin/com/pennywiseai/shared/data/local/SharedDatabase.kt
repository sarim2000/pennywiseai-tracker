package com.pennywiseai.shared.data.local

import androidx.room3.ConstructedBy
import androidx.room3.Database
import androidx.room3.RoomDatabase
import androidx.room3.RoomDatabaseConstructor
import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.pennywiseai.shared.data.local.dao.SharedAccountBalanceDao
import com.pennywiseai.shared.data.local.dao.SharedBackupDao
import com.pennywiseai.shared.data.local.dao.SharedBillShareDao
import com.pennywiseai.shared.data.local.dao.SharedBudgetDao
import com.pennywiseai.shared.data.local.dao.SharedCardDao
import com.pennywiseai.shared.data.local.dao.SharedCategoryBudgetLimitDao
import com.pennywiseai.shared.data.local.dao.SharedCategoryDao
import com.pennywiseai.shared.data.local.dao.SharedExchangeRateDao
import com.pennywiseai.shared.data.local.dao.SharedGoalDao
import com.pennywiseai.shared.data.local.dao.SharedLedgerDao
import com.pennywiseai.shared.data.local.dao.SharedLoanDao
import com.pennywiseai.shared.data.local.dao.SharedMerchantAliasDao
import com.pennywiseai.shared.data.local.dao.SharedMerchantMappingDao
import com.pennywiseai.shared.data.local.dao.SharedRecurringTemplateDao
import com.pennywiseai.shared.data.local.dao.SharedRuleApplicationDao
import com.pennywiseai.shared.data.local.dao.SharedRuleDao
import com.pennywiseai.shared.data.local.dao.SharedSubscriptionDao
import com.pennywiseai.shared.data.local.dao.SharedTagDao
import com.pennywiseai.shared.data.local.dao.SharedTransactionDao
import com.pennywiseai.shared.data.local.dao.SharedTransactionSplitDao
import com.pennywiseai.shared.data.local.dao.SharedTripDao
import com.pennywiseai.shared.data.local.dao.SharedUnrecognizedSmsDao
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedAccountCaptureAliasEntity
import com.pennywiseai.shared.data.local.entity.SharedBillShareEntity
import com.pennywiseai.shared.data.local.entity.SharedBudgetCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedBudgetEntity
import com.pennywiseai.shared.data.local.entity.SharedCardEntity
import com.pennywiseai.shared.data.local.entity.SharedCardStatementPaymentEntity
import com.pennywiseai.shared.data.local.entity.SharedCategoryBudgetLimitEntity
import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedExchangeRateEntity
import com.pennywiseai.shared.data.local.entity.SharedGoalContributionEntity
import com.pennywiseai.shared.data.local.entity.SharedGoalEntity
import com.pennywiseai.shared.data.local.entity.SharedLoanEntity
import com.pennywiseai.shared.data.local.entity.SharedLoanPaymentEntity
import com.pennywiseai.shared.data.local.entity.SharedMerchantAliasEntity
import com.pennywiseai.shared.data.local.entity.SharedMerchantMappingEntity
import com.pennywiseai.shared.data.local.entity.SharedRecurringTemplateEntity
import com.pennywiseai.shared.data.local.entity.SharedRuleApplicationEntity
import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.local.entity.SharedSubscriptionEntity
import com.pennywiseai.shared.data.local.entity.SharedTagEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionSplitEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionTagEntity
import com.pennywiseai.shared.data.local.entity.SharedTripEntity
import com.pennywiseai.shared.data.local.entity.SharedTripExclusionEntity
import com.pennywiseai.shared.data.local.entity.SharedTripMemberEntity
import com.pennywiseai.shared.data.local.entity.SharedUnrecognizedSmsEntity

@Database(
    entities = [
        SharedTransactionEntity::class,
        SharedCategoryEntity::class,
        SharedSubscriptionEntity::class,
        SharedAccountBalanceEntity::class,
        SharedAccountCaptureAliasEntity::class,
        SharedCardEntity::class,
        SharedCardStatementPaymentEntity::class,
        SharedTransactionSplitEntity::class,
        SharedMerchantMappingEntity::class,
        SharedRecurringTemplateEntity::class,
        SharedRuleEntity::class,
        SharedRuleApplicationEntity::class,
        SharedExchangeRateEntity::class,
        SharedBudgetEntity::class,
        SharedBudgetCategoryEntity::class,
        SharedCategoryBudgetLimitEntity::class,
        SharedUnrecognizedSmsEntity::class,
        SharedGoalEntity::class,
        SharedGoalContributionEntity::class,
        SharedLoanEntity::class,
        SharedLoanPaymentEntity::class,
        SharedBillShareEntity::class,
        SharedMerchantAliasEntity::class,
        SharedTagEntity::class,
        SharedTransactionTagEntity::class,
        SharedTripEntity::class,
        SharedTripExclusionEntity::class,
        SharedTripMemberEntity::class
    ],
    version = 22,
    exportSchema = false
)
@ConstructedBy(SharedDatabaseConstructor::class)
abstract class SharedDatabase : RoomDatabase() {
    abstract fun transactionDao(): SharedTransactionDao
    abstract fun categoryDao(): SharedCategoryDao
    abstract fun subscriptionDao(): SharedSubscriptionDao
    abstract fun accountBalanceDao(): SharedAccountBalanceDao
    abstract fun cardDao(): SharedCardDao
    abstract fun transactionSplitDao(): SharedTransactionSplitDao
    abstract fun merchantMappingDao(): SharedMerchantMappingDao
    abstract fun recurringTemplateDao(): SharedRecurringTemplateDao
    abstract fun ruleDao(): SharedRuleDao
    abstract fun ruleApplicationDao(): SharedRuleApplicationDao
    abstract fun exchangeRateDao(): SharedExchangeRateDao
    abstract fun budgetDao(): SharedBudgetDao
    abstract fun categoryBudgetLimitDao(): SharedCategoryBudgetLimitDao
    abstract fun unrecognizedSmsDao(): SharedUnrecognizedSmsDao
    abstract fun backupDao(): SharedBackupDao
    abstract fun ledgerDao(): SharedLedgerDao
    abstract fun goalDao(): SharedGoalDao
    abstract fun loanDao(): SharedLoanDao
    abstract fun billShareDao(): SharedBillShareDao
    abstract fun merchantAliasDao(): SharedMerchantAliasDao
    abstract fun tagDao(): SharedTagDao
    abstract fun tripDao(): SharedTripDao

    companion object {
        const val DATABASE_NAME: String = "pennywise_shared.db"

        /**
         * 3-decimal currencies move from value × 100 to value × 1000 (MinorUnits): rows already
         * stored were rounded to 2 places, so they are only rescaled (JOD 1.24 → 1.240), never
         * given digits they lost. The list is frozen at v3; a code added to
         * MinorUnits.THREE_DECIMAL_CURRENCIES later needs its own migration.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override suspend fun migrate(connection: SQLiteConnection) {
                val inDinars = "UPPER(currency) IN ('BHD','JOD','KWD','LYD','OMR','TND')"
                // ponytail: rows past ±Long.MAX_VALUE / 10 (over ~9.2e14 JOD, only a misparse makes
                // one) can't take × 10 without wrapping, so they stay as they are and read ÷ 10 after
                // the upgrade. Garbage either way; add recovery only if a real amount ever gets there.
                // BETWEEN, not ABS(): ABS(Long.MIN_VALUE) is an SQLite overflow error.
                val limit = Long.MAX_VALUE / 10
                fun scale(table: String, column: String, rows: String) = connection.execSQL(
                    "UPDATE $table SET $column = $column * 10 WHERE $column BETWEEN -$limit AND $limit AND $rows"
                )
                // Children find their currency through the parent row.
                scale("shared_transaction_splits", "amount_minor", "transaction_id IN (SELECT id FROM shared_transactions WHERE $inDinars)")
                scale("shared_budget_categories", "budget_amount_minor", "budget_id IN (SELECT id FROM shared_budgets WHERE $inDinars)")
                scale("shared_transactions", "amount_minor", inDinars)
                scale("shared_transactions", "balance_after_minor", inDinars)
                scale("shared_account_balances", "balance_minor", inDinars)
                scale("shared_cards", "last_balance_minor", inDinars)
                scale("shared_budgets", "limit_minor", inDinars)
                scale("shared_subscriptions", "amount_minor", inDinars)
                // shared_category_budget_limits has no currency column, so it can't be told apart; left as is.
            }
        }

        /**
         * Accounts opened in the app from now on store their opening balance and follow their
         * transactions. Rows already stored stay null: a balance as given, never re-derived.
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE shared_account_balances ADD COLUMN opening_balance_minor INTEGER")
            }
        }

        /**
         * A row can be a refund (lowers spending instead of counting as income) or left out of
         * the figures. Every row stored before is neither, as it was counted until now.
         */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE shared_transactions ADD COLUMN is_refund INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE shared_transactions ADD COLUMN excluded_from_analytics INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * A transfer between the user's own accounts can be saved as two linked legs, each moving
         * its own account. Every row stored before is in no pair: a lone TRANSFER keeps moving no
         * balance, as until now.
         */
        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE shared_transactions ADD COLUMN transfer_pair_id TEXT")
                connection.execSQL("ALTER TABLE shared_transactions ADD COLUMN is_transfer_in INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * Savings goals and what was put toward them: two new tables, nothing else changes. The DDL
         * is Room's own for [SharedGoalEntity] and [SharedGoalContributionEntity], so the opened
         * schema matches what Room expects.
         */
        val MIGRATION_6_7: Migration = object : Migration(6, 7) {
            override suspend fun migrate(connection: SQLiteConnection) {
                GOAL_TABLES.forEach { connection.execSQL(it) }
            }
        }

        /**
         * Money lent or borrowed and what was paid back: two new tables, nothing else changes. The
         * DDL is Room's own for [SharedLoanEntity] and [SharedLoanPaymentEntity], so the opened
         * schema matches what Room expects.
         */
        val MIGRATION_7_8: Migration = object : Migration(7, 8) {
            override suspend fun migrate(connection: SQLiteConnection) {
                LOAN_TABLES.forEach { connection.execSQL(it) }
            }
        }

        /**
         * Tags and the transactions that carry them: two new tables, nothing else changes. The DDL
         * is Room's own for [SharedTagEntity] and [SharedTransactionTagEntity], so the opened
         * schema matches what Room expects.
         */
        val MIGRATION_8_9: Migration = object : Migration(8, 9) {
            override suspend fun migrate(connection: SQLiteConnection) {
                TAG_TABLES.forEach { connection.execSQL(it) }
            }
        }

        /**
         * Trips and the transactions in them: two new tables, nothing else changes. Which trip a
         * row is in lives beside it, not on it, so no edit of the row can drop it. The DDL is
         * Room's own for [SharedTripEntity] and [SharedTripMemberEntity].
         */
        val MIGRATION_9_10: Migration = object : Migration(9, 10) {
            override suspend fun migrate(connection: SQLiteConnection) {
                TRIP_TABLES.forEach { connection.execSQL(it) }
            }
        }

        /**
         * A row can be a reimbursable expense: waiting to be paid back, or paid back. One nullable
         * column, so every row stored before is not one, and counts as it did.
         */
        val MIGRATION_10_11: Migration = object : Migration(10, 11) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE shared_transactions ADD COLUMN reimbursement_status TEXT")
            }
        }

        val MIGRATION_11_12: Migration = object : Migration(11, 12) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `shared_recurring_templates` (" +
                        "`uid` TEXT NOT NULL PRIMARY KEY, `merchant_name` TEXT NOT NULL, `amount_minor` INTEGER NOT NULL, " +
                        "`currency` TEXT NOT NULL, `category` TEXT NOT NULL, `transaction_type` TEXT NOT NULL, " +
                        "`cadence` TEXT NOT NULL, `day_of_month` INTEGER NOT NULL, `next_due_date` TEXT NOT NULL, " +
                        "`bank_name` TEXT, `account_last4` TEXT, `note` TEXT, `is_active` INTEGER NOT NULL, " +
                        "`updated_at_epoch_millis` INTEGER NOT NULL)"
                )
                connection.execSQL("ALTER TABLE shared_budgets ADD COLUMN repeat_anchor INTEGER DEFAULT NULL")
                connection.execSQL("ALTER TABLE shared_budgets ADD COLUMN rollover_since_epoch_millis INTEGER DEFAULT NULL")
                connection.execSQL("ALTER TABLE shared_budgets ADD COLUMN weekend_region TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_12_13: Migration = object : Migration(12, 13) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "ALTER TABLE shared_goal_contributions ADD COLUMN transaction_id INTEGER DEFAULT NULL " +
                        "REFERENCES shared_transactions(id) ON DELETE SET NULL"
                )
                connection.execSQL(
                    "ALTER TABLE shared_loan_payments ADD COLUMN transaction_id INTEGER DEFAULT NULL " +
                        "REFERENCES shared_transactions(id) ON DELETE SET NULL"
                )
                connection.execSQL("CREATE INDEX index_shared_goal_contributions_transaction_id ON shared_goal_contributions(transaction_id)")
                connection.execSQL("CREATE INDEX index_shared_loan_payments_transaction_id ON shared_loan_payments(transaction_id)")
                connection.execSQL(MERCHANT_ALIAS_TABLE_SQL)
            }
        }

        val MIGRATION_13_14: Migration = object : Migration(13, 14) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "ALTER TABLE shared_categories ADD COLUMN parent_id INTEGER DEFAULT NULL " +
                        "REFERENCES shared_categories(id) ON DELETE SET NULL"
                )
                connection.execSQL("CREATE INDEX index_shared_categories_parent_id ON shared_categories(parent_id)")
                TRIP_AUTOMATION_SCHEMA.forEach { connection.execSQL(it) }
            }
        }

        val MIGRATION_14_15: Migration = object : Migration(14, 15) {
            override suspend fun migrate(connection: SQLiteConnection) {
                BILL_SHARE_SCHEMA.forEach { connection.execSQL(it) }
                CARD_STATEMENT_SCHEMA.forEach { connection.execSQL(it) }
            }
        }

        val MIGRATION_15_16: Migration = object : Migration(15, 16) {
            override suspend fun migrate(connection: SQLiteConnection) {
                ACCOUNT_CAPTURE_ALIAS_SCHEMA.forEach { connection.execSQL(it) }
                SUBSCRIPTION_AUTOMATION_SCHEMA.forEach { connection.execSQL(it) }
            }
        }

        val MIGRATION_16_17: Migration = object : Migration(16, 17) {
            override suspend fun migrate(connection: SQLiteConnection) {
                REPORTED_CARD_CREDIT_SCHEMA.forEach { connection.execSQL(it) }
            }
        }

        val MIGRATION_17_18: Migration = object : Migration(17, 18) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE shared_subscriptions ADD COLUMN direction TEXT NOT NULL DEFAULT 'EXPENSE'")
            }
        }

        val MIGRATION_18_19: Migration = object : Migration(18, 19) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE shared_account_balances ADD COLUMN low_balance_threshold_minor INTEGER DEFAULT NULL")
            }
        }

        val MIGRATION_19_20: Migration = object : Migration(19, 20) {
            override suspend fun migrate(connection: SQLiteConnection) {
                CARD_STATEMENT_PAYMENT_SCHEMA.forEach { connection.execSQL(it) }
            }
        }

        val MIGRATION_20_21: Migration = object : Migration(20, 21) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE shared_budget_categories ADD COLUMN match_type TEXT NOT NULL DEFAULT ''")
                connection.execSQL("DROP INDEX IF EXISTS index_shared_budget_categories_budget_id_category_name")
                connection.execSQL(
                    "CREATE UNIQUE INDEX index_shared_budget_categories_budget_id_category_name_match_type " +
                        "ON shared_budget_categories(budget_id, category_name, match_type)"
                )
            }
        }

        val MIGRATION_21_22: Migration = object : Migration(21, 22) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE shared_transactions ADD COLUMN rule_local_timestamp TEXT DEFAULT NULL")
            }
        }

        internal val TRIP_TABLES = listOf(
            "CREATE TABLE IF NOT EXISTS `shared_transaction_groups` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `uid` TEXT NOT NULL, " +
                "`name` TEXT NOT NULL, `note` TEXT, `start_epoch_millis` INTEGER, `end_epoch_millis` INTEGER, " +
                "`created_at_epoch_millis` INTEGER NOT NULL, `updated_at_epoch_millis` INTEGER NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_shared_transaction_groups_uid` ON `shared_transaction_groups` (`uid`)",
            "CREATE TABLE IF NOT EXISTS `shared_transaction_group_members` (`transaction_id` INTEGER NOT NULL, `group_id` INTEGER NOT NULL, " +
                "PRIMARY KEY(`transaction_id`), " +
                "FOREIGN KEY(`transaction_id`) REFERENCES `shared_transactions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                "FOREIGN KEY(`group_id`) REFERENCES `shared_transaction_groups`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `index_shared_transaction_group_members_group_id` ON `shared_transaction_group_members` (`group_id`)"
        )

        internal val TAG_TABLES = listOf(
            "CREATE TABLE IF NOT EXISTS `shared_tags` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, " +
                "`name_key` TEXT NOT NULL, `created_at_epoch_millis` INTEGER NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_shared_tags_name_key` ON `shared_tags` (`name_key`)",
            "CREATE TABLE IF NOT EXISTS `shared_transaction_tags` (`transaction_id` INTEGER NOT NULL, `tag_id` INTEGER NOT NULL, " +
                "PRIMARY KEY(`transaction_id`, `tag_id`), " +
                "FOREIGN KEY(`transaction_id`) REFERENCES `shared_transactions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                "FOREIGN KEY(`tag_id`) REFERENCES `shared_tags`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `index_shared_transaction_tags_tag_id` ON `shared_transaction_tags` (`tag_id`)"
        )

        internal val LOAN_TABLES = listOf(
            "CREATE TABLE IF NOT EXISTS `shared_loans` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `uid` TEXT NOT NULL, " +
                "`person_name` TEXT NOT NULL, `direction` TEXT NOT NULL, `amount_minor` INTEGER NOT NULL, `currency` TEXT NOT NULL, " +
                "`note` TEXT, `occurred_at_epoch_millis` INTEGER NOT NULL, `created_at_epoch_millis` INTEGER NOT NULL, " +
                "`updated_at_epoch_millis` INTEGER NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_shared_loans_uid` ON `shared_loans` (`uid`)",
            "CREATE TABLE IF NOT EXISTS `shared_loan_payments` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `uid` TEXT NOT NULL, " +
                "`loan_id` INTEGER NOT NULL, `amount_minor` INTEGER NOT NULL, `occurred_at_epoch_millis` INTEGER NOT NULL, `note` TEXT, " +
                "`created_at_epoch_millis` INTEGER NOT NULL, " +
                "FOREIGN KEY(`loan_id`) REFERENCES `shared_loans`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `index_shared_loan_payments_loan_id` ON `shared_loan_payments` (`loan_id`)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_shared_loan_payments_uid` ON `shared_loan_payments` (`uid`)"
        )

        internal val GOAL_TABLES = listOf(
            "CREATE TABLE IF NOT EXISTS `shared_goals` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `uid` TEXT NOT NULL, " +
                "`name` TEXT NOT NULL, `target_minor` INTEGER NOT NULL, `currency` TEXT NOT NULL, `already_saved_minor` INTEGER NOT NULL, " +
                "`due_epoch_millis` INTEGER, `is_archived` INTEGER NOT NULL, `created_at_epoch_millis` INTEGER NOT NULL, " +
                "`updated_at_epoch_millis` INTEGER NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_shared_goals_uid` ON `shared_goals` (`uid`)",
            "CREATE TABLE IF NOT EXISTS `shared_goal_contributions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `uid` TEXT NOT NULL, " +
                "`goal_id` INTEGER NOT NULL, `amount_minor` INTEGER NOT NULL, `occurred_at_epoch_millis` INTEGER NOT NULL, `note` TEXT, " +
                "`created_at_epoch_millis` INTEGER NOT NULL, " +
                "FOREIGN KEY(`goal_id`) REFERENCES `shared_goals`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `index_shared_goal_contributions_goal_id` ON `shared_goal_contributions` (`goal_id`)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_shared_goal_contributions_uid` ON `shared_goal_contributions` (`uid`)"
        )
    }
}

@Suppress("KotlinNoActualForExpect")
expect object SharedDatabaseConstructor : RoomDatabaseConstructor<SharedDatabase> {
    override fun initialize(): SharedDatabase
}
