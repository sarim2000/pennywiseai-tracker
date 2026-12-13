# PennyWise Financial Brain — Reference & Formulas

> Complete technical & user guide for **Financial Brain**: every model, constant, formula, screen section, and background check implemented in the app.

---

## 1. Core Philosophy & Strict Privacy Boundary

- **3-Bucket System**: Every expense belongs strictly to **Needs** or **Wants** (never both), and investments belong to **Investments**.
- **On-Device Execution**: All financial calculations, projections, Debt Recovery plans, and eligibility checks run locally on-device using Room transactions and Preferences DataStore.
- **Zero Financial Data Leaves the Device**: When internet permission/connectivity is available, Financial Brain may fetch **only public macro context**—currency exchange rates and public cost-of-living index (COLI / city tier benchmarks, such as Numbeo city tiers)—and **never** transmits your income, balances, transactions, merchants, or goals.
- **Offline-First & Permission-Safe**: If offline or location permission is denied, Financial Brain falls back seamlessly to built-in city tiers (`Tier 1 Metro`, `Tier 2`, `Tier 3`), manual city override, and bundled FX conversion rates.

---

## 2. How Transactions Are Classified

**File:** `domain/finbrain/TransactionClassifier.kt`

1. **Mandatory Needs / Wants Tag**: Each expense transaction resolves its bucket (`NEEDS` or `WANTS`) from its mandatory `TransactionEntity.bucket` tag (with category fallback only for legacy unmigrated rows).
2. **Net-Out Reimbursements**: Refunds/reimbursements reduce spent amounts in their bucket rather than inflating income.
3. **Recurring vs. One-Time Smoothing**:
   - Trailing baseline window: **`TRAILING_MONTHS_BASELINE = 24` months** (`FinBrainConstants`).
   - Within the window, recurring expenses (`isRecurring = true` / linked recurring rules) stay in full, while **isolated non-recurring spikes** are filtered using `computeIsolatedSpikeAverage`:
     - Applies when window has `>= 4` months.
     - A non-recurring month is treated as an isolated spike if it exceeds `max(0.35 * avgIncome, 2.5 * medianNonRecurringSpend)` and occurs in `<= 25%` of observed months.
     - Those isolated one-time spikes (e.g., an annual flight or laptop replacement) are amortized/smoothed so a single yearly spike does not permanently inflate your baseline Needs or Wants run-rate.
4. **Upcoming Unpaid Bills Reservation (`FinancialBrainRepository.kt`)**:
   - Reuses `SafeToSpend.billsFrom` and `SafeToSpend.billsInWindow` + active `RecurringTransactionEntity` schedules from `asOfDate` to the end of the current month.
   - Total unpaid recurring bills remaining this month are subtracted from liquid cash before checking purchase affordability or Idle Cash (`spendableLiquidCash = (liquidCash - upcomingBills).coerceAtLeast(0.0)`).

---

## 3. Budgeting Models (`BudgetingModelCatalog.kt`)

Financial Brain supports five Budgeting Models in **Financial Brain Settings** (in this order):

### A. Auto-Adaptive Profile (`AUTO_ADAPTIVE`, Default)
Starts at `50% Needs / 30% Wants / 20% Investments` and dynamically adapts across three research-backed dimensions (converting your monthly net income to INR PPP equivalent via `inrPerCurrencyUnit`):

1. **Cost of Living (City Tier / Numbeo COLI)**:
   - Adjusts essential Needs share upward in expensive Tier-1 metros / high-COLI cities (and downward in lower-cost Tier-2/Tier-3 cities), rebalancing Wants/Investments proportionally.
2. **Franco Modigliani's Life-Cycle Hypothesis (LCH — Age)**:
   - Uses your age from Date of Birth to reflect lifetime consumption smoothing:
     - **Early Career (`< 30`)**: Slightly lower fixed Needs overhead, higher wealth-compounding capacity.
     - **Peak Family & Responsibility (`30–49`)**: Higher essential Needs allowance with steady wealth accumulation.
     - **Pre-Retirement (`50–59`)**: Peak savings/investment push before retirement.
     - **Retirement (`60+`)**: Higher essential security & healthcare Needs share, lower forced equity accumulation pressure.
3. **Smooth PPP-Adjusted Engel's Law Curve**:
   - As real income rises, the fraction needed for basic survival (*Engel's Law*) drops while surplus capacity grows.
   - Applied smoothly on a logarithmic scale between `ENGEL_LOW_INR = 15,000/mo` and `ENGEL_HIGH_INR = 600,000/mo` so there are no sudden cliff jumps.
   - Guardrail: Post-normalization Investments floor **`MIN_INV = 12%`** (`0.12`).

### B. 50 / 20 / 30 Aggressive Wealth / FIRE (`FIRE_50_20_30`)
Wealth-first split inverting Wants and Investments to compound faster:
- **Needs**: `50%`
- **Wants**: `20%`
- **Investments**: `30%`

### C. The 60% Solution (60 / 20 / 20) — Richard Jenkins' Framework (`SIXTY_PCT_SOLUTION_60_20_20`)
Built for high-fixed-cost realities where essentials realistically exceed 50%:
- **Needs**: `60%`
- **Wants**: `20%`
- **Investments**: `20%`

### D. 55 / 25 / 20 Ramit Sethi's Conscious Spending Plan (`CONSCIOUS_SPENDING_55_25_20`)
Locks in investing first while giving fixed bills 55% room and keeping 25% for guilt-free Wants:
- **Needs**: `55%`
- **Wants**: `25%`
- **Investments**: `20%`

### E. Balanced 50/30/20 (`BALANCED_50_30_20`)
Classic global benchmark regardless of income, age, or city:
- **Needs**: `50%`
- **Wants**: `30%`
- **Investments**: `20%`

---

## 4. Wants Wallet Simulation & Debt Recovery (`FinancialBrainEngine.kt`)

Instead of letting unused Wants budget evaporate—or letting overspending hide—Financial Brain simulates a continuous month-by-month **Wants Wallet** from your first recorded month through today:

- **Monthly Wants Allowance (`baseWantsTarget`)**: `avgIncome * activeRatios.wantsRatio`.
- **Underspending Needs Adds to Wants**:
  - When `effectiveNeeds < baseNeedsTarget`, the monthly Needs undershoot (`baseNeedsTarget - effectiveNeeds`) splits:
    - **Normal mode (`50/50`)**: `50%` added to `effectiveWants50` (and `50%` kept in Investments).
    - **Debt-Prevention / Savings Compromise (`70/30`)**: Automatically engages on Wants Debt, or when you toggle *"I'm ready to decrease my Savings for this Want"*, redirecting `70%` (`effectiveWants70`) toward Wants accrual (`20%` extra trade-off from Extra Investments).
- **Wants Wallet (`currentWallet`) & 30-Month Rollover Cap**:
  - Each month adds `(effectiveWantsAllowance - actualWantsSpent - monthlySinkingWants)`.
  - Positive balance accumulates up to **`POSITIVE_WANTS_ROLLOVER_CAP_MONTHS = 30`** months (`currentWalletCap`). Any excess above that cap sweeps into Investments so idle Wants room doesn't grow infinitely.
  - **Negative Debt Carryover**: If you overspend Wants, the balance goes negative (**Wants Debt**) without artificial resets—unlocking new discretionary purchases only after positive accrual pays down the debt.
- **Wants Debt Recovery Coach**:
  - Appears automatically whenever `currentWallet < 0`.
  - Calculates estimated months to clear at normal pace, recommends a target monthly Wants cap (`defaultPaydownMonths`), and highlights your **Top Want Drivers** (highest Wants merchants/categories/dates).

---

## 5. Sinking Funds (Monthly Depreciation / CapEx Accrual)

**Where:** Financial Brain Settings → **Sinking Funds (Big Irregular Expenses)**, or via **`+ Plan as Sinking Fund`** inside *Can I buy this?*

- **Not a Budget Goal**: Financial Brain Sinking Funds are **internal monthly accruals/reserves** (`SinkingFundItem` stored in Financial Brain preferences + JSON backup `finBrainSinkingFundsJson`). They **do not** create or modify entries in the app's Budgets → Goals feature.
- **How Cost ÷ Months Works**:
  - Example: `₹60,000` laptop replacement every `36` months = **`₹1,667/mo`**.
  - **Needs Sinking Funds** (`ExpenseBucket.NEEDS`, e.g., annual insurance, scheduled car service, medical renewals): Added directly to `effectiveMonthlyNeeds` (`avgNeeds + monthlySinkingNeeds`), which increases both fixed monthly commitments and your required **7-month Cash Runway**.
  - **Wants Sinking Funds** (`ExpenseBucket.WANTS`, e.g., phone upgrade, annual vacation, gadgets): Reserved every month directly from Wants accrual (`committedWants = avgWants + monthlySinkingWants`), ensuring saved money isn't double-counted as available for impulse Wants.

---

## 6. "Can I buy this?" Purchase Checks (`PurchaseEligibilitySolver.kt`)

Under **Enter item cost**, choose **For:**

### 1. Home (`30-30-3` Rule)
Evaluates residential affordability against three guardrails:
1. **Property Price `<= 3 × Annual Net Income`** (`avgIncome * 12 * 3`).
2. **EMI `<= 30%` of Monthly Net Income**: Estimated 20-year (240-month) home loan EMI on 80% LTV at `8.5%` annual interest must stay within `0.30 * avgIncome`.
3. **30% Upfront Cash Ready**: `20%` down payment + `10%` registration/interiors/move-in buffer (`0.30 * price`) checked against `freeCashAboveEF = spendableLiquidCash - requiredEmergencyFund` (keeping your 7-month Cash Runway + unpaid monthly bills untouched).
- Reports your **maximum safe property budget** and exact wait time for the 30% upfront buffer if price/EMI rules pass.

### 2. Vehicle (`20-4-10` Rule)
Evaluates car / bike affordability against three guardrails:
1. **20% Down Payment Ready**: `0.20 * price` available from `freeCashAboveEF` without dipping into your 7-month Cash Runway or unpaid bills.
2. **4-Year Max Loan Tenure**: Estimates 48-month EMI on the remaining 80% loan at `9.5%` annual interest.
3. **Total Monthly Transport Cost `<= 10%` of Monthly Net Income**: `EMI + estimated fuel/insurance/maintenance (2.5% of price ÷ 12)` must stay within `0.10 * avgIncome`.
- Reports your **maximum safe vehicle price** under 20-4-10.

### 3. Essential item (`ESSENTIAL_NEED`)
For unavoidable necessities (fridge failure, urgent medical equipment, essential work laptop):
- **Skips Gate A**: Does **not** check or penalize your Wants Wallet.
- **Checks Cash Runway Only**: Subtracts cost from `spendableLiquidCash`:
  - `>= 7.0 mo` remaining (`EMERGENCY_RUNWAY_TARGET_MONTHS`): **ELIGIBLE NOW**.
  - `3.0 – 7.0 mo` remaining (`EMERGENCY_RUNWAY_CRITICAL_MONTHS` redline): **WAIT / CAN PAY — DIPS INTO SAFETY BUFFER**, showing post-purchase runway and months needed to rebuild back to 7 months.
  - `< 3.0 mo` remaining or negative cash: **BLOCKED / EXCEEDS SAFE EMERGENCY CASH**.

### 4. Something else (`WANT_GENERAL` — Dual-Gate Check)
For discretionary wants (gadgets, hobbies, luxury upgrades):
Must pass **both** independent safety gates:
- **Gate A — Wants Wallet**: `purchaseAmount <= currentWantsWallet`. If short, `waitA = ceil(wantsShortfall / netAccrual)`.
- **Gate B — Cash Runway (`7.0 mo`)**: Must have `freeCashAboveEF = spendableLiquidCash - requiredEmergencyFund >= purchaseAmount`. If your Cash Runway itself is below 7 months (`efDeficit`), surplus rebuilds that first (`ceil(efDeficit / totalMonthlySurplus)`), then accumulates the purchase cash (`ceil(cashShortfall / netAccrual)`).
- **Overall Wait**: `max(Gate A wait, Gate B wait)`, along with the **Work-Days Cost** (`purchaseAmount / (avgIncome / 30.0)`) so you see how many days of work the item represents.

---

## 7. Compromises & Target-Month Solver

Shown for **Something else** (`WANT_GENERAL`):

1. **Decrease Savings Toggle (`50/50 -> 70/30`)**: Temporarily redirects `70%` (instead of `50%`) of monthly Needs underspending from Extra Investments into your Wants Wallet accrual. Immediately updates the **New Item Purchase Check** verdict above and displays the live result pill at the top of the compromises card.
2. **Monthly Wants Cut Slider**: Simulates cutting ongoing Wants by `₹X/mo`, boosting both monthly surplus and Wants Wallet accrual (`Slider` turns green whenever your compromise reduces the wait).
3. **Goal Unlock Timeline (Months)**: Binary-search reverse solver (`solveForTargetMonths`, 40 iterations) that tells you the **exact monthly Wants cut required** (and lump-sum extra cash needed today if even cutting 100% of Wants isn't enough) to unlock by target month `K`. Also computes the minimum effective threshold `X` (`minEffectiveTargetMonths`) below which Wants cuts max out at `100%` of your baseline Wants and shows why keeping the timeline below `X` months won't change the required Wants cut. You can apply the computed Wants cut to the slider with one tap to update the verdict above.

---

## 8. 24-Month Habit Check, Idle Cash & Wealth Compass

- **24-Month Habit Check**: Compares your actual trailing average Needs %, Wants %, and Investments % against your selected Budgeting Model's targets:
  - Green when Needs/Wants are at or below target (or Investments are at or above target); red when overspending Needs/Wants or under-investing.
  - **Bold emphasis** highlights larger deviations (`>= 15–20%` better or worse relative to target).
- **Idle Cash Check**:
  - `reservedCash = requiredEmergencyFund + upcomingBillsRemainingThisMonth + positiveWantsWallet`.
  - `excessAboveFloor = liquidCash - max(IDLE_CASH_FLOOR_INR (₹10,000 * currency factor), avgIncome * 0.15) - reservedCash`.
  - Shows how much truly unallocated cash sits idle ready to invest safely.
- **Wealth & Retirement Compass**:
  - **Portfolio Split (`100 − Age`)**: Suggests `% Equity` = `(100 - Age)` (bounded safely) and remaining `% Safe Debt / Gold`.
  - **Financial Freedom Corpus (`25× – 30×` Annual Spend)**: Targets based on your trailing annualized expenses (`annualExpenses * 25` to `30`).
  - **Flat vs. 10% Step-Up SIP Horizon**: Compares years to reach `25×` at `7%` assumed real return with flat monthly investing vs. increasing investments by `10%` each year.

---

## 9. Settings Calibration Prompts & Background Alerts

### Subtle Settings Prompts on *Can I buy this?*
- **Financial Health Snapshot Sinking-Fund Hint**: When no Sinking Funds are configured yet, displays a clickable *"No sinking funds set (annual bills aren't reserved yet) · Set up →"* link inside **Financial Health Snapshot**.
- **Cash Sanity / Freshness Nudge**: Shown as a dismissible strip (14-day snooze on dismiss, cleared on update) only when `Liquid Cash` is `0` while tracked accounts hold significant cash, or when entered `Liquid Cash` differs noticeably from app-tracked balances (especially when `>= 30` days since the last update).
- **Finish Tuning Banner**: Dismissible checklist banner above **New Item Purchase Check** reminding first-time users to review their Budgeting Model, Sinking Funds, and Alerts in **Financial Brain Settings**.

### Background Alerts & Cooldowns (`FinBrainNotificationEvaluator.kt`)

All critical and advisory alerts respect anti-spam cooldown windows:
- Wants Debt entry / deepening (`critical` check).
- Emergency Cash Runway falling below `3.0` months (`EMERGENCY_RUNWAY_CRITICAL_MONTHS`).
- Excess Idle Cash crossing alert threshold (`IDLE_CASH_FLOOR` / `15%` income).
- Goal / purchase milestone unlock notifications.

---

## 10. File Map

| Layer | File | Responsibility |
| :--- | :--- | :--- |
| Domain Models | `domain/finbrain/FinBrainModels.kt` | Constants, profiles, sinking funds, purchase kinds, snapshot & advice DTOs |
| Budgeting Models | `domain/finbrain/BudgetingModelCatalog.kt` | `AUTO_ADAPTIVE`, `FIRE_50_20_30`, `SIXTY_PCT_SOLUTION_60_20_20`, `CONSCIOUS_SPENDING_55_25_20`, `BALANCED_50_30_20` |
| Classifier | `domain/finbrain/TransactionClassifier.kt` | `NEEDS`/`WANTS` tag resolution, reimbursements, recurring vs isolated spike smoothing |
| Engine | `domain/finbrain/FinancialBrainEngine.kt` | 24-mo timeline, Wants Wallet rollover/debt, Sinking Funds, Idle Cash, Wealth Compass |
| Purchase Solver | `domain/finbrain/PurchaseEligibilitySolver.kt` | `30-30-3` Home, `20-4-10` Vehicle, Essential Runway, Dual-Gate Want, Reverse What-If Solver |
| Alerts | `domain/finbrain/FinBrainNotificationEvaluator.kt` | Cooldown-guarded alerts & runway/debt triggers |
| Repository | `data/finbrain/FinancialBrainRepository.kt` | Flow wiring, upcoming unpaid bills, Numbeo/FX cache refresh, Sinking Fund persistence |
| UI (Eligibility) | `presentation/finbrain/FinancialBrainEligibilityScreen.kt` | *Can I buy this?* screen, Compromises, Debt Coach, Habit Check, Wealth Compass |
| UI (Settings) | `presentation/finbrain/FinancialBrainConfigScreen.kt` | Profile, DOB, City Tier/Location, Budgeting Model selector, Sinking Funds manager |
