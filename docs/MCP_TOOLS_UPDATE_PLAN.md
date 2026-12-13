# MCP Tools & AI Access — Follow-Up Update Specification

> **Status:** Section 2 (`search_transactions`, `spending_summary`, `list_accounts`, `list_subscriptions`) is **implemented** (5 tools total). Section 3 (`get_financial_brain`) was **intentionally excluded** and not implemented.
>
> **How to use this file:** Reference specification for updating the PennyWise MCP server (`relay/`) and Android tool execution (`aiaccess/`).

---

## Prompt for the Next AI Session

> Read `CLAUDE.md`, `docs/ai-access.md`, `docs/AI_DEVELOPER_GUIDE.md`, and this specification (`docs/MCP_TOOLS_UPDATE_PLAN.md`), then inspect `relay/src/tools.ts`, `app/src/main/java/com/pennywiseai/tracker/aiaccess/AiTools.kt`, `AiToolLogic.kt`, `AiToolLogicTest.kt`, and `relay/test/relay.test.ts`.
>
> Implement the planned MCP tool updates below cleanly and without tool-bloat (**6 tools total**):
> 1. Fix the existing gaps and bugs in `search_transactions`, `spending_summary`, `list_accounts`, and `list_subscriptions` (0 new tools added for these).
> 2. Add **exactly 1** new read-only tool — `get_financial_brain` — that exposes the Financial Brain health snapshot and optionally runs the *"Can I buy this?"* purchase eligibility solver when `purchase_amount` is provided.
> 3. Keep all strict ADR 0002 privacy rules intact (currency-tagged amounts, never sum across currencies, masked accounts only, zero raw SMS text, read-only tools only, exclude `excludedFromAnalytics` and `TrackingOnlyAccountsStore` / `IgnoredAccountsStore` accounts by default).
> 4. Update `AiToolLogicTest.kt`, `relay/test/relay.test.ts`, and `docs/ai-access.md`, then verify with `./init.sh app` and `cd relay && npm test`.

---

## 1. Design Rationale: Why 6 Tools (Not 10+)

Currently, the MCP server exposes **5 tools**:
1. `search_transactions`
2. `spending_summary`
3. `list_accounts`
4. `list_subscriptions`
5. `get_financial_plan`

Much of the fork's new functionality is **already supported** in these 5 tools:
- `search_transactions` already supports `tag` (`NEEDS`/`WANTS` & custom tags), geo-proximity (`latitude`, `longitude`, `radius_meters`), `include_excluded`, `net_amount` & `linked_offset`, and hides `TrackingOnlyAccountsStore` / `IgnoredAccountsStore` accounts by default.
- `spending_summary` already supports `group_by = "tag"`, `type = "INVESTMENT"`, `TransactionLinkRepository` net offsets, and `BudgetImpactType.DEDUCT_SPENT` refunds.
- `get_financial_plan` already exposes active budgets, savings goals, and active personal loans.

**Why avoid adding lots of new tools:** Adding separate tools for tags, locations, groups, sinking funds, wants wallet, runway, and purchase checks would push the tool count to 10–12+, increasing model hesitation and mis-routing. Instead:
- **Fix real accuracy & discoverability gaps inside the existing 4 tools** (adds **0** tools).
- **Add 1 parameterized tool (`get_financial_brain`)** for the genuinely separate **Financial Brain** subsystem—bringing the total to **6 well-scoped tools**.
- **Keep out of MCP:** Backup/Beancount/Security/Automation settings (local operations) and raw SMS text (strictly prohibited by ADR 0002).

---

## 2. Updates to Existing Tools (No New Tools Added)

### A. `search_transactions`
**Files:** `relay/src/tools.ts`, `AiTools.kt`, `AiToolLogic.kt`
1. **Bugfix — match `description` in `query`:** `relay/src/tools.ts` already documents `query` as *"Words to match in the merchant or description"*, but `AiToolLogic.searchTransactions` currently only checks `t.merchantName.lowercase().contains(q)`. Update it to match `(t.merchantName.lowercase().contains(q) || t.description?.lowercase()?.contains(q) == true)` (check both `merchantName` and `description`).
2. **Expose Transaction Splits & Lent Split-Bill Shares:**
   - Currently `AiTools.inRange` loads plain `TransactionEntity` rows without `TransactionSplitDao` (`TransactionWithSplits`).
   - Load splits for matched transactions (`TransactionSplitDao`) and emit `splits: [{ category, amount: {amount, currency} }]` when a transaction has splits.
   - Emit `lent_shares_total` and `your_share` (using `TransactionEntity.countedAmount(...)`) when `lentSharesTotal > 0` so AI sums over `search_transactions` align with `spending_summary` (`.forTotals()`).
3. **Transaction Groups & Profiles:**
   - Add optional `group` (`string`: group name) and `profile` (`string`: profile name, e.g. `Personal`, `Business`) filter parameters in `relay/src/tools.ts` and `AiToolLogic.searchTransactions`.
   - Include `group` and `profile` string fields on returned transactions when present (`groupMap`, `profileMap` resolved from `TransactionGroupDao` / `ProfileDao`).

### B. `spending_summary`
**Files:** `relay/src/tools.ts`, `AiTools.kt`, `AiToolLogic.kt`
1. **Bugfix — Split-Category Attribution:**
   - Currently `AiToolLogic.spendingSummary` groups by `t.category` only. A split transaction (e.g., ₹3,000 Electronics + ₹2,000 Groceries) is 100% attributed to the parent transaction's `category`.
   - Load `TransactionSplitEntity` rows for the range (mirroring `TransactionWithSplits.getAmountByCategory` + `linkedSummary` proportional scaling) so `group_by = "category"` and `group_by = "month_category"` attribute each split slice to its true split category.
2. **Transaction Groups & Extra Filters:**
   - Add `"group"` to `group_by` enum (`["category", "merchant", "month", "day", "account", "month_category", "tag", "group"]`) so users can ask *"Break down my spending by transaction group"* (e.g., Goa Trip, Wedding).
   - Add optional filters: `tag` (string), `category` (string), `group` (string), and `profile` (string) so users can ask *"What did I spend on Food in my Goa Trip group?"* or *"How much Business spending did I have this quarter?"*.

### C. `list_accounts`
**Files:** `relay/src/tools.ts`, `AiTools.kt`, `AiToolLogic.kt`
1. **Include Account Alias, Profile & Card Statement Day:**
   - Emit `alias` when `b.alias` is non-blank (keep `account` masked as `"Bank ••1234"`).
   - Emit `profile` name (from `ProfileDao` via `b.profileId`).
   - Emit `statement_day` when `b.isCreditCard && b.statementDay != null`.
2. **Optional `include_tracking_only` Flag:**
   - Add optional `include_tracking_only` (`boolean`, default `false`) parameter so users can inspect tracking-only accounts when they explicitly ask, while keeping them excluded by default (`TrackingOnlyAccountsStore`). Also emit `tracking_only: true` on those entries when `include_tracking_only = true`.

### D. `list_subscriptions`
**Files:** `relay/src/tools.ts`, `AiTools.kt`, `AiToolLogic.kt`
1. **Include Manual Recurring Templates (`RecurringTransactionEntity`):**
   - Currently reads only `SubscriptionRepository.getActiveSubscriptions()`, missing manual recurring templates from `RecurringTransactionRepository` (which `SafeToSpend` and `FinancialBrain` already count as upcoming bills).
   - Merge active `RecurringTransactionEntity` templates into `subscriptions[]` with a `source` field (`"subscription"` vs `"recurring_template"`), billing frequency/next due date, amount/currency, and category.

---

## 3. One New Tool: `get_financial_brain`

**Why its own tool:** Financial Brain (`domain/finbrain/`, `data/finbrain/FinancialBrainRepository`) is a major independent pillar of the fork with no presence in `get_financial_plan` (which only holds Budgets, Goals, and Loans). Keeping Financial Brain + Purchase Eligibility combined into **one parameterized tool** prevents tool sprawl while enabling rich questions like *"How is my Wants Wallet?"*, *"Am I in Wants debt?"*, *"What is my Emergency Runway and Idle Cash?"*, and *"Can I afford a ₹80,000 laptop or ₹12L car?"*.

### Schema (`relay/src/tools.ts`)
- **Name:** `get_financial_brain`
- **Title:** `Get Financial Brain & affordability`
- **Annotations:** `readOnly` (`readOnlyHint: true, destructiveHint: false, idempotentHint: true, openWorldHint: false`)
- **Optional Input Properties:**
  - `purchase_amount` (`number`, minimum `0`): *"Optional item price (in the user's working currency) to run a 'Can I buy this?' affordability check."*
  - `purchase_kind` (`string`, enum `["WANT_GENERAL", "ESSENTIAL_NEED", "VEHICLE", "HOME"]`, default `"WANT_GENERAL"`): *"Kind of purchase when purchase_amount is given: discretionary want, essential need, vehicle (20-4-10 rule), or home (30-30-3 rule)."*
  - `monthly_wants_cut` (`number`, minimum `0`): *"Optional monthly Wants spending reduction to simulate in a what-if check (for WANT_GENERAL)."*
  - `use_accelerated_70` (`boolean`, default `false`): *"When true, simulates redirecting 70% of Needs underspending toward Wants (savings compromise)."*
  - `target_months` (`integer`, minimum `1`, maximum `120`): *"Optional target wait in months to solve for the required monthly Wants cut."*

### Android Execution & Output (`AiTools.kt` + `AiToolLogic.kt`)
Inject `FinancialBrainRepository` into `AiTools`:
1. If `!profile.enabled` or `!snapshot.hasSufficientProfile`: return `{ enabled: false, profile_complete: false, message: "..." }` gracefully without erroring.
2. Otherwise return structured, currency-tagged JSON (using `snapshot.currency`):
   - `enabled`, `budgeting_model`, `target_ratios` (`needs_pct`, `wants_pct`, `investments_pct`)
   - `baseline_24m`: `avg_income`, `avg_needs`, `avg_wants`, `avg_investments`, `actual_ratios`, `habit_status`
   - `wants_wallet`: `balance`, `rollover_cap`, `monthly_accrual`, `in_debt`, plus `debt_recovery` (if `currentWallet < 0`: `months_to_clear`, `recommended_monthly_cap`, `top_want_drivers`)
   - `emergency_runway`: `months`, `target_months: 7.0`, `critical_months: 3.0`, `required_fund`, `liquid_cash`, `upcoming_bills_reserved`, `spendable_cash`
   - `idle_cash`: `excess_above_floor`, `reserved_cash`
   - `sinking_funds`: list of `{ name, bucket, total_cost, interval_months, monthly_reserve }` + `monthly_sinking_needs` / `monthly_sinking_wants`
   - `wealth_compass`: `equity_pct`, `debt_pct`, `fire_25x`, `fire_30x`, `flat_sip_years`, `step_up_10_sip_years`
   - `purchase_eligibility` (included **only** when `purchase_amount > 0`): output of `PurchaseEligibilitySolver.evaluate(...)` (status, wait months, Gate A/B breakdown or `20-4-10`/`30-30-3` checks, max safe budget, work-days cost) + `what_if` (if what-if args or `target_months` provided, via `PurchaseEligibilitySolver.evaluateWhatIf(...)`).
3. **Demo Mode safety note:** Ensure `FinancialBrainRepository` snapshot reflects live DB when not in demo mode (note `AiTools` runs against real repositories or document Demo Mode behavior consistently).

---

## 4. Verification & Docs Checklist for That Follow-Up

1. **`app/src/test/java/com/pennywiseai/tracker/aiaccess/AiToolLogicTest.kt`**:
   - Test `search_transactions` matching `description`, split breakdown + `lent_shares_total`, and `group`/`profile` filters.
   - Test `spending_summary` split-category attribution, `group_by = "group"`, and `tag`/`category`/`group`/`profile` filters.
   - Test `list_accounts` `alias`, `profile`, `statement_day`, and `include_tracking_only`.
   - Test `list_subscriptions` merging `RecurringTransactionEntity` templates.
   - Test `AiToolLogic.financialBrain(...)` with & without `purchase_amount` and `what_if`.
2. **`relay/test/relay.test.ts`**:
   - Assert `tools/list` includes `get_financial_brain` (6 tools total) and `tools/call` forwards arguments cleanly.
3. **`docs/ai-access.md`**:
   - Update *"What AI apps can and can't see"* to mention splits, transaction groups, profiles, recurring templates, and Financial Brain / purchase checks.
4. **Gates**: Run `./init.sh app` and `cd relay && npm test`.
