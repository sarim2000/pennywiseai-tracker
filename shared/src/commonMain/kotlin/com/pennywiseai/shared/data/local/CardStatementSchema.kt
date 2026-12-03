package com.pennywiseai.shared.data.local

internal val CARD_STATEMENT_SCHEMA = listOf(
    "ALTER TABLE shared_cards ADD COLUMN credit_limit_minor INTEGER DEFAULT NULL",
    "ALTER TABLE shared_cards ADD COLUMN statement_day INTEGER DEFAULT NULL",
    "ALTER TABLE shared_cards ADD COLUMN due_day INTEGER DEFAULT NULL",
    "ALTER TABLE shared_cards ADD COLUMN statement_date_epoch_millis INTEGER DEFAULT NULL",
    "ALTER TABLE shared_cards ADD COLUMN statement_amount_minor INTEGER DEFAULT NULL"
)
