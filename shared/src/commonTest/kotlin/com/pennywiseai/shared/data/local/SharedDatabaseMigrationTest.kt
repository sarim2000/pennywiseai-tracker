package com.pennywiseai.shared.data.local

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

/** Each upgrade on a real SQLite: Room's own DDL for the version before, synthetic rows. */
class SharedDatabaseMigrationTest {
    private val connection = BundledSQLiteDriver().open(":memory:")

    @AfterTest
    fun close() = connection.close()

    @Test
    fun threeDecimalRowsAreRescaledAndEverythingElseIsUntouched() = runTest {
        V2_TABLES.forEach { connection.execSQL(it) }
        // Past Long.MAX_VALUE / 10, x 10 would wrap. Intended: such a row (only a misparse makes
        // one) is left unchanged and so reads 10x smaller after the upgrade; see MIGRATION_2_3.
        val tooBig = 1_000_000_000_000_000_000L
        connection.execSQL(
            "INSERT INTO shared_transactions (id, amount_minor, merchant_name, category, transaction_type, " +
                "occurred_at_epoch_millis, currency, balance_after_minor, created_at_epoch_millis, updated_at_epoch_millis) VALUES " +
                "(1, 124, 'Test Cafe', 'Food', 'EXPENSE', 0, 'JOD', 10013, 0, 0), " +
                "(2, 45000, 'Test Shop', 'Food', 'EXPENSE', 0, 'INR', NULL, 0, 0), " +
                "(3, 500, 'Test Shop', 'Food', 'EXPENSE', 0, 'kwd', NULL, 0, 0), " +
                "(4, $tooBig, 'Test Shop', 'Food', 'EXPENSE', 0, 'JOD', 7, 0, 0), " +
                "(5, -$tooBig, 'Test Shop', 'Food', 'EXPENSE', 0, 'Jod', NULL, 0, 0)"
        )
        connection.execSQL(
            "INSERT INTO shared_transaction_splits (id, transaction_id, category, amount_minor, created_at_epoch_millis) " +
                "VALUES (1, 1, 'Food', 100, 0), (2, 2, 'Food', 200, 0), (3, 4, 'Food', $tooBig, 0)"
        )
        connection.execSQL(
            "INSERT INTO shared_budgets (id, name, limit_minor, period_type, start_epoch_millis, end_epoch_millis, is_active, " +
                "group_type, currency, created_at_epoch_millis, updated_at_epoch_millis) VALUES " +
                "(1, 'Budget A', 10000, 'MONTHLY', 0, 1, 1, 'LIMIT', 'OMR', 0, 0), " +
                "(2, 'Budget B', 10000, 'MONTHLY', 0, 1, 1, 'LIMIT', 'USD', 0, 0)"
        )
        connection.execSQL(
            "INSERT INTO shared_budget_categories (id, budget_id, category_name, budget_amount_minor) " +
                "VALUES (1, 1, 'Food', 5000), (2, 2, 'Food', 5000)"
        )
        connection.execSQL(
            "INSERT INTO shared_account_balances (id, bank_name, account_last4, timestamp_epoch_millis, balance_minor, " +
                "is_credit_card, currency, created_at_epoch_millis) VALUES " +
                "(1, 'Test Bank', '0001', 0, 10013, 0, 'BHD', 0), (2, 'Test Bank', '0002', 0, 10013, 0, 'AED', 0)"
        )
        connection.execSQL(
            "INSERT INTO shared_cards (id, card_last4, card_type, bank_name, is_active, last_balance_minor, currency, " +
                "created_at_epoch_millis, updated_at_epoch_millis) VALUES " +
                "(1, '0001', 'DEBIT', 'Test Bank', 1, NULL, 'JOD', 0, 0), (2, '0002', 'CREDIT', 'Test Bank', 1, 700, 'TND', 0, 0)"
        )
        connection.execSQL(
            "INSERT INTO shared_subscriptions (id, merchant_name, amount_minor, state, currency, created_at_epoch_millis, " +
                "updated_at_epoch_millis) VALUES (1, 'Test Stream', 999, 'ACTIVE', 'LYD', 0, 0), (2, 'Test Gym', 999, 'ACTIVE', 'IQD', 0, 0)"
        )

        SharedDatabase.MIGRATION_2_3.migrate(connection)

        assertEquals(listOf(1240L, 45000L, 5000L, tooBig, -tooBig), column("shared_transactions", "amount_minor"))
        assertEquals(listOf(100130L, null, null, 70L, null), column("shared_transactions", "balance_after_minor"))
        assertEquals(listOf(1000L, 200L, tooBig), column("shared_transaction_splits", "amount_minor"))
        assertEquals(listOf(100000L, 10000L), column("shared_budgets", "limit_minor"))
        assertEquals(listOf(50000L, 5000L), column("shared_budget_categories", "budget_amount_minor"))
        assertEquals(listOf(100130L, 10013L), column("shared_account_balances", "balance_minor"))
        assertEquals(listOf(null, 7000L), column("shared_cards", "last_balance_minor"))
        assertEquals(listOf(9990L, 999L), column("shared_subscriptions", "amount_minor"))
    }

    @Test
    fun accountsStoredBeforeV4StayBalancesAsGiven() = runTest {
        // shared_account_balances is unchanged from v2 to v3.
        connection.execSQL(V2_TABLES.single { "`shared_account_balances`" in it })
        connection.execSQL(
            "INSERT INTO shared_account_balances (id, bank_name, account_last4, timestamp_epoch_millis, balance_minor, " +
                "is_credit_card, currency, created_at_epoch_millis) VALUES (1, 'Test Bank', '0001', 0, 10013, 0, 'JOD', 0)"
        )

        SharedDatabase.MIGRATION_3_4.migrate(connection)

        assertEquals(listOf(10013L), column("shared_account_balances", "balance_minor"))
        // No backfill: an old row is never treated as an account the app re-derives.
        assertEquals(listOf(null), column("shared_account_balances", "opening_balance_minor"))
    }

    @Test
    fun rowsStoredBeforeV5AreCountedAsBefore() = runTest {
        // shared_transactions is unchanged from v2 to v4.
        connection.execSQL(V2_TABLES.single { it.startsWith("CREATE TABLE IF NOT EXISTS `shared_transactions`") })
        connection.execSQL(
            "INSERT INTO shared_transactions (id, amount_minor, merchant_name, category, transaction_type, " +
                "occurred_at_epoch_millis, currency, created_at_epoch_millis, updated_at_epoch_millis) VALUES " +
                "(1, 10005, 'Test Shop', 'Shopping', 'INCOME', 0, 'JOD', 0, 0), " +
                "(2, 2500, 'Test Cafe', 'Food', 'EXPENSE', 0, 'JOD', 0, 0)"
        )

        SharedDatabase.MIGRATION_4_5.migrate(connection)

        assertEquals(listOf(10005L, 2500L), column("shared_transactions", "amount_minor"))
        // No backfill: an income stays income and every row stays in the figures.
        assertEquals(listOf(0L, 0L), column("shared_transactions", "is_refund"))
        assertEquals(listOf(0L, 0L), column("shared_transactions", "excluded_from_analytics"))
        // A row written by code that predates the columns still gets the defaults.
        connection.execSQL(
            "INSERT INTO shared_transactions (id, amount_minor, merchant_name, category, transaction_type, " +
                "occurred_at_epoch_millis, currency, created_at_epoch_millis, updated_at_epoch_millis) VALUES " +
                "(3, 100, 'Test Shop', 'Food', 'EXPENSE', 0, 'JOD', 0, 0)"
        )
        assertEquals(listOf(0L, 0L, 0L), column("shared_transactions", "is_refund"))
    }

    @Test
    fun transfersStoredBeforeV6StayLoneRows() = runTest {
        // shared_transactions as v5 left it: v2's table plus the two counting columns.
        connection.execSQL(V2_TABLES.single { it.startsWith("CREATE TABLE IF NOT EXISTS `shared_transactions`") })
        SharedDatabase.MIGRATION_4_5.migrate(connection)
        connection.execSQL(
            "INSERT INTO shared_transactions (id, amount_minor, merchant_name, category, transaction_type, " +
                "occurred_at_epoch_millis, currency, created_at_epoch_millis, updated_at_epoch_millis) VALUES " +
                "(1, 10000, 'Own Account', 'Others', 'TRANSFER', 0, 'JOD', 0, 0), " +
                "(2, 2500, 'Test Cafe', 'Food', 'EXPENSE', 0, 'JOD', 0, 0)"
        )

        SharedDatabase.MIGRATION_5_6.migrate(connection)

        assertEquals(listOf(10000L, 2500L), column("shared_transactions", "amount_minor"))
        // No backfill: an old TRANSFER is in no pair, so it still moves no balance.
        assertEquals(listOf(null, null), column("shared_transactions", "transfer_pair_id"))
        assertEquals(listOf(0L, 0L), column("shared_transactions", "is_transfer_in"))
    }

    @Test
    fun goalTablesArriveEmptyAndLeaveTheLedgerAlone() = runTest {
        // shared_transactions as v6 left it.
        connection.execSQL(V2_TABLES.single { it.startsWith("CREATE TABLE IF NOT EXISTS `shared_transactions`") })
        SharedDatabase.MIGRATION_4_5.migrate(connection)
        SharedDatabase.MIGRATION_5_6.migrate(connection)
        connection.execSQL(
            "INSERT INTO shared_transactions (id, amount_minor, merchant_name, category, transaction_type, " +
                "occurred_at_epoch_millis, currency, created_at_epoch_millis, updated_at_epoch_millis) VALUES " +
                "(1, 10005, 'Test Cafe', 'Food', 'EXPENSE', 0, 'JOD', 0, 0)"
        )

        SharedDatabase.MIGRATION_6_7.migrate(connection)

        assertEquals(listOf(10005L), column("shared_transactions", "amount_minor"))
        assertEquals(emptyList(), column("shared_goals", "id"))
        connection.execSQL("PRAGMA foreign_keys = ON")
        connection.execSQL(
            "INSERT INTO shared_goals (id, uid, name, target_minor, currency, already_saved_minor, due_epoch_millis, is_archived, " +
                "created_at_epoch_millis, updated_at_epoch_millis) VALUES (1, 'goal-1', 'Test Goal', 500000, 'JOD', 10005, NULL, 0, 0, 0)"
        )
        connection.execSQL(
            "INSERT INTO shared_goal_contributions (id, uid, goal_id, amount_minor, occurred_at_epoch_millis, note, created_at_epoch_millis) " +
                "VALUES (1, 'contribution-1', 1, 2500, 0, NULL, 0)"
        )
        assertEquals(listOf(10005L), column("shared_goals", "already_saved_minor"))
        assertEquals(listOf(2500L), column("shared_goal_contributions", "amount_minor"))
        // A uid is one goal or one contribution, and a contribution needs its goal.
        assertFails {
            connection.execSQL(
                "INSERT INTO shared_goals (uid, name, target_minor, currency, already_saved_minor, is_archived, " +
                    "created_at_epoch_millis, updated_at_epoch_millis) VALUES ('goal-1', 'Test Copy', 1, 'JOD', 0, 0, 0, 0)"
            )
        }
        assertFails {
            connection.execSQL(
                "INSERT INTO shared_goal_contributions (uid, goal_id, amount_minor, occurred_at_epoch_millis, created_at_epoch_millis) " +
                    "VALUES ('contribution-2', 99, 100, 0, 0)"
            )
        }
    }

    @Test
    fun loanTablesArriveEmptyAndLeaveGoalsAndTheLedgerAlone() = runTest {
        // shared_transactions and the goal tables as v7 left them.
        connection.execSQL(V2_TABLES.single { it.startsWith("CREATE TABLE IF NOT EXISTS `shared_transactions`") })
        SharedDatabase.MIGRATION_4_5.migrate(connection)
        SharedDatabase.MIGRATION_5_6.migrate(connection)
        SharedDatabase.MIGRATION_6_7.migrate(connection)
        connection.execSQL(
            "INSERT INTO shared_transactions (id, amount_minor, merchant_name, category, transaction_type, " +
                "occurred_at_epoch_millis, currency, created_at_epoch_millis, updated_at_epoch_millis) VALUES " +
                "(1, 10005, 'Test Cafe', 'Food', 'EXPENSE', 0, 'JOD', 0, 0)"
        )
        connection.execSQL(
            "INSERT INTO shared_goals (id, uid, name, target_minor, currency, already_saved_minor, due_epoch_millis, is_archived, " +
                "created_at_epoch_millis, updated_at_epoch_millis) VALUES (1, 'goal-1', 'Test Goal', 500000, 'JOD', 10005, NULL, 0, 0, 0)"
        )

        SharedDatabase.MIGRATION_7_8.migrate(connection)

        assertEquals(listOf(10005L), column("shared_transactions", "amount_minor"))
        assertEquals(listOf(10005L), column("shared_goals", "already_saved_minor"))
        assertEquals(emptyList(), column("shared_loans", "id"))
        connection.execSQL("PRAGMA foreign_keys = ON")
        connection.execSQL(
            "INSERT INTO shared_loans (id, uid, person_name, direction, amount_minor, currency, note, occurred_at_epoch_millis, " +
                "created_at_epoch_millis, updated_at_epoch_millis) VALUES (1, 'loan-1', 'Test Person', 'LENT', 50000, 'JOD', NULL, 0, 0, 0)"
        )
        connection.execSQL(
            "INSERT INTO shared_loan_payments (id, uid, loan_id, amount_minor, occurred_at_epoch_millis, note, created_at_epoch_millis) " +
                "VALUES (1, 'payment-1', 1, 20000, 0, NULL, 0)"
        )
        assertEquals(listOf(50000L), column("shared_loans", "amount_minor"))
        assertEquals(listOf(20000L), column("shared_loan_payments", "amount_minor"))
        // A uid is one loan or one payment, and a payment needs its loan.
        assertFails {
            connection.execSQL(
                "INSERT INTO shared_loans (uid, person_name, direction, amount_minor, currency, occurred_at_epoch_millis, " +
                    "created_at_epoch_millis, updated_at_epoch_millis) VALUES ('loan-1', 'Test Copy', 'LENT', 1, 'JOD', 0, 0, 0)"
            )
        }
        assertFails {
            connection.execSQL(
                "INSERT INTO shared_loan_payments (uid, loan_id, amount_minor, occurred_at_epoch_millis, created_at_epoch_millis) " +
                    "VALUES ('payment-2', 99, 100, 0, 0)"
            )
        }
    }

    @Test
    fun tagTablesArriveEmptyAndLeaveTheLedgerAlone() = runTest {
        // shared_transactions as v8 left it.
        connection.execSQL(V2_TABLES.single { it.startsWith("CREATE TABLE IF NOT EXISTS `shared_transactions`") })
        SharedDatabase.MIGRATION_4_5.migrate(connection)
        SharedDatabase.MIGRATION_5_6.migrate(connection)
        connection.execSQL(
            "INSERT INTO shared_transactions (id, amount_minor, merchant_name, category, transaction_type, " +
                "occurred_at_epoch_millis, currency, created_at_epoch_millis, updated_at_epoch_millis) VALUES " +
                "(1, 10005, 'Test Cafe', 'Food', 'EXPENSE', 0, 'JOD', 0, 0)"
        )

        SharedDatabase.MIGRATION_8_9.migrate(connection)

        assertEquals(listOf(10005L), column("shared_transactions", "amount_minor"))
        assertEquals(emptyList(), column("shared_tags", "id"))
        connection.execSQL("PRAGMA foreign_keys = ON")
        connection.execSQL("INSERT INTO shared_tags (id, name, name_key, created_at_epoch_millis) VALUES (1, 'Work', 'work', 0)")
        connection.execSQL("INSERT INTO shared_transaction_tags (transaction_id, tag_id) VALUES (1, 1)")
        assertEquals(listOf(1L), column("shared_tags", "id"))
        // One tag per name, one link per pair, and a link needs its transaction.
        assertFails {
            connection.execSQL("INSERT INTO shared_tags (name, name_key, created_at_epoch_millis) VALUES ('WORK', 'work', 0)")
        }
        assertFails { connection.execSQL("INSERT INTO shared_transaction_tags (transaction_id, tag_id) VALUES (1, 1)") }
        assertFails { connection.execSQL("INSERT INTO shared_transaction_tags (transaction_id, tag_id) VALUES (99, 1)") }
    }

    @Test
    fun tripTablesArriveEmptyAndLeaveTheLedgerAlone() = runTest {
        // shared_transactions as v9 left it.
        connection.execSQL(V2_TABLES.single { it.startsWith("CREATE TABLE IF NOT EXISTS `shared_transactions`") })
        SharedDatabase.MIGRATION_4_5.migrate(connection)
        SharedDatabase.MIGRATION_5_6.migrate(connection)
        connection.execSQL(
            "INSERT INTO shared_transactions (id, amount_minor, merchant_name, category, transaction_type, " +
                "occurred_at_epoch_millis, currency, created_at_epoch_millis, updated_at_epoch_millis) VALUES " +
                "(1, 10005, 'Test Hotel', 'Travel', 'EXPENSE', 0, 'JOD', 0, 0), (2, 2500, 'Test Taxi', 'Travel', 'EXPENSE', 0, 'USD', 0, 0), " +
                "(3, 1200, 'Test Cafe', 'Food', 'EXPENSE', 0, 'JOD', 0, 0)"
        )

        SharedDatabase.MIGRATION_9_10.migrate(connection)

        assertEquals(listOf(10005L, 2500L, 1200L), column("shared_transactions", "amount_minor"))
        assertEquals(emptyList(), column("shared_transaction_groups", "id"))
        connection.execSQL("PRAGMA foreign_keys = ON")
        // Dates are optional.
        connection.execSQL(
            "INSERT INTO shared_transaction_groups (id, uid, name, note, start_epoch_millis, end_epoch_millis, " +
                "created_at_epoch_millis, updated_at_epoch_millis) VALUES (1, 'trip-1', 'Test Trip', NULL, NULL, NULL, 0, 0)"
        )
        connection.execSQL("INSERT INTO shared_transaction_group_members (transaction_id, group_id) VALUES (1, 1), (2, 1)")
        assertEquals(listOf(1L), column("shared_transaction_groups", "id"))
        // One trip per uid, one trip per transaction, and a link needs its transaction and its trip.
        assertFails {
            connection.execSQL(
                "INSERT INTO shared_transaction_groups (uid, name, created_at_epoch_millis, updated_at_epoch_millis) VALUES ('trip-1', 'Other', 0, 0)"
            )
        }
        assertFails { connection.execSQL("INSERT INTO shared_transaction_group_members (transaction_id, group_id) VALUES (1, 1)") }
        assertFails { connection.execSQL("INSERT INTO shared_transaction_group_members (transaction_id, group_id) VALUES (99, 1)") }
        // Transaction 3 is in no trip yet, so only the missing trip can refuse it.
        assertFails { connection.execSQL("INSERT INTO shared_transaction_group_members (transaction_id, group_id) VALUES (3, 99)") }
    }

    @Test
    fun rowsStoredBeforeV11AreNotReimbursable() = runTest {
        // shared_transactions as v10 left it.
        connection.execSQL(V2_TABLES.single { it.startsWith("CREATE TABLE IF NOT EXISTS `shared_transactions`") })
        SharedDatabase.MIGRATION_4_5.migrate(connection)
        SharedDatabase.MIGRATION_5_6.migrate(connection)
        connection.execSQL(
            "INSERT INTO shared_transactions (id, amount_minor, merchant_name, category, transaction_type, " +
                "occurred_at_epoch_millis, currency, created_at_epoch_millis, updated_at_epoch_millis) VALUES " +
                "(1, 10005, 'Test Hotel', 'Travel', 'EXPENSE', 0, 'JOD', 0, 0), (2, 2500, 'Test Taxi', 'Travel', 'CREDIT', 0, 'USD', 0, 0)"
        )

        SharedDatabase.MIGRATION_10_11.migrate(connection)

        assertEquals(listOf(10005L, 2500L), column("shared_transactions", "amount_minor"))
        assertEquals(listOf(null, null), textColumn("shared_transactions", "reimbursement_status"))
        // Nullable TEXT with no default, as Room declares it for a fresh install (ReimbursementStoreTest).
        val info = connection.prepare("SELECT type, \"notnull\", dflt_value FROM pragma_table_info('shared_transactions') WHERE name = 'reimbursement_status'")
        try {
            assertEquals(true, info.step())
            assertEquals("TEXT", info.getText(0))
            assertEquals(0L, info.getLong(1))
            assertEquals(true, info.isNull(2))
        } finally {
            info.close()
        }
        connection.execSQL("UPDATE shared_transactions SET reimbursement_status = 'PENDING' WHERE id = 1")
        assertEquals(listOf("PENDING", null), textColumn("shared_transactions", "reimbursement_status"))
    }

    @Test
    fun versionTwelveKeepsFixedBudgetWindowsAndAddsAnEmptyRecurringTable() = runTest {
        connection.execSQL(V2_TABLES.single { it.startsWith("CREATE TABLE IF NOT EXISTS `shared_budgets`") })
        connection.execSQL(
            "INSERT INTO shared_budgets (id, name, limit_minor, period_type, start_epoch_millis, end_epoch_millis, " +
                "is_active, group_type, currency, created_at_epoch_millis, updated_at_epoch_millis) VALUES " +
                "(1, 'Fixed fixture', 12345, 'monthly', 12000, 34000, 1, 'LIMIT', 'JOD', 0, 0)"
        )
        SharedDatabase.MIGRATION_11_12.migrate(connection)
        assertEquals(listOf(12000L), column("shared_budgets", "start_epoch_millis"))
        assertEquals(listOf(34000L), column("shared_budgets", "end_epoch_millis"))
        assertEquals(listOf(12345L), column("shared_budgets", "limit_minor"))
        assertEquals(listOf(null), column("shared_budgets", "repeat_anchor"))
        assertEquals(listOf(null), column("shared_budgets", "rollover_since_epoch_millis"))
        assertEquals(listOf(""), textColumn("shared_budgets", "weekend_region"))
        val rows = connection.prepare("SELECT COUNT(*) FROM shared_recurring_templates")
        try {
            rows.step()
            assertEquals(0L, rows.getLong(0))
        } finally {
            rows.close()
        }
    }

    @Test
    fun versionThirteenKeepsOldMovementsAndCanDetachNewLinks() = runTest {
        connection.execSQL("PRAGMA foreign_keys = ON")
        V2_TABLES.forEach { connection.execSQL(it) }
        SharedDatabase.GOAL_TABLES.forEach { connection.execSQL(it) }
        SharedDatabase.LOAN_TABLES.forEach { connection.execSQL(it) }
        connection.execSQL(
            "INSERT INTO shared_goals (id, uid, name, target_minor, currency, already_saved_minor, is_archived, " +
                "created_at_epoch_millis, updated_at_epoch_millis) VALUES (1, 'fixture', 'Goal fixture', 5000, 'JOD', 0, 0, 0, 0)"
        )
        connection.execSQL(
            "INSERT INTO shared_goal_contributions (id, uid, goal_id, amount_minor, occurred_at_epoch_millis, " +
                "created_at_epoch_millis) VALUES (1, 'movement', 1, 1005, 0, 0)"
        )
        connection.execSQL(
            "INSERT INTO shared_transactions (id, amount_minor, merchant_name, category, transaction_type, " +
                "occurred_at_epoch_millis, currency, created_at_epoch_millis, updated_at_epoch_millis) " +
                "VALUES (1, 1005, 'Source fixture', 'Food', 'EXPENSE', 0, 'JOD', 0, 0)"
        )
        SharedDatabase.MIGRATION_12_13.migrate(connection)
        assertEquals(listOf(null), column("shared_goal_contributions", "transaction_id"))
        connection.execSQL("UPDATE shared_goal_contributions SET transaction_id = 1 WHERE id = 1")
        assertEquals(listOf(1L), column("shared_goal_contributions", "transaction_id"))
        connection.execSQL("DELETE FROM shared_transactions WHERE id = 1")
        assertEquals(listOf(null), column("shared_goal_contributions", "transaction_id"))
        assertEquals(listOf(1005L), column("shared_goal_contributions", "amount_minor"))
    }

    @Test
    fun versionFourteenKeepsExistingCategoriesFlatAndDetachesDeletedParents() = runTest {
        connection.execSQL("PRAGMA foreign_keys = ON")
        V2_TABLES.forEach { connection.execSQL(it) }
        SharedDatabase.TRIP_TABLES.forEach { connection.execSQL(it) }
        connection.execSQL(
            "CREATE TABLE shared_categories (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "name TEXT NOT NULL, color_hex TEXT NOT NULL, is_system INTEGER NOT NULL DEFAULT 0, " +
                "is_income INTEGER NOT NULL DEFAULT 0, display_order INTEGER NOT NULL DEFAULT 0, " +
                "created_at_epoch_millis INTEGER NOT NULL, updated_at_epoch_millis INTEGER NOT NULL)"
        )
        connection.execSQL(
            "INSERT INTO shared_categories (id, name, color_hex, display_order, created_at_epoch_millis, updated_at_epoch_millis) " +
                "VALUES (1, 'Test Food', '#123456', 1, 10, 11), (2, 'Test Cafe', '#336699', 2, 20, 21)"
        )
        SharedDatabase.MIGRATION_13_14.migrate(connection)
        assertEquals(listOf(null, null), column("shared_categories", "parent_id"))
        assertEquals(listOf(1L, 2L), column("shared_categories", "display_order"))
        connection.execSQL("UPDATE shared_categories SET parent_id = 1 WHERE id = 2")
        assertEquals(listOf(null, 1L), column("shared_categories", "parent_id"))
        connection.execSQL("DELETE FROM shared_categories WHERE id = 1")
        assertEquals(listOf(null), column("shared_categories", "parent_id"))
        assertEquals(listOf("Test Cafe"), textColumn("shared_categories", "name"))
    }

    @Test
    fun versionFifteenAddsBillSharesWithoutArchivingAnExistingLoan() = runTest {
        V2_TABLES.forEach { connection.execSQL(it) }
        SharedDatabase.LOAN_TABLES.forEach { connection.execSQL(it) }
        connection.execSQL(
            "INSERT INTO shared_loans (id, uid, person_name, direction, amount_minor, currency, occurred_at_epoch_millis, " +
                "created_at_epoch_millis, updated_at_epoch_millis) VALUES (1, 'fixture', 'Loan fixture', 'LENT', 1005, 'JOD', 0, 0, 0)"
        )
        SharedDatabase.MIGRATION_14_15.migrate(connection)
        assertEquals(listOf(0L), column("shared_loans", "is_archived"))
        assertEquals(listOf(1005L), column("shared_loans", "amount_minor"))
        val rows = connection.prepare("SELECT COUNT(*) FROM shared_bill_shares")
        try {
            rows.step()
            assertEquals(0L, rows.getLong(0))
        } finally {
            rows.close()
        }
    }

    @Test
    fun versionSixteenCreatesAnEmptyCaptureRouteIndex() = runTest {
        V2_TABLES.forEach { connection.execSQL(it) }
        connection.execSQL(
            "INSERT INTO shared_subscriptions (id, merchant_name, amount_minor, state, currency, created_at_epoch_millis, updated_at_epoch_millis) " +
                "VALUES (1, 'Test Bill', 1250, 'ACTIVE', 'INR', 0, 0)"
        )
        SharedDatabase.MIGRATION_15_16.migrate(connection)
        val count = connection.prepare("SELECT COUNT(*) FROM shared_account_capture_aliases")
        try {
            count.step()
            assertEquals(0L, count.getLong(0))
        } finally {
            count.close()
        }
        assertEquals(listOf(1250L), column("shared_subscriptions", "amount_minor"))
        assertEquals(listOf(0L), column("shared_subscriptions", "automatically_match"))
        val names = connection.prepare("PRAGMA index_list(shared_account_capture_aliases)")
        try {
            val indexes = mutableSetOf<String>()
            while (names.step()) indexes += names.getText(1)
            assertTrue("index_shared_account_capture_aliases_target_bank_target_last4_currency" in indexes)
        } finally {
            names.close()
        }
    }

    @Test
    fun versionSeventeenKeepsManualCardSettingsAndAddsEmptyCreditObservations() = runTest {
        V2_TABLES.forEach { connection.execSQL(it) }
        CARD_STATEMENT_SCHEMA.forEach { connection.execSQL(it) }
        connection.execSQL(
            "INSERT INTO shared_cards (id, card_last4, card_type, bank_name, is_active, currency, " +
                "created_at_epoch_millis, updated_at_epoch_millis, credit_limit_minor, due_day) " +
                "VALUES (1, '1111', 'CREDIT', 'Test Card', 1, 'AED', 1, 2, 100005, 15)"
        )
        SharedDatabase.MIGRATION_16_17.migrate(connection)
        assertEquals(listOf(100_005L), column("shared_cards", "credit_limit_minor"))
        assertEquals(listOf(15L), column("shared_cards", "due_day"))
        assertEquals(listOf(null), column("shared_cards", "reported_available_credit_minor"))
        assertEquals(listOf(null), column("shared_cards", "reported_available_credit_at_epoch_millis"))
    }

    @Test
    fun versionEighteenKeepsExistingSubscriptionsAsExpenses() = runTest {
        V2_TABLES.forEach { connection.execSQL(it) }
        SharedDatabase.MIGRATION_15_16.migrate(connection)
        connection.execSQL(
            "INSERT INTO shared_subscriptions (id, merchant_name, amount_minor, currency, state, " +
                "created_at_epoch_millis, updated_at_epoch_millis, next_payment_epoch_millis, billing_cadence, automatically_match) " +
                "VALUES (1, 'Test Service', 1250, 'JOD', 'ACTIVE', 10, 20, 400, 'WEEKLY', 1)"
        )
        SharedDatabase.MIGRATION_17_18.migrate(connection)
        assertEquals(listOf("EXPENSE"), textColumn("shared_subscriptions", "direction"))
        assertEquals(listOf("WEEKLY"), textColumn("shared_subscriptions", "billing_cadence"))
        assertEquals(listOf(1250L), column("shared_subscriptions", "amount_minor"))
        assertEquals(listOf(400L), column("shared_subscriptions", "next_payment_epoch_millis"))
        assertEquals(listOf(1L), column("shared_subscriptions", "automatically_match"))
    }

    @Test
    fun versionNineteenLeavesExistingAccountAlertsOff() = runTest {
        V2_TABLES.forEach { connection.execSQL(it) }
        connection.execSQL("""
            INSERT INTO shared_account_balances (id, bank_name, account_last4, timestamp_epoch_millis,
                balance_minor, is_credit_card, account_type, currency, created_at_epoch_millis)
            VALUES (1, 'Sample Bank', '0001', 10, 3500, 0, 'SAVINGS', 'JOD', 10)
        """)
        SharedDatabase.MIGRATION_18_19.migrate(connection)
        assertEquals(listOf(3_500L), column("shared_account_balances", "balance_minor"))
        assertEquals(listOf(null), column("shared_account_balances", "low_balance_threshold_minor"))
    }

    @Test
    fun versionTwentyAddsCardPaymentLinksWithOwnedLedgerEndpoints() = runTest {
        connection.execSQL("PRAGMA foreign_keys = ON")
        V2_TABLES.forEach { connection.execSQL(it) }
        connection.execSQL("""
            INSERT INTO shared_transactions (id, amount_minor, merchant_name, category, transaction_type,
                occurred_at_epoch_millis, created_at_epoch_millis, updated_at_epoch_millis)
            VALUES (1, 300, 'Fixture debit', 'Others', 'EXPENSE', 10, 10, 10),
                   (2, 300, 'Fixture receipt', 'Others', 'INCOME', 10, 10, 10)
        """)
        connection.execSQL("""
            INSERT INTO shared_cards (id, card_last4, card_type, bank_name, is_active, currency, created_at_epoch_millis, updated_at_epoch_millis)
            VALUES (1, '0002', 'CREDIT', 'Fixture Card', 1, 'INR', 1, 1)
        """)
        SharedDatabase.MIGRATION_19_20.migrate(connection)
        assertEquals(listOf(300L, 300L), column("shared_transactions", "amount_minor"))
        connection.execSQL("INSERT INTO shared_card_statement_payments VALUES (1, 1, 0, 300, 'INR', 2)")
        assertFails { connection.execSQL("INSERT INTO shared_card_statement_payments VALUES (2, 1, 0, 300, 'INR', 2)") }
        connection.execSQL("DELETE FROM shared_transactions WHERE id = 2")
        connection.prepare("SELECT counterpart_transaction_id FROM shared_card_statement_payments").use {
            assertTrue(it.step())
            assertTrue(it.isNull(0))
        }
        connection.execSQL("DELETE FROM shared_cards WHERE id = 1")
        connection.prepare("SELECT COUNT(*) FROM shared_card_statement_payments").use {
            assertTrue(it.step())
            assertEquals(0L, it.getLong(0))
        }
    }

    @Test
    fun versionTwentyOnePreservesCategoryRowsAndAllowsOneAlongsideATypeWithTheSameName() = runTest {
        connection.execSQL("PRAGMA foreign_keys = ON")
        V2_TABLES.forEach { connection.execSQL(it) }
        connection.execSQL(
            "CREATE UNIQUE INDEX index_shared_budget_categories_budget_id_category_name " +
                "ON shared_budget_categories(budget_id, category_name)"
        )
        connection.execSQL(
            "INSERT INTO shared_budgets VALUES (3, 'Fixture budget', 3000, 'monthly', 1, 2, 1, 'LIMIT', 'JOD', 1, 2)"
        )
        connection.execSQL("INSERT INTO shared_budget_categories VALUES (4, 3, 'Investments', 1000), (7, 3, 'Travel', 500)")

        SharedDatabase.MIGRATION_20_21.migrate(connection)

        assertEquals(listOf(4L, 7L), column("shared_budget_categories", "id"))
        assertEquals(listOf(1000L, 500L), column("shared_budget_categories", "budget_amount_minor"))
        assertEquals(listOf("", ""), textColumn("shared_budget_categories", "match_type"))
        connection.execSQL("INSERT INTO shared_budget_categories VALUES (8, 3, 'Investments', 900, 'INVESTMENT')")
        assertEquals(listOf("", "", "INVESTMENT"), textColumn("shared_budget_categories", "match_type"))
        assertFails { connection.execSQL("INSERT INTO shared_budget_categories VALUES (9, 3, 'Investments', 800, 'INVESTMENT')") }
        assertFails { connection.execSQL("INSERT INTO shared_budget_categories VALUES (9, 3, 'Investments', 800, '')") }
        assertFails { connection.execSQL("INSERT INTO shared_budget_categories VALUES (9, 99, 'Investments', 800, 'INVESTMENT')") }

        connection.execSQL("DELETE FROM shared_budgets WHERE id = 3")
        assertTrue(column("shared_budget_categories", "id").isEmpty())
    }

    @Test
    fun versionTwentyTwoKeepsExistingTransactionInstantsWithoutInventingAClock() = runTest {
        V2_TABLES.forEach { connection.execSQL(it) }
        connection.execSQL("""
            INSERT INTO shared_transactions (id, amount_minor, merchant_name, category, transaction_type,
                occurred_at_epoch_millis, created_at_epoch_millis, updated_at_epoch_millis)
            VALUES (1, 555, 'Fixture record', 'Others', 'EXPENSE', 123456, 10, 20)
        """)
        SharedDatabase.MIGRATION_21_22.migrate(connection)
        assertEquals(listOf(123456L), column("shared_transactions", "occurred_at_epoch_millis"))
        assertEquals(listOf(555L), column("shared_transactions", "amount_minor"))
        assertEquals(listOf(null), textColumn("shared_transactions", "rule_local_timestamp"))
        connection.execSQL("UPDATE shared_transactions SET rule_local_timestamp = '2026-06-15T00:30' WHERE id = 1")
        assertEquals(listOf("2026-06-15T00:30"), textColumn("shared_transactions", "rule_local_timestamp"))
    }

    private fun textColumn(table: String, column: String): List<String?> {
        val statement = connection.prepare("SELECT $column FROM $table ORDER BY id")
        try {
            val values = mutableListOf<String?>()
            while (statement.step()) values += if (statement.isNull(0)) null else statement.getText(0)
            return values
        } finally {
            statement.close()
        }
    }

    private fun column(table: String, column: String): List<Long?> {
        val statement = connection.prepare("SELECT $column FROM $table ORDER BY id")
        try {
            val values = mutableListOf<Long?>()
            while (statement.step()) values += if (statement.isNull(0)) null else statement.getLong(0)
            return values
        } finally {
            statement.close()
        }
    }

    private companion object {
        /** SharedDatabase v2's tables that hold money, as Room's generated code creates them. */
        val V2_TABLES = listOf(
            "CREATE TABLE IF NOT EXISTS `shared_transactions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `amount_minor` INTEGER NOT NULL, `merchant_name` TEXT NOT NULL, `category` TEXT NOT NULL, `transaction_type` TEXT NOT NULL, `occurred_at_epoch_millis` INTEGER NOT NULL, `note` TEXT, `currency` TEXT NOT NULL DEFAULT 'INR', `transaction_hash` TEXT, `reference` TEXT, `bank_name` TEXT, `account_last4` TEXT, `balance_after_minor` INTEGER, `is_deleted` INTEGER NOT NULL DEFAULT 0, `created_at_epoch_millis` INTEGER NOT NULL, `updated_at_epoch_millis` INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS `shared_transaction_splits` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `transaction_id` INTEGER NOT NULL, `category` TEXT NOT NULL, `amount_minor` INTEGER NOT NULL, `created_at_epoch_millis` INTEGER NOT NULL, FOREIGN KEY(`transaction_id`) REFERENCES `shared_transactions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `shared_budgets` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `limit_minor` INTEGER NOT NULL, `period_type` TEXT NOT NULL, `start_epoch_millis` INTEGER NOT NULL, `end_epoch_millis` INTEGER NOT NULL, `is_active` INTEGER NOT NULL, `group_type` TEXT NOT NULL, `currency` TEXT NOT NULL, `created_at_epoch_millis` INTEGER NOT NULL, `updated_at_epoch_millis` INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS `shared_budget_categories` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `budget_id` INTEGER NOT NULL, `category_name` TEXT NOT NULL, `budget_amount_minor` INTEGER NOT NULL, FOREIGN KEY(`budget_id`) REFERENCES `shared_budgets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `shared_account_balances` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `bank_name` TEXT NOT NULL, `account_last4` TEXT NOT NULL, `timestamp_epoch_millis` INTEGER NOT NULL, `balance_minor` INTEGER NOT NULL, `transaction_id` INTEGER, `is_credit_card` INTEGER NOT NULL, `account_type` TEXT, `currency` TEXT NOT NULL, `created_at_epoch_millis` INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS `shared_cards` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `card_last4` TEXT NOT NULL, `card_type` TEXT NOT NULL, `bank_name` TEXT NOT NULL, `account_last4` TEXT, `is_active` INTEGER NOT NULL, `last_balance_minor` INTEGER, `currency` TEXT NOT NULL, `created_at_epoch_millis` INTEGER NOT NULL, `updated_at_epoch_millis` INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS `shared_subscriptions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `merchant_name` TEXT NOT NULL, `amount_minor` INTEGER NOT NULL, `next_payment_epoch_millis` INTEGER, `state` TEXT NOT NULL, `bank_name` TEXT, `umn` TEXT, `category` TEXT, `currency` TEXT NOT NULL, `created_at_epoch_millis` INTEGER NOT NULL, `updated_at_epoch_millis` INTEGER NOT NULL)"
        )
    }
}
