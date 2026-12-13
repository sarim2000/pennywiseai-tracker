/**
 * Renders every screen against a seeded store. No browser needed: it catches
 * broken imports, missing helpers and render-time exceptions, which is most of
 * what a first browser run would surface anyway.
 */

import test from 'node:test';
import assert from 'node:assert/strict';

import { createStore } from '../js/store.js';
import { memoryAdapter } from '../js/storage.js';

import home from '../js/screens/home.js';
import transactions from '../js/screens/transactions.js';
import add from '../js/screens/add.js';
import detail from '../js/screens/detail.js';
import plan from '../js/screens/plan.js';
import analytics from '../js/screens/analytics.js';
import settings from '../js/screens/settings.js';
import importScreen from '../js/screens/import.js';

function context(store, { params = [], query = '' } = {}) {
  return {
    store,
    params,
    query: new URLSearchParams(query),
    navigate: () => {},
    replace: () => {},
    back: () => {},
    refresh: () => {},
    openSheet: () => {},
    openDialog: () => {},
    closeOverlay: () => {},
    toast: () => {},
    confirmDialog: () => {},
    routeKey: 'test',
  };
}

function freshSeededStore() {
  const store = createStore(memoryAdapter());
  store.loadDemoData();
  return store;
}

const cases = [
  ['home', home, {}],
  ['transactions', transactions, {}],
  ['transactions filtered', transactions, { query: 'type=EXPENSE&period=THIS_MONTH&q=food' }],
  ['transactions by account', transactions, { query: 'account=acct_hdfc' }],
  ['transactions sorted by amount', transactions, { query: 'sort=amount-desc' }],
  ['transactions sorted by merchant', transactions, { query: 'sort=merchant' }],
  ['add', add, {}],
  ['plan budgets', plan, { query: 'section=budgets' }],
  ['plan bills', plan, { query: 'section=bills' }],
  ['plan goals', plan, { query: 'section=goals' }],
  ['analytics', analytics, { query: 'period=THIS_MONTH' }],
  ['analytics all', analytics, { query: 'period=ALL' }],
  ['settings', settings, {}],
  ['settings categories', settings, { params: ['categories'] }],
  ['settings accounts', settings, { params: ['accounts'] }],
  ['settings data', settings, { params: ['data'] }],
  ['import', importScreen, {}],
];

for (const [name, screen, options] of cases) {
  test(`renders ${name}`, () => {
    const store = freshSeededStore();
    const output = String(screen.render(context(store, options)));
    assert.ok(output.length > 50, 'screen rendered something');
    assert.ok(!output.includes('undefined'), 'no undefined leaked into the markup');
  });
}

test('renders a transaction detail and its edit form', () => {
  const store = freshSeededStore();
  const tx = store.getState().transactions[0];
  const detailOutput = String(detail.render(context(store, { params: [tx.id] })));
  assert.match(detailOutput, new RegExp(tx.merchant.split(/\s/)[0]));
  const editOutput = String(add.render(context(store, { params: [tx.id] })));
  assert.match(editOutput, /Edit transaction/);
});

test('the edit screen shows the original SMS, unless amounts are hidden', () => {
  const store = freshSeededStore();
  const tx = store.addTransaction({
    amount: 450,
    currency: 'INR',
    type: 'EXPENSE',
    merchant: 'Swiggy',
    category: 'Food & Dining',
    dateTime: '2026-11-12T13:30',
    smsBody: 'Rs.450 debited from A/c XX4821 at Swiggy',
    smsSender: 'HDFCBK',
  });
  const visible = String(add.render(context(store, { params: [tx.id] })));
  assert.match(visible, /Original SMS/);
  assert.match(visible, /Rs\.450 debited from A\/c XX4821 at Swiggy/);
  assert.match(visible, /HDFCBK/);

  store.updateSettings({ hideAmounts: true });
  const hidden = String(add.render(context(store, { params: [tx.id] })));
  assert.match(hidden, /Hidden while amounts are hidden/);
  assert.doesNotMatch(hidden, /Rs\.450 debited/);
});

test('the transactions list follows the chosen sort', () => {
  const store = createStore(memoryAdapter());
  const add = (merchant, amount, dateTime) =>
    store.addTransaction({ amount, currency: 'INR', type: 'EXPENSE', merchant, category: 'Food & Dining', dateTime });
  add('Zeta Cafe', 100, '2026-11-01T10:00');
  add('Alpha Mart', 900, '2026-11-02T10:00');
  add('Mid Store', 300, '2026-11-03T10:00');

  const order = (query) => {
    const output = String(transactions.render(context(store, { query })));
    return ['Zeta Cafe', 'Alpha Mart', 'Mid Store'].sort((a, b) => output.indexOf(a) - output.indexOf(b));
  };
  assert.deepEqual(order(''), ['Mid Store', 'Alpha Mart', 'Zeta Cafe'], 'newest first by default');
  assert.deepEqual(order('sort=oldest'), ['Zeta Cafe', 'Alpha Mart', 'Mid Store']);
  assert.deepEqual(order('sort=amount-desc'), ['Alpha Mart', 'Mid Store', 'Zeta Cafe']);
  assert.deepEqual(order('sort=amount-asc'), ['Zeta Cafe', 'Mid Store', 'Alpha Mart']);
  assert.deepEqual(order('sort=merchant'), ['Alpha Mart', 'Mid Store', 'Zeta Cafe']);
});

test('editing a row with an unknown currency keeps that currency selectable', () => {
  const store = freshSeededStore();
  const tx = store.addTransaction({
    amountMinor: 12345,
    currency: 'ART',
    type: 'EXPENSE',
    merchant: 'Mystery',
    category: 'Others',
    dateTime: '2026-11-12T13:30',
  });
  const output = String(add.render(context(store, { params: [tx.id] })));
  assert.match(output, /<option value="ART" selected>ART<\/option>/);
  assert.match(output, /<option value="INR"/, 'the known codes are still there');
});

test('renders a missing transaction gracefully', () => {
  const store = freshSeededStore();
  const output = String(detail.render(context(store, { params: ['nope'] })));
  assert.match(output, /Transaction not found/);
});

test('empty screens show their empty states', () => {
  const store = createStore(memoryAdapter());
  const homeOutput = String(home.render(context(store)));
  assert.match(homeOutput, /No transactions yet/);
  const planOutput = String(plan.render(context(store, { query: 'section=budgets' })));
  assert.match(planOutput, /No budgets yet/);
});
