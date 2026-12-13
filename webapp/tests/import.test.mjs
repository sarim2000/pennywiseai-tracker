import test from 'node:test';
import assert from 'node:assert/strict';

import { autoMapping, parseCsv, parseFlexibleDate, rowsToTransactions } from '../js/screens/import.js';

test('parseCsv handles quotes, escaped quotes, CRLF and a BOM', () => {
  const text =
    '\uFEFFdate,description,amount,currency\r\n' +
    '2026-11-12,"Swiggy, Koramangala",-450.50,INR\r\n' +
    '2026-11-13,"He said ""hi""",100,INR\r\n' +
    '\r\n';
  const rows = parseCsv(text);
  assert.equal(rows.length, 3);
  assert.deepEqual(rows[0], ['date', 'description', 'amount', 'currency']);
  assert.equal(rows[1][1], 'Swiggy, Koramangala');
  assert.equal(rows[2][1], 'He said "hi"');
});

test('parseCsv keeps newlines inside quoted fields', () => {
  const rows = parseCsv('a,b\n"line one\nline two",2');
  assert.equal(rows[1][0], 'line one\nline two');
  assert.equal(rows[1][1], '2');
});

test('autoMapping recognises common bank headers', () => {
  const mapping = autoMapping(['Date', 'Description', 'Amount', 'Currency']);
  assert.equal(mapping.date, 0);
  assert.equal(mapping.merchant, 1);
  assert.equal(mapping.amount, 2);
  assert.equal(mapping.currency, 3);
  // Description doubles as the note when there is no dedicated note column.
  assert.equal(mapping.note, 1);
});

test('autoMapping prefers a real note column over reusing the description', () => {
  const mapping = autoMapping(['Txn Date', 'Narration', 'Withdrawal', 'Deposit', 'Remarks']);
  assert.equal(mapping.date, 0);
  assert.equal(mapping.merchant, 1);
  assert.equal(mapping.debit, 2);
  assert.equal(mapping.credit, 3);
  assert.equal(mapping.note, 4);
});

test('parseFlexibleDate reads the date shapes statements use', () => {
  const iso = parseFlexibleDate('2026-11-12');
  assert.equal(iso.getFullYear(), 2026);
  assert.equal(iso.getMonth(), 10);
  assert.equal(iso.getDate(), 12);

  const dayFirst = parseFlexibleDate('12/11/2026');
  assert.equal(dayFirst.getMonth(), 10);
  assert.equal(dayFirst.getDate(), 12);

  const dayOver12 = parseFlexibleDate('13/11/2026');
  assert.equal(dayOver12.getMonth(), 10);
  assert.equal(dayOver12.getDate(), 13);

  const monthOver12 = parseFlexibleDate('11/13/2026');
  assert.equal(monthOver12.getMonth(), 10);
  assert.equal(monthOver12.getDate(), 13);

  assert.equal(parseFlexibleDate('12 Nov 2026').getDate(), 12);
  assert.equal(parseFlexibleDate('Nov 12, 2026').getMonth(), 10);
  assert.equal(parseFlexibleDate('20261112').getDate(), 12);

  const withTime = parseFlexibleDate('12/11/2026 14:30');
  assert.equal(withTime.getHours(), 14);
  assert.equal(withTime.getMinutes(), 30);

  assert.equal(parseFlexibleDate('not a date'), null);
  assert.equal(parseFlexibleDate(''), null);
});

test('rowsToTransactions signs amounts, keeps the currency and skips junk', () => {
  const rows = [
    ['2026-11-12', 'Swiggy', '-450.50', 'INR'],
    ['2026-11-13', 'Salary', '90000', 'INR'],
    ['not a date', 'Junk', '100', 'INR'],
    ['2026-11-14', 'No amount', '', 'INR'],
  ];
  const mapping = { date: 0, merchant: 1, amount: 2, currency: 3 };
  const list = rowsToTransactions(rows, mapping, { currency: 'INR' });
  assert.equal(list.length, 2);
  assert.equal(list[0].amountMinor, 45050);
  assert.equal(list[0].type, 'EXPENSE');
  assert.equal(list[0].merchant, 'Swiggy');
  assert.equal(list[0].currency, 'INR');
  assert.match(list[0].dateTime, /^2026-11-12/);
  // A positive amount is an expense unless the type column says credit.
  assert.equal(list[1].type, 'EXPENSE');
});

test('rowsToTransactions reads debit/credit columns and a type hint', () => {
  const rows = [
    ['2026-11-01', 'ATM', '500', ''],
    ['2026-11-02', 'Refund', '', '200'],
  ];
  const list = rowsToTransactions(rows, { date: 0, merchant: 1, debit: 2, credit: 3 }, { currency: 'INR' });
  assert.equal(list.length, 2);
  assert.equal(list[0].type, 'EXPENSE');
  assert.equal(list[0].amountMinor, 50000);
  assert.equal(list[1].type, 'INCOME');
  assert.equal(list[1].amountMinor, 20000);

  const hinted = rowsToTransactions(
    [['2026-11-03', 'Interest', '50', 'credit']],
    { date: 0, merchant: 1, amount: 2, type: 3 },
    { currency: 'INR' },
  );
  assert.equal(hinted[0].type, 'INCOME');
});

test('rowsToTransactions keeps a row currency over the default', () => {
  const list = rowsToTransactions(
    [['2026-11-12', 'Apple Store', '-99', 'USD']],
    { date: 0, merchant: 1, amount: 2, currency: 3 },
    { currency: 'INR' },
  );
  assert.equal(list[0].currency, 'USD');
  assert.equal(list[0].amountMinor, 9900);
});
