package com.pennywiseai.shared.data.local

internal val ACCOUNT_CAPTURE_ALIAS_SCHEMA = listOf(
    "CREATE TABLE IF NOT EXISTS `shared_account_capture_aliases` (" +
        "`source_bank` TEXT NOT NULL, `source_last4` TEXT NOT NULL, `currency` TEXT NOT NULL, " +
        "`target_bank` TEXT NOT NULL, `target_last4` TEXT NOT NULL, " +
        "PRIMARY KEY(`source_bank`, `source_last4`, `currency`))",
    "CREATE INDEX IF NOT EXISTS `index_shared_account_capture_aliases_target_bank_target_last4_currency` " +
        "ON `shared_account_capture_aliases` (`target_bank`, `target_last4`, `currency`)"
)
