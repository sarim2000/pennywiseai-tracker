import test from 'node:test';
import assert from 'node:assert/strict';

import { androidBackupToState, isAndroidBackup, isEncryptedBackup, toLocalDate, toLocalDateTime } from '../js/android-backup.js';
import { createStore } from '../js/store.js';
import { memoryAdapter } from '../js/storage.js';

/** Shaped like the Android app's `PennyWise Backup v1.3` JSON (docs/backup-format.md). */
function androidBackup() {
  return {
    _format: 'PennyWise Backup v1.3',
    _created: '2026-11-20T10:00:00',
    metadata: { statistics: { total_transactions: 3 } },
    database: {
      transactions: [
        {
          id: 1,
          amount: '450.00',
          merchantName: 'Swiggy',
          category: 'Food & Dining',
          transactionType: 'EXPENSE',
          dateTime: '2026-11-05T13:30:00',
          description: 'team lunch',
          bankName: 'HDFC Bank',
          accountNumber: 'XXXXXXXX4821',
          currency: 'INR',
          isDeleted: false,
          createdAt: '2026-11-05T13:31:00',
          smsBody: 'Rs 450 debited from HDFC Bank A/c XX4821',
          smsSender: 'HDFCBK',
        },
        {
          id: 2,
          amount: '85000.00',
          merchantName: 'Acme Corp',
          category: 'Salary',
          transactionType: 'INCOME',
          dateTime: '2026-11-01T09:00:00',
          currency: 'INR',
          reimbursementStatus: 'REIMBURSED',
        },
        {
          id: 3,
          amount: '999.00',
          merchantName: 'Deleted row',
          category: 'Others',
          transactionType: 'EXPENSE',
          dateTime: '2026-11-02T10:00:00',
          isDeleted: true,
        },
      ],
      categories: [
        { id: 10, name: 'Pets', color: '#123456', icon: '🐶', isSystem: false, isIncome: false },
        { id: 11, name: 'Eating out', color: '#FC8019', icon: null, isSystem: true, systemName: 'Food & Dining' },
      ],
      budgets: [{ id: 7, name: 'Food', limitAmount: '8000.00', currency: 'INR', isActive: true, includeAllCategories: false }],
      budget_categories: [{ id: 1, budgetId: 7, categoryName: 'Food & Dining', budgetAmount: '8000.00' }],
      goals: [
        { id: 4, uid: 'goal-uid-1', name: 'Emergency fund', targetAmount: '200000.00', currency: 'INR', alreadySaved: '5000.00', dueDate: '2027-03-31', isArchived: false },
      ],
      goal_contributions: [{ id: 8, goalId: 4, amount: '1000.00' }],
      subscriptions: [
        { id: 2, merchantName: 'Netflix', amount: '649.00', nextPaymentDate: '2026-12-01', currency: 'INR', direction: 'EXPENSE', billingCycle: 'Monthly', state: 'ACTIVE' },
      ],
      account_balances: [
        { id: 1, bankName: 'HDFC Bank', accountLast4: '4821', balance: '142350.00', currency: 'INR', timestamp: '2026-11-01T10:00:00' },
        { id: 2, bankName: 'HDFC Bank', accountLast4: '4821', balance: '150000.00', currency: 'INR', timestamp: '2026-11-20T10:00:00' },
      ],
      tags: [{ id: 1, name: 'work' }],
      transaction_tag_cross_refs: [{ transactionId: 1, tagId: 1 }],
    },
    preferences: {
      settings: {
        strings: { user_name: 'Test User' },
        booleans: { dark_theme_enabled: true, is_amoled_mode: true },
      },
    },
  };
}

test('detects the phone backup format and the encrypted envelope', () => {
  assert.equal(isAndroidBackup(androidBackup()), true);
  assert.equal(isAndroidBackup({ state: {} }), false);
  assert.equal(isAndroidBackup(null), false);
  assert.equal(isEncryptedBackup('PWENC\u0001\u0001'), true);
  assert.equal(isEncryptedBackup('{"_format": "PennyWise Backup v1.3"}'), false);
});

test('converts dates and timestamps from the phone format', () => {
  assert.equal(toLocalDateTime('2026-11-05T13:30:00'), '2026-11-05T13:30');
  assert.equal(toLocalDateTime('2026-11-05T13:30:00.123456789'), '2026-11-05T13:30');
  assert.equal(toLocalDateTime('2026-11-05'), '2026-11-05T00:00');
  assert.equal(toLocalDateTime('nonsense'), null);
  assert.equal(toLocalDate('2027-03-31'), '2027-03-31');
  assert.equal(toLocalDate('2027-03-31T10:00:00'), '2027-03-31');
  assert.equal(toLocalDate(null), null);
});

test('maps the Android database into web state with counts', () => {
  const { state, counts } = androidBackupToState(androidBackup());

  // Deleted rows are not imported, live ones are.
  assert.equal(counts.sourceTransactions, 3);
  assert.equal(counts.deleted, 1);
  assert.equal(counts.transactions, 2);
  assert.equal(state.transactions.length, 2);

  const lunch = state.transactions.find((tx) => tx.merchant === 'Swiggy');
  assert.equal(lunch.amountMinor, 45000);
  assert.equal(lunch.currency, 'INR');
  assert.equal(lunch.type, 'EXPENSE');
  assert.equal(lunch.note, 'team lunch');
  assert.deepEqual(lunch.tags, ['work']);
  assert.equal(lunch.smsBody, 'Rs 450 debited from HDFC Bank A/c XX4821');
  assert.equal(lunch.smsSender, 'HDFCBK');
  assert.ok(lunch.accountId, 'linked to the account from account_balances');

  const salary = state.transactions.find((tx) => tx.merchant === 'Acme Corp');
  assert.equal(salary.type, 'INCOME');
  assert.equal(salary.reimbursed, true);
  assert.equal(salary.reimbursable, true);

  // Latest balance per account wins.
  assert.equal(state.accounts.length, 1);
  assert.equal(state.accounts[0].balanceMinor, 15000000);

  assert.equal(state.budgets.length, 1);
  assert.deepEqual(state.budgets[0].categoryNames, ['Food & Dining']);
  assert.equal(state.budgets[0].limitMinor, 800000);

  assert.equal(state.goals.length, 1);
  assert.equal(state.goals[0].savedMinor, 600000, 'already saved plus contributions');
  assert.equal(state.goals[0].deadline, '2027-03-31');

  assert.equal(state.bills.length, 1);
  assert.equal(state.bills[0].name, 'Netflix');

  const pets = state.categories.find((c) => c.name === 'Pets');
  assert.equal(pets.emoji, '🐶');
  const eatingOut = state.categories.find((c) => c.name === 'Eating out');
  assert.equal(eatingOut.emoji, '🍽️', 'renamed built-in keeps the built-in emoji');
  assert.equal(eatingOut.builtIn, true);

  assert.equal(state.settings.userName, 'Test User');
  assert.equal(state.settings.theme, 'dark');
  assert.equal(state.settings.amoled, true);
});

test('a phone backup restores through the store', () => {
  const store = createStore(memoryAdapter());
  const result = store.importBackup(JSON.stringify(androidBackup()));
  assert.equal(result.counts.transactions, 2);
  assert.equal(store.getState().transactions.length, 2);
  assert.ok(store.getState().categories.some((category) => category.name === 'Groceries'));
  assert.equal(store.getState().settings.userName, 'Test User');
});

test('an encrypted backup gets a clear message instead of a silent no-op', () => {
  const store = createStore(memoryAdapter());
  assert.throws(() => store.importBackup('PWENC some binary'), /encrypted/);
  assert.equal(store.getState().transactions.length, 0);
});

test('a phone backup whose rows are all unreadable refuses instead of wiping data', () => {
  const store = createStore(memoryAdapter());
  store.addTransaction({ amount: 100, currency: 'INR', merchant: 'Keep me', dateTime: '2026-11-01T10:00' });
  const broken = {
    _format: 'PennyWise Backup v1.3',
    database: { transactions: [{ id: 1, merchantName: 'No amount or date' }] },
  };
  assert.throws(() => store.importBackup(JSON.stringify(broken)), /none could be read/);
  assert.equal(store.getState().transactions.length, 1, 'the existing ledger is untouched');
});
