/**
 * Decides whether an incoming transaction is already in the ledger.
 *
 * An exact match (same timestamp, amount, currency and merchant) always counts.
 * An SMS row may also match within a day: the phone and the web app read the
 * same message, but each writes its own timestamp and merchant text (a bank
 * parser's payee vs the generic reader's NEFT blob), so an exact key misses it
 * and imports a duplicate. The looser match requires the same amount, currency
 * and type, and one of, best first:
 *
 *  1. the same message text (whitespace/case-insensitive) - the strongest clue;
 *  2. the same merchant;
 *  3. merchants one of which contains the other's words ("PAYEE NAME" inside
 *     "NEFT Cr-MERCHANT-NAME-PAYEE NAME-TRANSACTION ID"), ignoring generic words;
 *  4. a stored row that has no SMS yet (nothing to lose by attaching it).
 *
 * Each stored row is matched at most once.
 */

import { addDays, parseDate, toISODate } from './dates.js';

export function merchantKey(name) {
  return String(name ?? '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();
}

/** Words that say nothing about who was paid, so they never prove a match. */
const GENERIC_TOKENS = new Set([
  'bank', 'hdfc', 'icici', 'sbi', 'axis', 'kotak', 'neft', 'rtgs', 'imps', 'upi', 'cr', 'dr',
  'id', 'txn', 'transaction', 'ref', 'reference', 'ac', 'a', 'c', 'account', 'the', 'ltd',
  'limited', 'pvt', 'private', 'india', 'in', 'to', 'from', 'for', 'via', 'payment', 'paid',
]);

function tokens(name) {
  return new Set(merchantKey(name).split(' ').filter(Boolean));
}

/**
 * Whether two merchant names plausibly name the same payee: one's meaningful
 * words are all in the other. Single generic words ("clearing", "bank") never
 * match, or every row would.
 */
export function merchantSimilar(a, b) {
  const ta = tokens(a);
  const tb = tokens(b);
  const [small, big] = ta.size <= tb.size ? [ta, tb] : [tb, ta];
  if (!small.size) return false;
  const meaningful = [...small].filter((token) => !GENERIC_TOKENS.has(token));
  if (!meaningful.length) return false;
  return [...small].every((token) => big.has(token));
}

export function normalizeSms(body) {
  return String(body ?? '').toLowerCase().replace(/\s+/g, ' ').trim();
}

const exactKey = (tx) =>
  [tx.dateTime, tx.amountMinor, tx.currency, merchantKey(tx.merchant)].join('|');

const bucketKey = (tx) =>
  [String(tx.dateTime).slice(0, 10), tx.amountMinor, tx.currency, tx.type].join('|');

/** How well [row] could be [tx], lower is better, Infinity for no match. */
function matchRank(tx, row) {
  if (row.smsBody && normalizeSms(row.smsBody) === normalizeSms(tx.smsBody)) return 0;
  if (merchantKey(row.merchant) === merchantKey(tx.merchant)) return 1;
  if (merchantSimilar(row.merchant, tx.merchant)) return 2;
  if (!row.smsBody) return 3;
  return Infinity;
}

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
        let best = null;
        let bestRank = Infinity;
        for (const row of bucket) {
          if (consumed.has(row)) continue;
          const rank = matchRank(tx, row);
          if (rank < bestRank) {
            best = row;
            bestRank = rank;
          }
        }
        if (best) return { row: best, reason: 'same-day' };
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
