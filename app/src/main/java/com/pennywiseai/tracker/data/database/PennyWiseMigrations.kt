@file:Suppress("PARAMETER_NAME_CHANGED_ON_OVERRIDE") // migrations keep Room 2's `db` name so their bodies stay unchanged

package com.pennywiseai.tracker.data.database

import androidx.room3.DeleteColumn
import androidx.room3.DeleteTable
import androidx.room3.migration.AutoMigrationSpec
import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.pennywiseai.shared.data.bootstrap.DefaultCategoryData
import com.pennywiseai.tracker.data.database.converter.Converters
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.domain.model.rule.ActionType
import com.pennywiseai.tracker.domain.model.rule.RuleAction
import com.pennywiseai.tracker.domain.model.rule.RuleCondition
import com.pennywiseai.tracker.domain.model.rule.TransactionField
import com.pennywiseai.tracker.utils.findUnlinkedTransferPairs
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.util.UUID

/**
 * Manual Room migrations and [AutoMigrationSpec] classes for [PennyWiseDatabase].
 * The schema definition (`SCHEMA_VERSION`, `@Database`, DAOs, singleton) lives in
 * [PennyWiseDatabase].
 */
object PennyWiseMigrations {
    /**
     * Manual migration from version 1 to 2.
     * Example of how to write manual migrations when auto-migration isn't sufficient.
     */
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override suspend fun migrate(db: SQLiteConnection) {
            // Example: Add a new column
            // db.execSQL("ALTER TABLE transactions ADD COLUMN tags TEXT")
        }
    }

    /**
     * Manual migration from version 13 to 14.
     * Adds is_deleted column and unique constraint, handling existing duplicates.
     */
    val MIGRATION_13_14 = object : Migration(13, 14) {
        override suspend fun migrate(db: SQLiteConnection) {
            val hasSenderColumn = db.hasColumn("transactions", "sms_sender")
            if (!hasSenderColumn) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN sms_sender TEXT")
            }

            val hasIsDeletedColumn = db.hasColumn("unrecognized_sms", "is_deleted")
            if (!hasIsDeletedColumn) {
                db.execSQL("ALTER TABLE unrecognized_sms ADD COLUMN is_deleted INTEGER NOT NULL DEFAULT 0")
                db.execSQL("""
                    CREATE TABLE unrecognized_sms_new (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        sender TEXT NOT NULL,
                        sms_body TEXT NOT NULL,
                        received_at TEXT NOT NULL,
                        reported INTEGER NOT NULL,
                        is_deleted INTEGER NOT NULL DEFAULT 0,
                        created_at TEXT NOT NULL
                    )
                """)
                db.execSQL("""
                    INSERT INTO unrecognized_sms_new (id, sender, sms_body, received_at, reported, is_deleted, created_at)
                    SELECT id, sender, sms_body, received_at, reported, is_deleted, created_at
                    FROM unrecognized_sms
                    WHERE id IN (
                        SELECT MAX(id)
                        FROM unrecognized_sms
                        GROUP BY sender, sms_body
                    )
                """)
                db.execSQL("DROP TABLE unrecognized_sms")
                db.execSQL("ALTER TABLE unrecognized_sms_new RENAME TO unrecognized_sms")
                db.execSQL("CREATE UNIQUE INDEX index_unrecognized_sms_sender_sms_body ON unrecognized_sms (sender, sms_body)")
            }
        }
    }

    /**
     * Manual migration from version 12 to 14.
     * Handles direct upgrade from 12 to 14, combining migrations 12->13 and 13->14.
     */
    val MIGRATION_12_14 = object : Migration(12, 14) {
        override suspend fun migrate(db: SQLiteConnection) {
            MIGRATION_13_14.migrate(db)
        }
    }

    /**
     * Manual migration from version 14 to 15.
     * Adds sms_body column to subscriptions table.
     */
    val MIGRATION_14_15 = object : Migration(14, 15) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("ALTER TABLE subscriptions ADD COLUMN sms_body TEXT")
        }
    }

    /**
     * Manual migration from version 20 to 21.
     * Makes next_payment_date nullable in subscriptions table.
     */
    val MIGRATION_20_21 = object : Migration(20, 21) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("""
                CREATE TABLE subscriptions_new (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    merchant_name TEXT NOT NULL,
                    amount TEXT NOT NULL,
                    next_payment_date TEXT,
                    state TEXT NOT NULL,
                    bank_name TEXT,
                    umn TEXT,
                    category TEXT,
                    sms_body TEXT,
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL
                )
            """)
            db.execSQL("""
                INSERT INTO subscriptions_new (id, merchant_name, amount, next_payment_date, state, bank_name, umn, category, sms_body, created_at, updated_at)
                SELECT id, merchant_name, amount, next_payment_date, state, bank_name, umn, category, sms_body, created_at, updated_at
                FROM subscriptions
            """)
            db.execSQL("DROP TABLE subscriptions")
            db.execSQL("ALTER TABLE subscriptions_new RENAME TO subscriptions")
        }
    }

    /**
     * Manual migration from version 21 to 22.
     * Adds transaction_rules and rule_applications tables for the rule engine.
     */
    val MIGRATION_21_22 = object : Migration(21, 22) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("""
                CREATE TABLE IF NOT EXISTS transaction_rules (
                    id TEXT PRIMARY KEY NOT NULL,
                    name TEXT NOT NULL,
                    description TEXT,
                    priority INTEGER NOT NULL,
                    conditions TEXT NOT NULL,
                    actions TEXT NOT NULL,
                    is_active INTEGER NOT NULL,
                    is_system_template INTEGER NOT NULL,
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL
                )
            """)
            db.execSQL("CREATE INDEX IF NOT EXISTS index_transaction_rules_priority_is_active ON transaction_rules (priority, is_active)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_transaction_rules_name ON transaction_rules (name)")

            db.execSQL("""
                CREATE TABLE rule_applications (
                    id TEXT PRIMARY KEY NOT NULL,
                    rule_id TEXT NOT NULL,
                    rule_name TEXT NOT NULL,
                    transaction_id TEXT NOT NULL,
                    fields_modified TEXT NOT NULL,
                    applied_at TEXT NOT NULL,
                    FOREIGN KEY(rule_id) REFERENCES transaction_rules(id) ON DELETE CASCADE,
                    FOREIGN KEY(transaction_id) REFERENCES transactions(id) ON DELETE CASCADE
                )
            """)
            db.execSQL("CREATE INDEX IF NOT EXISTS index_rule_applications_rule_id ON rule_applications (rule_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_rule_applications_transaction_id ON rule_applications (transaction_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_rule_applications_applied_at ON rule_applications (applied_at)")
        }
    }

    /**
     * Manual migration from version 22 to 23.
     * Adds transaction_rules and rule_applications tables for the rule engine.
     */
    val MIGRATION_22_23 = object : Migration(22, 23) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("DROP TABLE IF EXISTS transaction_rules")
            db.execSQL("DROP TABLE IF EXISTS rule_applications")

            db.execSQL("""
                CREATE TABLE transaction_rules (
                    id TEXT PRIMARY KEY NOT NULL,
                    name TEXT NOT NULL,
                    description TEXT,
                    priority INTEGER NOT NULL,
                    conditions TEXT NOT NULL,
                    actions TEXT NOT NULL,
                    is_active INTEGER NOT NULL,
                    is_system_template INTEGER NOT NULL,
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL
                )
            """)
            db.execSQL("CREATE INDEX IF NOT EXISTS index_transaction_rules_priority_is_active ON transaction_rules (priority, is_active)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_transaction_rules_name ON transaction_rules (name)")

            db.execSQL("""
                CREATE TABLE rule_applications (
                    id TEXT PRIMARY KEY NOT NULL,
                    rule_id TEXT NOT NULL,
                    rule_name TEXT NOT NULL,
                    transaction_id TEXT NOT NULL,
                    fields_modified TEXT NOT NULL,
                    applied_at TEXT NOT NULL,
                    FOREIGN KEY(rule_id) REFERENCES transaction_rules(id) ON DELETE CASCADE,
                    FOREIGN KEY(transaction_id) REFERENCES transactions(id) ON DELETE CASCADE
                )
            """)
            db.execSQL("CREATE INDEX IF NOT EXISTS index_rule_applications_rule_id ON rule_applications (rule_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_rule_applications_transaction_id ON rule_applications (transaction_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_rule_applications_applied_at ON rule_applications (applied_at)")
        }
    }

    val MIGRATION_44_45 = object : Migration(44, 45) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("ALTER TABLE `account_balances` ADD COLUMN `profile_id` INTEGER NOT NULL DEFAULT 1")
        }
    }

    val MIGRATION_45_46 = object : Migration(45, 46) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("ALTER TABLE `transactions` ADD COLUMN `profile_id` INTEGER DEFAULT NULL")
        }
    }

    val MIGRATION_46_47 = object : Migration(46, 47) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("ALTER TABLE `transactions` ADD COLUMN `loan_contribution` TEXT DEFAULT NULL")
        }
    }

    /** Income autopay + cycle persistence (#371). */
    val MIGRATION_47_48 = object : Migration(47, 48) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("ALTER TABLE `subscriptions` ADD COLUMN `direction` TEXT NOT NULL DEFAULT 'EXPENSE'")
            db.execSQL("ALTER TABLE `subscriptions` ADD COLUMN `billing_cycle` TEXT NOT NULL DEFAULT 'Monthly'")
        }
    }

    /** Adds `last_paid_at` to subscriptions (#412 follow-up). */
    val MIGRATION_48_49 = object : Migration(48, 49) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("ALTER TABLE `subscriptions` ADD COLUMN `last_paid_at` TEXT DEFAULT NULL")
        }
    }

    /** Adds friendly display `alias` to account_balances. */
    val MIGRATION_49_50 = object : Migration(49, 50) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("ALTER TABLE `account_balances` ADD COLUMN `alias` TEXT DEFAULT NULL")
        }
    }

    val MIGRATION_50_51 = object : Migration(50, 51) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("ALTER TABLE `transactions` ADD COLUMN `excluded_from_analytics` INTEGER NOT NULL DEFAULT 0")
        }
    }

    val MIGRATION_51_52 = object : Migration(51, 52) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("ALTER TABLE `budget_categories` ADD COLUMN `match_type` TEXT DEFAULT NULL")
            db.execSQL("ALTER TABLE `budget_category_month_snapshots` ADD COLUMN `match_type` TEXT DEFAULT NULL")
            db.execSQL("UPDATE `budget_categories` SET `match_type` = 'INVESTMENT' WHERE `category_name` = 'Investments'")
            db.execSQL("UPDATE `budget_category_month_snapshots` SET `match_type` = 'INVESTMENT' WHERE `category_name` = 'Investments'")
        }
    }

    /** Per-account low-balance alert threshold (#509). */
    val MIGRATION_52_53 = object : Migration(52, 53) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("ALTER TABLE `account_balances` ADD COLUMN `lowBalanceThreshold` TEXT DEFAULT NULL")
        }
    }

    /** Per-budget cadence anchors (`weekday_anchor`, `month_anchor`). */
    val MIGRATION_53_54 = object : Migration(53, 54) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("ALTER TABLE `budgets` ADD COLUMN `weekday_anchor` INTEGER DEFAULT NULL")
            db.execSQL("ALTER TABLE `budgets` ADD COLUMN `month_anchor` INTEGER DEFAULT NULL")
        }
    }

    /** Clear per-month budget snapshot tables (tables kept for backup JSON compatibility). */
    val MIGRATION_54_55 = object : Migration(54, 55) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("DELETE FROM `budget_category_month_snapshots`")
            db.execSQL("DELETE FROM `budget_month_snapshots`")
        }
    }

    val MIGRATION_57_58 = object : Migration(57, 58) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("CREATE TABLE IF NOT EXISTS `tags` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `created_at` TEXT NOT NULL)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_tags_name` ON `tags` (`name`)")

            db.execSQL("CREATE TABLE IF NOT EXISTS `transaction_tag_cross_ref` (`transaction_id` INTEGER NOT NULL, `tag_id` INTEGER NOT NULL, PRIMARY KEY(`transaction_id`, `tag_id`), FOREIGN KEY(`transaction_id`) REFERENCES `transactions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`tag_id`) REFERENCES `tags`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_transaction_tag_cross_ref_transaction_id` ON `transaction_tag_cross_ref` (`transaction_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_transaction_tag_cross_ref_tag_id` ON `transaction_tag_cross_ref` (`tag_id`)")
        }
    }

    /** Adds `recurring_transactions` table (#706). */
    val MIGRATION_58_59 = object : Migration(58, 59) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `recurring_transactions` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`uid` TEXT NOT NULL DEFAULT '', " +
                    "`merchant_name` TEXT NOT NULL, " +
                    "`amount` TEXT NOT NULL, " +
                    "`currency` TEXT NOT NULL DEFAULT 'INR', " +
                    "`category` TEXT NOT NULL DEFAULT 'Others', " +
                    "`transaction_type` TEXT NOT NULL DEFAULT 'EXPENSE', " +
                    "`frequency` TEXT NOT NULL DEFAULT 'MONTHLY', " +
                    "`day_of_month` INTEGER, " +
                    "`day_of_week` INTEGER, " +
                    "`next_due_date` TEXT NOT NULL, " +
                    "`is_active` INTEGER NOT NULL DEFAULT 1, " +
                    "`account_last4` TEXT, " +
                    "`bank_name` TEXT, " +
                    "`note` TEXT, " +
                    "`profile_id` INTEGER NOT NULL DEFAULT 1, " +
                    "`created_at` TEXT NOT NULL, " +
                    "`updated_at` TEXT NOT NULL)"
            )
        }
    }

    val MIGRATION_38_39 = object : Migration(38, 39) {
        override suspend fun migrate(db: SQLiteConnection) {
            if (!db.hasColumn("transactions", "receipt_path")) {
                db.execSQL("ALTER TABLE `transactions` ADD COLUMN `receipt_path` TEXT DEFAULT NULL")
            }
            if (!db.hasColumn("account_balances", "statement_day")) {
                db.execSQL("ALTER TABLE `account_balances` ADD COLUMN `statement_day` INTEGER DEFAULT NULL")
            }
        }
    }

    // #736 — hide unused (esp. default) categories from the pickers.
    val MIGRATION_59_60 = object : Migration(59, 60) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("ALTER TABLE `categories` ADD COLUMN `is_hidden` INTEGER NOT NULL DEFAULT 0")
        }
    }

    // #760: optional emoji per category.
    val MIGRATION_60_61 = object : Migration(60, 61) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("ALTER TABLE `categories` ADD COLUMN `icon` TEXT")
        }
    }

    // #374: sub-categories — nullable parent pointer.
    val MIGRATION_61_62 = object : Migration(61, 62) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("ALTER TABLE `categories` ADD COLUMN `parent_id` INTEGER")
        }
    }

    val MIGRATION_62_63 = object : Migration(62, 63) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("CREATE TABLE IF NOT EXISTS `webhook_profiles` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `url` TEXT NOT NULL, `enabled` INTEGER NOT NULL DEFAULT 1, `range_preset` TEXT NOT NULL, `custom_start` TEXT, `custom_end` TEXT, `data_types` TEXT NOT NULL DEFAULT 'SUMMARY,TRANSACTIONS,BUDGETS,ACCOUNTS,SUBSCRIPTIONS', `headers_json` TEXT NOT NULL DEFAULT '[]', `currency` TEXT NOT NULL DEFAULT 'INR', `last_error` TEXT, `consecutive_failures` INTEGER NOT NULL DEFAULT 0, `last_synced_at` TEXT, `created_at` TEXT NOT NULL, `updated_at` TEXT NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `webhook_logs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profile_id` TEXT NOT NULL, `profile_name` TEXT NOT NULL, `sync_reason` TEXT NOT NULL, `status` TEXT NOT NULL, `message` TEXT NOT NULL, `http_status` INTEGER, `batch_count` INTEGER NOT NULL DEFAULT 0, `created_at` TEXT NOT NULL, FOREIGN KEY(`profile_id`) REFERENCES `webhook_profiles`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_webhook_logs_profile_id` ON `webhook_logs` (`profile_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_webhook_logs_created_at` ON `webhook_logs` (`created_at`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `webhook_cursors` (`profile_id` TEXT NOT NULL, `data_type` TEXT NOT NULL, `last_success_at` TEXT, `last_range_end` TEXT, `updated_at` TEXT NOT NULL, PRIMARY KEY(`profile_id`, `data_type`), FOREIGN KEY(`profile_id`) REFERENCES `webhook_profiles`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_webhook_cursors_profile_id` ON `webhook_cursors` (`profile_id`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `webhook_delivered_transactions` (`profile_id` TEXT NOT NULL, `transaction_id` INTEGER NOT NULL, PRIMARY KEY(`profile_id`, `transaction_id`), FOREIGN KEY(`profile_id`) REFERENCES `webhook_profiles`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_webhook_delivered_transactions_profile_id` ON `webhook_delivered_transactions` (`profile_id`)")
        }
    }

    val MIGRATION_63_64 = object : Migration(63, 64) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("ALTER TABLE transactions ADD COLUMN from_bank_name TEXT DEFAULT NULL")
            db.execSQL("ALTER TABLE transactions ADD COLUMN to_bank_name TEXT DEFAULT NULL")
            // No HAVING without GROUP BY: SQLite only allows that from 3.39 (Android 14).
            for (leg in listOf("from", "to")) {
                db.execSQL("""
                    UPDATE transactions SET ${leg}_bank_name = CASE
                        WHEN account_number = ${leg}_account AND from_account IS NOT to_account THEN bank_name
                        ELSE (SELECT CASE WHEN COUNT(DISTINCT bank_name) = 1 THEN MIN(bank_name) END
                              FROM account_balances b
                              WHERE b.account_last4 = transactions.${leg}_account
                                AND b.currency = transactions.currency)
                    END
                    WHERE transaction_type = 'TRANSFER' AND ${leg}_account IS NOT NULL
                """.trimIndent())
            }
        }
    }

    /** Built-in categories remember their original name so they can be renamed (#823). */
    val MIGRATION_64_65 = object : Migration(64, 65) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("ALTER TABLE categories ADD COLUMN system_name TEXT DEFAULT NULL")
            db.execSQL("UPDATE categories SET system_name = name WHERE is_system = 1")
        }
    }

    /** Links the transfer pairs marked before this column existed. */
    val MIGRATION_67_68 = object : Migration(67, 68) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("ALTER TABLE transactions ADD COLUMN transfer_pair_id TEXT DEFAULT NULL")
            val converters = Converters()
            val rows = db.prepare("""
                SELECT id, amount, currency, date_time, updated_at, bank_name, account_number,
                       from_account, to_account, from_bank_name, to_bank_name, is_deleted
                FROM transactions
                WHERE transaction_type = 'TRANSFER' AND (from_account IS NOT NULL OR to_account IS NOT NULL)
            """.trimIndent()).use { stmt ->
                fun text(column: Int) = if (stmt.isNull(column)) null else stmt.getText(column)
                buildList {
                    while (stmt.step()) {
                        val row = runCatching {
                            TransactionEntity(
                                id = stmt.getLong(0),
                                amount = BigDecimal(stmt.getText(1)),
                                merchantName = "",
                                category = "",
                                transactionType = TransactionType.TRANSFER,
                                currency = stmt.getText(2),
                                dateTime = converters.toLocalDateTime(stmt.getText(3))!!,
                                updatedAt = converters.toLocalDateTime(stmt.getText(4))!!,
                                transactionHash = "",
                                bankName = text(5),
                                accountNumber = text(6),
                                fromAccount = text(7),
                                toAccount = text(8),
                                fromBankName = text(9),
                                toBankName = text(10),
                                isDeleted = stmt.getLong(11) != 0L
                            )
                        }
                        row.getOrNull()?.let(::add)
                    }
                }
            }
            findUnlinkedTransferPairs(rows).forEach { (source, destination) ->
                db.execSQL(
                    "UPDATE transactions SET transfer_pair_id = ? WHERE id IN (?, ?)",
                    arrayOf(UUID.randomUUID().toString(), source, destination)
                )
            }
        }
    }

    /**
     * Fork v71->72: Adds default_tag to categories, populates it from built-in seeds,
     * ensures NEEDS and WANTS exist in tags, prunes duplicate WANTS,
     * and backfills EXPENSE/CREDIT transactions lacking NEEDS/WANTS.
     */
    val MIGRATION_71_72 = object : Migration(71, 72) {
        override suspend fun migrate(db: SQLiteConnection) {
            db.execSQL("ALTER TABLE categories ADD COLUMN default_tag TEXT DEFAULT NULL")
            db.execSQL("""
                UPDATE categories SET default_tag = CASE
                    WHEN name IN ('Groceries', 'Bills & Utilities', 'Healthcare', 'Insurance', 'Transportation', 'Mobile', 'Education', 'Banking') THEN 'NEEDS'
                    WHEN is_income = 0 AND is_investment = 0 THEN 'WANTS'
                    ELSE NULL
                END
            """.trimIndent())
            db.execSQL("INSERT OR IGNORE INTO tags (name, created_at) VALUES ('NEEDS', datetime('now'))")
            db.execSQL("INSERT OR IGNORE INTO tags (name, created_at) VALUES ('WANTS', datetime('now'))")

            db.execSQL("""
                DELETE FROM transaction_tag_cross_ref
                WHERE tag_id = (SELECT id FROM tags WHERE name = 'WANTS' COLLATE NOCASE LIMIT 1)
                  AND transaction_id IN (
                      SELECT transaction_id FROM transaction_tag_cross_ref
                      WHERE tag_id = (SELECT id FROM tags WHERE name = 'NEEDS' COLLATE NOCASE LIMIT 1)
                  )
            """.trimIndent())

            db.execSQL("""
                INSERT OR IGNORE INTO transaction_tag_cross_ref (transaction_id, tag_id)
                SELECT t.id,
                       COALESCE(
                           (SELECT tg.id FROM tags tg WHERE tg.name = c.default_tag COLLATE NOCASE LIMIT 1),
                           (SELECT tg.id FROM tags tg WHERE tg.name = 'WANTS' COLLATE NOCASE LIMIT 1)
                       )
                FROM transactions t
                LEFT JOIN categories c ON t.category = c.name
                WHERE t.transaction_type IN ('EXPENSE', 'CREDIT')
                  AND t.id NOT IN (
                      SELECT cr.transaction_id
                      FROM transaction_tag_cross_ref cr
                      JOIN tags tg ON cr.tag_id = tg.id
                      WHERE tg.name IN ('NEEDS', 'WANTS') COLLATE NOCASE
                  )
            """.trimIndent())
        }
    }

    /** Fork v72->73: Adds is_tag_reviewed to transactions, defaulting historical rows to 1. */
    val MIGRATION_72_73 = object : Migration(72, 73) {
        override suspend fun migrate(db: SQLiteConnection) {
            if (!db.hasColumn("transactions", "is_tag_reviewed")) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN is_tag_reviewed INTEGER NOT NULL DEFAULT 1")
            }
        }
    }

    /**
     * Fork v73->74: Removes Banking, Fitness, and Transportation expense categories and
     * reassigns references to Others, Personal Care, and Travel.
     */
    val MIGRATION_73_74 = object : Migration(73, 74) {
        override suspend fun migrate(db: SQLiteConnection) {
            val remaps = listOf(
                "Transportation" to "Travel",
                "Fitness" to "Personal Care",
                "Banking" to "Others",
            )
            val ruleJson = Json { ignoreUnknownKeys = true }

            fun resolveTargetName(defaultTarget: String): String {
                db.prepare("SELECT name FROM categories WHERE system_name = ? LIMIT 1").use { stmt ->
                    stmt.bindText(1, defaultTarget)
                    if (stmt.step()) return stmt.getText(0)
                }
                return defaultTarget
            }

            for ((oldName, defaultTarget) in remaps) {
                val newName = resolveTargetName(defaultTarget)
                if (newName == oldName) continue

                db.execSQL("UPDATE transactions SET category = ? WHERE category = ?", arrayOf(newName, oldName))
                db.execSQL("UPDATE transactions SET budget_category = ? WHERE budget_category = ?", arrayOf(newName, oldName))
                db.execSQL("UPDATE transaction_splits SET category = ? WHERE category = ?", arrayOf(newName, oldName))

                data class BudgetCatRow(val id: Long, val budgetId: Long, val name: String, val amount: BigDecimal)
                val budgetRows = mutableListOf<BudgetCatRow>()
                db.prepare(
                    "SELECT id, budget_id, category_name, budget_amount FROM budget_categories WHERE match_type IS NULL AND category_name IN (?, ?)"
                ).use { stmt ->
                    stmt.bindText(1, oldName)
                    stmt.bindText(2, newName)
                    while (stmt.step()) {
                        val amt = runCatching { BigDecimal(stmt.getText(3)) }.getOrDefault(BigDecimal.ZERO)
                        budgetRows += BudgetCatRow(stmt.getLong(0), stmt.getLong(1), stmt.getText(2), amt)
                    }
                }
                for ((_, group) in budgetRows.groupBy { it.budgetId }) {
                    val oldRow = group.firstOrNull { it.name == oldName } ?: continue
                    val targetRow = group.firstOrNull { it.name == newName }
                    if (targetRow != null) {
                        val merged = targetRow.amount.add(oldRow.amount).toPlainString()
                        db.execSQL("UPDATE budget_categories SET budget_amount = ? WHERE id = ?", arrayOf(merged, targetRow.id))
                        db.execSQL("DELETE FROM budget_categories WHERE id = ?", arrayOf(oldRow.id))
                    } else {
                        db.execSQL("UPDATE budget_categories SET category_name = ? WHERE id = ?", arrayOf(newName, oldRow.id))
                    }
                }

                data class SnapRow(val id: Long, val budgetId: Long, val year: Long, val month: Long, val name: String, val amount: BigDecimal)
                val snapRows = mutableListOf<SnapRow>()
                db.prepare(
                    "SELECT id, budget_id, year, month, category_name, budget_amount FROM budget_category_month_snapshots WHERE match_type IS NULL AND category_name IN (?, ?)"
                ).use { stmt ->
                    stmt.bindText(1, oldName)
                    stmt.bindText(2, newName)
                    while (stmt.step()) {
                        val amt = runCatching { BigDecimal(stmt.getText(5)) }.getOrDefault(BigDecimal.ZERO)
                        snapRows += SnapRow(stmt.getLong(0), stmt.getLong(1), stmt.getLong(2), stmt.getLong(3), stmt.getText(4), amt)
                    }
                }
                for ((_, group) in snapRows.groupBy { Triple(it.budgetId, it.year, it.month) }) {
                    val oldRow = group.firstOrNull { it.name == oldName } ?: continue
                    val targetRow = group.firstOrNull { it.name == newName }
                    if (targetRow != null) {
                        val merged = targetRow.amount.add(oldRow.amount).toPlainString()
                        db.execSQL("UPDATE budget_category_month_snapshots SET budget_amount = ? WHERE id = ?", arrayOf(merged, targetRow.id))
                        db.execSQL("DELETE FROM budget_category_month_snapshots WHERE id = ?", arrayOf(oldRow.id))
                    } else {
                        db.execSQL("UPDATE budget_category_month_snapshots SET category_name = ? WHERE id = ?", arrayOf(newName, oldRow.id))
                    }
                }

                db.execSQL("UPDATE merchant_mappings SET category = ? WHERE category = ?", arrayOf(newName, oldName))
                db.execSQL("UPDATE recurring_transactions SET category = ? WHERE category = ?", arrayOf(newName, oldName))
                db.execSQL("UPDATE subscriptions SET category = ? WHERE category = ?", arrayOf(newName, oldName))

                val ruleUpdates = mutableListOf<Triple<String, String, String>>()
                db.prepare("SELECT id, conditions, actions FROM transaction_rules").use { stmt ->
                    while (stmt.step()) {
                        val id = stmt.getText(0)
                        val condJson = stmt.getText(1)
                        val actJson = stmt.getText(2)
                        val conds = runCatching { ruleJson.decodeFromString<List<RuleCondition>>(condJson) }.getOrNull()
                        val acts = runCatching { ruleJson.decodeFromString<List<RuleAction>>(actJson) }.getOrNull()
                        if (conds != null && acts != null) {
                            val newConds = conds.map { c ->
                                if (c.field == TransactionField.CATEGORY && c.value.equals(oldName, ignoreCase = true)) {
                                    c.copy(value = newName)
                                } else c
                            }
                            val newActs = acts.map { a ->
                                if (a.field == TransactionField.CATEGORY && a.actionType == ActionType.SET && a.value.equals(oldName, ignoreCase = true)) {
                                    a.copy(value = newName)
                                } else a
                            }
                            if (newConds != conds || newActs != acts) {
                                ruleUpdates += Triple(id, ruleJson.encodeToString(newConds), ruleJson.encodeToString(newActs))
                            }
                        }
                    }
                }
                for ((id, newCondJson, newActJson) in ruleUpdates) {
                    db.execSQL(
                        "UPDATE transaction_rules SET conditions = ?, actions = ? WHERE id = ?",
                        arrayOf(newCondJson, newActJson, id)
                    )
                }

                db.execSQL(
                    "UPDATE categories SET parent_id = NULL WHERE parent_id IN (SELECT id FROM categories WHERE name = ?)",
                    arrayOf(oldName)
                )
                db.execSQL("DELETE FROM categories WHERE name = ?", arrayOf(oldName))
            }
        }
    }

    /** Fork v74->75: Adds `duplicate_of_id` and its index on `transactions`. */
    val MIGRATION_74_75 = object : Migration(74, 75) {
        override suspend fun migrate(db: SQLiteConnection) {
            if (!db.hasColumn("transactions", "duplicate_of_id")) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN duplicate_of_id INTEGER DEFAULT NULL")
            }
            db.execSQL("CREATE INDEX IF NOT EXISTS index_transactions_duplicate_of_id ON transactions (duplicate_of_id)")
        }
    }

    /** Fork v75->76: Adds `is_frozen` on `transactions` and `freeze_periods` table. */
    val MIGRATION_75_76 = object : Migration(75, 76) {
        override suspend fun migrate(db: SQLiteConnection) {
            if (!db.hasColumn("transactions", "is_frozen")) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN is_frozen INTEGER NOT NULL DEFAULT 0")
            }
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `freeze_periods` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `label` TEXT NOT NULL DEFAULT '',
                    `start_date_time` TEXT NOT NULL,
                    `end_date_time` TEXT NOT NULL,
                    `is_enabled` INTEGER NOT NULL DEFAULT 1,
                    `created_at` TEXT NOT NULL,
                    `updated_at` TEXT NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_freeze_periods_start_date_time_end_date_time` ON `freeze_periods` (`start_date_time`, `end_date_time`)"
            )
        }
    }

    /**
     * Fork v76->77: Consolidates upstream Phase 6 schema additions cleanly on top of fork v76
     * (all SQLite 3.18 / API 26 compatible; excludes upstream reimbursement_status / refund_links):
     * - account_balances: card_due_day, card_bill_amount, card_bill_as_of
     * - budgets: rollover_enabled, rollover_since
     * - subscriptions: total_payments, payments_made
     * - transaction_groups: trip_start, trip_end
     * - trip_exclusions table + transactions(date_time) index
     */
    val MIGRATION_76_77 = object : Migration(76, 77) {
        override suspend fun migrate(db: SQLiteConnection) {
            for ((column, type) in listOf(
                "card_due_day" to "INTEGER",
                "card_bill_amount" to "TEXT",
                "card_bill_as_of" to "TEXT",
            )) {
                if (!db.hasColumn("account_balances", column)) {
                    db.execSQL("ALTER TABLE account_balances ADD COLUMN $column $type DEFAULT NULL")
                }
            }
            if (!db.hasColumn("budgets", "rollover_enabled")) {
                db.execSQL("ALTER TABLE budgets ADD COLUMN rollover_enabled INTEGER NOT NULL DEFAULT 0")
            }
            if (!db.hasColumn("budgets", "rollover_since")) {
                db.execSQL("ALTER TABLE budgets ADD COLUMN rollover_since TEXT DEFAULT NULL")
            }
            if (!db.hasColumn("subscriptions", "total_payments")) {
                db.execSQL("ALTER TABLE subscriptions ADD COLUMN total_payments INTEGER DEFAULT NULL")
            }
            if (!db.hasColumn("subscriptions", "payments_made")) {
                db.execSQL("ALTER TABLE subscriptions ADD COLUMN payments_made INTEGER NOT NULL DEFAULT 0")
            }
            if (!db.hasColumn("transaction_groups", "trip_start")) {
                db.execSQL("ALTER TABLE transaction_groups ADD COLUMN trip_start TEXT DEFAULT NULL")
            }
            if (!db.hasColumn("transaction_groups", "trip_end")) {
                db.execSQL("ALTER TABLE transaction_groups ADD COLUMN trip_end TEXT DEFAULT NULL")
            }
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `trip_exclusions` (`group_id` INTEGER NOT NULL, " +
                    "`transaction_hash` TEXT NOT NULL, PRIMARY KEY(`group_id`, `transaction_hash`), " +
                    "FOREIGN KEY(`group_id`) REFERENCES `transaction_groups`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)"
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_date_time` ON `transactions` (`date_time`)")
        }
    }

    /**
     * Flags every row of an account no SMS ever wrote a balance to (no `sms_source`) as
     * holding the currency the user chose: such an account was made by hand, so its stored
     * currency is the one picked in Add Account. Plain GROUP BY that SQLite 3.18 runs.
     */
    const val BACKFILL_CURRENCY_CHOSEN = """
        UPDATE account_balances SET currency_chosen = 1
        WHERE bank_name || char(31) || account_last4 IN (
            SELECT bank_name || char(31) || account_last4 FROM account_balances
            GROUP BY bank_name, account_last4
            HAVING SUM(sms_source IS NOT NULL) = 0 AND SUM(source_type IN ('MANUAL', 'OPENING')) > 0)
    """

    /**
     * Consolidated upstream schema additions (upstream v76->v81, excluding #1835 investment accounts):
     * - #1821: subscriptions.my_share_amount, subscriptions.share_split_count
     * - #1831: transactions.counts_as_spending + EMI backfill (derived account-type flag
     *          matching live transfers into LOAN accounts; excludes duplicates & loan-to-loan).
     * - #1757/#1841: transactions.loan_credit
     * - #1883: account_balances.currency_chosen + BACKFILL_CURRENCY_CHOSEN
     */
    val MIGRATION_77_78 = object : Migration(77, 78) {
        override suspend fun migrate(db: SQLiteConnection) {
            if (!db.hasColumn("subscriptions", "my_share_amount")) {
                db.execSQL("ALTER TABLE subscriptions ADD COLUMN my_share_amount TEXT DEFAULT NULL")
            }
            if (!db.hasColumn("subscriptions", "share_split_count")) {
                db.execSQL("ALTER TABLE subscriptions ADD COLUMN share_split_count INTEGER DEFAULT NULL")
            }
            if (!db.hasColumn("transactions", "counts_as_spending")) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN counts_as_spending INTEGER NOT NULL DEFAULT 0")
            }
            if (!db.hasColumn("transactions", "loan_credit")) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN loan_credit TEXT DEFAULT NULL")
            }
            if (!db.hasColumn("account_balances", "currency_chosen")) {
                db.execSQL("ALTER TABLE account_balances ADD COLUMN currency_chosen INTEGER NOT NULL DEFAULT 0")
            }
            db.execSQL(
                """
                UPDATE transactions SET counts_as_spending = 1
                WHERE is_deleted = 0 AND transaction_type = 'TRANSFER'
                  AND duplicate_of_id IS NULL
                  AND IFNULL((SELECT UPPER(ab.account_type) FROM account_balances ab
                              WHERE ab.bank_name = transactions.to_bank_name
                                AND ab.account_last4 = transactions.to_account
                                AND ab.account_type IS NOT NULL
                              ORDER BY ab.timestamp DESC, ab.id DESC LIMIT 1), '') = 'LOAN'
                  AND IFNULL((SELECT UPPER(ab.account_type) FROM account_balances ab
                              WHERE ab.bank_name = IFNULL(transactions.from_bank_name,
                                  CASE WHEN transactions.account_number = transactions.from_account THEN transactions.bank_name END)
                                AND ab.account_last4 = transactions.from_account
                                AND ab.account_type IS NOT NULL
                              ORDER BY ab.timestamp DESC, ab.id DESC LIMIT 1), '') != 'LOAN'
                """.trimIndent()
            )
            db.execSQL(BACKFILL_CURRENCY_CHOSEN.trimIndent())
        }
    }

    /**
     * Adds user-managed reimbursable tracking & reminder columns to `transactions`:
     * - reimbursable_amount: expected reimbursement amount (nullable; null = not marked)
     * - reimbursable_due_at: expected settlement date/time
     * - reimbursable_remind: whether daily 9 AM reminders are enabled
     */
    val MIGRATION_78_79 = object : Migration(78, 79) {
        override suspend fun migrate(db: SQLiteConnection) {
            if (!db.hasColumn("transactions", "reimbursable_amount")) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN reimbursable_amount TEXT DEFAULT NULL")
            }
            if (!db.hasColumn("transactions", "reimbursable_due_at")) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN reimbursable_due_at TEXT DEFAULT NULL")
            }
            if (!db.hasColumn("transactions", "reimbursable_remind")) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN reimbursable_remind INTEGER NOT NULL DEFAULT 0")
            }
        }
    }

    /**
     * Single source of truth for the migration list. Both the Hilt-built
     * database (DatabaseModule.providePennyWiseDatabase) and the
     * BroadcastReceiver fallback path (PennyWiseDatabase.getInstance) reference this.
     */
    val ALL_MIGRATIONS: Array<Migration> = arrayOf(
        MIGRATION_12_14,
        MIGRATION_13_14,
        MIGRATION_14_15,
        MIGRATION_20_21,
        MIGRATION_21_22,
        MIGRATION_22_23,
        MIGRATION_38_39,
        MIGRATION_44_45,
        MIGRATION_45_46,
        MIGRATION_46_47,
        MIGRATION_47_48,
        MIGRATION_48_49,
        MIGRATION_49_50,
        MIGRATION_50_51,
        MIGRATION_51_52,
        MIGRATION_52_53,
        MIGRATION_53_54,
        MIGRATION_54_55,
        MIGRATION_57_58,
        MIGRATION_58_59,
        MIGRATION_59_60,
        MIGRATION_60_61,
        MIGRATION_61_62,
        MIGRATION_62_63,
        MIGRATION_63_64,
        MIGRATION_64_65,
        MIGRATION_67_68,
        MIGRATION_71_72,
        MIGRATION_72_73,
        MIGRATION_73_74,
        MIGRATION_74_75,
        MIGRATION_75_76,
        MIGRATION_76_77,
        MIGRATION_77_78,
        MIGRATION_78_79,
    )
}

@DeleteColumn.Entries(
    DeleteColumn(
        tableName = "chat_messages",
        columnName = "sessionId"
    )
)
class Migration4To5 : AutoMigrationSpec

class Migration7To8 : AutoMigrationSpec {
    override suspend fun onPostMigrate(db: SQLiteConnection) {
        super.onPostMigrate(db)
        val categories = DefaultCategoryData.ALL
        categories.forEachIndexed { index, seed ->
            db.execSQL("""
                INSERT INTO categories (name, color, is_system, is_income, display_order, created_at, updated_at)
                VALUES (?, ?, 1, ?, ?, datetime('now'), datetime('now'))
            """.trimIndent(), arrayOf<Any>(seed.name, seed.colorHex, if (seed.isIncome) 1 else 0, index + 1))
        }
    }
}

class Migration10To11 : AutoMigrationSpec {
    override suspend fun onPostMigrate(db: SQLiteConnection) {
        super.onPostMigrate(db)
        db.execSQL("""
            INSERT INTO account_balances (bank_name, account_last4, balance, timestamp, transaction_id, created_at)
            SELECT
                bank_name,
                account_number,
                balance_after,
                date_time,
                id,
                created_at
            FROM transactions
            WHERE balance_after IS NOT NULL
                AND bank_name IS NOT NULL
                AND account_number IS NOT NULL
        """.trimIndent())
    }
}

class Migration27To28 : AutoMigrationSpec {
    override suspend fun onPostMigrate(db: SQLiteConnection) {
        super.onPostMigrate(db)
        db.execSQL("""
            UPDATE account_balances
            SET account_type = 'CREDIT'
            WHERE is_credit_card = 1
        """)
        db.execSQL("""
            UPDATE account_balances
            SET account_type = 'SAVINGS'
            WHERE is_credit_card = 0 AND account_type IS NULL
        """)
    }
}

class Migration34To35 : AutoMigrationSpec

@DeleteTable.Entries(
    DeleteTable(tableName = "category_budget_limits")
)
class Migration35To36 : AutoMigrationSpec

class Migration43To44 : AutoMigrationSpec {
    override suspend fun onPostMigrate(db: SQLiteConnection) {
        super.onPostMigrate(db)
        db.execSQL("INSERT OR IGNORE INTO profiles (id, name, color_hex, sort_order) VALUES (1, 'Personal', '#4CAF50', 0)")
        db.execSQL("INSERT OR IGNORE INTO profiles (id, name, color_hex, sort_order) VALUES (2, 'Business', '#2196F3', 1)")
    }
}
