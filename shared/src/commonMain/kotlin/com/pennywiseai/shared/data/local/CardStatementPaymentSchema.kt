package com.pennywiseai.shared.data.local

internal val CARD_STATEMENT_PAYMENT_SCHEMA = listOf(
    "CREATE TABLE IF NOT EXISTS shared_card_statement_payments (" +
        "transaction_id INTEGER NOT NULL PRIMARY KEY, card_id INTEGER NOT NULL, statement_date_epoch_millis INTEGER NOT NULL, " +
        "amount_minor INTEGER NOT NULL, currency TEXT NOT NULL, counterpart_transaction_id INTEGER, " +
        "FOREIGN KEY(transaction_id) REFERENCES shared_transactions(id) ON UPDATE NO ACTION ON DELETE CASCADE, " +
        "FOREIGN KEY(card_id) REFERENCES shared_cards(id) ON UPDATE NO ACTION ON DELETE CASCADE, " +
        "FOREIGN KEY(counterpart_transaction_id) REFERENCES shared_transactions(id) ON UPDATE NO ACTION ON DELETE SET NULL)",
    "CREATE INDEX IF NOT EXISTS index_shared_card_statement_payments_card_id ON shared_card_statement_payments(card_id)",
    "CREATE UNIQUE INDEX IF NOT EXISTS index_shared_card_statement_payments_counterpart_transaction_id " +
        "ON shared_card_statement_payments(counterpart_transaction_id)"
)
