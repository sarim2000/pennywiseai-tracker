package com.pennywiseai.tracker.data.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.pennywiseai.core.dates.LocalDate
import com.pennywiseai.core.dates.LocalDateTime
import com.pennywiseai.core.dates.currentDateTime
import com.pennywiseai.core.decimal.Decimal
import com.pennywiseai.tracker.domain.model.BudgetScope
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

@Entity(
    tableName = "budgets",
    indices = [
        Index(value = ["name"]),
        Index(value = ["is_active"])
    ]
)
@Serializable
data class BudgetEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "name")
    val name: String,

    @ColumnInfo(name = "limit_amount")
    @Contextual
    val limitAmount: Decimal,

    @ColumnInfo(name = "period_type")
    val periodType: BudgetPeriodType,

    @ColumnInfo(name = "start_date")
    @Contextual
    val startDate: LocalDate,

    @ColumnInfo(name = "end_date")
    @Contextual
    val endDate: LocalDate,

    /**
     * Anchor day-of-week (1=Mon..7=Sun, ISO) for a
     * WEEKLY budget. Null for other period types. Read-time resolver uses
     * this to roll the [startDate, endDate] window forward automatically each
     * week — no DB writes needed.
     */
    @ColumnInfo(name = "weekday_anchor")
    val weekStartDay: Int? = null,

    /**
     * Anchor day-of-month (1..31) for a MONTHLY budget. Null for other
     * period types. Read-time resolver uses this to roll the
     * [startDate, endDate] window forward automatically each cycle. Clamped
     * to the month's length so a budget with startDay=31 in February
     * resolves to Feb 28/29.
     */
    @ColumnInfo(name = "month_anchor")
    val monthStartDay: Int? = null,

    @ColumnInfo(name = "currency", defaultValue = "INR")
    val currency: String = "INR",

    @ColumnInfo(name = "is_active", defaultValue = "1")
    val isActive: Boolean = true,

    @ColumnInfo(name = "include_all_categories", defaultValue = "0")
    val includeAllCategories: Boolean = false,

    @ColumnInfo(name = "color", defaultValue = "#1565C0")
    val color: String = "#1565C0",

    @ColumnInfo(name = "group_type", defaultValue = "LIMIT")
    val groupType: BudgetGroupType = BudgetGroupType.LIMIT,

    @ColumnInfo(name = "display_order", defaultValue = "0")
    val displayOrder: Int = 0,

    @ColumnInfo(name = "created_at")
    @Contextual
    val createdAt: LocalDateTime = currentDateTime(),

    @ColumnInfo(name = "updated_at")
    @Contextual
    val updatedAt: LocalDateTime = currentDateTime(),

    /**
     * A weekly or monthly LIMIT budget only: what was left of (or spent past) the
     * last period's limit carries into this one, at most one limit either way.
     */
    @ColumnInfo(name = "rollover_enabled", defaultValue = "0")
    val rolloverEnabled: Boolean = false,

    /**
     * The day rollover was turned on, or last restarted by a change of currency or
     * period. The period holding this day carries nothing in. Null while it's off.
     */
    @ColumnInfo(name = "rollover_since", defaultValue = "NULL")
    @Contextual
    val rolloverSince: LocalDate? = null,

    /** Only this profile's spending counts; null for every profile. See [scope]. */
    @ColumnInfo(name = "scope_profile_id", defaultValue = "NULL")
    val scopeProfileId: Long? = null,

    /** Only spending from these accounts and cards counts, by account key; null for all of them. See [scope]. */
    @ColumnInfo(name = "scope_accounts", defaultValue = "NULL")
    val scopeAccounts: Set<String>? = null
) {
    val scope: BudgetScope get() = BudgetScope(scopeProfileId, scopeAccounts)

    fun withScope(scope: BudgetScope) = copy(scopeProfileId = scope.profileId, scopeAccounts = scope.accountKeys)
}

@Serializable
enum class BudgetPeriodType {
    WEEKLY,
    MONTHLY,
    CUSTOM
}

@Serializable
enum class BudgetGroupType {
    LIMIT,
    TARGET,
    EXPECTED
}
