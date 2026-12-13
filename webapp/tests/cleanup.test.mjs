import test from 'node:test';
import assert from 'node:assert/strict';

import { createStore } from '../js/store.js';
import { memoryAdapter } from '../js/storage.js';
import { unknownCurrencies } from '../js/selectors.js';

function setup() {
  const store = createStore(memoryAdapter());
  store.addTransaction({ amountMinor: 8061914384, currency: 'ART', type: 'INCOME', merchant: 'Livpure Smart', dateTime: '2026-10-01T10:00' });
  store.addTransaction({ amountMinor: 99900, currency: 'ART', type: 'EXPENSE', merchant: 'Other odd row', dateTime: '2026-10-02T10:00' });
  store.addTransaction({ amountMinor: 45000, currency: 'INR', type: 'EXPENSE', merchant: 'Swiggy', dateTime: '2026-10-03T10:00' });
  return store;
}

test('unknown currency codes are collected with their rows', () => {
  const store = setup();
  const odd = unknownCurrencies(store.getState());
  assert.deepEqual([...odd.keys()], ['ART']);
  assert.equal(odd.get('ART').length, 2);
});

test('a bad currency can be changed on every row at once', () => {
  const store = setup();
  assert.equal(store.changeCurrency('ART', 'INR'), 2);
  assert.equal(unknownCurrencies(store.getState()).size, 0);
  const changed = store.getState().transactions.filter((tx) => tx.currency === 'INR');
  assert.equal(changed.length, 3);
  // Amounts are kept as-is: only the tag changes.
  assert.ok(changed.some((tx) => tx.amountMinor === 8061914384));
});

test('a bad currency batch can be deleted at once', () => {
  const store = setup();
  const ids = store.getState().transactions.filter((tx) => tx.currency === 'ART').map((tx) => tx.id);
  assert.equal(store.deleteTransactions(ids), 2);
  assert.equal(store.getState().transactions.length, 1);
  assert.equal(store.getState().transactions[0].merchant, 'Swiggy');
});

test('changing to an empty code does nothing', () => {
  const store = setup();
  assert.equal(store.changeCurrency('ART', ''), 0);
  assert.equal(unknownCurrencies(store.getState()).size, 1);
});
