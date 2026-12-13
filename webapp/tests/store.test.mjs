import test from 'node:test';
import assert from 'node:assert/strict';

import { createStore, nextDueDate } from '../js/store.js';
import { memoryAdapter } from '../js/storage.js';
import { normalizeState } from '../js/models.js';
import {
  budgetProgress,
  categoryBreakdown,
  filterTransactions,
  groupByDay,
  monthlySeries,
  totalsFor,
  weekdaySeries,
} from '../js/selectors.js';

function freshStore(initial = null) {
  return createStore(memoryAdapter(initial));
}

const expense = (overrides = {}) => ({
  amount: 450,
  currency: 'INR',
  type: 'EXPENSE',
  merchant: 'Swiggy',
  category: 'Food & Dining',
  dateTime: '2026-11-05T13:30',
  ...overrides,
});

test('a fresh store has the built-in categories and no transactions', () => {
  const store = freshStore();
  const state = store.getState();
  assert.equal(state.transactions.length, 0);
  assert.ok(state.categories.some((c) => c.name === 'Food & Dining'));
  assert.ok(state.categories.some((c) => c.name === 'Salary' && c.isIncome));
  assert.equal(state.settings.currency, 'INR');
});

test('transactions can be added, edited, duplicated and deleted', () => {
  const store = freshStore();
  const tx = store.addTransaction(expense());
  assert.equal(store.getState().transactions.length, 1);
  assert.equal(tx.amountMinor, 45000);

  store.updateTransaction(tx.id, { merchant: 'Zomato', amountMinor: 99900 });
  assert.equal(store.getState().transactions[0].merchant, 'Zomato');
  assert.equal(store.getState().transactions[0].amountMinor, 99900);

  const copy = store.duplicateTransaction(tx.id);
  assert.equal(store.getState().transactions.length, 2);
  assert.notEqual(copy.id, tx.id);

  store.deleteTransaction(tx.id);
  assert.equal(store.getState().transactions.length, 1);
});

test('an amount of zero is refused', () => {
  const store = freshStore();
  assert.throws(() => store.addTransaction(expense({ amount: 0 })), /greater than zero/);
  assert.equal(store.getState().transactions.length, 0);
});

test('totals are kept per currency, and transfers are not spending', () => {
  const store = freshStore();
  store.addTransaction(expense({ amount: 500 }));
  store.addTransaction(expense({ amount: 20, currency: 'USD', merchant: 'Apple Store' }));
  store.addTransaction(expense({ amount: 90000, type: 'INCOME', merchant: 'Salary', category: 'Salary' }));
  store.addTransaction(expense({ amount: 5000, type: 'TRANSFER', merchant: 'To savings', category: 'Transfer' }));
  const totals = totalsFor(store.getState().transactions);
  assert.equal(totals.expense.get('INR'), 50000);
  assert.equal(totals.expense.get('USD'), 2000);
  assert.equal(totals.income.get('INR'), 9000000);
  assert.equal(totals.net.get('INR'), 8950000);
  assert.equal(totals.moved.get('INR'), 500000);
});

test('filters search merchant, category, note and tags', () => {
  const store = freshStore();
  store.addTransaction(expense({ merchant: 'Swiggy', note: 'team lunch', tags: ['work'] }));
  store.addTransaction(expense({ merchant: 'Uber', category: 'Transportation' }));
  store.addTransaction(expense({ merchant: 'Apple Store', currency: 'USD' }));
  const state = store.getState();

  assert.equal(filterTransactions(state, { query: 'swiggy' }).length, 1);
  assert.equal(filterTransactions(state, { query: 'team' }).length, 1);
  assert.equal(filterTransactions(state, { query: 'work' }).length, 1);
  assert.equal(filterTransactions(state, { category: 'Transportation' }).length, 1);
  assert.equal(filterTransactions(state, { currency: 'USD' }).length, 1);
  assert.equal(filterTransactions(state, { type: 'EXPENSE' }).length, 3);
  assert.equal(filterTransactions(state, { type: 'INCOME' }).length, 0);
});

test('filters by account', () => {
  const store = freshStore();
  const account = store.addAccount({ bankName: 'HDFC Bank', last4: '4821', currency: 'INR' });
  store.addTransaction(expense({ merchant: 'Linked', accountId: account.id }));
  store.addTransaction(expense({ merchant: 'Unlinked' }));
  const rows = filterTransactions(store.getState(), { accountId: account.id });
  assert.equal(rows.length, 1);
  assert.equal(rows[0].merchant, 'Linked');
});

test('day groups are newest first', () => {
  const store = freshStore();
  store.addTransaction(expense({ dateTime: '2026-11-01T10:00' }));
  store.addTransaction(expense({ dateTime: '2026-11-03T10:00' }));
  store.addTransaction(expense({ dateTime: '2026-11-03T18:00' }));
  const groups = groupByDay(store.getState().transactions);
  assert.deepEqual(
    groups.map((g) => g.key),
    ['2026-11-03', '2026-11-01'],
  );
  assert.equal(groups[0].txs.length, 2);
});

test('budget progress counts spend in the budget month and currency', () => {
  const store = freshStore();
  const budget = store.addBudget({ name: 'Food', categoryNames: ['Food & Dining'], limit: 1000 });
  store.addTransaction(expense({ amount: 400, dateTime: '2026-11-05T10:00' }));
  store.addTransaction(expense({ amount: 100, currency: 'USD', dateTime: '2026-11-05T10:00' }));
  store.addTransaction(expense({ amount: 100, dateTime: '2026-10-05T10:00' }));
  const progress = budgetProgress(store.getState(), budget, new Date(2026, 10, 15));
  assert.equal(progress.spentMinor, 40000);
  assert.equal(progress.remainingMinor, 60000);
  assert.equal(progress.pct, 40);
  assert.equal(progress.over, false);
});

test('goals take contributions and stop at zero', () => {
  const store = freshStore();
  const goal = store.addGoal({ name: 'Trip', target: 1000, savedMinor: 50000 });
  store.contributeToGoal(goal.id, 25000);
  assert.equal(store.getState().goals[0].savedMinor, 75000);
  store.contributeToGoal(goal.id, -100000);
  assert.equal(store.getState().goals[0].savedMinor, 0);
});

test('paying a bill logs an expense and advances the due date', () => {
  const store = freshStore();
  const bill = store.addBill({ name: 'Rent', amount: 18000, nextDue: '2026-01-31', cycle: 'MONTHLY' });
  const before = store.getState().transactions.length;
  store.payBill(bill.id, '2026-01-31T09:00');
  const state = store.getState();
  assert.equal(state.transactions.length, before + 1);
  assert.equal(state.transactions[0].merchant, 'Rent');
  assert.equal(state.bills[0].nextDue, '2026-02-28');
});

test('nextDueDate clamps to short months and handles cycles', () => {
  assert.equal(nextDueDate('2026-01-31', 'MONTHLY'), '2026-02-28');
  assert.equal(nextDueDate('2024-01-31', 'MONTHLY'), '2024-02-29');
  assert.equal(nextDueDate('2026-11-20', 'WEEKLY'), '2026-11-27');
  assert.equal(nextDueDate('2026-11-20', 'QUARTERLY'), '2027-02-20');
  assert.equal(nextDueDate('2026-11-20', 'YEARLY'), '2027-11-20');
});

test('importing skips duplicates but keeps new rows', () => {
  const store = freshStore();
  store.addTransaction(expense());
  const rows = [
    { amountMinor: 45000, currency: 'INR', type: 'EXPENSE', merchant: 'Swiggy', category: 'Food & Dining', dateTime: '2026-11-05T13:30' },
    { amountMinor: 12000, currency: 'INR', type: 'EXPENSE', merchant: 'Chai Point', category: 'Food & Dining', dateTime: '2026-11-06T08:00' },
  ];
  const result = store.importTransactions(rows);
  assert.deepEqual(result, { added: 1, skipped: 1 });
  assert.equal(store.getState().transactions.length, 2);
});

test('an SMS row matches the backup row it came from despite another timestamp or merchant text', () => {
  const store = freshStore();
  store.addTransaction({
    amountMinor: 8500000,
    currency: 'INR',
    type: 'INCOME',
    merchant: 'ACME CORP',
    category: 'Salary',
    dateTime: '2026-11-01T09:00',
  });
  const result = store.importTransactions([
    {
      amountMinor: 8500000,
      currency: 'INR',
      type: 'INCOME',
      merchant: 'clearing',
      category: 'Income',
      dateTime: '2026-11-01T12:30',
      smsBody: 'INR 85,000.00 credited to your account',
      smsSender: 'HDFCBK',
    },
  ]);
  assert.deepEqual(result, { added: 0, skipped: 1 });
  const state = store.getState();
  assert.equal(state.transactions.length, 1, 'no duplicate entry');
  assert.equal(state.transactions[0].merchant, 'ACME CORP', 'the stored row is kept');
  assert.equal(state.transactions[0].smsBody, 'INR 85,000.00 credited to your account');
});

test('the looser match stays within a day and only applies to SMS rows', () => {
  const store = freshStore();
  store.addTransaction({ amountMinor: 500000, currency: 'INR', type: 'INCOME', merchant: 'ACME', dateTime: '2026-10-01T09:00' });
  // Another day: a real second payment.
  const later = store.importTransactions([
    { amountMinor: 500000, currency: 'INR', type: 'INCOME', merchant: 'ACME', dateTime: '2026-10-05T09:00', smsBody: 'x' },
  ]);
  assert.equal(later.added, 1);
  // Same day, but a CSV row (no SMS) with another merchant: not merged.
  const csv = store.importTransactions([
    { amountMinor: 500000, currency: 'INR', type: 'INCOME', merchant: 'Other payer', dateTime: '2026-10-01T11:00' },
  ]);
  assert.equal(csv.added, 1);
});

test('one stored row is matched by at most one SMS draft', () => {
  const store = freshStore();
  store.addTransaction({ amountMinor: 10000, currency: 'INR', type: 'EXPENSE', merchant: 'Coffee', dateTime: '2026-11-01T09:00' });
  const result = store.importTransactions([
    { amountMinor: 10000, currency: 'INR', type: 'EXPENSE', merchant: 'Coffee', dateTime: '2026-11-01T10:00', smsBody: 'a' },
    { amountMinor: 10000, currency: 'INR', type: 'EXPENSE', merchant: 'Coffee', dateTime: '2026-11-01T11:00', smsBody: 'b' },
  ]);
  assert.deepEqual(result, { added: 1, skipped: 1 });
});

test('re-importing a duplicate backfills its original SMS instead of doing nothing', () => {
  const store = freshStore();
  store.addTransaction(expense());
  assert.equal(store.getState().transactions[0].smsBody, '');
  const result = store.importTransactions([
    {
      amountMinor: 45000,
      currency: 'INR',
      type: 'EXPENSE',
      merchant: 'Swiggy',
      category: 'Food & Dining',
      dateTime: '2026-11-05T13:30',
      smsBody: 'Rs 450 debited from HDFC Bank A/c XX4821',
      smsSender: 'HDFCBK',
    },
  ]);
  assert.deepEqual(result, { added: 0, skipped: 1 });
  assert.equal(store.getState().transactions.length, 1);
  assert.equal(store.getState().transactions[0].smsBody, 'Rs 450 debited from HDFC Bank A/c XX4821');
  assert.equal(store.getState().transactions[0].smsSender, 'HDFCBK');
});

test('a backup exports and restores the whole state', () => {
  const store = freshStore();
  store.addTransaction(expense());
  store.addGoal({ name: 'EF', target: 5000, savedMinor: 1000 });
  store.updateSettings({ currency: 'USD', hideAmounts: true });
  const backup = store.exportBackup();

  const other = freshStore();
  other.importBackup(backup);
  const state = other.getState();
  assert.equal(state.transactions.length, 1);
  assert.equal(state.goals.length, 1);
  assert.equal(state.settings.currency, 'USD');
  assert.equal(state.settings.hideAmounts, true);
});

test('renaming a category follows its transactions and budgets', () => {
  const store = freshStore();
  store.addTransaction(expense({ category: 'Food & Dining' }));
  store.addBudget({ name: 'Food', categoryNames: ['Food & Dining'], limit: 500 });
  store.renameCategory('Food & Dining', 'Eating out');
  const state = store.getState();
  assert.equal(state.transactions[0].category, 'Eating out');
  assert.deepEqual(state.budgets[0].categoryNames, ['Eating out']);
});

test('normalizeState fills built-ins and drops unusable rows', () => {
  const state = normalizeState({
    transactions: [
      { amountMinor: 100, currency: 'INR', dateTime: '2026-01-01T10:00' },
      { amountMinor: 0, currency: 'INR', dateTime: '2026-01-01T10:00' },
      { amountMinor: 500, currency: 'INR' },
      null,
    ],
    categories: [{ name: 'Pets', emoji: '🐶' }],
    settings: { currency: 'EUR' },
  });
  assert.equal(state.transactions.length, 1);
  assert.ok(state.categories.some((c) => c.name === 'Pets' && c.emoji === '🐶'));
  assert.ok(state.categories.some((c) => c.name === 'Groceries'));
  assert.equal(state.settings.currency, 'EUR');
  assert.equal(state.settings.theme, 'system');
});

test('monthly series covers the requested months in one currency', () => {
  const store = freshStore();
  store.addTransaction(expense({ amount: 100, dateTime: '2026-09-10T10:00' }));
  store.addTransaction(expense({ amount: 250, dateTime: '2026-10-10T10:00' }));
  store.addTransaction(expense({ amount: 999, currency: 'USD', dateTime: '2026-10-11T10:00' }));
  const series = monthlySeries(store.getState(), 3, 'INR', new Date(2026, 10, 15));
  assert.equal(series.length, 3);
  assert.equal(series[0].spentMinor, 10000);
  assert.equal(series[1].spentMinor, 25000);
  assert.equal(series[2].spentMinor, 0);
});

test('category breakdown carries the category colour and is one currency', () => {
  const store = freshStore();
  store.addTransaction(expense({ amount: 300, category: 'Food & Dining' }));
  store.addTransaction(expense({ amount: 100, category: 'Groceries' }));
  store.addTransaction(expense({ amount: 50, currency: 'USD', category: 'Shopping' }));
  const breakdown = categoryBreakdown(store.getState(), store.getState().transactions, 'INR');
  assert.equal(breakdown.totalMinor, 40000);
  assert.equal(breakdown.rows.length, 2);
  assert.equal(breakdown.rows[0].name, 'Food & Dining');
  assert.equal(breakdown.rows[0].color, '#FC8019');
  assert.equal(breakdown.rows[0].emoji, '🍽️');
});

test('weekday series buckets Mon..Sun', () => {
  const store = freshStore();
  // 2026-11-02 is a Monday; 2026-11-08 a Sunday.
  store.addTransaction(expense({ amount: 100, dateTime: '2026-11-02T10:00' }));
  store.addTransaction(expense({ amount: 200, dateTime: '2026-11-08T10:00' }));
  const series = weekdaySeries(store.getState().transactions, 'INR');
  assert.equal(series[0], 10000);
  assert.equal(series[6], 20000);
});

test('clearAll wipes the ledger and settings back to defaults', () => {
  const store = freshStore();
  store.addTransaction(expense());
  store.updateSettings({ currency: 'USD' });
  store.clearAll();
  assert.equal(store.getState().transactions.length, 0);
  assert.equal(store.getState().settings.currency, 'INR');
});
