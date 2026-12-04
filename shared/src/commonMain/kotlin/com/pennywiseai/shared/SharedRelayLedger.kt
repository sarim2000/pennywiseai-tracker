package com.pennywiseai.shared

import com.pennywiseai.shared.data.local.entity.SharedMerchantAliasEntity

/** The transaction and label data required to answer a read-only relay request for one profile. */
data class SharedRelayLedger(
    val transactions: List<SharedRecentTransactionItem>,
    val categories: List<SharedCategoryItem>,
    val aliases: List<SharedMerchantAliasEntity>,
    val tags: List<SharedRelayTagMatches>
)

data class SharedRelayTagMatches(val tagName: String, val transactionIds: List<Long>)
