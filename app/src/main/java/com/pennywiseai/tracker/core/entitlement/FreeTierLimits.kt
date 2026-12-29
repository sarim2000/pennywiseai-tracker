package com.pennywiseai.tracker.core.entitlement

/**
 * Free-tier quotas for Pro-gated features. Constants only — feature modules
 * read these and combine with [ProEntitlement.isProEntitled] to decide
 * whether to render the upgrade prompt.
 *
 * Keeping these in a single file makes it cheap to audit "what does the
 * free tier actually offer" and easy to tune limits without hunting
 * through feature code.
 */
object FreeTierLimits {

    /** Max rules a free user can create. Pro = unlimited. */
    const val MAX_RULES = 3

    /** Max PDF statement imports per calendar month for free users. Pro = unlimited. */
    const val MAX_STATEMENT_IMPORTS_PER_MONTH = 1

    /** Max rows a free user can export to CSV per calendar month. Pro = unlimited. */
    const val MAX_CSV_EXPORT_ROWS_PER_MONTH = 100

    /** Max recurring transaction templates a free user can create. Pro = unlimited. (#706) */
    const val MAX_RECURRING_TEMPLATES = 1

    /**
     * Max active goals (not Archived, not Reached) a free user can have when
     * creating a new one. Pro = unlimited; a lapse never hides or locks goals. (#914)
     */
    const val MAX_ACTIVE_GOALS = 1

    /**
     * Profiles a free user can have when adding one: Personal, Business and one of their own.
     * Pro = unlimited; a lapse never hides or locks a profile.
     */
    const val MAX_PROFILES = 3
}
