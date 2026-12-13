import test from 'node:test';
import assert from 'node:assert/strict';

import { isIosBackup } from '../js/ios-backup.js';
import { isAndroidBackup } from '../js/android-backup.js';
import { createStore } from '../js/store.js';
import { memoryAdapter } from '../js/storage.js';

/** Shaped like the iPhone's BackupPayload (ExportImportManager.swift). */
function iosBackup() {
  return {
    version: 22,
    exportDate: '2026-11-20T10:00:00Z',
    transactions: [
      {
        merchantName: 'Swiggy',
        category: 'Food & Dining',
        amountMinor: 45000,
        currency: 'INR',
        transactionType: 'EXPENSE',
        occurredAtEpochMillis: Date.UTC(2026, 10, 5, 8, 0),
        note: 'lunch',
        bankName: 'HDFC Bank',
        accountLast4: '4821',
        tags: ['work'],
        reimbursementStatus: 'PENDING',
      },
      {
        merchantName: 'Acme Corp',
        category: 'Salary',
        amountMinor: 8500000,
        currency: 'INR',
        transactionType: 'INCOME',
        occurredAtEpochMillis: Date.UTC(2026, 10, 1, 4, 0),
      },
    ],
    categories: [
      { name: 'Pets', colorHex: '#123456', isIncome: false, isSystem: false, displayOrder: 1, parentName: null },
    ],
    budgets: [
      {
        name: 'Food',
        limitMinor: 800000,
        currency: 'INR',
        isActive: true,
        categoryBreakdowns: [{ categoryName: 'Food & Dining', limitMinor: 800000, matchType: null }],
      },
    ],
    accounts: [
      {
        bankName: 'HDFC Bank',
        accountLast4: '4821',
        balanceMinor: 15000000,
        currency: 'INR',
        isCreditCard: false,
        lastUpdatedEpochMillis: Date.UTC(2026, 10, 20),
      },
    ],
    goals: [
      {
        uid: 'goal-uid',
        name: 'Emergency fund',
        targetMinor: 20000000,
        currency: 'INR',
        alreadySavedMinor: 500000,
        dueEpochMillis: Date.UTC(2027, 2, 31),
        isArchived: false,
        contributions: [{ uid: 'contrib-uid', amountMinor: 100000, occurredAtEpochMillis: Date.UTC(2026, 10, 2) }],
      },
    ],
    preferences: { displayCurrency: 'USD', theme: 'dark', amoled: true, hidesAmounts: true },
  };
}

test('detects the iPhone payload and not the other formats', () => {
  assert.equal(isIosBackup(iosBackup()), true);
  assert.equal(isAndroidBackup(iosBackup()), false);
  assert.equal(isIosBackup({ _format: 'PennyWise Backup v1.3' }), false);
  assert.equal(isIosBackup({ state: {} }), false);
  assert.equal(isIosBackup({ version: 3 }), false, 'a version alone is not enough');
});

test('an iPhone backup restores through the store', () => {
  const store = createStore(memoryAdapter());
  const result = store.importBackup(JSON.stringify(iosBackup()));
  const state = store.getState();

  assert.equal(result.counts.transactions, 2);
  assert.equal(state.transactions.length, 2);

  const lunch = state.transactions.find((tx) => tx.merchant === 'Swiggy');
  assert.equal(lunch.amountMinor, 45000);
  assert.match(lunch.dateTime, /^2026-11-05/);
  assert.deepEqual(lunch.tags, ['work']);
  assert.ok(lunch.accountId, 'linked to the account by bank + last4');
  assert.equal(lunch.reimbursable, true);

  assert.equal(state.accounts[0].balanceMinor, 15000000);
  assert.equal(state.budgets[0].limitMinor, 800000);
  assert.deepEqual(state.budgets[0].categoryNames, ['Food & Dining']);
  assert.equal(state.goals[0].savedMinor, 600000, 'already saved plus contributions');

  assert.equal(state.settings.currency, 'USD');
  assert.equal(state.settings.theme, 'dark');
  assert.equal(state.settings.amoled, true);
  assert.equal(state.settings.hideAmounts, true);
  assert.ok(state.categories.some((category) => category.name === 'Pets'));
  assert.ok(state.categories.some((category) => category.name === 'Groceries'));
});

test('an unreadable iPhone payload refuses instead of wiping the ledger', () => {
  const store = createStore(memoryAdapter());
  store.addTransaction({ amount: 100, currency: 'INR', merchant: 'Keep me', dateTime: '2026-11-01T10:00' });
  const broken = { version: 22, exportDate: '2026-11-20T10:00:00Z', transactions: [{ merchantName: 'No amount' }] };
  assert.throws(() => store.importBackup(JSON.stringify(broken)), /none could be read/);
  assert.equal(store.getState().transactions.length, 1);
});
