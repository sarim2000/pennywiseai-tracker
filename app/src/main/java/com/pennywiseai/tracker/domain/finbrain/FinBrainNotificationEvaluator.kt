package com.pennywiseai.tracker.domain.finbrain

import java.time.YearMonth

enum class FinBrainAlertSeverity {
    CRITICAL,
    ADVISORY
}

object FinBrainAlertKeys {
    const val CRIT_RUNWAY_REDLINE_3M = "CRIT_RUNWAY_REDLINE_3M"
    const val CRIT_RUNWAY_BELOW_7M = "CRIT_RUNWAY_BELOW_7M"
    const val CRIT_FIXED_COST_65 = "CRIT_FIXED_COST_65"
    const val CRIT_WANTS_DEBT_BREACH = "CRIT_WANTS_DEBT_BREACH"
    const val CRIT_CEILING_HOUSING = "CRIT_CEILING_HOUSING"
    const val CRIT_CEILING_DEBT_EMI = "CRIT_CEILING_DEBT_EMI"

    const val ADV_MID_MONTH_WANTS = "ADV_MID_MONTH_WANTS"
    const val ADV_UNDER_INVESTING = "ADV_UNDER_INVESTING"
    const val ADV_IDLE_CASH = "ADV_IDLE_CASH"
    const val ADV_POSITIVE_MILESTONE = "ADV_POSITIVE_MILESTONE"
    const val ADV_SCORECARD = "ADV_SCORECARD"
}

data class FinBrainAlertCandidate(
    val ruleKey: String,
    val severity: FinBrainAlertSeverity,
    val title: String,
    val body: String,
    val notificationId: Int
)

object FinBrainNotificationEvaluator {

    fun evaluateCriticalImmediate(
        snapshot: FinBrainSnapshot,
        isDemoMode: Boolean,
        cooldownsByRule: Map<String, String>,
        formatAmount: (Double) -> String
    ): List<FinBrainAlertCandidate> {
        val profile = snapshot.profile
        if (isDemoMode || !profile.enabled || !profile.isProfileComplete || !profile.alerts.criticalEnabled) {
            return emptyList()
        }
        val monthKey = YearMonth.from(snapshot.asOfDate).toString()
        val alerts = mutableListOf<FinBrainAlertCandidate>()

        fun notOnCooldown(ruleKey: String): Boolean = cooldownsByRule[ruleKey] != monthKey

        val runway = snapshot.health.emergencyRunwayMonths
        if (snapshot.baseline.avgNeeds > 0.0) {
            if (runway < FinBrainConstants.EMERGENCY_RUNWAY_CRITICAL_MONTHS) {
                if (notOnCooldown(FinBrainAlertKeys.CRIT_RUNWAY_REDLINE_3M)) {
                    alerts += FinBrainAlertCandidate(
                        ruleKey = FinBrainAlertKeys.CRIT_RUNWAY_REDLINE_3M,
                        severity = FinBrainAlertSeverity.CRITICAL,
                        title = "Emergency Runway Critical (${String.format("%.1f", runway)} mo)",
                        body = "Your liquid cash covers only ${String.format("%.1f", runway)} months of Needs (below the 3.0-month red line; target is ${formatAmount(snapshot.health.requiredEmergencyFund)}).",
                        notificationId = -2101
                    )
                }
            } else if (runway < FinBrainConstants.EMERGENCY_RUNWAY_TARGET_MONTHS && notOnCooldown(FinBrainAlertKeys.CRIT_RUNWAY_BELOW_7M)) {
                val deficit = (snapshot.health.requiredEmergencyFund - (profile.liquidCash ?: 0.0)).coerceAtLeast(0.0)
                alerts += FinBrainAlertCandidate(
                    ruleKey = FinBrainAlertKeys.CRIT_RUNWAY_BELOW_7M,
                    severity = FinBrainAlertSeverity.CRITICAL,
                    title = "Emergency Runway Below 7 Months",
                    body = "Runway is ${String.format("%.1f", runway)} / 7.0 months (${formatAmount(deficit)} short of full safety buffer).",
                    notificationId = -2102
                )
            }
        }

        if (snapshot.baseline.avgIncome > 0.0 &&
            snapshot.health.fixedCostRatio > FinBrainConstants.FIXED_COST_WARNING_MAX &&
            notOnCooldown(FinBrainAlertKeys.CRIT_FIXED_COST_65)
        ) {
            val pct = (snapshot.health.fixedCostRatio * 100).toInt()
            val over = (snapshot.baseline.avgNeeds - snapshot.baseline.avgIncome * FinBrainConstants.FIXED_COST_WARNING_MAX).coerceAtLeast(0.0)
            alerts += FinBrainAlertCandidate(
                ruleKey = FinBrainAlertKeys.CRIT_FIXED_COST_65,
                severity = FinBrainAlertSeverity.CRITICAL,
                title = "Fixed Costs Out of Control ($pct%)",
                body = "Essential Needs take $pct% of net income (${formatAmount(over)}/mo over the 65% ceiling).",
                notificationId = -2103
            )
        }

        val currentWants = snapshot.currentMonthAggregate.wants
        val wallet = snapshot.walletHistory.currentWallet
        if (wallet < -0.01 &&
            snapshot.effectiveWants50 > 0.0 &&
            currentWants > snapshot.effectiveWants50 &&
            notOnCooldown(FinBrainAlertKeys.CRIT_WANTS_DEBT_BREACH)
        ) {
            alerts += FinBrainAlertCandidate(
                ruleKey = FinBrainAlertKeys.CRIT_WANTS_DEBT_BREACH,
                severity = FinBrainAlertSeverity.CRITICAL,
                title = "Wants Debt Alert (${formatAmount(-wallet)})",
                body = "Monthly Wants (${formatAmount(currentWants)}) exceeded your ${formatAmount(snapshot.effectiveWants50)} allowance. Wants Wallet debt is now ${formatAmount(-wallet)}.",
                notificationId = -2104
            )
        }

        return alerts
    }

    fun evaluateScheduledAdvisory(
        snapshot: FinBrainSnapshot,
        isDemoMode: Boolean,
        cooldownsByRule: Map<String, String>,
        formatAmount: (Double) -> String
    ): List<FinBrainAlertCandidate> {
        val profile = snapshot.profile
        if (isDemoMode || !profile.enabled || !profile.isProfileComplete) {
            return emptyList()
        }
        val date = snapshot.asOfDate
        val currentMonth = YearMonth.from(date)
        val monthKey = currentMonth.toString()
        val alerts = mutableListOf<FinBrainAlertCandidate>()

        fun notOnCooldown(ruleKey: String): Boolean = cooldownsByRule[ruleKey] != monthKey

        // 1st-of-month scorecard (days 1..3 for the newly completed prior calendar month)
        if (profile.alerts.scorecardEnabled &&
            date.dayOfMonth in 1..3 &&
            notOnCooldown(FinBrainAlertKeys.ADV_SCORECARD)
        ) {
            val prevMonth = currentMonth.minusMonths(1)
            val prevStep = snapshot.walletHistory.monthlySteps.firstOrNull { it.month == prevMonth }
            if (prevStep != null) {
                val walletText = if (prevStep.endingWallet >= 0.0) {
                    "Wants reserve: ${formatAmount(prevStep.endingWallet)}"
                } else {
                    "Wants debt: ${formatAmount(-prevStep.endingWallet)}"
                }
                alerts += FinBrainAlertCandidate(
                    ruleKey = FinBrainAlertKeys.ADV_SCORECARD,
                    severity = FinBrainAlertSeverity.ADVISORY,
                    title = "${prevMonth.month.name.lowercase().replaceFirstChar { it.uppercase() }} Financial Scorecard",
                    body = "Runway ${String.format("%.1f", snapshot.health.emergencyRunwayMonths)}/7.0 mo · $walletText · Tap to review.",
                    notificationId = -2201
                )
            }
        }

        // Mid-month & ongoing advisory checks (day >= 15)
        if (date.dayOfMonth >= 15) {
            if (profile.alerts.midMonthEnabled && notOnCooldown(FinBrainAlertKeys.ADV_MID_MONTH_WANTS)) {
                val allowance = snapshot.effectiveWants50
                val consumed = snapshot.currentMonthAggregate.wants
                if (allowance > 0.0 && consumed >= 0.75 * allowance) {
                    val remaining = (allowance - consumed).coerceAtLeast(0.0)
                    val pct = ((consumed / allowance) * 100).toInt()
                    alerts += FinBrainAlertCandidate(
                        ruleKey = FinBrainAlertKeys.ADV_MID_MONTH_WANTS,
                        severity = FinBrainAlertSeverity.ADVISORY,
                        title = "Mid-Month Wants Pacing ($pct% Used)",
                        body = "You have used ${formatAmount(consumed)} of your ${formatAmount(allowance)} monthly Wants allowance (${formatAmount(remaining)} left guilt-free).",
                        notificationId = -2202
                    )
                }
            }

            if (profile.alerts.midMonthEnabled && notOnCooldown(FinBrainAlertKeys.ADV_UNDER_INVESTING)) {
                val targetInv = snapshot.baseInvestmentsTarget
                val actualInv = snapshot.baseline.avgInvestments
                val curInv = snapshot.currentMonthAggregate.investments
                val gap = (targetInv - maxOf(actualInv, curInv)).coerceAtLeast(0.0)
                if (targetInv > 0.0 && gap >= targetInv * 0.25) {
                    alerts += FinBrainAlertCandidate(
                        ruleKey = FinBrainAlertKeys.ADV_UNDER_INVESTING,
                        severity = FinBrainAlertSeverity.ADVISORY,
                        title = "Investment Pacing Shortfall",
                        body = "You are ${formatAmount(gap)} behind your ${formatAmount(targetInv)}/mo target investment allocation.",
                        notificationId = -2203
                    )
                }
            }

            if (profile.alerts.idleCashEnabled &&
                snapshot.idleCash.shouldAlert &&
                notOnCooldown(FinBrainAlertKeys.ADV_IDLE_CASH)
            ) {
                alerts += FinBrainAlertCandidate(
                    ruleKey = FinBrainAlertKeys.ADV_IDLE_CASH,
                    severity = FinBrainAlertSeverity.ADVISORY,
                    title = "Extra Idle Cash Available",
                    body = "${formatAmount(snapshot.idleCash.idleCash)} sits above your 7-month safety runway + Wants Wallet and can be invested safely.",
                    notificationId = -2204
                )
            }

            if (profile.alerts.positiveEnabled && notOnCooldown(FinBrainAlertKeys.ADV_POSITIVE_MILESTONE)) {
                val debtClearedThisMonth = snapshot.walletHistory.lastDebtClearedMonth == currentMonth
                val allowance = snapshot.effectiveWants50
                val consumed = snapshot.currentMonthAggregate.wants
                when {
                    debtClearedThisMonth -> {
                        alerts += FinBrainAlertCandidate(
                            ruleKey = FinBrainAlertKeys.ADV_POSITIVE_MILESTONE,
                            severity = FinBrainAlertSeverity.ADVISORY,
                            title = "Wants Debt Cleared!",
                            body = "Your Wants Wallet is back in the green (${formatAmount(snapshot.walletHistory.currentWallet)} reserve). Nice discipline!",
                            notificationId = -2205
                        )
                    }
                    allowance > 0.0 && consumed <= 0.40 * allowance && snapshot.walletHistory.currentWallet >= 0.0 -> {
                        val saved = allowance - consumed
                        alerts += FinBrainAlertCandidate(
                            ruleKey = FinBrainAlertKeys.ADV_POSITIVE_MILESTONE,
                            severity = FinBrainAlertSeverity.ADVISORY,
                            title = "Strong Wants Pacing This Month",
                            body = "Only ${formatAmount(consumed)} spent on Wants so far — ${formatAmount(saved)} remaining in this month's guilt-free allowance.",
                            notificationId = -2205
                        )
                    }
                }
            }
        }

        return alerts
    }
}
