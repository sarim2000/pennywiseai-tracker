package com.pennywiseai.shared.domain.merchants

import com.pennywiseai.shared.data.SharedLedgerScope
import com.pennywiseai.shared.data.SharedProfileSelection
import com.pennywiseai.shared.data.local.entity.SharedMerchantAliasEntity

data class SharedRelayMerchantAliasChange(val merchant: String, val alias: String)

data class SharedRelayMerchantAliasReviewItem(val merchant: String, val previousAlias: String?, val alias: String?)

/** The display names reviewed on the phone and their immutable ledger snapshot. */
class SharedRelayMerchantAliasDraft internal constructor(
    internal val entries: List<SharedRelayMerchantAliasEntry>,
    internal val scope: SharedLedgerScope,
    internal val selection: SharedProfileSelection
) {
    val changes: List<SharedRelayMerchantAliasReviewItem> get() = entries.map { it.review }
}

enum class SharedRelayMerchantAliasWriteResult {
    APPLIED,
    UNCHANGED,
    STALE
}

internal data class SharedRelayMerchantAliasEntry(
    val key: String,
    val review: SharedRelayMerchantAliasReviewItem,
    val previous: SharedMerchantAliasEntity?
)

internal data class RelayMerchantAliasInput(val key: String, val merchant: String, val alias: String?)

internal fun validateRelayMerchantAliasChanges(changes: List<SharedRelayMerchantAliasChange>): List<RelayMerchantAliasInput> {
    require(changes.size in 1..20) { "Give between one and 20 merchant aliases." }
    val keys = mutableSetOf<String>()
    return changes.map { change ->
        require(change.merchant.length <= 100 && change.alias.length <= 100 &&
            change.merchant.none { it.isISOControl() } && change.alias.none { it.isISOControl() }) {
            "Each merchant and alias must be text of up to 100 characters."
        }
        val merchant = change.merchant.trim()
        val key = MerchantAliasNames.key(merchant)
        require(key.isNotEmpty() && keys.add(key)) { "Each merchant must have a unique name in this batch." }
        val alias = change.alias.takeUnless { it.isEmpty() }?.let {
            requireNotNull(MerchantAliasNames.validatedAlias(it)) { "Give a display name or an empty value to remove it." }
        }
        RelayMerchantAliasInput(key, merchant, alias)
    }
}

/** Throw inside the Room transaction to roll back a batch if authorization expires during its write. */
internal class RelayMerchantAliasAuthorizationExpired : IllegalStateException()
