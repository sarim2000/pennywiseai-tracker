package com.pennywiseai.shared.data.local

internal const val MERCHANT_ALIAS_TABLE_SQL =
    "CREATE TABLE IF NOT EXISTS shared_merchant_aliases (" +
        "merchant_key TEXT NOT NULL PRIMARY KEY, merchant_name TEXT NOT NULL, alias TEXT NOT NULL, updated_at_epoch_millis INTEGER NOT NULL)"
