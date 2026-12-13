import test from 'node:test';
import assert from 'node:assert/strict';

import { createTransactionMatcher, merchantSimilar, normalizeSms } from '../js/duplicates.js';
import { createStore } from '../js/store.js';
import { memoryAdapter } from '../js/storage.js';

const row = (overrides = {}) => ({
  id: Math.random().toString(36).slice(2),
  amountMinor: 12300,
  currency: 'INR',
  type: 'INCOME',
  merchant: 'PAYEE NAME',
  dateTime: '2026-11-02T10:00',
  smsBody: 'Update! INR 123 deposited in HDFC Bank XXXX for NEFT Cr-MERCHANT-NAME.',
  ...overrides,
});

test('merchantSimilar matches a payee inside the generic NEFT blob', () => {
  assert.equal(merchantSimilar('PAYEE NAME', 'NEFT Cr-MERCHANT-NAME-PAYEE NAME-TRANSACTION ID'), true);
  assert.equal(merchantSimilar('PAYEE NAME', 'SOMEONE ELSE'), false);
});

test('merchantSimilar never matches on generic words alone', () => {
  assert.equal(merchantSimilar('clearing', 'NEFT Cr-PAYEE NAME'), false);
  assert.equal(merchantSimilar('HDFC Bank', 'HDFC Bank A/c XXXX'), false);
  assert.equal(merchantSimilar('', 'PAYEE NAME'), false);
});

test('the message text is the strongest clue', () => {
  const matcher = createTransactionMatcher([row()]);
  const match = matcher.match(
    row({
      id: 'incoming',
      merchant: 'Something else entirely',
      dateTime: '2026-11-02T18:00',
      smsBody: 'Update!  INR 123 deposited in HDFC Bank XXXX for NEFT Cr-MERCHANT-NAME.', // note the double space
    }),
  );
  assert.ok(match);
  assert.equal(match.reason, 'same-day');
});

test('a stored row with an SMS still matches by merchant containment', () => {
  const matcher = createTransactionMatcher([row({ smsBody: 'a different message' })]);
  const match = matcher.match(
    row({
      id: 'incoming',
      merchant: 'NEFT Cr-MERCHANT-NAME-PAYEE NAME-TRANSACTION ID',
      smsBody: 'another message',
    }),
  );
  assert.ok(match);
});

test('a stored SMS row is not matched by a generic one-word merchant', () => {
  const matcher = createTransactionMatcher([row({ merchant: 'clearing' })]);
  const match = matcher.match(row({ id: 'incoming', merchant: 'NEFT Cr-ACME', smsBody: 'unrelated' }));
  assert.equal(match, null);
});

test('the best candidate wins when several rows are plausible', () => {
  const weak = row({ id: 'weak', merchant: 'ACME', smsBody: 'unrelated' });
  const strong = row({ id: 'strong', merchant: 'OTHER', smsBody: 'same message' });
  const matcher = createTransactionMatcher([weak, strong]);
  // Not an exact key with either row: only containment with "weak" and the
  // message with "strong" - the message must win.
  const match = matcher.match(row({ id: 'incoming', merchant: 'ACME PAYEE', smsBody: 'SAME   message' }));
  assert.equal(match.row.id, 'strong');
});

test('the HDFC deposit duplicate: SMS import matches the backup row', () => {
  const store = createStore(memoryAdapter());
  // As a phone backup stores it: the bank parser's payee, and the message.
  store.addTransaction({
    amountMinor: 12300,
    currency: 'INR',
    type: 'INCOME',
    merchant: 'PAYEE NAME',
    category: 'Income',
    dateTime: '2026-11-02T10:00',
    smsBody: 'Update! INR 123 deposited in HDFC Bank XXXX on 02-11-2026 for NEFT Cr-MERCHANT-NAME-PAYEE NAME-TRANSACTION ID.Avl bal INR xxxxxx. Cheque deposits in A/C are subject to clearing ',
    smsSender: 'HDFCBK',
  });
  // As the generic SMS reader writes it: its own merchant and time.
  const result = store.importTransactions([
    {
      amountMinor: 12300,
      currency: 'INR',
      type: 'INCOME',
      merchant: 'NEFT Cr-MERCHANT-NAME-PAYEE NAME-TRANSACTION ID',
      category: 'Income',
      dateTime: '2026-11-02T12:05',
      smsBody: 'Update! INR 123 deposited in HDFC Bank XXXX on 02-11-2026 for NEFT Cr-MERCHANT-NAME-PAYEE NAME-TRANSACTION ID.Avl bal INR xxxxxx. Cheque deposits in A/C are subject to clearing',
      smsSender: 'HDFCBK',
    },
  ]);
  assert.deepEqual(result, { added: 0, skipped: 1 });
  assert.equal(store.getState().transactions.length, 1);
});

test('normalizeSms ignores case and whitespace', () => {
  assert.equal(normalizeSms('  Rs 1  Debited \n'), normalizeSms('rs 1 debited'));
});
