package com.pennywiseai.shared.data.local

internal val TRIP_AUTOMATION_SCHEMA = listOf(
    "ALTER TABLE shared_transaction_groups ADD COLUMN automatic_assignment INTEGER NOT NULL DEFAULT 0",
    "CREATE TABLE IF NOT EXISTS `shared_trip_exclusions` (`group_id` INTEGER NOT NULL, `transaction_key` TEXT NOT NULL, " +
        "`transaction_id` INTEGER, PRIMARY KEY(`group_id`, `transaction_key`), " +
        "FOREIGN KEY(`group_id`) REFERENCES `shared_transaction_groups`(`id`) ON DELETE CASCADE, " +
        "FOREIGN KEY(`transaction_id`) REFERENCES `shared_transactions`(`id`) ON DELETE CASCADE)",
    "CREATE INDEX IF NOT EXISTS `index_shared_trip_exclusions_transaction_id` ON `shared_trip_exclusions` (`transaction_id`)"
)
