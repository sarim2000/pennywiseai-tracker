/**
 * Decides whether an incoming transaction is already in the ledger.
 *
 * An exact match (same timestamp, amount, currency and merchant) always counts.
 * An SMS row may also match within a day: the phone wrote the backup row from
 * the same message but with its own timestamp and merchant text (a parser name,
 * a normalized payee), so an exact key would miss it and import a duplicate.
 * The looser match requires the same amount, currency and type, and either the
 * same merchant or a stored row that has no SMS yet (nothing to lose by
 * attaching it). Each stored row is matched at most once.
 */

import { addDays, parseDate, toISODate } from './dates.js';

export function merchantKey(name) {
  return String(name ?? '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();
}

const exactKey = (tx) =>
  [tx.dateTime, tx.amountMinor, tx.currency, merchantKey(tx.merchant)].join('|');

const bucketKey = (tx) =>
  [String(tx.dateTime).slice(0, 10), tx.amountMinor, tx.currency, tx.type].join('|');

/**
 * @param {object[]} rows stored transactions
 * @returns {{ match: (tx: object) => ({row: object, reason: 'exact'|'same-day'}|null),
 *            consume: (row: object) => void, add: (row: object) => void }}
 */
export function createTransactionMatcher(rows = []) {
  const exact = new Map();
  const buckets = new Map();
  const consumed = new Set();

  const index = (row) => {
    if (!exact.has(exactKey(row))) exact.set(exactKey(row), row);
    const key = bucketKey(row);
    if (!buckets.has(key)) buckets.set(key, []);
    buckets.get(key).push(row);
  };
  rows.forEach(index);

  return {
    match(tx) {
      const exactMatch = exact.get(exactKey(tx));
      if (exactMatch) return { row: exactMatch, reason: 'exact' };
      // Only SMS rows get the looser match: a CSV row has no message to attach,
      // and two equal amounts on one day can be two real purchases.
      if (!tx.smsBody) return null;
      const day = parseDate(tx.dateTime);
      for (const offset of [0, -1, 1]) {
        const bucket = buckets.get(
          [toISODate(addDays(day, offset)), tx.amountMinor, tx.currency, tx.type].join('|'),
        );
        if (!bucket) continue;
        const candidate = bucket.find(
          (row) =>
            !consumed.has(row) &&
            (merchantKey(row.merchant) === merchantKey(tx.merchant) || !row.smsBody),
        );
        if (candidate) return { row: candidate, reason: 'same-day' };
      }
      return null;
    },
    consume(row) {
      consumed.add(row);
    },
    add(row) {
      index(row);
    },
  };
}
