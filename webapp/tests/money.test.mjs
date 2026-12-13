import test from 'node:test';
import assert from 'node:assert/strict';

import {
  MASK,
  addMoney,
  compareMoney,
  formatMinor,
  formatTotalsByCurrency,
  fromMinor,
  parseAmount,
  percentUsed,
  singleCurrencyTotal,
  sumByCurrency,
  toMinor,
} from '../js/money.js';

test('minor units follow the currency decimals', () => {
  assert.equal(toMinor(1234.56, 'INR'), 123456);
  assert.equal(toMinor(1234.56, 'USD'), 123456);
  assert.equal(toMinor(1234, 'JPY'), 1234);
  assert.equal(toMinor(1.234, 'JOD'), 1234);
  assert.equal(fromMinor(123456, 'INR'), 1234.56);
  assert.equal(fromMinor(1234, 'JPY'), 1234);
});

test('parseAmount reads the shapes people and banks write', () => {
  assert.equal(parseAmount('1,234.50'), 1234.5);
  assert.equal(parseAmount('₹1,234'), 1234);
  assert.equal(parseAmount('  $ 1 234.5 '), 1234.5);
  assert.equal(parseAmount('12,50'), 12.5);
  assert.equal(parseAmount('1.234,56'), 1234.56);
  assert.equal(parseAmount('-45.5'), -45.5);
  assert.equal(parseAmount('(120.00)'), -120);
  assert.equal(parseAmount('abc'), null);
  assert.equal(parseAmount(''), null);
  assert.equal(parseAmount(42), 42);
});

test('formatMinor never drops the currency and can be masked', () => {
  assert.equal(formatMinor(123450, 'INR', { locale: 'en-IN' }), '₹1,234.50');
  assert.equal(formatMinor(123450, 'USD', { locale: 'en-US' }), '$1,234.50');
  assert.equal(formatMinor(-123450, 'USD', { locale: 'en-US' }), '-$1,234.50');
  assert.equal(formatMinor(123450, 'USD', { locale: 'en-US', signPrefix: '+' }), '+$1,234.50');
  assert.equal(formatMinor(123450, 'INR', { masked: true }), MASK);
});

test('sumByCurrency keeps currencies apart instead of adding them', () => {
  const items = [
    { amountMinor: 50000, currency: 'INR' },
    { amountMinor: 1000, currency: 'USD' },
    { amountMinor: 25000, currency: 'INR' },
  ];
  const totals = sumByCurrency(items);
  assert.equal(totals.get('INR'), 75000);
  assert.equal(totals.get('USD'), 1000);
  assert.equal(totals.size, 2);
});

test('singleCurrencyTotal only collapses a list that is one currency', () => {
  assert.deepEqual(singleCurrencyTotal([{ amountMinor: 100, currency: 'INR' }]), {
    currency: 'INR',
    amountMinor: 100,
  });
  assert.equal(singleCurrencyTotal([{ amountMinor: 100, currency: 'INR' }, { amountMinor: 1, currency: 'USD' }]), null);
  assert.equal(singleCurrencyTotal([]), null);
});

test('formatTotalsByCurrency lists each currency, biggest first', () => {
  const totals = new Map([
    ['USD', 3000],
    ['INR', 50000],
  ]);
  assert.deepEqual(formatTotalsByCurrency(totals, { locale: 'en-IN' }), ['₹500.00', '$30.00']);
});

test('adding or comparing different currencies is an error', () => {
  const inr = { amountMinor: 100, currency: 'INR' };
  const usd = { amountMinor: 100, currency: 'USD' };
  assert.deepEqual(addMoney(inr, inr), { amountMinor: 200, currency: 'INR' });
  assert.throws(() => addMoney(inr, usd), /Cannot add INR and USD/);
  assert.throws(() => compareMoney(inr, usd), /Cannot compare INR and USD/);
});

test('percentUsed is 0 for a zero limit and rounds', () => {
  assert.equal(percentUsed(400, 1000), 40);
  assert.equal(percentUsed(1200, 1000), 120);
  assert.equal(percentUsed(500, 0), 0);
});
