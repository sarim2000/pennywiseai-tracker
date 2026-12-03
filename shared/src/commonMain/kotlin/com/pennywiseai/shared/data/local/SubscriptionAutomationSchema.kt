package com.pennywiseai.shared.data.local

internal val SUBSCRIPTION_AUTOMATION_SCHEMA = listOf(
    "ALTER TABLE shared_subscriptions ADD COLUMN billing_cadence TEXT DEFAULT NULL",
    "ALTER TABLE shared_subscriptions ADD COLUMN billing_anchor_day INTEGER DEFAULT NULL",
    "ALTER TABLE shared_subscriptions ADD COLUMN automatically_match INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE shared_subscriptions ADD COLUMN last_paid_at_epoch_millis INTEGER DEFAULT NULL",
    "ALTER TABLE shared_subscriptions ADD COLUMN account_last4 TEXT DEFAULT NULL"
)
