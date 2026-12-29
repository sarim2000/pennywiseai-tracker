package com.pennywiseai.tracker.data.ledger

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.utils.CurrencyFormatter

/** The account's currency, read from this (newest) row: see [CurrencyFormatter.resolveAccountCurrency]. */
val AccountBalanceEntity.resolvedCurrency: String
    get() = CurrencyFormatter.resolveAccountCurrency(sourceType, currency, bankName, currencyChosen)
