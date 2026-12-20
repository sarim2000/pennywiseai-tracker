# Financial Brain guide

Financial Brain is Autocent's offline money planner. It reads your transaction history on your phone to work out monthly spending targets, a rolling Wants Wallet, purchase checks ("Can I buy this?"), and retirement timelines. Your financial data stays on your device. If you enable online enrichment, the app only fetches public exchange rates and city cost-of-living indexes.

Open it from Settings > Planning & Insights > Financial Brain, or tap the Financial Brain card on Home.

## How your baseline works

Rather than reacting to one odd month, Financial Brain averages up to your last 24 completed months.

If today is before the 28th and you have at least two months of history, it leaves out the current month so an incomplete month does not skew your averages.

Rare, large, one-time purchases are smoothed out once you have at least four completed months. A non-recurring purchase counts as a spike if it exceeds `max(35% of avg income, 2.5 * median non-recurring spend)` and shows up in 25% of months or fewer. Your Wants Wallet still charges the full cost. Smoothing only stops a single laptop or vacation from inflating your normal monthly average.

Every Expense and Credit carries one tag: Needs or Wants. Investments (SIPs, stocks, mutual funds, FDs, and similar accounts) sit in their own bucket. Linked refunds reduce the net cost of the expense they offset.

## Budgeting models

Pick a model under Financial Brain Configuration. Each one splits monthly net income into Needs, Wants, and Investments:

| Model | Needs / Wants / Investments | Notes |
| --- | --- | --- |
| Auto-Adaptive (default) | Dynamic (12% minimum for Investments) | Adjusts for city cost tier (Tier 1, 2, or 3, or an optional cost-of-living index), your age, and PPP-adjusted income |
| 50/20/30 FIRE | 50% / 20% / 30% | Puts more money toward investing |
| 60/20/20 Solution | 60% / 20% / 20% | Leaves more room for high fixed costs |
| 55/25/20 Conscious Spending | 55% / 25% / 20% | Keeps fixed bills at 55% and guilt-free Wants at 25% |
| 50/30/20 Classic | 50% / 30% / 20% | Fixed split regardless of age, city, or income |

Auto-Adaptive starts from 50/30/20 and applies three adjustments: cost of living from your city tier or Numbeo index, age brackets under the Life-Cycle Hypothesis (under 25, 25 to 29, 30 to 44, 45 to 59, and 60+), and a smooth Engel's Law curve between INR 15,000 and INR 600,000 of monthly income (or equivalent via PPP).

## The Wants Wallet

Most budget apps reset unused money at month-end. Financial Brain carries a running Wants Wallet balance from your first month of history to today.

When Needs come in below target, half of the leftover amount (`50%`) goes into your Wants Wallet and half goes toward extra savings or investments. If your Wants Wallet would drop below zero, or if you turn on the savings compromise toggle on a purchase check, it can redirect `70%` instead of `50%`. That trades away the extra `20%` savings boost for faster Wants headroom.

When Needs go above target, the overrun reduces your Wants allowance first, then your Investments target. Any gap beyond income comes straight out of the Wants Wallet.

A positive Wants Wallet caps at 30 months of base Wants. Anything above that cap is treated as swept into Investments. If the balance goes below zero, you enter Wants Debt and see a recovery coach with payoff timelines (at both 50% and 70% pacing), a recommended 12-month monthly Wants cap (`max(0, effectiveWants70 - debt / 12)`), and the largest Want transactions behind the shortfall.

## Safety guardrails

Before approving a purchase or calling cash idle, Financial Brain checks these fixed rules:

| Guardrail | Formula or threshold | Meaning |
| --- | --- | --- |
| Spendable liquid cash | `max(0, liquidCash - upcomingUnpaidBillsThisMonth)` | Holds back unpaid bills remaining this month |
| Emergency runway | `spendableLiquidCash / effectiveMonthlyNeeds` | Healthy at 7.0 months or more, warning from 3.0 to 6.9, critical below 3.0 |
| Fixed cost ratio | `effectiveMonthlyNeeds / avgIncome` | Healthy at 55% or less, warning from 55% to 65%, critical above 65% |
| Monthly surplus rate | `(avgIncome - effectiveNeeds - avgWants) / avgIncome` | Healthy at 20% or more, warning from 10% to 20%, critical below 10% |
| Sinking funds | `replacementCost / lifespanMonths` | Monthly reserve inside Needs or Wants, separate from Budgets > Goals |
| Idle cash | `max(0, liquidCash - 7 * Needs - positiveWantsWallet - upcomingBills)` | Flags when it reaches `max(INR 10,000 eq., 15% of avgIncome)` |

Sinking funds let you plan for big irregular costs like a laptop, phone upgrade, insurance premium, or car service without mixing them into Goals. Needs sinking funds raise your required 7-month runway. Wants sinking funds come out of your monthly Wants allowance.

## Can I buy this?

Enter a price and pick what you are buying. Every check also shows the item's work-days cost (`price / (avgIncome / 30)`).

For a general Want ("Something else"), the purchase must pass two gates. Gate A checks your Wants Wallet balance. Gate B checks that you can pay for it without dropping below your 7-month emergency runway after unpaid bills. Below the verdict you can try a 70/30 savings boost, drag a monthly Wants cut slider, or pick a target month to let the reverse solver calculate the exact monthly cut (and any lump-sum cash shortfall) needed to buy it by then.

For an essential item, Gate A is skipped. It only checks your emergency runway: eligible if 7.0 months remain, warning if you dip between 3.0 and 7.0 months, and blocked below 3.0 months.

For a vehicle, it applies the 20-4-10 rule: 20% down payment from cash above your 7-month runway, a 4-year (48-month) loan estimate at 9.5% interest, and monthly EMI plus upkeep (`2.5% of price / 12`) at or below 10% of monthly income. It also shows the highest safe vehicle price.

For a home, it applies the 30-30-3 rule: price at or below 3 times annual income, 30% upfront cash buffer (20% down plus 10% registration and move-in costs) above your 7-month runway, and a 20-year (240-month) EMI at 8.5% interest at or below 30% of monthly income. It also shows the highest safe property budget.

## Budget generator and Wealth Compass

When you tap Use Financial Brain on Budgets, Autocent splits your model's Spending, Fixed Costs, and Investments envelopes across categories. It weights your last 12 months with exponential decay (`exp(-0.18 * monthsAgo)`), blends in default priors where history is thin, honors recurring bill floors, applies Needs-overflow compression and debt caps, and subtracts sinking fund reserves.

Wealth Compass suggests an equity/debt mix of `100 - age` (clamped between 10% and 85% equity). It calculates 25x and 30x annual expense targets (`(Needs + Wants) * 12`) and estimates years to hit 25x at a 7% real annual return with either a flat SIP or a 10% annual step-up SIP.

## Alerts and calibration

Alert toggles in Financial Brain Configuration control critical alerts (runway below 3 or 7 months, fixed costs over 65%, Wants Debt), mid-month Wants and investment pacing checks, idle cash notices, positive milestone alerts, and the monthly scorecard between days 1 and 3.

Financial Brain is a planning calculator based on your local numbers, not licensed financial advice.
