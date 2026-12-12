# Planned Features

Features to make PennyWise a complete budget tracking replacement for spreadsheets.

> **Status (Dec 2026):** several phases below have shipped since this roadmap
> was written. Items marked *(shipped)* are live; unmarked items are still
> open. The short live list is `TODO.md` at the repo root.

## Already Implemented
- Transaction parsing from SMS (184 banks, 27 countries — see `docs/supported-banks.json`)
- Budget creation with category limits, progress tracking, daily allowance
- Subscription detection and tracking
- AI chat for querying expenses
- Analytics with category breakdown
- Multi-currency support
- Split transactions
- Custom categorization rules
- What's New post-update dialog

---

## Phase 1: Income & Full Picture

### Income Tracking *(shipped: Insights shows each cycle's income beside its spending)*
- Log income sources (salary, freelance, dividends, refunds)
- Detect income from SMS (salary credited, refund received)
- Monthly income vs expenses summary
- Savings rate calculation (Income - Expenses / Income)

### Monthly Overview
- Month-by-month grid/calendar view
- Each month shows: total income, total expenses, net savings
- Trend indicators (up/down vs previous month)
- Tap to drill into any month

---

## Phase 2: Goals & Forecasting

### Savings Goals *(shipped: Plan tab goals with contributions and milestones)*
- Create named goals with target amount and deadline
- Link goals to specific accounts
- Visual progress tracking
- Milestone celebrations
- Examples: Emergency fund, Vacation, New phone

### Cash Flow Forecast *(partially shipped: safe-to-spend, month-end forecast, payday cover and emergency runway on Home/Insights; no projection chart yet)*
- Predict future balance based on recurring income/expenses
- "Will I have enough on the 25th?" view
- Weekly/monthly projection chart
- Alert when projected balance drops below threshold

---

## Phase 3: Flexibility & Export

### Custom Categories
- User-created categories beyond the default set
- Custom icons and colors *(shipped: icon picker and color swatches in the category editor)*
- Merge/split existing categories
- Category suggestions based on merchant patterns

### Data Export *(shipped: CSV export and PDF period reports)*
- CSV export (full transaction history)
- PDF monthly statement
- Date range filtering for exports
- Share via email/apps

### Recurring Transaction Templates *(shipped)*
- Manually add known recurring items (rent, EMI, insurance)
- Auto-create expected transactions each period
- Mark as paid when SMS arrives
- Forecast upcoming bills

---

## Phase 4: Advanced

### Family/Shared Budgets
- Invite family members
- Shared budget pools
- Individual vs shared expense categorization
- Per-member spending breakdown

### Net Worth Tracking *(shipped: per-currency Net Worth screen and account balance history)*
- Add assets (savings, investments, property)
- Track liabilities (loans, credit cards)
- Net worth over time chart
- Manual or linked account balances
