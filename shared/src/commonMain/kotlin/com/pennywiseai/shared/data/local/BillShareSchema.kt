package com.pennywiseai.shared.data.local

internal val BILL_SHARE_SCHEMA = listOf(
    "ALTER TABLE shared_loans ADD COLUMN is_archived INTEGER NOT NULL DEFAULT 0",
    "CREATE TABLE IF NOT EXISTS `shared_bill_shares` (`uid` TEXT NOT NULL PRIMARY KEY, `transaction_id` INTEGER, " +
        "`loan_id` INTEGER NOT NULL, `amount_minor` INTEGER NOT NULL, `currency` TEXT NOT NULL, " +
        "`occurred_at_epoch_millis` INTEGER NOT NULL, FOREIGN KEY(`transaction_id`) REFERENCES `shared_transactions`(`id`) ON DELETE SET NULL, " +
        "FOREIGN KEY(`loan_id`) REFERENCES `shared_loans`(`id`) ON DELETE CASCADE)",
    "CREATE INDEX IF NOT EXISTS `index_shared_bill_shares_loan_id` ON `shared_bill_shares` (`loan_id`)",
    "CREATE UNIQUE INDEX IF NOT EXISTS `index_shared_bill_shares_transaction_id_loan_id` ON `shared_bill_shares` (`transaction_id`, `loan_id`)"
)
