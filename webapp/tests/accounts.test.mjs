import test from 'node:test';
import assert from 'node:assert/strict';

import { createStore } from '../js/store.js';
import { memoryAdapter } from '../js/storage.js';
import { normalizeState } from '../js/models.js';
import { accountBalance, accountsWithoutOpening, netWorthByCurrency, oldestTransactionDate } from '../js/selectors.js';
import { openingSuggestion } from '../js/opening-balance.js';

function setup() {
  const store = createStore(memoryAdapter());
  const account = store.addAccount({ bankName: 'HDFC Bank', last4: '4821', currency: 'INR', balanceMinor: 0 });
  store.addTransaction({
    amountMinor: 45000,
    currency: 'INR',
    type: 'EXPENSE',
    accountId: account.id,
    dateTime: '2026-11-05T13:30',
    merchant: 'Swiggy',
    category: 'Food & Dining',
  });
  store.addTransaction({
    amountMinor: 500000,
    currency: 'INR',
    type: 'INCOME',
    accountId: account.id,
    dateTime: '2026-11-06T09:00',
    merchant: 'Acme',
    category: 'Salary',
  });
  return { store, account };
}

test('no opening balance keeps the hand-kept figure', () => {
  const { store, account } = setup();
  assert.deepEqual(accountBalance(store.getState(), store.getState().accounts[0]), {
    minor: 0,
    derived: false,
  });
});

test('an opening balance derives the current figure from transactions', () => {
  const { store, account } = setup();
  store.updateAccount(account.id, { openingBalanceMinor: 1000000, openingAsOf: '2026-11-01' });
  // 10,000 - 450 + 5,000
  assert.deepEqual(accountBalance(store.getState(), store.getState().accounts[0]), {
    minor: 1455000,
    derived: true,
  });
});

test('the opening date excludes earlier rows', () => {
  const { store, account } = setup();
  store.updateAccount(account.id, { openingBalanceMinor: 1000000, openingAsOf: '2026-11-06' });
  // The 5 Nov expense is before the opening, so only the income counts.
  assert.equal(accountBalance(store.getState(), store.getState().accounts[0]).minor, 1500000);
});

test('other currencies and transfers never move the balance', () => {
  const { store, account } = setup();
  store.updateAccount(account.id, { openingBalanceMinor: 1000000, openingAsOf: '2026-11-01' });
  const before = accountBalance(store.getState(), store.getState().accounts[0]).minor;
  store.addTransaction({
    amountMinor: 9900,
    currency: 'USD',
    type: 'EXPENSE',
    accountId: account.id,
    dateTime: '2026-11-07T10:00',
    merchant: 'Apple Store',
    category: 'Shopping',
  });
  store.addTransaction({
    amountMinor: 10000,
    currency: 'INR',
    type: 'TRANSFER',
    accountId: account.id,
    dateTime: '2026-11-08T10:00',
    merchant: 'To savings',
    category: 'Transfer',
  });
  assert.equal(accountBalance(store.getState(), store.getState().accounts[0]).minor, before);
});

test('accounts with transactions and no opening are what the prompt offers', () => {
  const { store, account } = setup();
  assert.deepEqual(
    accountsWithoutOpening(store.getState()).map((row) => row.id),
    [account.id],
  );
  // An explicit zero is a choice, not a missing opening.
  store.updateAccount(account.id, { openingBalanceMinor: 0 });
  assert.equal(accountsWithoutOpening(store.getState()).length, 0);
});

test('accounts without transactions are not prompted', () => {
  const store = createStore(memoryAdapter());
  store.addAccount({ bankName: 'ICICI Bank', last4: '9033', currency: 'INR', balanceMinor: 500 });
  assert.equal(accountsWithoutOpening(store.getState()).length, 0);
});

test('the oldest transaction date is per account', () => {
  const { store, account } = setup();
  assert.equal(oldestTransactionDate(store.getState(), account.id), '2026-11-05');
  assert.equal(oldestTransactionDate(store.getState(), 'nope'), null);
});

test('net worth follows the derived balance', () => {
  const { store, account } = setup();
  store.updateAccount(account.id, { openingBalanceMinor: 1000000, openingAsOf: '2026-11-01' });
  assert.equal(netWorthByCurrency(store.getState()).get('INR'), 1455000);
});

test('a stated bank balance is preferred, counted from the next day', () => {
  const { store } = setup();
  const state = store.getState();
  const suggestion = openingSuggestion(state, state.accounts[0], {
    amountMinor: 900000,
    currency: 'INR',
    asOf: '2026-11-04T18:00',
  });
  assert.equal(suggestion.source, 'sms');
  assert.equal(suggestion.amountMinor, 900000);
  assert.equal(suggestion.asOf, '2026-11-05');
});

test('a stated balance in another currency or after the opening is ignored', () => {
  const { store } = setup();
  const account = store.getState().accounts[0];
  assert.equal(
    openingSuggestion(store.getState(), account, { amountMinor: 100, currency: 'USD', asOf: '2026-11-04T18:00' }),
    null,
  );
  store.updateAccount(account.id, { openingBalanceMinor: 1000000, openingAsOf: '2026-11-01' });
  assert.equal(
    openingSuggestion(store.getState(), store.getState().accounts[0], {
      amountMinor: 100,
      currency: 'INR',
      asOf: '2026-11-10T18:00',
    }),
    null,
  );
});

test('back-solving rows before the opening keeps the current figure identical', () => {
  const { store, account } = setup();
  store.updateAccount(account.id, { openingBalanceMinor: 1000000, openingAsOf: '2026-11-06' });
  const before = accountBalance(store.getState(), store.getState().accounts[0]).minor;

  const suggestion = openingSuggestion(store.getState(), store.getState().accounts[0]);
  assert.equal(suggestion.source, 'back-solved');
  assert.equal(suggestion.asOf, '2026-11-05');
  // The 5 Nov expense (-450) is inside the moved window: 10,000 - (-450) = 10,450.
  assert.equal(suggestion.amountMinor, 1045000);

  store.updateAccount(account.id, {
    openingBalanceMinor: suggestion.amountMinor,
    openingAsOf: suggestion.asOf,
  });
  assert.equal(accountBalance(store.getState(), store.getState().accounts[0]).minor, before);
});

test('nothing is suggested when the opening is already the oldest point', () => {
  const { store, account } = setup();
  store.updateAccount(account.id, { openingBalanceMinor: 1000000, openingAsOf: '2026-11-01' });
  assert.equal(openingSuggestion(store.getState(), store.getState().accounts[0]), null);
});

test('opening fields survive normalization and backup round-trips', () => {
  const normalized = normalizeState({
    accounts: [
      { bankName: 'HDFC Bank', last4: '4821', currency: 'INR', openingBalanceMinor: 50000, openingAsOf: '2026-01-01' },
    ],
  });
  assert.equal(normalized.accounts[0].openingBalanceMinor, 50000);
  assert.equal(normalized.accounts[0].openingAsOf, '2026-01-01');

  const store = createStore(memoryAdapter(normalized));
  const copy = createStore(memoryAdapter());
  copy.importBackup(store.exportBackup());
  assert.equal(copy.getState().accounts[0].openingBalanceMinor, 50000);
});
