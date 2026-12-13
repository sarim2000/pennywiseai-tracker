/**
 * Derived views over the store: filtering, per-currency totals, budget
 * progress and the series the charts draw. All money stays tagged with its
 * currency; a figure is only collapsed to one number when the caller picked a
 * single currency first.
 */

import {
  addDays,
  endOfMonth,
  lastMonths,
  periodRange,
  startOfMonth,
  toISODate,
  toMillis,
} from './dates.js';
import {
  DEFAULT_CURRENCY,
  currencyCodes,
  decimalsFor,
  fromMinor,
  percentUsed,
  sumByCurrency,
} from './money.js';
import { INCOME_TYPES, SPEND_TYPES, signedMinor } from './models.js';

export function inRange(tx, start, end) {
  const time = toMillis(tx.dateTime);
  if (start && time < toMillis(start)) return false;
  if (end && time > toMillis(end)) return false;
  return true;
}

export function monthRange(date = new Date()) {
  return [startOfMonth(date), endOfMonth(date)];
}

/**
 * @param {object} state
 * @param {{ query?: string, type?: string, category?: string, currency?: string,
 *           accountId?: string, period?: string, start?: string|Date, end?: string|Date }} filters
 */
export function filterTransactions(state, filters = {}) {
  const { query = '', type = 'ALL', category = '', currency = '', accountId = '', period = 'ALL' } = filters;
  let [start, end] = [filters.start, filters.end];
  if (!start && !end) {
    const range = periodRange(period);
    if (range) [start, end] = range;
  }
  const q = query.trim().toLowerCase();
  return state.transactions.filter((tx) => {
    if (!inRange(tx, start, end)) return false;
    if (type !== 'ALL' && tx.type !== type) return false;
    if (category && tx.category !== category) return false;
    if (currency && tx.currency !== currency) return false;
    if (accountId && tx.accountId !== accountId) return false;
    if (q) {
      const haystack = `${tx.merchant} ${tx.category} ${tx.note} ${(tx.tags || []).join(' ')}`.toLowerCase();
      if (!haystack.includes(q)) return false;
    }
    return true;
  });
}

/** Newest first, grouped by local day. */
export function groupByDay(transactions) {
  const groups = new Map();
  for (const tx of [...transactions].sort((a, b) => b.dateTime.localeCompare(a.dateTime))) {
    const key = toISODate(tx.dateTime);
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push(tx);
  }
  return [...groups.entries()].map(([key, txs]) => ({ key, txs }));
}

/**
 * Income, spending and net per currency. Transfers and investments are money
 * moved, not spent, so they are kept out of both (same as the app).
 */
export function totalsFor(transactions) {
  const income = sumByCurrency(transactions.filter((tx) => INCOME_TYPES.has(tx.type)));
  const expense = sumByCurrency(transactions.filter((tx) => SPEND_TYPES.has(tx.type)));
  const net = new Map();
  for (const [code, minor] of income) net.set(code, (net.get(code) ?? 0) + minor);
  for (const [code, minor] of expense) net.set(code, (net.get(code) ?? 0) - minor);
  const moved = sumByCurrency(transactions.filter((tx) => !INCOME_TYPES.has(tx.type) && !SPEND_TYPES.has(tx.type)));
  return { income, expense, net, moved, count: transactions.length };
}

export function totalsForMonth(state, date = new Date()) {
  const [start, end] = monthRange(date);
  return totalsFor(state.transactions.filter((tx) => inRange(tx, start, end)));
}

/** Every currency in use anywhere in the state, settings currency first. */
export function availableCurrencies(state) {
  const set = new Set([state.settings.currency || DEFAULT_CURRENCY]);
  const collect = (items, key = 'currency') => {
    for (const item of items) if (item[key]) set.add(String(item[key]).toUpperCase());
  };
  collect(state.transactions);
  collect(state.budgets);
  collect(state.goals);
  collect(state.bills);
  collect(state.accounts);
  return [...set];
}

/** The currency most of the ledger is written in (settings wins on a tie). */
export function dominantCurrency(state) {
  const counts = new Map();
  for (const tx of state.transactions) counts.set(tx.currency, (counts.get(tx.currency) ?? 0) + 1);
  const preferred = state.settings.currency || DEFAULT_CURRENCY;
  let best = preferred;
  let bestCount = counts.get(preferred) ?? 0;
  for (const [code, count] of counts) {
    if (count > bestCount) {
      best = code;
      bestCount = count;
    }
  }
  return best;
}

/** Spending in a budget's own currency, within a date range. */
export function budgetSpentMinor(state, budget, start, end) {
  const names = new Set(budget.categoryNames);
  const txs = state.transactions.filter(
    (tx) =>
      SPEND_TYPES.has(tx.type) &&
      tx.currency === budget.currency &&
      inRange(tx, start, end) &&
      (names.size === 0 || names.has(tx.category)),
  );
  return txs.reduce((sum, tx) => sum + tx.amountMinor, 0);
}

export function budgetProgress(state, budget, date = new Date()) {
  const [start, end] = monthRange(date);
  const spentMinor = budgetSpentMinor(state, budget, start, end);
  return {
    spentMinor,
    limitMinor: budget.limitMinor,
    remainingMinor: budget.limitMinor - spentMinor,
    pct: percentUsed(spentMinor, budget.limitMinor),
    over: spentMinor > budget.limitMinor,
  };
}

/** All budgets for one currency totalled, with their spend. */
export function budgetSummary(state, date = new Date()) {
  const byCurrency = new Map();
  for (const budget of state.budgets) {
    const progress = budgetProgress(state, budget, date);
    const entry = byCurrency.get(budget.currency) ?? { limitMinor: 0, spentMinor: 0, count: 0 };
    entry.limitMinor += progress.limitMinor;
    entry.spentMinor += progress.spentMinor;
    entry.count++;
    byCurrency.set(budget.currency, entry);
  }
  return byCurrency;
}

/** Budget limit minus spend, per currency: the "what's left" figure. */
export function remainingByCurrency(state, date = new Date()) {
  const out = new Map();
  for (const [code, summary] of budgetSummary(state, date)) {
    out.set(code, summary.limitMinor - summary.spentMinor);
  }
  return out;
}

/**
 * Category rows for a donut/list, one currency at a time. Colours and emoji
 * come from the user's own category list, so renames/recolours follow through.
 * @returns {{ currency: string, totalMinor: number, rows: object[] }}
 */
export function categoryBreakdown(state, transactions, currency, { type = 'SPEND' } = {}) {
  const code = currency || DEFAULT_CURRENCY;
  const matching = transactions.filter((tx) => {
    if (tx.currency !== code) return false;
    if (type === 'SPEND') return SPEND_TYPES.has(tx.type);
    if (type === 'INCOME') return INCOME_TYPES.has(tx.type);
    return true;
  });
  const totalMinor = matching.reduce((sum, tx) => sum + tx.amountMinor, 0);
  const map = new Map();
  for (const tx of matching) {
    const row = map.get(tx.category) ?? { name: tx.category, amountMinor: 0, count: 0 };
    row.amountMinor += tx.amountMinor;
    row.count++;
    map.set(tx.category, row);
  }
  const rows = [...map.values()]
    .map((row) => {
      const category = state.categories.find((c) => c.name === row.name);
      return {
        ...row,
        emoji: category?.emoji ?? '📦',
        color: category?.color ?? '#757575',
        pct: totalMinor ? (row.amountMinor / totalMinor) * 100 : 0,
      };
    })
    .sort((a, b) => b.amountMinor - a.amountMinor);
  return { currency: code, totalMinor, rows };
}

/** Category colour for a name, falling back to a stable palette hue. */
export function colorForCategory(state, name) {
  const category = state.categories.find((c) => c.name === name);
  if (category) return category.color;
  return categoryColor(state, name);
}

/** Top merchants by spend, in one currency. */
export function topMerchants(transactions, currency, limit = 5) {
  const map = new Map();
  for (const tx of transactions) {
    if (tx.currency !== currency || !SPEND_TYPES.has(tx.type)) continue;
    const row = map.get(tx.merchant) ?? { merchant: tx.merchant, amountMinor: 0, count: 0 };
    row.amountMinor += tx.amountMinor;
    row.count++;
    map.set(tx.merchant, row);
  }
  return [...map.values()].sort((a, b) => b.amountMinor - a.amountMinor).slice(0, limit);
}

/** Per-month spend/income for the last `count` months, oldest first. */
export function monthlySeries(state, count = 6, currency = dominantCurrency(state), now = new Date()) {
  return lastMonths(count, now).map((month) => {
    const txs = state.transactions.filter((tx) => tx.currency === currency && inRange(tx, month.start, month.end));
    const totals = totalsFor(txs);
    return {
      ...month,
      label: month.date.toLocaleString('en', { month: 'short' }),
      spentMinor: totals.expense.get(currency) ?? 0,
      incomeMinor: totals.income.get(currency) ?? 0,
    };
  });
}

/** Mon..Sun spend in one currency. */
export function weekdaySeries(transactions, currency) {
  const totals = new Array(7).fill(0);
  for (const tx of transactions) {
    if (tx.currency !== currency || !SPEND_TYPES.has(tx.type)) continue;
    const day = (new Date(tx.dateTime).getDay() + 6) % 7;
    totals[day] += tx.amountMinor;
  }
  return totals;
}

/** This month vs last month, per currency (spending). */
export function monthComparison(state, now = new Date()) {
  const current = totalsForMonth(state, now);
  const previous = totalsForMonth(state, addDays(startOfMonth(now), -1));
  const codes = new Set([...current.expense.keys(), ...previous.expense.keys()]);
  const rows = [];
  for (const code of codes) {
    const nowMinor = current.expense.get(code) ?? 0;
    const beforeMinor = previous.expense.get(code) ?? 0;
    rows.push({
      currency: code,
      nowMinor,
      beforeMinor,
      deltaMinor: nowMinor - beforeMinor,
      pct: beforeMinor ? Math.round(((nowMinor - beforeMinor) / beforeMinor) * 100) : null,
    });
  }
  return { current, previous, rows };
}

/** This account's transactions, in its own currency only (never converts). */
export function accountTransactions(state, account, { fromOpening = false } = {}) {
  return state.transactions.filter((tx) => {
    if (tx.accountId !== account.id) return false;
    if (tx.currency !== account.currency) return false;
    if (fromOpening && account.openingAsOf && tx.dateTime.slice(0, 10) < account.openingAsOf) return false;
    return true;
  });
}

/**
 * An account's balance. Hand-kept unless an opening balance is set: then it is
 * the opening plus every signed row since the opening date (income +, spending
 * -, transfers and investments 0), so correcting the opening fixes the whole
 * chain at once.
 * @returns {{ minor: number|null, derived: boolean }}
 */
export function accountBalance(state, account) {
  if (account.openingBalanceMinor == null) return { minor: account.balanceMinor, derived: false };
  const moved = accountTransactions(state, account, { fromOpening: true }).reduce(
    (sum, tx) => sum + signedMinor(tx),
    0,
  );
  return { minor: account.openingBalanceMinor + moved, derived: true };
}

/** YYYY-MM-DD of the account's oldest transaction, or null. */
export function oldestTransactionDate(state, accountId) {
  let oldest = null;
  for (const tx of state.transactions) {
    if (tx.accountId !== accountId) continue;
    const day = tx.dateTime.slice(0, 10);
    if (oldest == null || day < oldest) oldest = day;
  }
  return oldest;
}

/**
 * Accounts that have transactions but no opening balance: what the post-import
 * prompt offers to anchor. Restricted to [accountIds] when given.
 */
export function accountsWithoutOpening(state, accountIds = null) {
  const ids = accountIds ? new Set(accountIds) : null;
  const withTransactions = new Set(state.transactions.map((tx) => tx.accountId).filter(Boolean));
  return state.accounts.filter(
    (account) =>
      account.openingBalanceMinor == null && withTransactions.has(account.id) && (!ids || ids.has(account.id)),
  );
}

/**
 * Currency codes in the ledger that the app doesn't know, with their rows:
 * Map<code, transactions>. Usually a bad code from imported data (a phone
 * parser once read "ART" out of "SmART 0806…"), so they are offered for
 * review rather than dropped.
 */
export function unknownCurrencies(state) {
  const known = new Set(currencyCodes());
  const rows = new Map();
  for (const tx of state.transactions) {
    if (known.has(tx.currency)) continue;
    if (!rows.has(tx.currency)) rows.set(tx.currency, []);
    rows.get(tx.currency).push(tx);
  }
  return rows;
}

/** Account balances per currency, from each account's (possibly derived) figure. */
export function netWorthByCurrency(state) {
  const rows = state.accounts
    .map((account) => ({ currency: account.currency, amountMinor: accountBalance(state, account).minor }))
    .filter((row) => row.amountMinor != null);
  return sumByCurrency(rows);
}

/** A rough "left to spend" per currency: budget left, or nothing when no budgets. */
export function safeToSpendByCurrency(state, now = new Date()) {
  return remainingByCurrency(state, now);
}

/** Days left in the current month, including today. */
export function daysLeftInMonth(now = new Date()) {
  const end = endOfMonth(now);
  return end.getDate() - now.getDate() + 1;
}

/** Per-day allowance from a remaining figure. */
export function perDay(remainingMinor, now = new Date()) {
  return Math.floor(remainingMinor / Math.max(1, daysLeftInMonth(now)));
}

/** Average spend per day so far this month, in a currency. */
export function dailyAverage(state, currency, now = new Date()) {
  const [start, end] = monthRange(now);
  const txs = state.transactions.filter(
    (tx) => tx.currency === currency && SPEND_TYPES.has(tx.type) && inRange(tx, start, new Date(Math.min(toMillis(end), toMillis(now)))),
  );
  const total = txs.reduce((sum, tx) => sum + tx.amountMinor, 0);
  return Math.round(total / Math.max(1, now.getDate()));
}

/** Sum of amounts for a category inside a range, per currency. */
export function categoryTotals(state, category, start, end) {
  return sumByCurrency(
    state.transactions.filter(
      (tx) => tx.category === category && SPEND_TYPES.has(tx.type) && inRange(tx, start, end),
    ),
  );
}

export { fromMinor, decimalsFor };
