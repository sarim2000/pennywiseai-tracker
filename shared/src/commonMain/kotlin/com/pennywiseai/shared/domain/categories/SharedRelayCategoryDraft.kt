package com.pennywiseai.shared.domain.categories

import com.pennywiseai.shared.data.SharedLedgerScope
import com.pennywiseai.shared.data.SharedProfileSelection
import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity

/** Immutable ledger snapshot behind a locally reviewed category creation. */
class SharedRelayCategoryDraft internal constructor(
    val name: String,
    val isIncome: Boolean,
    internal val scope: SharedLedgerScope,
    internal val selection: SharedProfileSelection,
    internal val existing: SharedCategoryEntity?
) {
    val alreadyExists: Boolean get() = existing != null
}

enum class SharedRelayCategoryWriteResult {
    CREATED,
    UNCHANGED,
    STALE
}

/** Throw inside the Room transaction so an authorization revoked during insertion rolls back. */
internal class RelayCategoryAuthorizationExpired : IllegalStateException()
